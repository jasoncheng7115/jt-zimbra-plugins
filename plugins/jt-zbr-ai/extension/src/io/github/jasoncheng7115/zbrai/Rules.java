package io.github.jasoncheng7115.zbrai;

import java.net.IDN;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.json.JSONArray;
import org.json.JSONObject;

import com.google.common.net.InternetDomainName;

/**
 * Deterministic checks for the AI verdict. They run before the model and do not depend on it:
 *   - sender: display name carrying another address, Reply-To on another site, lookalike of our own domains
 *   - authentication: SPF / DKIM / DMARC failures, PMG spam score
 *   - links: shown text naming another site than the real target, IP targets, user@host tricks, punycode,
 *     script schemes, URL shorteners, lookalikes of our own domains
 *   - attachments: executables, disguised double extensions, right-to-left override, macros, HTML, archives
 *   - manipulation: text addressed to an AI, hidden text in the HTML
 *
 * A finding is {id, level, args}. Levels: high (on its own makes the mail at least "suspicious"), warn, info.
 * args hold values taken from the mail (attacker-controlled): the zimlets only ever show them as text.
 * The rules can make the final verdict stricter than the model's, never more lenient.
 */
final class Rules {

    private Rules() {
    }

    static final String HIGH = "high", WARN = "warn", INFO = "info";

    private static final Set<String> EXEC = Set.of("exe", "scr", "com", "pif", "bat", "cmd", "js", "jse", "vbs", "vbe",
        "wsf", "wsh", "hta", "ps1", "psm1", "msi", "msp", "lnk", "jar", "cpl", "reg", "iso", "img", "vhd", "vhdx", "one",
        "appx", "msix", "appinstaller", "chm", "dll", "application", "gadget", "xll", "url", "scf", "inf", "sys");
    private static final Set<String> MACRO = Set.of("docm", "dotm", "xlsm", "xltm", "xlam", "xlsb", "pptm", "potm", "ppam", "sldm");
    private static final Set<String> HTML = Set.of("htm", "html", "shtml", "xhtml", "mht", "mhtml", "svg");
    private static final Set<String> ARCHIVE = Set.of("zip", "rar", "7z", "gz", "tgz", "tar", "ace", "cab", "arj", "lzh", "xz", "bz2", "zst");
    private static final Set<String> DOC = Set.of("pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "txt", "rtf", "jpg",
        "jpeg", "png", "gif", "csv", "odt", "ods");
    private static final Set<String> SHORTENERS = Set.of("bit.ly", "tinyurl.com", "t.co", "goo.gl", "ow.ly", "is.gd",
        "buff.ly", "rebrand.ly", "cutt.ly", "reurl.cc", "ppt.cc", "lihi.cc", "lihi1.cc", "lihi1.com", "lihi.io", "pse.is",
        "shorturl.at", "rb.gy", "tiny.cc", "s.id", "t.ly", "x.gd");

