package io.github.jasoncheng7115.zbrdir;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;

import org.json.JSONArray;
import org.json.JSONObject;

import com.zimbra.common.util.ZimbraLog;

/**
 * Writes gateway events and our own actions to the Zimbra logs (SPEC 3.5, 8.1.2, 9.2):
 *
 *   audit.log   (ZimbraLog.security)    cmd=Auth; account=..; protocol=jt-zbr-dir; ...   and cmd=JtZbrDir* lines
 *   mailbox.log (ZimbraLog.extensions)  one summary line per event
 *
 * and keeps a copy in /opt/zimbra/conf/jt-zbr-dir/events/YYYYMMDD.jsonl for the admin console (kept 180 days).
 * Every value from outside goes through {@link Util#logSafe}.
 */
final class Audit {

    static final Path EVENTS = Util.DIR.resolve("events");
    static final int KEEP_DAYS = 180;
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("yyyyMMdd").withZone(ZoneOffset.UTC);

    private Audit() {
    }

    private static String v(JSONObject f, String k) {
        return Util.logSafe(f == null ? "" : f.optString(k, ""));
    }

    static final java.util.Set<String> FIELDS = new java.util.HashSet<>(java.util.Arrays.asList("account", "cred", "device", "ip",
        "tls", "reason", "net", "until", "level", "by", "filter", "count", "ms", "kind", "seq", "entries", "creds", "detail", "nets",
        "suspended", "per_min", "per_hour", "source", "conns", "version", "proto", "which", "subject", "not_after", "error", "hint",
        "keys", "pins"));
    static final java.util.Set<String> SEVS = new java.util.HashSet<>(java.util.Arrays.asList("crit", "err", "warning", "notice", "info"));

    /**
     * Reduces a gateway event to known fields with checked values, or null. ip must be an address literal, the time is
     * clamped to the last 8 days (else the receive time), the event name and severity come from fixed patterns.
     */
    static JSONObject sanitizeGatewayEvent(JSONObject raw, long nowMs) {
        try {
            String name = raw.optString("event", "");
            if (!name.matches("^[a-z0-9_]{1,40}$") || !GATEWAY_NAMES.matcher(name).matches()) {
                return null;
            }
            String sev = raw.optString("sev", "info");
            if (!SEVS.contains(sev)) {
                sev = "info";
            }
            long ts = raw.optLong("ts", nowMs);
            if (ts < nowMs - 8 * 86_400_000L || ts > nowMs + 300_000L) {
                ts = nowMs;
            }
            JSONObject f = new JSONObject();
            JSONObject in = raw.optJSONObject("f");
            if (in != null) {
                int total = 0;
                for (Iterator<?> it = in.keys(); it.hasNext() && f.length() < 24 && total < 1024;) {
                    String k = String.valueOf(it.next());
                    if (!FIELDS.contains(k)) {
                        continue;
                    }
                    String v = in.optString(k, "");
                    if ("ip".equals(k)) {
                        if (Cidr.parse(v.toLowerCase(java.util.Locale.ROOT)) == null) {
                            continue;
                        }
                    }
                    v = Util.logSafe(v);
                    int cap = "nets".equals(k) ? 256 : 128;
                    v = v.length() > cap ? v.substring(0, cap) : v;
                    total += k.length() + v.length();
                    f.put(k, v);
                }
            }
            return new JSONObject().put("id", raw.optLong("id")).put("ts", ts).put("event", name).put("sev", sev).put("f", f);
        } catch (org.json.JSONException | RuntimeException e) {
            return null;
        }
    }

    /** Gateway events that raise a dashboard alert, and local ones (Alerts). */
    static final List<String> ALERT_GATEWAY = java.util.Arrays.asList("push_unauthorized", "cred_multi_location", "fail_rate_high",
        "push_rejected", "quota_reached", "net_wide_failures", "download_limit_reached");
    static final List<String> ALERT_LOCAL = java.util.Arrays.asList("data_rejected", "exporter_enroll_failed", "import_refused",
        "gateway_out_of_sync", "cred_skipped", "gateway_event_cap", "event_store_paused", "safety_valve", "ad_safety_valve",
        "cred_save_failed", "snapshot_too_large", "mail_dropped", "notify_many_targets",
        "settings_unreadable", "creds_fail_closed", "smtp_tls_name");
    private static final Path LAST = Util.DIR.resolve("lastalerts.json");
    private static JSONObject last;
    private static boolean lastDirty;

