package io.github.jasoncheng7115.zbrdlp;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** What the administrator sets, the same on every server. Immutable; {@link Shared} keeps it in LDAP. */
final class Settings {

    enum Mode { OFF, OBSERVE, ENFORCE }

    /** in the order of strictness */
    enum Action { RECORD, APPROVE, REFUSE }

    static final int MAX_RULES = 100, MAX_LIST = 1000, MAX_ROUTES = 2000;

    /** All conditions that are set must hold; a number of 0 means "not asked". */
    record Rule(String id, String name, boolean on, Action action, List<String> from, List<String> notFrom, List<String> notTo,
                boolean attachment, boolean unread, boolean ai, List<String> types, int mb, int recipients, int ids, int cards, List<String> words, int wordsMin) { }

    /** whose mail is approved by whom; may: they can open the content */
    record Route(List<String> who, List<String> by, boolean may) { }

    /**
     * The check by an AI server. key: encrypted; send: without an answer the mail goes on, else a person decides; minutes: until that; chars: of
     * one question; outside: the server may be outside the own network
     */
    record Ai(boolean on, String url, boolean outside, String model, String key, String policy, boolean send, int minutes, int chars) { }

    /** Text in pictures. langs: names of Tesseract; pages: of one mail at most; minutes: after that the rest stays unread */
    record Ocr(boolean on, List<String> langs, int pages, int minutes, boolean send) { }

    static final class Bad extends Exception {
        private static final long serialVersionUID = 1L;
        Bad(String field) { super(field, null, false, false); }
    }

    final Mode mode;
    final List<Rule> rules;
    final List<Route> routes;
    /** the last ones asked: when no line fits or the sender would approve the own mail */
    final Route fallback;
    final int expireHours, keepDays;
    final boolean notify, strip;
    /** these accounts and lists see every record and its content, but decide nothing */
    final List<String> auditors;
    /** the administrator may open the content in the console */
    final boolean adminContent;
    /** keep a copy of every recorded and decided mail as long as its record; copyGb: together at most, on each server */
    final boolean copies;
    final int copyGb;
    /** addresses of other mail servers that check their mail with this plugin themselves */
    final Set<String> relays;
    /** read the text of PDF files, with the programs of the operating system */
    final boolean pdf;
    final Ai ai;
    final Ocr ocr;
    /** what Zimbra's own settings were before this plugin changed them: {server, or * for all: {name: value}} */
    final JSONObject undo;
    private final JSONObject json;

