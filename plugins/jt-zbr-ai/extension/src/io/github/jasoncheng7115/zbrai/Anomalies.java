package io.github.jasoncheng7115.zbrai;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import javax.servlet.http.HttpServletRequest;

import org.json.JSONArray;
import org.json.JSONObject;

import com.zimbra.common.util.RemoteIP;
import com.zimbra.common.util.ZimbraLog;

/**
 * Unusual use of the plugin: requests the web client never sends (no CSRF token, foreign or malformed item ids,
 * delegated sessions, oversized or malformed bodies), limits reached, bursts of requests, admin actions refused,
 * and mail that tries to steer the AI.
 *
 * Each event goes to
 *   - the system log (syslog, facility user, tag jt-zbr-ai; /var/log/syslog or /var/log/messages) for warn and high,
 *   - Zimbra's security log (audit.log),
 *   - a list for the Administration Console (kept 30 days in /opt/zimbra/conf/jt-zbr-ai/anomalies.json, 0600).
 * The same event from the same user / address within 10 minutes is counted on one entry, and the system log gets at
 * most one line per entry and 60 lines a minute, so a flood of requests cannot flood the logs.
 * Never the mail content, a prompt or an answer: only who, from where, what kind, and a short code.
 */
final class Anomalies {

    static final String HIGH = "high", WARN = "warn", INFO = "info";
    static final Path FILE = Settings.BACKUP_DIR.resolve("anomalies.json");
    private static final long WINDOW_MS = 10 * 60_000L;
    private static final long KEEP_MS = 30L * 24 * 3600_000L;
    private static final int MAX_ENTRIES = 3000;
    private static final int SYSLOG_PER_MINUTE = 60;
    private static final long WRITE_MS = 30_000;

    private static final ArrayDeque<JSONObject> entries = new ArrayDeque<>();   // oldest first
    private static final Map<String, JSONObject> open = new HashMap<>();        // type|user|ip -> entry in its window
    private static boolean loaded, dirty;
    private static long lastWrite, minuteStart;
    private static int minuteLines, suppressed;

    /** One background thread for the system log, a bounded queue: a request never waits for it. */
    private static final ExecutorService LOGGER = new ThreadPoolExecutor(1, 1, 60, TimeUnit.SECONDS,
        new LinkedBlockingQueue<>(200), r -> {
            Thread t = new Thread(r, "jt-zbr-ai-syslog");
            t.setDaemon(true);
            return t;
        }, new ThreadPoolExecutor.DiscardPolicy());
    private static final String[] LOGGER_BIN = { "/usr/bin/logger", "/bin/logger" };

    private Anomalies() {
    }

    /** Client address as Zimbra sees it (the proxy's X-Forwarded-For only from Zimbra's trusted proxies). */
    static String ip(HttpServletRequest req) {
        try {
            return clean(new RemoteIP(req, com.zimbra.cs.servlet.ZimbraServlet.getTrustedIPs()).getClientIP(), 64);
        } catch (Throwable t) {
            return clean(req == null ? "" : req.getRemoteAddr(), 64);
        }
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
            String key = type + "|" + u + "|" + a;
            JSONObject e = open.get(key);
            if (e != null && now - e.getLong("last") > WINDOW_MS) {
                open.remove(key);
                e = null;
            }
            if (e == null) {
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
                    entries.removeFirst();
                }
                String line = "anomaly type=" + e.getString("type") + " severity=" + severity + " user=" + (u.isEmpty() ? "-" : u)
                    + " ip=" + (a.isEmpty() ? "-" : a) + (d.isEmpty() ? "" : " detail=" + d)
                    + (threshold > 1 ? " count=" + e.getInt("count") + "/10min" : "");
                ZimbraLog.security.warn("%s %s", JtZbrAiExtension.NAME, line);
                if (!INFO.equals(severity)) {
                    syslog(line, now);
                }
            }
            dirty = true;
            if (now - lastWrite > WRITE_MS) {
                write();
            }
        } catch (Exception ex) {
            ZimbraLog.extensions.warn("%s: anomaly not recorded: %s", JtZbrAiExtension.NAME, ex.getClass().getSimpleName());
        }
    }

    private static void syslog(String line, long now) {
        if (now - minuteStart > 60_000) {
            if (suppressed > 0) {
                send("anomaly lines suppressed=" + suppressed + " (more than " + SYSLOG_PER_MINUTE + " a minute)");
            }
            minuteStart = now;
            minuteLines = 0;
            suppressed = 0;
        }
        if (minuteLines >= SYSLOG_PER_MINUTE) {
            suppressed++;
            return;
        }
        minuteLines++;
        send(line);
    }

    /** logger(1) with fixed arguments, no shell; the text is already free of control characters. */
    private static void send(String line) {
        String bin = null;
        for (String b : LOGGER_BIN) {
            if (Files.isExecutable(Paths.get(b))) {
                bin = b;
                break;
            }
        }
        if (bin == null) {
            return;   // no logger(1): the security log still has it
        }
        final String exe = bin;
        LOGGER.execute(() -> {
            try {
                Process p = new ProcessBuilder(exe, "-t", "jt-zbr-ai", "-p", "user.warning", "--", line)
                    .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
                if (!p.waitFor(5, TimeUnit.SECONDS)) {
                    p.destroyForcibly();
                }
            } catch (Exception e) {
                // the security log still has it
            }
        });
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
            ZimbraLog.extensions.warn("%s: anomaly file unreadable, starting empty: %s", JtZbrAiExtension.NAME, e.toString());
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
                Files.createDirectories(Settings.BACKUP_DIR,
                    PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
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
            ZimbraLog.extensions.warn("%s: anomalies not written: %s", JtZbrAiExtension.NAME, e.toString());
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