    /** Newest time an alert-relevant event was stored (name, source; critOnly: only crit/err ones), 0 when none. */
    static synchronized long lastSeen(String name, String src, boolean critOnly) {
        loadLast();
        return last.optLong(name + "|" + src + (critOnly ? "|crit" : ""), 0);
    }

    private static synchronized void loadLast() { // callers hold the lock already
        if (last == null) {
            JSONObject j;
            try {
                j = Util.readJsonHistory(LAST);
            } catch (java.io.IOException e) {
                throw new IllegalStateException("lastalerts.json cannot be read now", e); // never saved over empty
            }
            last = j == null ? new JSONObject() : j;
        }
    }

    private static void noteSeen(JSONObject ev, String src) {
        String n = ev.optString("event");
        if (!ALERT_GATEWAY.contains(n) && !ALERT_LOCAL.contains(n)) {
            return;
        }
        try {
            loadLast();
            long ts = ev.optLong("ts", System.currentTimeMillis());
            last.put(n + "|" + src, Math.max(ts, last.optLong(n + "|" + src)));
            String sev = ev.optString("sev");
            if ("crit".equals(sev) || "err".equals(sev)) {
                last.put(n + "|" + src + "|crit", Math.max(ts, last.optLong(n + "|" + src + "|crit")));
            }
            lastDirty = true;
        } catch (Exception e) {
            // best effort
        }
    }

    /** Saves the last-seen table when it changed (once per sync cycle). */
    static synchronized void flush() {
        if (lastDirty && last != null) {
            try {
                Util.writeJson(LAST, last);
                lastDirty = false;
            } catch (Exception e) {
                ZimbraLog.extensions.warn("%s: cannot save alert state: %s", JtZbrDirExtension.NAME, e.toString());
            }
        }
    }

    /** Event names the gateway may send (PROTOCOL 6); anything else, including our own names, is dropped. */
    static final java.util.regex.Pattern GATEWAY_NAMES = java.util.regex.Pattern.compile("^(auth_[a-z_]+|cred_new_ip|cred_multi_location|"
        + "ip_blocked|ip_blocked_aggregated|ip_unblocked|search|search_rejected|search_[a-z]+_?aggregated|search_aggregated|quota_[a-z0-9_]+|conn_[a-z_]+|"
        + "fail_rate_high|net_wide_failures|net_wide_failures_aggregated|tls_fail|proto_error_[a-z_]+|proxy_header_bad|push_ok|push_rejected|push_unauthorized|"
        + "push_unauthorized_source|push_peer_refused|pairing_changed|cert_loaded|cert_updated|cert_reload_failed|cert_rejected|suspended_set|service_start|"
        + "service_stop|not_paired|events_dropped|store_error|accept_error|"
        + "directory_downloaded|directory_downloaded_aggregated|directory_download_refused|directory_download_refused_aggregated|"
        + "download_limit_reached)$");
    /** Events a user may see about their own account (the "usage" view reads a separate, small file set). */
    static final java.util.Set<String> USER_EVENTS = new java.util.HashSet<>(java.util.Arrays.asList("auth_ok", "auth_fail",
        "conn_revoked", "cred_new_ip", "cred_multi_location", "directory_downloaded", "directory_download_refused"));
    static final Path USAGE = Util.DIR.resolve("usage");
    /** Gateway events stored per day at most (count, bytes); beyond that only a counter (a hostile gateway cannot fill the disk). */
    private static String capDay = "";
    private static long lowDiskAt;

    /** One (sanitised) event pulled from the gateway. */
    static void gatewayEvent(JSONObject ev) {
        String name = ev.optString("event", "");
        Notifier.gatewayEvent(ev); // before any cap: the person is told even on a flooded day (its own limits apply)
        synchronized (Audit.class) {
            noteSeen(ev, "gateway"); // alerts see the event even when it is not stored
        }
        if (!overCap(ev)) {
            return;
        }
        if (!logBudget(name) || diskLowCached()) { // bounded per name and minute; none while the disk is low
            store(ev, "gateway");
            return;
        }
        String sev = ev.optString("sev", "info");
        JSONObject f = ev.optJSONObject("f");
        switch (name) {
            case "auth_ok":
                ZimbraLog.security.info("cmd=Auth; account=%s; protocol=jt-zbr-dir; device=%s; ip=%s; tls=%s;", v(f, "account"),
                    v(f, "device"), v(f, "ip"), v(f, "tls"));
                break;
            case "auth_fail":
                ZimbraLog.security.info("cmd=Auth; account=%s; protocol=jt-zbr-dir; ip=%s; error=%s;", v(f, "account"), v(f, "ip"),
                    v(f, "reason"));
                break;
            default:
                break;
        }
        StringBuilder sb = new StringBuilder();
        if (f != null) {
            for (Iterator<?> it = f.keys(); it.hasNext();) {
                String k = Util.logSafe(String.valueOf(it.next()));
                sb.append(' ').append(k).append('=').append(v(f, k));
            }
        }
        String line = String.format("%s: gateway %s%s", JtZbrDirExtension.NAME, Util.logSafe(name), sb);
        if ("crit".equals(sev) || "err".equals(sev)) {
            ZimbraLog.extensions.warn(line);
        } else if ("search".equals(name) || "auth_ok".equals(name)) {
            ZimbraLog.extensions.debug(line);
        } else {
            ZimbraLog.extensions.info(line);
        }
        store(ev, "gateway");
    }

