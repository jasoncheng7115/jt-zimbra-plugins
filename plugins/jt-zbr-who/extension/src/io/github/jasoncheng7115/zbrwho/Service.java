package io.github.jasoncheng7115.zbrwho;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import com.zimbra.common.util.ZimbraLog;

/** What the pages ask for. */
final class Service {
    static final int MAX_ROWS = 20_000, MAX_IPS = 2000, TOP = 200, MAX_GROUPS = 50_000, MAX_PAIRS = 500_000, MAX_OTHERS = 300;
    private static final long HOUR = 3_600_000L, DAY = 24 * HOUR;
    final Path conf, dir;
    final Store store;
    final Lookup lookup;
    Collector collector;
    private volatile Settings settings;
    private final Download download;

    Service(Path conf, Path dir, Settings s, Store store, Lookup lookup) {
        this.conf = conf;
        this.dir = dir;
        this.settings = s;
        this.store = store;
        this.lookup = lookup;
        this.download = new Download(dir, () -> settings, () -> lookup.use(settings));
    }

    Settings settings() { return settings; }

    interface Read { JSONObject get() throws IOException, JSONException; }

    /** Reading the records takes memory and time: two at once for the whole server, the others wait a moment or come again. */
    JSONObject reading(Read r) throws IOException, JSONException, Http.Reject {
        try {
            if (!readers.tryAcquire(5, java.util.concurrent.TimeUnit.SECONDS)) { throw new Http.Reject(429, "busy"); }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new Http.Reject(503, "busy");
        }
        try { return r.get(); } finally { readers.release(); }
    }

    private final java.util.concurrent.Semaphore readers = new java.util.concurrent.Semaphore(2, true);

    void startUpdates() { download.start(); }

    synchronized void change(JSONObject o) throws Settings.Bad, IOException {
        Settings s = settings.with(o);
        s.save(conf);
        settings = s;
        lookup.use(s);
        download.wake();
    }

    private static String country(ZoneId z) {
        try {
            for (String l : Files.readAllLines(Paths.get("/", "usr", "share", "zoneinfo", "zone.tab"))) {
                String[] a = l.split("\t");
                if (a.length >= 3 && !l.startsWith("#") && a[2].equals(z.getId())) { return a[0]; }
            }
        } catch (IOException | RuntimeException e) {
            ZimbraLog.extensions.debug("no zone.tab");
        }
        return "";
    }

    String home() { return settings.home.isEmpty() ? HOME : settings.home; }

    private static final String HOME = country(ZoneId.systemDefault());

    /** name and place of the addresses; what is not known yet is in "waiting", the page asks for it a little later */
    JSONObject sources(Collection<String> ips) throws JSONException {
        JSONObject out = new JSONObject();
        JSONArray waiting = new JSONArray();
        for (String ip : ips) {
            if (ip.isEmpty()) { continue; }
            Lookup.Known k = lookup.get(ip);
            JSONObject o = new JSONObject().put("internal", Address.internal(ip));
            if (k == null) {
                waiting.put(ip);
            } else {
                o.put("name", k.name()).put("from", k.nameFrom());
                Lookup.Place p = k.place();
                if (p != null) {
                    o.put("country", p.country()).put("city", p.city());
                    if (!Double.isNaN(p.lat())) { o.put("lat", p.lat()).put("lon", p.lon()); }
                }
            }
            out.put(ip, o);
        }
        return new JSONObject().put("sources", out).put("waiting", waiting);
    }

