package io.github.jasoncheng7115.zbrai;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * The body of a saved reply draft, laid out the way Zimbra's own Classic web client lays out a reply: the reply text,
 * the signature (above the quoted original for the "outlook" style, below it for "internet"), the divider or the
 * original's headers, and the quoted original; in HTML (with a plain-text version) or in plain text.
 *
 * The AI's text is untrusted: HTML is only written through {@link Out}, which escapes every text and adds only fixed
 * tags for the little Markdown models write (paragraphs, line breaks, `code`, **bold**, headings, bulleted and numbered
 * lists). Links are never made. The original's HTML and the signature's HTML come in already cleaned by Zimbra's
 * defanger (see Drafts). No regular expressions: every scan here is a single linear pass (hostile input cannot make it
 * slow). No Zimbra classes, so this is unit-tested offline.
 */
final class ReplyFormat {

    private ReplyFormat() {
    }

    /** Texts of Zimbra's own message bundles (ZmMsg, AjxMsg), English when a bundle is missing. */
    static final class Labels {
        String replyPrefix = "----- On {0}, at {1}, {2} wrote:";
        String origMsg = "Original Message";
        String from = "From", to = "To", cc = "Cc", sent = "Sent", subject = "Subject";
    }

    /** The original message, as quoted. */
    static final class Quote {
        String fromName = "", fromAddr = "", to = "", cc = "", subject = "";
        String dateFull = "", dateShort = "", timeShort = "";
        String text = "";      // its text
        String html;           // its HTML, already cleaned (null: quote the text)
    }

    /** The user's preferences that change the layout. */
    static final class Prefs {
        boolean html;
        String include = "includeBody";    // zimbraPrefReplyIncludeOriginalText
        String prefixChar = ">";
        boolean outlook = true;            // zimbraPrefMailSignatureStyle
        String sigId = "", sigText = "", sigHtml = "";   // sigHtml already cleaned
        String font = "arial, helvetica, sans-serif", size = "12pt", color = "#000000";
        Labels labels = new Labels();
    }

    static final class Draft {
        String text, html;   // html is null in plain-text mode
    }

    /**
     * The only way HTML is written here: fixed markup ({@link #tag}), escaped text ({@link #text}), and HTML that was
     * already cleaned by Zimbra's defanger or written by this class ({@link #cleaned}). Characters are copied one by
     * one, so no untrusted string is ever appended to markup as it is.
     */
    static final class Out {
        private final StringBuilder b = new StringBuilder();

        /** Fixed markup of this class (tags and attribute values chosen here, never from the input). */
        Out tag(String fixed) {
            return put(fixed);
        }

        /** Text, escaped. */
        Out text(String s) {
            for (int i = 0; i < s.length(); i++) {
                char c = s.charAt(i);
                switch (c) {
                    case '&': put("&amp;"); break;
                    case '<': put("&lt;"); break;
                    case '>': put("&gt;"); break;
                    case '"': put("&quot;"); break;
                    case '\'': put("&#39;"); break;
                    default: b.append(c);
                }
            }
            return this;
        }

        /** HTML already cleaned (by Zimbra's defanger, or written by an Out). */
        Out cleaned(CharSequence html) {
            return put(html);
        }

        private Out put(CharSequence s) {
            for (int i = 0; i < s.length(); i++) {
                b.append(s.charAt(i));
            }
            return this;
        }

        int length() {
            return b.length();
        }

        @Override
        public String toString() {
            return b.toString();
        }
    }

    static String esc(String s) {
        return new Out().text(s).toString();
    }

    // ---- the AI's text --------------------------------------------------------------------------------------------

    private static boolean blank(char c) {
        return c == ' ' || c == '\t';
    }

    private static int skipBlanks(String s, int i, int max) {
        while (i < s.length() && i < max && blank(s.charAt(i))) {
            i++;
        }
        return i;
    }

    /** "- item", "* item", "+ item", "• item", "・item": the item text, else null. */
    static String bullet(String line) {
        int i = skipBlanks(line, 0, 6);
        if (i >= line.length()) {
            return null;
        }
        char c = line.charAt(i);
        int j;
        if (c == '・') {
            j = skipBlanks(line, i + 1, Integer.MAX_VALUE);
        } else if (c == '-' || c == '*' || c == '+' || c == '•') {
            j = skipBlanks(line, i + 1, Integer.MAX_VALUE);
            if (j == i + 1) {
                return null;   // a space is needed after the mark
            }
        } else {
            return null;
        }
        return j < line.length() ? line.substring(j) : null;
    }

