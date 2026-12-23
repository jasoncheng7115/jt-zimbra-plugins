package io.github.jasoncheng7115.zbrai;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.json.JSONException;
import org.json.JSONObject;

/**
 * 1.2.3: amounts for AI Search. Two parts, both plain text processing without any state:
 *
 * 1. {@link #condition}: an amount condition in the user's sentence ("金額 3000 以上", "over EUR 3k", 「1〜3万円」).
 * 2. {@link #inText} and {@link #judge}: the amounts written in a mail, and whether they meet a condition.
 *
 * Bounded: the patterns have no nested repetition, a text is read in one pass of a token pattern, at most
 * {@value #MAX_TOKENS} tokens per text (a longer one counts as not read to its end). Nothing is stored or logged.
 */
final class Amounts {

    static final int MAX_TOKENS = 8000, MAX_LABELS = 500;
    static final double MAX_VALUE = 1e13;
    /** "about": this part above and below the value */
    static final double APPROX = 0.10;
    /** the currency of a bare 元 / 塊 / 圓 and of ¥ in a mail (which one is not said); "$" is a bare dollar sign, "" none */
    static final String ANY = "?", YUAN = "元", YEN_SIGN = "¥", DOLLAR = "$";
    /** the currencies a condition may have */
    static final List<String> CURRENCIES = List.of("", DOLLAR, YEN_SIGN, "TWD", "USD", "EUR", "JPY", "CNY", "HKD", "GBP", "SGD", "KRW", "AUD", "CAD", "CHF");
    private static final Set<String> DOLLARS = Set.of("USD", "TWD", "HKD", "SGD", "AUD", "CAD");

    private Amounts() {
    }

    enum Op { GTE, GT, LTE, LT, BETWEEN, APPROX }

    /** An amount condition. value2 only for BETWEEN. */
    static final class Cond {
        final Op op;
        final double value, value2;
        final String currency;

        Cond(Op op, double value, double value2, String currency) {
            boolean swap = op == Op.BETWEEN && value2 < value;
            this.op = op;
            this.value = swap ? value2 : value;
            this.value2 = op != Op.BETWEEN ? 0 : swap ? value : value2;
            this.currency = currency;
        }

        boolean meets(double v) {
            double e = Math.max(0.005, value * 1e-9);
            switch (op) {
                case GTE:
                    return v >= value - e;
                case GT:
                    return v > value + e;
                case LTE:
                    return v <= value + e;
                case LT:
                    return v < value - e;
                case BETWEEN:
                    return v >= value - e && v <= value2 + e;
                default:
                    return v >= value * (1 - APPROX) - e && v <= value * (1 + APPROX) + e;
            }
        }

        JSONObject toJson() throws JSONException {
            JSONObject o = new JSONObject().put("op", op.name().toLowerCase(Locale.ROOT)).put("value", number(value)).put("currency", currency);
            if (op == Op.BETWEEN) {
                o.put("value2", number(value2));
            }
            return o;
        }
    }

    /** a whole number without ".0" in the JSON */
    private static Object number(double v) {
        return v == Math.rint(v) ? (Object) (long) v : (Object) v;
    }

    /** A condition from JSON (the AI or the browser), or null when it is none; anything not allowed: Invalid. */
    static Cond parse(Object v) throws SearchCriteria.Invalid {
        if (v == null || v == JSONObject.NULL) {
            return null;
        }
        if (!(v instanceof JSONObject)) {
            throw new SearchCriteria.Invalid("amount must be an object or null");
        }
        JSONObject o = (JSONObject) v;
        Object op = o.opt("op"), cur = o.opt("currency");
        Op x = null;
        for (Op p : Op.values()) {
            if (p.name().toLowerCase(Locale.ROOT).equals(op)) {
                x = p;
            }
        }
        if (x == null) {
            throw new SearchCriteria.Invalid("amount.op is unknown");
        }
        if (cur != null && cur != JSONObject.NULL && !(cur instanceof String && CURRENCIES.contains(cur))) {
            throw new SearchCriteria.Invalid("amount.currency is unknown");
        }
        double a = num(o.opt("value"), "value"), b = x == Op.BETWEEN ? num(o.opt("value2"), "value2") : 0;
        return new Cond(x, a, b, cur instanceof String ? (String) cur : "");
    }

    private static double num(Object v, String key) throws SearchCriteria.Invalid {
        double d = v instanceof Number ? ((Number) v).doubleValue() : Double.NaN;
        if (!(d >= 0 && d <= MAX_VALUE)) {
            throw new SearchCriteria.Invalid("amount." + key + " must be a number from 0 to " + (long) MAX_VALUE);
        }
        return d;
    }

    // ---------------------------------------------------------------- numbers

    private static final String CJK_DIGITS = "零〇一二兩两三四五六七八九十百千萬万億亿壹貳贰參叁肆伍陸陆柒捌玖拾佰仟";
    /** what groups the digits of a number: 3,000.00 3'000 and no-break or thin spaces */
    private static boolean separator(char c) {
        return c == '.' || c == ',' || c == '\'' || c == '\u2019';
    }

    private static boolean digit(String s, int i) {
        return i >= 0 && i < s.length() && s.charAt(i) >= '0' && s.charAt(i) <= '9';
    }

    /** how many digits stand at i (at most max are counted) */
    private static int digits(String s, int i, int max) {
        int n = 0;
        while (n < max && digit(s, i + n)) {
            n++;
        }
        return n;
    }

    private static char at(String s, int i) {
        return i >= 0 && i < s.length() ? s.charAt(i) : 0;
    }

    /** the weight of a Chinese scale (百, 千萬, 億) at i, 0 for none; its length is in len[0] */
    private static double scaleAt(String s, int i, int[] len) {
        double first = small(at(s, i)), big = big(first > 0 ? at(s, i + 1) : at(s, i));
        len[0] = (first > 0 ? 1 : 0) + (big > 0 ? 1 : 0);
        return len[0] == 0 ? 0 : (first > 0 ? first : 1) * (big > 0 ? big : 1);
    }

    private static double small(char c) {
        return c == '百' ? 100 : c == '千' || c == '仟' ? 1000 : 0;
    }

    private static double big(char c) {
        return c == '萬' || c == '万' ? 1e4 : c == '億' || c == '亿' ? 1e8 : 0;
    }

    private static final Pattern WORD_SCALE = Pattern.compile("(?i)million|mio\\.|mio|billion|bn|thousand|tsd\\.|tsd");

    /**
     * Where the number that starts at i ends, or i when there is none: digits with separators, then a scale (k, M, 萬, million; also
     * 3 萬 5 千, 12万3,456, 3萬5), or a Chinese numeral. Reads at most about 60 characters.
     */
    static int numberEnd(String s, int i) {
        if (CJK_DIGITS.indexOf(at(s, i)) >= 0 && at(s, i) != 0) {
            int e = i;
            while (e < s.length() && e - i < 24 && CJK_DIGITS.indexOf(s.charAt(e)) >= 0) {
                e++;
            }
            return e;
        }
        if (!digit(s, i)) {
            return i;
        }
        int e = plainEnd(s, i);
        int[] len = new int[1];
        int gap = at(s, e) == ' ' ? 1 : 0;
        double scale = scaleAt(s, e + gap, len);
        if (scale == 0) {
            Matcher w = WORD_SCALE.matcher(s).region(e + gap, Math.min(s.length(), e + gap + 9));
            if (w.lookingAt() && !letter(at(s, w.end()))) {
                return w.end();
            }
            return gap == 0 && "kKMm".indexOf(at(s, e)) >= 0 && at(s, e) != 0 && !letter(at(s, e + 1)) && !digit(s, e + 1) ? e + 1 : e;
        }
        if (scale < 1e4 && digit(s, e + gap + len[0])) {
            return e;   // 3 千5: not a way to write a number
        }
        e += gap + len[0];
        while (scale >= 1e4) {   // 3 萬 5 千, 1 億 2 千萬: smaller scales, each once
            int n = at(s, e) == ' ' ? e + 1 : e;
            if (!digit(s, n)) {
                return e;
            }
            int m = plainEnd(s, n), sp = at(s, m) == ' ' ? 1 : 0;
            double next = scaleAt(s, m + sp, len);
            if (next == 0 || next >= scale) {
                break;
            }
            e = m + sp + len[0];
            scale = next;
        }
        return scale >= 1e4 ? restEnd(s, e) : e;
    }

