package io.github.jasoncheng7115.zbrdlp;

import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** What a text contains: numbers with a valid check digit, and words. Every different number counts once. */
final class Detect {

    private static final String LETTERS = "ABCDEFGHJKLMNPQRSTUVXYWZIO";   // value = place + 10

    private final Set<String> ids = new HashSet<>(), cards = new HashSet<>(), words = new HashSet<>();
    private final List<String> wanted;
    private static final int MAX = 10_000;

    /** @param wanted words in lower case */
    Detect(List<String> wanted) { this.wanted = wanted; }

    int ids() { return ids.size(); }

    int cards() { return cards.size(); }

    Set<String> words() { return words; }

    void look(String text) {
        int n = text.length();
        for (int i = 0; i < n; i++) {
            char c = wide(text.charAt(i));
            boolean start = i == 0 || !alnum(wide(text.charAt(i - 1)));
            if (!start) { continue; }
            if ((c >= 'A' && c <= 'Z' || c >= 'a' && c <= 'z') && ids.size() < MAX) {
                if (i + 10 <= n && (i + 10 == n || !alnum(wide(text.charAt(i + 10))))) {
                    StringBuilder b = new StringBuilder(10);
                    for (int k = i; k < i + 10; k++) { b.append(Character.toUpperCase(wide(text.charAt(k)))); }
                    if (id(b.toString())) { ids.add(b.toString()); }
                }
            } else if (c >= '2' && c <= '6' && cards.size() < MAX) {
                String d = digits(text, i);
                if (d != null && card(d)) { cards.add(d); }
            }
        }
        if (!wanted.isEmpty()) {
            String low = text.toLowerCase(Locale.ROOT);
            for (String w : wanted) { if (!words.contains(w) && low.contains(w)) { words.add(w); } }
        }
    }

    private static char wide(char c) { return c >= '\uff01' && c <= '\uff5e' ? (char) (c - 0xfee0) : c; }

    private static boolean alnum(char c) { return c >= '0' && c <= '9' || c >= 'A' && c <= 'Z' || c >= 'a' && c <= 'z'; }

    /** 13 to 19 digits, in groups with one blank or hyphen between them at most */
    private static String digits(String t, int i) {
        StringBuilder b = new StringBuilder(19);
        int k = i;
        for (; k < t.length(); k++) {
            char c = wide(t.charAt(k));
            if (c >= '0' && c <= '9') {
                if (b.length() == 19) { return null; }
                b.append(c);
            } else if ((c == ' ' || c == '-') && k + 1 < t.length() && Character.isDigit(wide(t.charAt(k + 1))) && b.length() < 16 && b.length() >= 4) {
                continue;
            } else {
                break;
            }
        }
        return b.length() < 13 || k < t.length() && alnum(wide(t.charAt(k))) ? null : b.toString();
    }

    /** national ID and resident certificate numbers (one letter, nine digits), old and new form */
    static boolean id(String s) {
        int first = LETTERS.indexOf(s.charAt(0)) + 10, sum = first / 10 + first % 10 * 9;
        char k = s.charAt(1);
        if (first < 10 || "1289ABCD".indexOf(k) < 0) { return false; }
        sum += (k >= 'A' ? k - 'A' : k - '0') * 8;
        for (int i = 2; i < 10; i++) {
            int d = s.charAt(i) - '0';
            if (d < 0 || d > 9) { return false; }
            sum += d * (i == 9 ? 1 : 9 - i);
        }
        return sum % 10 == 0;
    }

    static boolean card(String d) {
        int p2 = Integer.parseInt(d.substring(0, 2)), p4 = Integer.parseInt(d.substring(0, 4)), n = d.length();
        boolean known = d.charAt(0) == '4' && (n == 13 || n == 16 || n == 19) || (p2 >= 51 && p2 <= 55 || p4 >= 2221 && p4 <= 2720) && n == 16
            || (p2 == 34 || p2 == 37) && n == 15 || p4 >= 3528 && p4 <= 3589 && n >= 16 || (p4 == 6011 || p2 == 65 || p2 == 62) && n >= 16
            || (p2 == 36 || p2 == 38) && n == 14;
        if (!known || d.chars().distinct().count() < 2) { return false; }
        int sum = 0;
        for (int i = 0; i < n; i++) {
            int v = d.charAt(n - 1 - i) - '0';
            if ((i & 1) != 0) { v = v * 2 > 9 ? v * 2 - 9 : v * 2; }
            sum += v;
        }
        return sum % 10 == 0;
    }
}
