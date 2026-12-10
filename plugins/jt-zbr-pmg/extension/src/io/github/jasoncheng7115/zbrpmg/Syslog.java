package io.github.jasoncheng7115.zbrpmg;

import java.nio.file.Files;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * System log (facility user, tag jt-zbr-pmg; /var/log/syslog or /var/log/messages, same facility and line format as
 * jt-zbr-ai and jt-zbr-doc) through logger(1) with fixed arguments and no shell. One background
 * thread with a bounded queue, so a request never waits for it, and at most {@link #PER_MINUTE} lines a minute, so a
 * flood of requests cannot flood the log. Callers pass text that is already free of control characters.
 */
final class Syslog {

    static final int PER_MINUTE = 120;
    /** high-severity anomalies have their own budget: a flood of lesser events cannot hide them */
    static final int HIGH_PER_MINUTE = 60;
    /** high-severity anomalies without an account (anyone on the internet can cause them): a small budget of their own */
    static final int UNAUTH_HIGH_PER_MINUTE = 20;
    /** other lines caused by requests without an account (refusals, their summaries): their own budget, so they can
     * never use up the shared one that carries the refusals of signed-in users */
    static final int UNAUTH_PER_MINUTE = 40;
    private static final ExecutorService LOGGER = new ThreadPoolExecutor(1, 1, 60, TimeUnit.SECONDS,
        new LinkedBlockingQueue<>(500), r -> {
            Thread t = new Thread(r, "jt-zbr-pmg-syslog");
            t.setDaemon(true);
            return t;
        }, new ThreadPoolExecutor.DiscardPolicy());
    private static long minuteStart;
    private static int minuteLines, suppressed, highLines, highSuppressed, unauthLines, unauthSuppressed, uLines, uSuppressed;

    private Syslog() {
    }

    /** prio: "info", "notice", "warning". */
    static void send(String prio, String line) {
        send(prio, line, false);
    }

    /** high: a high-severity anomaly, counted against {@link #HIGH_PER_MINUTE} instead of the shared budget. */
    static synchronized void send(String prio, String line, boolean high) {
        tick(System.currentTimeMillis());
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

    /** A line caused by a request without an account (not high severity): budget {@link #UNAUTH_PER_MINUTE}. */
    static synchronized void sendUnauth(String prio, String line) {
        tick(System.currentTimeMillis());
        if (uLines >= UNAUTH_PER_MINUTE) {
            uSuppressed++;
            return;
        }
        uLines++;
        exec(prio, line);
    }

    /** A high-severity anomaly without an account: its own budget of {@link #UNAUTH_HIGH_PER_MINUTE}. */
    static synchronized void sendUnauthHigh(String prio, String line) {
        tick(System.currentTimeMillis());
        if (unauthLines >= UNAUTH_HIGH_PER_MINUTE) {
            unauthSuppressed++;
            return;
        }
        unauthLines++;
        exec(prio, line);
    }

    /**
     * Starts a new minute when the last one is over and writes how many lines were left out in it. Called before
     * every line and once a minute by a timer ({@link Activity}), so the summary is written even when nothing follows.
     */
    static synchronized void tick(long now) {
        if (now - minuteStart <= 60_000 && now >= minuteStart) {
            return;
        }
        if (suppressed > 0) {
            exec("warning", "log lines suppressed=" + suppressed + " (more than " + PER_MINUTE + " a minute)");
        }
        if (highSuppressed > 0) {
            exec("warning", "high severity lines suppressed=" + highSuppressed + " (more than " + HIGH_PER_MINUTE + " a minute)");
        }
        if (unauthSuppressed > 0) {
            exec("warning", "high severity lines without an account suppressed=" + unauthSuppressed + " (more than "
                + UNAUTH_HIGH_PER_MINUTE + " a minute)");
        }
        if (uSuppressed > 0) {
            exec("warning", "lines of requests without an account suppressed=" + uSuppressed + " (more than "
                + UNAUTH_PER_MINUTE + " a minute)");
        }
        uLines = 0;
        uSuppressed = 0;
        minuteStart = now;
        minuteLines = 0;
        suppressed = 0;
        highLines = 0;
        highSuppressed = 0;
        unauthLines = 0;
        unauthSuppressed = 0;
    }

    private static void exec(String prio, String line) {
        String bin = null;
        for (java.nio.file.Path b : Config.LOGGER) {
            if (Files.isExecutable(b)) {
                bin = b.toString();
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
                Process pr = new ProcessBuilder(exe, "-t", JtZbrPmgExtension.NAME, "-p", p, "--", line)
                    .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
                if (!pr.waitFor(5, TimeUnit.SECONDS)) {
                    pr.destroyForcibly();
                }
            } catch (java.io.IOException | RuntimeException e) {
                // mailbox.log still has it
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
    }

    static void shutdown() {
        LOGGER.shutdown();
    }
}
