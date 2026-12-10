package io.github.jasoncheng7115.zbrpmg;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import javax.servlet.http.HttpServletRequest;

import org.json.JSONArray;
import org.json.JSONObject;

import com.zimbra.common.util.RemoteIP;
import com.zimbra.common.util.ZimbraLog;

/**
 * Unusual use of the plugin: requests the web client never sends (no CSRF token or marker header, delegated
 * "view mail" sessions, accounts without the zimlet, oversized or malformed bodies, invalid senders, trusting the own
 * domain), rate-limit hits, sign-ins PMG refuses (domain not bound to this server, unknown user), and refused
 * Administration Console requests (wrong port, not a global administrator, no CSRF token).
 *
 * Each event goes to
 *   - the system log (facility user, tag jt-zbr-pmg, as jt-zbr-ai) for warn and high,
 *   - Zimbra's security log (audit.log),
 *   - a list for the Administration Console (kept 30 days in /opt/zimbra/conf/jt-zbr-pmg/anomalies.json, 0600).
 * The same event from the same user / address within 10 minutes is counted on one entry; the system log gets at most
 * one line per entry (and {@link Syslog} limits lines a minute). Never mail content, tickets, SSO codes or CSRF tokens.
 * Same scheme as jt-zbr-ai and jt-zbr-doc.
 */
final class Anomalies {

    static final String HIGH = "high", WARN = "warn", INFO = "info";
    static final Path DIR = Config.DIR;
    static final Path FILE = DIR.resolve("anomalies.json");
    private static final long WINDOW_MS = 10 * 60_000L;
    private static final long KEEP_MS = 30L * 24 * 3600_000L;
    private static final int MAX_ENTRIES = 3000;
    /** events still counting in their window; bounded so a flood from many addresses cannot fill the heap */
    static final int MAX_OPEN = 10_000;
    /** new address prefixes of one unauthenticated event type per minute before they are merged into one entry */
    static final int MERGE_AFTER = 20;
    static final String MERGED = "*";
    private static final Map<String, int[]> newPrefixes = new java.util.HashMap<>();   // type -> {count} this minute
    private static long prefixMinute;
    private static final java.util.regex.Pattern V4 = java.util.regex.Pattern.compile("^(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})\\.\\d{1,3}$");
    private static final long WRITE_MS = 30_000;

    private static final ArrayDeque<JSONObject> entries = new ArrayDeque<>();   // oldest first
    private static final Map<String, JSONObject> open = new LinkedHashMap<>();  // type|user|ip -> entry in its window, oldest first
    private static boolean loaded, dirty;
    private static long lastWrite;

    private Anomalies() {
    }

    /**
     * Client address. Behind Zimbra's proxy the direct peer is the proxy, so when the peer is one of Zimbra's
     * trusted IPs (zimbraMailTrustedIP, localhost) the client comes from X-Forwarded-For. That header is read from
     * the right, skipping trusted proxies: entries further left were written by the client and can be forged.
     * (RemoteIP.getClientIP() is the direct peer, not the originating client.)
     */
    static String ip(HttpServletRequest req) {
        if (req == null) {
            return "";
        }
        String peer = req.getRemoteAddr();
        try {
            RemoteIP.TrustedIPs t = com.zimbra.cs.servlet.ZimbraServlet.getTrustedIPs();
            if (t == null) {
                return clean(peer, 64);
            }
            return clean(clientIp(peer, req.getHeader(RemoteIP.X_ORIGINATING_IP_HEADER), t::isIpTrusted), 64);
        } catch (Throwable e) {
            return clean(peer, 64);
        }
    }

    private static final java.util.regex.Pattern IP_LIKE = java.util.regex.Pattern.compile("[0-9A-Fa-f:.]{2,45}");

    static String clientIp(String peer, String xff, java.util.function.Predicate<String> trusted) {
        String ip = peer == null ? "" : peer;
        if (xff == null || xff.isEmpty() || !trusted.test(ip)) {
            return ip;
        }
        String[] parts = xff.split(",", 32);
        for (int i = parts.length - 1; i >= 0; i--) {
            String p = parts[i].trim();
            if (!IP_LIKE.matcher(p).matches() || (p.indexOf('.') < 0 && p.indexOf(':') < 0)) {
                return ip;   // malformed entry: keep the last address a trusted hop vouched for
            }
            ip = p;
            if (!trusted.test(p)) {
                return p;
            }
        }
        return ip;
    }

