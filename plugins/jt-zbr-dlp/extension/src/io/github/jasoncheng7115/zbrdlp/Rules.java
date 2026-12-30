package io.github.jasoncheng7115.zbrdlp;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;

/** Which rules fit a message. */
final class Rules {

    /** @param why short codes with a number, for the page: no found text in them */
    record Hit(Settings.Rule rule, List<String> why) { }

    private static final Settings.Rule DAMAGED = new Settings.Rule("damaged", "", true, Settings.Action.APPROVE, List.of(), List.of(), List.of(), false, false, false, List.of(), 0, 0, 0, 0, List.of(), 1);

    private Rules() { }

    static List<String> words(Settings s) {
        Set<String> w = new LinkedHashSet<>();
        for (Settings.Rule r : s.rules) { if (r.on()) { w.addAll(r.words()); } }
        return new ArrayList<>(w);
    }

    /**
     * @param outside recipients that are not in this Zimbra
     * @param sender  whether the sender is somebody of such a list entry: by the sign-in or by the address the program gave
     * @param sure    the same, but by the sign-in only: everybody can write any address, so it is no way around a rule
     * @param ask     takes the rules that fit but for the answer of the AI server, which is not known yet
     */
    static List<Hit> match(Settings s, Letter l, Detect d, long size, List<String> outside, Predicate<String> sender, Predicate<String> sure, List<Hit> ask) {
        List<Hit> hits = new ArrayList<>();
        for (Settings.Rule r : s.rules) {
            if (!r.on()) { continue; }
            List<String> to = new ArrayList<>(outside);
            to.removeIf(a -> r.notTo().stream().anyMatch(p -> fits(a, p)));
            if (to.isEmpty() || !r.from().isEmpty() && r.from().stream().noneMatch(sender) || r.notFrom().stream().anyMatch(sure)) { continue; }
            List<String> why = new ArrayList<>();
            boolean ok = true;
            if (r.attachment()) { ok &= add(why, "attachment", l.items.size(), 1); }
            if (r.unread()) { ok &= add(why, "unread", (int) l.items.stream().filter(i -> !i.read()).count() + l.strange + (l.damaged ? 1 : 0), 1); }
            if (!r.types().isEmpty()) {
                long n = l.items.stream().filter(i -> r.types().contains(Letter.ext(i.name()))).count() + l.inside.stream().filter(i -> r.types().contains(Letter.ext(i))).count();
                ok &= add(why, "types", (int) n, 1);
            }
            if (r.mb() > 0) { ok &= add(why, "mb", (int) (size >> 20), r.mb()); }
            if (r.recipients() > 0) { ok &= add(why, "recipients", to.size(), r.recipients()); }
            if (r.ids() > 0) { ok &= add(why, "ids", d.ids(), r.ids()); }
            if (r.cards() > 0) { ok &= add(why, "cards", d.cards(), r.cards()); }
            if (!r.words().isEmpty()) { ok &= add(why, "words", (int) r.words().stream().filter(d.words()::contains).count(), r.wordsMin()); }
            if (ok) { (r.ai() ? ask : hits).add(new Hit(r, why)); }
        }
        // what cannot be taken apart may show something else to its reader: a person has to look at it, whatever the rules are about
        if (l.damaged && s.rules.stream().anyMatch(Settings.Rule::on) && strictest(hits) == Settings.Action.RECORD) { hits.add(new Hit(DAMAGED, List.of("damaged:1"))); }
        return hits;
    }

    private static boolean add(List<String> why, String code, int n, int min) {
        if (n < min) { return false; }
        why.add(code + ":" + n);
        return true;
    }

    /** an address, or a domain with everything below it */
    static boolean fits(String address, String pattern) {
        if (pattern.equals("*") || pattern.equals(address)) { return true; }
        int at = address.lastIndexOf('@');
        String domain = address.substring(at + 1);
        return pattern.indexOf('@') < 0 && (domain.equals(pattern) || domain.endsWith("." + pattern));
    }

    static Settings.Action strictest(List<Hit> hits) {
        Settings.Action a = Settings.Action.RECORD;
        for (Hit h : hits) { a = h.rule().action().compareTo(a) > 0 ? h.rule().action() : a; }
        return a;
    }
}
