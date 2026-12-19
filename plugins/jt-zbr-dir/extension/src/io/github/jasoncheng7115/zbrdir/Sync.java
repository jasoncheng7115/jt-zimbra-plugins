package io.github.jasoncheng7115.zbrdir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

import org.json.JSONArray;
import org.json.JSONObject;

import com.zimbra.common.util.ZimbraLog;
import com.zimbra.cs.account.Account;
import com.zimbra.cs.account.Provisioning;
import com.zimbra.cs.account.Server;

/**
 * Background work on the push server (SPEC 3.3, 3.5): every minute pull events and statistics from the gateway, and
 * push the policy, the directory and the credentials when they changed (the directory at least every
 * push_interval_min, everything at least every 6 hours, and at once when the gateway's counts differ from ours, for
 * example after it was rebuilt). Safety valve (SPEC 3.2 item 5) before every snapshot.
 *
 * Everything that comes back from the gateway is treated as hostile: replies are size-capped by {@link Gateway},
 * events and health are reduced to known fields with checked values before they are stored or logged.
 */
final class Sync {

    static final Path OWNERS = Util.DIR.resolve("owners.json");
    static final Path ELIGIBLE = Util.DIR.resolve("eligible.json");
    static final long FULL_PUSH_MS = 6 * 3_600_000L;
    private static ScheduledExecutorService exec;
    /** Serialises pushes; servlet threads only try it briefly and never wait on a slow gateway. */
    private static final ReentrantLock PUSH = new ReentrantLock();
    private static final ReentrantLock PULL = new ReentrantLock();
    private static volatile Set<String> eligible;

    private Sync() {
    }

