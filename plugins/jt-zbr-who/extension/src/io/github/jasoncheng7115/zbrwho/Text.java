package io.github.jasoncheng7115.zbrwho;

final class Text {
    private Text() { }

    /** one line without control characters (the store separates by tab and line end), at most max characters */
    static String clean(String s, int max) {
        StringBuilder b = new StringBuilder(Math.min(s.length(), max));
        for (int i = 0; i < s.length() && b.length() < max; i++) {
            char c = s.charAt(i);
            if (Character.isHighSurrogate(c) && i + 1 < s.length() && Character.isLowSurrogate(s.charAt(i + 1))) {
                if (b.length() + 2 > max) { break; }
                b.append(c).append(s.charAt(++i));
            } else {
                b.append(Character.isISOControl(c) || Character.isSurrogate(c) || c == '\u2028' || c == '\u2029' ? ' ' : c);
            }
        }
        return b.toString().trim();
    }
}