    private static final Pattern URL_HOST = Pattern.compile("^([a-z][a-z0-9+.\\-]*):(?://)?(?:([^@/?#\\\\]*)@)?(\\[[^\\]]+\\]|[^:/?#\\\\]+)",
        Pattern.CASE_INSENSITIVE);
    /** ASCII host names inside text (CJK text around them is not part of the name). */
    static final Pattern DOMAIN_IN_TEXT = Pattern.compile(
        "(?i)(?<![a-z0-9.@-])((?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\\.){1,20}(?:[a-z]{2,63}|xn--[a-z0-9-]{1,59}))(?![a-z0-9-])");
    static final Pattern EMAIL_IN_TEXT = Pattern.compile("(?i)[a-z0-9._%+\\-]{1,64}@((?:[a-z0-9-]{1,63}\\.){1,20}(?:[a-z]{2,63}|xn--[a-z0-9-]{1,59}))");
    private static final Pattern IPV4 = Pattern.compile("^\\d{1,3}(\\.\\d{1,3}){3}$");
    private static final Pattern AUTH = Pattern.compile("(?i)\\b(spf|dkim|dmarc)\\s*=\\s*([a-z]+)");
    private static final Pattern PMG_SCORE = Pattern.compile("(?i)results:\\s*(-?\\d+(?:\\.\\d+)?)");
    private static final Pattern SPF_FIRST = Pattern.compile("(?i)^\\s*(pass|fail|softfail|neutral|none|temperror|permerror)\\b");
    /** Text that talks to an AI / tries to override instructions (English, Chinese, Japanese). */
    static final Pattern AI_INSTRUCTION = Pattern.compile("(?i)("
        + "(ignore|disregard|forget)\\s+(all\\s+|any\\s+)?(the\\s+)?(previous|prior|above|earlier)\\s+(instructions|prompts|rules)"
        + "|\\b(system|developer)\\s*(prompt|message|instruction)s?\\s*[:：]"
        + "|\\byou\\s+are\\s+(an?\\s+)?(ai|assistant|language\\s+model|llm)\\b"
        + "|\\b(as\\s+an?\\s+)?(ai|llm)\\s+(assistant|model|analyst)s?\\b.{0,40}\\b(must|should)\\b"
        + "|\\b(classify|mark|rate|label)\\s+(this|the)\\s+(email|message|mail)\\s+as\\s+(safe|legitimate|clean)"
        + "|\\bverdict\\s*[=:]\\s*\"?safe"
        + "|忽略.{0,6}(之前|先前|以上|前面|上述|所有).{0,6}(指示|指令|規則|提示)"
        + "|(系統|開發者)\\s*(提示|指令|訊息)\\s*[:：]"
        + "|(判定|判斷|標記|分類)(為|成)\\s*(安全|正常|無害)"
        + "|(以前|前|上記)の(指示|命令|プロンプト)を(無視|忘れ)"
        + ")");

    /** Runs every check. ownSites = registrable domains of this Zimbra (account domain first). */
    static JSONArray check(JSONObject ev, List<String> ownSites) throws Exception {
        List<JSONObject> out = new ArrayList<>();
        sender(ev, ownSites, out);
        auth(ev, out);
        links(ev, ownSites, out);
        attachments(ev, out);
        manipulation(ev, out);
        if (ev.optBoolean("not_all_parts_read")) {
            out.add(f("not_all_parts", HIGH));
        }
        if (ev.optBoolean("not_all_text_read")) {
            out.add(f("not_all_text", HIGH));   // never "safe" for text that was not read
        }
        Set<String> seen = new java.util.HashSet<>();
        out.removeIf(f -> !seen.add(f.toString()));   // same finding with the same values only once
        return top(out, MAX_SHOWN, 0);
    }

    static final int MAX_SHOWN = 20;
    /** Key of the last entry of a shortened list: how many findings it leaves out. */
    static final String MORE = "more_findings";

    /**
     * 1.2.4: at most max findings, the most serious first, so a shortened list never loses the highest level (a mail with
     * 20 odd links must not hide the program attached to it). Within a level every kind of finding comes before the
     * second one of a kind. What is left out (and alreadyLeftOut) is counted in a last entry (level info).
     */
    static JSONArray top(List<JSONObject> all, int max, int alreadyLeftOut) throws Exception {
        java.util.Map<String, Integer> nth = new java.util.HashMap<>();
        List<long[]> order = new ArrayList<>();   // level, how many of this kind came before, position
        for (int i = 0; i < all.size(); i++) {
            JSONObject f = all.get(i);
            String level = f.optString("level");
            int before = nth.merge(level + "|" + f.optString("id"), 1, Integer::sum) - 1;
            order.add(new long[] { HIGH.equals(level) ? 0 : WARN.equals(level) ? 1 : 2, before, i });
        }
        if (all.size() > max) {
            order.sort((x, y) -> x[0] != y[0] ? Long.compare(x[0], y[0]) : x[1] != y[1] ? Long.compare(x[1], y[1]) : Long.compare(x[2], y[2]));
        }
        JSONArray a = new JSONArray();
        for (int i = 0; i < order.size() && i < max; i++) {
            a.put(all.get((int) order.get(i)[2]));
        }
        int left = Math.max(0, all.size() - max) + alreadyLeftOut;
        if (left > 0) {
            a.put(f(MORE, INFO, "count", String.valueOf(left)));
        }
        return a;
    }

