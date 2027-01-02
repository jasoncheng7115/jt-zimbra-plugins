package io.github.jasoncheng7115.zbrdlp;

import com.zimbra.common.account.ZAttrProvisioning;
import com.zimbra.common.service.ServiceException;
import com.zimbra.common.util.ZimbraLog;
import com.zimbra.cs.account.Account;
import com.zimbra.cs.account.AuthToken;
import com.zimbra.cs.account.Config;
import com.zimbra.cs.account.Provisioning;
import com.zimbra.cs.account.Server;
import com.zimbra.cs.extension.ExtensionHttpHandler;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** POST :7071/service/extension/jt-zbr-dlp-admin, only for global administrators. */
public final class AdminHandler extends ExtensionHttpHandler {

    private static final String MILTERS = "zimbraMtaSmtpdMilters", ACTION = "zimbraMtaMilterDefaultAction", USER = "zimbraSmtpSendAddAuthenticatedUser";
    private final Service service;
    private final Desk desk;

    AdminHandler(Service service) {
        this.service = service;
        this.desk = new Desk(service);
    }

    @Override
    public String getPath() { return "/" + JtZbrDlpExtension.PRODUCT + "-admin"; }

    @Override
    public void doPost(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        try {
            Provisioning prov = Provisioning.getInstance();
            if (req.getLocalPort() != prov.getLocalServer().getAdminPort()) { throw new Http.Reject(404, "not_found"); }
            AuthToken at = Http.adminSession(req);
            Account admin = at.isExpired() || !at.isAdmin() || at.isDelegatedAuth() ? null : prov.getAccountById(at.getAccountId());
            if (admin == null || !admin.isIsAdminAccount()) { throw new Http.Reject(403, "global_admin_only"); }
            JSONObject in = Http.readJson(req, 4 << 20);
            Service.Who w = new Service.Who(admin.getId(), admin.getName(), true);
            switch (in.optString("action", "")) {
                case "state":
                    Http.send(resp, 200, state(w));
                    return;
                case "save": {
                    JSONObject o = in.optJSONObject("settings");
                    if (o == null) { throw new Http.Reject(400, "settings"); }
                    save(o, in.optInt("revision", -1), w);
                    ZimbraLog.security.info("%s: settings changed, mode=%s, admin=%s", JtZbrDlpExtension.PRODUCT, service.shared.get().mode, admin.getName());
                    Http.send(resp, 200, state(w));
                    return;
                }
                case "aiTest":
                case "aiModels":
                    Http.send(resp, 200, tryAi(in));
                    return;
                case "find":
                    Http.send(resp, 200, find(in));
                    return;
                case "ocrTest":
                    Http.send(resp, 200, tryOcr(in));
                    return;
                case "all":
                    Http.send(resp, 200, Peers.gather(desk.all(w, in), w, in));
                    return;
                default: {
                    Server s = Peers.other(in.optString("server", ""));
                    if (s != null) { Peers.relay(s, w, in, resp); } else { desk.serve(w, in, resp); }
                }
            }
        } catch (Http.Reject r) {
            Http.error(resp, r.status, r.code, r.more);
        } catch (Settings.Bad e) {
            Http.error(resp, 400, "field_" + e.getMessage());
        } catch (ServiceException | JSONException e) {
            JtZbrDlpExtension.log("request of the console failed", e);
            Http.error(resp, 500, "internal");
        }
    }

    /** while somebody types: names that fit "text"; afterwards: what is wrong with "names" */
    private static JSONObject find(JSONObject in) throws ServiceException, JSONException {
        boolean senders = in.optBoolean("senders");
        JSONArray rows = new JSONArray(), names = in.optJSONArray("names");
        for (People.Name n : People.find(in.optString("text", ""), senders, 12)) { rows.put(new JSONObject().put("name", n.name()).put("display", Letter.clean(n.display(), 100)).put("kind", n.kind())); }
        List<Gaps.Gap> bad = new ArrayList<>();
        for (int i = 0; names != null && i < Math.min(50, names.length()); i++) {
            String n = names.optString(i, "").toLowerCase(java.util.Locale.ROOT), why = n.length() > 256 ? "missing" : senders ? People.sender(n) : People.look(n).why();
            if (!why.isEmpty()) { bad.add(new Gaps.Gap("", n, why)); }
        }
        return new JSONObject().put("rows", rows).put("bad", Gaps.json(bad));
    }

