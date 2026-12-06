package io.github.jasoncheng7115.zbrai;

import java.net.IDN;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Checks that every link, address, host name and IP address the model writes really appears in the evidence it
 * was given. Anything else is a fabrication (or an address the model "remembers"), and a made-up address in
 * a security answer is dangerous: the sentence that carries it is removed and the user is told how many were.
 */
final class Grounding {

    private static final Pattern URL = Pattern.compile("(?i)\\b(?:https?|hxxps?)://[^\\s<>\"'()\\[\\]{}，。、；：！？「」]+");
    private static final Pattern IPV4 = Pattern.compile("(?<![\\d.])\\d{1,3}(?:\\.\\d{1,3}){3}(?![\\d.])");
    /** Phone and account numbers: 8 or more digits with the usual separators (dates and IPs are excluded). */
    static final Pattern PHONE = Pattern.compile("(?<![\\w.+/-])\\+?\\(?\\d[\\d \\-()]{6,22}\\d(?![\\w.]*\\d)");
    private static final Pattern DATE_LIKE = Pattern.compile("^\\d{4}[-/]\\d{1,2}[-/]\\d{1,2}$|^\\d{1,2}[-/]\\d{1,2}[-/]\\d{4}$");
    private static final Pattern SENTENCE = Pattern.compile("(?<=[。！？!?])|(?<=\\.)\\s+");

    private final String hay;
    private final java.util.Set<String> numbers = new java.util.HashSet<>();   // digits of every number in the evidence

    Grounding(JSONObject evidence) {
        StringBuilder b = new StringBuilder();
        collect(evidence, b);
        hay = norm(b.toString());
        Matcher m = PHONE.matcher(hay);
        while (m.find()) {
            numbers.add(m.group().replaceAll("\\D", ""));
        }
        Matcher d = Pattern.compile("\\d{6,}").matcher(hay);
        while (d.find()) {
            numbers.add(d.group());
        }
    }

    /** Phone or account numbers in text (8+ digits), not dates. */
    static List<String> numbersIn(String text) {
        List<String> out = new ArrayList<>();
        Matcher m = PHONE.matcher(text);
        while (m.find()) {
            String g = m.group().trim();
            String digits = g.replaceAll("\\D", "");
            if (digits.length() >= 8 && !DATE_LIKE.matcher(g).matches()) {
                out.add(g);
            }
        }
        return out;
    }

    private boolean numberFound(String n) {
        return numbers.contains(n.replaceAll("\\D", ""));
    }

    private static void collect(Object o, StringBuilder b) {
        if (o instanceof JSONObject) {
            JSONObject j = (JSONObject) o;
            for (Iterator<?> it = j.keys(); it.hasNext();) {
                collect(j.opt((String) it.next()), b);
            }
        } else if (o instanceof JSONArray) {
            JSONArray a = (JSONArray) o;
            for (int i = 0; i < a.length(); i++) {
                collect(a.opt(i), b);
            }
        } else if (o instanceof String) {
            b.append((String) o).append('\n');
        }
    }

