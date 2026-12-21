package io.github.jasoncheng7115.zbrai;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 1.2.1: matching a typed name against an address-book entry or a mail header (pure logic, no Zimbra calls).
 * A typed name is split into its parts: at spaces and where the script changes (建宏ken -> 建宏 + ken). An entry matches
 * when every part matches one of its names or the part of its address before the @ (in any order).
 */
final class NameMatch {
    static final int MAX_PARTS = 4;
    private static final int MAX_NAME = 120;
    /** a run of CJK characters (Han, kana, Hangul) or a run of other letters and digits */
    private static final Pattern RUN = Pattern.compile("[\\p{IsHan}\\p{IsHiragana}\\p{IsKatakana}\\p{IsHangul}ー]+"
        + "|[\\p{L}\\p{N}&&[^\\p{IsHan}\\p{IsHiragana}\\p{IsKatakana}\\p{IsHangul}ー]]+");
    private static final Pattern CJK = Pattern.compile("^[\\p{IsHan}\\p{IsHiragana}\\p{IsKatakana}\\p{IsHangul}ー]+$");
    private static final Pattern LETTERS = Pattern.compile("[a-z]+");

    private NameMatch() {
    }

    /** the parts of a typed name: at most MAX_PARTS, each once; an empty list for no usable part */
    static List<String> parts(String name) {
        List<String> out = new ArrayList<>();
        if (name == null) {
            return out;
        }
        Matcher m = RUN.matcher(name.length() > MAX_NAME ? name.substring(0, MAX_NAME) : name);
        while (m.find() && out.size() < MAX_PARTS) {
            String p = m.group().toLowerCase(Locale.ROOT);
            if (!out.contains(p)) {
                out.add(p);
            }
        }
        return out;
    }

    static boolean isCjk(String part) {
        return part != null && CJK.matcher(part).matches();
    }

    /** the part matches: a Latin part a whole word of a name or of the local part (ken1234.wu: ken, wu), a CJK part inside a name */
    static boolean partMatches(String part, String address, List<String> names) {
        if (part == null || part.isEmpty()) {
            return false;
        }
        if (isCjk(part)) {
            if (part.codePointCount(0, part.length()) < 2) {
                return false;   // one character is no name
            }
            for (String n : names) {
                if (n != null && n.length() <= MAX_NAME && n.toLowerCase(Locale.ROOT).contains(part)) {
                    return true;
                }
            }
            return false;
        }
        if (part.length() < 2) {
            return false;
        }
        int at = address == null ? -1 : address.indexOf('@');
        if (at > 0) {
            Matcher m = LETTERS.matcher(address.substring(0, at).toLowerCase(Locale.ROOT));
            while (m.find()) {
                if (m.group().equals(part)) {
                    return true;
                }
            }
        }
        for (String n : names) {
            if (n == null || n.length() > MAX_NAME) {
                continue;
            }
            Matcher m = RUN.matcher(n.toLowerCase(Locale.ROOT));
            while (m.find()) {
                if (m.group().equals(part)) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * 2: every part matches and some name is the whole typed name (or there are several parts); 1: a single CJK part only
     * inside a name (建宏 in 吳建宏: used only when it is the one candidate); 0: no match
     */
    static int matches(List<String> parts, String address, List<String> names) {
        if (parts.isEmpty()) {
            return 0;
        }
        for (String p : parts) {
            if (!partMatches(p, address, names)) {
                return 0;
            }
        }
        if (parts.size() > 1 || !isCjk(parts.get(0))) {
            return 2;
        }
        for (String n : names) {
            if (n == null || n.length() > MAX_NAME) {
                continue;
            }
            if (n.replaceAll("\\s+", "").equalsIgnoreCase(parts.get(0))) {
                return 2;
            }
            Matcher m = RUN.matcher(n.toLowerCase(Locale.ROOT));
            while (m.find()) {
                if (m.group().equals(parts.get(0))) {
                    return 2;   // a whole CJK name in a longer one (吳建宏 in "Ken Wu 吳建宏")
                }
            }
        }
        return 1;
    }

    /**
     * the entry belongs to the company: a domain of the company is its domain (or a parent of it); a company name is a whole
     * label of its domain (contoso in mail.contoso.example), or, from 4 characters on, inside its domain; or a whole word of
     * its company field or a name (宏遠 inside 宏遠科技: CJK from 2 characters). "Ace" is not workspace.example.
     */
    static boolean atCompany(String address, List<String> names, List<String> company) {
        String domain = address == null || address.indexOf('@') < 0 ? "" : address.substring(address.indexOf('@') + 1).toLowerCase(Locale.ROOT);
        if (domain.length() > 255) {
            return false;
        }
        String flat = domain.replaceAll("[^a-z0-9]", "");
        List<String> labels = new ArrayList<>();
        for (String l : domain.split("\\.", 20)) {
            labels.add(l);
            labels.add(l.replace("-", ""));
        }
        for (String v : company) {
            if (v == null || v.length() > MAX_NAME) {
                continue;
            }
            String low = v.toLowerCase(Locale.ROOT).trim();
            if (SearchCriteria.isDomain(low)) {
                if (domain.equals(low) || domain.endsWith("." + low)) {
                    return true;
                }
                continue;
            }
            String key = low.replaceAll("[^\\p{L}\\p{N}]", "");
            boolean latin = key.matches("[a-z0-9]+");
            if (latin && key.length() >= 2 && (labels.contains(key) || key.length() >= 4 && flat.contains(key))) {
                return true;
            }
            if (key.codePointCount(0, key.length()) < 2) {
                continue;
            }
            for (String n : names) {
                if (n == null || n.length() > MAX_NAME) {
                    continue;
                }
                String nl = n.toLowerCase(Locale.ROOT);
                if (latin) {
                    Matcher m = RUN.matcher(nl);
                    while (m.find()) {
                        if (m.group().equals(key) || key.length() >= 4 && m.group().contains(key)) {
                            return true;
                        }
                    }
                } else if (nl.replaceAll("[^\\p{L}\\p{N}]", "").contains(key)) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * 1.2.1, for a company the AI did not give: the strict check only. The name is a whole label of the entry's domain, in its
     * company field (a whole word; CJK inside it: 宏遠 in 宏遠科技), or a whole word of one of its names. Never a part of a
     * domain or of a word (PDF, Teams: no one is at them).
     */
    static boolean atCompanyStrict(String address, List<String> names, String companyField, String company) {
        if (company == null || company.length() > MAX_NAME) {
            return false;
        }
        String key = company.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]", "");
        if (key.codePointCount(0, key.length()) < 2) {
            return false;
        }
        boolean cjk = isCjk(key);
        String domain = address == null || address.indexOf('@') < 0 ? "" : address.substring(address.indexOf('@') + 1).toLowerCase(Locale.ROOT);
        if (!cjk && domain.length() <= 255) {
            for (String l : domain.split("\\.", 20)) {
                if (l.equals(key) || l.replace("-", "").equals(key)) {
                    return true;
                }
            }
        }
        List<String> fields = new ArrayList<>(names);
        if (companyField != null) {
            if (cjk && companyField.length() <= MAX_NAME && companyField.toLowerCase(Locale.ROOT).contains(key)) {
                return true;
            }
            fields.add(companyField);
        }
        for (String n : fields) {
            if (n == null || n.length() > MAX_NAME) {
                continue;
            }
            Matcher m = RUN.matcher(n.toLowerCase(Locale.ROOT));
            while (m.find()) {
                if (m.group().equals(key)) {
                    return true;
                }
            }
        }
        return false;
    }
}
