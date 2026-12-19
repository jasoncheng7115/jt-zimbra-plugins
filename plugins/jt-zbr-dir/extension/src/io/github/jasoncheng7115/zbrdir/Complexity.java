package io.github.jasoncheng7115.zbrdir;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import com.zimbra.cs.account.Account;
import com.zimbra.cs.account.auth.PasswordUtil;

/**
 * Rules for passwords chosen by the user (SPEC 7.2). Returns the codes of the rules that fail; the password itself is
 * never logged or returned.
 */
final class Complexity {

    /** Common passwords and fragments (lower case). A password that equals one, or is one plus digits or symbols, fails. */
    static final Set<String> COMMON = new HashSet<>(Arrays.asList(
        "password", "passw0rd", "p@ssw0rd", "p@ssword", "pa55word", "qwerty", "qwertyuiop", "asdfgh", "asdfghjkl", "zxcvbnm",
        "1q2w3e4r", "1qaz2wsx", "qazwsx", "abc123", "iloveyou", "admin", "administrator", "welcome", "letmein", "monkey",
        "dragon", "master", "sunshine", "princess", "football", "baseball", "superman", "batman", "trustno1", "starwars",
        "changeme", "default", "secret", "summer", "winter", "spring", "autumn", "michael", "jennifer", "charlie", "shadow",
        "ninja", "mustang", "jordan", "computer", "internet", "zimbra", "outlook", "thunderbird", "ldap", "directory",
        "company", "office", "taiwan", "taipei", "aaaaaa", "111111", "123123", "123456", "1234567", "12345678", "123456789",
        "1234567890", "000000", "654321", "666666", "888888", "520520", "5201314", "woaini", "woaini1314", "a123456",
        "a12345678", "qwe123", "asd123", "zxc123", "test", "test123", "guest", "root", "user", "login", "hello", "freedom",
        "whatever", "access", "flower", "lovely", "pokemon", "killer", "soccer", "hockey", "ranger", "buster", "tigger",
        "chelsea", "liverpool", "arsenal", "google", "facebook", "microsoft", "apple", "samsung", "iphone", "android"));

    /** Longest password accepted (UTF-16 units); a longer one fails with "too_long" before any other rule. */
    static final int MAX_LENGTH = 128;

    private Complexity() {
    }

    static int classes(String pw) {
        boolean up = false;
        boolean lo = false;
        boolean di = false;
        boolean sy = false;
        for (int i = 0; i < pw.length(); i++) {
            char c = pw.charAt(i);
            if (Character.isUpperCase(c)) {
                up = true;
            } else if (Character.isLowerCase(c)) {
                lo = true;
            } else if (Character.isDigit(c)) {
                di = true;
            } else {
                sy = true;
            }
        }
        return (up ? 1 : 0) + (lo ? 1 : 0) + (di ? 1 : 0) + (sy ? 1 : 0);
    }

    /** Four or more identical characters, or four steps of +1 / -1 (abcd, 4321), anywhere. */
    static boolean hasRun(String pw) {
        String s = pw.toLowerCase(Locale.ROOT);
        int same = 1;
        int up = 1;
        int down = 1;
        for (int i = 1; i < s.length(); i++) {
            int d = s.charAt(i) - s.charAt(i - 1);
            same = d == 0 ? same + 1 : 1;
            up = d == 1 ? up + 1 : 1;
            down = d == -1 ? down + 1 : 1;
            if (same >= 4 || up >= 4 || down >= 4) {
                return true;
            }
        }
        return false;
    }

    /**
     * s without its leading and trailing characters outside a-z ("2026password!!" -> "password"). Two index scans,
     * linear in the length; it replaces the regex pair "^[^a-z]+" / "[^a-z]+$", whose end anchor made the regex engine
     * retry every start position (quadratic on a long run of digits or symbols).
     */
    static String trimNonAlpha(String s) {
        int b = 0;
        int e = s.length();
        while (b < e && !isAsciiLower(s.charAt(b))) {
            b++;
        }
        while (e > b && !isAsciiLower(s.charAt(e - 1))) {
            e--;
        }
        return s.substring(b, e);
    }