    /** the digits written after a scale without one of their own: 12万3,456, 12 萬 3,456, 3 萬 5000 元, 3萬5 */
    private static int restEnd(String s, int e) {
        int n = at(s, e) == ' ' ? e + 1 : e, d = digits(s, n, 9), m = n + d;
        if (d == 0) {
            return e;
        }
        if (d <= 3 && at(s, m) == ',' && digits(s, m + 1, 4) == 3) {
            return m + 4;
        }
        int unit = at(s, m) == ' ' ? m + 1 : m;
        boolean money = "元円圓".indexOf(at(s, unit)) >= 0 && at(s, unit) != 0;
        return n == e && d <= 8 && at(s, m) != '.' || d >= 3 && d <= 4 && money ? m : e;
    }

    /** the end of digits with separators: 3,000.00 / 3.000,00 / 3 000,00 (a plain space only before a decimal part) / 3'000 */
    private static int plainEnd(String s, int i) {
        int e = i;
        while (e - i < 22) {
            char c = at(s, e);
            if (digit(s, e) || separator(c) && digit(s, e + 1)) {
                e++;
            } else if ((c == '\u00a0' || c == '\u2009' || c == '\u202f') && digits(s, e + 1, 4) == 3) {
                e++;
            } else if (c == ' ' && digits(s, e + 1, 4) == 3) {
                int g = e;
                for (int k = 0; k < 4 && at(s, g) == ' ' && digits(s, g + 1, 4) == 3; k++) {
                    g += 4;
                }
                if (!((at(s, g) == '.' || at(s, g) == ',') && digits(s, g + 1, 3) == 2)) {
                    return e;
                }
                e++;
            } else {
                return e;
            }
        }
        return e;
    }

    private static boolean letter(char c) {
        return c >= 'A' && c <= 'Z' || c >= 'a' && c <= 'z';
    }

    /** stands for every character of a number in the text the patterns below read: they need not know how numbers are written */
    private static final char MARK = '\ue001';
    private static final String NUM = "\ue001++";

    /** the text with the characters of its numbers replaced by MARK (same length, same positions) */
    private static String marked(String s) {
        StringBuilder b = new StringBuilder(s.replace(MARK, ' '));
        for (int i = 0; i < s.length();) {
            int e = numberEnd(s, i);
            if (e == i || !digit(s, i) && digit(s, e)) {   // 「統一3000元」: the word before the number is no number
                i = Math.max(e, i + 1);
                continue;
            }
            for (int k = i; k < e; k++) {
                b.setCharAt(k, MARK);
            }
            i = e;
        }
        return b.toString();
    }

    /** The value of a number as written (3,000.00 / 3.000,00 / 3k / 3.5萬 / 參萬伍仟), or NaN. */
    static double value(String s) {
        String t = s == null ? "" : s.trim();
        if (t.isEmpty() || t.length() > 48) {
            return Double.NaN;
        }
        if (CJK_DIGITS.indexOf(t.charAt(0)) >= 0) {
            return cjk(t);
        }
        int i = 0;
        while (i < t.length() && (t.charAt(i) >= '0' && t.charAt(i) <= '9' || ".,'\u2019 \u00a0\u2009\u202f".indexOf(t.charAt(i)) >= 0)) {
            i++;
        }
        double base = decimal(t.substring(0, i).trim());
        String scale = t.substring(i).trim();
        if (scale.isEmpty() || Double.isNaN(base)) {
            return base;
        }
        if ("百千仟萬万億亿".indexOf(scale.charAt(0)) >= 0) {
            return scaled(t);
        }
        double f = 1;
        switch (scale.toLowerCase(Locale.ROOT)) {
            case "k": case "thousand": case "tsd": case "tsd.": f = 1e3; break;
            case "m": case "million": case "mio": case "mio.": f = 1e6; break;
            case "billion": case "bn": f = 1e9; break;
            default: return Double.NaN;
        }
        return base * f;
    }

    private static final Pattern PART = Pattern.compile("\\s*([0-9][0-9.,]*)\\s?([百千仟萬万億亿]{0,2})");

    /** 3.5 萬, 3 萬 5 千, 12万3,456, 1 億 2 千萬; 3萬5 is 35,000 */
    private static double scaled(String t) {
        Matcher m = PART.matcher(t);
        double sum = 0, last = Double.MAX_VALUE;
        int at = 0;
        while (at < t.length()) {
            if (!m.find(at) || m.start() != at) {
                return Double.NaN;
            }
            double v = decimal(m.group(1));
            String u = m.group(2);
            double f = 1;
            if (!u.isEmpty()) {
                int[] len = new int[1];
                f = scaleAt(u, 0, len);
                if (len[0] != u.length()) {
                    return Double.NaN;
                }
            }
            if (u.isEmpty() && m.group(1).length() == 1 && last < Double.MAX_VALUE) {
                f = last / 10;
            }
            if (Double.isNaN(v) || last < Double.MAX_VALUE && v * f >= last) {
                return Double.NaN;
            }
            sum += v * f;
            last = f;
            at = m.end();
        }
        return sum;
    }

    /** digits with separators only: with both . and , the last one is the decimal; one of them before exactly three digits groups */
    private static double decimal(String s) {
        String t = s.replaceAll("[ '\u2019\u00a0\u2009\u202f]", "");
        while (t.endsWith(".") || t.endsWith(",")) {
            t = t.substring(0, t.length() - 1);
        }
        int dots = count(t, '.'), commas = count(t, ',');
        char dec = 0;
        if (dots > 0 && commas > 0) {
            dec = t.lastIndexOf('.') > t.lastIndexOf(',') ? '.' : ',';
            if (count(t, dec) > 1) {
                return Double.NaN;
            }
        } else if (dots + commas == 1) {
            char c = dots == 1 ? '.' : ',';
            int at = t.indexOf(c);
            if (t.length() - at - 1 != 3 || at == 0 || at > 3 || t.charAt(0) == '0') {
                dec = c;
            }
        }
        String whole = dec == 0 ? t : t.substring(0, t.indexOf(dec)), frac = dec == 0 ? "" : t.substring(t.indexOf(dec) + 1);
        if (whole.indexOf('.') >= 0 || whole.indexOf(',') >= 0) {   // groups: 1-3 digits, then 2 or 3, the last one 3
            String[] g = whole.split("[.,]", -1);
            for (int i = 0; i < g.length; i++) {
                if (g[i].isEmpty() || i == 0 && g[i].length() > 3 || i > 0 && i < g.length - 1 && g[i].length() != 3 && g[i].length() != 2
                        || i == g.length - 1 && g[i].length() != 3) {
                    return Double.NaN;   // a date, a version, an IP address
                }
            }
            whole = String.join("", g);
        }
        if (whole.isEmpty() || whole.length() > 14 || frac.length() > 8) {
            return Double.NaN;
        }
        try {
            return Double.parseDouble(frac.isEmpty() ? whole : whole + "." + frac);
        } catch (NumberFormatException e) {
            return Double.NaN;
        }
    }

    private static int count(String s, char c) {
        int n = 0;
        for (int i = 0; i < s.length(); i++) {
            n += s.charAt(i) == c ? 1 : 0;
        }
        return n;
    }

