package io.github.jasoncheng7115.zbrwho;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import com.zimbra.common.util.ZimbraLog;

/** What the pages ask for. */
final class Service {
    static final int MAX_IPS = 2000, TOP = 200;
    private static final long DAY = 86_400_000L;
    final Path conf, dir;
    final Store store;
    final Lookup lookup;
    Collector collector;
    private volatile Settings settings;
    private final Download download;
    private final Servers servers;
    private final Peers peers;

    Service(Path conf, Path dir, Settings s, Store store, Lookup lookup, Servers servers, Peers peers) {
        this.servers = servers;
        this.peers = peers;
        this.conf = conf;
        this.dir = dir;
        this.settings = s;
        this.store = store;
        this.lookup = lookup;
        this.download = new Download(dir, () -> settings, () -> lookup.use(settings));
    }

    Settings settings() { return settings; }

    interface Read<T> { T get() throws IOException, JSONException; }

    /** Reading the records takes memory and time: two at once for the whole server, the others wait a moment or come again. */
    <T> T reading(Read<T> r) throws IOException, JSONException, Http.Reject {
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

    /** one question to the other mailbox servers, before the own records are read: nobody waits for a server while holding a place at the store */
    private List<Peers.Answer> others(String only, boolean anyway, JSONObject question) throws Http.Reject {
        List<Servers.One> l = servers.others();
        if (!only.isEmpty() && !only.equals(servers.own()) && l.stream().noneMatch(s -> s.id().equals(only))) { throw new Http.Reject(400, "server"); }
        if (l.isEmpty() || only.equals(servers.own())) { return List.of(); }
        return peers.ask(l, only, s -> {
            try { return question.put("v", Wire.PROTOCOL).put("to", s.id()).toString(); } catch (JSONException e) { throw new IllegalStateException(e); }
        }, anyway);
    }

    private interface Use { void of(Wire.In in) throws Wire.Bad; }

    /** reads an answer; what is not in order counts as no answer */
    private static void use(Peers.Answer a, Use u) {
        if (!a.problem.isEmpty()) { return; }
        try {
            u.of(new Wire.In(a.data, a.from.id(), a.hash));
        } catch (Wire.Bad e) {
            ZimbraLog.extensions.warn("%s: answer of server %s not in order: %s", JtZbrWhoExtension.PRODUCT, a.from.name(), e.getMessage());
            a.problem = "protocol".equals(e.getMessage()) ? "old" : "broken";
        }
        a.data = null;
    }

    /** all servers with the place of their records, and why one is missing; only when there are several */
    private JSONObject named(JSONObject o, List<Peers.Answer> answers, String only) throws JSONException {
        List<Servers.One> l = servers.others();
        if (l.isEmpty()) { return o; }
        JSONArray all = new JSONArray().put(new JSONObject().put("id", servers.own()).put("name", servers.ownName()));
        for (Servers.One s : l) { all.put(new JSONObject().put("id", s.id()).put("name", s.name())); }
        for (Peers.Answer a : answers) {   // as the servers were when they were asked: the list can have changed since
            if (a.place > all.length()) { continue; }
            JSONObject x = new JSONObject().put("id", a.from.id()).put("name", a.from.name());
            all.put(a.place, a.problem.isEmpty() ? x : x.put("missing", a.problem));
        }
        return o.put("servers", all).put("server", only);
    }

    private boolean ownToo(String only) { return only.isEmpty() || only.equals(servers.own()); }

    /**
     * rows of [hour, way, address, program, result, count, first, last]; address and program are places in lists
     * @param only the one server to look at, or ""; @param admin with the servers by name, and which one a row is from
     */
    JSONObject account(Collection<String> names, int days, int limitDays, String here, long created, String only, boolean admin) throws IOException, JSONException, Http.Reject {
        long now = System.currentTimeMillis(), from = Math.max(created, now - Math.min(days, limitDays) * DAY);
        List<Peers.Answer> answers = others(only, false, new JSONObject().put("action", "account").put("names", new JSONArray(names)).put("created", created).put("from", from));
        return reading(() -> {
            Mine m = ownToo(only) ? Mine.read(store, names, Math.max(created, now - settings.keepDays * DAY), from, now) : new Mine();
            m.from(0);
            for (Peers.Answer a : answers) { use(a, in -> { Mine o = Mine.read(in, now); o.from(a.place); m.add(o); }); }
            boolean mark = admin && !servers.others().isEmpty();
            JSONObject o = shown(m, here, now, mark).put("days", Math.min(days, limitDays)).put("maxDays", limitDays).put("home", home()).put("version", JtZbrWhoExtension.version());
            long missing = answers.stream().filter(a -> !a.problem.isEmpty()).count();
            if (admin) { named(o, answers, only); } else if (!answers.isEmpty()) { o.put("parts", new JSONObject().put("all", answers.size() + 1).put("missing", missing)); }
            return o;
        });
    }

    private JSONObject shown(Mine m, String here, long now, boolean mark) throws JSONException {
        Map<String, Integer> ips = new LinkedHashMap<>(), programs = new LinkedHashMap<>();
        List<Map.Entry<Store.Key, Store.Sum>> shown = m.newest();
        boolean cut = m.cut || shown.size() < m.rows.size();
        JSONArray out = new JSONArray();
        for (Map.Entry<Store.Key, Store.Sum> e : shown) {
            Store.Key k = e.getKey();
            Store.Sum v = e.getValue();
            JSONArray r = new JSONArray().put(k.hour()).put(k.way().name()).put(place(ips, k.ip())).put(place(programs, k.program())).put(k.result().name()).put(v.count).put(v.first).put(v.last);
            out.put(mark ? r.put(places(v.servers)) : r);
        }
        JSONArray first = new JSONArray();
        for (String ip : ips.keySet()) { first.put(m.seen.getOrDefault(ip, 0L)); }
        List<String> ask = new ArrayList<>(ips.keySet());
        return sources(ask.size() > MAX_IPS ? ask.subList(0, MAX_IPS) : ask).put("rows", out).put("ips", new JSONArray(ips.keySet())).put("firstSeen", first).put("programs", new JSONArray(programs.keySet()))
            .put("shared", shared(m)).put("oldest", Math.min(now, m.oldest)).put("now", now).put("cut", cut).put("here", here);
    }

    /** the servers of a row, as places in the list of servers */
    private static JSONArray places(long bits) {
        JSONArray a = new JSONArray();
        for (int i = 0; i < 64; i++) { if ((bits >>> i & 1) == 1) { a.put(i); } }
        return a;
    }

    /** rows of [account, folder, program, count, first, last], the newest first */
    private static JSONArray shared(Mine m) {
        JSONArray out = new JSONArray();
        for (Map.Entry<Store.Key, Store.Sum> e : m.readers()) {
            out.put(new JSONArray().put(e.getKey().by()).put(e.getKey().folder()).put(e.getKey().program()).put(e.getValue().count).put(e.getValue().first).put(e.getValue().last));
        }
        return out;
    }

    private static int place(Map<String, Integer> m, String s) {
        Integer i = m.get(s);
        if (i == null) { m.put(s, i = m.size()); }
        return i;
    }

    private Whole whole(List<Peers.Answer> answers, String only, long now, long from, String ip) throws IOException {
        Whole w = !ownToo(only) ? new Whole() : ip == null ? Whole.read(store, from) : Whole.read(store, from, ip);
        w.from(0);
        for (Peers.Answer a : answers) { use(a, in -> { Whole o = Whole.read(in, now, ip != null); o.from(a.place); w.add(o); }); }
        return w;
    }

    /** all servers, or one: by address, by account, and per hour */
    JSONObject overview(int days, String only) throws IOException, JSONException, Http.Reject {
        long now = System.currentTimeMillis(), from = now - Math.min(days, settings.keepDays) * DAY;
        List<Peers.Answer> answers = others(only, false, new JSONObject().put("action", "overview").put("from", from));
        return reading(() -> {
            Whole w = whole(answers, only, now, from, null);
            JSONArray h = new JSONArray();
            for (Map.Entry<Long, long[]> e : w.hours.entrySet()) { h.put(new JSONArray().put(e.getKey()).put(e.getValue()[0]).put(e.getValue()[1])); }
            List<String> shown = new ArrayList<>();
            boolean mark = !servers.others().isEmpty();
            JSONArray byIp = top(w.ips, shown, mark), byAccount = top(w.accounts, new ArrayList<>(), mark);
            return named(sources(shown).put("hours", h).put("byIp", byIp).put("byAccount", byAccount).put("ipCount", w.ips.size()).put("accountCount", w.accounts.size()).put("cut", w.cut).put("now", now)
                .put("days", Math.min(days, settings.keepDays)).put("maxDays", settings.keepDays).put("home", home()), answers, only);
        });
    }

    /** which accounts were signed in to, or tried, from one address */
    JSONObject source(String ip, int days, String only) throws IOException, JSONException, Http.Reject {
        long now = System.currentTimeMillis(), from = now - Math.min(days, settings.keepDays) * DAY;
        List<Peers.Answer> answers = others(only, false, new JSONObject().put("action", "source").put("from", from).put("ip", ip));
        return reading(() -> {
            Whole w = whole(answers, only, now, from, ip);
            return named(new JSONObject().put("ip", ip).put("accounts", top(w.accounts, new ArrayList<>(), false)).put("count", w.accounts.size()).put("cut", w.cut), answers, only);
        });
    }

    /** the most active and the most refused ones */
    private static JSONArray top(Map<String, Whole.Group> m, List<String> names, boolean mark) {
        List<Map.Entry<String, Whole.Group>> l = new ArrayList<>(m.entrySet());
        java.util.Set<String> pick = new java.util.LinkedHashSet<>();
        l.sort((a, b) -> Long.compare(b.getValue().ok, a.getValue().ok));
        l.stream().limit(TOP).forEach(e -> pick.add(e.getKey()));
        l.sort((a, b) -> Long.compare(b.getValue().failed, a.getValue().failed));
        l.stream().limit(TOP).filter(e -> e.getValue().failed > 0).forEach(e -> pick.add(e.getKey()));
        JSONArray out = new JSONArray();
        for (String n : pick) {
            Whole.Group g = m.get(n);
            names.add(n);
            JSONArray r = new JSONArray().put(n).put(g.ok).put(g.failed).put(g.other.size()).put(g.last);
            out.put(mark ? r.put(places(g.servers)) : r);
        }
        return out;
    }

    /* ---- what another server of this Zimbra asks: only the records here ---- */

    private Wire.Out answer(String hash) { return new Wire.Out(servers.own(), System.currentTimeMillis(), JtZbrWhoExtension.version(), settings.keepDays, hash); }

    byte[] answerAccount(Collection<String> names, long created, long from, String hash) throws IOException, JSONException, Http.Reject {
        long now = System.currentTimeMillis();
        return reading(() -> {
            Wire.Out out = answer(hash);
            Mine.read(store, names, Math.max(created, now - settings.keepDays * DAY), from, now).write(out);
            return out.end();
        });
    }

    byte[] answerWhole(long from, String ip, String hash) throws IOException, JSONException, Http.Reject {
        long kept = Math.max(from, System.currentTimeMillis() - settings.keepDays * DAY);
        return reading(() -> {
            Wire.Out out = answer(hash);
            (ip == null ? Whole.read(store, kept) : Whole.read(store, kept, ip)).write(out, ip != null);
            return out.end();
        });
    }

    byte[] answerState(String hash) {
        Wire.Out out = answer(hash);
        Collector c = collector;
        out.line("T", c.auditOk && c.error.isEmpty() ? 1 : 0, c.mailOk ? 1 : 0, trusted() ? 1 : 0, c.lastRead, store.dropped());
        return out.end();
    }

    /** every other server, asked just now: whether it records, how long it keeps the records, how far its clock is off */
    private JSONArray states() throws JSONException, Http.Reject {
        JSONArray all = new JSONArray();
        for (Peers.Answer a : others("", true, new JSONObject().put("action", "state"))) {
            JSONObject o = new JSONObject().put("name", a.from.name());
            use(a, in -> {
                String[] f = in.next();
                if (f == null || f.length != 6 || !f[0].equals("T") || in.next() != null) { throw new Wire.Bad("row"); }
                long off = in.now < a.sent ? in.now - a.sent : in.now > a.came ? in.now - a.came : 0;
                try {
                    o.put("auditOk", f[1].equals("1")).put("mailOk", f[2].equals("1")).put("trusted", f[3].equals("1")).put("lastRead", Wire.number(f[4], Long.MAX_VALUE)).put("dropped", Wire.number(f[5], Long.MAX_VALUE))
                        .put("version", in.version).put("keepDays", in.keepDays).put("clock", Math.abs(off) > 60_000 ? off / 1000 : 0);
                } catch (JSONException e) {
                    throw new Wire.Bad("row");
                }
            });
            all.put(a.problem.isEmpty() ? o : new JSONObject().put("name", a.from.name()).put("missing", a.problem));
        }
        return all;
    }

    JSONObject state() throws JSONException, Http.Reject {
        Collector c = collector;
        JSONArray others = states();
        return new JSONObject().put("version", JtZbrWhoExtension.version()).put("settings", settings.shown()).put("homeAuto", HOME).put("auditOk", c.auditOk).put("mailOk", c.mailOk).put("lastRead", c.lastRead)
            .put("since", c.since).put("error", c.error).put("dropped", store.dropped()).put("lookupProblem", lookup.problem).put("databaseBuilt", lookup.databaseBuilt()).put("download", download.state).put("trusted", trusted())
            .put("others", others).put("mtaOnly", new JSONArray(servers.mtaOnly())).put("name", others.length() > 0 ? servers.ownName() : "");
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

    void stop() {
        download.stop();
        peers.stop();
    }
}