    /** rows of [hour, way, address, program, result, count, first, last]; address and program are places in lists */
    JSONObject account(Collection<String> names, int days, int limitDays, String here, long created) throws IOException, JSONException {
        long now = System.currentTimeMillis(), from = Math.max(created, now - Math.min(days, limitDays) * DAY);
        Map<Store.Key, Store.Sum> all = new HashMap<>();
        Map<Store.Key, Store.Sum> others = new HashMap<>();   // read a shared folder; [account, folder, program]
        for (String n : names) {
            store.of(n, Math.max(created, now - settings.keepDays * DAY), now).forEach((k, v) -> {
                if (k.by().isEmpty()) { merge(all, new Store.Key(k.hour(), "", k.way(), k.ip(), k.program(), k.result()), v); }
                else if (v.last >= from && !names.contains(k.by())) { merge(others, new Store.Key(0, "", k.way(), "", k.program(), k.result(), k.by(), k.folder()), v); }
            });
        }
        Map<String, Integer> ips = new LinkedHashMap<>(), programs = new LinkedHashMap<>();
        Map<String, Long> seen = new HashMap<>();
        long oldest = now;
        List<Map.Entry<Store.Key, Store.Sum>> rows = new ArrayList<>();
        for (Map.Entry<Store.Key, Store.Sum> e : all.entrySet()) {
            if (e.getKey().result() == Entry.Result.OK) {
                seen.merge(e.getKey().ip(), e.getValue().first, Math::min);
                oldest = Math.min(oldest, e.getValue().first);
            }
            if (e.getValue().last >= from) { rows.add(e); }
        }
        rows.sort((a, b) -> Long.compare(b.getValue().last, a.getValue().last));
        int[] room = {MAX_ROWS * 3 / 4, MAX_ROWS / 4};   // many failed ones never push the good ones out
        List<Map.Entry<Store.Key, Store.Sum>> shown = new ArrayList<>();
        for (Map.Entry<Store.Key, Store.Sum> e : rows) { if (--room[e.getKey().result() == Entry.Result.OK ? 0 : 1] >= 0) { shown.add(e); } }
        boolean cut = shown.size() < rows.size();
        JSONArray out = new JSONArray();
        for (Map.Entry<Store.Key, Store.Sum> e : shown) {
            Store.Key k = e.getKey();
            Store.Sum v = e.getValue();
            out.put(new JSONArray().put(k.hour()).put(k.way().name()).put(place(ips, k.ip())).put(place(programs, k.program())).put(k.result().name()).put(v.count).put(v.first).put(v.last));
        }
        JSONArray first = new JSONArray();
        for (String ip : ips.keySet()) { first.put(seen.getOrDefault(ip, 0L)); }
        List<String> ask = new ArrayList<>(ips.keySet());
        return sources(ask.size() > MAX_IPS ? ask.subList(0, MAX_IPS) : ask).put("rows", out).put("ips", new JSONArray(ips.keySet())).put("firstSeen", first).put("programs", new JSONArray(programs.keySet()))
            .put("shared", shared(others)).put("oldest", oldest).put("now", now).put("cut", cut).put("days", Math.min(days, limitDays)).put("maxDays", limitDays).put("home", home()).put("here", here).put("version", JtZbrWhoExtension.version());
    }

    private static void merge(Map<Store.Key, Store.Sum> m, Store.Key k, Store.Sum v) { m.merge(k, v, (a, b) -> { a.add(b.count, b.first, b.last); return a; }); }

    /** rows of [account, folder, program, count, first, last], the newest first */
    private static JSONArray shared(Map<Store.Key, Store.Sum> m) {
        JSONArray out = new JSONArray();
        m.entrySet().stream().sorted((a, b) -> Long.compare(b.getValue().last, a.getValue().last)).limit(MAX_OTHERS).forEach(e -> out.put(new JSONArray().put(e.getKey().by()).put(e.getKey().folder())
            .put(e.getKey().program()).put(e.getValue().count).put(e.getValue().first).put(e.getValue().last)));
        return out;
    }

    private static int place(Map<String, Integer> m, String s) {
        Integer i = m.get(s);
        if (i == null) { m.put(s, i = m.size()); }
        return i;
    }

    private static final class Group {
        long ok, failed, last;
        final java.util.Set<String> other = new java.util.HashSet<>();

        void add(Store.Key k, Store.Sum s, String o, int[] room) {
            if (k.result() == Entry.Result.OK) { ok += s.count; } else { failed += s.count; }
            last = Math.max(last, s.last);
            if (room[0] > 0 && other.size() < 1000 && other.add(o)) { room[0]--; }
        }
    }

