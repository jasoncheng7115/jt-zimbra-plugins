package io.github.jasoncheng7115.zbrdoc;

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
 * Unusual use of the plugin: requests the web client or the doc server never send (no CSRF token, bad or foreign
 * tokens, proof-key failures, requests from addresses not on a doc server's allow list, delegated sessions, reused
 * open tickets), refused admin actions, and bursts (many documents opened in a short time).
 *
 * Each event goes to
 *   - the system log (facility user, tag jt-zbr-doc, as jt-zbr-ai) for warn and high,
 *   - Zimbra's security log (audit.log),
 *   - a list for the Administration Console (kept 30 days in /opt/zimbra/conf/jt-zbr-doc/anomalies.json, 0600).
 * The same event from the same user / address within 10 minutes is counted on one entry; the system log gets at most
 * one line per entry (and {@link Syslog} limits lines a minute). Never file content, tokens or URL query strings.
 * Same scheme as jt-zbr-ai.
 */
final class Anomalies {

    static final String HIGH = "high", WARN = "warn", INFO = "info";
    static final Path FILE = Settings.BACKUP_DIR.resolve("anomalies.json");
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
     * Client address for logs and anomaly records. Behind Zimbra's proxy the direct peer is the proxy, so when the
     * peer is one of Zimbra's trusted IPs (zimbraMailTrustedIP, localhost) the client comes from X-Forwarded-For,
     * read from the right, skipping trusted proxies: entries further left were written by the client and can be
     * forged. The peer is the real TCP peer ({@link #peerIpStrict}); only when that cannot be read (logged once) is
     * getRemoteAddr() used here, which a client can set (see there). Never decide access on this value: use
     * {@link #ipStrict}.
     */
    static String ip(HttpServletRequest req) {
        if (req == null) {
            return "";
        }
        String s = ipStrict(req);
        if (s != null) {
            return s;
        }
        String peer = req.getRemoteAddr();
        return clean(clientIp(peer, headerList(req, xffHeader()), trusted()), 64);
    }

    /**
     * Client address for access decisions (a doc server's allow list): as {@link #ip} but from the real TCP peer
     * only; null when the peer cannot be read from the connection (callers fail closed).
     */
    static String ipStrict(HttpServletRequest req) {
        return ipStrict(req, trusted(), xffHeader());
    }

    static String ipStrict(HttpServletRequest req, java.util.function.Predicate<String> trusted, String xffHeader) {
        if (req == null) {
            return null;
        }
        String peer = peerIpStrict(req);
        if (peer == null) {
            return null;
        }
        return clean(clientIp(peer, headerList(req, xffHeader), trusted), 64);
    }

    /**
     * All lines of a list header joined in order ("a, b" sent as two lines is the list a, b): getHeader() would return
     * only the first line, which the client wrote when a proxy adds its own line after it. Bounded by Jetty's request
     * header size.
     */
    static String headerList(HttpServletRequest req, String name) {
        java.util.Enumeration<String> e = req.getHeaders(name);
        if (e == null) {
            return req.getHeader(name);
        }
        StringBuilder sb = null;
        while (e.hasMoreElements()) {
            String v = e.nextElement();
            if (v == null) {
                continue;
            }
            sb = sb == null ? new StringBuilder(v) : sb.append(',').append(v);
        }
        return sb == null ? null : sb.toString();
    }

    /** Zimbra's client address header (localconfig zimbra_http_originating_ip_header, X-Forwarded-For by default). */
    static String xffHeader() {
        try {
            String h = RemoteIP.X_ORIGINATING_IP_HEADER;
            return h == null || h.isEmpty() ? "X-Forwarded-For" : h;
        } catch (VirtualMachineError e) {
            throw e; // out of memory and the like are never swallowed
        } catch (Throwable e) {
            return "X-Forwarded-For";
        }
    }

    /** Zimbra's trusted IPs (zimbraMailTrustedIP, localhost); when they cannot be read nothing is trusted. */
    static java.util.function.Predicate<String> trusted() {
        try {
            RemoteIP.TrustedIPs t = com.zimbra.cs.servlet.ZimbraServlet.getTrustedIPs();
            if (t != null) {
                return trusted(t);
            }
        } catch (VirtualMachineError e) {
            throw e; // out of memory and the like are never swallowed
        } catch (Throwable e) {
            // fall through: trust nobody
        }
        return x -> false;
    }

    /**
     * Zimbra compares trusted IPs as exact strings in Jetty's form: IPv6 in brackets ("[0:0:0:0:0:0:0:1]"). The
     * addresses here come without them, so both forms are tried.
     */
    static java.util.function.Predicate<String> trusted(RemoteIP.TrustedIPs t) {
        return x -> {
            try {
                return x != null && (t.isIpTrusted(x) || x.indexOf(':') >= 0 && t.isIpTrusted("[" + x + "]"));
            } catch (Exception e) {
                return false;
            }
        };
    }

    private static volatile boolean peerFallbackLogged;
    /** request wrappers unwrapped at most (a fixed bound, not driven by the request) */
    static final int MAX_WRAPPERS = 8;

    /**
     * The real TCP peer of the request, or null when it cannot be read (logged once). Zimbra's Jetty runs a
     * ForwardedRequestCustomizer whose forwarded-for header is named "bogus": a client that sends "bogus: 192.0.2.10"
     * changes getRemoteAddr() (and X-Forwarded-Proto/Host/Port change the scheme, server name and port). The address
     * is read from Jetty's connection end point instead (Request.getHttpChannel().getEndPoint().getRemoteAddress(), by
     * reflection: the Jetty classes are not on the compile path), after unwrapping servlet request wrappers.
     */
    static String peerIpStrict(javax.servlet.ServletRequest req) {
        Object sa = endPointAddress(req, "getRemoteAddress");
        if (sa instanceof java.net.InetSocketAddress && ((java.net.InetSocketAddress) sa).getAddress() != null) {
            return ((java.net.InetSocketAddress) sa).getAddress().getHostAddress();
        }
        if (!peerFallbackLogged) {
            peerFallbackLogged = true;
            ZimbraLog.extensions.warn("%s: cannot read the connection's peer address from Jetty; WOPI requests are refused "
                + "(source address unknown) and client addresses in logs may be forged", JtZbrDocExtension.NAME);
        }
        return null;
    }

    /** The local port of the connection (from Jetty's end point, not changed by forwarding headers), or -1. */
    static int localPortStrict(javax.servlet.ServletRequest req) {
        Object sa = endPointAddress(req, "getLocalAddress");
        return sa instanceof java.net.InetSocketAddress ? ((java.net.InetSocketAddress) sa).getPort() : -1;
    }

    private static Object endPointAddress(javax.servlet.ServletRequest req, String getter) {
        try {
            Object r = req;
            for (int i = 0; i < MAX_WRAPPERS && r instanceof javax.servlet.ServletRequestWrapper; i++) {
                r = ((javax.servlet.ServletRequestWrapper) r).getRequest();
            }
            if (r == null || r instanceof javax.servlet.ServletRequestWrapper) {
                return null;   // wrapped deeper than expected: unknown
            }
            Object ch = call(r, "getHttpChannel");
            Object ep = ch == null ? null : call(ch, "getEndPoint");
            return ep == null ? null : call(ep, getter);
        } catch (VirtualMachineError e) {
            throw e; // out of memory and the like are never swallowed
        } catch (Throwable e) {
            return null;
        }
    }

    /**
     * Calls a public no-argument method. When the object's class is not public (Jetty's end points are inner classes),
     * the same method is called through a public superclass or interface. Loops over the class hierarchy only.
     */
    private static Object call(Object o, String name) throws Exception {
        java.lang.reflect.Method m = o.getClass().getMethod(name);
        try {
            return m.invoke(o);
        } catch (IllegalAccessException e) {
            for (Class<?> c = o.getClass(); c != null; c = c.getSuperclass()) {
                if (c != o.getClass() && java.lang.reflect.Modifier.isPublic(c.getModifiers())) {
                    try {
                        return c.getMethod(name).invoke(o);
                    } catch (NoSuchMethodException | IllegalAccessException x) {
                        // next
                    }
                }
                for (Class<?> i : c.getInterfaces()) {
                    if (java.lang.reflect.Modifier.isPublic(i.getModifiers())) {
                        try {
                            return i.getMethod(name).invoke(o);
                        } catch (NoSuchMethodException | IllegalAccessException x) {
                            // next
                        }
                    }
                }
            }
            throw e;
        }
    }

    private static final java.util.regex.Pattern IP_LIKE = java.util.regex.Pattern.compile("[0-9A-Fa-f:.]{2,45}");
    /** X-Forwarded-For entries read at most, from the right */
    static final int MAX_HOPS = 32;

    /**
     * The client behind a trusted peer: X-Forwarded-For from the right through trusted hops (at most {@link #MAX_HOPS});
     * a malformed entry stops at the last address a trusted hop vouched for. An untrusted peer is the client.
     */
    static String clientIp(String peer, String xff, java.util.function.Predicate<String> trusted) {
        String ip = peer == null ? "" : peer;
        if (xff == null || xff.isEmpty() || !trusted.test(ip)) {
            return ip;
        }
        String[] parts = xff.split(",", -1); // keep empty trailing entries (they stop the walk); bounded by the header size
        for (int i = parts.length - 1; i >= Math.max(0, parts.length - MAX_HOPS); i--) {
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
                    + " ip=\"" + (a.isEmpty() ? "-" : a) + "\"" + (d.isEmpty() ? "" : " detail=" + d)
                    + (threshold > 1 ? " count=" + e.getInt("count") + "/10min" : "");
                ZimbraLog.security.warn("%s %s", JtZbrDocExtension.NAME, line);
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
            ZimbraLog.extensions.warn("%s: anomaly not recorded: %s", JtZbrDocExtension.NAME, ex.getClass().getSimpleName());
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
            ZimbraLog.extensions.warn("%s: anomaly file unreadable, starting empty: %s", JtZbrDocExtension.NAME, e.toString());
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
            if (!Files.isDirectory(Settings.BACKUP_DIR)) {
                Settings.ensureDir();
            }
            Path tmp = Files.createTempFile(Settings.BACKUP_DIR, ".anomalies", ".tmp",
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
            ZimbraLog.extensions.warn("%s: anomalies not written: %s", JtZbrDocExtension.NAME, e.toString());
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
