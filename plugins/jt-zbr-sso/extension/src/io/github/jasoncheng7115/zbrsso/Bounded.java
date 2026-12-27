package io.github.jasoncheng7115.zbrsso;

import java.util.LinkedHashMap;
import java.util.Map;

/** A map that never grows over a limit: the entry not used for the longest time goes first. Callers synchronize. */
final class Bounded<K, V> extends LinkedHashMap<K, V> {

    private static final long serialVersionUID = 1L;
    private final int max;

    Bounded(int max) {
        super(64, 0.75f, true);
        this.max = max;
    }

    @Override
    protected boolean removeEldestEntry(Map.Entry<K, V> e) {
        return size() > max;
    }
}