    /** Updates the alert table only (a refusal whose log line was rate-limited still raises its alert). */
    static synchronized void seen(String name, String sev) {
        try {
            noteSeen(new JSONObject().put("ts", System.currentTimeMillis()).put("event", name).put("sev", sev), "zimbra");
        } catch (org.json.JSONException | RuntimeException e) {
            ZimbraLog.extensions.debug("%s: alert table not updated: %s", JtZbrDirExtension.NAME, e.toString()); // nothing to record
        }
    }

    /** An action of the extension itself (password created or revoked, push result, admin change). */
    static void local(String name, String sev, String... kv) {
        try {
            JSONObject f = new JSONObject();
            int cap = name.startsWith("admin_") || name.startsWith("exporter_") ? 2000 : 128;
            for (int i = 0; i + 1 < kv.length; i += 2) {
                f.put(kv[i], Util.logSafe(kv[i + 1], cap));
            }
            JSONObject ev = new JSONObject().put("ts", System.currentTimeMillis()).put("event", name).put("sev", sev).put("f", f);
            StringBuilder sb = new StringBuilder((name.startsWith("admin_") ? "cmd=JtZbrDirAdmin" : "cmd=JtZbrDir") + "; action=" + name + ";");
            for (int i = 0; i + 1 < kv.length; i += 2) {
                sb.append(' ').append(kv[i]).append('=').append(Util.logSafe(kv[i + 1], cap)).append(';');
            }
            if (name.startsWith("cred_") || name.startsWith("admin_") || name.startsWith("reauth_") || name.startsWith("exporter_")) {
                ZimbraLog.security.info(sb.toString());
            }
            if ("crit".equals(sev) || "err".equals(sev) || "warning".equals(sev)) {
                ZimbraLog.extensions.warn("%s: %s", JtZbrDirExtension.NAME, sb);
            } else {
                ZimbraLog.extensions.info("%s: %s", JtZbrDirExtension.NAME, sb);
            }
            store(ev, "zimbra");
        } catch (Exception e) {
            ZimbraLog.extensions.warn("%s: audit failed: %s", JtZbrDirExtension.NAME, e.toString());
        }
    }

    static final long GW_ALL_BYTES = 400L * 1024 * 1024; // all gateway buckets together, UTF-8 bytes a day
    static final int PER_PERSON_OK = 1500;       // successful sign-ins stored per person a day (3 devices x 500)
    static final int PER_PERSON_ACTIVITY = 3000; // searches and quota events stored per person a day
    private static long totalBytes;
    private static boolean reserved;
    private static final java.util.Map<String, Integer> perPerson = new java.util.HashMap<>();
    private static final java.util.Map<String, Integer> perOwnerFail = new java.util.HashMap<>();
    static final java.util.Set<String> CRED_SIGNS = new java.util.HashSet<>(java.util.Arrays.asList("cred_new_ip",
        "cred_multi_location", "conn_revoked"));
    private static final java.util.Set<String> cappedSaid = new java.util.HashSet<>();

    /** Counts a capped event and raises the alert once per class and day. Always false. */
    private static boolean capped(String cls) {
        Stats.inc("gateway_events_capped", 1);
        if (cappedSaid.add(cls)) {
            // Expected on busy days for anonymous traffic (a warning); for any other bucket real events are being lost.
            local("gateway_event_cap", "anonymous".equals(cls) ? "warning" : "crit", "class", cls);
        }
        return false;
    }
    private static String logMinute = "";
    private static final java.util.Map<String, Integer> LOG_USE = new java.util.HashMap<>();

