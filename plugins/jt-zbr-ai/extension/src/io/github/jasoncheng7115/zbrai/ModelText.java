package io.github.jasoncheng7115.zbrai;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Iterator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Text written by the model, made plain before anything checks it or shows it:
 * <ul>
 *   <li>byte tokens: some models write a character they cannot spell as its UTF-8 bytes, "&lt;0xE7&gt;&lt;0xBC&gt;&lt;0xB7&gt;";
 *       a run of them becomes the character it spells (an invalid run becomes U+FFFD). This happens here, on the
 *       server, so that a link or address spelled in byte tokens is seen by {@link Grounding} like any other.</li>
 *   <li>invisible characters (format characters such as zero-width and bidi controls, fillers, control characters
 *       other than line breaks and tabs, private-use and unassigned code points) are removed: they hide text from
 *       the reader and split names so that a check does not see them.</li>
 *   <li>digits of any script become ASCII digits, so that a phone number in other digits is checked like one in
 *       ASCII digits.</li>
 * </ul>
 * Applied to every string of the parsed answer ({@link LlmClient}) and to the live preview ({@link Preview}).
 */
final class ModelText {

    private ModelText() {
    }

    private static final Pattern BYTE_RUN = Pattern.compile("(?:<0[xX][0-9A-Fa-f]{2}>)+");

    /** The finished answer. */
    static String clean(String s) {
        return clean(s, false);
    }

    /**
     * @param partial the text may be cut off at the end (live preview): an unfinished byte token or an incomplete
     *                UTF-8 sequence at the very end is left out instead of becoming U+FFFD
     */
    static String clean(String s, boolean partial) {
        if (s == null || s.isEmpty()) {
            return s;
        }
        String t = s;
        if (partial) {
            t = withoutPartialToken(t);
        }
        if (t.indexOf("<0") >= 0) {
            t = decodeBytes(t, partial);
        }
        return plain(t);
    }

    /** Without an unfinished byte token at the end of a streamed preview: "<", "<0", "<0x", "<0xE", "<0xE7". */
    static String withoutPartialToken(String t) {
        int lt = t.lastIndexOf('<');
        int n = t.length() - lt;
        if (lt < 0 || n > 5) {
            return t;
        }
        for (int i = 1; i < n; i++) {
            char c = t.charAt(lt + i);
            boolean ok = i == 1 ? c == '0' : i == 2 ? c == 'x' || c == 'X' : Character.digit(c, 16) >= 0 && c < 128;
            if (!ok) {
                return t;
            }
        }
        return t.substring(0, lt);
    }

    private static String decodeBytes(String s, boolean partial) {
        Matcher m = BYTE_RUN.matcher(s);
        StringBuilder b = new StringBuilder(s.length());
        int last = 0;
        while (m.find()) {
            String run = m.group();
            ByteArrayOutputStream bytes = new ByteArrayOutputStream(run.length() / 6);
            for (int i = 0; i + 6 <= run.length(); i += 6) {
                bytes.write(Integer.parseInt(run.substring(i + 3, i + 5), 16));
            }
            byte[] a = bytes.toByteArray();
            int len = partial && m.end() == s.length() ? completeLength(a) : a.length;
            b.append(s, last, m.start()).append(utf8(a, len));
            last = m.end();
        }
        return b.append(s, last, s.length()).toString();
    }

    /** Length of a without an incomplete UTF-8 sequence at its end. */
    private static int completeLength(byte[] a) {
        int n = a.length;
        int i = n - 1;
        int cont = 0;
        while (i >= 0 && cont < 3 && (a[i] & 0xC0) == 0x80) {
            i--;
            cont++;
        }
        if (i < 0) {
            return n;
        }
        int lead = a[i] & 0xFF;
        int need = lead >= 0xF0 ? 3 : lead >= 0xE0 ? 2 : lead >= 0xC0 ? 1 : 0;
        return need > cont ? i : n;
    }

    private static String utf8(byte[] a, int len) {
        try {
            return StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(a, 0, len)).toString();
        } catch (CharacterCodingException e) {
            return "�";   // not UTF-8: one replacement character for the whole run
        }
    }

    /** Without invisible characters, with ASCII digits; line separators become line breaks. */
    static String plain(String s) {
        StringBuilder b = null;
        int n = s.length();
        for (int i = 0; i < n;) {
            int cp = s.codePointAt(i);
            int w = Character.charCount(cp);
            String rep = replacement(cp);
            if (rep != null && b == null) {
                b = new StringBuilder(n);
                b.append(s, 0, i);
            }
            if (b != null) {
                if (rep != null) {
                    b.append(rep);
                } else {
                    b.appendCodePoint(cp);
                }
            }
            i += w;
        }
        return b == null ? s : b.toString();
    }

    /** null: keep the character as it is. */
    private static String replacement(int cp) {
        if (cp < 0x80) {
            return cp < 0x20 && cp != '\n' && cp != '\t' && cp != '\r' || cp == 0x7F ? "" : null;
        }
        int type = Character.getType(cp);
        switch (type) {
            case Character.FORMAT:          // zero-width, bidi controls, soft hyphen, U+061C, U+180E, tags
            case Character.CONTROL:
            case Character.PRIVATE_USE:
            case Character.SURROGATE:       // a lone half of a pair
            case Character.UNASSIGNED:
                return "";
            case Character.LINE_SEPARATOR:
            case Character.PARAGRAPH_SEPARATOR:
                return "\n";
            case Character.DECIMAL_DIGIT_NUMBER:
                int d = Character.digit(cp, 10);
                return d >= 0 ? String.valueOf((char) ('0' + d)) : null;
            default:
                break;
        }
        if (cp == 0x115F || cp == 0x1160 || cp == 0x3164 || cp == 0xFFA0   // Hangul fillers (letters that show nothing)
            || cp == 0x034F || cp == 0x17B4 || cp == 0x17B5 || cp == 0x2800
            || (cp >= 0x180B && cp <= 0x180F)
            || (cp >= 0xFE00 && cp <= 0xFE0D) || (cp >= 0xE0100 && cp <= 0xE01EF)) {   // variation selectors, not FE0E/FE0F
            return "";
        }
        return null;
    }

    /** Every string value of a parsed answer, cleaned in place (objects and arrays at any depth). */
    static Object cleanJson(Object o) throws JSONException {
        if (o instanceof JSONObject) {
            JSONObject j = (JSONObject) o;
            for (Iterator<?> it = j.keys(); it.hasNext();) {
                String k = (String) it.next();
                Object v = j.opt(k);
                Object c = cleanJson(v);
                if (c != v) {
                    j.put(k, c);
                }
            }
            return j;
        }
        if (o instanceof JSONArray) {
            JSONArray a = (JSONArray) o;
            for (int i = 0; i < a.length(); i++) {
                Object v = a.opt(i);
                Object c = cleanJson(v);
                if (c != v) {
                    a.put(i, c);
                }
            }
            return a;
        }
        if (o instanceof String) {
            String s = (String) o;
            String c = clean(s);
            return c.equals(s) ? s : c;
        }
        return o;
    }
}
