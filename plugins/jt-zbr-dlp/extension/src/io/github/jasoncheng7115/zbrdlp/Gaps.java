package io.github.jasoncheng7115.zbrdlp;

import com.zimbra.common.service.ServiceException;
import com.zimbra.cs.account.Account;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Settings that would leave a mail without anybody who can approve it. Why this finds every combination: whoever sends, the mail goes to the approvers of the
 * first line that fits, without the sender; when nobody is left, to the final approvers, without the sender. So with two final approvers who can sign in,
 * there is always one. With one, only that person can be stuck; with none, everybody whose line has nobody.
 */
final class Gaps {

    static final int MAX = 50;

    /** @param where fallback, routes, auditors, senders or stuck; @param why missing, inactive, nobody, self, none */
    record Gap(String where, String name, String why) {
        JSONObject json() throws JSONException { return new JSONObject().put("where", where).put("name", name).put("why", why); }
    }

    private Gaps() { }

    /** who is asked: the people of the line, else the final ones; never the sender, in neither of the two roles */
    static Set<String> pick(Set<String> line, Set<String> last, String user, String from) {
        for (Set<String> x : List.of(line, last)) {
            Set<String> s = new LinkedHashSet<>(x);
            s.remove(user);
            s.remove(from);
            if (!s.isEmpty()) { return s; }
        }
        return Set.of();
    }

    /** the only ones who can be without an approver; "*" stands for everybody without an own line that works */
    static Set<String> suspects(Set<String> last) { return last.isEmpty() ? Set.of("*") : last.size() == 1 ? last : Set.of(); }

    static List<Gap> find(Settings s) throws ServiceException {
        List<Gap> l = new ArrayList<>();
        look(l, "fallback", s.fallback.by());
        Set<String> by = new LinkedHashSet<>(), who = new LinkedHashSet<>();
        for (Settings.Route r : s.routes) {
            by.addAll(r.by());
            who.addAll(r.who());
        }
        look(l, "routes", by);
        look(l, "auditors", s.auditors);
        for (Settings.Rule r : s.rules) {
            who.addAll(r.from());
            who.addAll(r.notFrom());
        }
        for (String w : who) {
            if (l.size() >= MAX) { break; }
            String why = People.sender(w);
            if (!why.isEmpty()) { l.add(new Gap("senders", w, why)); }
        }
        if (s.rules.stream().anyMatch(r -> r.on() && r.action() == Settings.Action.APPROVE)) {
            for (String x : suspects(People.usable(s.fallback.by()))) {
                if (x.equals("*")) {
                    l.add(new Gap("stuck", "*", "none"));
                    continue;
                }
                Account a = People.byId(x);
                if (a != null && held(s, a) && People.approvers(s, a, a, a.getName()).ids().isEmpty()) { l.add(new Gap("stuck", a.getName(), "self")); }
            }
        }
        return l;
    }

    /** whether a rule can hold mail of this account at all */
    private static boolean held(Settings s, Account a) {
        String n = a.getName().toLowerCase(Locale.ROOT);
        return s.rules.stream().anyMatch(r -> r.on() && r.action() == Settings.Action.APPROVE && (r.from().isEmpty() || r.from().stream().anyMatch(e -> People.fits(a, n, e))) && r.notFrom().stream().noneMatch(e -> People.fits(a, n, e)));
    }

    private static void look(List<Gap> l, String where, Iterable<String> names) throws ServiceException {
        for (String n : names) {
            if (l.size() >= MAX) { return; }
            String why = People.look(n).why();
            if (!why.isEmpty()) { l.add(new Gap(where, n, why)); }
        }
    }

    /**
     * Entries that must not be saved: new ones always, old ones too unless everything is switched off, which has to be possible at any time.
     */
    static List<Gap> refused(Settings before, Settings s) throws ServiceException {
        Set<String> old = new LinkedHashSet<>(before.fallback.by());
        for (Settings.Route r : before.routes) { old.addAll(r.by()); }
        old.addAll(before.auditors);
        List<Gap> l = new ArrayList<>();
        for (Gap g : find(s)) { if (Set.of("fallback", "routes", "auditors").contains(g.where) && (s.mode != Settings.Mode.OFF || !old.contains(g.name))) { l.add(g); } }
        return l;
    }

    static JSONArray json(List<Gap> l) throws JSONException {
        JSONArray a = new JSONArray();
        for (Gap g : l) { a.put(g.json()); }
        return a;
    }
}
