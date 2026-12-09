package io.github.jasoncheng7115.zbrdoc;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Fixed-window counter per key (an account id, an address prefix): at most {@code max} events per {@code windowMs}.
 * Memory is bounded: at most {@code maxKeys} keys; when full, expired windows are dropped first, then the oldest key.
 */
final class RateLimit {

    private final int max;
    private final long windowMs;
    private final int maxKeys;
    private final Map<String, long[]> map = new LinkedHashMap<>();   // key -> {window start, count}

    RateLimit(int max, long windowMs, int maxKeys) {
        this.max = max;
        this.windowMs = windowMs;
        this.maxKeys = maxKeys;
    }

    /** Counts one event for the key; false when the key is over its limit in the current window (not counted). */
    synchronized boolean allow(String key, long now) {
        long[] w = map.get(key);
        if (w == null || now - w[0] >= windowMs || now < w[0]) {
            if (w == null && map.size() >= maxKeys) {
                prune(now);
            }
            map.remove(key);
            map.put(key, new long[] {now, 1});
            return true;
        }
        if (w[1] >= max) {
            return false;
        }
        w[1]++;
        return true;
    }

    synchronized int size() {
        return map.size();
    }

    private void prune(long now) {
        map.values().removeIf(w -> now - w[0] >= windowMs || now < w[0]);
        Iterator<String> it = map.keySet().iterator();
        while (map.size() >= maxKeys && it.hasNext()) {
            it.next();
            it.remove();
        }
    }
}