    /** a Chinese numeral (三千五百, 一萬二千, 壹拾貳萬參仟, 三千五), or NaN */
    private static double cjk(String s) {
        double total = 0, section = 0, digit = -1, lastUnit = 0;
        boolean any = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            int d = "零一二三四五六七八九".indexOf(c);
            if (d < 0) {
                d = "〇壹貳參肆伍陸柒捌玖".indexOf(c);
            }
            if (d < 0) {
                d = "〇壹贰叁肆伍陆柒捌玖".indexOf(c);
            }
            if (c == '兩' || c == '两') {
                d = 2;
            }
            if (d >= 0) {
                if (digit > 0) {
                    return Double.NaN;   // two digits in a row (a number read digit by digit): not an amount
                }
                digit = d;
                any = true;
                if (d == 0) {
                    lastUnit = 0;
                }
                continue;
            }
            double unit = c == '十' || c == '拾' ? 10 : c == '百' || c == '佰' ? 100 : c == '千' || c == '仟' ? 1000 : c == '萬' || c == '万' ? 1e4
                : c == '億' || c == '亿' ? 1e8 : 0;
            if (unit == 0) {
                return Double.NaN;
            }
            if (unit < 1e4) {
                if (digit < 0 && unit != 10) {
                    return Double.NaN;   // 百, 千 alone
                }
                section += (digit < 0 ? 1 : digit) * unit;
            } else {
                section += Math.max(digit, 0);
                if (section == 0) {
                    return Double.NaN;   // 萬 alone
                }
                total = (unit == 1e8 ? total + section : section) * unit + (unit == 1e8 ? 0 : total);
                section = 0;
            }
            digit = -1;
            lastUnit = unit;
            any = true;
        }
        if (digit > 0) {
            section += digit * (lastUnit >= 100 ? lastUnit / 10 : 1);   // 三千五 = 3500
        }
        return any ? total + section : Double.NaN;
    }

    // ---------------------------------------------------------------- currencies

    /** currency signs and codes (written before the number, the codes and names also after it) */
    private static final String CODE = "(?i:USD|EUR|JPY|TWD|NTD|CNY|RMB|HKD|GBP|SGD|KRW|AUD|CAD|CHF)";
    private static final String PRE = "(?:(?<![A-Za-z])(?:(?i:NT|US|HK|EUR|AU|CA)\\$|[ACS]\\$|" + CODE + "(?![A-Za-z])|NT(?=\\s?(?:[0-9]{2}|\ue001\ue001)))|(?<![A-Za-z])\\$|[€¥£₩]"
        + "|新[台臺][幣币]|[台臺][幣币]|美金|美元|日[圓幣币元円]|[歐欧][元円]|人民[幣币]|港[幣币元]|英[鎊镑]|[韓韩][元圜幣币]|[加澳][元幣币])";
    private static final String POST = "(?:(?i:(?:US|U\\.S\\.) ?dollars?|dollars?|bucks|euros?|yen|pounds?(?! ?(?:of|lbs?))|francs?)(?![A-Za-z])|" + CODE
        + "(?![A-Za-z])|[€£]|ユーロ|米?ドル|ウォン|円|美[元金]|日(?:[圓幣币円]|元(?!旦))|[歐欧]元|人民[幣币]|港[幣币元]|英[鎊镑]|[韓韩]元|[加澳]元|新?[台臺][幣币]"
        + "|塊[錢钱]?|块钱?|[元圓](?![件素組组形桌角滿满旦月宵大始年老氣气]))";

    /** the currency class of a sign, code or name */
    static String currency(String s) {
        String t = s == null ? "" : s.replace(" ", "").replace(".", "").toUpperCase(Locale.ROOT);
        if (t.isEmpty()) {
            return "";
        }
        if (t.equals("$") || t.startsWith("DOLLAR") || t.equals("BUCKS") || t.equals("ドル")) {
            return DOLLAR;
        }
        if (t.startsWith("NT") || t.equals("TWD") || t.contains("台") || t.contains("臺")) {
            return "TWD";
        }
        if (t.startsWith("US") || t.startsWith("美") || t.equals("米ドル")) {
            return "USD";
        }
        if (t.startsWith("EUR") || t.equals("€") || t.startsWith("歐") || t.startsWith("欧") || t.equals("ユーロ")) {
            return "EUR";
        }
        if (t.equals("JPY") || t.equals("YEN") || t.equals("円") || t.startsWith("日")) {
            return "JPY";
        }
        if (t.equals("¥")) {
            return YEN_SIGN;
        }
        if (t.equals("CNY") || t.equals("RMB") || t.startsWith("人民")) {
            return "CNY";
        }
        if (t.startsWith("HK") || t.startsWith("港")) {
            return "HKD";
        }
        if (t.equals("GBP") || t.equals("£") || t.startsWith("英") || t.startsWith("POUND")) {
            return "GBP";
        }
        if (t.equals("SGD") || t.equals("S$")) {
            return "SGD";
        }
        if (t.equals("KRW") || t.equals("₩") || t.startsWith("韓") || t.startsWith("韩") || t.equals("ウォン")) {
            return "KRW";
        }
        if (t.startsWith("AU") || t.equals("A$") || t.startsWith("澳")) {
            return "AUD";
        }
        if (t.startsWith("CA") || t.equals("C$") || t.startsWith("加")) {
            return "CAD";
        }
        if (t.equals("CHF") || t.startsWith("FRANC")) {
            return "CHF";
        }
        return YUAN;
    }

    /** true when an amount of this currency in a mail can be meant by the condition's currency (broader when not sure) */
    static boolean fits(String cond, String found) {
        if (cond.isEmpty() || cond.equals(found) || found.equals(ANY)) {
            return true;
        }
        if (found.equals(DOLLAR)) {
            return DOLLARS.contains(cond);
        }
        if (cond.equals(DOLLAR)) {
            return DOLLARS.contains(found);
        }
        if (found.equals(YUAN)) {
            return cond.equals("TWD") || cond.equals("CNY") || cond.equals("HKD");
        }
        if (found.equals(YEN_SIGN)) {
            return cond.equals("JPY") || cond.equals("CNY");
        }
        return cond.equals(YEN_SIGN) && (found.equals("JPY") || found.equals("CNY"));
    }

    // ---------------------------------------------------------------- 1. the condition in a sentence

    /** The condition a sentence has, and the sentence without it. */
    static final class Said {
        final Cond cond;
        /** the sentence without the condition's words */
        final String rest;
        /** the words taken out, for the hint */
        final String words;

        Said(Cond cond, String rest, String words) {
            this.cond = cond;
            this.rest = rest;
            this.words = words;
        }
    }

    /** the start of a number right after a currency sign is allowed although a letter is before it (EUR3000) */
    private static String amt(String n) {
        String start = n.equals("1") ? "(?<![A-Za-z0-9/#\ue001-])(?<!\ue001[.,])" : "";   // the second number of a range follows what joins it
        return "(?:(?<c" + n + ">" + PRE + ")\\s?(?<n" + n + ">" + NUM + ")|" + start + "(?<m" + n + ">" + NUM + "))(?:\\s?(?<u" + n + ">" + POST + "))?";
    }

    private static final String GTE_PRE = "(?<![不未])[滿满](?=\\s?\ue001)|大於等於|大于等于|大於或等於|至少|最少|下限|最低|起碼|不少於|不少于|不低於|不低于|不小於|不小于|少なくとも|(?i:at least|no less than|not less than|a minimum of|minimum of|minimum|min\\.)(?![a-z])|>=|≥|≧|=>";
    private static final String LTE_PRE = "小於等於|小于等于|小於或等於|(?<!有)沒有超過|(?<!有)没有超过|(?<!有)沒超過|不超過|不超过|未超過|未超过|不高於|不高于|不多於|不多于|不大於|不大于|上限|至多|最多|最高|最大|(?i:at most|no more than|not more than|not over|up to|a maximum of|maximum of|maximum|max\\.)(?![a-z])|<=|≤|≦|=<";
    private static final String GT_PRE = "逾|超過|超过|高於|高于|大於|大于|多於|多于|超出|(?i:over|above|more than|greater than|higher than|larger than|bigger than|exceeding|exceeds|exceed|in excess of|north of)(?![a-z])|>";
    private static final String LT_PRE = "低於|低于|小於|小于|少於|少于|不到|不足|未達|未达|不滿|不满|未滿|未满|未満|(?i:under|below|less than|lower than|cheaper than|smaller than|fewer than)(?![a-z])|<";
    private static final String APPROX_PRE = "(?<![合契預预公條条節节特簽签])[約约]|大[約约]|大概|差不多|およそ|おおよそ|(?i:around|about|approximately|approx\\.?|roughly|circa|ca\\.)(?![a-z])|[~≈]";
    private static final String GTE_POST = "(?:\\s?[(（]?\\s?含\\s?[)）]?\\s?)?及?以上|起跳|起(?![來来始])|或以上|或更多|往上|(?i:or more|or above|or higher|or over|and up|and above|and more|and over|upwards?|\\+)(?![A-Za-z])|\\+";
    private static final String LTE_POST = "を超えない|(?:\\s?[(（]?\\s?含\\s?[)）]?\\s?)?及?以下|或以下|以內|以内|之內|之内|まで|(?i:or less|or below|or lower|or under|and below|and under|max)(?![A-Za-z])";
    private static final String GT_POST = "を超える|を超えた|を超え|超え|を上回る|より高い|より多い|より大きい|超過|超过|超(?![過过])";
    private static final String LT_POST = "未満|未滿|未满|に満たない|を下回る|より安い|より少ない|より低い|より小さい";
    private static final String APPROX_POST = "左右|上下|前後|前后|くらい|ぐらい|程度|ほど";

    private static final Pattern BEFORE = Pattern.compile("(?:(?<gte>" + GTE_PRE + ")|(?<lte>" + LTE_PRE + ")|(?<gt>" + GT_PRE + ")|(?<lt>" + LT_PRE
        + ")|(?<ap>" + APPROX_PRE + "))\\s?[:：]?\\s?" + amt("1") + "(?:\\s?(?:或以上|以上|以下|以內|以内|左右))?");
    private static final Pattern AFTER = Pattern.compile(amt("1") + "\\s?(?:(?<gte>" + GTE_POST + ")|(?<lte>" + LTE_POST + ")|(?<gt>" + GT_POST + ")|(?<lt>" + LT_POST
        + ")|(?<ap>" + APPROX_POST + "))");
    private static final Pattern RANGE = Pattern.compile("(?:(?<b>介於|介于|從|从|(?i:between|from)(?![a-z]))\\s?)?" + amt("1")
        + "\\s?(?<s>[~～〜‐-―-]|到|至|和|與|与|跟|から|以上\\s?[、,，]?\\s?|(?i:to|and)(?![a-z]))\\s?" + amt("2") + "\\s?(?<e>之間|之间|以下|未満|未滿|以內|以内|の間|まで)?");
    /** an amount word right before the condition (with what joins it): evidence, and taken out with it */
    private static final Pattern LEAD = Pattern.compile("(?:(?i:\\b(?:amounts|amount|totals|total|prices|price|costs|cost|value|sum|worth)(?: of| is| was| at| that is| between| from|))|(?:總|总)?(?:金額|金额)|總額|总额|總價|总价|總計|总计|價格|价格|價錢|价钱|費用|费用|総額|合計|料金|価格)\\s?(?:在|為|为|是|が|は|約|:|：)?\\s?$");
    private static final Pattern LEAD_WITH = Pattern.compile("(?i)\\b(?:with|for|of|at|worth|has|have) (?:a |an |the |)(?:total |)$");
    /** an amount word right after the condition: 「10 萬以上金額的合約」 */
    private static final Pattern TRAIL = Pattern.compile("^\\s?的?(?:金額|金额|總額|总额|總價|总价|価格|料金)");
    /** a thing that is counted right after the number or the condition: a count, never an amount */
    private static final Pattern COUNTED = Pattern.compile("^\\s?(?:[天日週周月年封件個个人名台套次頁页張张份位組组成倍樓楼階层層期號号版倍度歳歲回本枚位筆笔點点時时分秒種种項项級级寸吋坪]|小時|小时|ヶ月|か月|個月|分鐘|分钟|公[斤里尺分]|授權|授权|版本|ライセンス|ユーザー|ページ|"
        + "[%％‰]|(?i:[KMGT]i?B|[KMG]?W|Hz|[KMGT]bps|MHz|GHz|kg|km|cm|mm|px|pt|days?|hours?|hrs?|weeks?|months?|years?|yrs?|minutes?|mins?|seconds?|licen[cs]es?|users?|seats?|people|persons?|"
        + "e?mails?|messages?|pages?|items?|times?|units?|pcs|pieces?|percent|points?|versions?|attachments?|files?|discount|off)(?![A-Za-z]))");

    /** full-width digits, letters and signs as ASCII, one character each (positions stay those of the sentence) */
    static String narrow(String s) {
        StringBuilder b = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            b.append(c >= '\uff01' && c <= '\uff5e' && c != '\uff5e' ? (char) (c - 0xfee0) : c == '\u3000' ? ' ' : c == '\uffe5' ? '¥' : c == '\uffe1' ? '£' : c);
        }
        return b.toString();
    }

    /** an "or" right before or after the condition: it is one of two alternatives, so it must not narrow the search */
    private static final Pattern OR_BEFORE = Pattern.compile("(?:或|或是|或者|還是|还是|か|または|もしくは|(?i:\\bor))\\s?$");
    private static final Pattern OR_AFTER = Pattern.compile("^\\s?(?:的信|的郵件|的邮件|的|のメール|)\\s?(?:或|還是|还是|または|もしくは|か(?!ら)|(?i:or\\b))");
    /** the condition is what the request leaves out */
    private static final Pattern NOT_BEFORE = Pattern.compile("(?:(?:排除|不要|除了|不包括|去掉|過濾|过滤|不含(?![稅税運运]))[^,，。;；\\s]{0,10}|(?i:\\b(?:except|excluding|without|but not)\\b[^,.;]{0,16}|\\b(?:not|no)))\\s?$");
    private static final Pattern NOT_AFTER = Pattern.compile("^\\s?(?:(?:[をはの][^\\s、。]{0,8})?(?:を|は)?(?:除く|除いて|除外|以外|排除)|(?:では|じゃ|で)(?:は)?な(?:い|く|かった)|て?い?な(?:い|く|かった)|(?:と|とは)限らない|ません|(?:は|のは)?不要|ではありません|ことは?(?:ない|ありません)|になっていない)"
        // what is wanted ends here: 「3000 元以上的發票不要」; 「3000 元以上的發票，不要報價單」 leaves out something else
        + "|^\\s?的?[^\\s,，。;；]{0,6}?都?(?:不要|除外|排除|不用|不需要)(?=$|[\\s,，。;；])");
    /** a negation right before the condition (不是, 不會, 沒有, not, never, don't): it would be the opposite, so it is not applied */
    private static final Pattern NEGATED = Pattern.compile("(?:不|(?<!有)[沒没]有|(?<!有)[沒没]|未|非|(?<!有)[無无]|(?<![特個个分類类幣币級级區区性差])[別别]|勿)"
        + "(?:會|会|得|應|应|是|要|用|必|曾|算|可以|可|能夠|能够|能|)\\s?$");
    private static final Pattern NEGATED_EN = Pattern.compile("(?i)(?:\\b(?:not|never|nor|cannot|without|hardly|nothing|none|neither|other than|other than those|other than the ones|other than mails|other than invoices)|n['\u2019]t)"
        + "(?: be| to| been| ever| going to| have| worth| get| go| goes| going| went){0,2}\\s?$");

    private static boolean negated(String before) {
        return NEGATED.matcher(before).find() || NEGATED_EN.matcher(before).find();
    }
    /** the first of two limits, the currency only with the second: "more than 3000 but less than 5000 EUR", "over 3000, under 5000 EUR" */
    private static final Pattern FIRST_HALF = Pattern.compile("(?:(?<gte>" + GTE_PRE + ")|(?<lte>" + LTE_PRE + ")|(?<gt>" + GT_PRE + ")|(?<lt>" + LT_PRE + "))\\s?(?<n>" + NUM
        + ")\\s?(?:[,，、] ?but|[,，、] ?and|[,，、]但是|[,，、]但|[,，、]且|[,，、]|但是|但|且|而且|又|並且|并且|並|并|(?i:and|but))\\s?$");
    private static final Pattern JOINS = Pattern.compile("\\s?[,，、]?\\s?(?:但是?|且|而且|又|並且?|并且?|(?i:and|but))?\\s?(?:是|也)?\\s?");
    /** "mail about 3000 EUR": the topic, not a rough amount */
    private static final Pattern TOPIC = Pattern.compile("(?i)\\b(?:e?mails?|messages?|threads?|something)\\s?$");
    /** a product name with a number: Windows NT 4.0, AutoCAD (CAD 2024) */
    private static final Pattern WEAK_CODE = Pattern.compile("(?i)NT|CAD");

    /** one condition found: where it is in the sentence, and the condition */
    private static final class Span {
        final int start, end;
        final Cond cond;

        Span(int start, int end, Cond cond) {
            this.start = start;
            this.end = end;
            this.cond = cond;
        }
    }

    /**
     * The amount condition of a sentence, or null when it has none. A number with a comparison counts only with a currency, a
     * unit or an amount word next to it; what is counted (3 天, 100 licenses, 80%), a version, a year or a product number never
     * does. Two conditions that make a range are one. Said.cond is null when a condition is there but must not narrow the
     * search: next to an "or", left out by the request, or two conditions that make no range.
     */
    static Said condition(String sentence) {
        if (sentence == null || sentence.isEmpty()) {
            return null;
        }
        String raw = sentence.length() > SearchCriteria.MAX_TEXT ? sentence.substring(0, SearchCriteria.MAX_TEXT) : sentence;
        StringBuilder s = new StringBuilder(narrow(raw));
        List<Span> found = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            Span x = find(s.toString());
            if (x == null) {
                break;
            }
            found.add(x);
            for (int k = x.start; k < x.end; k++) {
                s.setCharAt(k, '\u0001');   // taken: positions stay those of the sentence
            }
        }
        if (found.isEmpty()) {
            return null;
        }
        found.sort((a, b) -> Integer.compare(a.start, b.start));
        String n = narrow(raw);
        if (found.size() == 1) {   // "over 3000, under 5000 EUR", "more than 3000 but less than 5000 EUR": the currency is written once
            Span b = found.get(0);
            Matcher f = FIRST_HALF.matcher(marked(n.substring(0, b.start)));
            if (b.cond.op != Op.BETWEEN && f.find()) {
                double v = value(n.substring(f.start("n"), f.end("n")));
                Op op = f.group("gte") != null ? Op.GTE : f.group("gt") != null ? Op.GT : f.group("lte") != null ? Op.LTE : Op.LT;
                if (v >= 0 && v <= MAX_VALUE) {
                    found.add(0, new Span(f.start(), f.end("n"), new Cond(op, v, 0, b.cond.currency)));
                }
            }
        }
        Cond cond = found.size() == 1 ? found.get(0).cond : null;
        List<int[]> cut = new ArrayList<>();
        for (Span x : found) {
            cut.add(new int[] { x.start, x.end });
        }
        if (found.size() == 2) {
            Span a = found.get(0), b = found.get(1);
            if (JOINS.matcher(n.substring(a.end, b.start)).matches()) {
                cond = joined(a.cond, b.cond);
                cut = new ArrayList<>(List.of(new int[] { a.start, b.end }));
            }
        }
        for (Span x : found) {
            String before = n.substring(0, x.start), after = n.substring(x.end);
            if (OR_BEFORE.matcher(before).find() || OR_AFTER.matcher(after).find() || NOT_BEFORE.matcher(before).find() || NOT_AFTER.matcher(after).find()
                    || negated(before)) {
                cond = null;
            }
        }
        StringBuilder rest = new StringBuilder(raw), words = new StringBuilder();
        for (int i = cut.size() - 1; i >= 0; i--) {
            words.insert(0, (words.length() == 0 ? "" : ", ")).insert(0, raw.substring(cut.get(i)[0], cut.get(i)[1]).trim());
            rest.replace(cut.get(i)[0], cut.get(i)[1], " ");
        }
        return new Said(cond, rest.toString().replaceAll("\\s{2,}", " ").trim(), words.length() > 60 ? words.substring(0, 60) : words.toString());
    }

    /** a lower and an upper limit as one range, or null */
    private static Cond joined(Cond a, Cond b) {
        boolean lowA = a.op == Op.GTE || a.op == Op.GT, lowB = b.op == Op.GTE || b.op == Op.GT, upA = a.op == Op.LTE || a.op == Op.LT, upB = b.op == Op.LTE || b.op == Op.LT;
        Cond lo = lowA && upB ? a : lowB && upA ? b : null, hi = lo == a ? b : a;
        if (lo == null || lo.value > hi.value || !lo.currency.isEmpty() && !hi.currency.isEmpty() && !lo.currency.equals(hi.currency)) {
            return null;
        }
        return new Cond(Op.BETWEEN, lo.value, hi.value, lo.currency.isEmpty() ? hi.currency : lo.currency);
    }

    private static Span find(String s) {
        String marks = marked(s);
        for (int i = 0; i < 3; i++) {
            Matcher m = (i == 0 ? RANGE : i == 1 ? BEFORE : AFTER).matcher(marks);
            int from = 0;
            for (int n = 0; n < 12 && from <= s.length() && m.find(from); n++) {
                from = m.start() + 1;
                Cond c = i == 0 ? range(m, s) : single(m, s);
                if (c == null) {
                    continue;
                }
                int start = m.start();
                String head = s.substring(Math.max(0, start - 40), start);
                Matcher lead = LEAD.matcher(head);
                boolean led = lead.find();
                String after = s.substring(m.end(), Math.min(s.length(), m.end() + 24));
                Matcher trail = TRAIL.matcher(after);
                boolean trailed = trail.find();
                boolean marked = marked(m, "1") || i == 0 && marked(m, "2");
                boolean counted = COUNTED.matcher(after).find() || VERSION.matcher(after).find();
                if (!marked && !led && !trailed || !marked && counted || !marked && countedInside(m, i == 0)) {
                    continue;
                }
                if (!marked && i == 0 && m.group("s").matches("[-‐-―]") && m.group("b") == null && !led) {
                    continue;
                }
                String code = m.group("c1");
                if (code != null && m.group("u1") == null && WEAK_CODE.matcher(code).matches() && (counted || c.value < 100 || head.matches("(?i).*\\b(?:windows|auto)\\s?$"))) {
                    continue;
                }
                if (!marked && (i == 0 || c.op == Op.APPROX ? timeOrCount(c, after) : TIME_AFTER.matcher(after).find() && c.value < 100)) {
                    continue;   // 「費用 2023-2025」, "total from 1 to 5 March", "the price of about 20 servers"
                }
                if (c.op == Op.APPROX && TOPIC.matcher(head).find()) {
                    continue;
                }
                if (led) {
                    Matcher with = LEAD_WITH.matcher(head.substring(0, lead.start()));   // "with a total over ...": taken out, too
                    start = start - head.length() + (with.find() ? with.start() : lead.start());
                }
                return new Span(start, m.end() + (trailed ? trail.end() : 0), c);
            }
        }
        return null;
    }

    private static final Pattern TIME_AFTER = Pattern.compile("^\\s?(?::[0-9]|之前|以前|之後|以後|[季月日號号點点時时]|(?i:[ap]\\.?m\\b|o'clock|jan|feb|mar|apr|may\\b|june?\\b|july?\\b|aug|sep|oct|nov|dec))|^\\s(?i:[a-z]{2,20}s)\\b");

    /** a range or "about" with only an amount word as evidence: years, small numbers, a time or counted things are no amount */
    private static boolean timeOrCount(Cond c, String after) {
        double hi = Math.max(c.value, c.value2), lo = c.op == Op.BETWEEN ? c.value : hi;
        return hi < 100 || lo >= 1900 && hi <= 2100 || TIME_AFTER.matcher(after).find();
    }

    private static final Pattern VERSION = Pattern.compile("^\\s?的?版");

    private static boolean marked(Matcher m, String n) {
        return m.group("c" + n) != null || m.group("u" + n) != null;
    }

    /** the text right after the (first) number is a counted thing: 「3 天到 5 天」 */
    private static boolean countedInside(Matcher m, boolean range) {
        String num = m.group("n1") != null ? m.group("n1") : m.group("m1");
        return range && num != null && COUNTED.matcher(m.group("s")).find();
    }

    private static String numOf(Matcher m, String n, String s) {
        String g = m.group("n" + n) != null ? "n" + n : "m" + n;
        return s.substring(m.start(g), m.end(g));
    }

    private static String curOf(Matcher m, String n) {
        String u = currency(m.group("u" + n)), c = currency(m.group("c" + n));
        String r = c.isEmpty() || (c.equals(DOLLAR) && !u.isEmpty() && !u.equals(YUAN)) ? u : c;
        return r.equals(YUAN) ? "" : r;   // 元 alone: any currency
    }

    private static Cond single(Matcher m, String s) {
        double v = value(numOf(m, "1", s));
        if (!(v >= 0 && v <= MAX_VALUE)) {
            return null;
        }
        Op op = m.group("gte") != null ? Op.GTE : m.group("lte") != null ? Op.LTE : m.group("gt") != null ? Op.GT : m.group("lt") != null ? Op.LT : Op.APPROX;
        return new Cond(op, v, 0, curOf(m, "1"));
    }

    private static Cond range(Matcher m, String s) {
        String a = numOf(m, "1", s), b = numOf(m, "2", s), sep = m.group("s"), end = m.group("e");
        boolean joined = sep.matches("(?i)和|與|与|跟|and");
        if (joined && m.group("b") == null && !("之間".equals(end) || "之间".equals(end) || "の間".equals(end))) {
            return null;   // 「3000 元和 5000 元」: two amounts, not a range
        }
        if (sep.startsWith("以上") && (end == null || !(end.equals("以下") || end.equals("未満") || end.equals("未滿") || end.equals("以內") || end.equals("以内")))) {
            return null;
        }
        double x = value(a), y = value(b);
        if (!(x >= 0 && y >= 0 && x <= MAX_VALUE && y <= MAX_VALUE)) {
            return null;
        }
        double plain = plainScale(a), scaled = plainScale(b);
        if (plain == 1 && scaled > 1 && x < 1000 && x <= y / scaled) {
            x *= scaled;   // 「3 到 5 萬」, 1〜3万円: the scale is written once
        }
        String c1 = curOf(m, "1"), c2 = curOf(m, "2");
        return new Cond(Op.BETWEEN, x, y, c1.isEmpty() ? c2 : c1);
    }

    /** the scale written after the digits of a number (5 萬: 10000), 1 without one */
    private static double plainScale(String n) {
        String t = n.trim();
        double v = value(t);
        if (t.isEmpty()) {
            return 1;
        }
        if (t.charAt(0) >= '0' && t.charAt(0) <= '9') {
            double d = value(t.replaceAll("[^0-9.,' \u2019\u00a0\u2009\u202f].*$", ""));
            return d > 0 && v > d ? v / d : 1;
        }
        return t.length() == 2 && "千仟萬万億亿百".indexOf(t.charAt(1)) >= 0 ? v / Math.max(1, value(t.substring(0, 1))) : 1;
    }

    private static final Pattern ANY_NUM = Pattern.compile(NUM);   // on the marked text
    private static final Pattern MONEY_WORD = Pattern.compile(PRE + "|" + POST + "|(?:金額|金额|總額|总额|總價|总价|價格|价格|價錢|費用|费用|総額|料金|価格|塊|块)|(?i:\\b(?:amount|total|price|cost|worth)\\b)");

    /** a comparison in words the patterns above do not know, too (多塊, 破, 上回る, top, in excess) */
    private static final Pattern UP = Pattern.compile("以上|超|大於|大于|高於|高于|多於|多于|多[塊块元]|破\\s?(?=[0-9]|[" + CJK_DIGITS + "])|逾|(?<![不未])[滿满]\\s?(?=[0-9])|(?<=[元塊块0-9])起|往上|至少|最[少低]|上回|高い|多い|強|オーバー"
        + "|(?i:\\b(?:over|above|more|greater|higher|exceed\\w*|excess|beyond|top|tops|topping|topped|north|least|minimum|min|upwards?)\\b)|(?<=[0-9])\\s?\\+|[>≥≧]");
    private static final Pattern DOWN = Pattern.compile("以下|以內|以内|小於|小于|低於|低于|少於|少于|不到|不足|[不未][滿满]|未満|最[多高大]|下回|安い|少ない|弱|(?i:\\b(?:under|below|less|lower|cheaper|south|most|maximum|max|within|cap(?:ped)?)\\b)|[<≤≦]");
    private static final Pattern BETWEEN_WORD = Pattern.compile("介於|介于|之間|之间|(?i:\\bbetween\\b)");
    private static final Pattern EXCHANGE = Pattern.compile("匯率|汇率|為替|(?i:exchange rate)");

    /** 1.2.3: whether the AI step should be asked for an amount condition: a number and a currency, unit or amount word are there */
    static boolean mayHave(String sentence) {
        String s = narrow(sentence == null ? "" : sentence);
        return MONEY_WORD.matcher(s).find() && (UP.matcher(s).find() || DOWN.matcher(s).find() || BETWEEN_WORD.matcher(s).find()) && !EXCHANGE.matcher(s).find()
            && !numbers(s).isEmpty();
    }

    private static final List<String> WORDS = Arrays.asList("one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten", "twenty", "thirty", "forty", "fifty");
    /** a number of the sentence with this value stands there as an amount, not negated, not excluded, not next to an "or" */
    private static boolean bornOut(String s, double v, boolean range) {
        for (Pattern p : new Pattern[] { ANY_NUM, WORD_NUM }) {
            Matcher m = p.matcher(p == ANY_NUM ? marked(s) : s);
            for (int n = 0; n < 40 && m.find(); n++) {
                double x = p == ANY_NUM ? value(s.substring(m.start(), m.end())) : wordValue(m);
                if (x != v) {
                    continue;
                }
                String before = s.substring(0, m.start()), after = s.substring(m.end()), near = after.substring(0, Math.min(after.length(), 16));
                String head = before.substring(Math.max(0, before.length() - 30));
                boolean money = MONEY_AFTER.matcher(after).find() || MONEY_BEFORE.matcher(head).find();
                if ((money || range && MONEY_WORD.matcher(near).find()) && !COUNTED.matcher(after).find() && !NOT_BEFORE.matcher(before).find() && !negated(before)
                        && !NEGATED_NEAR.matcher(near).find() && !OR_BEFORE.matcher(before).find()) {
                    return true;
                }
            }
        }
        return false;
    }

    private static double wordValue(Matcher w) {
        int at = WORDS.indexOf(w.group(1).toLowerCase(Locale.ROOT));
        String u = w.group(2).toLowerCase(Locale.ROOT);
        return (at < 0 ? 1.0 : at < 10 ? at + 1.0 : (at - 8) * 10.0) * (u.equals("hundred") ? 100 : u.equals("thousand") ? 1000 : 1e6);
    }

    private static final Pattern WORD_NUM = Pattern.compile("(?i)\\b(a|" + String.join("|", WORDS) + ") (hundred|thousand|million)\\b");

    private static final Pattern YEAR_CUR = Pattern.compile("(?:" + PRE + ")\\s?$");
    private static final Pattern VERSION_NUM = Pattern.compile("^\\s?(?:以上|以降|以後|or (?:above|later))?\\s?的?版");

    /** the values of the numbers of a sentence, counts and versions left out */
    static Set<Double> numbers(String sentence) {
        Set<Double> out = new HashSet<>();
        String s = narrow(sentence == null ? "" : sentence);
        Matcher w = WORD_NUM.matcher(s);
        while (w.find() && out.size() < 10) {   // three thousand euros
            out.add(wordValue(w));
        }
        Matcher m = ANY_NUM.matcher(marked(s));
        while (m.find() && out.size() < 40) {
            String num = s.substring(m.start(), m.end());
            double v = value(num);
            String after = s.substring(m.end(), Math.min(s.length(), m.end() + 12));
            boolean year = num.matches("(?:19|20)[0-9]{2}") && !MONEY_AFTER.matcher(after).find() && !YEAR_CUR.matcher(s.substring(Math.max(0, m.start() - 6), m.start())).find();
            if (v > 0 && !year && !(m.start() > 1 && s.charAt(m.start() - 1) == ':' && Character.isDigit(s.charAt(m.start() - 2))) && !(v < 100 && TIME_AFTER.matcher(after).find()) && !COUNTED.matcher(after).find() && !VERSION_NUM.matcher(after).find()) {
                out.add(v);
            }
        }
        return out;
    }

    private static final Pattern MONEY_AFTER = Pattern.compile("^\\s?(?:[多幾几來来餘余+]\\s?)?(?:" + POST + "|[塊块])");
    private static final Pattern MONEY_BEFORE = Pattern.compile("(?:" + PRE + "\\s?|(?:金額|金额|總額|总额|總價|总价|價格|价格|價錢|費用|费用|総額|料金|価格|(?i:\\b(?:amounts?|totals?|prices?|costs?|worth)\\b))[^0-9,，。]{0,12})$");
    private static final Pattern NEGATED_NEAR = Pattern.compile("らない|えない|てない|でない|ではな|じゃな|ません|除く|以外|除外|排除");

    /**
     * The AI's condition, or null unless the sentence bears it out: its numbers are there and written as money (a currency or an
     * amount word next to them), a comparison of the same direction is there, and nothing next to them negates or excludes it
     * or makes it one of two alternatives.
     */
    static Cond checked(Cond c, String sentence) {
        if (c == null || !mayHave(sentence)) {
            return null;
        }
        String t = narrow(sentence);
        boolean up = UP.matcher(t).find(), down = DOWN.matcher(t).find();
        if ((c.op == Op.GTE || c.op == Op.GT) && down || (c.op == Op.LTE || c.op == Op.LT) && up) {
            return null;
        }
        for (double v : c.op == Op.BETWEEN ? new double[] { c.value, c.value2 } : new double[] { c.value }) {
            if (!bornOut(t, v, c.op == Op.BETWEEN)) {
                return null;
            }
        }
        if (c.currency.isEmpty()) {
            return c;
        }
        String s = narrow(sentence);
        Matcher m = Pattern.compile(PRE + "|" + POST).matcher(s);
        while (m.find()) {
            if (currency(m.group()).equals(c.currency)) {
                return c;
            }
        }
        return new Cond(c.op, c.value, c.value2, "");   // a currency the sentence does not name: any currency
    }

    // ---------------------------------------------------------------- 2. the amounts of a mail

    static final class Found {
        final String currency;
        final double value;
        /** next to a label such as Total or 合計 */
        final boolean total;
        /** false: the text can be read in another way (「100234 EUR 300」, 單位：千元): never decides alone */
        final boolean sure;

        Found(String currency, double value, boolean total, boolean sure) {
            this.currency = currency;
            this.value = value;
            this.total = total;
            this.sure = sure;
        }
    }

    private static final String LABEL = "(?:(?i:\\b(?:grand total|total amount|total due|amount due|balance due|amount payable|order total|total|gesamtbetrag|gesamt|montant total)\\b)"
        + "(?!\\s(?:savings?|saved|discounts?|items?|quantity|qty|pages?|hours?|days?))|[總总合][計计]金?[額额]?|[總总]金?[額额]|[總总][價价]|[應应]付金?[額额]?|ご?請求金?額|お支払い?金額)";
    private static final Pattern TOKEN = Pattern.compile("(?<l>" + LABEL + ")|(?<p>" + PRE + ")|(?<q>" + POST + ")");
    private static final Pattern IN_PARENS = Pattern.compile("\\([^()\\n]{0,24}\\)");
    private static final Pattern WITH_TAX = Pattern.compile("(?i)(?:including|inclusive|incl|excluding|exclusive|excl|inkl|zzgl)\\.? ?(?:of |)(?:vat|taxes|tax|mwst|gst|)|(?:含|未含|未|不含)[稅税]");
    private static final Pattern ONLY_GAP = Pattern.compile("[\\s\u00a0\u2009\u202f:|=.]{0,14}");

    /** only white space, a colon, a cell border, something in parentheses or "incl. VAT" between a label and its number */
    private static boolean labelGap(String gap) {
        return ONLY_GAP.matcher(WITH_TAX.matcher(IN_PARENS.matcher(gap).replaceAll(" ")).replaceFirst(" ")).matches();
    }
    /** the capital of a company in its footer: not an amount of the mail */
    private static final Pattern CAPITAL = Pattern.compile("(?i)(?:資本[額金]|资本[额金]|stammkapital|grundkapital|share capital|capital social)[^0-9\\n]{0,14}$");
    /** an exchange rate: not an amount either */
    private static final Pattern RATE_WORD = Pattern.compile("(?i)(?:匯率|汇率|為替|exchange rate|wechselkurs)[^0-9\\n]{0,14}$");
    /** a limit of liability, a late fee: read, but never deciding */
    private static final Pattern ASIDE = Pattern.compile("(?i)(?:\\bliab(?:le|ility)\\b|\\blate (?:payment )?(?:fee|charge)|\\bpenalty\\b|滯納金|滞納金|滞纳金|逾期(?:費|费|利息)|違約金|违约金|mahngebühr|賠償(?:上限|責任)|赔偿(?:上限|责任))[^\\n]{0,40}$");
    private static final Pattern UNIT = Pattern.compile("(?:單位|单位|単位)[ \u00a0]?[:：][ \u00a0]?(?:新?[台臺][幣币])?[百千仟萬万億亿]|(?i:in thousands|in millions|in tsd|in TEUR)");

    private static final class Tok {
        final int start, end;
        final String cur;      // a currency's class, else null
        final double value;    // a number, else NaN
        final boolean money;   // written like money: decimals or thousands separators, or a scale
        final boolean before, after;   // a currency that may stand before / after its number
        String got;            // the currency a number was given
        boolean total, unsure;

        Tok(int start, int end, String cur, double value, boolean money, boolean before, boolean after) {
            this.start = start;
            this.end = end;
            this.cur = cur;
            this.value = value;
            this.money = money;
            this.before = before;
            this.after = after;
        }
    }

    /** written like money: thousands separators, two decimals or a scale */
    private static boolean moneyLike(String n) {
        int last = -1;
        for (int i = 0; i < n.length(); i++) {
            char c = n.charAt(i);
            if (c < '0' || c > '9') {
                if (!separator(c) && !Character.isSpaceChar(c)) {
                    return true;
                }
                last = i;
            }
        }
        int tail = n.length() - last - 1;
        return last > 0 && (tail == 2 || tail == 3);
    }

    private static final Pattern ALSO_POST = Pattern.compile(POST);

    static List<Found> inText(String text) {
        return inText(text, new boolean[1]);
    }

    /**
     * The amounts written in a text, in one pass. What looks like money but is not certain (no currency next to it, a limit of
     * liability, 「100234 EUR 300」) is kept as not sure: it can make a mail unclear, never a match or no match.
     * @param cut  out: the text has more than is read
     */
    static List<Found> inText(String text, boolean[] cut) {
        List<Found> out = new ArrayList<>();
        if (text == null || text.isEmpty()) {
            return out;
        }
        String s = narrow(text);
        boolean unit = UNIT.matcher(s).find();
        List<Tok> toks = new ArrayList<>();
        List<int[]> labels = new ArrayList<>();
        Matcher m = TOKEN.matcher(s).useTransparentBounds(true);
        int lastCurEnd = -1, len = s.length();
        for (int at = 0; at < len;) {
            if (toks.size() >= MAX_TOKENS) {
                cut[0] = true;
                break;
            }
            char first = s.charAt(at);
            // a number is read by the scanner; the token pattern is tried only where a token can start
            int numEnd = numberEnd(s, at);
            if (numEnd == at && (STARTS.indexOf(first) < 0 && !(asciiLetter(first) && (at == 0 || !asciiLetter(s.charAt(at - 1)) || lastCurEnd == at))
                    || !m.region(at, len).lookingAt())) {
                at++;
                continue;
            }
            int start = at, end = numEnd > at ? numEnd : m.end();
            at = Math.max(at + 1, end);
            if (numEnd > start) {
                char b = start == 0 ? ' ' : s.charAt(start - 1), a = end < s.length() ? s.charAt(end) : ' ';
                String n = s.substring(start, end);
                boolean digits = n.charAt(0) >= '0' && n.charAt(0) <= '9';
                boolean glued = start != lastCurEnd && (digits ? asciiWord(b) || b == '/' || b == '#' || b == '.' || b == ',' || b == '-' && start > 1 && asciiWord(s.charAt(start - 2))
                    : Character.isIdeographic(b) && n.length() < 2);
                double v = value(n);
                boolean word = digits && asciiWord(a) && !currencyAt(s, end);   // 5,000each
                if (glued || a == '%' || a == '/' && end + 1 < len && Character.isDigit(s.charAt(end + 1)) || word && start != lastCurEnd || !(v >= 0 && v <= MAX_VALUE)
                        || !digits && n.length() < 2) {
                    continue;
                }
                Tok t = new Tok(start, end, null, v, !digits || moneyLike(n), false, false);
                t.unsure = word;
                toks.add(t);
            } else if (m.group("l") != null) {
                if (labels.size() < MAX_LABELS) {
                    labels.add(new int[] { m.start(), m.end() });
                } else {
                    cut[0] = true;
                }
            } else {
                boolean pre = m.group("p") != null;
                String w = m.group();
                toks.add(new Tok(m.start(), m.end(), currency(w), Double.NaN, false, pre, !pre || ALSO_POST.matcher(w).matches()));
                lastCurEnd = m.end();
            }
        }
        boolean onlyAfter = false, onlyBefore = false;   // how this text writes its currency codes
        for (int i = 0; i < toks.size(); i++) {
            Tok t = toks.get(i);
            if (t.cur != null && t.before && t.after) {
                boolean r = pairs(s, t, i + 1 < toks.size() ? toks.get(i + 1) : null), l = pairs(s, i > 0 ? toks.get(i - 1) : null, t);
                onlyBefore |= r && !l;
                onlyAfter |= l && !r;
            }
        }
        for (int i = 0; i < toks.size(); i++) {
            Tok t = toks.get(i);
            if (t.cur == null) {
                continue;
            }
            Tok right = t.before && pairs(s, t, i + 1 < toks.size() ? toks.get(i + 1) : null) ? toks.get(i + 1) : null;
            Tok left = t.after && pairs(s, i > 0 ? toks.get(i - 1) : null, t) ? toks.get(i - 1) : null;
            if (left != null && right != null && left.money == right.money && !left.money) {
                (onlyAfter && !onlyBefore ? right : left).unsure = true;   // neither is written like money: the other one is less likely
            } else if (left != null && right != null && left.money != right.money) {
                if (left.money) {
                    right = null;
                } else {
                    left = null;
                }
            }
            for (Tok n : new Tok[] { left, right }) {
                if (n != null && (n.got == null || vague(n.got) && !vague(t.cur))) {
                    n.got = t.cur;
                }
            }
        }
        Set<String> named = new HashSet<>();   // the currencies the text names, vague ones left out when a definite one is there
        for (Tok t : toks) {
            if (t.cur != null) {
                named.add(t.cur);
            }
        }
        String only = named.size() == 1 ? named.iterator().next() : "";
        for (int[] l : labels) {
            int until = l[1], far = Math.min(s.length(), l[1] + 80);   // to the end of the line, at most 80 characters
            while (until < far && s.charAt(until) != '\n') {
                until++;
            }
            Tok best = null;
            for (int i = first(toks, l[1]); i < toks.size() && toks.get(i).start < until; i++) {   // on the label's line: the first amount with a currency
                Tok t = toks.get(i);
                if (t.cur == null && t.got != null && !t.unsure) {
                    best = t;
                    break;
                }
            }
            int i = first(toks, l[1]);
            if (best == null && i < toks.size() && toks.get(i).cur == null && toks.get(i).start < until) {   // else a number right after it that looks like money
                Tok t = toks.get(i);
                String gap = s.substring(l[1], t.start), after = s.substring(t.end, Math.min(s.length(), t.end + 24));
                if (t.got == null && labelGap(gap) && (t.money || gap.indexOf(':') >= 0) && !COUNTED.matcher(after).find() && !FOLLOWED.matcher(after).find()) {
                    t.got = only;
                    best = t;
                }
            }
            if (best != null) {
                best.total = true;
            }
        }
        for (Tok t : toks) {
            if (t.cur != null || t.got == null && !(t.money && t.value >= 100 && LIKE_MONEY.matcher(s.substring(t.start, t.end)).find())) {
                continue;   // 10.15, 12.23: a release, a date
            }
            int bol = t.start, near = Math.max(0, t.start - 80);   // the line before it, at most 80 characters
            while (bol > near && s.charAt(bol - 1) != '\n') {
                bol--;
            }
            String before = s.substring(bol, t.start);
            if (RATE.matcher(before).find() || RATE_WORD.matcher(before).find() || CAPITAL.matcher(before).find()) {
                continue;
            }
            boolean sure = t.got != null && !t.unsure && !unit && (t.total || !ASIDE.matcher(before).find());
            out.add(new Found(t.got == null ? ANY : t.got, t.value, t.total, sure));
        }
        return out;
    }

    /** 3,000.00, 12,345 or 5 萬: written like money although no currency is next to it */
    private static final Pattern LIKE_MONEY = Pattern.compile("[0-9][.,][0-9]|[0-9]\\s?[百千仟]?[萬万億亿]");
    private static final Pattern FOLLOWED = Pattern.compile("^ ?[A-Za-z/-]");
    /** 1 USD = 32.150 TWD */
    private static final Pattern RATE = Pattern.compile("[=≈]\\s?(?:[A-Z]{3}\\s?|[$€¥£]\\s?)?$");

    private static int first(List<Tok> toks, int pos) {
        int lo = 0, hi = toks.size();
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            if (toks.get(mid).start < pos) {
                lo = mid + 1;
            } else {
                hi = mid;
            }
        }
        return lo;
    }

    /** the characters, letters apart, a number, a currency or a label can start with */
    private static final String STARTS = "0123456789$€¥£₩新台臺美日歐欧人港英韓韩円塊块元圓ユ米ドウ總总合應应ごお請" + CJK_DIGITS;

    private static boolean asciiLetter(char c) {
        return c >= 'A' && c <= 'Z' || c >= 'a' && c <= 'z';
    }

    private static boolean asciiWord(char c) {
        return c >= '0' && c <= '9' || c >= 'A' && c <= 'Z' || c >= 'a' && c <= 'z' || c == '_';
    }

    private static boolean currencyAt(String s, int at) {
        Matcher m = ALSO_POST.matcher(s);
        m.region(at, Math.min(s.length(), at + 12));
        return m.lookingAt();
    }

    private static boolean vague(String cur) {
        return cur.equals(YUAN) || cur.equals(DOLLAR) || cur.equals(YEN_SIGN) || cur.isEmpty();
    }

    /** a currency and a number (in either order) with only white space, a colon or a cell border between them */
    private static boolean pairs(String s, Tok a, Tok b) {
        if (a == null || b == null || (a.cur == null) == (b.cur == null) || b.start - a.end > 6) {
            return false;
        }
        for (int i = a.end; i < b.start; i++) {
            char c = s.charAt(i);
            boolean paren = a.cur != null ? c == ')' : c == '(' && b.end < s.length() && s.charAt(b.end) == ')';   // Price (EUR) 5,000; 5,000 (EUR)
            if (c == '\n' || !(Character.isWhitespace(c) || Character.isSpaceChar(c) || c == ':' || c == '|' || paren || a.cur != null && c == '-')) {
                return false;   // never across rows
            }
        }
        return true;
    }

    // ---------------------------------------------------------------- a mail against a condition

    enum Result { MATCH, NO, UNCLEAR }

    static final class Verdict {
        final Result result;
        /** the amount that decided (a match), else null */
        final Found by;

        Verdict(Result result, Found by) {
            this.result = result;
            this.by = by;
        }
    }

    /**
     * Whether the amounts of a mail meet the condition. Those of its own text count; those of the quoted earlier mail only when
     * the own text has none that fits. At least / at most: the largest amount of a currency decides, or a labelled total;
     * between / about: any amount. NO only when it is certain: with a document attached and no labelled total, or when an
     * amount can be read in two ways, the mail is UNCLEAR (counted and one click away, never lost).
     * @param document  the mail carries a document (its amount may be there), or its text was cut
     */
    static Verdict judge(Cond c, List<Found> own, List<Found> quoted, boolean document) {
        boolean only = false;
        for (List<Found> l : Arrays.asList(own, quoted)) {
            Map<String, Found> largest = new LinkedHashMap<>();
            Found hit = null;
            boolean fitting = false, total = false, maybe = false, currency = false;
            for (Found f : l) {
                if (!fits(c.currency, f.currency) || f.value <= 0) {
                    continue;
                }
                fitting = true;
                currency |= !f.currency.equals(ANY);
                boolean meets = c.meets(f.value);
                if (!f.sure) {
                    maybe |= meets;
                    continue;
                }
                total |= f.total;
                if (meets && (f.total || c.op == Op.BETWEEN || c.op == Op.APPROX) && (hit == null || f.total && !hit.total || f.total == hit.total && f.value > hit.value)) {
                    hit = f;
                }
                Found b = largest.get(f.currency);
                if (b == null || f.value > b.value) {
                    largest.put(f.currency, f);
                }
            }
            for (Found f : largest.values()) {
                if (c.meets(f.value) && (hit == null || f.currency.equals(hit.currency) && f.value > hit.value && !hit.total)) {
                    hit = f;
                }
            }
            if (hit != null) {
                return new Verdict(Result.MATCH, hit);
            }
            if (fitting && !currency && l == own && !quoted.isEmpty()) {
                only = maybe;   // 「Version 1,015 works」 above the quoted invoice: the quoted amounts are looked at, too
                continue;
            }
            if (fitting) {
                return new Verdict(largest.isEmpty() || (maybe || only) && !(total && (c.op == Op.LT || c.op == Op.LTE)) || document && !total ? Result.UNCLEAR : Result.NO, null);
            }
        }
        return new Verdict(Result.UNCLEAR, null);
    }

    /** the condition in signs (>= EUR 3,000), for the hint of an AI answer */
    static String words(Cond c) {
        String a = show(new Found(c.currency, c.value, false, true));
        switch (c.op) {
            case GTE:
                return ">= " + a;
            case GT:
                return "> " + a;
            case LTE:
                return "<= " + a;
            case LT:
                return "< " + a;
            case BETWEEN:
                return a + " - " + show(new Found(c.currency, c.value2, false, true));
            default:
                return "~ " + a;
        }
    }

    /** "EUR 3,250.00", "NT$ 35,000", "33,000 元": the amount as the result list shows it */
    static String show(Found f) {
        String n = f.value == Math.rint(f.value) ? String.format(Locale.ROOT, "%,d", (long) f.value) : String.format(Locale.ROOT, "%,.2f", f.value);
        switch (f.currency) {
            case "":
            case ANY:
                return n;
            case YUAN:
                return n + " 元";
            case DOLLAR:
            case YEN_SIGN:
                return f.currency + n;
            default:
                return f.currency + " " + n;
        }
    }
}
