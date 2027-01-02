package io.github.jasoncheng7115.zbrwho;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** The records of one account (all its names together): of this server, or what another one sent; they can be added up. */
final class Mine {
    static final int MAX_ROWS = 20_000, MAX_SHARED = 300;
    private static final long HOUR = 3_600_000L;
    /** without the name of the account; only what the page shows */
    final Map<Store.Key, Store.Sum> rows = new HashMap<>();
    /** others that read a shared folder; the hour is 0 */
    final Map<Store.Key, Store.Sum> others = new HashMap<>();
    /** the first good sign-in from every address, as far back as there are records */
    final Map<String, Long> seen = new HashMap<>();
    long oldest = Long.MAX_VALUE;
    boolean cut;

    /** @param kept the beginning of the records, @param from of what the page shows */
    static Mine read(Store store, Collection<String> names, long kept, long from, long now) throws IOException {
        Mine m = new Mine();
        for (String n : names) {
            store.of(n, kept, now).forEach((k, v) -> {
                if (k.by().isEmpty()) { put(m.rows, new Store.Key(k.hour(), "", k.way(), k.ip(), k.program(), k.result()), v); }
                else if (v.last >= from && !names.contains(k.by())) { put(m.others, new Store.Key(0, "", k.way(), "", k.program(), k.result(), k.by(), k.folder()), v); }
            });
        }
        for (Map.Entry<Store.Key, Store.Sum> e : m.rows.entrySet()) {
            if (e.getKey().result() == Entry.Result.OK) { m.first(e.getKey().ip(), e.getValue().first); }
        }
        m.rows.values().removeIf(v -> v.last < from);
        return m;
    }

    private void first(String ip, long time) {
        seen.merge(ip, time, Math::min);
        oldest = Math.min(oldest, time);
    }

    private static void put(Map<Store.Key, Store.Sum> to, Store.Key k, Store.Sum v) { to.merge(k, v, (a, b) -> { a.add(b); return a; }); }

    /** the newest ones, the newest first; many failed ones never push the good ones out */
    List<Map.Entry<Store.Key, Store.Sum>> newest() {
        List<Map.Entry<Store.Key, Store.Sum>> l = new ArrayList<>(rows.entrySet()), out = new ArrayList<>();
        l.sort((a, b) -> Long.compare(b.getValue().last, a.getValue().last));
        int[] room = {MAX_ROWS * 3 / 4, MAX_ROWS / 4};
        for (Map.Entry<Store.Key, Store.Sum> e : l) { if (--room[e.getKey().result() == Entry.Result.OK ? 0 : 1] >= 0) { out.add(e); } }
        return out;
    }

    List<Map.Entry<Store.Key, Store.Sum>> readers() {
        List<Map.Entry<Store.Key, Store.Sum>> l = new ArrayList<>(others.entrySet());
        l.sort((a, b) -> Long.compare(b.getValue().last, a.getValue().last));
        return l.size() > MAX_SHARED ? l.subList(0, MAX_SHARED) : l;
    }

    /** which server the records are from, for the administrator */
    void from(int server) {
        for (Store.Sum s : rows.values()) { s.servers = 1L << server; }
    }

    void write(Wire.Out out) {
        List<Map.Entry<Store.Key, Store.Sum>> l = newest();
        if (cut || l.size() < rows.size()) { out.cut(); }
        for (Map.Entry<Store.Key, Store.Sum> e : readers()) { if (!row(out, e.getKey(), e.getValue())) { return; } }
        for (Map.Entry<Store.Key, Store.Sum> e : l) { if (!row(out, e.getKey(), e.getValue())) { return; } }
        // the newest addresses first: the page needs to know whether those are new
        List<Map.Entry<String, Long>> f = new ArrayList<>(seen.entrySet());
        f.sort((a, b) -> Long.compare(b.getValue(), a.getValue()));
        out.line("B", oldest == Long.MAX_VALUE ? 0 : Math.max(0, oldest));
        for (Map.Entry<String, Long> e : f) { if (!out.line("F", Address.clean(e.getKey()), Math.max(0, e.getValue()))) { return; } }
    }

    private static boolean row(Wire.Out out, Store.Key k, Store.Sum s) {
        long count = Math.max(0, s.count), first = Math.max(0, s.first), last = Math.max(0, s.last);
        String program = Text.clean(k.program(), 256), by = Text.clean(k.by(), 256);   // a damaged row here must not spoil the whole answer there
        if (k.by().isEmpty()) { return out.line("R", Math.max(0, k.hour()), count, first, last, k.way(), k.result(), Address.clean(k.ip()), program); }
        return by.isEmpty() || out.line("S", count, first, last, k.way(), k.result(), program, by, Text.clean(k.folder(), 256));
    }

    /** @param now of this server: what the other one's clock puts into the future happened just now */
    static Mine read(Wire.In in, long now) throws Wire.Bad {
        Mine m = new Mine();
        m.cut = in.cut;
        try {
            for (String[] f; (f = in.next()) != null;) {
                if (f[0].equals("R") && f.length == 9) {
                    Store.Sum s = sum(f, 2, now);
                    put(m.rows, new Store.Key(Math.min(Wire.number(f[1], Long.MAX_VALUE), now / HOUR), "", Entry.Way.valueOf(f[5]), Wire.address(f[7]), Wire.word(f[8], 256), Entry.Result.valueOf(f[6])), s);
                } else if (f[0].equals("S") && f.length == 9) {
                    Store.Key k = new Store.Key(0, "", Entry.Way.valueOf(f[4]), "", Wire.word(f[6], 256), Entry.Result.valueOf(f[5]), Wire.word(f[7], 256), Wire.word(f[8], 256));
                    if (k.by().isEmpty()) { throw new Wire.Bad("row"); }
                    put(m.others, k, sum(f, 1, now));
                } else if (f[0].equals("F") && f.length == 3) {
                    m.seen.merge(Wire.address(f[1]), Math.min(now, Wire.number(f[2], Long.MAX_VALUE)), Math::min);
                } else if (f[0].equals("B") && f.length == 2) {
                    long b = Wire.number(f[1], Long.MAX_VALUE);
                    if (b > 0) { m.oldest = Math.min(now, b); }
                } else {
                    throw new Wire.Bad("row");
                }
            }
        } catch (IllegalArgumentException e) {
            throw new Wire.Bad("row");
        }
        return m;
    }

    /** count, first, last */
    private static Store.Sum sum(String[] f, int at, long now) throws Wire.Bad {
        Store.Sum s = new Store.Sum();
        long a = Wire.number(f[at + 1], Long.MAX_VALUE), b = Wire.number(f[at + 2], Long.MAX_VALUE);
        s.add(Wire.number(f[at], 1L << 40), Math.min(a, now), Math.min(b, now));
        return s;
    }

    /** adds the records of another server */
    void add(Mine o) {
        o.rows.forEach((k, v) -> {
            Store.Sum have = rows.get(k);
            // before 0.10 the server that collects the logs of all kept the refused sendings of the others as well: the same lines, not more attempts
            if (have != null && k.way() == Entry.Way.SMTP && k.result() != Entry.Result.OK && have.count == v.count && have.first / 1000 == v.first / 1000 && have.last / 1000 == v.last / 1000) { have.servers |= v.servers; } else { put(rows, k, v); }
        });
        o.others.forEach((k, v) -> put(others, k, v));
        o.seen.forEach((ip, t) -> seen.merge(ip, t, Math::min));
        oldest = Math.min(oldest, o.oldest);
        cut |= o.cut;
    }
}