    private JSONObject state(Service.Who w) throws ServiceException, JSONException {
        JSONObject o = status(service);
        Settings s = service.shared.get();
        Provisioning prov = Provisioning.getInstance();
        List<Gaps.Gap> gaps = Gaps.find(s);
        o = Peers.gather(o, w, new JSONObject().put("action", "state"));
        JSONArray open = new JSONArray();
        for (Server x : prov.getAllServers("mta")) { if (s.mode != Settings.Mode.OFF && !connected(x)) { open.put(x.getName()); } }
        JSONObject shown = s.json();
        shown.remove("undo");
        shown.remove("strip");
        shown.getJSONObject("ai").put("hasKey", !s.ai.key().isEmpty()).remove("key");   // never leaves the server again
        return o.put("settings", shown).put("revision", service.shared.revision()).put("problem", service.shared.problem()).put("gaps", Gaps.json(gaps)).put("unchecked", open);
    }

    /** what this server says about itself */
    static JSONObject status(Service v) throws ServiceException, JSONException {
        Server me = Provisioning.getInstance().getLocalServer();
        long day = System.currentTimeMillis() - 86_400_000L;
        int held = v.cases.list(c -> c.time() > day && !c.state().equals("recorded"), Integer.MAX_VALUE).size(), recorded = v.cases.list(c -> c.time() > day && c.state().equals("recorded"), Integer.MAX_VALUE).size();
        JSONArray a = new JSONArray().put(new JSONObject().put("name", me.getName()).put("version", JtZbrDlpExtension.version()).put("listening", v.milter.running())
            .put("mode", Settings.low(v.shared.get().mode)).put("waiting", v.cases.count("open") + v.cases.count("releasing") + v.cases.count("deleting"))
            .put("checking", v.cases.count("checking") + v.cases.count("clearing") + v.cases.count("watching")).put("aiProblem", v.shared.get().ai.on() ? v.check.problem() : "").put("records", v.cases.size()).put("copyBytes", v.cases.used()).put("copyFull", v.cases.full()).put("pdfTool", Pdf.there()).put("boxed", Run.boxed()).put("ocrTool", Ocr.there()).put("ocrLangs", new JSONArray(Ocr.langs())).put("day", held).put("recorded", recorded).put("unknownHeld", v.unknownHeld())
            .put("mta", me.hasMailboxService() && Arrays.asList(me.getMultiAttr(ZAttrProvisioning.A_zimbraServiceEnabled)).contains("mta")).put("connected", connected(me)));
        if (a.getJSONObject(0).getBoolean("mta")) { a.getJSONObject(0).put("active", v.active()); }
        for (String m : Service.mailOnly()) {
            Server s = Provisioning.getInstance().getServerByName(m);
            if (s != null && address(s, false).equals(address(me))) { a.put(new JSONObject().put("name", m).put("mailOnly", true).put("mta", true).put("connected", connected(s)).put("asks", me.getName())); }
        }
        return new JSONObject().put("servers", a);
    }

    // ---------------------------------------------------------------- Zimbra's settings that connect Postfix

    private static final String ALL = "*", ENABLED = "zimbraMilterServerEnabled", BIND = "zimbraMilterBindAddress";

    /** which address a mail server asks: its own, or a mailbox server when it has no mailboxes itself */
    private static String address(Server s, boolean first) throws ServiceException {
        if (s.hasMailboxService()) { return "inet:127.0.0.1:" + Milter.PORT; }
        for (String v : values(s)) { if (ours(v)) { return bare(v); } }
        return first ? address(Provisioning.getInstance().getLocalServer()) : "";
    }

    private static String address(Server s) { return "inet:" + s.getAttr(ZAttrProvisioning.A_zimbraServiceHostname, s.getName()) + ":" + Milter.PORT; }

    static boolean ours(String v) { return bare(v).startsWith("inet:") && bare(v).endsWith(":" + Milter.PORT); }

    /** the address without its options: {inet:host:port, option=...} */
    private static String bare(String v) {
        String s = v.startsWith("{") ? v.substring(1).trim() : v;
        int e = 0;
        while (e < s.length() && ",}".indexOf(s.charAt(e)) < 0 && !Character.isWhitespace(s.charAt(e))) { e++; }
        return s.substring(0, e);
    }

    /** the milters of a value: separated by commas or blanks, but {...} is one */
    static List<String> split(String v) {
        List<String> l = new ArrayList<>();
        StringBuilder b = new StringBuilder();
        int deep = 0;
        for (char c : (v + " ").toCharArray()) {
            deep += c == '{' ? 1 : c == '}' ? -1 : 0;
            if (deep <= 0 && (c == ',' || Character.isWhitespace(c))) {
                if (b.length() > 0) { l.add(b.toString()); }
                b.setLength(0);
            } else {
                b.append(c);
            }
        }
        return l;
    }

    private static List<String> values(Server s) { return split(s.getAttr(MILTERS, "")); }