    private static synchronized boolean logBudget(String name) {
        String m = String.valueOf(System.currentTimeMillis() / 60_000L);
        if (!m.equals(logMinute)) {
            logMinute = m;
            LOG_USE.clear();
        }
        int n = LOG_USE.merge(name, 1, Integer::sum);
        int all = LOG_USE.merge("\u0000all", 1, Integer::sum);
        if (n > 1000 || all > 3000) {
            Stats.inc("gateway_log_lines_skipped", 1);
            return false;
        }
        return true;
    }

    /**
     * The daily bucket of every gateway event name (gateway/internal: every Emit and Agg.Add name; the test
     * tests/admin/event_class_test.py checks that none is missing). An unlisted name counts as anonymous.
     *   anonymous - anyone on the internet can cause it (failed guesses, blocks, connection limits, TLS errors)
     *   targeted  - failed guesses against a name that holds address-book passwords (per person 300 a day)
     *   signs     - signs of a stolen or overused password (new network, two places, revocation, per-account summaries)
     *   activity  - what a signed-in credential does (searches, quotas)
     *   important - successful sign-ins (500 per credential a day) and pushes
     *   alert     - alerts and configuration of the gateway itself
     */
    static final java.util.Map<String, String> CLASS_OF = new java.util.HashMap<>();
    static {
        for (String n : new String[] { "auth_fail_aggregated", "ip_blocked_aggregated", "net_wide_failures_aggregated", "auth_busy", "auth_rate", "conn_blocked", "conn_emergency_refused",
            "conn_limit_ip", "conn_limit_net", "conn_limit_total", "conn_ops_limit", "conn_unbound_evicted", "conn_unbound_timeout",
            "ip_blocked", "fail_rate_high", "net_wide_failures", "proxy_header_bad", "push_unauthorized_source", "tls_fail",
            "accept_error" }) {
            CLASS_OF.put(n, "anonymous");
        }
        for (String n : new String[] { "cred_new_ip", "cred_multi_location", "conn_revoked", "auth_ok_aggregated", "search_aggregated",
            "search_rejected_aggregated", "quota_exceeded_aggregated", "auth_cred_rate", "quota_reached",
            // whole address book downloads: at most a few per person a day (gateway limits), never crowded out by searches
            "directory_downloaded", "directory_downloaded_aggregated", "directory_download_refused",
            "directory_download_refused_aggregated", "download_limit_reached" }) {
            CLASS_OF.put(n, "signs");
        }
        for (String n : new String[] { "search", "search_rejected", "quota_80", "quota_exceeded" }) {
            CLASS_OF.put(n, "activity");
        }
        for (String n : new String[] { "auth_ok", "push_ok" }) {
            CLASS_OF.put(n, "important");
        }
        for (String n : new String[] { "push_unauthorized", "push_rejected", "push_peer_refused", "pairing_changed", "cert_updated",
            "cert_loaded", "cert_reload_failed", "cert_rejected", "service_start", "service_stop", "suspended_set", "ip_unblocked", "not_paired" }) {
            CLASS_OF.put(n, "alert");
        }
    }
    /** Per bucket and day: events, UTF-8 bytes (together at most about 450 MB a day). */
    private static final java.util.Map<String, long[]> LIMITS = new java.util.HashMap<>();
    static {
        LIMITS.put("anonymous", new long[] { 100_000, 100L << 20 });
        LIMITS.put("targeted", new long[] { 50_000, 30L << 20 });
        LIMITS.put("signs", new long[] { 200_000, 80L << 20 });
        LIMITS.put("activity", new long[] { 200_000, 100L << 20 });
        LIMITS.put("important", new long[] { 300_000, 120L << 20 });
        LIMITS.put("alert", new long[] { 50_000, 20L << 20 });
    }
    private static final java.util.Map<String, long[]> USED = new java.util.HashMap<>();

    /** The bucket of one gateway event. */
    private static String classOf(JSONObject ev) {
        String n = ev.optString("event");
        if ("auth_fail".equals(n)) {
            JSONObject f = ev.optJSONObject("f");
            String owner = null;
            try {
                owner = f == null ? null : Creds.ownerOf("", f.optString("account"));
            } catch (RuntimeException e) {
                owner = null;
            }
            reserved = false;
            if (owner != null && perOwnerFail.size() < 100_000) {
                int c = perOwnerFail.merge(owner, 1, Integer::sum);
                reserved = c <= 20; // a reserve per holder that floods against others cannot take away
                if (c <= 300) {
                    return "targeted";
                }
            }
            return "anonymous";
        }
        return CLASS_OF.getOrDefault(n, "anonymous");
    }