    static void record(String type, String severity, String user, String ip, String detail) {
        record(type, severity, user, ip, detail, 1);
    }

    /**
     * Records an event. threshold: how many in one 10-minute window before it counts as unusual (for things a normal
     * client also does now and then, such as polling a job that has just expired).
     */
    static synchronized void record(String type, String severity, String user, String ip, String detail, int threshold) {
        try {
            load();
            long now = System.currentTimeMillis();
            String u = clean(user, 254), a = clean(ip, 64), d = clean(detail, 300);
            if (u.isEmpty()) {
                a = prefix(a);   // no account: one entry per /24 or /64, so rotating addresses do not make thousands
            }
            String key = type + "|" + u + "|" + a;
            if (u.isEmpty() && !open.containsKey(key)) {
                // many different prefixes of one type within a minute (a botnet, rotating IPv6): one merged entry
                // instead of one per prefix, so they can neither fill the lists nor push real entries out
                if (now - prefixMinute > 60_000 || now < prefixMinute) {
                    newPrefixes.clear();
                    prefixMinute = now;
                }
                int[] c = newPrefixes.computeIfAbsent(type, k -> new int[1]);
                if (++c[0] > MERGE_AFTER) {
                    a = MERGED;
                    key = type + "||" + MERGED;
                }
            }
            JSONObject e = open.get(key);
            if (e != null && now - e.getLong("last") > WINDOW_MS) {
                open.remove(key);
                e = null;
            }
            if (e == null) {
                if (open.size() >= MAX_OPEN) {
                    trimOpen(now);
                }
                e = new JSONObject().put("type", clean(type, 40)).put("severity", severity).put("user", u).put("ip", a)
                    .put("detail", d).put("first", now).put("last", now).put("count", 0).put("shown", false);
                open.put(key, e);
            }
            e.put("count", e.getInt("count") + 1).put("last", now);
            if (!d.isEmpty()) {
                e.put("detail", d);
            }
            if (!e.getBoolean("shown") && e.getInt("count") >= threshold) {
                e.put("shown", true);
                entries.addLast(e);
                while (entries.size() > MAX_ENTRIES) {
                    dropOldestEntry();
                }
                String line = "anomaly type=" + e.getString("type") + " severity=" + severity + " user=" + (u.isEmpty() ? "-" : u)
                    + " ip=" + (a.isEmpty() ? "-" : a) + (d.isEmpty() ? "" : " detail=" + d)
                    + (threshold > 1 ? " count=" + e.getInt("count") + "/10min" : "");
                ZimbraLog.security.warn("%s %s", JtZbrPmgExtension.NAME, line);
                if (!INFO.equals(severity)) {
                    if (HIGH.equals(severity) && u.isEmpty()) {
                        Syslog.sendUnauthHigh("warning", line);   // own small budget: cannot use up the HIGH one
                    } else if (u.isEmpty()) {
                        Syslog.sendUnauth("warning", line);       // nor the shared one of signed-in users
                    } else {
                        Syslog.send("warning", line, HIGH.equals(severity));
                    }
                }
            }
            dirty = true;
            if (now - lastWrite > WRITE_MS) {
                write();
            }
        } catch (Exception ex) {
            ZimbraLog.extensions.warn("%s: anomaly not recorded: %s", JtZbrPmgExtension.NAME, ex.getClass().getSimpleName());
        }
    }

    /** Drops windows that have ended, then the oldest without an account, then the oldest, until there is room. */
    private static void trimOpen(long now) {
        open.values().removeIf(e -> now - e.optLong("last") > WINDOW_MS);
        Iterator<JSONObject> anon = open.values().iterator();
        while (open.size() >= MAX_OPEN && anon.hasNext()) {
            if (anon.next().optString("user").isEmpty()) {
                anon.remove();
            }
        }
        Iterator<String> it = open.keySet().iterator();
        while (open.size() >= MAX_OPEN && it.hasNext()) {
            it.next();
            it.remove();
        }
    }

    /** The console list is full: drop the oldest entry without an account, or else the oldest. */
    private static void dropOldestEntry() {
        for (Iterator<JSONObject> it = entries.iterator(); it.hasNext();) {
            if (it.next().optString("user").isEmpty()) {
                it.remove();
                return;
            }
        }
        entries.removeFirst();
    }

    static synchronized int openSize() {
        return open.size();
    }