    /** Zimbra passes our address on to Postfix only when its own milter service is on, too */
    private static boolean connected(Server s) { return values(s).stream().anyMatch(AdminHandler::ours) && s.getBooleanAttr(ENABLED, false); }

    /** The page does not know the key: a new one is encrypted here, the stored one stays as long as the address is the same. */
    private void key(JSONObject ai) throws JSONException, Settings.Bad {
        Settings.Ai old = service.shared.get().ai;
        String fresh = ai.optString("newKey", "").trim(), url = Settings.ai(new JSONObject().put("url", ai.optString("url", ""))).url();
        ai.remove("newKey");
        if (!fresh.isEmpty() && (url.isEmpty() || fresh.length() > 2000 || !fresh.chars().allMatch(c -> c > 32 && c < 127))) { throw new Settings.Bad("aiKey"); }
        try {
            ai.put("key", !fresh.isEmpty() ? Secret.seal(fresh, url) : ai.optBoolean("hasKey") && url.equals(old.url()) ? old.key() : "");
        } catch (java.security.GeneralSecurityException | ServiceException e) {
            throw new Settings.Bad("aiKey");
        }
    }

    /** the settings on the page, before they are saved, with a text the administrator wrote for it; or only the list of models */
    private JSONObject tryAi(JSONObject in) throws JSONException, Settings.Bad {
        JSONObject o = in.optJSONObject("ai") == null ? new JSONObject() : in.getJSONObject("ai");
        key(o);
        boolean list = in.optString("action").equals("aiModels");
        Settings.Ai s = Settings.ai(o.put("on", !list));
        if (s.url().isEmpty()) { throw new Settings.Bad("aiUrl"); }
        long t = System.nanoTime();
        try {
            String key = s.key().isEmpty() ? "" : Secret.open(s.key(), s.url());
            if (key == null) { throw new Ai.Failed("key"); }
            if (list) { return new JSONObject().put("models", Ai.models(s, key, t + 15_000_000_000L)); }
            String text = in.optString("text", "");
            Ai.Answer a = Ai.ask(s, key, "From: a@example.com\nTo (outside the company): b@example.net\nSubject: test", text.substring(0, Math.min(text.length(), 20_000)), t + 80_000_000_000L);
            return new JSONObject().put("violation", a.violation()).put("reason", a.reason()).put("seconds", Math.round((System.nanoTime() - t) / 1e8) / 10.0);
        } catch (Ai.Failed e) {
            return new JSONObject().put("problem", e.code);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new JSONObject().put("problem", "timeout");
        }
    }

    /** a page that comes with the plugin, read on this server with the languages on the page */
    private JSONObject tryOcr(JSONObject in) throws JSONException, Settings.Bad, IOException {
        Settings.Ocr s = Settings.ocr((in.optJSONObject("ocr") == null ? new JSONObject() : in.getJSONObject("ocr")).put("on", true));
        if (!Ocr.there() || !Ocr.langs().containsAll(s.langs())) { return new JSONObject().put("problem", "missing"); }
        long t = System.nanoTime();
        String x = service.ocr.sample(s.langs(), t + 85_000_000_000L);
        if (x == null) { return new JSONObject().put("problem", "busy"); }
        return new JSONObject().put("seconds", Math.round((System.nanoTime() - t) / 1e8) / 10.0).put("text", Letter.clean(x, 400)).put("server", serverName());
    }

    private static String serverName() {
        try { return Provisioning.getInstance().getLocalServer().getName(); } catch (ServiceException e) { return ""; }
    }

    private void save(JSONObject in, int seen, Service.Who w) throws ServiceException, JSONException, Settings.Bad, Http.Reject {
        Provisioning prov = Provisioning.getInstance();
        if (in.optJSONObject("ai") != null) { key(in.getJSONObject("ai")); }
        Settings before = service.shared.get(), s = new Settings(in.put("strip", before.strip).put("undo", before.json().getJSONObject("undo")));
        List<Gaps.Gap> bad = Gaps.refused(before, s);
        if (!bad.isEmpty()) { throw new Http.Reject(400, "people", new JSONObject().put("gaps", Gaps.json(bad))); }
        boolean on = s.mode != Settings.Mode.OFF;
        JSONObject undo = s.json().getJSONObject("undo");
        Map<com.zimbra.cs.account.Entry, Map<String, Object>> todo = new java.util.LinkedHashMap<>();
        Config all = prov.getConfig();
        prov.reload(all);   // another server may have changed it; kept in memory without a limit
        Set<String> ready = on ? ready(w) : Set.of();
        todo.put(all, on ? change(all, undo, ALL, USER, "TRUE") : back(all, undo, ALL));
        for (Server x : prov.getAllServers("mta")) {
            // a server that would ask a plugin which is not there would answer all of its mail with "try again later"
            if (!on) { todo.put(x, disconnect(x, undo, split(all.getAttr(MILTERS, "")))); } else if (!x.hasMailboxService() || ready.contains(x.getName())) { todo.put(x, connect(x, undo, s.mode == Settings.Mode.ENFORCE)); }
        }
        // the header with the account's name is taken off again when it is there only because of this plugin
        boolean strip = undo.optJSONObject(ALL) != null && undo.getJSONObject(ALL).has(USER);
        if (on) { store(new Settings(s.json().put("undo", undo).put("strip", strip)), seen); } else { store(s, seen); }   // known before anything is changed
        for (Map.Entry<com.zimbra.cs.account.Entry, Map<String, Object>> e : todo.entrySet()) { if (!e.getValue().isEmpty()) { prov.modifyAttrs(e.getKey(), e.getValue()); } }
        if (!on) { store(new Settings(s.json().put("undo", undo).put("strip", false)), service.shared.revision()); }
    }