    /** the whole server: by address, by account, and per hour */
    JSONObject overview(int days) throws IOException, JSONException {
        long now = System.currentTimeMillis(), from = now - Math.min(days, settings.keepDays) * DAY;
        Map<String, Group> ips = new HashMap<>(), accounts = new HashMap<>();
        Map<Long, long[]> hours = new java.util.TreeMap<>();
        boolean[] cut = {false};
        int[] room = {MAX_PAIRS};
        LocalDate end = LocalDate.now(ZoneOffset.UTC);
        for (LocalDate d = Store.day(from / HOUR); !d.isAfter(end); d = d.plusDays(1)) {
            store.day(d, r -> {
                Store.Key k = (Store.Key) r[0];
                Store.Sum s = (Store.Sum) r[1];
                if (s.last < from || !k.by().isEmpty()) { return; }   // the sign-in itself is there under its own account
                hours.computeIfAbsent(k.hour(), h -> new long[2])[k.result() == Entry.Result.OK ? 0 : 1] += s.count;
                cut[0] |= !group(ips, k.ip(), k, s, k.account(), room) | !group(accounts, k.account(), k, s, k.ip(), room);
            });
        }
        JSONArray h = new JSONArray();
        for (Map.Entry<Long, long[]> e : hours.entrySet()) { h.put(new JSONArray().put(e.getKey()).put(e.getValue()[0]).put(e.getValue()[1])); }
        List<String> shown = new ArrayList<>();
        JSONArray byIp = top(ips, shown), byAccount = top(accounts, new ArrayList<>());
        return sources(shown).put("hours", h).put("byIp", byIp).put("byAccount", byAccount).put("ipCount", ips.size()).put("accountCount", accounts.size()).put("cut", cut[0]).put("now", now).put("days", Math.min(days, settings.keepDays)).put("maxDays", settings.keepDays).put("home", home());
    }

    /** which accounts were signed in to, or tried, from one address */
    JSONObject source(String ip, int days) throws IOException, JSONException {
        long from = System.currentTimeMillis() - Math.min(days, settings.keepDays) * DAY;
        Map<String, Group> accounts = new HashMap<>();
        boolean[] cut = {false};
        int[] room = {MAX_PAIRS};
        LocalDate end = LocalDate.now(ZoneOffset.UTC);
        for (LocalDate d = Store.day(from / HOUR); !d.isAfter(end); d = d.plusDays(1)) {
            store.day(d, r -> {
                Store.Key k = (Store.Key) r[0];
                Store.Sum s = (Store.Sum) r[1];
                if (s.last >= from && k.by().isEmpty() && k.ip().equals(ip)) { cut[0] |= !group(accounts, k.account(), k, s, k.way().name(), room); }
            });
        }
        return new JSONObject().put("ip", ip).put("accounts", top(accounts, new ArrayList<>())).put("count", accounts.size()).put("cut", cut[0]);
    }

    private static boolean group(Map<String, Group> m, String name, Store.Key k, Store.Sum s, String other, int[] room) {
        Group g = m.get(name);
        if (g == null) {
            if (m.size() >= MAX_GROUPS) { return false; }
            m.put(name, g = new Group());
        }
        g.add(k, s, other, room);
        return true;
    }

    /** the most active and the most refused ones */
    private static JSONArray top(Map<String, Group> m, List<String> names) {
        List<Map.Entry<String, Group>> l = new ArrayList<>(m.entrySet());
        java.util.Set<String> pick = new java.util.LinkedHashSet<>();
        l.sort((a, b) -> Long.compare(b.getValue().ok, a.getValue().ok));
        l.stream().limit(TOP).forEach(e -> pick.add(e.getKey()));
        l.sort((a, b) -> Long.compare(b.getValue().failed, a.getValue().failed));
        l.stream().limit(TOP).filter(e -> e.getValue().failed > 0).forEach(e -> pick.add(e.getKey()));
        JSONArray out = new JSONArray();
        for (String n : pick) {
            Group g = m.get(n);
            names.add(n);
            out.put(new JSONArray().put(n).put(g.ok).put(g.failed).put(g.other.size()).put(g.last));
        }
        return out;
    }

    JSONObject state() throws JSONException {
        Collector c = collector;
        return new JSONObject().put("version", JtZbrWhoExtension.version()).put("settings", settings.shown()).put("homeAuto", HOME).put("auditOk", c.auditOk).put("mailOk", c.mailOk).put("lastRead", c.lastRead)
            .put("since", c.since).put("error", c.error).put("dropped", store.dropped()).put("lookupProblem", lookup.problem).put("databaseBuilt", lookup.databaseBuilt()).put("download", download.state).put("trusted", trusted());
    }

    /** without zimbraMailTrustedIP Zimbra writes the address of its own proxy and mail server instead of the client's */
    private static boolean trusted() {
        try {
            com.zimbra.cs.account.Provisioning p = com.zimbra.cs.account.Provisioning.getInstance();
            return p.getLocalServer().getMultiAttr(com.zimbra.common.account.ZAttrProvisioning.A_zimbraMailTrustedIP).length > 0;
        } catch (com.zimbra.common.service.ServiceException e) {
            return true;
        }
    }

    void fetchNow() { download.now(); }

    void stop() { download.stop(); }
}