    private static boolean isAsciiLower(char c) {
        return c >= 'a' && c <= 'z';
    }

    static boolean common(String pw) {
        String s = pw.toLowerCase(Locale.ROOT);
        if (COMMON.contains(s)) {
            return true;
        }
        // strip leading and trailing digits and symbols: "Password2026!" -> "password"
        String core = trimNonAlpha(s);
        if (core.length() >= 4 && COMMON.contains(core)) {
            return true;
        }
        // leet substitutions
        String deleet = s.replace('@', 'a').replace('0', 'o').replace('1', 'l').replace('3', 'e').replace('$', 's').replace('5', 's')
            .replace('4', 'a').replace('7', 't');
        String deleetCore = trimNonAlpha(deleet);
        return deleetCore.length() >= 4 && COMMON.contains(deleetCore);
    }

    /** Names that must not appear in the password: local part, account name parts, given name, surname (3+ chars). */
    static List<String> names(Account a) {
        List<String> out = new ArrayList<>();
        String mail = a.getName().toLowerCase(Locale.ROOT);
        out.add(Creds.local(mail));
        for (String p : Creds.local(mail).split("[._\\-+]")) {
            out.add(p);
        }
        out.add(a.getAttr("givenName", "").toLowerCase(Locale.ROOT));
        out.add(a.getAttr("sn", "").toLowerCase(Locale.ROOT));
        for (String p : a.getAttr("displayName", "").toLowerCase(Locale.ROOT).split("\\s+")) {
            out.add(p);
        }
        List<String> keep = new ArrayList<>();
        for (String n : out) {
            if (n.length() >= 3 && !keep.contains(n)) {
                keep.add(n);
            }
        }
        return keep;
    }

    /** Result of {@link #sameAsMailbox}: UNKNOWN when it cannot be checked. */
    enum Match { SAME, DIFFERENT, UNKNOWN }

    /**
     * Same as the mailbox password? Only possible when Zimbra holds the password itself (local auth, salted SHA hash).
     * Returns UNKNOWN when it cannot be checked (external authentication, for example AD).
     */
    static Match sameAsMailbox(Account a, String pw) {
        String enc = a.getAttr("userPassword", null);
        if (enc == null || enc.isEmpty()) {
            return Match.UNKNOWN;
        }
        try {
            if (PasswordUtil.SSHA512.isSSHA512(enc)) {
                return PasswordUtil.SSHA512.verifySSHA512(enc, pw) ? Match.SAME : Match.DIFFERENT;
            }
            if (PasswordUtil.SSHA.isSSHA(enc)) {
                return PasswordUtil.SSHA.verifySSHA(enc, pw) ? Match.SAME : Match.DIFFERENT;
            }
        } catch (Exception e) {
            return Match.UNKNOWN;
        }
        return Match.UNKNOWN;
    }

    /** Rule codes that fail. Empty = acceptable. */
    static List<String> check(Account a, String pw, int minLength) {
        return check(a, pw, minLength, true);
    }

    /** As {@link #check(Account, String, int)}; compareMailbox false skips the mailbox-password comparison. */
    static List<String> check(Account a, String pw, int minLength, boolean compareMailbox) {
        List<String> bad = new ArrayList<>();
        if (pw.length() > MAX_LENGTH) {
            bad.add("too_long"); // refused at once: no other rule runs on oversized input
            return bad;
        }
        if (pw.codePointCount(0, pw.length()) < minLength) {
            bad.add("length");
        }
        if (Util.hasBadChar(pw)) {
            bad.add("bad_char");
        }
        if (classes(pw) < 3) {
            bad.add("classes");
        }
        String low = pw.toLowerCase(Locale.ROOT);
        for (String n : names(a)) {
            if (low.contains(n)) {
                bad.add("contains_name");
                break;
            }
        }
        if (common(pw)) {
            bad.add("common");
        }
        if (hasRun(pw)) {
            bad.add("sequence");
        }
        if (compareMailbox && bad.isEmpty() && sameAsMailbox(a, pw) == Match.SAME) {
            bad.add("same_as_mailbox");
        }
        return bad;
    }
}
