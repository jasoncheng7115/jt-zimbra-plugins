package io.github.jasoncheng7115.zbrdlp;

import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** What a text contains: numbers with a valid check digit, and words. Every different number counts once. */
final class Detect implements Letter.Sink {

    private static final String LETTERS = "ABCDEFGHJKLMNPQRSTUVXYWZIO";   // value = place + 10

    /** what is in the text itself, and that together with what was recognised in pictures */
    private static final class Found { final Set<String> ids = new HashSet<>(), cards = new HashSet<>(), words = new HashSet<>(); }
    /** the characters that are most often taken for each other in a picture; only what then has a valid check digit counts */
    private static final Pattern ID = Pattern.compile("(?<![0-9A-Za-z])[A-Za-z018](?: ?[0-9A-DOIlSZ|]){9}(?![0-9A-Za-z])"), CARD = Pattern.compile("(?<![0-9A-Za-z])[2-6](?:[ -]?[0-9OIlBSZ|]){12,18}(?![0-9A-Za-z])");

    private final Found sure = new Found(), all = new Found();
    private boolean seen;
    private final List<String> wanted;
    private static final int MAX = 10_000;

    /** @param wanted words in lower case */
    Detect(List<String> wanted) { this.wanted = wanted; }

    int ids() { return sure.ids.size(); }

    int cards() { return sure.cards.size(); }

    Set<String> words() { return sure.words; }

    /** whether there was text from pictures */
    boolean seen() { return seen; }

    int ids(boolean pictures) { return (pictures ? all : sure).ids.size(); }

    int cards(boolean pictures) { return (pictures ? all : sure).cards.size(); }

    Set<String> words(boolean pictures) { return (pictures ? all : sure).words; }

    @Override
    public void text(String s) { look(s); }

    @Override
    public void seen(String s) {
        seen = true;
        look(s, all);
        for (Matcher m = ID.matcher(s); m.find() && all.ids.size() < MAX;) {
            String x = m.group().replace(" ", ""), n = digits(x.substring(2)), first = letter(x.substring(0, 1)), kind = x.substring(1, 2);
            if (m.group().length() > 12 || x.substring(1).chars().filter(Character::isDigit).count() < 7) { continue; }
            for (String k : new String[] {kind, digits(kind)}) { if (id(first + k + n)) { all.ids.add(first + k + n); } }
        }
        for (Matcher m = CARD.matcher(s); m.find() && all.cards.size() < MAX;) {
            String x = m.group().replaceAll("[ -]", ""), n = digits(x);
            if (x.chars().filter(Character::isDigit).count() >= 12 && card(n)) { all.cards.add(n); }
        }
    }

    private static String digits(String s) { return s.replace('O', '0').replace('I', '1').replace('l', '1').replace('|', '1').replace('B', '8').replace('S', '5').replace('Z', '2'); }

    private static String letter(String s) { return s.toUpperCase(Locale.ROOT).replace('0', 'O').replace('1', 'I').replace('8', 'B'); }

    void look(String text) {
        look(text, sure);
        look(text, all);
    }

    private void look(String text, Found f) {
        Set<String> ids = f.ids, cards = f.cards, words = f.words;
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