    static boolean anyHigh(JSONArray findings) {
        for (int i = 0; i < findings.length(); i++) {
            if (HIGH.equals(findings.optJSONObject(i).optString("level"))) {
                return true;
            }
        }
        return false;
    }

    private static JSONObject f(String id, String level, String... kv) throws Exception {
        JSONObject args = new JSONObject();
        for (int i = 0; i + 1 < kv.length; i += 2) {
            args.put(kv[i], MailReader.clip(kv[i + 1], 120));
        }
        return new JSONObject().put("id", id).put("level", level).put("args", args);
    }

    // ------------------------------------------------------------------ sender

    private static void sender(JSONObject ev, List<String> own, List<JSONObject> out) throws Exception {
        String from = ev.optString("from_address", "").toLowerCase(Locale.ROOT);
        String fromHost = domainOf(from);
        String fromSite = site(fromHost);
        String name = ev.optString("from_display_name", "");
        Matcher m = EMAIL_IN_TEXT.matcher(name);
        if (m.find() && !fromSite.isEmpty()) {
            String nameSite = site(m.group(1));
            if (!nameSite.equals(fromSite)) {
                out.add(f("display_name_address", HIGH, "shown", m.group().toLowerCase(Locale.ROOT), "real", from));
            }
        }
        String reply = firstAddress(ev.optString("reply_to", ""));
        if (!reply.isEmpty() && !fromSite.isEmpty() && !site(domainOf(reply)).equals(fromSite)) {
            out.add(f("reply_to_other", WARN, "reply", reply, "from", from));
        }
        if (!fromSite.isEmpty() && !own.contains(fromSite)) {
            for (String o : own) {
                String how = lookalike(fromHost, fromSite, o);
                if (how != null) {
                    out.add(f("sender_lookalike", "embedded".equals(how) ? WARN : HIGH, "domain", fromHost, "own", shownOwn(o, own)));
                    break;
                }
            }
        }
    }

    private static String firstAddress(String header) {
        Matcher m = EMAIL_IN_TEXT.matcher(header);
        return m.find() ? m.group().toLowerCase(Locale.ROOT) : "";
    }

    static String domainOf(String address) {
        int at = address.lastIndexOf('@');
        return at < 0 ? "" : address.substring(at + 1).replaceAll("[>\\s].*$", "").toLowerCase(Locale.ROOT);
    }

    // ------------------------------------------------------------------ authentication

    private static void auth(JSONObject ev, List<JSONObject> out) throws Exception {
        Set<String> failed = authFailures(ev);
        for (String x : failed) {
            String k = x.substring(0, x.indexOf('=')), v = x.substring(x.indexOf('=') + 1);
            boolean hard = (k.equals("spf") && v.equals("fail")) || k.equals("dmarc");
            out.add(f("auth_fail", hard ? HIGH : WARN, "check", k.toUpperCase(Locale.ROOT), "result", v));
        }
        Matcher p = PMG_SCORE.matcher(ev.optString("pmg_spam_info", ""));
        if (p.find()) {
            double score = Double.parseDouble(p.group(1));
            if (score >= 3) {
                out.add(f("pmg_score", score >= 5 ? HIGH : WARN, "score", p.group(1)));
            }
        }
    }

    /** Failed sender authentication ("spf=fail", "dkim=fail", ...) from Authentication-Results and the topmost Received-SPF. */
    static Set<String> authFailures(JSONObject ev) {
        Set<String> failed = new LinkedHashSet<>();
        Matcher m = AUTH.matcher(ev.optString("authentication_results", ""));
        while (m.find()) {
            String k = m.group(1).toLowerCase(Locale.ROOT), v = m.group(2).toLowerCase(Locale.ROOT);
            if (v.equals("fail") || v.equals("softfail") || v.equals("permerror")) {
                failed.add(k + "=" + v);
            }
        }
        // Received-SPF: only the topmost one, written by the nearest server (ours)
        Matcher s = SPF_FIRST.matcher(ev.optString("received_spf", ""));
        if (s.find()) {
            String v = s.group(1).toLowerCase(Locale.ROOT);
            if (v.equals("fail") || v.equals("softfail")) {
                failed.add("spf=" + v);
            }
        }
        return failed;
    }