    /** Who an event is about: the owner account of its credential (or name), else the credential id, else "". */
    private static String ownerKey(JSONObject ev) {
        JSONObject f = ev.optJSONObject("f");
        if (f == null) {
            return "";
        }
        String cred = f.optString("cred");
        try {
            String o = Creds.ownerOf(cred, f.optString("account"));
            if (o != null) {
                return "o:" + o;
            }
        } catch (RuntimeException e) {
            // credentials unreadable now
        }
        if (cred.matches("[0-9a-f]{32}")) {
            return "c:" + cred;
        }
        String acct = f.optString("account").toLowerCase(java.util.Locale.ROOT);
        return acct.isEmpty() ? "" : "a:" + acct; // never one shared key for everyone that cannot be mapped
    }

    /** Counts one more event of this person and kind; false (only counted, one notice a day) over the limit. */
    private static boolean perPersonOk(String kind, String who, int limit) {
        if (perPerson.size() >= 300_000 && !perPerson.containsKey(kind + who)) {
            Stats.inc("gateway_events_capped", 1);
            return false;
        }
        int c = perPerson.merge(kind + who, 1, Integer::sum);
        if (c == limit + 1) {
            local("gateway_cred_busy", "notice", "kind", kind, "who", who);
        }
        if (c > limit) {
            Stats.inc("gateway_events_capped", 1);
            return false;
        }
        return true;
    }

    private static synchronized boolean overCap(JSONObject ev) {
        String n = ev.optString("event");
        String day = DAY.format(Instant.now());
        if (!day.equals(capDay)) {
            capDay = day;
            USED.clear();
            perPerson.clear();
            perOwnerFail.clear();
            cappedSaid.clear();
            totalBytes = 0;
        }
        String cls = classOf(ev);
        // One person (all of their credentials, however often renewed) can use only a small share of a bucket.
        if ("auth_ok".equals(n) && !perPersonOk("ok|", ownerKey(ev), PER_PERSON_OK)
            || "activity".equals(cls) && !perPersonOk("act|", ownerKey(ev), PER_PERSON_ACTIVITY)) {
            return false;
        }
        long bytes = ev.toString().getBytes(StandardCharsets.UTF_8).length + 24; // as stored: plus "src" and the line end
        long[] lim = LIMITS.get(cls);
        long[] u = USED.computeIfAbsent(cls, k -> new long[2]);
        boolean reserve = "targeted".equals(cls) && reserved; // the first failures against each holder always count
        if (!reserve && (u[0] + 1 > lim[0] || u[1] + bytes > lim[1])) { // refused events use nothing of any budget
            return capped(cls);
        }
        if (totalBytes + bytes > GW_ALL_BYTES) { // and all buckets together stay under one daily total
            return capped("total");
        }
        u[0]++;
        u[1] += bytes;
        totalBytes += bytes;
        return true;
    }

    private static boolean paused;

    /** True when events are not being stored for lack of disk space (shown as an alert). */
    static synchronized boolean storePaused() {
        boolean low = diskLow(EVENTS);
        paused = low;
        return low;
    }

    private static synchronized boolean diskLowCached() {
        return diskLow(EVENTS);
    }

    private static long diskAt;
    private static boolean diskWas;

    private static boolean diskLow(Path dir) {
        long now = System.currentTimeMillis();
        if (now - diskAt < 30_000L) {
            return diskWas;
        }
        diskAt = now;
        diskWas = diskLow0(dir);
        return diskWas;
    }

    private static boolean diskLow0(Path dir) {
        try {
            java.nio.file.FileStore fs = Files.getFileStore(dir);
            long free = fs.getUsableSpace();
            return free < (2L << 30) || free < fs.getTotalSpace() / 20;
        } catch (Exception e) {
            return false;
        }
    }