    /** a.b.c.0/24 for IPv4, the first three groups + ::/48 for IPv6, anything else unchanged (already cleaned). */
    static String prefix(String ip) {
        if (ip == null || ip.isEmpty()) {
            return "";
        }
        java.util.regex.Matcher m = V4.matcher(ip);
        if (m.matches()) {
            return m.group(1) + "." + m.group(2) + "." + m.group(3) + ".0/24";
        }
        if (ip.indexOf(':') >= 0 && ip.matches("[0-9A-Fa-f:.]{2,45}")) {
            try {
                byte[] b = java.net.InetAddress.getByName(ip).getAddress();   // a literal: no name lookup
                if (b.length == 16) {
                    StringBuilder sb = new StringBuilder();
                    for (int i = 0; i < 6; i += 2) {
                        sb.append(Integer.toHexString(((b[i] & 0xff) << 8) | (b[i + 1] & 0xff))).append(':');
                    }
                    return sb.append(":/48").toString();
                }
            } catch (Exception e) {
                return ip;
            }
        }
        return ip;
    }

    /** Entries seen in the last days (newest first), for the Administration Console. */
    static synchronized JSONObject list(int days) throws org.json.JSONException {
        load();
        long since = System.currentTimeMillis() - days * 24L * 3600_000L;
        JSONArray out = new JSONArray();
        List<JSONObject> rev = new ArrayList<>(entries);
        for (int i = rev.size() - 1; i >= 0 && out.length() < 1000; i--) {
            JSONObject e = rev.get(i);
            if (e.getLong("last") >= since) {
                JSONObject c = new JSONObject(e.toString());
                c.remove("shown");
                out.put(c);
            }
        }
        long day = System.currentTimeMillis() - 24 * 3600_000L;
        int recent = 0;
        for (JSONObject e : entries) {
            if (e.getLong("last") >= day && !INFO.equals(e.optString("severity"))) {
                recent++;
            }
        }
        return new JSONObject().put("entries", out).put("last24h", recent);
    }

    static synchronized void flush() {
        if (dirty) {
            write();
        }
    }

    private static void load() {
        if (loaded) {
            return;
        }
        loaded = true;
        try {
            if (Files.isRegularFile(FILE) && Files.size(FILE) < 10_000_000) {
                JSONArray a = new JSONObject(new String(Files.readAllBytes(FILE), StandardCharsets.UTF_8)).optJSONArray("entries");
                long cut = System.currentTimeMillis() - KEEP_MS;
                for (int i = 0; a != null && i < a.length(); i++) {
                    JSONObject e = a.optJSONObject(i);
                    if (e != null && e.optLong("last") >= cut) {
                        e.put("shown", true);
                        entries.addLast(e);
                    }
                }
            }
        } catch (Exception e) {
            ZimbraLog.extensions.warn("%s: anomaly file unreadable, starting empty: %s", JtZbrPmgExtension.NAME, e.toString());
        }
    }

    private static void write() {
        try {
            long cut = System.currentTimeMillis() - KEEP_MS;
            for (Iterator<JSONObject> it = entries.iterator(); it.hasNext();) {
                if (it.next().optLong("last") < cut) {
                    it.remove();
                }
            }
            open.values().removeIf(e -> System.currentTimeMillis() - e.optLong("last") > WINDOW_MS);
            if (!Files.isDirectory(DIR)) {
                return;   // created by the installer (zimbra, 0700); never created here
            }
            Path tmp = Files.createTempFile(DIR, ".anomalies", ".tmp",
                PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
            JSONArray a = new JSONArray();
            for (JSONObject e : entries) {
                a.put(e);
            }
            Files.write(tmp, new JSONObject().put("entries", a).toString().getBytes(StandardCharsets.UTF_8));
            Files.move(tmp, FILE, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            dirty = false;
            lastWrite = System.currentTimeMillis();
        } catch (Exception e) {
            ZimbraLog.extensions.warn("%s: anomalies not written: %s", JtZbrPmgExtension.NAME, e.toString());
        }
    }

    /** Printable text only, length-limited: values come from requests and must not forge log lines. */
    static String clean(String s, int max) {
        if (s == null) {
            return "";
        }
        String t = s.replaceAll("[\\p{Cntrl}\\u2028\\u2029\\u0085]", " ").replace('"', '\'').trim();
        return t.length() > max ? t.substring(0, max) : t;
    }
}
