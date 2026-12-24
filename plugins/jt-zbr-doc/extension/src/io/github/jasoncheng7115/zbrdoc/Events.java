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
 * token_bad, fwd, admin, unlock (one that is not the normal case), save_other_server (saved while the file is open, not
 * locked, on another document server).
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
    /** first-per-prefix lines of unauthenticated refusals: their own budget, so many sources cannot use up the one above */
    static final int UNAUTH_PER_MINUTE = 60;
    private static long unauthMinute;
    private static int unauthLines, unauthSuppressed;
    private static final ArrayDeque<JSONObject> RECENT = new ArrayDeque<>();
    /** unauthenticated refusals (event|reason|address prefix) already written this minute -> how many more came */
    static final int MAX_REPEAT_KEYS = 5000;
    private static final java.util.LinkedHashMap<String, int[]> REPEATS = new java.util.LinkedHashMap<>();
    private static long repeatMinute;
    private static final java.util.concurrent.ScheduledExecutorService TIMER =
        java.util.concurrent.Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "jt-zbr-doc-events");
            t.setDaemon(true);
            return t;
        });

    static {
        // once a minute: write the "suppressed" / "repeated" summaries even when no further event arrives
        TIMER.scheduleAtFixedRate(() -> {
            try {
                tick(System.currentTimeMillis());
            } catch (Throwable e) {
                // never let the timer die
            }
        }, 60, 60, java.util.concurrent.TimeUnit.SECONDS);
    }

    private Events() {
    }

    /**
     * A refused request without an account (bad token, bad signature): the first one per event, reason and address
     * prefix (/24, /48) in a minute is written; the rest are counted and written as one "repeated=N" line when the
     * minute is over. One noisy source can then neither use up the log budgets nor hide other lines.
     */
    static void logUnauth(String event, String reason, String ip) {
        String pfx = Anomalies.prefix(Anomalies.clean(ip, 64));
        String key = event + "|" + reason + "|" + pfx;
        synchronized (REPEATS) {
            rollRepeats(System.currentTimeMillis());
            int[] c = REPEATS.get(key);
            if (c != null) {
                c[0]++;
                return;
            }
            if (REPEATS.size() >= MAX_REPEAT_KEYS) {
                key = event + "|" + reason + "|" + Anomalies.MERGED;
                c = REPEATS.get(key);
                if (c != null) {
                    c[0]++;
                    return;
                }
                pfx = Anomalies.MERGED;
            }
            REPEATS.put(key, new int[1]);
        }
        if (!unauthBudget(System.currentTimeMillis())) {
            return;
        }
        write(event, false, "reason", reason, "ip", pfx.equals(Anomalies.MERGED) ? "many" : ip);
    }

    static synchronized boolean unauthBudget(long now) {
        unauthBudgetRoll(now);
        if (unauthLines >= UNAUTH_PER_MINUTE) {
            unauthSuppressed++;
            return false;
        }
        unauthLines++;
        return true;
    }

    private static synchronized void unauthBudgetRoll(long now) {
        if (now - unauthMinute > 60_000 || now < unauthMinute) {
            if (unauthSuppressed > 0) {
                String line = "event=unauth_suppressed count=" + unauthSuppressed + " (more than " + UNAUTH_PER_MINUTE
                    + " sources of refused requests without an account in a minute)";
                ZimbraLog.extensions.warn("%s: %s", JtZbrDocExtension.NAME, line);
                Syslog.sendUnauth("warning", line);
            }
            unauthMinute = now;
            unauthLines = 0;
            unauthSuppressed = 0;
        }
    }

    /** stops the summary timer (extension unloaded) */
    static void shutdown() {
        TIMER.shutdownNow();
    }

    /** Ends the repeat minute: one summary line per key that repeated (caller holds REPEATS). */
    private static void rollRepeats(long now) {
        if (now - repeatMinute <= 60_000 && now >= repeatMinute) {
            return;
        }
        java.util.List<String> lines = new ArrayList<>();
        for (java.util.Map.Entry<String, int[]> e : REPEATS.entrySet()) {
            if (e.getValue()[0] > 0) {
                String[] k = e.getKey().split("\\|", 3);
                lines.add("event=" + k[0] + " reason=" + k[1] + " ip=" + k[2] + " repeated=" + e.getValue()[0] + " (in the last minute)");
            }
        }
        REPEATS.clear();
        repeatMinute = now;
        for (String line : lines.size() > 20 ? lines.subList(0, 20) : lines) {
            ZimbraLog.extensions.warn("%s: %s", JtZbrDocExtension.NAME, line);
            Syslog.sendUnauth("warning", line);
        }
        if (lines.size() > 20) {
            String more = "event=repeated more_sources=" + (lines.size() - 20) + " (in the last minute)";
            ZimbraLog.extensions.warn("%s: %s", JtZbrDocExtension.NAME, more);
            Syslog.sendUnauth("warning", more);
        }
    }

    /** Timer and tests: end the minute of every budget that is over, writing its summary lines. */
    static void tick(long now) {
        synchronized (REPEATS) {
            rollRepeats(now);
        }
        warnBudgetRoll(now);
        unauthBudgetRoll(now);
        Syslog.tick(now);
    }

    static synchronized int repeatKeys() {
        synchronized (REPEATS) {
            return REPEATS.size();
        }
    }

    /** kv: key, value, key, value ... (values cleaned and quoted when they contain spaces). */
    static void log(String event, String... kv) {
        write(event, true, kv);
    }

    /** sharedBudget false: a refusal without an account; the caller applied its own budget, and syslog uses the
     * budget for requests without an account */
    private static void write(String event, boolean sharedBudget, String... kv) {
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
            || event.equals("save_unchecked") || event.equals("unlock"));
        if (warn && sharedBudget && !warnBudget(System.currentTimeMillis())) {
            return;   // a flood of refused requests must not flood mailbox.log
        }
        if (warn) {
            ZimbraLog.extensions.warn("%s: %s", JtZbrDocExtension.NAME, line);
        } else {
            ZimbraLog.extensions.info("%s: %s", JtZbrDocExtension.NAME, line);
        }
        if (sharedBudget) {
            Syslog.send(warn ? "warning" : "info", line);
        } else {
            Syslog.sendUnauth("warning", line);
        }
    }

    /** true when one more warning line may be written in this minute; logs how many were left out before. */
    static synchronized boolean warnBudget(long now) {
        warnBudgetRoll(now);
        if (warnLines >= WARN_PER_MINUTE) {
            warnSuppressed++;
            return false;
        }
        warnLines++;
        return true;
    }

    private static synchronized void warnBudgetRoll(long now) {
        if (now - warnMinute > 60_000 || now < warnMinute) {
            if (warnSuppressed > 0) {
                ZimbraLog.extensions.warn("%s: event lines suppressed=%d (more than %d a minute)", JtZbrDocExtension.NAME,
                    warnSuppressed, WARN_PER_MINUTE);
            }
            warnMinute = now;
            warnLines = 0;
            warnSuppressed = 0;
        }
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