    Settings(JSONObject in) throws Bad {
        mode = pick(Mode.class, in, "mode", Mode.OFF);
        expireHours = number(in, "expireHours", 72, 1, 96);   // Postfix gives up mail older than five days at the first problem
        keepDays = number(in, "keepDays", 180, 1, 3650);
        notify = in.optBoolean("notify", true);
        strip = in.optBoolean("strip", false);
        auditors = people(in, "auditors", "auditors");
        if (auditors.size() > 50 || auditors.stream().anyMatch(b -> b.indexOf('@') < 1)) { throw new Bad("auditors"); }
        adminContent = in.optBoolean("adminContent");
        copies = in.optBoolean("copies");
        copyGb = number(in, "copyGb", 10, 1, 100_000);
        relays = relays(in);
        ocr = ocr(in.optJSONObject("ocr") == null ? new JSONObject() : in.optJSONObject("ocr"));
        pdf = in.optBoolean("pdf", false) || ocr.on;   // a scan is known by its missing text
        ai = ai(in.optJSONObject("ai") == null ? new JSONObject() : in.optJSONObject("ai"));
        undo = in.optJSONObject("undo") == null ? new JSONObject() : in.optJSONObject("undo");
        List<Rule> r = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (JSONObject o : objects(in, "rules", MAX_RULES)) {
            String id = o.optString("id", "");
            if (!id.matches("[a-z0-9]{1,16}") || !seen.add(id)) { throw new Bad("rules"); }
            String name = Letter.clean(o.optString("name", ""), 100);
            if (name.isEmpty()) { throw new Bad("ruleName"); }
            Rule x = new Rule(id, name, o.optBoolean("on", true), pick(Action.class, o, "action", Action.APPROVE), people(o, "from", "ruleFrom"), people(o, "notFrom", "ruleNotFrom"),
                domains(o), o.optBoolean("attachment"), o.optBoolean("unread"), o.optBoolean("ai"), types(o), number(o, "mb", 0, 0, 10_000), number(o, "recipients", 0, 0, 10_000),
                number(o, "ids", 0, 0, 10_000), number(o, "cards", 0, 0, 10_000), words(o), number(o, "wordsMin", 1, 1, 1000));
            if (x.ai && x.action == Action.REFUSE) { throw new Bad("ruleAi"); }   // a model errs: a person decides
            r.add(x);
        }
        rules = Collections.unmodifiableList(r);
        List<Route> w = new ArrayList<>();
        for (JSONObject o : objects(in, "routes", MAX_ROUTES)) {
            Route x = new Route(people(o, "who", "routeWho"), people(o, "by", "routeBy"), o.optBoolean("may", true));
            if (x.who.isEmpty() || x.by.isEmpty()) { throw new Bad("routes"); }
            if (x.by.stream().anyMatch(b -> b.indexOf('@') < 1)) { throw new Bad("routeBy"); }
            w.add(x);
        }
        routes = Collections.unmodifiableList(w);
        List<String> last = people(in, "fallback", "fallback");
        if (last.stream().anyMatch(b -> b.indexOf('@') < 1)) { throw new Bad("fallback"); }
        fallback = new Route(Collections.emptyList(), last, in.optBoolean("fallbackMay", true));
        if (mode == Mode.ENFORCE && last.isEmpty() && r.stream().anyMatch(x -> x.on && x.action == Action.APPROVE)) { throw new Bad("fallbackMissing"); }
        try {
            json = write();
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
    }

    static Settings initial() {
        try {
            return new Settings(new JSONObject());
        } catch (Bad e) {
            throw new IllegalStateException(e);
        }
    }

    /** a copy: callers may change it */
    JSONObject json() {
        try {
            return new JSONObject(json.toString());
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
    }

    private JSONObject write() throws JSONException {
        JSONArray r = new JSONArray(), w = new JSONArray();
        for (Rule x : rules) {
            r.put(new JSONObject().put("id", x.id).put("name", x.name).put("on", x.on).put("action", low(x.action)).put("from", new JSONArray(x.from)).put("notFrom", new JSONArray(x.notFrom))
                .put("notTo", new JSONArray(x.notTo)).put("attachment", x.attachment).put("unread", x.unread).put("ai", x.ai).put("types", new JSONArray(x.types)).put("mb", x.mb)
                .put("recipients", x.recipients).put("ids", x.ids).put("cards", x.cards).put("words", new JSONArray(x.words)).put("wordsMin", x.wordsMin));
        }
        for (Route x : routes) { w.put(new JSONObject().put("who", new JSONArray(x.who)).put("by", new JSONArray(x.by)).put("may", x.may)); }
        return new JSONObject().put("mode", low(mode)).put("expireHours", expireHours).put("keepDays", keepDays).put("notify", notify).put("strip", strip)
            .put("auditors", new JSONArray(auditors)).put("adminContent", adminContent).put("copies", copies).put("copyGb", copyGb).put("relays", new JSONArray(relays)).put("undo", undo).put("pdf", pdf)
            .put("ai", new JSONObject().put("on", ai.on).put("url", ai.url).put("outside", ai.outside).put("model", ai.model).put("key", ai.key).put("policy", ai.policy).put("send", ai.send).put("minutes", ai.minutes).put("chars", ai.chars))
            .put("ocr", new JSONObject().put("on", ocr.on).put("langs", new JSONArray(ocr.langs)).put("pages", ocr.pages).put("minutes", ocr.minutes).put("send", ocr.send))
            .put("rules", r).put("routes", w).put("fallback", new JSONArray(fallback.by)).put("fallbackMay", fallback.may);
    }

    static Ai ai(JSONObject o) throws Bad {
        String url = noSlash(Letter.clean(o.optString("url", ""), 500)), model = Letter.clean(o.optString("model", ""), 200), key = o.optString("key", ""), policy = o.optString("policy", "").trim();
        if (!url.isEmpty()) { try { io.github.jasoncheng7115.zbrdlp.Ai.address(url); } catch (io.github.jasoncheng7115.zbrdlp.Ai.Failed e) { throw new Bad("aiUrl"); } }
        if (policy.length() > 8000) { throw new Bad("aiPolicy"); }
        if (key.length() > 4000 || !key.isEmpty() && !key.startsWith("v1:")) { throw new Bad("aiKey"); }
        boolean on = o.optBoolean("on");
        if (on && url.isEmpty()) { throw new Bad("aiUrl"); }
        if (on && model.isEmpty()) { throw new Bad("aiModel"); }
        if (on && policy.isEmpty()) { throw new Bad("aiPolicy"); }
        return new Ai(on, url, o.optBoolean("outside"), model, key, policy, o.optBoolean("send"), number(o, "minutes", 10, 1, 240), number(o, "chars", 12_000, 2_000, 60_000));
    }

    /** without the slashes at its end */
    private static String noSlash(String s) {
        int n = s.length();
        while (n > 0 && s.charAt(n - 1) == '/') { n--; }
        return s.substring(0, n);
    }

    static Ocr ocr(JSONObject o) throws Bad {
        List<String> l = new ArrayList<>();
        JSONArray a = o.optJSONArray("langs");
        for (int i = 0; a != null && i < a.length(); i++) {   // not strings(): these names have capitals
            String s = a.optString(i, "");
            if (i >= 5 || !io.github.jasoncheng7115.zbrdlp.Ocr.lang(s) || s.equals("osd")) { throw new Bad("ocrLangs"); }
            if (!l.contains(s)) { l.add(s); }
        }
        boolean on = o.optBoolean("on");
        if (on && l.isEmpty()) { throw new Bad("ocrLangs"); }
        return new Ocr(on, Collections.unmodifiableList(l), number(o, "pages", 30, 1, 200), number(o, "minutes", 10, 1, 240), o.optBoolean("send"));
    }

    static String low(Enum<?> e) { return e.name().toLowerCase(Locale.ROOT); }

    private static <T extends Enum<T>> T pick(Class<T> c, JSONObject o, String k, T d) throws Bad {
        String v = o.optString(k, "");
        if (v.isEmpty()) { return d; }
        for (T t : c.getEnumConstants()) { if (low(t).equals(v)) { return t; } }
        throw new Bad(k);
    }

    private static int number(JSONObject o, String k, int d, int min, int max) throws Bad {
        int v = o.has(k) ? o.optInt(k, Integer.MIN_VALUE) : d;
        if (v < min || v > max) { throw new Bad(k); }
        return v;
    }

    private static List<JSONObject> objects(JSONObject o, String k, int max) throws Bad {
        JSONArray a = o.optJSONArray(k);
        List<JSONObject> l = new ArrayList<>();
        if (a != null && a.length() > max) { throw new Bad(k); }
        for (int i = 0; a != null && i < a.length(); i++) {
            JSONObject x = a.optJSONObject(i);
            if (x == null) { throw new Bad(k); }
            l.add(x);
        }
        return l;
    }

    private static List<String> strings(JSONObject o, String k, String field) throws Bad {
        JSONArray a = o.optJSONArray(k);
        Map<String, Boolean> l = new LinkedHashMap<>();
        if (a != null && a.length() > MAX_LIST) { throw new Bad(field); }
        for (int i = 0; a != null && i < a.length(); i++) {
            String s = Letter.clean(a.optString(i, ""), 256).toLowerCase(Locale.ROOT);
            if (!s.isEmpty()) { l.put(s, true); }
        }
        return Collections.unmodifiableList(new ArrayList<>(l.keySet()));
    }

    /** addresses of accounts and lists, domains, * for everybody */
    private static List<String> people(JSONObject o, String k, String field) throws Bad {
        List<String> l = strings(o, k, field);
        for (String s : l) { if (!s.equals("*") && !name(s)) { throw new Bad(field); } }
        return l;
    }

    private static Set<String> relays(JSONObject o) throws Bad {
        Set<String> l = new java.util.LinkedHashSet<>();
        for (String s : strings(o, "relays", "relays")) {
            String ip = People.plain(s);
            if (ip.isEmpty() || People.loopback(ip) || l.size() >= 50) { throw new Bad("relays"); }
            l.add(ip);
        }
        return Collections.unmodifiableSet(l);
    }

    /** user@domain or a domain with at least one dot */
    static boolean name(String s) {
        int at = s.indexOf('@');
        String d = s.substring(at + 1);
        if (at == 0 || d.length() > 253 || d.startsWith(".") || d.endsWith(".") || d.contains("..") || at < 0 && !d.contains(".")) { return false; }
        for (int i = 0; i < at; i++) { if (Character.isWhitespace(s.charAt(i)) || Character.isISOControl(s.charAt(i)) || ",;<>\"".indexOf(s.charAt(i)) >= 0) { return false; } }
        return !d.isEmpty() && d.chars().allMatch(c -> c >= 'a' && c <= 'z' || c >= '0' && c <= '9' || c == '-' || c == '.');
    }

    private static List<String> domains(JSONObject o) throws Bad {
        List<String> l = strings(o, "notTo", "ruleNotTo");
        for (String s : l) { if (!name(s)) { throw new Bad("ruleNotTo"); } }
        return l;
    }

    private static List<String> types(JSONObject o) throws Bad {
        List<String> l = new ArrayList<>();
        for (String s : strings(o, "types", "ruleTypes")) {
            String t = s.replaceFirst("^\\*?\\.", "");
            if (!t.matches("[a-z0-9_-]{1,16}")) { throw new Bad("ruleTypes"); }
            l.add(t);
        }
        return Collections.unmodifiableList(l);
    }

    private static List<String> words(JSONObject o) throws Bad {
        List<String> l = strings(o, "words", "ruleWords");
        for (String s : l) { if (s.length() < 2) { throw new Bad("ruleWords"); } }
        return l;
    }
}
