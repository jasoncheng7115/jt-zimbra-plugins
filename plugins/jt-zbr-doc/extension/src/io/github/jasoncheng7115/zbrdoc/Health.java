package io.github.jasoncheng7115.zbrdoc;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * Is a doc server reachable? Its discovery document is fetched with a short timeout ({@link #PROBE_TIMEOUT_MS}); the
 * answer is kept {@link #TTL_MS}. Probes run on a small pool of background threads:
 *  - {@link #probeUnknown}: servers never checked are probed in parallel, the caller waits at most a few seconds
 *    (called before the per-file routing lock is taken, so other opens never wait on it);
 *  - {@link #upCached}: never waits; an answer older than TTL_MS is used once more while a background probe runs; a
 *    server never checked is "unknown" (null) until its probe answers.
 * A failed discovery fetch marks the server down at once ({@link #markDown}); every open re-probes, in the background,
 * the servers whose answer is older than TTL_MS, down ones included ({@link Routing#warm}); a probe that finds a server
 * reachable again fetches its discovery again ({@link #onUp}). In memory, per mailbox server.
 */
final class Health {

    static final int PROBE_TIMEOUT_MS = 3_000;
    static final long TTL_MS = 45_000L;

    private static final class State {
        final boolean up;
        final long checked;

        State(boolean up, long checked) {
            this.up = up;
            this.checked = checked;
        }
    }

    private static final Map<String, State> STATES = new ConcurrentHashMap<>();
    private static final Map<String, Boolean> PROBING = new ConcurrentHashMap<>();
    private static final ExecutorService PROBES = new ThreadPoolExecutor(4, 4, 60, TimeUnit.SECONDS,
        new LinkedBlockingQueue<>(50), r -> {
            Thread t = new Thread(r, "jt-zbr-doc-health");
            t.setDaemon(true);
            return t;
        }, new ThreadPoolExecutor.AbortPolicy());

    static {
        ((ThreadPoolExecutor) PROBES).allowCoreThreadTimeOut(true);
    }

    /** the probe (replaceable in tests): url -> reachable */
    static volatile java.util.function.Predicate<String> prober = Health::probe;
    /** called when a probe finds a server reachable that was down or never checked: fetch its discovery again */
    static volatile java.util.function.Consumer<Settings.Server> onUp = Discovery::refresh;

    private Health() {
    }

    private static String key(Settings.Server s) {
        return s.id + "|" + s.url;
    }

    /** Starts a background probe unless one runs for this server; null when the pool refused it. */
    private static Future<?> startProbe(Settings.Server s) {
        final String k = key(s);
        if (PROBING.putIfAbsent(k, Boolean.TRUE) != null) {
            return null;
        }
        final String url = s.url;
        try {
            return PROBES.submit(() -> {
                try {
                    boolean up = prober.test(url);
                    State before = STATES.get(k);
                    if (up && (before == null || !before.up)) {
                        try {
                            onUp.accept(s);   // back (or first seen): its cached discovery may be a stored failure,
                        } catch (Exception e) {   // fetch it before the server counts as reachable again
                            // the next open fetches it
                        }
                    }
                    STATES.put(k, new State(up, System.currentTimeMillis()));
                } finally {
                    PROBING.remove(k);
                }
            });
        } catch (java.util.concurrent.RejectedExecutionException e) {
            PROBING.remove(k);   // pool busy: the next call tries again
            return null;
        }
    }

    /**
     * Never waits: the last answer (refreshed in the background when old); null when never checked (its probe is
     * started; the router tries such a server only when none is known to be reachable).
     */
    static Boolean upCached(Settings.Server s) {
        State st = STATES.get(key(s));
        if (st == null || System.currentTimeMillis() - st.checked > TTL_MS) {
            startProbe(s);
        }
        return st == null ? null : st.up;
    }

    /** Probes the enabled servers never checked, in parallel; waits at most PROBE_TIMEOUT_MS plus a little. */
    static void probeUnknown(List<Settings.Server> servers) {
        List<Future<?>> running = new ArrayList<>();
        for (Settings.Server s : servers) {
            if (s.enabled && !STATES.containsKey(key(s))) {
                Future<?> f = startProbe(s);
                if (f != null) {
                    running.add(f);
                }
            }
        }
        long end = System.currentTimeMillis() + PROBE_TIMEOUT_MS + 500;
        for (Future<?> f : running) {
            try {
                f.get(Math.max(1, end - System.currentTimeMillis()), TimeUnit.MILLISECONDS);
            } catch (Exception e) {
                // not answered in time: counts as unreachable until it does
            }
        }
    }

    /** A failed discovery fetch: mark the server down until the next probe. */
    static void markDown(Settings.Server s) {
        STATES.put(key(s), new State(false, System.currentTimeMillis()));
    }

    /** For tests: set a state directly. */
    static void set(Settings.Server s, boolean up, long checked) {
        STATES.put(key(s), new State(up, checked));
    }

    /** For the console: last known state, or null when never checked. */
    static Boolean known(Settings.Server s) {
        State st = STATES.get(key(s));
        return st == null ? null : st.up;
    }

    static void clear() {
        STATES.clear();
    }

    private static boolean probe(String url) {
        try {
            byte[] b = Discovery.httpGet(url + "/hosting/discovery", Discovery.MAX_BYTES, PROBE_TIMEOUT_MS);
            return b != null && b.length > 0;
        } catch (Exception e) {
            return false;
        }
    }
}