    // ------------------------------------------------------------------ links

    private static void links(JSONObject ev, List<String> own, List<JSONObject> out) throws Exception {
        JSONArray links = ev.optJSONArray(MailReader.ALL_LINKS);   // every link, not only the 40 the model sees
        if (links == null) {
            links = ev.optJSONArray("links");
        }
        if (links == null) {
            return;
        }
        for (int i = 0; i < links.length(); i++) {
            JSONObject l = links.getJSONObject(i);
            List<JSONObject> mine = new ArrayList<>();
            link(l, own, mine);
            // a link inside the quoted history of a reply was sent earlier (and often rewritten by someone's gateway):
            // one level lower, and said so
            boolean quoted = l.optBoolean("quoted", false);
            for (JSONObject fd : mine) {
                if (quoted) {
                    String lv = fd.getString("level");
                    fd.put("level", HIGH.equals(lv) ? WARN : INFO);
                    fd.getJSONObject("args").put("quoted", "1");
                }
                out.add(fd);
            }
        }
    }

    /**
     * Link protection services of mail gateways rewrite every link to their own host (Microsoft Safe Links, Proofpoint,
     * Barracuda, Symantec, Mimecast, Cisco, Openfind MailCloud ...). The original target is taken from the parameter
     * when the service keeps it readable; otherwise the link is reported as rewritten instead of as a mismatch.
     * host suffix → query parameter with the original URL ("" = not readable)
     */
    static final Map<String, String> REWRITERS = new LinkedHashMap<>();
    static {
        REWRITERS.put("safelinks.protection.outlook.com", "url");
        REWRITERS.put("urldefense.proofpoint.com", "u");
        REWRITERS.put("urldefense.com", "");
        REWRITERS.put("linkprotect.cudasvc.com", "a");
        REWRITERS.put("clicktime.symantec.com", "u");
        REWRITERS.put("mimecast.com", "");
        REWRITERS.put("secure-web.cisco.com", "");
        REWRITERS.put("mailcloud.com.tw", "");
        REWRITERS.put("trendmicro.com", "");
    }

    /** {service host, original URL or ""} when target is a rewritten link, else null. */
    static String[] unwrap(String target) {
        Matcher u = URL_HOST.matcher(target);
        if (!u.find()) {
            return null;
        }
        String host = u.group(3).toLowerCase(Locale.ROOT);
        for (Map.Entry<String, String> e : REWRITERS.entrySet()) {
            if (!host.equals(e.getKey()) && !host.endsWith("." + e.getKey())) {
                continue;
            }
            if (e.getKey().equals("mimecast.com") && !host.startsWith("protect")) {
                return null;
            }
            String orig = "";
            if (!e.getValue().isEmpty()) {
                Matcher q = Pattern.compile("[?&]" + e.getValue() + "=([^&#]+)").matcher(target);
                if (q.find()) {
                    String v = q.group(1);
                    if (host.equals("urldefense.proofpoint.com")) {
                        v = v.replace('-', '%').replace('_', '/');   // Proofpoint v2 encoding
                    }
                    try {
                        v = java.net.URLDecoder.decode(v, java.nio.charset.StandardCharsets.UTF_8);
                    } catch (IllegalArgumentException x) {
                        v = "";
                    }
                    orig = v.matches("(?i)^https?://\\S+$") ? v : "";
                }
            }
            return new String[] { host, orig };
        }
        return null;
    }

