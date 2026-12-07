package io.github.jasoncheng7115.zbrai;

import java.util.Set;

/**
 * Readable text from an unfinished JSON answer, for the live preview: the string values of the wanted keys
 * (an unterminated last string included), one per line. Tolerant by design: the input is cut off anywhere.
 */
final class Preview {

    private Preview() {
    }

    static String of(String partialJson, Set<String> keys, int max) {
        StringBuilder out = new StringBuilder();
        String key = null;       // last key seen at any depth
        int n = partialJson.length();
        int i = 0;
        while (i < n && out.length() < max) {
            char c = partialJson.charAt(i);
            if (c != '"') {
                i++;
                continue;
            }
            StringBuilder str = new StringBuilder();
            i++;
            boolean closed = false;
            while (i < n) {
                char d = partialJson.charAt(i);
                if (d == '"') {
                    closed = true;
                    i++;
                    break;
                }
                if (d == '\\') {
                    if (i + 1 >= n) {
                        i = n;
                        break;
                    }
                    char e = partialJson.charAt(i + 1);
                    if (e == 'u') {
                        if (i + 6 > n) {
                            i = n;
                            break;
                        }
                        try {
                            str.append((char) Integer.parseInt(partialJson.substring(i + 2, i + 6), 16));
                        } catch (NumberFormatException x) {
                            // skip a broken escape
                        }
                        i += 6;
                        continue;
                    }
                    str.append(e == 'n' ? ' ' : e == 't' ? ' ' : e == 'r' ? ' ' : e);
                    i += 2;
                    continue;
                }
                str.append(d);
                i++;
            }
            int j = i;
            while (j < n && Character.isWhitespace(partialJson.charAt(j))) {
                j++;
            }
            if (closed && j < n && partialJson.charAt(j) == ':') {
                key = str.toString();
            } else if (key != null && keys.contains(key) && str.length() > 0) {
                if (out.length() > 0) {
                    out.append('\n');
                }
                out.append(ModelText.clean(str.toString(), !closed));
            }
        }
        return out.length() > max ? out.substring(0, max) : out.toString();
    }

    private static final String ADDRESS_CHARS = "._%+@:/?=&#~-";

    private static boolean addressChar(char c) {
        return c < 128 && (Character.isLetterOrDigit(c) || ADDRESS_CHARS.indexOf(c) >= 0);
    }

    /**
     * The text still being written may end in half an address ("192.0.2", "https://secure-lo"): masking cannot judge a
     * fragment, so a trailing run that looks like the start of an address is held back until it is complete.
     */
    static String withoutPartialAddress(String s) {
        // one pass from the end (a regex here was quadratic on a long run without spaces)
        int start = s.length();
        while (start > 0 && addressChar(s.charAt(start - 1))) {
            start--;
        }
        for (int i = start; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '@' || c == ':' || c == '/'
                || (c == '.' && i + 1 < s.length() && s.charAt(i + 1) < 128 && Character.isLetterOrDigit(s.charAt(i + 1)))) {
                return s.substring(0, start);
            }
        }
        return s;
    }
}