    /** the servers on which the plugin answers and waits for questions of the mail server */
    private Set<String> ready(Service.Who w) throws ServiceException, JSONException {
        JSONArray a = Peers.gather(status(service), w, new JSONObject().put("action", "state")).getJSONArray("servers");
        Set<String> s = new LinkedHashSet<>();
        for (int i = 0; i < a.length(); i++) { if (a.getJSONObject(i).optBoolean("listening")) { s.add(a.getJSONObject(i).getString("name")); } }
        return s;
    }

    private void store(Settings s, int seen) throws ServiceException, JSONException, Http.Reject {
        try {
            service.shared.save(s, seen);
        } catch (Http.Reject | ServiceException | JSONException e) {
            throw e;
        } catch (Exception e) {
            throw ServiceException.FAILURE("settings not saved", e);
        }
    }

    private static String now(com.zimbra.cs.account.Entry e, String name) {
        String v = e.getAttr(name, false);
        return v == null ? "" : v;
    }

    /** one value, with a note of what was there before; only the first change is noted */
    private static Map<String, Object> change(com.zimbra.cs.account.Entry e, JSONObject undo, String key, String name, String value) throws JSONException {
        Map<String, Object> m = new HashMap<>();
        if (now(e, name).equals(value)) { return m; }
        JSONObject u = undo.optJSONObject(key) == null ? new JSONObject() : undo.getJSONObject(key);
        if (!u.has(name)) { u.put(name, new JSONArray().put(now(e, name)).put(value)); }
        undo.put(key, u);
        m.put(name, value);
        return m;
    }

    /** as it was before; what somebody else has changed since stays */
    private static Map<String, Object> back(com.zimbra.cs.account.Entry e, JSONObject undo, String key) throws JSONException {
        Map<String, Object> m = new HashMap<>();
        JSONObject u = undo.optJSONObject(key);
        for (String n : u == null || u.length() == 0 ? new String[0] : JSONObject.getNames(u)) {
            JSONArray v = u.getJSONArray(n);
            if (now(e, n).equals(v.getString(1))) { m.put(n, v.getString(0)); }
        }
        undo.remove(key);
        return m;
    }

    /** Other milters stay. Without an answer of ours: go on while only observing, "try again later" when mail must be held. */
    private static Map<String, Object> connect(Server x, JSONObject undo, boolean strict) throws ServiceException, JSONException {
        Map<String, Object> m = new HashMap<>();
        String mine = address(x, true);
        if (mine.isEmpty()) { return m; }
        if (!x.getBooleanAttr(ENABLED, false)) {
            m.putAll(change(x, undo, x.getId(), ENABLED, "TRUE"));
            m.putAll(change(x, undo, x.getId(), ACTION, "accept"));   // that service was off: when it does not run, mail goes on as before
        }
        if (now(x, BIND).isEmpty() && x.getAttr(BIND, "").isEmpty()) { m.putAll(change(x, undo, x.getId(), BIND, "127.0.0.1")); }   // else open to the network
        List<String> v = values(x);
        v.removeIf(AdminHandler::ours);
        v.add(0, "{" + mine + ",connect_timeout=10s,default_action=" + (strict ? "tempfail" : "accept") + "}");
        String want = String.join(" ", v);
        if (!want.equals(now(x, MILTERS))) { m.put(MILTERS, want); }
        return m;
    }

    private static Map<String, Object> disconnect(Server x, JSONObject undo, List<String> general) throws JSONException {
        Map<String, Object> m = back(x, undo, x.getId());
        List<String> v = split(now(x, MILTERS));
        if (v.removeIf(AdminHandler::ours)) { m.put(MILTERS, v.equals(general) ? "" : String.join(" ", v)); }   // empty: the value for all servers counts again
        return m;
    }
}
