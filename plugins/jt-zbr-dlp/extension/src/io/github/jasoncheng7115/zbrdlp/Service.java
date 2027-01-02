package io.github.jasoncheng7115.zbrdlp;

import com.zimbra.common.service.ServiceException;
import com.zimbra.common.util.ZimbraLog;
import com.zimbra.cs.account.Account;
import com.zimbra.cs.account.Provisioning;
import com.zimbra.cs.account.Server;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Decides about messages, keeps the cases and carries out what people decide. */
final class Service implements Milter.Judge {

    private static final long HOUR = 3_600_000L, SETTLE = 120_000L;
    private static final int LOCKS = 64, MAX_VIEWERS = 200;

    final Shared shared;
    final Cases cases;
    final Queue queue;
    final Notify notify = new Notify();
    final Milter milter;
    private final Path temp;
    private final Object[] locks = new Object[LOCKS];
    private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "jt-zbr-dlp-timer");
        t.setDaemon(true);
        return t;
    });
    private volatile String milterProblem = "";
    private boolean forOthers;
    private volatile int unknownHeld;
    final Ocr ocr = new Ocr();
    final Check check = new Check(this);

    Service(Path dir) throws IOException { this(dir, new Queue()); }

    Service(Path dir, Queue queue) throws IOException {
        Cases.make(dir);
        shared = new Shared(dir.resolve("settings.json"));
        temp = Cases.make(dir.resolve("temp"));
        try (var d = Files.newDirectoryStream(temp)) { for (Path p : d) { Files.deleteIfExists(p); } }
        Run.open(temp);
        cases = new Cases(dir, () -> !shared.known() ? Cases.Keep.UNKNOWN : shared.get().copies ? Cases.Keep.YES : Cases.Keep.NO);
        this.queue = queue;
        milter = new Milter(this, temp);
        for (int i = 0; i < LOCKS; i++) { locks[i] = new Object(); }
    }

    void start() {
        listen();
        timer.scheduleWithFixedDelay(this::round, 30, 60, TimeUnit.SECONDS);
    }

    void stop() {
        milter.stop();
        timer.shutdownNow();
        check.stop();
        Run.stop();
        notify.stop();
    }

    private synchronized void listen() {
        try {
            boolean others = !mailOnly().isEmpty();   // may change while running: a mail server without mailboxes is added
            if (milter.running() && others == forOthers) { return; }
            milter.close();
            forOthers = others;
            milter.start(Milter.PORT, others ? a -> People.servers().contains(a.getHostAddress()) : null);
            milterProblem = "";
        } catch (IOException | ServiceException e) {
            if (milterProblem.isEmpty()) { JtZbrDlpExtension.log("port " + Milter.PORT + " cannot be opened", e); }
            milterProblem = "port";
        }
    }

    String milterProblem() { return milterProblem; }

    /** whether Postfix of this server really has our address now; it takes a while after the setting */
    boolean active() {
        try {
            return !queue.milters().isEmpty() && AdminHandler.split(queue.milters()).stream().anyMatch(AdminHandler::ours);
        } catch (IOException e) {
            return false;
        }
    }

    int unknownHeld() { return unknownHeld; }

    /** mail servers without a mailbox server: they ask one of those */
    static List<String> mailOnly() throws ServiceException {
        List<String> l = new ArrayList<>();
        for (Server s : Provisioning.getInstance().getAllServers("mta")) { if (!s.hasMailboxService()) { l.add(s.getName()); } }
        return l;
    }

    // ---------------------------------------------------------------- the milter asks

    /** mail can be held now, so that somebody may have to decide */
    boolean holds() { return shared.get().mode == Settings.Mode.ENFORCE; }

    @Override
    public boolean on() { return shared.get().mode != Settings.Mode.OFF || !shared.known(); }

    @Override
    public boolean strip() { return shared.get().strip; }

    @Override
    public boolean mailbox(String client) { return People.mailbox(client); }

    @Override
    public void failed(String what, Exception e) { JtZbrDlpExtension.log("mail check: " + what, e); }

    @Override
    public boolean concerns(Milter.Envelope e) {
        try {
            if (e.login.isEmpty() && !e.fromMailbox && shared.get().relays.contains(People.plain(e.client))) { return false; }   // checked there, and decided there
            if (e.login.isEmpty() && !e.fromMailbox) {
                // Without a sign-in Postfix takes mail to somebody outside from trusted devices only, whatever sender they write. Mail to our own
                // people is incoming, also when it says it comes from one of them.
                boolean out = false;
                for (String t : e.to) { out |= !People.ours(t); }
                if (!out && !e.more) { return false; }
            }
            e.outside = outside(e);
            return !e.outside.isEmpty();
        } catch (ServiceException x) {   // judge() looks again and decides what this means
            JtZbrDlpExtension.log("recipients not checked", x);
            e.outside = List.of();
            return true;
        }
    }

    private static List<String> outside(Milter.Envelope e) throws ServiceException {
        List<String> l = People.outside(e.to);
        if (e.more && !l.contains(People.UNKNOWN)) { l.add(People.UNKNOWN); }
        return l;
    }

    @Override
    public Milter.Verdict judge(Milter.Envelope e, Path mail) {
        Settings s = shared.get();
        if (!shared.known()) { return Milter.Verdict.LATER; }
        try {
            return judge(s, e, mail);
        } catch (ServiceException | IOException | JSONException | RuntimeException x) {
            JtZbrDlpExtension.log("a message could not be checked, queue number " + e.queueId, x);
            return s.mode == Settings.Mode.ENFORCE ? Milter.Verdict.LATER : Milter.Verdict.GO;
        }
    }

    private Milter.Verdict judge(Settings s, Milter.Envelope e, Path mail) throws ServiceException, IOException, JSONException {
        if (e.outside.isEmpty()) { e.outside = outside(e); }
        Account from = People.account(e.from), user = People.account(e.login.isEmpty() ? e.webUser : e.login);
        // from a mailbox server without an account: notices, and mail from outside that a filter or forwarding sends on
        if (e.outside.isEmpty() || user == null && e.fromMailbox && (e.from.isEmpty() || !People.ours(e.from))) { return Milter.Verdict.GO; }
        Account who = user != null ? user : from;
        Detect d = new Detect(Rules.words(s));
        // pictures are read later, while the mail waits
        Letter l = Letter.read(mail, d, s.pdf, s.ocr.on() ? ocr.look(s.ocr, Ocr.How.CACHED, 0) : null);
        List<Rules.Hit> asked = new ArrayList<>(), maybe = new ArrayList<>();
        List<Rules.Hit> hits = Rules.match(s, l, d, e.size, e.outside, p -> People.fits(who, e.from, p) || from != null && from != who && People.fits(from, e.from, p),
            p -> People.fits(who, user != null ? user.getName() : e.from, p), asked, maybe);
        if (!s.ai.on()) {   // these rules do nothing
            asked.clear();
            maybe.removeIf(h -> h.rule().ai());
        }
        // where a person decides anyway no picture is read and the AI server is not asked
        if (!(asked.isEmpty() && maybe.isEmpty()) && Rules.strictest(hits) == Settings.Action.RECORD) { return later(s, e, mail, l, hits, asked, maybe, user, from); }
        if (hits.isEmpty()) { return Milter.Verdict.GO; }
        Settings.Action would = Rules.strictest(hits), act = s.mode == Settings.Mode.ENFORCE ? would : Settings.Action.RECORD;
        JSONObject o = describe(e, l, hits, user, from).put("would", Settings.low(would)).put("observed", act != would);
        if (act == Settings.Action.RECORD) {
            try {
                cases.put(o.put("state", "recorded"), copy(mail));
            } catch (IOException x) {   // recording only: mail goes on
                JtZbrDlpExtension.log("record not written", x);
            }
            return Milter.Verdict.GO;
        }
        if (act == Settings.Action.REFUSE) {
            Cases.Case c = cases.put(o.put("state", "refused"), copy(mail));
            trace(c, "refused", "");
            tell(s, c, "refused", "");
            return new Milter.Verdict(Milter.Act.REFUSE, "Not sent: a rule of your organisation does not allow this message");
        }
        if (cases.live() >= Cases.MAX_LIVE || !e.queueId.matches(Queue.ID)) {
            JtZbrDlpExtension.log("a message cannot be held now: " + (e.queueId.isEmpty() ? "no queue number" : "too many waiting cases"), null);
            return Milter.Verdict.LATER;
        }
        People.Approvers a = People.approvers(s, user, from, e.from);
        o.put("state", "open").put("by", new JSONArray(a.ids())).put("may", a.may()).put("until", o.getLong("time") + s.expireHours * HOUR);
        Cases.Case c = cases.put(o, mail);
        trace(c, "held", "");
        tell(s, c, "held", "");
        ask(s, c, false);
        return new Milter.Verdict(Milter.Act.HOLD, "");
    }

    /** Reading pictures and the answer of the AI server take seconds to minutes: mail that may have to wait for a person is put on hold until then, other mail goes on and only a copy is checked. */
    private Milter.Verdict later(Settings s, Milter.Envelope e, Path mail, Letter l, List<Rules.Hit> hits, List<Rules.Hit> asked, List<Rules.Hit> maybe, Account user, Account from) throws ServiceException, IOException, JSONException {
        Settings.Action would = Rules.strictest(asked), most = Rules.strictest(maybe);
        would = would == Settings.Action.RECORD && most != Settings.Action.RECORD ? Settings.Action.APPROVE : would;
        boolean hold = s.mode == Settings.Mode.ENFORCE && would == Settings.Action.APPROVE;
        if (hold && (cases.live() >= Cases.MAX_LIVE || !e.queueId.matches(Queue.ID))) {
            JtZbrDlpExtension.log("a message cannot be held now: " + (e.queueId.isEmpty() ? "no queue number" : "too many waiting cases"), null);
            return Milter.Verdict.LATER;
        }
        JSONObject o = describe(e, l, hits, user, from).put("ask", describe(asked)).put("scan", scan(maybe)).put("would", Settings.low(would)).put("observed", would == Settings.Action.APPROVE && !hold);
        if (hold) {
            People.Approvers a = People.approvers(s, user, from, e.from);
            o.put("state", "checking").put("next", new JSONObject().put("by", new JSONArray(a.ids())).put("may", a.may()));
        } else {
            o.put("state", "watching");
        }
        try {
            if (!hold && cases.count("watching") >= Check.MAX_WATCHING) {   // this server or the AI server is too slow for this much mail
                o.remove("scan");
                JSONArray h = o.getJSONArray("hits"), more = describe(maybe.stream().map(x -> Rules.unsure(x.rule(), x.why(), false)).toList());
                for (int i = 0; i < more.length(); i++) { h.put(more.get(i)); }
                if (!asked.isEmpty()) { Check.add(o, "aiNone"); }
                if (o.getJSONArray("hits").length() > 0) { cases.put(o.put("state", "recorded"), copy(mail)); }
                return Milter.Verdict.GO;
            }
            check.add(cases.put(maybe.isEmpty() ? drop(o) : o, mail));
        } catch (IOException x) {
            if (hold) { throw x; }
            JtZbrDlpExtension.log("record not written", x);
        }
        return hold ? new Milter.Verdict(Milter.Act.HOLD, "") : Milter.Verdict.GO;
    }

    /** the mail itself when copies of finished mail stay */
    private Path copy(Path mail) { return cases.keeps() ? mail : null; }

    private static JSONArray describe(List<Rules.Hit> hits) throws JSONException {
        JSONArray h = new JSONArray();
        for (Rules.Hit x : hits) { h.put(new JSONObject().put("name", x.rule().name()).put("action", Settings.low(x.action())).put("why", new JSONArray(x.why()))); }
        return h;
    }

    /** the rules that are looked at again when the pictures are read */
    private static JSONArray scan(List<Rules.Hit> maybe) throws JSONException {
        JSONArray a = new JSONArray();
        for (Rules.Hit x : maybe) { a.put(new JSONObject().put("rule", x.rule().id()).put("why", new JSONArray(x.why()))); }
        return a;
    }

    private static JSONObject drop(JSONObject o) {
        o.remove("scan");
        return o;
    }

    private static JSONArray items(Letter l) throws JSONException {
        JSONArray a = new JSONArray();
        for (Letter.Item i : l.items.subList(0, Math.min(50, l.items.size()))) {
            JSONObject o = new JSONObject().put("name", i.name()).put("size", i.size()).put("read", i.read() && !i.later());
            a.put(i.seen() < 0 ? o : o.put("seen", i.seen()));
        }
        return a;
    }

    private static Settings.Action strictest(JSONArray hits) {
        Settings.Action a = Settings.Action.RECORD;
        for (int i = 0; i < hits.length(); i++) { a = hits.optJSONObject(i).optString("action").equals("record") ? a : Settings.Action.APPROVE; }
        return a;
    }

    /**
     * The pictures of this case are read, or will not be.
     * @param l      null: the mail cannot be read any more, a person has to look at it
     * @param missed how many pictures were not read for want of time or because there are too many
     * @return whether the AI server has to be asked now
     */
    boolean scanned(String id, Settings s, Letter l, Detect d, int missed) throws IOException, JSONException {
        synchronized (locks[Math.floorMod(id.hashCode(), LOCKS)]) {
            Cases.Case c = cases.get(id);
            if (c == null || !c.state().equals("checking") && !c.state().equals("watching") || !c.json().has("scan")) { return false; }
            JSONObject o = c.json();
            JSONArray scan = o.getJSONArray("scan"), h = o.getJSONArray("hits");
            List<Rules.Hit> hits = new ArrayList<>(), ask = new ArrayList<>();
            for (int i = 0; i < scan.length(); i++) {
                JSONObject x = scan.getJSONObject(i);
                List<String> why = new ArrayList<>();
                for (int k = 0; k < x.getJSONArray("why").length(); k++) { why.add(x.getJSONArray("why").getString(k)); }
                Settings.Rule r = s.rules.stream().filter(y -> y.on() && y.id().equals(x.optString("rule"))).findFirst().orElse(null);
                if (r == null) { continue; }   // taken away meanwhile
                int before = hits.size() + ask.size();
                boolean sure = l != null && (missed == 0 || s.ocr.send() || !r.ai());   // where a person decides anyway the AI server is not asked
                if (sure) { Rules.judge(r, why, l, d, hits, ask); }
                if ((l == null || missed > 0) && hits.size() + ask.size() == before) { hits.add(Rules.unsure(r, why, l != null && s.ocr.send())); }
            }
            if (l != null && l.damaged && strictest(h) == Settings.Action.RECORD && Rules.strictest(hits) == Settings.Action.RECORD) { hits.add(Rules.damaged()); }
            JSONArray more = describe(hits);
            for (int i = 0; i < more.length(); i++) { h.put(more.get(i)); }
            if (l != null) { o.put("items", items(l)); }
            o.remove("scan");
            boolean next = s.ai.on() && !ask.isEmpty() && strictest(h) == Settings.Action.RECORD;
            if (next) { cases.put(o.put("ask", describe(ask)).put("asked", System.currentTimeMillis()), null); } else { settle(c, o, strictest(h) == Settings.Action.RECORD, s); }
            return next;
        }
    }

    /** what becomes of a checked mail. @param go nothing in it needs a person */
    private void settle(Cases.Case c, JSONObject o, boolean go, Settings s) throws IOException, JSONException {
        Settings.Action would = strictest(o.getJSONArray("hits"));
        boolean hold = c.state().equals("checking");
        o.remove("ask");
        o.remove("scan");
        o.put("would", Settings.low(would)).put("observed", !hold && would != Settings.Action.RECORD);
        if (!hold) {
            if (o.getJSONArray("hits").length() == 0) { cases.remove(c); } else { cases.put(o.put("state", "recorded"), null); }
        } else if (go) {
            cases.put(o.put("state", "clearing"), null);
        } else {
            JSONObject n = o.getJSONObject("next");
            o.remove("next");
            Cases.Case x = cases.put(o.put("state", "open").put("by", n.getJSONArray("by")).put("may", n.getBoolean("may")).put("until", System.currentTimeMillis() + s.expireHours * HOUR), null);
            trace(x, "held", "");
            tell(s, x, "held", "");
            ask(s, x, false);
        }
    }

    /**
     * The check of this case is over.
     * @param code ai: something was found; aiNone, aiPart: no answer, or not about everything; empty: nothing found
     */
    void checked(String id, String code, String reason, Settings s) throws IOException, JSONException {
        synchronized (locks[Math.floorMod(id.hashCode(), LOCKS)]) {
            Cases.Case c = cases.get(id);
            if (c == null || !c.state().equals("checking") && !c.state().equals("watching")) { return; }
            JSONObject o = c.json();
            if (!code.isEmpty()) { Check.add(o, code); }
            if (!reason.isEmpty()) { o.put("ai", new JSONObject().put("reason", reason).put("model", s.ai.model())); }
            settle(c, o, code.isEmpty() || !code.equals("ai") && s.ai.send() || strictest(o.getJSONArray("hits")) == Settings.Action.RECORD, s);
        }
    }

    /** Sends a mail on in which nothing was found. @return false: Postfix does not have it on hold yet, or did not do it */
    boolean pass(String id) throws IOException {
        synchronized (locks[Math.floorMod(id.hashCode(), LOCKS)]) {
            Cases.Case c = cases.get(id);
            if (c == null || !c.state().equals("clearing")) { return true; }
            String mta = c.json().optString("mta"), number = c.json().optString("queue");
            Map<String, Queue.Entry> held = queue.held(mta);
            if (entry(c, held) == null) {
                if (System.currentTimeMillis() - c.time() < SETTLE + 60_000) { return false; }   // still being taken
            } else {
                queue.release(mta, number);
                if (entry(c, queue.held(mta)) != null) { return false; }
            }
            try {
                if (c.json().getJSONArray("hits").length() == 0) { cases.remove(c); } else { cases.put(c.json().put("state", "recorded"), null); }
            } catch (JSONException e) {
                throw new IOException(e);
            }
            return true;
        }
    }

    private static JSONObject describe(Milter.Envelope e, Letter l, List<Rules.Hit> hits, Account user, Account from) throws JSONException, ServiceException, IOException {
        JSONArray items = items(l), h = describe(hits), to = new JSONArray();
        for (String t : e.outside.subList(0, Math.min(100, e.outside.size()))) { to.put(Letter.clean(t, 256)); }
        String here = Provisioning.getInstance().getLocalServer().getName(), mta = e.peer == null || e.peer.isLoopbackAddress() ? here : People.at(e.peer);
        if (mta.isEmpty()) {   // another address of that server: the name it gives itself
            Server s = People.server(e.host);
            if (s == null) { throw new IOException("unknown mail server " + Letter.clean(e.host, 200)); }
            mta = s.getName();
        }
        return new JSONObject().put("id", Cases.newId()).put("time", System.currentTimeMillis()).put("server", here)
            .put("mta", mta).put("client", user == null ? e.client : "").put("queue", e.queueId)
            .put("user", user == null ? "" : user.getId()).put("userName", user == null ? "" : user.getName()).put("verified", user != null)
            .put("from", from == null ? "" : from.getId()).put("fromName", Letter.clean(e.from, 256)).put("to", to).put("toCount", e.outside.size()).put("allCount", e.to.size())
            .put("subject", l.subject).put("size", e.size).put("items", items).put("itemCount", l.items.size()).put("hits", h);
    }

    private static void trace(Cases.Case c, String what, String who) {
        ZimbraLog.security.info("%s: %s, case=%s, queue=%s, sender=%s, by=%s", JtZbrDlpExtension.PRODUCT, what, c.id(), c.json().optString("queue"), Letter.clean(c.json().optString("userName", c.json().optString("fromName")), 256), who);
    }

    private void tell(Settings s, Cases.Case c, String what, String note) {
        if (s.notify) { notify.sender(c, what, note); }
    }

    private void ask(Settings s, Cases.Case c, boolean again) {
        if (s.notify) { notify.approvers(c, again); }
        if (c.by().isEmpty()) { notify.lone(c); }   // also without notices: nobody would know of it
    }

    // ---------------------------------------------------------------- people decide

    /** @param admin a global administrator in the console */
    record Who(String id, String name, boolean admin) { }

    static boolean sender(Cases.Case c, Who w) { return !w.id.isEmpty() && (w.id.equals(c.user()) || c.user().isEmpty() && w.id.equals(c.from())); }

    /** nobody decides about the own mail, an administrator neither */
    static boolean approver(Cases.Case c, Who w) { return (w.admin || c.by().contains(w.id)) && (w.id.isEmpty() || !w.id.equals(c.user()) && !w.id.equals(c.from())); }

    /** sees every record with its content, decides nothing. Asked anew for each request: the right ends with the setting. */
    boolean auditor(Who w) {
        if (w.admin || w.id.isEmpty()) { return false; }
        List<String> l = shared.get().auditors;
        try {
            Account a = l.isEmpty() ? null : Provisioning.getInstance().getAccountById(w.id);
            return a != null && l.stream().anyMatch(x -> People.fits(a, a.getName().toLowerCase(java.util.Locale.ROOT), x));
        } catch (ServiceException e) {
            JtZbrDlpExtension.log("auditors not readable", e);
            return false;
        }
    }

    /** Notes who opens the content, before it is shown: without the note it is not shown. */
    void seen(String id, Who w, String role, boolean file) throws IOException {
        synchronized (locks[Math.floorMod(id.hashCode(), LOCKS)]) {
            Cases.Case c = cases.get(id);
            if (c == null) { throw new IOException("case gone"); }
            try {
                JSONObject o = c.json(), x = null;
                JSONArray v = o.optJSONArray("views");
                v = v == null ? new JSONArray() : v;
                for (int i = 0; i < v.length(); i++) { if (v.getJSONObject(i).optString("id").equals(w.id) && v.getJSONObject(i).optString("role").equals(role)) { x = v.getJSONObject(i); } }
                long now = System.currentTimeMillis();
                if (x == null) {
                    if (v.length() >= MAX_VIEWERS) { throw new IOException("too many viewers"); }
                    x = new JSONObject().put("id", w.id).put("who", w.name).put("role", role).put("first", now).put("n", 0).put("files", 0);
                    v.put(x);
                }
                x.put("last", now).put(file ? "files" : "n", x.optInt(file ? "files" : "n") + 1);
                cases.put(o.put("views", v), null);
            } catch (JSONException e) {
                throw new IOException(e);
            }
        }
    }

    /** @param what approve, reject or withdraw */
    Cases.Case decide(String id, Who w, String what, String note) throws Http.Reject, IOException {
        synchronized (locks[Math.floorMod(id.hashCode(), LOCKS)]) {
            Cases.Case c = cases.get(id);
            boolean mine = c != null && sender(c, w), may = c != null && approver(c, w);
            if (c == null || !mine && !may) { throw new Http.Reject(404, "no_case"); }
            if (what.equals("withdraw") ? !mine : !may) { throw new Http.Reject(403, "not_yours"); }
            if (!c.state().equals("open")) { throw new Http.Reject(409, "decided"); }
            boolean go = what.equals("approve");
            Map<String, Queue.Entry> held = held(c);
            Queue.Entry q = entry(c, held);
            if (q == null) {
                if (held.containsKey(c.json().optString("queue"))) { throw new Http.Reject(503, "queue"); }
                if (System.currentTimeMillis() - c.time() < SETTLE) { throw new Http.Reject(409, "not_yet"); }
                cases.change(c, "gone", "", "gone", "");
                throw new Http.Reject(409, "gone");
            }
            String verb = go ? "approved" : what.equals("withdraw") ? "withdrawn" : "rejected";
            c = cases.change(c, go ? "releasing" : "deleting", w.name, verb, note);
            trace(c, verb, w.name);
            c = finish(c);
            tell(shared.get(), c, verb, note);
            return c;
        }
    }

    private Map<String, Queue.Entry> held(Cases.Case c) throws Http.Reject {
        try {
            return queue.held(c.json().optString("mta"));
        } catch (IOException e) {
            JtZbrDlpExtension.log("hold queue not readable", e);
            throw new Http.Reject(503, "queue");
        }
    }

    /**
     * The message of this case. Queue numbers are used again, so the time must fit as well: Postfix notes when it began to take the message, the case
     * when it had it. Not the sender: Zimbra may have written another address of the same person into the queue (zimbraMailCanonicalAddress).
     */
    static Queue.Entry entry(Cases.Case c, Map<String, Queue.Entry> held) {
        Queue.Entry q = held.get(c.json().optString("queue"));
        return q != null && q.time() < c.time() + SETTLE && q.time() > c.time() - 6 * HOUR ? q : null;
    }

    /** Carries out what is decided. When Postfix does not do it, the case stays as it is and the next round tries again. */
    private Cases.Case finish(Cases.Case c) throws IOException {
        String mta = c.json().optString("mta"), id = c.json().optString("queue");
        boolean go = c.state().equals("releasing");
        try {
            if (entry(c, queue.held(mta)) != null) {
                if (go) { queue.release(mta, id); } else { queue.delete(mta, id); }
                if (entry(c, queue.held(mta)) != null) { throw new IOException("still on hold"); }
            }
        } catch (IOException e) {
            JtZbrDlpExtension.log("case " + c.id() + ": Postfix did not do it, trying again", e);
            return c;
        }
        return cases.change(c, go ? "sent" : last(c), "", go ? "released" : "deleted", "");
    }

    /** the final state after deleting: what the last decision was */
    private static String last(Cases.Case c) {
        JSONArray h = c.json().optJSONArray("history");
        for (int i = h == null ? -1 : h.length() - 1; i >= 0; i--) {
            String w = h.optJSONObject(i) == null ? "" : h.optJSONObject(i).optString("what");
            if (Set.of("rejected", "withdrawn", "expired").contains(w)) { return w; }
        }
        return "rejected";
    }

    // ---------------------------------------------------------------- every minute

    private int rounds;
    private final Set<String> told = new java.util.HashSet<>();

    /** mail that waits for people who have left or are switched off since then: whoever approves by the settings of now */
    void renew() {
        Settings s = shared.get();
        if (!shared.known()) { return; }
        for (Cases.Case x : cases.list(y -> y.state().equals("open"), Integer.MAX_VALUE)) {
            try {
                if (People.any(x.by())) { continue; }
                People.Approvers a = People.approvers(s, People.byId(x.user()), People.byId(x.from()), x.json().optString("fromName"));
                if (a.ids().isEmpty()) { continue; }
                synchronized (locks[Math.floorMod(x.id().hashCode(), LOCKS)]) {
                    Cases.Case c = cases.get(x.id());
                    if (c == null || !c.state().equals("open")) { continue; }
                    c = cases.put(new JSONObject(c.json().toString()).put("by", new JSONArray(a.ids())).put("may", a.may()), null);
                    c = cases.change(c, "open", "", "passed_on", "");
                    trace(c, "passed on", "");
                    ask(s, c, false);
                }
            } catch (ServiceException | JSONException | IOException e) {
                JtZbrDlpExtension.log("approvers of case " + x.id() + " not renewed", e);
            }
        }
    }

    /** people who approve and have gone since the settings were saved: the administrators and final approvers are told once, by one server */
    private void gaps() throws ServiceException {
        Settings s = shared.get();
        if (!shared.known() || s.mode != Settings.Mode.ENFORCE) {
            told.clear();
            return;
        }
        String first = "";
        for (Server x : Provisioning.getInstance().getAllServers()) { if (x.hasMailboxService() && (first.isEmpty() || x.getName().compareTo(first) < 0)) { first = x.getName(); } }
        List<Gaps.Gap> l = Gaps.find(s).stream().filter(g -> !g.where().equals("senders")).toList();
        Set<String> now = new java.util.HashSet<>();
        for (Gaps.Gap g : l) { now.add(g.toString()); }
        boolean fresh = !told.containsAll(now);
        told.retainAll(now);
        told.addAll(now);
        if (fresh && first.equals(Provisioning.getInstance().getLocalServer().getName())) { notify.gaps(l, People.usable(s.fallback.by())); }
    }

    private void round() {
        try {
            listen();
            // the setting "add the account's name" is made on one server; the others would keep what they have in memory
            Provisioning.getInstance().reload(Provisioning.getInstance().getConfig());
            look();
            boolean tenth = rounds++ % 10 == 0;
            if (tenth || cases.live() < 200) { renew(); }
            if (tenth) { gaps(); }
            cases.tidy((long) shared.get().copyGb << 30);
            cases.clean(System.currentTimeMillis() - shared.get().keepDays * 24 * HOUR);
        } catch (Throwable e) {   // the timer would stop for good
            JtZbrDlpExtension.log("round failed", e instanceof Exception x ? x : new IOException(e.toString()));
        }
    }

    void look() throws IOException {
        long now = System.currentTimeMillis();
        Map<String, Map<String, Queue.Entry>> held = new HashMap<>();
        Set<String> hosts = new LinkedHashSet<>(), known = new java.util.HashSet<>();
        hosts.add("");
        List<Cases.Case> live = cases.list(Cases.Case::live, Integer.MAX_VALUE);
        for (Cases.Case c : live) { hosts.add(c.json().optString("mta")); }
        String here = "";
        try { here = Provisioning.getInstance().getLocalServer().getName(); } catch (ServiceException e) { JtZbrDlpExtension.log("own name", e); }
        hosts.remove(here);
        for (String h : hosts) {
            try {
                held.put(h, queue.held(h));
            } catch (IOException e) {
                JtZbrDlpExtension.log("hold queue of " + (h.isEmpty() ? here : h) + " not readable", e);
            }
        }
        Settings s = shared.get();
        for (Cases.Case x : live) {
            if (x.state().equals("watching")) {   // left from before a restart, or without an answer so far
                check.add(x);
                continue;
            }
            String h = x.json().optString("mta");
            Map<String, Queue.Entry> q = held.get(h.equalsIgnoreCase(here) ? "" : h);
            if (q == null) { continue; }
            synchronized (locks[Math.floorMod(x.id().hashCode(), LOCKS)]) {
                Cases.Case c = cases.get(x.id());
                if (c == null || !c.live()) { continue; }
                known.add(c.json().optString("queue"));
                if (c.state().equals("clearing")) {
                    pass(c.id());
                } else if (c.state().equals("checking") && entry(c, q) != null) {
                    check.add(c);
                } else if (!c.state().equals("open") && !c.state().equals("checking")) {
                    finish(c);
                } else if (entry(c, q) == null) {
                    if (now - c.time() > SETTLE + 60_000 && !q.containsKey(c.json().optString("queue"))) { trace(cases.change(c, "gone", "", "gone", ""), "no longer on hold", ""); }
                } else if (c.until() < now) {
                    c = cases.change(c, "deleting", "", "expired", "");
                    trace(c, "expired", "");
                    c = finish(c);
                    tell(s, c, "expired", "");
                } else if (now > (c.time() + c.until()) / 2 && !c.json().optBoolean("reminded")) {
                    try {
                        c = cases.put(new JSONObject(c.json().toString()).put("reminded", true), null);
                    } catch (JSONException e) {
                        throw new IOException(e);
                    }
                    ask(s, c, true);
                }
            }
        }
        Map<String, Queue.Entry> own = held.getOrDefault("", Map.of());
        unknownHeld = (int) own.entrySet().stream().filter(e -> !known.contains(e.getKey()) && now - e.getValue().time() > SETTLE).count();
    }

}