    /** "1. item", "2) item", "3．item": {number, item text}, else null. */
    static String[] numbered(String line) {
        int i = skipBlanks(line, 0, 6), d = i;
        while (d < line.length() && d - i < 4 && line.charAt(d) >= '0' && line.charAt(d) <= '9') {
            d++;
        }
        if (d == i || d >= line.length() || (line.charAt(d) != '.' && line.charAt(d) != ')' && line.charAt(d) != '．')) {
            return null;
        }
        int j = skipBlanks(line, d + 1, Integer.MAX_VALUE);
        if (j == d + 1 || j >= line.length()) {
            return null;
        }
        return new String[] { line.substring(i, d), line.substring(j) };
    }

    /** "## Heading": the heading text, else null. */
    static String heading(String line) {
        int i = skipBlanks(line, 0, 3), h = i;
        while (h < line.length() && line.charAt(h) == '#' && h - i < 7) {
            h++;
        }
        if (h == i || h - i > 6 || h >= line.length() || !blank(line.charAt(h))) {
            return null;
        }
        int end = line.length();
        while (end > h && (blank(line.charAt(end - 1)) || line.charAt(end - 1) == '#')) {
            end--;
        }
        return line.substring(skipBlanks(line, h, Integer.MAX_VALUE), Math.max(end, skipBlanks(line, h, Integer.MAX_VALUE)));
    }

    private static final int SPAN = 500;   // longest `code` or **bold** span

    /** End of a `code` span starting at i (index of the closing backtick), or -1. */
    private static int codeEnd(String s, int i) {
        for (int j = i + 1; j < s.length() && j <= i + SPAN + 1; j++) {
            char c = s.charAt(j);
            if (c == '`') {
                return j > i + 1 ? j : -1;
            }
            if (c == '\n') {
                return -1;
            }
        }
        return -1;
    }

    /** End of a **bold** span starting at i (index of the closing "**"), or -1. */
    private static int boldEnd(String s, int i) {
        int from = i + 2;
        if (from >= s.length() || Character.isWhitespace(s.charAt(from)) || s.charAt(from) == '*') {
            return -1;
        }
        for (int j = from; j < s.length() && j <= from + SPAN; j++) {
            char c = s.charAt(j);
            if (c == '\n') {
                return -1;
            }
            if (c == '*') {
                boolean close = j + 1 < s.length() && s.charAt(j + 1) == '*' && !Character.isWhitespace(s.charAt(j - 1)) && j > from;
                return close ? j : -1;
            }
        }
        return -1;
    }

    /** One line of the AI's text as HTML: escaped, `code` and **bold** marked. */
    static void inline(Out out, String line) {
        StringBuilder plain = new StringBuilder();
        int i = 0;
        while (i < line.length()) {
            char c = line.charAt(i);
            int end = c == '`' ? codeEnd(line, i) : c == '*' && i + 1 < line.length() && line.charAt(i + 1) == '*' ? boldEnd(line, i) : -1;
            if (end < 0) {
                plain.append(c);
                i++;
                continue;
            }
            out.text(plain.toString());
            plain.setLength(0);
            if (c == '`') {
                out.tag("<code>").text(line.substring(i + 1, end)).tag("</code>");
                i = end + 1;
            } else {
                out.tag("<b>").text(line.substring(i + 2, end)).tag("</b>");
                i = end + 2;
            }
        }
        out.text(plain.toString());
    }

    static String inline(String line) {
        Out o = new Out();
        inline(o, line);
        return o.toString();
    }

    private static final String P = "<p style=\"margin:0 0 1em 0\">";
    private static final String LIST_STYLE = " style=\"margin:0 0 1em 0\">";

    /** The AI's text as HTML. */
    static void html(Out out, String text) {
        List<String> para = new ArrayList<>();
        String list = null;
        for (String line : lines(text)) {
            String h = heading(line), b = bullet(line);
            String[] n = b == null ? numbered(line) : null;
            if (line.trim().isEmpty()) {
                flush(out, para);
                list = close(out, list);
            } else if (h != null) {
                flush(out, para);
                list = close(out, list);
                out.tag(P).tag("<b>");
                inline(out, h);
                out.tag("</b></p>");
            } else if (b != null || n != null) {
                flush(out, para);
                String want = b != null ? "ul" : "ol";
                if (!want.equals(list)) {
                    close(out, list);
                    out.tag(b != null ? "<ul" : "<ol");
                    if (n != null && !n[0].equals("1")) {
                        out.tag(" start=\"").text(String.valueOf(Integer.parseInt(n[0]))).tag("\"");
                    }
                    out.tag(LIST_STYLE);
                    list = want;
                }
                out.tag("<li>");
                inline(out, b != null ? b : n[1]);
                out.tag("</li>");
            } else {
                list = close(out, list);
                para.add(line.substring(skipBlanks(line, 0, Integer.MAX_VALUE)));
            }
        }
        flush(out, para);
        close(out, list);
    }

