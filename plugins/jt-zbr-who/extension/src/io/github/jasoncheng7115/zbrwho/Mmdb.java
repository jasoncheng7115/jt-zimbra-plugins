package io.github.jasoncheng7115.zbrwho;

import java.io.IOException;
import java.net.InetAddress;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Reads a MaxMind database (format 2.0). Written for files from a download: every position and depth is checked. */
final class Mmdb {
    private static final byte[] MARK = "\u00ab\u00cd\u00efMaxMind.com".getBytes(StandardCharsets.ISO_8859_1);
    private static final int MAX_DEPTH = 12, MAX_ITEMS = 2000;
    private final ByteBuffer b;
    private final int nodes, bits, data, v4;
    final long built;
    final String type;

    Mmdb(Path p) throws IOException {
        try (FileChannel c = FileChannel.open(p, StandardOpenOption.READ)) {
            if (c.size() > 1L << 30) { throw new IOException("the database is too large"); }
            b = c.map(FileChannel.MapMode.READ_ONLY, 0, c.size());
        }
        int at = -1;
        for (int i = b.capacity() - MARK.length; i >= Math.max(0, b.capacity() - (1 << 17)) && at < 0; i--) {
            int k = 0;
            while (k < MARK.length && b.get(i + k) == MARK[k]) { k++; }
            if (k == MARK.length) { at = i + k; }
        }
        if (at < 0) { throw new IOException("no MaxMind database"); }
        try {
            Map<?, ?> m = (Map<?, ?>) new Reader(at, at).value(0);
            nodes = ((Number) m.get("node_count")).intValue();
            bits = ((Number) m.get("record_size")).intValue();
            built = ((Number) m.get("build_epoch")).longValue() * 1000;
            type = String.valueOf(m.get("database_type"));
            int version = ((Number) m.get("ip_version")).intValue();
            if (nodes <= 0 || bits != 24 && bits != 28 && bits != 32 || (long) nodes * bits / 4 + 16 > b.capacity()) { throw new IOException("damaged database"); }
            data = nodes * bits / 4 + 16;
            int n = 0;
            if (version == 6) { for (int i = 0; i < 96 && n < nodes; i++) { n = record(n, 0); } }
            v4 = n;
        } catch (RuntimeException e) {
            throw new IOException("damaged database", e);
        }
    }

    private int record(int node, int side) {
        int p = node * bits / 4;
        if (bits == 24) { p += side * 3; return (b.get(p) & 255) << 16 | (b.get(p + 1) & 255) << 8 | b.get(p + 2) & 255; }
        if (bits == 32) { return b.getInt(p + side * 4); }
        int mid = b.get(p + 3) & 255;
        p += side * 4;
        return (side == 0 ? mid >> 4 : mid & 15) << 24 | (b.get(p) & 255) << 16 | (b.get(p + 1) & 255) << 8 | b.get(p + 2) & 255;
    }

    /** @return the entry of an address, or null */
    Map<?, ?> get(InetAddress a) throws IOException {
        byte[] ip = a.getAddress();
        int n = ip.length == 4 ? v4 : 0;
        try {
            for (int i = 0; i < ip.length * 8 && n < nodes; i++) { n = record(n, ip[i / 8] >> 7 - i % 8 & 1); }
            if (n <= nodes) { return null; }
            Object o = new Reader(data, n - nodes - 16 + data).value(0);
            return o instanceof Map ? (Map<?, ?>) o : null;
        } catch (RuntimeException e) {
            throw new IOException("damaged database", e);
        }
    }

    private final class Reader {
        private final int base;
        private int p, items;

        Reader(int base, int p) { this.base = base; this.p = p; }

        private int u() { return b.get(p++) & 255; }

        private long number(int n) {
            long v = 0;
            while (n-- > 0) { v = v << 8 | u(); }
            return v;
        }

        Object value(int depth) {
            if (depth > MAX_DEPTH || ++items > MAX_ITEMS) { throw new IllegalStateException("too deep"); }
            int c = u(), t = c >> 5;
            if (t == 1) {   // points to somewhere else in the data
                int s = c >> 3 & 3, v = c & 7;
                int to = s == 0 ? v << 8 | u() : s == 1 ? (v << 16 | (int) number(2)) + 2048 : s == 2 ? (v << 24 | (int) number(3)) + 526336 : (int) number(4);
                int back = p;
                p = base + to;
                Object o = value(depth + 1);
                p = back;
                return o;
            }
            if (t == 0) { t = 7 + u(); }
            int n = c & 31;
            if (n == 29) { n = 29 + u(); } else if (n == 30) { n = 285 + (int) number(2); } else if (n == 31) { n = 65821 + (int) number(3); }
            switch (t) {
                case 2: case 4: {
                    if (n > 1 << 16) { throw new IllegalStateException("too long"); }
                    byte[] s = new byte[n];
                    for (int i = 0; i < n; i++) { s[i] = b.get(p++); }
                    return new String(s, StandardCharsets.UTF_8);
                }
                case 3: return Double.longBitsToDouble(number(8));
                case 15: return (double) Float.intBitsToFloat((int) number(4));
                case 5: case 6: case 8: case 9: return number(n);
                case 10: p += n; return 0L;
                case 14: return n != 0;
                case 7: {
                    Map<Object, Object> m = new HashMap<>();
                    for (int i = 0; i < n; i++) { Object k = value(depth + 1); m.put(k, value(depth + 1)); }
                    return m;
                }
                case 11: {
                    List<Object> l = new ArrayList<>();
                    for (int i = 0; i < n; i++) { l.add(value(depth + 1)); }
                    return l;
                }
                default: throw new IllegalStateException("type " + t);
            }
        }
    }
}