    static synchronized void start() {
        if (exec != null) {
            return;
        }
        JSONObject e = Util.readJson(ELIGIBLE);
        if (e != null) {
            Set<String> s = new HashSet<>(Settings.strings(e.optJSONArray("ids")));
            eligible = s;
        }
        exec = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "jt-zbr-dir-sync");
            t.setDaemon(true);
            return t;
        });
        exec.scheduleWithFixedDelay(Sync::tick, 30, 60, TimeUnit.SECONDS);
    }

    static synchronized void stop() {
        if (exec != null) {
            exec.shutdownNow();
            exec = null;
        }
        USER_PUSH.shutdownNow();
    }

    /** One thread, at most 2 waiting: each push sends the whole credential set, so more would add nothing. */
    private static final java.util.concurrent.ThreadPoolExecutor USER_PUSH = new java.util.concurrent.ThreadPoolExecutor(1, 1,
        0L, TimeUnit.MILLISECONDS, new java.util.concurrent.ArrayBlockingQueue<>(2), r -> {
            Thread t = new Thread(r, "jt-zbr-dir-user-push");
            t.setDaemon(true);
            return t;
        });

    /**
     * {@link #pushCreds()} for a user's create or revoke: waits at most 8 s, so the answer (with a generated password
     * shown once) reaches the user within the zimlet's time limit, also through a forwarding server. A slower push
     * goes on in the background; the answer then says "not pushed yet" and the sync thread retries any failure.
     */
    static String pushCredsQuick() {
        java.util.concurrent.Future<String> f;
        try {
            f = USER_PUSH.submit(Sync::pushCreds);
        } catch (java.util.concurrent.RejectedExecutionException e) {
            State.put("cred_dirty", true);
            kick();
            return "busy";
        }
        try {
            return f.get(8, TimeUnit.SECONDS);
        } catch (java.util.concurrent.TimeoutException e) {
            return "slow"; // still running: not cancelled, its result is recorded as usual
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return "error";
        } catch (Exception e) {
            return "error";
        }
    }

    /** Runs a push cycle soon, out of schedule (settings saved, safety valve confirmed, push retry). */
    static void kick() {
        ScheduledExecutorService e = exec;
        // At most one forced cycle waits at a time: back-to-back kicks (imports, saves) are coalesced.
        if (e != null && KICKED.compareAndSet(false, true)) {
            e.execute(() -> {
                KICKED.set(false);
                pushCycle(true);
            });
        }
    }

    private static volatile long pruneAt;
    private static final java.util.concurrent.atomic.AtomicBoolean KICKED = new java.util.concurrent.atomic.AtomicBoolean();
    private static Map<String, String> ownersCache;
    private static long ownersMtime = -1;

    /**
     * True when this mailbox server is the one that pushes (SPEC 3.1: one designated server). With no push_server set,
     * only a single-server installation counts as configured.
     */
    static boolean isPushServer() {
        try {
            Provisioning prov = Provisioning.getInstance();
            String ps = Settings.get().pushServer();
            if (ps.isEmpty()) {
                List<Server> mbs = prov.getAllServers(Provisioning.SERVICE_MAILBOX);
                return mbs.size() <= 1;
            }
            return ps.equalsIgnoreCase(prov.getLocalServer().getName());
        } catch (Exception e) {
            return false;
        }
    }

    private static void tick() {
        try {
            Stats.flush();
            Audit.flush();
            Browse.expire(); // the admin console's cached directory build does not outlive its 60 s
            if (System.currentTimeMillis() - pruneAt > 3_600_000L) { // every server prunes its own event files
                pruneAt = System.currentTimeMillis();
                Audit.prune();
            }
            if (!isPushServer()) {
                return;
            }
            Forward.refreshPeersSoon(); // addresses of the servers that forward the zimlet calls here
            // Every cycle, whatever the gateway answers: an unwritten revocation is retried and alerted.
            if (!Creds.retrySave() && DeniedLog.due("credsave", DeniedLog.IMPORT)) {
                Audit.local("cred_save_failed", "crit", "file", "credentials.json");
            }
            // Each step on its own: a failure (even an Error) in one never skips the others.
            // (Errors too: a stack overflow in one step must not skip the revocation path. Out of memory is
            // rethrown after the other steps had their chance and only logged below: the schedule must go on, or
            // revocations would stop for good.)
            Throwable fatal = null;
            try {
                pullLocked(0);
            } catch (Throwable t) {
                ZimbraLog.extensions.warn("%s: pull failed: %s", JtZbrDirExtension.NAME, t.toString());
                fatal = t instanceof OutOfMemoryError ? t : null;
            }
            try {
                pushCycle(false);
            } catch (Throwable t) {
                ZimbraLog.extensions.warn("%s: push failed: %s", JtZbrDirExtension.NAME, t.toString());
                fatal = fatal == null && t instanceof OutOfMemoryError ? t : fatal;
            }
            Notifier.tick(); // last, and it never waits for SMTP (mails are sent on their own thread)
            if (fatal != null) {
                throw fatal;
            }
            if (System.currentTimeMillis() - State.getLong("pruned_at", 0) > 3_600_000L) {
                Audit.prune();
                State.put("pruned_at", System.currentTimeMillis());
            }
        } catch (Throwable t) {
            ZimbraLog.extensions.warn("%s: sync failed: %s", JtZbrDirExtension.NAME, t.toString());
        }
    }

    // ---- pull ----

    /** One pull now (admin "test"); false when another pull is running. */
    static boolean pullNow() throws Exception {
        return pullLocked(5);
    }

    private static boolean pullLocked(int waitSec) throws Exception {
        if (!PULL.tryLock(waitSec, TimeUnit.SECONDS)) {
            return false;
        }
        try {
            pull();
            return true;
        } finally {
            PULL.unlock();
        }
    }

    private static void pull() throws Exception {
        if (State.copy().optBoolean("event_adopt", false)) {
            // After a state reset: start at the gateway's current event, never replay days of old events (stale
            // notices would crowd out new ones). The gateway keeps its own event log for that period.
            Gateway.Result r = Gateway.pull(new JSONObject().put("events_after", Long.MAX_VALUE / 2).put("limit", 1)
                .put("stats_since", Long.MAX_VALUE / 2));
            long me = r.ok() ? r.body.optLong("max_event", -1) : -1;
            if (me < 0 || me >= 1L << 53) {
                if (State.getLong("pull_fail_since", 0) == 0) {
                    State.put("pull_fail_since", System.currentTimeMillis());
                }
                State.put("pull_error", r.ok() ? "bad_response" : r.error());
                if (System.currentTimeMillis() - State.getLong("state_reset_at", 0) < 6 * 3_600_000L) {
                    return; // tried again next cycle
                }
                State.remove("event_adopt"); // not for ever: after 6 hours the normal pull goes on from where it is
                return;
            }
            State.put("event_cursor", me);
            State.remove("event_adopt");
            Audit.local("state_reset_events_skipped", "warning", "max_event", String.valueOf(me));
        }
        for (int round = 0; round < 4; round++) {
            long cursor = State.getLong("event_cursor", 0);
            JSONObject req = new JSONObject().put("events_after", cursor).put("limit", Gateway.PULL_LIMIT)
                .put("stats_since", Math.max(0, State.getLong("gw_hour_max", 0) - 3600));
            Gateway.Result r = Gateway.pull(req);
            long now = System.currentTimeMillis();
            if (!r.ok()) {
                if (State.getLong("pull_fail_since", 0) == 0) {
                    State.put("pull_fail_since", now);
                }
                State.put("pull_error", r.error());
                return;
            }
            // The health part on its own: a bad one never stops the events (and is never taken as "pull ok").
            JSONObject h;
            try {
                h = Health.clean(r.body.optJSONObject("health"));
            } catch (OutOfMemoryError e) {
                throw e;
            } catch (Throwable t) {
                ZimbraLog.extensions.warn("%s: gateway health refused: %s", JtZbrDirExtension.NAME, t.toString());
                h = new JSONObject();
            }
            State.put("health", h);
            if (h.has("time")) {
                State.put("skew_sec", h.optLong("time") - now / 1000);
            }
            JSONArray evs = r.body.optJSONArray("events");
            long last = cursor;
            long lastTs = 0;
            Map<String, Object[]> used = new HashMap<>();
            int n = evs == null ? 0 : Math.min(evs.length(), Gateway.PULL_LIMIT);
            for (int i = 0; i < n; i++) {
                JSONObject raw = evs.optJSONObject(i);
                long id = raw == null ? 0 : raw.optLong("id");
                if (id <= last) {
                    continue; // ids must increase; anything else is skipped
                }
                last = id;
                JSONObject ev = Audit.sanitizeGatewayEvent(raw, now);
                if (ev == null) {
                    continue;
                }
                lastTs = ev.optLong("ts");
                Audit.gatewayEvent(ev);
                if ("auth_ok".equals(ev.optString("event"))) {
                    JSONObject f = ev.optJSONObject("f");
                    if (f != null && f.optString("cred").matches("^[0-9a-f]{32}$")) {
                        used.put(f.optString("cred"), new Object[] { ev.optLong("ts") / 1000, f.optString("ip") });
                    }
                }
            }
            Creds.markUsed(used);
            JSONArray st = r.body.optJSONArray("stats");
            if (st != null) {
                long max = Stats.mergeGateway(st);
                if (max > State.getLong("gw_hour_max", 0)) {
                    State.put("gw_hour_max", max);
                }
            }
            long maxEvent = r.body.optLong("max_event");
            if (last > cursor) {
                State.put("event_cursor", last);
            } else if (maxEvent >= 0 && maxEvent < cursor) {
                // The gateway was rebuilt and its event ids restarted: follow it.
                State.put("event_cursor", maxEvent);
            }
            State.put("pull_lag_ms", lastTs == 0 ? 0 : Math.max(0, now - lastTs));
            // Only a round that went through counts as a successful pull (the alerts rely on it).
            State.remove("pull_fail_since");
            State.remove("pull_error");
            State.put("pull_ok_at", now);
            if (last >= maxEvent || n == 0) {
                return;
            }
        }
    }

    // ---- push ----

    /** The gateway's limits (dir.MaxEntries, 64 MB unzipped) with a margin. */
    static final int MAX_SNAPSHOT_ENTRIES = 100_000;
    static final long MAX_SNAPSHOT_BYTES = 48L << 20;
    static final int MAX_SNAPSHOT_OUS = 50_000;      // the gateway's dir.MaxOUs
    static final int MAX_VALUES_PER_ENTRY = 32;      // the gateway's dir.MaxValuesPerEntry
    static final int MAX_PATH_BYTES = 1024;          // the gateway's dir.MaxPathBytes (UTF-8 bytes of all OU names)

    /** Drops the deepest OU levels until the path fits MAX_PATH_BYTES (the person stays, in a higher OU). */
    static void trimPath(JSONObject e) {
        JSONArray p = e.optJSONArray("path");
        if (p == null) {
            return;
        }
        int n = 0;
        int keep = 0;
        for (int i = 0; i < p.length(); i++) {
            n += p.optString(i).getBytes(StandardCharsets.UTF_8).length;
            if (n > MAX_PATH_BYTES) {
                break;
            }
            keep = i + 1;
        }
        if (keep < p.length()) {
            JSONArray q = new JSONArray();
            for (int i = 0; i < keep; i++) {
                q.put(p.optString(i));
            }
            try {
                e.put("path", q);
            } catch (Exception ex) {
                // cannot happen for a string key
            }
        }
    }

    /** Keeps at most MAX_VALUES_PER_ENTRY attribute values in one entry (the first ones of each attribute first). */
    static void trimValues(JSONObject e) {
        JSONObject a = e.optJSONObject("attrs");
        if (a == null) {
            return;
        }
        int total = 0;
        java.util.List<String> keys = new ArrayList<>();
        for (Iterator<?> it = a.keys(); it.hasNext();) {
            keys.add(String.valueOf(it.next()));
        }
        Collections.sort(keys);
        for (String k : keys) {
            total += a.optJSONArray(k) == null ? 0 : a.optJSONArray(k).length();
        }
        if (total <= MAX_VALUES_PER_ENTRY) {
            return;
        }
        int room = MAX_VALUES_PER_ENTRY;
        try {
            for (String k : keys) { // one value each first (names, mail), then the rest while there is room
                JSONArray v = a.optJSONArray(k);
                if (v != null && v.length() > 0) {
                    room--;
                }
            }
            for (String k : keys) {
                JSONArray v = a.optJSONArray(k);
                if (v == null || v.length() == 0) {
                    continue;
                }
                JSONArray keep = new JSONArray().put(v.get(0));
                for (int i = 1; i < v.length() && room > 0; i++, room--) {
                    keep.put(v.get(i));
                }
                a.put(k, keep);
            }
        } catch (Exception ex) {
            // leave it: the gateway refuses it and the push reports the error
        }
    }

    private static String hash(String s) {
        return Util.hex(Util.sha256(s.getBytes(StandardCharsets.UTF_8)));
    }

    /** Owners map (zimbraId -> published id) of the last snapshot the gateway accepted. */
    /** Since when owners.json cannot be read with nothing cached (0 = fine): a critical alert. */
    static volatile long ownersBadSince;
    /** After this long with the password file unreadable, an empty credential list is pushed (revocations first). */
    static final long FAIL_CLOSED_MS = 10 * 60_000L;

    static synchronized Map<String, String> owners() {
        long mt = -2;
        try {
            mt = java.nio.file.Files.getLastModifiedTime(OWNERS).toMillis();
        } catch (Exception e) {
            mt = -2;
        }
        if (ownersCache != null && mt == ownersMtime) {
            return ownersCache; // read-only for callers
        }
        Map<String, String> m = new HashMap<>();
        JSONObject j;
        try {
            j = Util.readJsonStrict(OWNERS);
        } catch (java.io.IOException e) {
            // Cannot read it now: keep what we had (or fail this cycle), never an empty map that drops every password.
            if (ownersCache != null) {
                return ownersCache;
            }
            if (ownersBadSince == 0) {
                ownersBadSince = System.currentTimeMillis();
            }
            throw new IllegalStateException("owners.json cannot be read now", e);
        }
        ownersBadSince = 0;
        if (j != null) {
            for (Iterator<?> it = j.keys(); it.hasNext();) {
                String k = String.valueOf(it.next());
                m.put(k, j.optString(k));
            }
        }
        ownersCache = java.util.Collections.unmodifiableMap(m);
        ownersMtime = mt;
        return ownersCache;
    }

    private static JSONObject credsMessage() throws Exception {
        List<String> skipped = new ArrayList<>();
        Set<String> el = eligible;
        { // narrow to accounts that are active and visible right now (also before the first directory build); hidden ones
          // only while sign-in for hidden accounts is allowed (turning it off stops their passwords at the next push)
            Set<String> live = new HashSet<>();
            Provisioning prov = Provisioning.getInstance();
            boolean allowHidden = Settings.get().allowHidden();
            for (String id : Creds.accounts()) {
                if (el != null && !el.contains(id)) {
                    continue;
                }
                try {
                    Account a = prov.getAccountById(id);
                    if (a != null && Provisioning.ACCOUNT_STATUS_ACTIVE.equals(a.getAccountStatus(prov))
                        && liveOwner(a.getBooleanAttr("zimbraHideInGal", false), allowHidden)) {
                        live.add(id);
                    }
                } catch (Exception e) {
                    // left out: removing a password is always the safe side
                }
            }
            el = live;
        }
        JSONObject c = Creds.forGateway(owners(), el, skipped);
        if (!skipped.isEmpty()) {
            Audit.local("cred_skipped", "warning", "count", String.valueOf(skipped.size()), "first", skipped.get(0));
        }
        return c;
    }

    /** Whether an active account's passwords may go to the gateway now, by its GAL visibility (pure, unit-tested). */
    static boolean liveOwner(boolean hiddenInGal, boolean allowHidden) {
        return !hiddenInGal || allowHidden;
    }

    /**
     * The snapshot body: the published entries and, when there are any, the sign-in only accounts in their own list
     * (PROTOCOL 3.2.1), both in id order. Without sign-in only accounts the body is exactly the old one.
     */
    static JSONObject snapshotBody(List<JSONObject> entriesById, List<JSONObject> signinById, boolean confirmed) throws Exception {
        JSONObject snap = new JSONObject().put("entries", new JSONArray(entriesById));
        if (!signinById.isEmpty()) {
            snap.put("signin", new JSONArray(signinById));
        }
        if (confirmed) {
            snap.put("confirmed", true);
        }
        return snap;
    }

    /** Sorts entries by id (the order of the snapshot and of its hash). */
    static List<JSONObject> byId(List<JSONObject> in) {
        List<JSONObject> out = new ArrayList<>(in);
        Collections.sort(out, (a, b) -> a.optString("id").compareTo(b.optString("id")));
        return out;
    }

    /**
     * Pushes the credential set now (after a create or revoke). Returns null when the gateway took it, otherwise an
     * error code; on any failure the push is retried by the sync thread within a minute.
     */
    static String pushCreds() {
        boolean locked = false;
        try {
            locked = PUSH.tryLock(10, TimeUnit.SECONDS);
            if (!locked) {
                State.put("cred_dirty", true);
                kick();
                return "busy";
            }
            JSONObject c = credsMessage();
            Gateway.Result r = Gateway.push("credentials", c);
            if (r.ok()) {
                State.put("cred_hash", hash(c.toString()));
                State.put("cred_count", c.getJSONArray("creds").length());
                State.remove("cred_dirty");
                Stats.inc("push_ok", 1);
                return null;
            }
            State.put("cred_dirty", true);
            Stats.inc("push_fail", 1);
            Audit.local("push_failed", "warning", "kind", "credentials", "error", r.error());
            return r.error();
        } catch (Exception e) {
            State.put("cred_dirty", true);
            return "error";
        } finally {
            if (locked) {
                PUSH.unlock();
            }
        }
    }

    static void pushCycle(boolean force) {
        try {
            if (!PUSH.tryLock(60, TimeUnit.SECONDS)) {
                return;
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return;
        }
        try {
            Settings st = Settings.get();
            if (st.gatewayUrl().isEmpty()) {
                return;
            }
            Keys keys = Keys.get();
            long now = System.currentTimeMillis();
            // A full push is tried at most every 15 minutes while it keeps failing (not rebuilt every cycle).
            boolean full = now - State.getLong("full_push_at", 0) >= FULL_PUSH_MS && now - State.getLong("full_try_at", 0) >= 15 * 60_000L;
            if (full) {
                State.put("full_try_at", now);
            }
            // Revocations first: a waiting credential change goes out before the (possibly slow) snapshot push. The
            // gateway still has the previous snapshot, and a revocation only removes, so this is safe; step 3
            // pushes again after a new snapshot.
            if (State.copy().optBoolean("cred_dirty", false)) {
                try {
                    JSONObject c0 = credsMessage();
                    if (push("credentials", c0, null)) {
                        State.put("cred_hash", hash(c0.toString()));
                        State.put("cred_count", c0.getJSONArray("creds").length());
                        State.remove("cred_dirty");
                    }
                } catch (RuntimeException e) {
                    ZimbraLog.extensions.warn("%s: early credentials push failed: %s", JtZbrDirExtension.NAME, e.toString());
                }
            }
            JSONObject h = State.getObject("health");
            boolean credMismatch = h != null && h.has("creds") && State.copy().has("cred_count")
                && h.optLong("creds") != State.getLong("cred_count", -1);
            boolean snapMismatch = h != null && h.has("entries") && State.copy().has("snap_count")
                && (h.optLong("entries") != State.getLong("snap_count", -1)
                    || h.has("signin") && State.copy().has("snap_signin") && h.optLong("signin") != State.getLong("snap_signin", -1));
            if (credMismatch || snapMismatch) {
                Audit.local("gateway_out_of_sync", "warning", "entries", String.valueOf(h.optLong("entries")), "creds",
                    String.valueOf(h.optLong("creds")));
                State.remove("cfg_hash"); // a rebuilt or re-paired gateway needs its policy before anything else
            }
            boolean okAll = true;

            // 1. policy
            boolean cfgOk = true;
            try {
                JSONObject cfg = st.gatewayConfig();
                String ch = hash(cfg.toString() + "|" + st.gatewayUrl()); // a new gateway address pushes the policy again
                // A gateway that took the policy without the download keys is asked again when its version changes.
                if (downloadUnsupported() && legacyChanged()) {
                    State.remove("cfg_hash");
                }
                if (full || !ch.equals(State.getString("cfg_hash", ""))) {
                    if (pushConfig(cfg)) {
                        State.put("cfg_hash", ch);
                    } else {
                        cfgOk = false;
                        okAll = false;
                    }
                }
            } catch (Exception e) {
                cfgOk = false;
                okAll = false;
                ZimbraLog.extensions.warn("%s: config step failed: %s", JtZbrDirExtension.NAME, e.toString());
            }

            // 2. directory: built (and eligibility and inactive accounts updated) whatever happened above; only the
            //    snapshot push waits for the policy, because the gateway checks entries against it.
            long last = State.getLong("snap_at", 0);
            boolean due = force || full || snapMismatch || now - last >= st.pushIntervalMin() * 60_000L;
            try {
            if (due) {
                Directory.Result d = Directory.build(st, keys);
                Set<String> el = new HashSet<>(d.entryByAccountId.keySet());
                eligible = el;
                Util.writeJson(ELIGIBLE, new JSONObject().put("ids", new JSONArray(el)));
                revokeInactive();
                List<JSONObject> es = byId(d.entries);
                List<JSONObject> si = byId(d.signin);
                // Size first, entry by entry (never one huge string): over the gateway's limits nothing is pushed.
                java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-256");
                long bytes = 2;
                java.security.MessageDigest ouMd = java.security.MessageDigest.getInstance("SHA-256");
                java.util.Set<Long> ous = new HashSet<>(); // chained 64-bit hashes of the path prefixes (not the strings)
                for (JSONObject e : es) {
                    trimValues(e); // the gateway refuses an entry with more than 32 values in all (and the snapshot with it)
                    trimPath(e);   // and an OU path longer than 1024 bytes
                    JSONArray path = e.optJSONArray("path");
                    byte[] pk = new byte[0];
                    for (int i = 0; path != null && i < path.length() && ous.size() <= MAX_SNAPSHOT_OUS; i++) {
                        ouMd.update(pk);
                        ouMd.update(path.optString(i).getBytes(StandardCharsets.UTF_8));
                        pk = ouMd.digest(); // SHA-256 of (parent, name): no crafted collisions
                        ous.add(java.nio.ByteBuffer.wrap(pk).getLong());
                    }
                    byte[] b = e.toString().getBytes(StandardCharsets.UTF_8);
                    md.update(b);
                    md.update((byte) ',');
                    bytes += b.length + 1;
                }
                // Sign-in only accounts after a marker (none: the hash is the old one, so an upgrade pushes nothing new).
                // They change the hash (a change is pushed) but never the counts the safety valves compare.
                if (!si.isEmpty()) {
                    md.update("|signin|".getBytes(StandardCharsets.UTF_8));
                    bytes += 11;
                }
                for (JSONObject e : si) {
                    byte[] b = e.toString().getBytes(StandardCharsets.UTF_8);
                    md.update(b);
                    md.update((byte) ',');
                    bytes += b.length + 1;
                }
                String sh = Util.hex(md.digest());
                // Too large: only the snapshot push is skipped; inactive-account revocations and the credentials push
                // below still run (they are the revocation retry path).
                boolean tooLarge = es.size() + si.size() > MAX_SNAPSHOT_ENTRIES || bytes > MAX_SNAPSHOT_BYTES
                    || ous.size() > MAX_SNAPSHOT_OUS;
                if (tooLarge) {
                    if (!sh.equals(State.getString("too_large_logged", ""))) {
                        Audit.local("snapshot_too_large", "crit", "entries", String.valueOf(es.size()), "bytes", String.valueOf(bytes));
                        State.put("too_large_logged", sh);
                    }
                    okAll = false;
                }
                boolean daily = now - State.getLong("snap_full_at", 0) >= 86_400_000L;
                State.put("snap_built", new JSONObject().put("at", now).put("count", es.size()).put("signin", si.size())
                    .put("excluded", new JSONObject(d.excluded)).put("rejected", new JSONArray(d.rejected)));
                if (!d.rejected.isEmpty() && !sh.equals(State.getString("rejected_logged", ""))) {
                    Audit.local("data_rejected", "warning", "count", String.valueOf(d.rejected.size()), "first", d.rejected.get(0));
                    State.put("rejected_logged", sh);
                }
                if (cfgOk && !tooLarge && (!sh.equals(State.getString("snap_hash", "")) || daily || full || snapMismatch)) {
                    String hold = safetyValve(st, es); // published entries only: sign-in only accounts never hold a push
                    boolean confirmed = sh.equals(State.getString("confirm_hash", ""));
                    if (hold != null && !confirmed) {
                        setHold(sh, hold, State.getLong("snap_count", 0), es.size());
                    } else {
                        JSONObject snap = snapshotBody(es, si, confirmed);
                        Gateway.Result r = pushResult("snapshot", snap, String.valueOf(es.size()));
                        if (r.ok()) {
                            State.put("snap_hash", sh);
                            State.put("snap_count", es.size());
                            State.put("snap_signin", si.size());
                            State.put("snap_full_at", now);
                            State.remove("hold");
                            State.remove("confirm_hash");
                            JSONArray ids = new JSONArray();
                            for (JSONObject e : es) {
                                ids.put(e.getString("id"));
                            }
                            Util.writeJson(Util.DIR.resolve("ids.json"), new JSONObject().put("ids", ids).put("names", namesOf(es))
                                .put("idnames", idNamesOf(es)));
                            Util.writeJson(OWNERS, new JSONObject(d.entryByAccountId));
                            State.put("cred_dirty", true); // owners may have changed
                        } else if ("safety_valve".equals(r.error())) {
                            // The gateway's own valve: give the administrator something to confirm.
                            setHold(sh, "gateway_drop", h == null ? 0 : h.optLong("entries"), es.size());
                            okAll = false;
                        } else {
                            okAll = false;
                            State.remove("cfg_hash"); // refused: the gateway may be missing the policy (rebuilt)
                        }
                    }
                }
                State.put("snap_at", now);
            }
            } catch (Exception e) {
                okAll = false;
                ZimbraLog.extensions.warn("%s: directory step failed: %s", JtZbrDirExtension.NAME, e.toString());
            }

            // Account status every cycle (cheap): closed or locked accounts lose their passwords within a minute,
            // whatever the directory build does.
            revokeInactive();

            // 3. credentials: always, whatever happened above (this is the revocation retry path)
            JSONObject c;
            try {
                c = credsMessage();
            } catch (RuntimeException e) {
                long bad = Creds.unreadableSince > 0 ? Creds.unreadableSince : ownersBadSince;
                if (bad == 0 || now - bad < FAIL_CLOSED_MS) {
                    throw e;
                }
                // The password file has been unreadable for a while: revocations cannot wait. Push an empty list
                // (every address-book password stops working) until it can be read; the next readable cycle pushes
                // the full list again (its hash differs).
                c = new JSONObject().put("creds", new JSONArray());
                if (State.getLong("cred_failclosed", 0) != bad) {
                    State.put("cred_failclosed", bad); // one event per outage
                    Audit.local("creds_fail_closed", "crit", "since", String.valueOf(bad));
                }
            }
            String crh = hash(c.toString());
            if (full || credMismatch || !crh.equals(State.getString("cred_hash", "")) || State.copy().optBoolean("cred_dirty", false)) {
                if (push("credentials", c, null)) {
                    State.put("cred_hash", crh); // (an empty fail-closed list too: the real list's hash differs)
                    State.put("cred_count", c.getJSONArray("creds").length());
                    State.remove("cred_dirty");
                } else {
                    okAll = false;
                }
            }
            if (full && okAll) {
                State.put("full_push_at", now);
            }

            // 4. LDAPS certificate (0.1.2): Zimbra's own when chosen, pushed only when it differs from the gateway's
            try {
                certStep(st, false);
            } catch (Exception e) {
                ZimbraLog.extensions.warn("%s: certificate step failed: %s", JtZbrDirExtension.NAME, e.toString());
            }
        } catch (Exception e) {
            ZimbraLog.extensions.warn("%s: push cycle failed: %s", JtZbrDirExtension.NAME, e.toString());
        } finally {
            PUSH.unlock();
        }
    }

    // ---- LDAPS certificate (0.1.2, PROTOCOL 3.4) ----

    /** A failed certificate push of the same certificate is tried again after this long (or at once on "push now"). */
    static final long CERT_RETRY_MS = 30 * 60_000L;
    /** After a push the gateway's health shows the new certificate with the next pull: no second push before that. */
    static final long CERT_SETTLE_MS = 5 * 60_000L;
    /** More pushes of the same certificate in one day than this raise a warning. */
    static final int CERT_REPEAT_ALERT = 5;

    /**
     * Keeps the gateway's LDAPS certificate as the administrator chose. "zimbra": Zimbra's deployed commercial certificate
     * is pushed when the gateway reports another one (its chain hash, PROTOCOL 5), so a renewal reaches the gateway within
     * a sync cycle; with only Zimbra's self-signed certificate the gateway keeps (or goes back to) its own. "gateway":
     * the gateway is asked to go back to its own certificate when it still uses Zimbra's. Returns the outcome code
     * (also kept as "zcert_push" in the state for the admin console).
     */
    static String certStep(Settings st, boolean force) throws Exception {
        if (st.gatewayUrl().isEmpty() || st.gatewayPin().isEmpty()) {
            return note("not_configured");
        }
        String mode = st.ldapsCert();
        JSONObject h = State.getObject("health");
        if (h == null || !h.has("time")) {
            return note("no_health");
        }
        if (!h.has("ldaps_source")) {
            // a gateway before 0.1.2 refuses the new keys: nothing is pushed (each refusal would be an alert there)
            return note("zimbra".equals(mode) ? "gateway_too_old" : "ok");
        }
        String gwSource = h.optString("ldaps_source");
        long now = System.currentTimeMillis();
        JSONObject tried = State.getObject("zcert_try");
        if ("gateway".equals(mode)) {
            // Zimbra's certificate is not looked at at all (its files are not read)
            if (State.getObject("zcert") != null) {
                State.remove("zcert");
            }
            if (!"zimbra".equals(gwSource)) {
                State.remove("zcert_try");
                return note("ok");
            }
            return restoreGateway(st, tried, force, now);
        }
        ZimbraCert.Result z = ZimbraCert.status(force);
        JSONObject zj = z.json();
        if (!zj.toString().equals(String.valueOf(State.getObject("zcert")))) {
            State.put("zcert", zj); // (written only when it changed: the sync thread asks every minute)
        }
        if (!z.ok() && !"self_signed".equals(z.status)) {
            // Zimbra's certificate cannot be used now (expired, not deployed, ...): the gateway keeps the certificate it
            // has, and the admin console shows why.
            return note("zimbra_unusable");
        }
        if (!z.ok()) { // only Zimbra's self-signed certificate: the gateway uses (or goes back to) its own
            if (!"zimbra".equals(gwSource)) {
                State.remove("zcert_try");
                return note("zimbra_self_signed");
            }
            return restoreGateway(st, tried, force, now);
        }
        // The names mail programs check: the LDAPS host name the users are given must be one of the certificate's
        // names, or every client would see a name mismatch (the gateway keeps the certificate it has).
        if (!coversHost(z.sans, st.ldapsHost())) {
            return note("name_mismatch");
        }
        if ("zimbra".equals(gwSource) && z.chainHash.equals(h.optString("ldaps_chain_sha256"))) {
            State.remove("zcert_try");
            return note("ok");
        }
        JSONObject okAt = State.getObject("zcert_ok");
        if (!force && okAt != null && z.chainHash.equals(okAt.optString("hash")) && now - okAt.optLong("at") < CERT_SETTLE_MS) {
            return note("ok"); // pushed a moment ago; the next pull shows it
        }
        if (!force && tried != null && z.chainHash.equals(tried.optString("hash")) && now - tried.optLong("at") < CERT_RETRY_MS) {
            return note(tried.optBoolean("local") ? "zimbra_unusable" : "failed");
        }
        ZimbraCert.Result full = ZimbraCert.read(true);
        try {
            if (!full.ok()) {
                // a check that needs the key failed (a key that does not match: a renewal half done, an encrypted or
                // weak key): not tried again for 30 minutes, shown with its reason
                State.put("zcert_try", new JSONObject().put("hash", z.chainHash).put("at", now).put("error", full.error).put("local", true));
                if (tried == null || !z.chainHash.equals(tried.optString("hash"))) {
                    Audit.local("cert_zimbra_unusable", "warning", "error", full.error);
                }
                return note("zimbra_unusable");
            }
            if (!full.chainHash.equals(z.chainHash)) {
                return note("changed"); // changed while we looked: next cycle
            }
            Gateway.Result r = Gateway.pushSecret("cert", certBody(full.chainPem, full.keyPem), 60_000, st);
            return certResult(r, full.chainHash, "zimbra", full);
        } finally {
            full.wipe();
        }
    }

    /** Asks the gateway to go back to its own certificate (and remove its copy of Zimbra's key). */
    private static String restoreGateway(Settings st, JSONObject tried, boolean force, long now) throws Exception {
        if (!force && tried != null && "gateway".equals(tried.optString("hash")) && now - tried.optLong("at") < CERT_RETRY_MS) {
            return note("failed");
        }
        Gateway.Result r = Gateway.tryPush("cert", new JSONObject().put("source", "gateway"), 60_000);
        return certResult(r, "gateway", "gateway", null);
    }

    /** Some name of the certificate covers the LDAPS host name (as mail programs match it). */
    static boolean coversHost(List<String> sans, String host) {
        for (String n : sans) {
            if (UserHandler.nameMatches(n, host)) {
                return true;
            }
        }
        return false;
    }

    private static String note(String code) {
        if (!code.equals(State.getString("zcert_push", ""))) {
            State.put("zcert_push", code);
        }
        return code;
    }

    private static String certResult(Gateway.Result r, String hash, String source, ZimbraCert.Result z) throws Exception {
        long now = System.currentTimeMillis();
        if (r.ok()) {
            // The same certificate pushed again and again (the gateway keeps losing it): counted per day, an alert
            // from the 6th time.
            JSONObject rep = State.getObject("zcert_repeat");
            long day = now / 86_400_000L;
            int n = rep != null && hash.equals(rep.optString("hash")) && rep.optLong("day") == day ? rep.optInt("n") + 1 : 1;
            State.put("zcert_repeat", new JSONObject().put("hash", hash).put("day", day).put("n", n));
            if (n == CERT_REPEAT_ALERT + 1) {
                Audit.local("cert_push_repeated", "warning", "source", source, "count", String.valueOf(n));
            }
            State.put("zcert_ok", new JSONObject().put("hash", hash).put("at", now));
            State.remove("zcert_try");
            State.put("push_last_cert", now);
            if (z != null) {
                Audit.local("cert_zimbra_pushed", "notice", "subject", z.subject, "not_after", String.valueOf(z.notAfter), "sha256",
                    hash.substring(0, 16));
            } else {
                Audit.local("cert_gateway_restored", "notice");
            }
            return note("ok");
        }
        JSONObject prev = State.getObject("zcert_try");
        State.put("zcert_try", new JSONObject().put("hash", hash).put("at", now).put("error", r.error()));
        if (prev == null || !hash.equals(prev.optString("hash"))) { // one event per certificate, not one per retry
            Audit.local("cert_push_failed", "crit", "source", source, "error", r.error());
        }
        return note("failed");
    }

    /** {"source":"zimbra","cert_pem":...,"key_pem":...} as bytes: PEM needs no JSON escaping but its line breaks. */
    static byte[] certBody(byte[] chainPem, byte[] keyPem) {
        java.io.ByteArrayOutputStream b = new java.io.ByteArrayOutputStream(chainPem.length + keyPem.length * 2 + 64) {
            @Override
            public synchronized byte[] toByteArray() {
                byte[] out = super.toByteArray();
                java.util.Arrays.fill(buf, (byte) 0);
                return out;
            }
        };
        writeAscii(b, "{\"source\":\"zimbra\",\"cert_pem\":\"");
        pemJson(b, chainPem);
        writeAscii(b, "\",\"key_pem\":\"");
        pemJson(b, keyPem);
        writeAscii(b, "\"}");
        return b.toByteArray();
    }

    private static void writeAscii(java.io.ByteArrayOutputStream b, String s) {
        byte[] x = s.getBytes(StandardCharsets.US_ASCII);
        b.write(x, 0, x.length);
    }

    private static void pemJson(java.io.ByteArrayOutputStream b, byte[] pem) {
        for (byte c : pem) {
            if (c == '\n') {
                b.write('\\');
                b.write('n');
            } else if (c >= 0x20 && c < 0x7f && c != '"' && c != '\\') {
                b.write(c);
            } // (anything else cannot be in PEM built by ZimbraCert)
        }
    }

    /** "Push now" from the admin console: reads Zimbra's certificate again and pushes it if needed. */
    static String certNow() throws Exception {
        if (!PUSH.tryLock(15, TimeUnit.SECONDS)) {
            return "busy";
        }
        try {
            pullLocked(5); // the gateway's current certificate first
            return certStep(Settings.get(), true);
        } finally {
            PUSH.unlock();
        }
    }

    private static void setHold(String hash, String reason, long from, long to) throws Exception {
        JSONObject prev = State.getObject("hold");
        if (prev == null || !hash.equals(prev.optString("hash"))) {
            State.put("hold", new JSONObject().put("hash", hash).put("reason", reason).put("at", System.currentTimeMillis())
                .put("from", from).put("to", to));
            Audit.local("safety_valve", "crit", "reason", reason, "from", String.valueOf(from), "to", String.valueOf(to));
            Stats.inc("safety_valve", 1);
        }
    }

    /** Revokes the passwords of accounts that were deleted, closed or locked by an administrator (SPEC 3.4). */
    private static void revokeInactive() {
        try {
            Provisioning prov = Provisioning.getInstance();
            for (String id : Creds.accounts()) {
                try { // one account that cannot be checked never stops the others
                    Account a = prov.getAccountById(id);
                    String status = a == null ? "deleted" : a.getAccountStatus(prov);
                    if ("deleted".equals(status) || Provisioning.ACCOUNT_STATUS_CLOSED.equals(status)
                        || Provisioning.ACCOUNT_STATUS_LOCKED.equals(status)) {
                        int n = Creds.revokeAll(id, "system", "account_" + status);
                        if (n > 0) {
                            Audit.local("cred_revoked", "notice", "account", a == null ? id : a.getName(), "by", "system", "reason",
                                "account_" + status, "count", String.valueOf(n));
                            Stats.inc("cred_revoked", n);
                        }
                    }
                } catch (Exception e) {
                    ZimbraLog.extensions.warn("%s: inactive-account check failed for one account: %s", JtZbrDirExtension.NAME, e.toString());
                }
            }
        } catch (Exception e) {
            ZimbraLog.extensions.warn("%s: inactive-account check failed: %s", JtZbrDirExtension.NAME, e.toString());
        }
    }

    private static JSONObject namesOf(List<JSONObject> es) throws Exception {
        JSONObject n = new JSONObject();
        for (JSONObject e : es) {
            for (String k : nameKeysOf(e)) {
                n.put(k, e.getString("mail"));
            }
        }
        return n;
    }

    private static String nameKeyOf(JSONObject e) {
        JSONObject at = e.optJSONObject("attrs");
        JSONArray dn = at == null ? null : at.optJSONArray("displayName");
        return dn != null && dn.length() > 0 ? Directory.nameKey(dn.optString(0)) : "";
    }

    /** Every name a reader may see for an entry: all cn and displayName values, and "givenName sn". */
    static Set<String> nameKeysOf(JSONObject e) {
        Set<String> out = new HashSet<>();
        JSONObject at = e.optJSONObject("attrs");
        if (at == null) {
            return out;
        }
        for (String f : new String[] { "cn", "displayName" }) {
            JSONArray v = at.optJSONArray(f);
            for (int i = 0; v != null && i < v.length(); i++) {
                out.add(Directory.nameKey(v.optString(i)));
            }
        }
        JSONArray g = at.optJSONArray("givenName");
        JSONArray sn = at.optJSONArray("sn");
        if (g != null && sn != null && g.length() > 0 && sn.length() > 0) {
            out.add(Directory.nameKey(g.optString(0) + sn.optString(0)));
            out.add(Directory.nameKey(sn.optString(0) + g.optString(0)));
        }
        out.remove("");
        return out;
    }

    /**
     * An existing entry counts as renamed only when it has a name key it did not have before (oldJoined: its keys at
     * the last push, joined with "|"). Losing names, or showing a name already among its keys, is no rename: the CJK
     * name order (0.8.0) turns "given sn" into "sn given", whose key was there already (nameKeysOf adds both orders of
     * givenName and sn), so the upgrade does not hold the push as a look-alike.
     */
    static boolean renamed(String oldJoined, Set<String> newKeys) {
        Set<String> old = new HashSet<>();
        for (String k : oldJoined.split("\\|", -1)) {
            if (!k.isEmpty()) {
                old.add(k);
            }
        }
        for (String k : newKeys) {
            if (!old.contains(k)) {
                return true;
            }
        }
        return false;
    }

    /** True for a name mixing Latin with Cyrillic or Greek letters (a classic look-alike trick, "Jаson"). */
    static boolean mixedScript(JSONObject e) {
        JSONObject at = e.optJSONObject("attrs");
        if (at == null) {
            return false;
        }
        for (String f : new String[] { "cn", "displayName", "givenName", "sn" }) {
            JSONArray v = at.optJSONArray(f);
            for (int i = 0; v != null && i < v.length(); i++) {
                boolean latin = false;
                boolean other = false;
                String t = v.optString(i);
                for (int k = 0; k < t.length();) {
                    int cp = t.codePointAt(k);
                    k += Character.charCount(cp);
                    if (!Character.isLetter(cp)) {
                        continue;
                    }
                    Character.UnicodeScript sc = Character.UnicodeScript.of(cp);
                    latin |= sc == Character.UnicodeScript.LATIN;
                    other |= sc == Character.UnicodeScript.CYRILLIC || sc == Character.UnicodeScript.GREEK;
                }
                if (latin && other) {
                    return true;
                }
            }
        }
        return false;
    }

    private static JSONObject idNamesOf(List<JSONObject> es) throws Exception {
        JSONObject n = new JSONObject();
        for (JSONObject e : es) {
            n.put(e.getString("id"), String.join("|", new java.util.TreeSet<>(nameKeysOf(e))));
        }
        return n;
    }

    private static boolean push(String kind, JSONObject body, String count) {
        return pushResult(kind, body, count).ok();
    }

    /** The gateway's version: from its health (pulled every minute, so an upgraded gateway is noticed without a push),
     *  else from the last push answer. */
    static String gatewayVersion() {
        JSONObject h = State.getObject("health");
        String v = h == null ? "" : h.optString("version", "");
        return v.isEmpty() ? State.getString("gateway_version", "") : v;
    }

    /** The older gateway that took the policy without downloads may have been replaced: another version, or a restart
     *  (its uptime went down). */
    private static boolean legacyChanged() {
        if (!gatewayVersion().equals(State.getString("dl_unsupported_ver", ""))) {
            return true;
        }
        long up = State.getLong("dl_unsupported_up", -1);
        JSONObject h = State.getObject("health");
        return up < 0 || h != null && h.has("uptime_sec") && h.optLong("uptime_sec") < up;
    }

    /** True when the gateway is older than 0.8.0 (it refuses download_policy; before 0.1.1 every download key) and took
     *  the policy without whole address book downloads. */
    static boolean downloadUnsupported() {
        return State.getLong("dl_unsupported", 0) == 1; // (cheap: no copy of the state; asked on every zimlet info call)
    }

    /**
     * Pushes the policy. A gateway before 0.8.0 refuses unknown keys (bad_payload: download_policy; before 0.1.1 every
     * download key): the policy then goes again without the download keys, so an upgraded Zimbra with an older
     * gateway keeps working (downloads stay off there, and the user zimlet says so). Once the gateway reports another version or has restarted (an upgrade, also to a build with the
     * same version), the full policy is tried again.
     */
    private static boolean pushConfig(JSONObject cfg) throws org.json.JSONException {
        JSONObject legacy = new JSONObject(cfg.toString());
        for (String k : Settings.DOWNLOAD_KEYS) {
            legacy.remove(k);
        }
        if (downloadUnsupported() && !legacyChanged()) {
            // the same older gateway: no refused push every time (the gateway logs each one as push_rejected, an alert)
            return push("config", legacy, null);
        }
        Gateway.Result r = pushResult("config", cfg, null);
        if (r.ok()) {
            if (downloadUnsupported()) {
                State.remove("dl_unsupported");
                State.remove("dl_unsupported_ver");
                State.remove("dl_unsupported_up");
            }
            return true;
        }
        if (!"bad_payload".equals(r.error())) {
            return false;
        }
        if (!push("config", legacy, null)) {
            return false;
        }
        if (!downloadUnsupported()) {
            Audit.local("gateway_no_download", "warning", "version", State.getString("gateway_version", ""));
        }
        State.put("dl_unsupported", 1L);
        State.put("dl_unsupported_ver", gatewayVersion());
        JSONObject h = State.getObject("health");
        State.put("dl_unsupported_up", h == null ? 0L : h.optLong("uptime_sec", 0));
        return true;
    }

    private static Gateway.Result pushResult(String kind, JSONObject body, String count) {
        Gateway.Result r = Gateway.push(kind, body);
        long now = System.currentTimeMillis();
        if (r.ok()) {
            State.put("push_ok_at", now);
            State.put("push_last_" + kind, now);
            State.remove("push_fail_since");
            State.remove("push_error");
            Stats.inc("push_ok", 1);
            Audit.local("push_ok", "info", "kind", kind, "seq", String.valueOf(r.body.optLong("seq")),
                "entries", String.valueOf(r.body.optInt("entries")), "creds", String.valueOf(r.body.optInt("creds")));
            String v = r.body.optString("version", "");
            if (v.matches("^[0-9A-Za-z.-]{1,20}$")) {
                State.put("gateway_version", v);
            }
            return r;
        }
        if (State.getLong("push_fail_since", 0) == 0) {
            State.put("push_fail_since", now);
        }
        State.put("push_error", kind + ": " + r.error());
        Stats.inc("push_fail", 1);
        Audit.local("push_failed", "safety_valve".equals(r.error()) ? "crit" : "warning", "kind", kind, "error", r.error(),
            "count", count == null ? "" : count);
        return r;
    }

    /**
     * Returns a hold reason, or null when the snapshot may go out: drop of more than drop_pct, more than add_max (and
     * add_pct) new entries, or a new entry whose display name looks like an existing one with another address.
     */
    static String safetyValve(Settings st, List<JSONObject> es) throws Exception {
        long prev = State.getLong("snap_count", 0);
        if (prev == 0) {
            return null; // first snapshot
        }
        JSONObject sf = st.safety();
        int n = es.size();
        if (n * 100L < prev * (100 - sf.getInt("drop_pct"))) {
            return "drop";
        }
        JSONObject last = Util.readJson(Util.DIR.resolve("ids.json"));
        Set<String> old = new HashSet<>();
        JSONObject names = null;
        if (last != null) {
            JSONArray ids = last.optJSONArray("ids");
            for (int i = 0; ids != null && i < ids.length(); i++) {
                old.add(ids.optString(i));
            }
            names = last.optJSONObject("names");
        }
        int added = 0;
        JSONObject idNames = last == null ? null : last.optJSONObject("idnames");
        Map<String, String> changedNames = new HashMap<>(); // name key -> mail, among new or renamed entries
        for (JSONObject e : es) {
            boolean isNew = !old.contains(e.getString("id"));
            if (isNew) {
                added++;
            }
            Set<String> keys = nameKeysOf(e);
            String joined = String.join("|", new java.util.TreeSet<>(keys));
            // New entries, and existing ones whose names changed (a rename into someone else's name).
            boolean renamed = !isNew && idNames != null && renamed(idNames.optString(e.getString("id"), joined), keys);
            if (keys.isEmpty() || (!isNew && !renamed)) {
                continue;
            }
            if (mixedScript(e)) {
                return "lookalike";
            }
            String mail = e.getString("mail");
            for (String k : keys) {
                String other = names == null ? "" : names.optString(k, "");
                if (!other.isEmpty() && !other.equals(mail)) {
                    return "lookalike";
                }
                String peer = changedNames.putIfAbsent(k, mail);
                if (peer != null && !peer.equals(mail)) {
                    return "lookalike"; // two new or renamed entries that look the same
                }
            }
        }
        long addLimit = Math.max(sf.getInt("add_max"), prev * sf.getInt("add_pct") / 100);
        if (added > addLimit) {
            return "too_many_new";
        }
        return null;
    }
}