    static String html(String text) {
        Out o = new Out();
        html(o, text);
        return o.toString();
    }

    private static List<String> lines(String text) {
        List<String> out = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\n') {
                out.add(cur.toString());
                cur.setLength(0);
            } else if (c != '\r') {
                cur.append(c);
            }
        }
        out.add(cur.toString());
        return out;
    }

    private static void flush(Out out, List<String> para) {
        if (!para.isEmpty()) {
            out.tag(P);
            for (int i = 0; i < para.size(); i++) {
                if (i > 0) {
                    out.tag("<br>");
                }
                inline(out, para.get(i));
            }
            out.tag("</p>");
            para.clear();
        }
    }

    private static String close(Out out, String list) {
        if ("ul".equals(list)) {
            out.tag("</ul>");
        } else if ("ol".equals(list)) {
            out.tag("</ol>");
        }
        return null;
    }

    /** The AI's text as plain text: the Markdown marks a reader would see as noise are removed. */
    static String plain(String text) {
        StringBuilder out = new StringBuilder();
        for (String line : lines(text)) {
            String h = heading(line);
            if (h != null) {
                line = h;
            }
            int i = 0;
            while (i < line.length()) {
                char c = line.charAt(i);
                int end = c == '`' ? codeEnd(line, i) : c == '*' && i + 1 < line.length() && line.charAt(i + 1) == '*' ? boldEnd(line, i) : -1;
                if (end < 0) {
                    out.append(c);
                    i++;
                } else if (c == '`') {
                    out.append(line, i + 1, end);
                    i = end + 1;
                } else {
                    out.append(line, i + 2, end);
                    i = end + 2;
                }
            }
            out.append('\n');
        }
        int n = out.length();
        while (n > 0 && out.charAt(n - 1) == '\n') {
            n--;
        }
        return out.substring(0, n);
    }

    /** Plain text (signature, quoted text) as HTML: escaped, line breaks kept. */
    static void textToHtml(Out out, String text) {
        List<String> ls = lines(text);
        for (int i = 0; i < ls.size(); i++) {
            if (i > 0) {
                out.tag("<br>");
            }
            out.text(ls.get(i));
        }
    }

    static String textToHtml(String text) {
        Out o = new Out();
        textToHtml(o, text);
        return o.toString();
    }

    // ---- HTML scanning (one pass, no regular expressions) ---------------------------------------------------------

    /** One attribute of a tag: lower-case name, the value as written (null: no value). */
    private static final class Attr {
        String name, value;
    }

    /**
     * One tag of an HTML text: its lower-case name ("/p" for a closing tag, "!" for comments and declarations) and its
     * attributes. Quoted attribute values may contain '>'.
     */
    private static final class Tag {
        int start, end;     // [start, end) in the text, end after '>'
        String name;
        final List<Attr> attrs = new ArrayList<>();
    }

    private static boolean nameChar(char c) {
        return !Character.isWhitespace(c) && c != '>' && c != '/' && c != '=' && c != '"' && c != '\'' && c != '<';
    }

    /**
     * The next tag at or after i, or null when there is none (the rest is text). One pass: a tag is read once, and a
     * '<' without an end ('>' outside quotes) means there are no more tags.
     */
    private static Tag nextTag(String s, int i) {
        int lt = s.indexOf('<', i);
        while (lt >= 0 && lt + 1 < s.length() && !(Character.isLetter(s.charAt(lt + 1)) || s.charAt(lt + 1) == '/' || s.charAt(lt + 1) == '!')) {
            lt = s.indexOf('<', lt + 1);   // "a < b": text
        }
        if (lt < 0 || lt + 1 >= s.length()) {
            return null;
        }
        Tag t = new Tag();
        t.start = lt;
        if (s.charAt(lt + 1) == '!') {
            int e = s.startsWith("<!--", lt) ? s.indexOf("-->", lt + 4) : s.indexOf('>', lt + 2);
            t.end = e < 0 ? s.length() : e + (s.startsWith("<!--", lt) ? 3 : 1);
            t.name = "!";
            return t;
        }
        int a = lt + 1;
        StringBuilder name = new StringBuilder();
        if (s.charAt(a) == '/') {
            name.append('/');
            a++;
        }
        while (a < s.length() && nameChar(s.charAt(a))) {
            if (name.length() < 40) {
                name.append(Character.toLowerCase(s.charAt(a)));
            }
            a++;
        }
        t.name = name.toString();
        while (a < s.length()) {
            char c = s.charAt(a);
            if (c == '>') {
                t.end = a + 1;
                return t;
            }
            if (Character.isWhitespace(c) || c == '/' || c == '"' || c == '\'' || c == '=' || c == '<') {
                a++;
                continue;
            }
            Attr at = new Attr();
            int n0 = a;
            while (a < s.length() && nameChar(s.charAt(a))) {
                a++;
            }
            at.name = s.substring(n0, Math.min(a, n0 + 60)).toLowerCase(Locale.ROOT);
            int b = a;
            while (b < s.length() && Character.isWhitespace(s.charAt(b))) {
                b++;
            }
            if (b < s.length() && s.charAt(b) == '=') {
                b++;
                while (b < s.length() && Character.isWhitespace(s.charAt(b))) {
                    b++;
                }
                if (b < s.length() && (s.charAt(b) == '"' || s.charAt(b) == '\'')) {
                    int q = s.indexOf(s.charAt(b), b + 1);
                    if (q < 0) {
                        return null;   // an open quote to the end: no more tags
                    }
                    at.value = s.substring(b + 1, q);
                    a = q + 1;
                } else {
                    int v0 = b;
                    while (b < s.length() && !Character.isWhitespace(s.charAt(b)) && s.charAt(b) != '>') {
                        b++;
                    }
                    at.value = s.substring(v0, b);
                    a = b;
                }
            }
            if (t.attrs.size() < 200) {
                t.attrs.add(at);
            }
        }
        return null;   // no '>' after this '<': the rest is text
    }

    private static final java.util.Set<String> DROP_BLOCK = java.util.Set.of("script", "style", "head", "title");

    /** End of the element whose start tag ends at from: just after its closing tag (or the end of the text). */
    private static int blockEnd(String lower, String name, int from) {
        int e = lower.indexOf("</" + name, from);
        if (e < 0) {
            return lower.length();
        }
        int gt = lower.indexOf('>', e);
        return gt < 0 ? lower.length() : gt + 1;
    }

    /** Simple HTML to text (an HTML-only signature in a plain-text reply). */
    static String htmlToText(String html) {
        String lower = html.toLowerCase(Locale.ROOT);
        StringBuilder out = new StringBuilder();
        int i = 0;
        while (i < html.length()) {
            Tag t = nextTag(html, i);
            if (t == null) {
                out.append(html, i, html.length());
                break;
            }
            out.append(html, i, t.start);
            i = t.end;
            if (DROP_BLOCK.contains(t.name)) {
                i = blockEnd(lower, t.name, t.end);
            } else if (t.name.equals("br") || t.name.equals("/p") || t.name.equals("/div") || t.name.equals("/li") || t.name.equals("/tr")
                || (t.name.length() == 3 && t.name.charAt(0) == '/' && t.name.charAt(1) == 'h' && Character.isDigit(t.name.charAt(2)))) {
                out.append('\n');
            }
        }
        String s = decode(out.toString(), false).replace(' ', ' ');
        // trailing blanks of each line removed, at most one empty line in a row
        StringBuilder b = new StringBuilder();
        int newlines = 0;
        for (String line : lines(s)) {
            int e = line.length();
            while (e > 0 && blank(line.charAt(e - 1))) {
                e--;
            }
            if (e == 0) {
                newlines++;
                if (newlines > 1) {
                    continue;
                }
            } else {
                newlines = 0;
            }
            b.append(line, 0, e).append('\n');
        }
        return b.toString().trim();
    }

    private static final java.util.Map<String, String> ENTITIES = java.util.Map.ofEntries(
        java.util.Map.entry("amp", "&"), java.util.Map.entry("lt", "<"), java.util.Map.entry("gt", ">"), java.util.Map.entry("quot", "\""),
        java.util.Map.entry("apos", "'"), java.util.Map.entry("nbsp", " "), java.util.Map.entry("colon", ":"),
        java.util.Map.entry("lpar", "("), java.util.Map.entry("rpar", ")"), java.util.Map.entry("sol", "/"), java.util.Map.entry("bsol", "\\"),
        java.util.Map.entry("tab", "\t"), java.util.Map.entry("newline", "\n"), java.util.Map.entry("period", "."),
        java.util.Map.entry("comma", ","), java.util.Map.entry("semi", ";"), java.util.Map.entry("equals", "="));

    /**
     * HTML character references (&#106; &#x6a; &colon; ...) and, with css, CSS escapes (\6a, \:) decoded: what a
     * browser would read. One pass; for checking only.
     */
    static String decode(String s, boolean css) {
        StringBuilder out = new StringBuilder(s.length());
        int i = 0;
        while (i < s.length()) {
            char c = s.charAt(i);
            if (c == '&') {
                int j = i + 1;
                int cp = -1;
                if (j < s.length() && s.charAt(j) == '#') {
                    j++;
                    boolean hex = j < s.length() && (s.charAt(j) == 'x' || s.charAt(j) == 'X');
                    if (hex) {
                        j++;
                    }
                    // every digit is read, as a browser does (leading zeros included); too large: U+FFFD
                    int k = j;
                    long v = 0;
                    boolean over = false;
                    while (k < s.length() && asciiDigit(s.charAt(k), hex) >= 0) {
                        if (!over) {
                            v = v * (hex ? 16 : 10) + asciiDigit(s.charAt(k), hex);
                            over = v > 0x10FFFF;
                        }
                        k++;
                    }
                    if (k > j) {
                        cp = !over && v > 0 && (v < 0xD800 || v > 0xDFFF) ? (int) v : 0xFFFD;
                        out.appendCodePoint(cp);
                        i = k < s.length() && s.charAt(k) == ';' ? k + 1 : k;
                        continue;
                    }
                } else {
                    int k = j;
                    while (k < s.length() && k - j < 10 && Character.isLetter(s.charAt(k))) {
                        k++;
                    }
                    String rep = ENTITIES.get(s.substring(j, k).toLowerCase(Locale.ROOT));
                    if (rep != null) {
                        out.append(rep);
                        i = k < s.length() && s.charAt(k) == ';' ? k + 1 : k;
                        continue;
                    }
                }
            } else if (css && c == '\\' && i + 1 < s.length()) {
                int k = i + 1;
                int v = 0;
                while (k < s.length() && k - i <= 6 && Character.digit(s.charAt(k), 16) >= 0) {
                    v = v * 16 + Character.digit(s.charAt(k), 16);
                    k++;
                }
                if (k > i + 1) {
                    out.appendCodePoint(v > 0 && v < 0x110000 ? v : 0xFFFD);
                    i = k < s.length() && Character.isWhitespace(s.charAt(k)) ? k + 1 : k;
                } else {
                    out.append(s.charAt(i + 1));
                    i += 2;
                }
                continue;
            }
            out.append(c);
            i++;
        }
        return out.toString();
    }

    private static int asciiDigit(char c, boolean hex) {
        if (c >= '0' && c <= '9') {
            return c - '0';
        }
        if (hex && c >= 'a' && c <= 'f') {
            return c - 'a' + 10;
        }
        if (hex && c >= 'A' && c <= 'F') {
            return c - 'A' + 10;
        }
        return -1;
    }

    /** Lower case, references and escapes decoded, whitespace and control characters removed: for matching only. */
    private static String compact(String s) {
        String d = decode(decode(s, false), true).toLowerCase(Locale.ROOT);
        StringBuilder c = new StringBuilder(d.length());
        for (int i = 0; i < d.length(); i++) {
            char ch = d.charAt(i);
            if (ch > ' ' && !Character.isWhitespace(ch) && Character.getType(ch) != Character.FORMAT) {
                c.append(ch);
            }
        }
        return c.toString();
    }

    private static final String[] DANGER = { "<script", "<iframe", "<frame", "<object", "<embed", "<applet", "<form", "<meta", "<link",
        "<base", "<style", "<svg", "<math", "<template", "javascript:", "vbscript:", "livescript:", "data:text/html", "expression(",
        "behavior:", "-moz-binding", "xlink:href", "srcdoc", "formaction" };

    /** Cleaned HTML that still has something active in it: not used (the text is quoted instead). */
    static boolean dangerous(String html) {
        if (html == null) {
            return false;
        }
        String compact = compact(html);
        for (String d : DANGER) {
            if (compact.contains(d)) {
                return true;
            }
        }
        // an event handler attribute in any tag
        int i = 0;
        while (i < html.length()) {
            Tag t = nextTag(html, i);
            if (t == null) {
                break;
            }
            for (Attr a : t.attrs) {
                if (a.name.startsWith("on") && a.name.length() > 2) {
                    return true;
                }
            }
            i = t.end;
        }
        return false;
    }

    private static final java.util.Set<String> OUTER = java.util.Set.of("html", "/html", "body", "/body", "meta", "link", "base");

    /** The part of an HTML document that is quoted: what is inside body, without head, style, script or comments. */
    static String bodyOf(String html) {
        String lower = html.toLowerCase(Locale.ROOT);
        int from = 0, to = html.length();
        int b = lower.indexOf("<body");
        if (b >= 0 && b + 5 < lower.length() && !Character.isLetterOrDigit(lower.charAt(b + 5))) {
            Tag bt = nextTag(html, b);
            from = bt == null ? html.length() : bt.end;
            int e = lower.indexOf("</body", from);
            to = e < 0 ? html.length() : e;
        }
        StringBuilder out = new StringBuilder();
        int i = from;
        while (i < to) {
            Tag t = nextTag(html, i);
            if (t == null || t.start >= to) {
                out.append(html, i, to);
                break;
            }
            out.append(html, i, t.start);
            i = Math.min(t.end, to);
            if (DROP_BLOCK.contains(t.name)) {
                i = Math.min(blockEnd(lower, t.name, t.end), to);
            } else if (!t.name.equals("!") && !OUTER.contains(t.name)) {
                out.append(html, t.start, i);
            }
        }
        return out.toString().trim();
    }

    /** Attributes that make the browser load something. */
    private static final java.util.Set<String> URL_ATTRS = java.util.Set.of("src", "dfsrc", "srcset", "poster", "background", "dfbackground",
        "lowsrc", "dynsrc", "data", "codebase", "longdesc", "xlink:href", "action", "formaction", "cite", "profile", "manifest", "icon",
        "ping");

    /** Inline content only: an image of the message (cid:) or an embedded image (data:image/, not SVG). */
    private static boolean inlineUrl(String value) {
        String v = compact(value);
        return v.startsWith("cid:") || (v.startsWith("data:image/") && !v.startsWith("data:image/svg"));
    }

    /**
     * A style attribute as the browser reads it (references decoded), without the declarations that load something
     * (url(), image-set(), ...). Declarations end at ';' outside quotes and parentheses.
     */
    private static String safeStyle(String style) {
        String css = decode(style, false);
        StringBuilder out = new StringBuilder();
        int start = 0, depth = 0;
        char quote = 0;
        for (int i = 0; i <= css.length(); i++) {
            char c = i < css.length() ? css.charAt(i) : ';';
            if (quote != 0) {
                if (c == quote) {
                    quote = 0;
                }
                if (i < css.length()) {
                    continue;
                }
            } else if (c == '"' || c == '\'') {
                quote = c;
                continue;
            } else if (c == '(') {
                depth++;
                continue;
            } else if (c == ')' && depth > 0) {
                depth--;
                continue;
            }
            if (c != ';' || (depth > 0 && i < css.length())) {
                continue;
            }
            String decl = css.substring(start, Math.min(i, css.length()));
            start = i + 1;
            String k = compact(decl);
            if (k.isEmpty() || k.contains("url(") || k.contains("image-set(") || k.contains("image(") || k.contains("expression(")
                || k.contains("behavior") || k.contains("binding") || k.contains("@import") || k.contains("\\")) {
                continue;
            }
            if (out.length() > 0) {
                out.append(';');
            }
            out.append(decl.trim());
        }
        return out.toString();
    }

    private static void put(StringBuilder b, CharSequence s) {
        for (int i = 0; i < s.length(); i++) {
            b.append(s.charAt(i));
        }
    }

    /** Text between tags: angle brackets as references (entities already in it are kept). */
    private static void putText(StringBuilder b, String v) {
        for (int i = 0; i < v.length(); i++) {
            char c = v.charAt(i);
            if (c == '<') {
                put(b, "&lt;");
            } else if (c == '>') {
                put(b, "&gt;");
            } else {
                b.append(c);
            }
        }
    }

    /** An attribute value inside double quotes: quotes and angle brackets as references. */
    private static void putValue(StringBuilder b, String v) {
        for (int i = 0; i < v.length(); i++) {
            char c = v.charAt(i);
            if (c == '"') {
                put(b, "&quot;");
            } else if (c == '<') {
                put(b, "&lt;");
            } else if (c == '>') {
                put(b, "&gt;");
            } else {
                b.append(c);
            }
        }
    }

    /**
     * The quoted original rebuilt tag by tag (allowlist): no remote images or backgrounds (a tracking image would load
     * when the draft is opened), no attribute that loads something unless it is inline (cid:, data:image/), no style
     * declaration with url() or image-set(), no event handlers, no comments or declarations. One pass.
     */
    static String withoutRemoteImages(String html) {
        StringBuilder out = new StringBuilder(html.length());
        int i = 0;
        while (i < html.length()) {
            Tag t = nextTag(html, i);
            if (t == null) {
                putText(out, html.substring(i));   // a '<' without an end: text, so it cannot swallow what follows
                break;
            }
            putText(out, html.substring(i, t.start));
            i = t.end;
            if (t.name.isEmpty() || t.name.equals("!") || t.name.equals("/")) {
                continue;   // comments and declarations are left out
            }
            if (t.name.startsWith("/")) {
                out.append('<').append('/');
                put(out, t.name.substring(1));
                out.append('>');
                continue;
            }
            boolean img = t.name.equals("img") || t.name.equals("image");
            StringBuilder tag = new StringBuilder();
            tag.append('<');
            put(tag, t.name);
            boolean hasSrc = false;
            for (Attr a : t.attrs) {
                if (a.name.startsWith("on") || a.name.isEmpty() || !Character.isLetter(a.name.charAt(0))) {
                    continue;
                }
                String v = a.value;
                if (URL_ATTRS.contains(a.name)) {
                    if (v == null || a.name.equals("srcset") || !inlineUrl(v)) {
                        continue;
                    }
                    hasSrc |= a.name.equals("src");
                }
                boolean css = a.name.equals("style") && v != null;
                if (css) {
                    v = safeStyle(v);
                    if (v.isEmpty()) {
                        continue;
                    }
                }
                tag.append(' ');
                put(tag, a.name);
                if (v != null) {
                    tag.append('=').append('"');
                    if (css) {
                        put(tag, esc(v));   // decoded above: written escaped again
                    } else {
                        putValue(tag, v);
                    }
                    tag.append('"');
                }
            }
            if (img && !hasSrc) {
                continue;   // an image with nothing inline to show is left out
            }
            put(out, tag);
            out.append('>');
        }
        return out.toString();
    }

    private static boolean only(String s, String allowedChars, int min, int max) {
        if (s == null || s.length() < min || s.length() > max) {
            return false;
        }
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || allowedChars.indexOf(c) >= 0;
            if (!ok) {
                return false;
            }
        }
        return true;
    }

    /** Font, size, colour and signature id from the account: only harmless characters, else the default. */
    static String safeFont(String s) {
        return only(s, " ,'-", 1, 100) ? s : "arial, helvetica, sans-serif";
    }

    static String safeSize(String s) {
        return only(s, ".%", 1, 8) && s.charAt(0) >= '0' && s.charAt(0) <= '9' ? s : "12pt";
    }

    static String safeColor(String s) {
        return only(s, "#", 3, 20) && (s.charAt(0) == '#' ? s.length() <= 7 && s.indexOf('#', 1) < 0 : s.indexOf('#') < 0) ? s : "#000000";
    }

    static String safeId(String s) {
        return only(s, "-", 1, 64) ? s : "jtzbrai-sig";
    }

    private static final String QUOTE_STYLE = "color:#000;font-weight:normal;font-style:normal;text-decoration:none;"
        + "font-family:Helvetica,Arial,sans-serif;font-size:12pt;";
    private static final String BQ = "<blockquote style=\"border-left:2px solid #1010FF;margin-left:5px;padding-left:5px;" + QUOTE_STYLE + "\">";

    private static String who(Quote q) {
        if (q.fromName.isEmpty() || q.fromAddr.isEmpty()) {
            return q.fromName.isEmpty() ? q.fromAddr : q.fromName;
        }
        return new StringBuilder(q.fromName).append(' ').append('<').append(q.fromAddr).append('>').toString();
    }

    /** The whole draft. */
    static Draft layout(String aiText, Quote q, Prefs p) {
        String inc = p.include == null ? "includeBody" : p.include;
        boolean quote = !inc.equals("includeNone");
        boolean headers = inc.contains("Headers") || inc.equals("includeAsAttachment");
        boolean prefix = inc.contains("Prefix");
        String pre = (p.prefixChar == null || p.prefixChar.isEmpty() ? ">" : p.prefixChar.substring(0, 1)) + " ";
        boolean sig = !p.sigText.trim().isEmpty() || !p.sigHtml.trim().isEmpty();
        String sigText = !p.sigText.trim().isEmpty() ? p.sigText.trim() : htmlToText(p.sigHtml);
        String sigId = safeId(p.sigId);
        Labels l = p.labels;
        String who = who(q);
        String prefaceLine = l.replyPrefix.replace("{0}", q.dateShort).replace("{1}", q.timeShort).replace("{2}", who);

        // plain text, always (the whole draft in text mode, the text alternative in HTML mode)
        StringBuilder t = new StringBuilder(plain(aiText).trim()).append('\n');
        if (sig && p.outlook) {
            t.append('\n').append(sigText).append('\n');
        }
        if (quote) {
            t.append('\n');
            StringBuilder hdr = new StringBuilder();
            if (headers) {
                t.append("----- ").append(l.origMsg).append(" -----\n");
                line(hdr, l.from, who);
                line(hdr, l.to, q.to);
                line(hdr, l.cc, q.cc);
                line(hdr, l.sent, q.dateFull);
                line(hdr, l.subject, q.subject);
                t.append(prefix ? prefixed(hdr.toString(), pre) : hdr).append('\n');
            } else {
                t.append(prefaceLine).append("\n\n");
            }
            String body = q.text.replace("\r", "").trim();
            t.append(prefix ? prefixed(body + "\n", pre) : body + "\n");
        }
        if (sig && !p.outlook) {
            t.append("\n-- \n").append(sigText).append('\n');
        }
        Draft d = new Draft();
        d.text = t.toString();
        if (!p.html) {
            return d;
        }

        Out h = new Out();
        h.tag("<html><body><div style=\"font-family: ").text(safeFont(p.font)).tag("; font-size: ").text(safeSize(p.size))
            .tag("; color: ").text(safeColor(p.color)).tag("\">");
        html(h, aiText);
        if (sig && p.outlook) {
            h.tag("<br><div id=\"").text(sigId).tag("\" data-marker=\"__SIG_PRE__\">");
            signature(h, p);
            h.tag("</div>");
        }
        if (quote) {
            h.tag("<br>");
            if (headers) {
                h.tag("<hr id=\"zwchr\" data-marker=\"__DIVIDER__\"><div data-marker=\"__HEADERS__\">").tag(prefix ? BQ : "");
                hline(h, l.from, who);
                hline(h, l.to, q.to);
                hline(h, l.cc, q.cc);
                hline(h, l.sent, q.dateFull);
                hline(h, l.subject, q.subject);
                h.tag(prefix ? "</blockquote>" : "").tag("</div>").tag(prefix ? "" : "<br>");
            } else {
                h.tag("<span id=\"zwchr\" data-marker=\"__DIVIDER__\">").text(prefaceLine).tag("<br></span>").tag(prefix ? "" : "<br>");
            }
            h.tag("<div data-marker=\"__QUOTED_TEXT__\">").tag(prefix ? BQ : "");
            if (q.html != null && !q.html.trim().isEmpty() && !dangerous(q.html)) {
                h.cleaned(q.html.trim());
            } else {
                textToHtml(h, q.text.trim());
            }
            h.tag(prefix ? "</blockquote>" : "").tag("</div>");
        }
        if (sig && !p.outlook) {
            h.tag("<br><div data-marker=\"__SIG_POST__\">-- <br></div><div id=\"").text(sigId).tag("\">");
            signature(h, p);
            h.tag("</div>");
        }
        d.html = h.tag("</div></body></html>").toString();
        return d;
    }

    private static void signature(Out h, Prefs p) {
        if (!p.sigHtml.trim().isEmpty() && !dangerous(p.sigHtml)) {
            h.cleaned(p.sigHtml.trim());
        } else {
            textToHtml(h, !p.sigText.trim().isEmpty() ? p.sigText.trim() : htmlToText(p.sigHtml));
        }
    }

    private static void line(StringBuilder b, String key, String value) {
        if (value != null && !value.isEmpty()) {
            b.append(key).append(": ").append(value.replace('\r', ' ').replace('\n', ' ')).append('\n');
        }
    }

    private static void hline(Out h, String key, String value) {
        if (value != null && !value.isEmpty()) {
            h.tag("<b>").text(key).tag(": </b>").text(value.replace('\r', ' ').replace('\n', ' ')).tag("<br>");
        }
    }

    private static String prefixed(String text, String pre) {
        StringBuilder b = new StringBuilder();
        List<String> ls = lines(text);
        for (int i = 0; i < ls.size(); i++) {
            if (i == ls.size() - 1 && ls.get(i).isEmpty()) {
                break;
            }
            b.append(pre).append(ls.get(i)).append('\n');
        }
        return b.toString();
    }
}
