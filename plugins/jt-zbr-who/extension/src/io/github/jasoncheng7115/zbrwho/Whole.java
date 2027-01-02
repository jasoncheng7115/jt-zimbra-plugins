package io.github.jasoncheng7115.zbrwho;

import java.io.IOException;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/** All accounts of a server: by address, by account and per hour. Those of several servers can be added up. */
final class Whole {
    static final int MAX_GROUPS = 50_000, MAX_PAIRS = 500_000, MAX_OTHER = 1000;
    private static final long HOUR = 3_600_000L;
    final Map<String, Group> ips = new HashMap<>(), accounts = new HashMap<>();
    final Map<Long, long[]> hours = new TreeMap<>();
    boolean cut;
    private int room = MAX_PAIRS;

    static final class Group {
        long ok, failed, last, servers;
        final Set<String> other = new HashSet<>();
    }

    private interface Take { void row(Store.Key k, Store.Sum s); }

    private static void each(Store store, long from, Take t) throws IOException {
        LocalDate end = LocalDate.now(ZoneOffset.UTC);
        for (LocalDate d = Store.day(from / HOUR); !d.isAfter(end); d = d.plusDays(1)) {
            store.day(d, r -> {
                Store.Key k = (Store.Key) r[0];
                Store.Sum s = (Store.Sum) r[1];
                if (s.last >= from && k.by().isEmpty()) { t.row(k, s); }   // the one that read a shared folder is there under its own account
            });
        }
    }

    static Whole read(Store store, long from) throws IOException {
        Whole w = new Whole();
        each(store, from, (k, s) -> {
            boolean good = k.result() == Entry.Result.OK;
            long ok = good ? s.count : 0, failed = good ? 0 : s.count;
            long[] h = w.hours.computeIfAbsent(k.hour(), x -> new long[2]);
            h[0] += ok;
            h[1] += failed;
            w.add(w.ips, k.ip(), ok, failed, s.last, k.account());
            w.add(w.accounts, k.account(), ok, failed, s.last, k.ip());
        });
        return w;
    }

    /** only the accounts one address was used for */
    static Whole read(Store store, long from, String ip) throws IOException {
        Whole w = new Whole();
        each(store, from, (k, s) -> {
            boolean good = k.result() == Entry.Result.OK;
            if (k.ip().equals(ip)) { w.add(w.accounts, k.account(), good ? s.count : 0, good ? 0 : s.count, s.last, k.way().name()); }
        });
        return w;
    }

    private Group add(Map<String, Group> m, String name, long ok, long failed, long last, String... other) {
        Group g = m.get(name);
        if (g == null) {
            if (m.size() >= MAX_GROUPS) { cut = true; return null; }
            m.put(name, g = new Group());
        }
        g.ok += ok;
        g.failed += failed;
        g.last = Math.max(g.last, last);
        for (String o : other) { if (room > 0 && g.other.size() < MAX_OTHER && g.other.add(o)) { room--; } }
        return g;
    }

    void from(int server) {
        for (Group g : ips.values()) { g.servers = 1L << server; }
        for (Group g : accounts.values()) { g.servers = 1L << server; }
    }

    void add(Whole o) {
        o.hours.forEach((h, n) -> { long[] x = hours.computeIfAbsent(h, y -> new long[2]); x[0] += n[0]; x[1] += n[1]; });
        add(ips, o.ips);
        add(accounts, o.accounts);
        cut |= o.cut;
    }

    private void add(Map<String, Group> to, Map<String, Group> from) {
        from.forEach((n, g) -> {
            Group x = add(to, n, g.ok, g.failed, g.last, g.other.toArray(new String[0]));
            if (x != null) { x.servers |= g.servers; }
        });
    }

    /** @param ways as for read */
    void write(Wire.Out out, boolean ways) {
        if (cut) { out.cut(); }
        for (Map.Entry<Long, long[]> h : hours.entrySet()) { out.line("H", Math.max(0, h.getKey()), Math.max(0, h.getValue()[0]), Math.max(0, h.getValue()[1])); }
        List<Object[]> l = new ArrayList<>();   // the most active ones first, should there be too many
        ips.forEach((n, g) -> l.add(new Object[] {"I", n, g}));
        accounts.forEach((n, g) -> l.add(new Object[] {"A", n, g}));
        l.sort((a, b) -> Long.compare(Math.max(((Group) b[2]).ok, ((Group) b[2]).failed), Math.max(((Group) a[2]).ok, ((Group) a[2]).failed)));
        for (Object[] x : l) {
            Group g = (Group) x[2];
            boolean ip = x[0].equals("I");   // a damaged row here must not spoil the whole answer there
            List<Object> f = new ArrayList<>(List.of(x[0], ip ? Address.clean((String) x[1]) : Text.clean((String) x[1], 256), Math.max(0, g.ok), Math.max(0, g.failed), Math.max(0, g.last)));
            for (String o : g.other) { f.add(ip || ways ? Text.clean(o, 256) : Address.clean(o)); }
            if (!out.line(f.toArray())) { return; }
        }
    }

    /** @param ways the other names of the groups are ways, not accounts and addresses */
    static Whole read(Wire.In in, long now, boolean ways) throws Wire.Bad {
        Whole w = new Whole();
        w.cut = in.cut;
        for (String[] f; (f = in.next()) != null;) {
            if (f[0].equals("H") && f.length == 4) {
                long[] h = w.hours.computeIfAbsent(Math.min(Wire.number(f[1], Long.MAX_VALUE), now / HOUR), x -> new long[2]);
                h[0] += Wire.number(f[2], 1L << 40);
                h[1] += Wire.number(f[3], 1L << 40);
                if (w.hours.size() > 24 * 500) { throw new Wire.Bad("hours"); }
            } else if ((f[0].equals("I") || f[0].equals("A")) && f.length >= 5 && f.length <= 5 + MAX_OTHER) {
                boolean ip = f[0].equals("I");
                String[] other = java.util.Arrays.copyOfRange(f, 5, f.length);
                for (String o : other) { if (ip || ways) { Wire.word(o, 256); } else { Wire.address(o); } }
                w.add(ip ? w.ips : w.accounts, ip ? Wire.address(f[1]) : Wire.word(f[1], 256), Wire.number(f[2], 1L << 40), Wire.number(f[3], 1L << 40), Math.min(now, Wire.number(f[4], Long.MAX_VALUE)), other);
            } else {
                throw new Wire.Bad("row");
            }
        }
        return w;
    }
}
