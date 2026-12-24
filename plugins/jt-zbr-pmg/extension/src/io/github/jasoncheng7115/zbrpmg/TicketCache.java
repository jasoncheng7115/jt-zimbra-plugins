package io.github.jasoncheng7115.zbrpmg;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * PMG quarantine tickets of this server's users, kept for an hour so that not every count or list call needs a new one.
 *
 * All of them belong to one scope (the settings and the client key in use): when that changes, everything is dropped.
 * They are also dropped when PMG says that this server is no longer enrolled, and those of a domain when PMG no longer
 * accepts the domain. PMG's tickets are signed, not stored: a ticket already issued stays valid on PMG until it expires
 * (2 hours); dropping it here only means that this server stops using it.
 */
final class TicketCache {

    private final int max;
    private final Map<String, Object[]> map;   // email -> {ticket, csrf, until}; the oldest leaves when it is full
    private String scope = "";
    private long gen;

    TicketCache(int max) {
        this.max = max;
        this.map = new LinkedHashMap<String, Object[]>() {
            private static final long serialVersionUID = 1L;

            @Override
            protected boolean removeEldestEntry(Map.Entry<String, Object[]> e) {
                return super.size() > TicketCache.this.max;
            }
        };
    }

    /** The generation of this scope; a scope other than the last one empties the cache. */
    synchronized long begin(String s) {
        if (!s.equals(scope)) {
            clear();
            scope = s;
        }
        return gen;
    }

    synchronized Object[] get(String email, long now) {
        Object[] t = map.get(email);
        if (t != null && now >= (Long) t[2]) {
            map.remove(email);
            return null;
        }
        return t;
    }

    /** Keeps a ticket, unless the cache was emptied since {@link #begin} (the ticket was asked for before that). */
    synchronized void put(long generation, String email, Object[] t) {
        if (generation == gen) {
            map.remove(email);
            map.put(email, t);
        }
    }

    synchronized void clear() {
        map.clear();
        gen++;
    }

    synchronized void dropDomain(String email) {
        String d = email.substring(email.lastIndexOf('@') + 1);
        map.keySet().removeIf(k -> k.endsWith("@" + d));
        gen++;
    }

    synchronized int size() {
        return map.size();
    }
}
