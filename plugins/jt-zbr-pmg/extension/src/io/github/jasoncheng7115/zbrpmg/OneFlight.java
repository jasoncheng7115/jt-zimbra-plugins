package io.github.jasoncheng7115.zbrpmg;

import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

/**
 * One cached value whose loading can be slow (DNS, LDAP): at most one thread loads it. The others get the previous value
 * meanwhile, or, when there is none yet, wait for the one that loads, for a limited time. No lock is held while loading.
 */
final class OneFlight<T> {

    /** A value and how long it may be used. */
    static final class Loaded<T> {
        final T value;
        final long ttlMs;

        Loaded(T value, long ttlMs) {
            this.value = value;
            this.ttlMs = ttlMs;
        }
    }

    private long key = -1;
    private T value;
    private long until;
    private FutureTask<T> running;
    private long runningKey = -1;

    /** The value for key (another key: loaded again). Throws when loading fails or takes the waiting thread too long. */
    T get(long k, Callable<Loaded<T>> loader, long waitMs) throws Exception {
        FutureTask<T> run;
        boolean mine = false;
        synchronized (this) {
            boolean same = value != null && key == k;
            if (same && System.nanoTime() - until < 0) {
                return value;
            }
            if (running == null || runningKey != k) {
                running = new FutureTask<>(() -> {
                    Loaded<T> l = loader.call();
                    synchronized (this) {
                        key = k;
                        value = l.value;
                        until = System.nanoTime() + l.ttlMs * 1_000_000L;
                    }
                    return l.value;
                });
                runningKey = k;
                mine = true;
            } else if (same) {
                return value;
            }
            run = running;
        }
        if (mine) {
            try {
                run.run();
            } finally {
                synchronized (this) {
                    if (running == run) {
                        running = null;
                    }
                }
            }
        }
        return run.get(waitMs, TimeUnit.MILLISECONDS);
    }
}