    private static synchronized void store(JSONObject ev, String source) {
        noteSeen(ev, source);
        try {
            Util.ensureDir(EVENTS);
            if (diskLow(EVENTS)) { // never fill the Zimbra volume
                if (System.currentTimeMillis() - lowDiskAt > 3_600_000L) {
                    lowDiskAt = System.currentTimeMillis();
                    ZimbraLog.extensions.warn("%s: disk space low: events are not stored", JtZbrDirExtension.NAME);
                    Stats.inc("event_store_paused", 1);
                    paused = true;
                }
                return;
            }
            if (USER_EVENTS.contains(ev.optString("event"))) {
                // One small file per account that owns address-book passwords (by zimbraId: never created for names
                // someone typed, and never inherited by a later owner of the same address). Only what the user sees.
                JSONObject f = ev.optJSONObject("f");
                String owner = null;
                try {
                    owner = f == null ? null : Creds.ownerOf(f.optString("cred"), f.optString("account"));
                } catch (RuntimeException e) {
                    owner = null; // credentials unreadable now: the main event is still stored
                }
                if (owner != null) {
                    try {
                        storeUsage(owner, ev, f);
                    } catch (Exception e) {
                        Stats.inc("usage_store_failed", 1); // never costs the main event
                    }
                }
            }
            JSONObject c = new JSONObject(ev.toString()).put("src", source);
            Path p = Util.safeChild(EVENTS, DAY.format(Instant.ofEpochMilli(ev.optLong("ts", System.currentTimeMillis()))) + ".jsonl");
            if (!Files.exists(p)) {
                Files.createFile(p, PosixFilePermissions.asFileAttribute(Util.perm600()));
            }
            try (OutputStream os = Files.newOutputStream(p, StandardOpenOption.APPEND)) {
                os.write((c.toString() + "\n").getBytes(StandardCharsets.UTF_8));
            }
        } catch (Exception e) {
            ZimbraLog.extensions.warn("%s: cannot store event: %s", JtZbrDirExtension.NAME, e.toString());
        }
    }

    private static void append(Path p, JSONObject o) throws IOException {
        if (!Files.exists(p)) {
            Files.createFile(p, PosixFilePermissions.asFileAttribute(Util.perm600()));
        }
        try (OutputStream os = Files.newOutputStream(p, StandardOpenOption.APPEND)) {
            os.write((o.toString() + "\n").getBytes(StandardCharsets.UTF_8));
        }
    }

    /** Deletes event files older than KEEP_DAYS. */
    static void prune() {
        pruneUsage();
        pruneDir(EVENTS, KEEP_DAYS);
        pruneSize(EVENTS, EVENTS_MAX_BYTES);
    }

    /** The event files together stay under this size: the oldest days go first. */
    static final long EVENTS_MAX_BYTES = 20L << 30;