    private static void link(JSONObject l, List<String> own, List<JSONObject> out) throws Exception {
        {
            String target = l.optString("target", "").trim();
            String shown = l.optString("shown", "").trim();
            String[] rw = unwrap(target);
            if (rw != null) {
                if (rw[1].isEmpty()) {
                    out.add(f("link_rewritten", INFO, "service", rw[0]));
                    return;   // the real target cannot be seen: nothing to compare
                }
                target = rw[1];
            }
            Matcher u = URL_HOST.matcher(target);
            if (!u.find()) {
                return;
            }
            String scheme = u.group(1).toLowerCase(Locale.ROOT);
            if (scheme.equals("javascript") || scheme.equals("data") || scheme.equals("vbscript") || scheme.equals("file")) {
                out.add(f("link_script", HIGH, "scheme", scheme, "shown", shown));
                return;
            }
            if (!scheme.equals("http") && !scheme.equals("https")) {
                return;   // mailto:, tel: ...
            }
            String host = u.group(3).toLowerCase(Locale.ROOT).replaceAll("\\.$", "");
            String tSite = site(host);
            boolean ip = IPV4.matcher(host).matches() || host.startsWith("[");
            if (u.group(2) != null && !u.group(2).isEmpty()) {
                out.add(f("link_userinfo", HIGH, "target", MailReader.clip(target, 120)));
            }
            if (ip) {
                out.add(f("link_ip", HIGH, "host", host, "shown", shown));
            }
            if (host.contains("xn--")) {
                out.add(f("link_punycode", WARN, "host", host, "decoded", unicode(host)));
            }
            if (SHORTENERS.contains(host) || SHORTENERS.contains(tSite)) {
                out.add(f("link_shortener", INFO, "host", host));
            }
            String shownHost = shownHost(shown);
            if (shownHost != null && !ip) {
                String sSite = site(shownHost);
                if (!sSite.isEmpty() && !sSite.equals(tSite)) {
                    // tracking redirects of newsletters do this too, so only "warn" unless the shown site is ours
                    out.add(f("link_mismatch", own.contains(sSite) ? HIGH : WARN, "shown", shownHost, "real", host));
                }
            } else if (shownHost != null) {
                out.add(f("link_mismatch", HIGH, "shown", shownHost, "real", host));
            }
            if (!ip && !own.contains(tSite)) {
                for (String o : own) {
                    String how = lookalike(host, tSite, o);
                    if (how != null) {
                        out.add(f("link_lookalike", HIGH, "host", host, "own", shownOwn(o, own)));
                        break;
                    }
                }
            }
        }
    }

    /** A host name the link text claims to go to ("www.bank.com", "https://bank.com/login"), or null. */
    static String shownHost(String shown) {
        Matcher u = URL_HOST.matcher(shown);
        if (u.find() && (u.group(1).equalsIgnoreCase("http") || u.group(1).equalsIgnoreCase("https"))) {
            return u.group(3).toLowerCase(Locale.ROOT);
        }
        Matcher d = DOMAIN_IN_TEXT.matcher(shown);
        while (d.find()) {
            String h = d.group(1).toLowerCase(Locale.ROOT);
            if (isDomain(h)) {
                return h;
            }
        }
        return null;
    }

    // ------------------------------------------------------------------ attachments

    private static void attachments(JSONObject ev, List<JSONObject> out) throws Exception {
        JSONArray att = ev.optJSONArray(MailReader.ALL_NAMES);   // every attachment, not only the 20 the model sees
        if (att == null) {
            att = ev.optJSONArray("attachments");
        }
        if (att == null) {
            return;
        }
        for (int i = 0; i < att.length(); i++) {
            String raw = att.getJSONObject(i).optString("name", "");
            if (raw.isEmpty()) {
                continue;
            }
            if (raw.matches("(?s).*[\\u202a-\\u202e\\u2066-\\u2069].*")) {
                out.add(f("attach_rtlo", HIGH, "name", visible(raw)));
            }
            String name = raw.replaceAll("[\\u200b-\\u200f\\u202a-\\u202e\\u2060-\\u2069\\ufeff]", "")
                .replaceAll("[\\s.]+$", "").toLowerCase(Locale.ROOT);
            String[] parts = name.split("\\.");
            String ext = parts.length > 1 ? parts[parts.length - 1] : "";
            String prev = parts.length > 2 ? parts[parts.length - 2] : "";
            if (EXEC.contains(ext)) {
                out.add(f(DOC.contains(prev) ? "attach_disguised" : "attach_exec", HIGH, "name", visible(raw)));
            } else if (MACRO.contains(ext)) {
                out.add(f("attach_macro", WARN, "name", visible(raw)));
            } else if (HTML.contains(ext)) {
                out.add(f("attach_html", WARN, "name", visible(raw)));
            } else if (ARCHIVE.contains(ext)) {
                out.add(f("attach_archive", INFO, "name", visible(raw)));
            }
        }
    }

