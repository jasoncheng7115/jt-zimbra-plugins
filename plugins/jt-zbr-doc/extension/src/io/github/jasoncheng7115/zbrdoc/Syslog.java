package io.github.jasoncheng7115.zbrdoc;

import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * System log (facility user, tag jt-zbr-doc; /var/log/syslog or /var/log/messages, same facility and line format as
 * jt-zbr-ai) through logger(1) with fixed arguments and no shell. One background
 * thread with a bounded queue, so a request never waits for it, and at most {@link #PER_MINUTE} lines a minute, so a
 * flood of requests cannot flood the log. Callers pass text that is already free of control characters.
 */
final class Syslog {

    static final int PER_MINUTE = 120;
    /** high-severity anomalies have their own budget: a flood of lesser events cannot hide them */
    static final int HIGH_PER_MINUTE = 60;
    private static final String[] BIN = { "/usr/bin/logger", "/bin/logger" };
    private static final ExecutorService LOGGER = new ThreadPoolExecutor(1, 1, 60, TimeUnit.SECONDS,
        new LinkedBlockingQueue<>(500), r -> {
            Thread t = new Thread(r, "jt-zbr-doc-syslog");
            t.setDaemon(true);
            return t;
        }, new ThreadPoolExecutor.DiscardPolicy());
    private static long minuteStart;
    private static int minuteLines, suppressed, highLines, highSuppressed;

    private Syslog() {
    }

    /** prio: "info", "notice", "warning". */
    static void send(String prio, String line) {
        send(prio, line, false);
    }

    /** high: a high-severity anomaly, counted against {@link #HIGH_PER_MINUTE} instead of the shared budget. */
    static synchronized void send(String prio, String line, boolean high) {
        long now = System.currentTimeMillis();
        if (now - minuteStart > 60_000) {
            if (suppressed > 0) {
                exec("warning", "log lines suppressed=" + suppressed + " (more than " + PER_MINUTE + " a minute)");
            }
            if (highSuppressed > 0) {
                exec("warning", "high severity lines suppressed=" + highSuppressed + " (more than " + HIGH_PER_MINUTE + " a minute)");
            }
            minuteStart = now;
            minuteLines = 0;
            suppressed = 0;
            highLines = 0;
            highSuppressed = 0;
        }
        if (high) {
            if (highLines >= HIGH_PER_MINUTE) {
                highSuppressed++;
                return;
            }
            highLines++;
            exec(prio, line);
            return;
        }
        if (minuteLines >= PER_MINUTE) {
            suppressed++;
            return;
        }
        minuteLines++;
        exec(prio, line);
    }

    private static void exec(String prio, String line) {
        String bin = null;
        for (String b : BIN) {
            if (Files.isExecutable(Paths.get(b))) {
                bin = b;
                break;
            }
        }
        if (bin == null) {
            return;   // mailbox.log still has it
        }
        final String exe = bin;
        final String p = "user." + prio;
        LOGGER.execute(() -> {
            try {
                Process pr = new ProcessBuilder(exe, "-t", JtZbrDocExtension.NAME, "-p", p, "--", line)
                    .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
                if (!pr.waitFor(5, TimeUnit.SECONDS)) {
                    pr.destroyForcibly();
                }
            } catch (Exception e) {
                // mailbox.log still has it
            }
        });
    }

    static void shutdown() {
        LOGGER.shutdown();
    }
}
