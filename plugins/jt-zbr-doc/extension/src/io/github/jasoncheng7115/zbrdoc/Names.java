package io.github.jasoncheng7115.zbrdoc;

import java.text.Normalizer;
import java.util.Locale;
import java.util.regex.Pattern;

/** File names: extension, and the clean-up applied before a mail attachment is saved to Briefcase. */
final class Names {

    static final int MAX = 200;
    static final Pattern EXT = Pattern.compile("^[a-z0-9]{1,10}$");
    /** Control and format characters (bidi overrides, zero-width), line/paragraph separators. */
    private static final Pattern INVISIBLE = Pattern.compile("[\\p{Cc}\\p{Cf}\\u2028\\u2029\\u0085]");
    /** Characters Zimbra or common file systems do not accept in a name. */
    private static final Pattern BAD = Pattern.compile("[\\\\/:*?\"<>|]");

    private Names() {
    }

    /** Lower-case extension ("docx"), or "" when there is none or it is not plain [a-z0-9]{1,10}. */
    static String ext(String name) {
        if (name == null) {
            return "";
        }
        int dot = name.lastIndexOf('.');
        if (dot < 0 || dot == name.length() - 1) {
            return "";
        }
        String e = name.substring(dot + 1).toLowerCase(Locale.ROOT);
        return EXT.matcher(e).matches() ? e : "";
    }

    /** "report.docx", 2 -> "report (#2).docx" (the extension stays last, so the editor still knows the format). */
    static String withVersion(String name, int ver) {
        String n = name == null ? "" : name;
        String e = ext(n);
        String tag = " (#" + ver + ")";
        return e.isEmpty() ? n + tag : n.substring(0, n.length() - e.length() - 1) + tag + "." + n.substring(n.length() - e.length());
    }

    /**
     * A safe Briefcase name: no path (only the part after the last / or \), no control or invisible characters,
     * no characters Zimbra refuses, no leading dots or trailing dots/spaces, at most {@link #MAX} characters
     * (the extension is kept). Empty results become "document" (+ the extension of the original, if any).
     */
    static String sanitize(String raw) {
        String s = raw == null ? "" : raw;
        s = Normalizer.normalize(s, Normalizer.Form.NFC);
        int cut = Math.max(s.lastIndexOf('/'), s.lastIndexOf('\\'));
        if (cut >= 0) {
            s = s.substring(cut + 1);
        }
        s = INVISIBLE.matcher(s).replaceAll("");
        s = BAD.matcher(s).replaceAll("_");
        s = s.replaceAll("[\\s\\p{Z}]+", " ").trim();
        s = s.replaceAll("[.\\s]+$", "");
        String ext = ext(s);
        s = s.replaceAll("^[.\\s]+", "");
        if (s.isEmpty() || s.equalsIgnoreCase(ext)) {
            s = "document" + (ext.isEmpty() ? "" : "." + ext);
        }
        if (s.codePointCount(0, s.length()) > MAX) {
            String tail = ext.isEmpty() ? "" : "." + ext;
            String base = ext.isEmpty() ? s : s.substring(0, s.length() - tail.length());
            int keep = MAX - tail.length();
            base = base.substring(0, base.offsetByCodePoints(0, Math.min(keep, base.codePointCount(0, base.length())))).trim();
            s = base + tail;
        }
        return s;
    }

    /** "report.docx", 2 → "report (2).docx"; the result is kept within {@link #MAX} characters. */
    static String numbered(String name, int n) {
        String ext = ext(name);
        String tail = ext.isEmpty() ? "" : "." + ext;
        String base = ext.isEmpty() ? name : name.substring(0, name.length() - tail.length());
        String suffix = " (" + n + ")";
        int keep = MAX - tail.length() - suffix.length();
        if (base.codePointCount(0, base.length()) > keep) {
            base = base.substring(0, base.offsetByCodePoints(0, keep)).trim();
        }
        return base + suffix + tail;
    }

    /**
     * Name of a converted copy: the source name without its extension, then the target extension ("report.doc",
     * "docx" → "report.docx"; ".doc" → "document.docx"); safe and within {@link #MAX} characters.
     */
    static String converted(String source, String target) {
        String n = source == null ? "" : source;
        String e = ext(n);
        String base = e.isEmpty() ? n : n.substring(0, n.length() - e.length() - 1);
        String s = sanitize(base + "." + target);
        return ext(s).equals(target) ? s : sanitize("document." + target);
    }

    /**
     * Name of the copy that keeps a conflicting NCODS edit: "report.docx", "conflicting edit" → "report (conflicting
     * edit).docx", n > 1 → "report (conflicting edit 2).docx"; kept within {@link #MAX} characters.
     */
    static String conflictCopy(String name, String label, int n) {
        String ext = ext(name);
        String tail = ext.isEmpty() ? "" : "." + ext;
        String base = ext.isEmpty() ? name : name.substring(0, name.length() - tail.length());
        String suffix = " (" + label + (n > 1 ? " " + n : "") + ")";
        int keep = MAX - tail.length() - suffix.length();
        if (base.codePointCount(0, base.length()) > keep) {
            base = base.substring(0, base.offsetByCodePoints(0, keep)).trim();
        }
        return sanitize(base + suffix + tail);
    }

    /** The label of {@link #conflictCopy} in the user's language (Core.lang). */
    static String conflictLabel(String lang) {
        return "zh-TW".equals(lang) ? "編輯衝突" : "ja".equals(lang) ? "編集の競合" : "conflicting edit";
    }
}
