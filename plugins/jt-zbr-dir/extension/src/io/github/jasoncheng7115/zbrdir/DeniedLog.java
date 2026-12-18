package io.github.jasoncheng7115.zbrdir;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Rate limit for logging refusals: at most once a minute per narrow network (/64 or address), at most 10 a minute
 * per wide network (/48 or /24), and at most 60 a minute in all. Everything over that is only counted.
 */
final class DeniedLog {

    /** Separate budgets: anonymous sources, signed-in sessions, and import sources on the allow list. */
    static final int ANON = 0, AUTH = 1, IMPORT = 2;
    private static final Map<String, Integer> SEEN = new ConcurrentHashMap<>();
    private static volatile long minute;
    private static final int[] TOTAL = new int[3];

    private DeniedLog() {
    }

    /** Keys for an address: narrow and wide network; for a non-address key the key itself. */
    static String[] nets(String ip) {
        byte[] b = Cidr.literal(ip == null ? "" : ip.toLowerCase(java.util.Locale.ROOT));
        if (b == null) {
            return new String[] { "k:" + ip, null };
        }
        if (b.length == 16) {
            return new String[] { "n:" + Util.hex(java.util.Arrays.copyOf(b, 8)), "w:" + Util.hex(java.util.Arrays.copyOf(b, 6)) };
        }
        return new String[] { "n:" + ip, "w:" + (b[0] & 0xff) + "." + (b[1] & 0xff) + "." + (b[2] & 0xff) };
    }

    static boolean due(String ip) {
        return due(ip, ANON);
    }

    static synchronized boolean due(String ip, int cls) {
        long m = System.currentTimeMillis() / 60_000L;
        if (m != minute) {
            minute = m;
            SEEN.clear();
            java.util.Arrays.fill(TOTAL, 0);
        }
        if (TOTAL[cls] >= 60 || SEEN.size() >= 30000) {
            Stats.inc("refusals_not_logged", 1);
            return false;
        }
        String[] k = nets(ip);
        k[0] = cls + k[0];
        if (k[1] != null) {
            k[1] = cls + k[1];
        }
        if (SEEN.containsKey(k[0]) || (k[1] != null && SEEN.getOrDefault(k[1], 0) >= 10)) {
            Stats.inc("refusals_not_logged", 1);
            return false;
        }
        SEEN.put(k[0], 1);
        if (k[1] != null) {
            SEEN.merge(k[1], 1, Integer::sum);
        }
        TOTAL[cls]++;
        return true;
    }
}