    private static String norm(String s) {
        return Normalizer.normalize(s, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
    }

    /** Links, addresses, host names and IPs in text that are not in the evidence. */
    List<String> ungrounded(String text) {
        List<String> bad = new ArrayList<>();
        String t = norm(text);
        Matcher u = URL.matcher(t);
        StringBuffer rest = new StringBuffer();
        while (u.find()) {
            String url = trim(u.group()).replaceFirst("^hxxp", "http");
            if (!found(url) && !found(url.replaceFirst("^https?://", ""))) {
                bad.add(url);
            }
            u.appendReplacement(rest, " ");
        }
        u.appendTail(rest);
        String r = rest.toString();
        Matcher e = Rules.EMAIL_IN_TEXT.matcher(r);
        StringBuffer rest2 = new StringBuffer();
        while (e.find()) {
            if (!found(e.group())) {
                bad.add(e.group());
            }
            e.appendReplacement(rest2, " ");
        }
        e.appendTail(rest2);
        r = rest2.toString();
        Matcher d = Rules.DOMAIN_IN_TEXT.matcher(r);
        while (d.find()) {
            String h = trim(d.group(1));
            if (Rules.isDomain(h) && !found(h) && !found(idn(h, true)) && !found(idn(h, false))) {
                bad.add(h);
            }
        }
        Matcher ip = IPV4.matcher(r);
        StringBuffer rest3 = new StringBuffer();
        while (ip.find()) {
            if (!found(ip.group())) {
                bad.add(ip.group());
            }
            ip.appendReplacement(rest3, " ");
        }
        ip.appendTail(rest3);
        for (String n : numbersIn(rest3.toString())) {   // phone and account numbers must be in the mail too
            if (!numberFound(n)) {
                bad.add(n);
            }
        }
        return bad;
    }

    /** First problem, for the one re-ask; null when everything is grounded. */
    String firstProblem(JSONObject answer) {
        List<String> bad = new ArrayList<>();
        JSONArray r = answer.optJSONArray("reasons");
        for (int i = 0; r != null && i < r.length(); i++) {
            bad.addAll(ungrounded(r.optString(i, "")));
        }
        bad.addAll(ungrounded(answer.optString("advice", "")));
        return bad.isEmpty() ? null : bad.get(0);
    }

    /** text without the sentences that carry an ungrounded item; removed[0] counts them. */
    String dropUngrounded(String text, int[] removed) {
        if (ungrounded(text).isEmpty()) {
            return text;
        }
        StringBuilder b = new StringBuilder();
        for (String s : SENTENCE.split(text)) {
            if (ungrounded(s).isEmpty()) {
                b.append(s).append(s.matches(".*[。！？]$") ? "" : " ");
            } else {
                removed[0]++;
            }
        }
        return b.toString().trim();
    }

    /**
     * The advice tells the user what to do: it must not point anywhere, even to a link, address or number that is in
     * the mail (an injected "verify at ..." or "call ..." would otherwise reach the user as the AI's advice).
     * Sentences with a link, an e-mail address or a phone / account number are removed; removed[0] counts them.
     */
    static String dropContacts(String text, int[] removed) {
        if (!hasContact(text)) {
            return text;
        }
        StringBuilder b = new StringBuilder();
        for (String s : SENTENCE.split(text)) {
            if (hasContact(s)) {
                removed[0]++;
            } else {
                b.append(s).append(s.matches(".*[。！？]$") ? "" : " ");
            }
        }
        return b.toString().trim();
    }

    static boolean hasContact(String s) {
        String t = norm(s);
        return URL.matcher(t).find() || Rules.EMAIL_IN_TEXT.matcher(t).find() || !numbersIn(IPV4.matcher(t).replaceAll(" ")).isEmpty();
    }

    static final String MASK = "[\u2026]";

    /**
     * For the live preview of an unfinished answer: every link, address, host name or IP that is not in the
     * evidence is replaced by [...]; everything else is kept as written. The final answer is checked by
     * {@link #ungrounded}/{@link #dropUngrounded} as usual.
     */
    String mask(String text) {
        String t = text;
        t = replace(URL.matcher(t), 0, m -> {
            String url = trim(norm(m)).replaceFirst("^hxxp", "http");
            return found(url) || found(url.replaceFirst("^https?://", ""));
        }, t);
        t = replace(Rules.EMAIL_IN_TEXT.matcher(t), 0, m -> found(norm(m)), t);
        t = replace(Rules.DOMAIN_IN_TEXT.matcher(t), 1, m -> {
            String h = trim(norm(m));
            return h.contains("\u2026") || !Rules.isDomain(h) || found(h) || found(idn(h, true)) || found(idn(h, false));
        }, t);
        t = replace(IPV4.matcher(t), 0, m -> found(m), t);
        t = replace(PHONE.matcher(t), 0, m -> m.replaceAll("\\D", "").length() < 8 || DATE_LIKE.matcher(m.trim()).matches() || numberFound(m), t);
        return t;
    }

    private interface Keep {
        boolean keep(String match);
    }

    private static String replace(Matcher m, int group, Keep keep, String text) {
        StringBuilder b = new StringBuilder();
        int last = 0;
        while (m.find()) {
            String g = m.group(group);
            if (g == null || keep.keep(g)) {
                continue;
            }
            b.append(text, last, m.start(group)).append(MASK);
            last = m.end(group);
        }
        return b.append(text, last, text.length()).toString();
    }

    /**
     * s appears in the evidence as a whole name, not as part of a longer one: "paypal.com" is not grounded by
     * "paypal.com.evil.example" or "evil-paypal.com" (a sub-domain such as "login.paypal.com" does ground it).
     */
    private boolean found(String s) {
        if (s.isEmpty()) {
            return false;
        }
        for (int i = hay.indexOf(s); i >= 0; i = hay.indexOf(s, i + 1)) {
            char before = i == 0 ? ' ' : hay.charAt(i - 1);
            int end = i + s.length();
            char after = end >= hay.length() ? ' ' : hay.charAt(end);
            char after2 = end + 1 >= hay.length() ? ' ' : hay.charAt(end + 1);
            boolean leftOk = !(Character.isLetterOrDigit(before) || before == '-' || before == '_');
            boolean rightOk = !(Character.isLetterOrDigit(after) || after == '-' || after == '_' || after == '@'
                || (after == '.' && Character.isLetterOrDigit(after2)));
            if (leftOk && rightOk) {
                return true;
            }
        }
        return false;
    }

    private static String trim(String s) {
        return s.replaceAll("[.,;:!?)\\]}'\"/]+$", "");
    }

    private static String idn(String h, boolean ascii) {
        try {
            return norm(ascii ? IDN.toASCII(h, IDN.ALLOW_UNASSIGNED) : IDN.toUnicode(h, IDN.ALLOW_UNASSIGNED));
        } catch (Exception e) {
            return "";
        }
    }
}