    private static void pruneSize(Path dir, long max) {
        List<Path> files = new ArrayList<>();
        long total = 0;
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(dir, "*.jsonl")) {
            for (Path p : ds) {
                files.add(p);
                total += Files.size(p);
            }
            Collections.sort(files); // day names sort oldest first
            for (int i = 0; total > max && i < files.size() - 1; i++) { // today's file stays
                total -= Files.size(files.get(i));
                Files.deleteIfExists(files.get(i));
            }
        } catch (IOException e) {
            // nothing to prune
        }
    }

    /** Deletes usage files untouched for 31 days. */
    private static void pruneUsage() {
        long cut = System.currentTimeMillis() - 31 * 86_400_000L;
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(USAGE, "*.jsonl")) {
            for (Path p : ds) {
                if (Files.getLastModifiedTime(p).toMillis() < cut) {
                    Files.deleteIfExists(p);
                }
            }
        } catch (IOException e) {
            // no usage directory yet
        }
    }

    private static void pruneDir(Path dir, int keepDays) {
        String cut = DAY.format(Instant.now().minusSeconds(keepDays * 86400L));
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(dir, "*.jsonl")) {
            for (Path p : ds) {
                Path fn = p.getFileName();
                String n = fn == null ? "" : fn.toString(); // never null for a directory entry; "" is skipped
                if (n.length() == 14 && n.substring(0, 8).compareTo(cut) < 0) {
                    Files.deleteIfExists(p);
                }
            }
        } catch (IOException e) {
            // directory missing: nothing to prune
        }
    }

    /**
     * Newest-first events of the last days, filtered: q matches account, ip or device (substring), names limits the
     * event names (null = all), account limits to one account exactly. At most max results.
     */
    static JSONArray query(int days, String q, List<String> names, String account, int max) {
        return query(EVENTS, days, q, names, account, max);
    }

    static final long USAGE_MAX = 256 * 1024;

    /**
     * One account's usage: successes and new-network sign-ins in one file, failures in another, so failed binds
     * against someone's address cannot push the signs of a stolen password out of that person's view.
     */
    private static void storeUsage(String owner, JSONObject ev, JSONObject f) throws Exception {
        Util.ensureDir(USAGE);
        String name = ev.optString("event");
        // Refused downloads are kept with the failures: repeated refusals cannot push sign-ins out of the view.
        boolean fail = "auth_fail".equals(name) || "directory_download_refused".equals(name);
        String kind = fail ? "f" : CRED_SIGNS.contains(name) ? "s" : "a";
        Path up = Util.safeChild(USAGE, kind + usageFile(owner).substring(1));
        JSONObject u = new JSONObject().put("ts", ev.optLong("ts")).put("event", name)
            .put("ip", Util.logSafe(f.optString("ip"), 64)).put("device", Util.logSafe(f.optString("device"), 64));
        if (fail || "directory_downloaded".equals(name)) {
            String r = Util.logSafe(f.optString("reason"), 32);
            if (!r.isEmpty()) {
                u.put("reason", r);
            }
        }
        if ("directory_downloaded".equals(name) && f.optString("count").matches("^[0-9]{1,7}$")) {
            u.put("count", Long.parseLong(f.optString("count")));
        }
        append(up, u);
        if (Files.size(up) > USAGE_MAX) {
            trimUsage(up);
        }
    }

    static String usageFile(String accountId) {
        return "a-" + Util.hex(Util.sha256(accountId.getBytes(StandardCharsets.UTF_8))).substring(0, 24) + ".jsonl";
    }

    /** Reads lines leniently (a torn write never makes a usage file unreadable or untrimmable). */
    private static List<String> readLenient(Path p) throws IOException {
        String all = StandardCharsets.UTF_8.newDecoder().onMalformedInput(java.nio.charset.CodingErrorAction.REPLACE)
            .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPLACE).decode(java.nio.ByteBuffer.wrap(Files.readAllBytes(p))).toString();
        List<String> out = new ArrayList<>();
        for (String l : all.split("\n")) {
            if (!l.isEmpty()) {
                out.add(l);
            }
        }
        return out;
    }

    /** Cuts one usage file to the last 30 days and about half its limit in bytes (so it runs rarely). */
    private static void trimUsage(Path p) throws IOException {
        List<String> lines = readLenient(p);
        long cut = System.currentTimeMillis() - 30 * 86_400_000L;
        List<String> keep = new ArrayList<>();
        long bytes = 0;
        int from = lines.size();
        while (from > 0 && bytes + lines.get(from - 1).getBytes(StandardCharsets.UTF_8).length + 1 <= USAGE_MAX / 2) {
            bytes += lines.get(--from).getBytes(StandardCharsets.UTF_8).length + 1;
        }
        for (int i = from; i < lines.size(); i++) {
            try {
                if (new JSONObject(lines.get(i)).optLong("ts") >= cut) {
                    keep.add(lines.get(i));
                }
            } catch (Exception e) {
                // dropped
            }
        }
        Util.writeAtomic(p, (String.join("\n", keep) + (keep.isEmpty() ? "" : "\n")).getBytes(StandardCharsets.UTF_8));
    }

    /** A user's own sign-in events of the last days (by zimbraId): newest successes and newest failures, each limited. */
    static JSONArray usage(String accountId, int days, int max) {
        List<JSONObject> out = new ArrayList<>();
        long cut = System.currentTimeMillis() - days * 86_400_000L;
        String name = usageFile(accountId);
        // Signs of a stolen password, successes and failures are kept and shown apart: none can crowd out another.
        int[] lim = { max / 2, max / 4, max - max / 2 - max / 4 };
        String[] files = { name, "f" + name.substring(1), "s" + name.substring(1) };
        for (int k = 0; k < files.length; k++) {
            List<JSONObject> part = new ArrayList<>();
            try {
                Path p = Util.safeChild(USAGE, files[k]);
                if (Files.exists(p)) {
                    for (String line : readLenient(p)) {
                        try {
                            JSONObject e = new JSONObject(line);
                            if (e.optLong("ts") >= cut) {
                                part.add(e);
                            }
                        } catch (Exception ex) {
                            // skip
                        }
                    }
                }
            } catch (IOException e) {
                continue;
            }
            part.sort((x, y) -> Long.compare(y.optLong("ts"), x.optLong("ts")));
            out.addAll(part.size() > lim[k] ? part.subList(0, lim[k]) : part);
        }
        out.sort((x, y) -> Long.compare(y.optLong("ts"), x.optLong("ts")));
        return new JSONArray(out);
    }

    private static final Object QUERY = new Object();

    private static JSONArray query(Path dir, int days, String q, List<String> names, String account, int max) {
        return queryInfo(dir, days, q, names, account, max).optJSONArray("events");
    }

    /** Like query, plus whether the time budget cut the scan short ("partial") and the oldest day it read. */
    static JSONObject queryInfo(int days, String q, List<String> names, String account, int max) {
        return queryInfo(EVENTS, days, q, names, account, max);
    }

    private static JSONObject queryInfo(Path dir, int days, String q, List<String> names, String account, int max) {
        synchronized (QUERY) { // one scan at a time (admin views, alerts, usage)
            String[] oldest = { "" };
            boolean[] partial = { false };
            JSONArray ev = query0(dir, days, q, names, account, max, oldest, partial);
            try {
                return new JSONObject().put("events", ev).put("partial", partial[0]).put("oldest_day", oldest[0]);
            } catch (Exception e) {
                return new JSONObject();
            }
        }
    }

    /** Raw-line prefilter: a line can only match when it contains the (escaped-free) search texts at all. */
    private static boolean rawMatch(String line, String needle, String qn) {
        String l = line.toLowerCase(java.util.Locale.ROOT);
        return (needle == null || l.contains(needle) || !needle.matches("[a-z0-9@._:-]+"))
            && (qn == null || l.contains(qn) || !qn.matches("[a-z0-9@._:-]+"));
    }

    private static JSONArray query0(Path dir, int days, String q, List<String> names, String account, int max, String[] oldest,
        boolean[] partial) {
        long budgetEnd = System.currentTimeMillis() + 20_000L;
        List<JSONObject> out = new ArrayList<>();
        long cut = System.currentTimeMillis() - days * 86400_000L;
        List<Path> files = new ArrayList<>();
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(dir, "*.jsonl")) {
            for (Path p : ds) {
                files.add(p);
            }
        } catch (IOException e) {
            return new JSONArray();
        }
        Collections.sort(files, Collections.reverseOrder());
        for (Path p : files) {
            if (out.size() >= max) {
                break;
            }
            Path fn = p.getFileName();
            if (fn == null) {
                continue; // never for a directory entry
            }
            String n = fn.toString();
            if (n.length() == 14 && n.substring(0, 8).compareTo(DAY.format(Instant.ofEpochMilli(cut))) < 0) {
                break;
            }
            if (System.currentTimeMillis() > budgetEnd) {
                partial[0] = true; // a scan has a time budget: the newest days are shown, and the answer says so
                break;
            }
            oldest[0] = n.length() >= 8 ? n.substring(0, 8) : n;
            java.util.ArrayDeque<JSONObject> day = new java.util.ArrayDeque<>();
            // Lenient decoding: one torn write never hides the rest of a day.
            try (BufferedReader r = new BufferedReader(new java.io.InputStreamReader(Files.newInputStream(p),
                StandardCharsets.UTF_8.newDecoder().onMalformedInput(java.nio.charset.CodingErrorAction.REPLACE)
                    .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPLACE)))) {
                String line;
                String needle = account == null ? null : account.toLowerCase(java.util.Locale.ROOT);
                String qn = q == null || q.isEmpty() ? null : q.toLowerCase(java.util.Locale.ROOT);
                int lines = 0;
                while ((line = r.readLine()) != null) {
                    if ((++lines & 4095) == 0 && System.currentTimeMillis() > budgetEnd) {
                        partial[0] = true; // also within one (possibly huge) day file
                        break;
                    }
                    if ((needle != null || qn != null) && !rawMatch(line, needle, qn)) {
                        continue; // cheap filter before parsing
                    }
                    if (names != null) {
                        boolean any = false;
                        for (String nm : names) {
                            if (line.contains("\"event\":\"" + nm + "\"")) {
                                any = true;
                                break;
                            }
                        }
                        if (!any) {
                            continue;
                        }
                    }
                    try {
                        JSONObject e = new JSONObject(line);
                        if (e.optLong("ts") < cut) {
                            continue;
                        }
                        if (names != null && !names.contains(e.optString("event"))) {
                            continue;
                        }
                        JSONObject f = e.optJSONObject("f");
                        if (account != null && (f == null || !account.equalsIgnoreCase(f.optString("account")))) {
                            continue;
                        }
                        if (q != null && !q.isEmpty()) {
                            String hay = (f == null ? "" : f.toString()).toLowerCase(java.util.Locale.ROOT);
                            if (!hay.contains(q.toLowerCase(java.util.Locale.ROOT))) {
                                continue;
                            }
                        }
                        day.addLast(e);
                        if (day.size() > max) {
                            day.removeFirst(); // keep only the newest max of the day
                        }
                    } catch (Exception ex) {
                        // skip a broken line
                    }
                }
            } catch (IOException e) {
                continue;
            }
            for (java.util.Iterator<JSONObject> it = day.descendingIterator(); it.hasNext();) {
                JSONObject e = it.next();
                if (out.size() >= max) {
                    break;
                }
                out.add(e);
            }
        }
        // Newest first by event time (files are per day; within a day the gateway's and our own events interleave).
        out.sort((x, y) -> Long.compare(y.optLong("ts"), x.optLong("ts")));
        return new JSONArray(out);
    }
}
