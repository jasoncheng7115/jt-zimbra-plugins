package io.github.jasoncheng7115.zbrdoc;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

import org.json.JSONArray;
import org.json.JSONObject;

import com.zimbra.common.util.ZimbraLog;

/**
 * Event log: mailbox.log and the system log (facility user, as jt-zbr-ai), one line per event:
 * {@code jt-zbr-doc: event=open user=... file=... mode=... server=...}.
 * Events: open, save, save_unchecked (no client timestamp to compare), conflict, deny (reason), proof_fail, ip_deny,
 * token_bad, fwd, admin.
 * Never file content, tokens or URL query strings.
 *
 * Opens and saves are also kept in memory (newest 200) for the console's "sessions" list.
 */
final class Events {

    private static final int KEEP = 200;
    /** warning events (refused requests and the like) written per minute; the rest is counted and summarised */
    static final int WARN_PER_MINUTE = 300;
    private static long warnMinute;
    private static int warnLines, warnSuppressed;
    private static final ArrayDeque<JSONObject> RECENT = new ArrayDeque<>();

    private Events() {
    }

    /** kv: key, value, key, value ... (values cleaned and quoted when they contain spaces). */
    static void log(String event, String... kv) {
        StringBuilder sb = new StringBuilder("event=").append(event);
        for (int i = 0; i + 1 < kv.length; i += 2) {
            String v = Anomalies.clean(kv[i + 1], 200);
            sb.append(' ').append(kv[i]).append('=');
            if (v.isEmpty()) {
                sb.append('-');
            } else if (v.indexOf(' ') >= 0 || v.indexOf('=') >= 0) {
                sb.append('"').append(v).append('"');
            } else {
                sb.append(v);
            }
        }
        String line = sb.toString();
        boolean warn = !(event.equals("open") || event.equals("save") || event.equals("fwd") || event.equals("admin")
            || event.equals("save_unchecked"));
        if (warn && !warnBudget(System.currentTimeMillis())) {
            return;   // a flood of refused requests must not flood mailbox.log
        }
        if (warn) {
            ZimbraLog.extensions.warn("%s: %s", JtZbrDocExtension.NAME, line);
        } else {
            ZimbraLog.extensions.info("%s: %s", JtZbrDocExtension.NAME, line);
        }
        Syslog.send(warn ? "warning" : "info", line);
    }

    /** true when one more warning line may be written in this minute; logs how many were left out before. */
    static synchronized boolean warnBudget(long now) {
        if (now - warnMinute > 60_000 || now < warnMinute) {
            if (warnSuppressed > 0) {
                ZimbraLog.extensions.warn("%s: event lines suppressed=%d (more than %d a minute)", JtZbrDocExtension.NAME,
                    warnSuppressed, WARN_PER_MINUTE);
            }
            warnMinute = now;
            warnLines = 0;
            warnSuppressed = 0;
        }
        if (warnLines >= WARN_PER_MINUTE) {
            warnSuppressed++;
            return false;
        }
        warnLines++;
        return true;
    }

    /** One open or save for the console list: account, file name, time, doc server (no content). */
    static synchronized void session(String event, String user, String name, String mode, String server) {
        try {
            RECENT.addLast(new JSONObject().put("event", event).put("user", Anomalies.clean(user, 254))
                .put("file", Anomalies.clean(name, 255)).put("mode", mode).put("server", server)
                .put("time", System.currentTimeMillis()));
            while (RECENT.size() > KEEP) {
                RECENT.removeFirst();
            }
        } catch (Exception e) {
            // not essential
        }
    }

    /** Newest first. */
    static synchronized JSONArray sessions() {
        List<JSONObject> l = new ArrayList<>(RECENT);
        JSONArray a = new JSONArray();
        for (int i = l.size() - 1; i >= 0; i--) {
            a.put(l.get(i));
        }
        return a;
    }
}
