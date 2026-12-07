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
    /** Phone numbers with dots: 3 or 4 groups of 2-4 digits ("0912.345.678"), not decimals, versions or dates. */
    /**
     * A run of digits and separators that may hold a phone number with dots or slashes; the groups are read in code
     * ({@link #dottedPhones}), so the pattern has a single possessive repetition (no length limit that could cut a
     * number in two, no backtracking).
     */
    static final Pattern DOTTED_RUN = Pattern.compile("(?<![\\w./])[+(]?\\d[\\d ()./\\t-]*+");
    private static final Pattern SEPARATOR = Pattern.compile("[ \\t]*+[./-]?[ \\t]*+");
    private static final Pattern FIRST_SEPARATOR = Pattern.compile("\\)?[ \\t]*+[./-]?[ \\t]*+");
    private static final Pattern DATE_LIKE = Pattern.compile("^\\d{4}([-/.])\\d{1,2}\\1\\d{1,2}$|^\\d{1,2}([-/.])\\d{1,2}\\2\\d{4}$");
    /** Names with non-ASCII letters (the ASCII ones are found by {@link Rules#DOMAIN_IN_TEXT} / {@link Rules#EMAIL_IN_TEXT}). */
    private static final String UL = "[\\p{L}\\p{N}\\p{M}]";
    // labels of any length (possessive, so no backtracking inside a label): a long run of Chinese or Japanese text
    // written against the name must not push it out of reach; the readings cut it (leftTrims / rightTrims)
    private static final String UHOST = "(?:" + UL + "[\\p{L}\\p{N}\\p{M}-]*+\\.){1,20}" + UL + "[\\p{L}\\p{N}\\p{M}-]*+";
    static final Pattern UEMAIL = Pattern.compile("([\\p{L}\\p{N}\\p{M}._%+\\-]{1,64})@(" + UHOST + ")(?![\\p{L}\\p{N}\\p{M}-])");
    // may start right after a dot: a run of more than 20 labels is read in parts, and the last part has the real end
    static final Pattern UDOMAIN = Pattern.compile("(?<![\\p{L}\\p{N}\\p{M}@-])(" + UHOST + ")(?![\\p{L}\\p{N}\\p{M}-])");
    private static final int MAX_EDGE = 8;
    /** Work for the non-ASCII names of one text (lookups not answered from the memo); past it, a name is not grounded. */
    private static final int DOMAIN_CHECKS = 200, LOOKUPS = 120;
    private static final int MEMO_MAX = 4096;
    /** The same for all the texts of one answer (live preview ticks and final checks together). */
    private static final int TOTAL_DOMAIN_CHECKS = 3000, TOTAL_LOOKUPS = 3000;
    // for comparing only: separators that hide a name or a number from the patterns
    private static final Pattern NARROW_SPACE = Pattern.compile("[\\u2006\\u2008\\u2009\\u200A\\u202F\\u205F]");
    private static final Pattern DIGIT_DASH = Pattern.compile("(?<=[\\d ])[\\p{Pd}\\u2212\\u30FC\\u00B7\\u30FB\\u2027\\u2010](?=[\\d ])");
    private static final Pattern IDEO_DOT = Pattern.compile("(?<=[a-z0-9])[\\u3002\\uFF61](?=[a-z0-9])");
    private static final Pattern DEFANG_DOT = Pattern.compile("\\s?[\\[({]\\s?(?:\\.|dot)\\s?[\\])}]\\s?");
    private static final Pattern DEFANG_AT = Pattern.compile("\\s?[\\[({]\\s?(?:@|at)\\s?[\\])}]\\s?");
    private static final Pattern VARIATION = Pattern.compile("[\\uFE00-\\uFE0F\\u034F\\x{E0100}-\\x{E01EF}]+");
    private static final Pattern MARKS = Pattern.compile("[\\uFE00-\\uFE0F\\u034F\\x{E0100}-\\x{E01EF}]+|(?<=[\\d.\\- ])\\p{Mn}+");
    /** Fullwidth full stop between Chinese / Japanese text is the end of a sentence (Japanese writing), not a dot. */
    /** Top-level domains that are also file extensions: "invoice.zip" in advice is a file, not a place to go. */
    private static final java.util.Set<String> FILE_TLDS = java.util.Set.of("zip", "mov", "one", "app", "sh", "py", "md", "ai", "cab", "ps", "pl", "rs");
    private static final Pattern SENTENCE = Pattern.compile("(?<=[！？!?])|(?<=。)(?![A-Za-z0-9\\uFF10-\\uFF19\\uFF21-\\uFF3A\\uFF41-\\uFF5A])|(?<=\\.)\\s+(?!\\d)");

    private final String hay;
    private final java.util.Map<String, Boolean> foundMemo = new java.util.concurrent.ConcurrentHashMap<>();
    private final java.util.Map<String, Boolean> domainMemo = new java.util.concurrent.ConcurrentHashMap<>();
    private final java.util.Map<String, String> idnMemo = new java.util.concurrent.ConcurrentHashMap<>();
    private final java.util.concurrent.atomic.AtomicInteger totalDomainChecks = new java.util.concurrent.atomic.AtomicInteger(TOTAL_DOMAIN_CHECKS);
    private final java.util.concurrent.atomic.AtomicInteger totalLookups = new java.util.concurrent.atomic.AtomicInteger(TOTAL_LOOKUPS);

    /** Counts the work of one text. */
    private static final class Budget {
        int domainChecks = DOMAIN_CHECKS;
        int lookups = LOOKUPS;
    }
    private final java.util.Set<String> numbers = new java.util.HashSet<>();   // digits of every number in the evidence

    Grounding(JSONObject evidence) {
        StringBuilder b = new StringBuilder();
        collect(evidence, b);
        hay = norm(b.toString());
        Matcher m = PHONE.matcher(hay);
        while (m.find()) {
            numbers.add(m.group().replaceAll("\\D", ""));
        }
        for (int[] p : dottedPhones(hay)) {
            numbers.add(hay.substring(p[0], p[1]).replaceAll("\\D", ""));
        }
        Matcher d = Pattern.compile("\\d{6,}").matcher(hay);
        while (d.find()) {
            numbers.add(d.group());
        }
    }

    /** Phone or account numbers in text (8+ digits), not dates. */
    static List<String> numbersIn(String text) {
        List<String> out = new ArrayList<>();
        for (int[] p : dottedPhones(text)) {
            out.add(text.substring(p[0], p[1]));
        }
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

    /** For comparing: no invisible characters, ASCII digits, NFKC, lower case (the evidence and the answer alike). */
    private static String norm(String s) {
        String t = NARROW_SPACE.matcher(ModelText.plain(withoutMarks(s))).replaceAll("");
        t = fullwidthStops(VARIATION.matcher(t).replaceAll(""));
        t = Normalizer.normalize(t, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
        t = MARKS.matcher(t).replaceAll("");                 // variation selectors; marks on digits
        t = DIGIT_DASH.matcher(t).replaceAll("-");           // 0912–345ー678
        t = IDEO_DOT.matcher(t).replaceAll(".");             // paypal-login。com (a dot in host names)
        t = DEFANG_DOT.matcher(t).replaceAll(".");           // evil[.]com
        return DEFANG_AT.matcher(t).replaceAll("@");         // user[at]evil.com
    }

    /**
     * Without the Markdown marks the web client and the draft render (`code`, **bold**): "evil**.**com" or
     * "0912`345`678" is shown as a plain address or number, so it is checked as one.
     */
    static String withoutMarks(String s) {
        if (s.indexOf('*') < 0 && s.indexOf('`') < 0) {
            return s;
        }
        StringBuilder b = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c != '*' && c != '`') {
                b.append(c);
            }
        }
        return b.toString();
    }

    /**
     * Fullwidth full stop: between Chinese / Japanese text it ends a sentence (Japanese writing), unless what follows
     * starts with a top-level domain ("假網站．公司": browsers read U+FF0E as a dot); anywhere else it is a dot.
     */
    private static String fullwidthStops(String t) {
        int i = t.indexOf('\uFF0E');
        if (i < 0) {
            return t;
        }
        StringBuilder b = new StringBuilder(t);
        for (; i >= 0; i = t.indexOf('\uFF0E', i + 1)) {
            char before = i > 0 ? t.charAt(i - 1) : ' ';
            char after = i + 1 < t.length() ? t.charAt(i + 1) : ' ';
            if (!cjk(before) || !cjk(after)) {
                continue;   // next to anything but Chinese / Japanese / Korean text: a dot (NFKC makes it ".")
            }
            boolean tld = false;
            for (int k = 1; k <= MAX_EDGE && i + k < t.length() && cjk(t.charAt(i + k)); k++) {
                if (Rules.isDomain("a." + t.substring(i + 1, i + 1 + k))) {
                    tld = true;
                    break;
                }
            }
            if (!tld) {
                b.setCharAt(i, '\u3002');
            }
        }
        return b.toString();
    }

    private static boolean alnumAnyWidth(char c) {
        return asciiAlnum(c) || (c >= '\uFF10' && c <= '\uFF19') || (c >= '\uFF21' && c <= '\uFF3A') || (c >= '\uFF41' && c <= '\uFF5A');
    }

    /**
     * Phone numbers with dots or slashes in text, as [start, end): in each {@link #DOTTED_RUN}, the longest run of 2-5
     * digit groups joined by one separator each (spaces with at most one . / -; a closing bracket after a first group
     * in brackets) that {@link #dottedPhone} accepts. A group followed by ":" after a space is a time, not part of it.
     */
    static List<int[]> dottedPhones(String text) {
        List<int[]> out = new ArrayList<>();
        Matcher m = DOTTED_RUN.matcher(text);
        while (m.find()) {
            List<int[]> g = new ArrayList<>();
            for (int i = m.start(); i < m.end();) {
                if (text.charAt(i) >= '0' && text.charAt(i) <= '9') {
                    int st = i;
                    while (i < m.end() && text.charAt(i) >= '0' && text.charAt(i) <= '9') {
                        i++;
                    }
                    g.add(new int[] { st, i });
                } else {
                    i++;
                }
            }
            for (int a = 0; a < g.size(); a++) {
                int alen = g.get(a)[1] - g.get(a)[0];
                if (alen < 2 || alen > 10) {
                    continue;   // a group is 2-10 digits
                }
                boolean bracket = g.get(a)[0] > 0 && text.charAt(g.get(a)[0] - 1) == '(';
                int start = bracket ? g.get(a)[0] - 1 : g.get(a)[0];
                if (start > 0 && text.charAt(start - 1) == '+') {
                    start--;
                }
                char pre = start > 0 ? text.charAt(start - 1) : ' ';
                if (Character.isLetterOrDigit(pre) || pre == '_' || pre == '.' || pre == '/') {
                    continue;   // inside a longer number or name (10.0.19045.3803)
                }
                int best = -1;
                for (int b = a + 1; b < g.size() && b <= a + 4; b++) {
                    int blen = g.get(b)[1] - g.get(b)[0];
                    if (blen < 2 || blen > 10) {
                        break;
                    }
                    String sep = text.substring(g.get(b - 1)[1], g.get(b)[0]);
                    boolean ok = sep.length() > 0 && (b - 1 == a && bracket ? FIRST_SEPARATOR : SEPARATOR).matcher(sep).matches();
                    if (!ok) {
                        break;
                    }
                    int end = g.get(b)[1];
                    boolean spaces = sep.trim().isEmpty() || sep.trim().equals(")");
                    if (spaces && end < text.length() && text.charAt(end) == ':') {
                        break;   // "2026.12.07 14:30": a time follows
                    }
                    if (!continuesWithDigit(text, end) && dottedPhone(text.substring(start, end))) {
                        best = end;
                    }
                }
                if (best > 0) {
                    out.add(new int[] { start, best });
                    while (a + 1 < g.size() && g.get(a + 1)[0] < best) {
                        a++;
                    }
                }
            }
        }
        return out;
    }

    /** x is digits, one dot and 1-2 digits ("123.45"): an amount. */
    private static boolean decimal(String x) {
        int dot = x.indexOf('.');
        if (dot < 1 || x.length() - dot - 1 < 1 || x.length() - dot - 1 > 2) {
            return false;
        }
        for (int i = 0; i < x.length(); i++) {
            char c = x.charAt(i);
            if (i != dot && (c < '0' || c > '9')) {
                return false;
            }
        }
        return true;
    }

    /** After end: letters, digits, '_' or '.' and then a digit (the number goes on: 2024.02.15, 678.90). */
    private static boolean continuesWithDigit(String text, int end) {
        for (int i = end; i < text.length() && i < end + 256; i++) {
            char c = text.charAt(i);
            if (c >= '0' && c <= '9') {
                return true;
            }
            if (!(Character.isLetterOrDigit(c) || c == '_' || c == '.')) {
                return false;
            }
        }
        return false;
    }

    /** A dotted phone match that is a phone number: 8+ digits, a dot or slash in it, not a date, a decimal or a time range (09.30-17.30). */
    private static boolean dottedPhone(String g) {
        if ((g.indexOf('.') < 0 && g.indexOf('/') < 0) || g.replaceAll("\\D", "").length() < 8 || DATE_LIKE.matcher(g.trim()).matches()) {
            return false;
        }
        String[] groups = g.replaceAll("[^\\d]+", " ").trim().split(" ");
        for (String x : groups) {
            if (x.length() < 2 || x.length() > 10) {
                return false;
            }
        }
        if (groups.length == 2 && (groups[1].length() <= 2 || g.indexOf('.') < 0)) {
            return false;   // a decimal (1234567.89) or a ratio (1234/5678)
        }
        String[] parts = g.trim().split("[ \\t]+");
        if (parts.length > 1) {
            boolean amounts = true;
            for (String x : parts) {
                amounts &= decimal(x);
            }
            if (amounts) {
                return false;   // amounts side by side: 123.45 678.90
            }
        }
        boolean small = true;
        for (String x : groups) {
            small &= x.length() <= 2;
        }
        return !small || groups.length >= 5;
    }

    /** Chinese, Japanese and Korean letters: written right next to a name without a space, they are not part of it. */
    private static boolean cjk(int c) {
        Character.UnicodeScript sc = Character.UnicodeScript.of(c);
        return sc == Character.UnicodeScript.HAN || sc == Character.UnicodeScript.HIRAGANA || sc == Character.UnicodeScript.KATAKANA
            || sc == Character.UnicodeScript.HANGUL || sc == Character.UnicodeScript.BOPOMOFO;
    }

    /** c continues a name (letters and digits of other scripts do; Chinese, Japanese and Korean ones do not). */
    private static boolean joins(char c) {
        return asciiAlnum(c) || c == '-' || c == '_' || (c >= 128 && Character.isLetterOrDigit(c) && !cjk(c));
    }

    private boolean isDomain(String h, Budget b) {
        Boolean v = domainMemo.get(h);
        if (v == null) {
            if (b.domainChecks-- <= 0 || totalDomainChecks.decrementAndGet() < 0) {
                return true;   // out of work: treat it as a name, so that it must be grounded
            }
            v = Rules.isDomain(h);
            if (domainMemo.size() < MEMO_MAX && h.length() <= 256) {
                domainMemo.put(h, v);
            }
        }
        return v;
    }

    private String idnMemo(String h, boolean ascii) {
        String k = (ascii ? "a" : "u") + h;
        String v = idnMemo.get(k);
        if (v == null) {
            v = idn(h, ascii);
            if (idnMemo.size() < MEMO_MAX) {
                idnMemo.put(k, v);
            }
        }
        return v;
    }

    /** found(), remembered; false when the work for this text is used up. */
    private boolean foundMemo(String s, Budget b) {
        Boolean v = foundMemo.get(s);
        if (v == null) {
            if (b.lookups-- <= 0 || totalLookups.decrementAndGet() < 0) {
                return false;
            }
            v = found(s);
            if (foundMemo.size() < MEMO_MAX && s.length() <= 256) {
                foundMemo.put(s, v);
            }
        }
        return v;
    }

    private static boolean ascii(String s) {
        for (int i = 0; i < s.length(); i++) {
            if (s.charAt(i) >= 128) {
                return false;
            }
        }
        return true;
    }

    private static final String GROUNDED = "";

    /**
     * A name with non-ASCII letters (local is the part before '@' of an address, or null for a host name). Chinese,
     * Japanese or Korean text written right next to it joins the match ("請到例子.公司看"), so the name may begin
     * anywhere in those letters at the start and end anywhere in those at the end. Grounded when one such reading
     * is in the evidence.
     * @return null when it was not judged here (all ASCII, or no reading is a domain under a public suffix: the
     *         ASCII patterns still check the text); {@link #GROUNDED}; or the name that is not grounded
     */
    private String unicodeProblem(String local, String host, Budget b) {
        if (ascii(host) && (local == null || ascii(local))) {
            return null;
        }
        List<String> hosts = null;
        for (String h : rightTrims(host)) {
            List<String> lt = leftTrims(h);
            if (isDomain(h, b) || (lt.size() > 1 && isDomain(lt.get(lt.size() - 1), b))) {
                hosts = lt;
                break;
            }
        }
        if (hosts == null) {
            return null;
        }
        List<String> locals = new ArrayList<>();
        if (local == null) {
            locals.add(null);
        } else {
            locals.addAll(leftTrims(local));
        }
        for (String h : hosts) {
            java.util.Set<String> forms = new java.util.LinkedHashSet<>();
            forms.add(h);
            forms.add(idnMemo(h, true));
            forms.add(idnMemo(h, false));
            forms.remove("");
            for (String l : locals) {
                for (String f : forms) {
                    if (foundMemo(l == null ? f : l + "@" + f, b)) {
                        return GROUNDED;
                    }
                }
            }
        }
        String shown = hosts.size() > 1 ? hosts.get(1) : hosts.get(0);   // at most MAX_EDGE letters before the name
        if (shown.length() > 200) {
            shown = shown.substring(0, 200);
        }
        return local == null ? shown : (local.length() > 64 ? local.substring(local.length() - 64) : local) + "@" + shown;
    }

    /** Labels of a host name. */
    private static int labels(String h) {
        int n = 1;
        for (int i = 0; i < h.length(); i++) {
            if (h.charAt(i) == '.') {
                n++;
            }
        }
        return n;
    }

    /** The shortest ending of h (2..6 labels) that is a domain under a public suffix ("scam.com.tw"), or null. */
    private static String registrable(String h) {
        int n = labels(h);
        for (int k = 2; k <= Math.min(6, n); k++) {
            String c = trim(lastLabels(h, k));
            if (Rules.isDomain(c)) {
                return c;
            }
        }
        return null;
    }

    /** The last k labels of h. */
    private static String lastLabels(String h, int k) {
        int i = h.length();
        for (int n = 0; n < k && i > 0; n++) {
            i = h.lastIndexOf('.', i - 1);
            if (i < 0) {
                return h;
            }
        }
        return h.substring(i + 1);
    }

    /**
     * A host name match (any letters): non-ASCII names as {@link #unicodeProblem}; a part of a run of more than 20
     * labels (continued: it starts right after a dot), which the ASCII pattern does not reach the end of
     * ("x1.x1.....evil.com"), by its last labels.
     * @return the name that is not grounded, or null
     */
    private String hostProblem(String host, boolean continued, Budget b) {
        if (continued || labels(host) > 20) {
            String reg = null;
            String h = host;
            for (String rt : rightTrims(host)) {   // CJK text written right after the end ("scam.com登入")
                reg = registrable(rt);
                if (reg != null) {
                    h = rt;
                    break;
                }
            }
            if (reg == null) {
                return null;
            }
            String more = lastLabels(h, labels(reg) + 1);
            if (!ascii(more)) {
                String p = unicodeProblem(null, more, b);
                return p == null || p.isEmpty() ? null : p;
            }
            if (!foundMemo(trim(more), b) && !foundMemo(reg, b)) {
                return reg;
            }
            return null;
        }
        String p = unicodeProblem(null, host, b);
        return p == null || p.isEmpty() ? null : p;
    }

    /** True when some reading of a non-ASCII host is a domain under a public suffix (no evidence needed). */
    private static boolean unicodeHost(String host) {
        if (ascii(host)) {
            return false;
        }
        for (String h : rightTrims(host)) {
            List<String> lt = leftTrims(h);
            if (Rules.isDomain(h) || (lt.size() > 1 && Rules.isDomain(lt.get(lt.size() - 1)))) {
                return true;
            }
        }
        return false;
    }

    /**
     * Readings of s that start later in the Chinese, Japanese or Korean letters at its start: s itself, then the
     * readings that keep the last 1..{@value #MAX_EDGE} of those letters of the first label (longest first).
     */
    private static List<String> leftTrims(String s) {
        List<String> out = new ArrayList<>();
        out.add(s);
        int dot = s.indexOf('.');
        int stop = dot < 0 ? s.length() : dot;
        int run = 0;
        while (run < stop && cjk(s.charAt(run))) {
            run++;
        }
        for (int i = Math.max(1, run - MAX_EDGE); i <= run && i < stop; i++) {
            out.add(s.substring(i));
        }
        return out;
    }

    /**
     * Readings of s that end earlier in the Chinese, Japanese or Korean letters at its end: s itself, then the
     * readings whose last label is the first {@value #MAX_EDGE}..1 characters of it (a top-level domain is short;
     * however much text follows it, the name is found).
     */
    private static List<String> rightTrims(String s) {
        List<String> out = new ArrayList<>();
        out.add(s);
        int dot = s.lastIndexOf('.');
        int tail = s.length();
        while (tail > dot + 1 && cjk(s.charAt(tail - 1))) {
            tail--;
        }
        for (int e = Math.min(s.length() - 1, dot + 1 + MAX_EDGE); e >= Math.max(tail, dot + 2); e--) {
            out.add(s.substring(0, e));
        }
        return out;
    }

    /** Links, addresses, host names and IPs in text that are not in the evidence. */
    List<String> ungrounded(String text) {
        List<String> bad = new ArrayList<>();
        Budget budget = new Budget();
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
        // non-ASCII addresses and host names; the text stays for the ASCII checks below (an IP, a number or an
        // ASCII host inside such an address is checked as well)
        Matcher ue = UEMAIL.matcher(r.indexOf('@') >= 0 ? r : "");
        while (ue.find()) {
            String p = unicodeProblem(ue.group(1), ue.group(2), budget);
            if (p != null && !p.isEmpty()) {
                bad.add(p);
            }
        }
        Matcher ud = UDOMAIN.matcher(r.indexOf('.') >= 0 ? r : "");
        while (ud.find()) {
            boolean cont = ud.start(1) > 0 && r.charAt(ud.start(1) - 1) == '.';
            String p = hostProblem(ud.group(1), cont, budget);
            if (p != null) {
                bad.add(p);
            }
        }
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
        int before = removed[0];
        for (String s : SENTENCE.split(text)) {
            if (ungrounded(s).isEmpty()) {
                b.append(s).append(s.matches(".*[。！？]$") ? "" : " ");
            } else {
                removed[0]++;
            }
        }
        String out = b.toString().trim();
        if (removed[0] == before || !ungrounded(out).isEmpty()) {   // split inside it: what is left still has it
            removed[0]++;
            return "";
        }
        return out;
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
        int before = removed[0];
        for (String s : SENTENCE.split(text)) {
            if (hasContact(s)) {
                removed[0]++;
            } else {
                b.append(s).append(s.matches(".*[。！？]$") ? "" : " ");
            }
        }
        String out = b.toString().trim();
        if (removed[0] == before || hasContact(out)) {   // split inside the contact: what is left still has it
            removed[0]++;
            return "";
        }
        return out;
    }

    static boolean hasContact(String s) {
        String t = norm(s);
        if (URL.matcher(t).find() || Rules.EMAIL_IN_TEXT.matcher(t).find() || UEMAIL.matcher(t).find() || IPV4.matcher(t).find()
            || !numbersIn(IPV4.matcher(t).replaceAll(" ")).isEmpty()) {
            return true;
        }
        Matcher d = Rules.DOMAIN_IN_TEXT.matcher(t);
        while (d.find()) {
            String h = trim(d.group(1));
            if (Rules.isDomain(h) && !FILE_TLDS.contains(h.substring(h.lastIndexOf('.') + 1))) {
                return true;
            }
        }
        Matcher ud = UDOMAIN.matcher(t);
        while (ud.find()) {
            String h = ud.group(1);
            boolean cont = ud.start(1) > 0 && t.charAt(ud.start(1) - 1) == '.';
            if (unicodeHost(h) || ((cont || labels(h) > 20) && (registrable(h) != null || unicodeHost(lastLabels(h, 3))))) {
                return true;
            }
        }
        return false;
    }

    static final String MASK = "[\u2026]";

    /**
     * For the live preview of an unfinished answer: every link, address, host name or IP that is not in the
     * evidence is replaced by [...]; everything else is kept as written. The final answer is checked by
     * {@link #ungrounded}/{@link #dropUngrounded} as usual.
     */
    String mask(String text) {
        Budget budget = new Budget();
        String t = withoutMarks(text);   // the preview is shown without the marks, so what it would render is masked
        t = replace(URL.matcher(t), 0, m -> {
            String url = trim(norm(m)).replaceFirst("^hxxp", "http");
            return found(url) || found(url.replaceFirst("^https?://", ""));
        }, t);
        t = replace(Rules.EMAIL_IN_TEXT.matcher(t), 0, m -> found(norm(m)), t);
        t = replace(UEMAIL.matcher(t), 0, m -> {
            int at = m.lastIndexOf('@');
            String p = unicodeProblem(norm(m.substring(0, at)), norm(m.substring(at + 1)), budget);
            return p == null || p.isEmpty();
        }, t);
        final Matcher um = UDOMAIN.matcher(t);
        final String tu = t;
        t = replace(um, 1, m -> {
            if (m.contains("\u2026")) {
                return true;
            }
            boolean cont = um.start(1) > 0 && tu.charAt(um.start(1) - 1) == '.';
            return hostProblem(norm(m), cont, budget) == null;
        }, t);
        t = replace(Rules.DOMAIN_IN_TEXT.matcher(t), 1, m -> {
            String h = trim(norm(m));
            return h.contains("\u2026") || !Rules.isDomain(h) || found(h) || found(idn(h, true)) || found(idn(h, false));
        }, t);
        t = replace(IPV4.matcher(t), 0, m -> found(m), t);
        t = replace(PHONE.matcher(t), 0, m -> m.replaceAll("\\D", "").length() < 8 || DATE_LIKE.matcher(m.trim()).matches() || numberFound(m), t);
        StringBuilder mb = new StringBuilder();
        int last = 0;
        for (int[] p : dottedPhones(t)) {
            if (!numberFound(t.substring(p[0], p[1]))) {
                mb.append(t, last, p[0]).append(MASK);
                last = p[1];
            }
        }
        t = mb.append(t, last, t.length()).toString();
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
            // Chinese, Japanese or Korean text may be written right next to a name; other letters and digits join it
            boolean leftOk = !joins(before);
            boolean rightOk = !(joins(after) || after == '@' || (after == '.' && Character.isLetterOrDigit(after2)));
            if (leftOk && rightOk) {
                return true;
            }
        }
        return false;
    }

    private static boolean asciiAlnum(char c) {
        return c < 128 && Character.isLetterOrDigit(c);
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
