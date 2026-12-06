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
    private static final Pattern SENTENCE = Pattern.compile("(?<=[。！？!?])|(?<=\\.)\\s+");

    private final String hay;

    Grounding(JSONObject evidence) {
        StringBuilder b = new StringBuilder();
        collect(evidence, b);
        hay = norm(b.toString());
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
        while (ip.find()) {
            if (!found(ip.group())) {
                bad.add(ip.group());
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

    private boolean found(String s) {
        return !s.isEmpty() && hay.contains(s);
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
