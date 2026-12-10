package io.github.jasoncheng7115.zbrpmg;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import org.json.JSONArray;
import org.json.JSONObject;

import com.zimbra.common.util.ZimbraLog;

/**
 * Recent actions on this mailbox server for the Administration Console: who signed in to the quarantine (the
 * "Proxmox MG" tab) and who trusted, blocked, untrusted or unblocked which sender. Actions only, never mail content.
 * Kept in memory, newest {@link #KEEP}; a mailboxd restart empties the list (mailbox.log keeps every line).
 *
 * Also the event log: one line per event in mailbox.log and the system log (facility user, tag jt-zbr-pmg, as
 * jt-zbr-ai and jt-zbr-doc): {@code event=admin admin=... what="..."}. And the once-a-minute timer of this extension
 * (the system log's "suppressed" summaries, the settings sync of {@link Console}).
 */
final class Activity {

    static final int KEEP = 200;
    private static final ArrayDeque<JSONObject> RECENT = new ArrayDeque<>();
    private static final ScheduledExecutorService TIMER = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "jt-zbr-pmg-timer");
        t.setDaemon(true);
        return t;
    });

    private Activity() {
    }

    /** Starts the minute timer: syslog summaries and {@link Console#sync()} (settings saved on another server). */
    static void start() {
        TIMER.scheduleWithFixedDelay(() -> {
            try {
                Syslog.tick(System.currentTimeMillis());
            } catch (Throwable e) {
                // never let the timer die
            }
            try {
                Console.sync();
            } catch (Throwable e) {
                ZimbraLog.extensions.warn("%s: settings sync failed: %s", JtZbrPmgExtension.NAME, e.getClass().getSimpleName());
            }
        }, 20, 60, TimeUnit.SECONDS);
    }

    static void shutdown() {
        TIMER.shutdownNow();
    }

    /**
     * One action for the console list. action: open (signed in to the quarantine), welcome, block, unwelcome, unblock.
     * sender: the address or *@domain the action was about ("" for open).
     */
    static synchronized void record(String action, String user, String sender) {
        try {
            RECENT.addLast(new JSONObject().put("action", action).put("user", Anomalies.clean(user, 254))
                .put("sender", Anomalies.clean(sender, 255)).put("time", System.currentTimeMillis()));
            while (RECENT.size() > KEEP) {
                RECENT.removeFirst();
            }
        } catch (Exception e) {
            // not essential
        }
    }

    /** Newest first. */
    static synchronized JSONArray list() {
        List<JSONObject> l = new ArrayList<>(RECENT);
        JSONArray a = new JSONArray();
        for (int i = l.size() - 1; i >= 0; i--) {
            a.put(l.get(i));
        }
        return a;
    }

    /** For tests. */
    static synchronized void clear() {
        RECENT.clear();
    }

    /** kv: key, value, key, value ... (values cleaned, quoted when they contain spaces or '='). */
    static void log(String event, String... kv) {
        String line = line(event, kv);
        ZimbraLog.extensions.info("%s: %s", JtZbrPmgExtension.NAME, line);
        Syslog.send("notice", line);
    }

    static String line(String event, String... kv) {
        StringBuilder sb = new StringBuilder("event=").append(event);
        for (int i = 0; i + 1 < kv.length; i += 2) {
            String v = Anomalies.clean(kv[i + 1], 400);
            sb.append(' ').append(kv[i]).append('=');
            if (v.isEmpty()) {
                sb.append('-');
            } else if (v.indexOf(' ') >= 0 || v.indexOf('=') >= 0) {
                sb.append('"').append(v).append('"');
            } else {
                sb.append(v);
            }
        }
        return sb.toString();
    }
}