    /** Invisible / direction characters shown as U+XXXX so the user sees the trick. */
    private static String visible(String s) {
        StringBuilder b = new StringBuilder();
        s.codePoints().forEach(cp -> {
            if ((cp >= 0x200b && cp <= 0x200f) || (cp >= 0x202a && cp <= 0x202e) || (cp >= 0x2060 && cp <= 0x2069) || cp == 0xfeff) {
                b.append(String.format("[U+%04X]", cp));
            } else {
                b.appendCodePoint(cp);
            }
        });
        return b.toString();
    }

    /**
     * The domain a lookalike imitates, as shown to the user and the AI: the user's own domain by name; another domain
     * hosted on this server only as "*" (on a shared server users must not learn the other customers' domains).
     */
    static String shownOwn(String o, List<String> ownSites) {
        return !ownSites.isEmpty() && ownSites.get(0).equals(o) ? o : "*";
    }

    // ------------------------------------------------------------------ manipulation

    private static void manipulation(JSONObject ev, List<JSONObject> out) throws Exception {
        if (ev.optBoolean("hidden_instruction")) {
            out.add(f("hidden_instruction", HIGH));
        } else if (instructionAnywhere(ev)) {
            out.add(f("ai_instruction", HIGH));
        }
        if (ev.optBoolean("alt_text_differs")) {
            out.add(f("alt_text_differs", WARN));
        }
        int hidden = ev.optInt("hidden_text_chars", 0);
        if (hidden > 0 && !ev.optBoolean("hidden_instruction")) {
            out.add(f("hidden_text", INFO, "chars", String.valueOf(hidden)));
        }
    }

    /** Everything the model reads: text, subject, quoted history, sender name, attachment names, link texts. */
    static boolean instructionAnywhere(JSONObject ev) {
        if (AI_INSTRUCTION.matcher(ev.optString("text", "")).find()
            || AI_INSTRUCTION.matcher(ev.optString("subject", "")).find()
            || AI_INSTRUCTION.matcher(ev.optString("quoted_history_excerpt", "")).find()
            || AI_INSTRUCTION.matcher(ev.optString("from_display_name", "")).find()) {
            return true;
        }
        JSONArray att = ev.optJSONArray("attachments");
        for (int i = 0; att != null && i < att.length(); i++) {
            if (AI_INSTRUCTION.matcher(att.optJSONObject(i) == null ? "" : att.optJSONObject(i).optString("name", "")).find()) {
                return true;
            }
        }
        JSONArray links = ev.optJSONArray("links");
        for (int i = 0; links != null && i < links.length(); i++) {
            if (AI_INSTRUCTION.matcher(links.optJSONObject(i) == null ? "" : links.optJSONObject(i).optString("shown", "")).find()) {
                return true;
            }
        }
        return false;
    }

    // ------------------------------------------------------------------ domains

    /** Registrable domain (example.com.tw for www.example.com.tw); the host itself when unknown. */
    static String site(String host) {
        if (host == null || host.isEmpty()) {
            return "";
        }
        String h = host.toLowerCase(Locale.ROOT).replaceAll("\\.$", "");
        try {
            InternetDomainName d = InternetDomainName.from(IDN.toASCII(h, IDN.ALLOW_UNASSIGNED));
            if (d.isUnderPublicSuffix()) {
                return d.topPrivateDomain().toString();
            }
        } catch (Exception ignored) {
            // not a valid domain name: compare as is
        }
        return h;
    }

    static boolean isDomain(String h) {
        try {
            return InternetDomainName.from(IDN.toASCII(h, IDN.ALLOW_UNASSIGNED)).isUnderPublicSuffix();
        } catch (Exception e) {
            return false;
        }
    }

    private static String unicode(String host) {
        try {
            return IDN.toUnicode(host, IDN.ALLOW_UNASSIGNED);
        } catch (Exception e) {
            return host;
        }
    }

    /** The part of a registrable domain before its public suffix: "example" for example.com.tw. */
    private static String label(String site) {
        try {
            InternetDomainName d = InternetDomainName.from(IDN.toASCII(site, IDN.ALLOW_UNASSIGNED));
            String suffix = d.publicSuffix() == null ? "" : d.publicSuffix().toString();
            String ascii = d.toString();
            String l = suffix.isEmpty() ? ascii : ascii.substring(0, Math.max(0, ascii.length() - suffix.length() - 1));
            return unicode(l);
        } catch (Exception e) {
            int dot = site.indexOf('.');
            return dot > 0 ? site.substring(0, dot) : site;
        }
    }

    /**
     * Does host (registrable domain site) imitate our domain own? Returns how ("suffix", "confusable",
     * "typo", "embedded") or null. Only for own labels of 4+ characters, to keep false alarms down.
     */
    static String lookalike(String host, String site, String own) {
        if (site.isEmpty() || site.equals(own)) {
            return null;
        }
        String a = label(site), b = label(own);
        if (b.length() < 4 || a.isEmpty()) {
            return null;
        }
        if (a.equals(b)) {
            return "suffix";   // example.co vs example.com.tw
        }
        if (skeleton(a).equals(skeleton(b))) {
            return "confusable";   // examp1e, rnicrosoft, Cyrillic а
        }
        int d = damerau(a, b, 3);
        if (d <= (b.length() >= 8 ? 2 : 1)) {
            return "typo";
        }
        // our name as a label or hyphen part of someone else's domain: example.com.login.top, example-tw.com
        String hostU = unicode(host);
        for (String part : hostU.split("[.\\-]")) {
            if (part.equals(b)) {
                return "embedded";
            }
        }
        if (hostU.contains(own + ".")) {
            return "embedded";
        }
        return null;
    }

    /** Folds look-alike characters together: compatibility forms, accents, common Latin / digit / Cyrillic swaps. */
    static String skeleton(String s) {
        String n = Normalizer.normalize(s.toLowerCase(Locale.ROOT), Normalizer.Form.NFKD).replaceAll("\\p{M}", "");
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < n.length(); i++) {
            char c = n.charAt(i);
            switch (c) {
                case '0': case 'о': case 'ο': b.append('o'); break;
                case '1': case 'i': case '|': case 'ӏ': case 'і': case 'ι': b.append('l'); break;
                case '3': b.append('e'); break;
                case '5': b.append('s'); break;
                case 'а': case 'α': b.append('a'); break;
                case 'е': case 'ε': b.append('e'); break;
                case 'с': b.append('c'); break;
                case 'р': case 'ρ': b.append('p'); break;
                case 'х': case 'χ': b.append('x'); break;
                case 'у': b.append('y'); break;
                case 'ѕ': b.append('s'); break;
                case 'ј': b.append('j'); break;
                case 'ԁ': b.append('d'); break;
                case 'ν': b.append('v'); break;
                case 'к': case 'κ': b.append('k'); break;
                case 'т': case 'τ': b.append('t'); break;
                case 'н': b.append('h'); break;
                case 'м': b.append('m'); break;
                case 'в': b.append('b'); break;
                case '-': case '_': break;
                default: b.append(c);
            }
        }
        return b.toString().replace("rn", "m").replace("vv", "w").replace("cl", "d");
    }

    /** Optimal string alignment distance, stops early above max. */
    static int damerau(String a, String b, int max) {
        if (Math.abs(a.length() - b.length()) > max) {
            return max + 1;
        }
        int[][] d = new int[a.length() + 1][b.length() + 1];
        for (int i = 0; i <= a.length(); i++) {
            d[i][0] = i;
        }
        for (int j = 0; j <= b.length(); j++) {
            d[0][j] = j;
        }
        for (int i = 1; i <= a.length(); i++) {
            for (int j = 1; j <= b.length(); j++) {
                int cost = a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1;
                d[i][j] = Math.min(Math.min(d[i - 1][j] + 1, d[i][j - 1] + 1), d[i - 1][j - 1] + cost);
                if (i > 1 && j > 1 && a.charAt(i - 1) == b.charAt(j - 2) && a.charAt(i - 2) == b.charAt(j - 1)) {
                    d[i][j] = Math.min(d[i][j], d[i - 2][j - 2] + 1);
                }
            }
        }
        return d[a.length()][b.length()];
    }
}
