package io.github.jasoncheng7115.zbrai;

import java.text.Normalizer;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * AI search (1.1.0): the search criteria the AI may fill in, their strict validation, and the Zimbra query the SERVER
 * builds from them. No text from the AI (or from the browser) ever becomes query syntax: every value is cleaned
 * (control and format characters, quotes, backslashes and wildcards removed), capped and put inside quotes behind a
 * field this class chooses; dates become epoch milliseconds; folders become fixed folder ids.
 *
 * Fields: from, to, cc (names or addresses), subject_terms, body_terms, after, before (yyyy-MM-dd, inclusive),
 * has_attachment, unread, flagged (any | yes | no; the AI's schema says not_mentioned for any: models then leave it), folder (any | inbox | sent | drafts | archive | junk | trash).
 * "keywords" (plain words searched in every field) exists only for the fallback search of the user's own words and for
 * a criteria list sent back by the browser: never in the AI's schema.
 *
 * Pure Java (no Zimbra classes): unit-tested offline (SearchCriteriaTest).
 */
final class SearchCriteria {

    /** the user's sentence */
    static final int MAX_TEXT = 500;
    static final int MAX_PEOPLE = 5, MAX_PERSON = 100;
    static final int MAX_TERMS = 5, MAX_TERM = 60;
    /** a date range longer than this is shortened (the end is kept) */
    static final int MAX_SPAN_DAYS = 3660;
    static final LocalDate MIN_DATE = LocalDate.of(1990, 1, 1);

    enum Tri { ANY, YES, NO }

    enum Folder { ANY, INBOX, SENT, DRAFTS, ARCHIVE, JUNK, TRASH }

    static final String[] PEOPLE = { "from", "to", "cc", "people", "exclude_from" };
    static final String[] TERMS = { "subject_terms", "body_terms", "keywords" };
    static final String[] TRI = { "has_attachment", "unread", "flagged" };

    /** Zimbra's fixed system folder ids (Mailbox.ID_FOLDER_*): not looked up by (localized) name. */
    static final int INBOX = 2, TRASH = 3, JUNK = 4, SENT = 5, DRAFTS = 6;

    final List<String> from = new ArrayList<>(), to = new ArrayList<>(), cc = new ArrayList<>();
    /** 1.1.1: people the mail was exchanged with in either direction (from, to or cc); all of them, or any when peopleAny */
    final List<String> people = new ArrayList<>();
    boolean peopleAny;
    /** 1.1.1: senders and words that must not be in the mail */
    final List<String> excludeFrom = new ArrayList<>(), excludeTerms = new ArrayList<>();
    final List<String> subjectTerms = new ArrayList<>(), bodyTerms = new ArrayList<>(), keywords = new ArrayList<>();
    LocalDate after, before;
    Tri hasAttachment = Tri.ANY, unread = Tri.ANY, flagged = Tri.ANY;
    Folder folder = Folder.ANY;
    /** what the server changed or left out (shown to the user): dates_swapped, range_capped, date_out_of_range, junk_not_asked, ... */
    final Set<String> notes = new LinkedHashSet<>();

    /** Invalid criteria: the reason (sent back to the model once, or a 400 for the browser). */
    static final class Invalid extends Exception {
        private static final long serialVersionUID = 1L;

        Invalid(String why) {
            super(why, null, false, false);
        }
    }

    // ---------------------------------------------------------------- the AI's answer format

    static final JSONObject SCHEMA = LlmClient.obj("{\"type\":\"object\",\"additionalProperties\":false,"
        + "\"required\":[\"from\",\"to\",\"cc\",\"people\",\"people_match\",\"subject_terms\",\"body_terms\",\"exclude_from\","
        + "\"exclude_terms\",\"after\",\"before\",\"has_attachment\",\"folder\",\"unread\",\"flagged\"],\"properties\":{"
        + "\"from\":{\"type\":\"array\",\"maxItems\":" + MAX_PEOPLE + ",\"items\":{\"type\":\"string\",\"maxLength\":" + MAX_PERSON + "}},"
        + "\"to\":{\"type\":\"array\",\"maxItems\":" + MAX_PEOPLE + ",\"items\":{\"type\":\"string\",\"maxLength\":" + MAX_PERSON + "}},"
        + "\"cc\":{\"type\":\"array\",\"maxItems\":" + MAX_PEOPLE + ",\"items\":{\"type\":\"string\",\"maxLength\":" + MAX_PERSON + "}},"
        + "\"people\":{\"type\":\"array\",\"maxItems\":" + MAX_PEOPLE + ",\"items\":{\"type\":\"string\",\"maxLength\":" + MAX_PERSON + "}},"
        + "\"people_match\":{\"type\":\"string\",\"enum\":[\"all\",\"any\"]},"
        + "\"exclude_from\":{\"type\":\"array\",\"maxItems\":" + MAX_PEOPLE + ",\"items\":{\"type\":\"string\",\"maxLength\":" + MAX_PERSON + "}},"
        + "\"exclude_terms\":{\"type\":\"array\",\"maxItems\":" + MAX_TERMS + ",\"items\":{\"type\":\"string\",\"maxLength\":" + MAX_TERM + "}},"
        + "\"subject_terms\":{\"type\":\"array\",\"maxItems\":" + MAX_TERMS + ",\"items\":{\"type\":\"string\",\"maxLength\":" + MAX_TERM + "}},"
        + "\"body_terms\":{\"type\":\"array\",\"maxItems\":" + MAX_TERMS + ",\"items\":{\"type\":\"string\",\"maxLength\":" + MAX_TERM + "}},"
        + "\"after\":{\"type\":\"string\",\"maxLength\":10},"
        + "\"before\":{\"type\":\"string\",\"maxLength\":10},"
        + "\"has_attachment\":{\"type\":\"string\",\"enum\":[\"not_mentioned\",\"yes\",\"no\"]},"
        + "\"folder\":{\"type\":\"string\",\"enum\":[\"any\",\"inbox\",\"sent\",\"drafts\",\"archive\",\"junk\",\"trash\"]},"
        + "\"unread\":{\"type\":\"string\",\"enum\":[\"not_mentioned\",\"yes\",\"no\"]},"
        + "\"flagged\":{\"type\":\"string\",\"enum\":[\"not_mentioned\",\"yes\",\"no\"]}}}");

    private static final Pattern DATE = Pattern.compile("^[0-9]{4}-[0-9]{2}-[0-9]{2}$");
    /** plain addresses only: no quotes, spaces, parentheses or query syntax */
    static final Pattern ADDRESS = Pattern.compile("^[a-z0-9._%+'=-]{1,64}@[a-z0-9-]{1,63}(?:\\.[a-z0-9-]{1,63}){1,20}$");
    private static final Pattern LETTER_OR_DIGIT = Pattern.compile("[\\p{L}\\p{N}]");
    /** removed from every value: control and format characters (zero width, direction marks), the query syntax that
     *  still works inside quotes (the quote itself, the backslash escape, the * wildcard) */
    private static final Pattern STRIP = Pattern.compile("[\\p{Cc}\\p{Cf}\\p{Cs}\\p{Co}\\p{Cn}\"\\\\*]");
    /** Zimbra reads a leading <, >, <=, >= in a field value as a range comparison (also inside quotes) */
    private static final Pattern LEADING_RANGE = Pattern.compile("^[<>=\\s]+");
    /** ... and a leading @ in from / to / cc as a domain search */
    private static final Pattern LEADING_RANGE_OR_AT = Pattern.compile("^[<>=@\\s]+");
    private static final Pattern SPACES = Pattern.compile("[\\s\\p{Z}]+");
    /** titles and honorifics: mail headers carry the name without them ("Mr. Wang", 王經理, 田中さん -> Wang, 王, 田中) */
    private static final Pattern TITLE_BEFORE = Pattern.compile("(?i)^(?:mr|mrs|ms|miss|dr|prof)\\.?\\s+");
    /** checked in code from the end (no regular expression: linear on any input) */
    private static final String[] TITLES_AFTER = { "さん", "さま", "様", "氏", "先生", "くん", "君", "ちゃん", "殿", "部長", "課長",
        "係長", "社長", "専務", "常務", "總經理", "总经理", "副總", "副总", "經理", "经理", "副理", "協理", "协理", "董事長", "董事长",
        "處長", "处长", "科長", "科长", "组长", "組長", "主任", "主管", "老師", "老师", "小姐", "女士", "博士", "教授" };
    // ---------------------------------------------------------------- parsing and validation

    /**
     * Strict parsing of criteria from the AI (allowKeywords false) or from the browser (true). Unknown fields are
     * ignored; a known field with the wrong type, an unknown value, too many entries or a too long entry makes the whole
     * answer invalid. A missing field means "not used".
     */
    static SearchCriteria parse(JSONObject o, boolean allowKeywords) throws Invalid {
        if (o == null) {
            throw new Invalid("not a JSON object");
        }
        SearchCriteria c = new SearchCriteria();
        people(o, "from", c.from);
        people(o, "to", c.to);
        people(o, "cc", c.cc);
        people(o, "people", c.people);
        people(o, "exclude_from", c.excludeFrom);
        terms(o, "subject_terms", c.subjectTerms);
        terms(o, "body_terms", c.bodyTerms);
        terms(o, "exclude_terms", c.excludeTerms);
        Object pm = o.opt("people_match");
        if (pm != null && pm != JSONObject.NULL) {
            String v = pm instanceof String ? ((String) pm).trim().toLowerCase(Locale.ROOT) : null;
            if (v == null || !(v.isEmpty() || v.equals("all") || v.equals("any"))) {
                throw new Invalid("people_match must be all or any");
            }
            c.peopleAny = v.equals("any");
        }
        if (c.people.size() < 2) {
            c.peopleAny = false;   // "any of" needs two people
        }
        if (allowKeywords) {
            terms(o, "keywords", c.keywords);
        }
        c.after = date(o, "after");
        c.before = date(o, "before");
        c.hasAttachment = tri(o, "has_attachment");
        c.unread = tri(o, "unread");
        c.flagged = tri(o, "flagged");
        Object f = o.opt("folder");
        if (f != null && f != JSONObject.NULL) {
            if (!(f instanceof String)) {
                throw new Invalid("folder must be a string");
            }
            String v = ((String) f).trim().toLowerCase(Locale.ROOT);
            if (v.isEmpty()) {
                v = "any";
            }
            try {
                c.folder = Folder.valueOf(v.toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException e) {
                throw new Invalid("folder must be one of any, inbox, sent, drafts, archive, junk, trash");
            }
        }
        return c;
    }

    /** For the model's second try: null when the answer is valid, else what is wrong. */
    static String check(JSONObject answer) {
        try {
            parse(answer, false);
            return null;
        } catch (Invalid e) {
            return e.getMessage();
        }
    }

    private static JSONArray array(JSONObject o, String key, int max) throws Invalid {
        Object v = o.opt(key);
        if (v == null || v == JSONObject.NULL) {
            return new JSONArray();
        }
        if (v instanceof String) {   // a single value where a list belongs: accepted as a list of one
            return ((String) v).trim().isEmpty() ? new JSONArray() : new JSONArray().put(v);
        }
        if (!(v instanceof JSONArray)) {
            throw new Invalid(key + " must be a list of strings");
        }
        JSONArray a = (JSONArray) v;
        if (a.length() > max) {
            throw new Invalid(key + " has more than " + max + " entries");
        }
        return a;
    }

    private static void people(JSONObject o, String key, List<String> out) throws Invalid {
        JSONArray a = array(o, key, MAX_PEOPLE);
        for (int i = 0; i < a.length(); i++) {
            Object v = a.opt(i);
            if (!(v instanceof String)) {
                throw new Invalid(key + " must be a list of strings");
            }
            if (((String) v).length() > MAX_PERSON) {
                throw new Invalid(key + " entries must be at most " + MAX_PERSON + " characters");
            }
            String p = person((String) v);
            if (p != null && !out.contains(p)) {
                out.add(p);
            }
        }
    }

    private static void terms(JSONObject o, String key, List<String> out) throws Invalid {
        JSONArray a = array(o, key, MAX_TERMS);
        for (int i = 0; i < a.length(); i++) {
            Object v = a.opt(i);
            if (!(v instanceof String)) {
                throw new Invalid(key + " must be a list of strings");
            }
            if (((String) v).length() > MAX_TERM) {
                throw new Invalid(key + " entries must be at most " + MAX_TERM + " characters");
            }
            String t = clean((String) v);
            if (t != null && !out.contains(t)) {
                out.add(t);
            }
        }
    }

    private static LocalDate date(JSONObject o, String key) throws Invalid {
        Object v = o.opt(key);
        if (v == null || v == JSONObject.NULL) {
            return null;
        }
        if (!(v instanceof String)) {
            throw new Invalid(key + " must be a string yyyy-MM-dd or empty");
        }
        String s = ((String) v).trim();
        if (s.isEmpty()) {
            return null;
        }
        if (!DATE.matcher(s).matches()) {
            throw new Invalid(key + " must be a date yyyy-MM-dd or empty");
        }
        try {
            return LocalDate.parse(s);
        } catch (DateTimeParseException e) {
            throw new Invalid(key + " is not a real date");
        }
    }

    private static Tri tri(JSONObject o, String key) throws Invalid {
        Object v = o.opt(key);
        if (v == null || v == JSONObject.NULL) {
            return Tri.ANY;
        }
        if (v instanceof Boolean) {
            return (Boolean) v ? Tri.YES : Tri.NO;
        }
        if (!(v instanceof String)) {
            throw new Invalid(key + " must be any, yes or no");
        }
        switch (((String) v).trim().toLowerCase(Locale.ROOT)) {
            case "": case "any": case "not_mentioned":
                return Tri.ANY;
            case "yes": case "true":
                return Tri.YES;
            case "no": case "false":
                return Tri.NO;
            default:
                throw new Invalid(key + " must be not_mentioned, yes or no");
        }
    }

    /**
     * A search value as it may go into the query: NFC, control / format characters, quotes, backslashes and * removed,
     * white space collapsed. null when nothing searchable (no letter or digit) is left.
     */
    static String clean(String s) {
        if (s == null) {
            return null;
        }
        String t = Normalizer.normalize(s, Normalizer.Form.NFC);
        t = STRIP.matcher(t).replaceAll(" ");
        t = SPACES.matcher(t).replaceAll(" ").trim();
        t = LEADING_RANGE.matcher(t).replaceFirst("");
        if (t.isEmpty() || !LETTER_OR_DIGIT.matcher(t).find()) {
            return null;
        }
        return t;
    }

    /** A person: a plain address (lower case), else a cleaned name without titles; null when nothing is left. */
    static String person(String s) {
        String t = clean(s);
        if (t == null) {
            return null;
        }
        String a = t.toLowerCase(Locale.ROOT);
        if (a.endsWith(">")) {
            a = a.substring(0, a.length() - 1).trim();   // "<a@b.example>": clean() already took the leading <
        }
        if (ADDRESS.matcher(a).matches()) {
            return a;
        }
        // not a whole address: no leading @ (a domain search in Zimbra) and no range operator
        t = LEADING_RANGE_OR_AT.matcher(t).replaceFirst("");
        if (t.isEmpty() || !LETTER_OR_DIGIT.matcher(t).find()) {
            return null;
        }
        String n = withoutTitles(TITLE_BEFORE.matcher(t).replaceFirst(""));
        return n.isEmpty() || !LETTER_OR_DIGIT.matcher(n).find() ? t : n;
    }

    /** a name without the titles at its end (王總經理 -> 王, 鈴木部長さん -> 鈴木); at most three are removed */
    static String withoutTitles(String name) {
        String n = name.trim();
        for (int round = 0; round < 3; round++) {
            boolean cut = false;
            for (String t : TITLES_AFTER) {
                if (n.length() > t.length() && n.endsWith(t)) {
                    n = n.substring(0, n.length() - t.length()).trim();
                    cut = true;
                    break;
                }
            }
            if (!cut) {
                break;
            }
        }
        return n;
    }

    /** one Chinese, Japanese or Korean character: the only names that get a prefix search */
    static boolean oneCjkCharacter(String v) {
        if (v.codePointCount(0, v.length()) != 1) {
            return false;
        }
        Character.UnicodeScript sc = Character.UnicodeScript.of(v.codePointAt(0));
        return sc == Character.UnicodeScript.HAN || sc == Character.UnicodeScript.HIRAGANA
            || sc == Character.UnicodeScript.KATAKANA || sc == Character.UnicodeScript.HANGUL;
    }

    static boolean isAddress(String p) {
        return ADDRESS.matcher(p).matches();
    }

    // ---------------------------------------------------------------- checks after parsing

    private static final Pattern ASKS_JUNK = Pattern.compile("(?i)\\b(?:junk|spam)|垃圾(?!桶)|迷惑|スパム");
    private static final Pattern ASKS_TRASH = Pattern.compile("(?i)\\b(?:trash|deleted|recycle(?:d|\\s+bin)?|bin)\\b|垃圾桶|回收|刪除|删除|已刪|ゴミ箱|ごみ箱|削除");

    /**
     * The AI may choose Junk or Trash only when the user's sentence names it (they are left out by default);
     * otherwise the folder becomes "any" and a note says so.
     */
    void folderAsked(String sentence) {
        String s = sentence == null ? "" : sentence;
        if (folder == Folder.JUNK && !ASKS_JUNK.matcher(s).find()) {
            folder = Folder.ANY;
            notes.add("junk_not_asked");
        } else if (folder == Folder.TRASH && !ASKS_TRASH.matcher(s).find()) {
            folder = Folder.ANY;
            notes.add("trash_not_asked");
        }
    }

    /**
     * Re-checks the date range against today in the user's time zone: dates before 1990 or more than a year ahead are
     * dropped, a reversed range is swapped, a range longer than MAX_SPAN_DAYS is shortened from the start.
     */
    void checkDates(LocalDate today) {
        LocalDate max = today.plusYears(1);
        if (after != null && (after.isBefore(MIN_DATE) || after.isAfter(max))) {
            after = null;
            notes.add("date_out_of_range");
        }
        if (before != null && (before.isBefore(MIN_DATE) || before.isAfter(max))) {
            before = null;
            notes.add("date_out_of_range");
        }
        if (after != null && before != null && after.isAfter(before)) {
            LocalDate x = after;
            after = before;
            before = x;
            notes.add("dates_swapped");
        }
        if (after != null && before != null && after.plusDays(MAX_SPAN_DAYS).isBefore(before)) {
            after = before.minusDays(MAX_SPAN_DAYS);
            notes.add("range_capped");
        }
    }

    private static final Pattern DATE_WORD = Pattern.compile("(?i)^(?:\\d{4}\\s*年?|\\d{1,2}\\s*(?:月份?|日|号|號)|\\d{4}[-/]\\d{1,2}(?:[-/]\\d{1,2})?"
        + "|\\d{1,2}/\\d{1,2}|(?:jan|feb|mar|apr|may|jun|jul|aug|sep|sept|oct|nov|dec)[a-z]*\\.?(?:\\s+\\d{4})?)$");

    /**
     * Terms that only repeat a person of from / to / cc, or only a date while after / before is set: removed (the
     * model sometimes puts them in both places, which would make the search miss mail).
     */
    void dedupe() {
        List<String> names = new ArrayList<>();
        for (List<String> l : List.of(from, to, cc, people, excludeFrom, excludeTerms)) {
            for (String p : l) {
                names.add(p.toLowerCase(Locale.ROOT));
            }
        }
        boolean dated = after != null || before != null;
        for (List<String> l : List.of(subjectTerms, bodyTerms)) {
            int n = l.size();
            l.removeIf(t -> names.contains(t.toLowerCase(Locale.ROOT)) || dated && DATE_WORD.matcher(t).matches());
            if (l.size() < n) {
                notes.add("terms_cleaned");
            }
        }
        // a word both in the subject and in the text: the subject alone means the same (the text search covers the subject)
        List<String> subj = new ArrayList<>();
        for (String t : subjectTerms) {
            subj.add(t.toLowerCase(Locale.ROOT));
        }
        bodyTerms.removeIf(t -> subj.contains(t.toLowerCase(Locale.ROOT)));
        // "Nextcloud 通知", "Nextcloud notifications": the sender of those notifications is what is left out
        for (String t : new ArrayList<>(excludeTerms)) {
            java.util.regex.Matcher m = NOTICE.matcher(t);
            if (m.matches() && excludeFrom.size() < MAX_PEOPLE) {
                String who = person(m.group(1));
                excludeTerms.remove(t);
                if (who != null && !excludeFrom.contains(who)) {
                    excludeFrom.add(who);
                }
                notes.add("terms_cleaned");
            }
        }
        if (people.size() < 2) {
            peopleAny = false;
        }
        // a person named in from / to / cc is not also an "any direction" person
        List<String> directed = new ArrayList<>();
        for (List<String> l : List.of(from, to, cc)) {
            for (String p : l) {
                directed.add(p.toLowerCase(Locale.ROOT));
            }
        }
        people.removeIf(p -> directed.contains(p.toLowerCase(Locale.ROOT)));
    }

    /**
     * Exclusions the model left out although the sentence says them plainly (X a Latin-letter name, such as a service):
     * "排除 X (通知)" / "不要 X" ..., "not from X", "no X notifications" / "without X newsletters", "X(の)通知は除く".
     * A bare "no ..." / "without ..." / "except ..." is not taken ("no reply", "no later than").
     */
    private static final Pattern SAID_ZH = Pattern.compile("(?:排除|不要|除了|不含|不包括)\\s*([A-Za-z][A-Za-z0-9._-]{1,30})\\s*(?:的\\s*)?(通知)?");
    private static final Pattern SAID_NOT_FROM = Pattern.compile("(?i)\\bnot\\s+from\\s+([A-Za-z][A-Za-z0-9._-]{1,30})\\b");
    private static final Pattern SAID_NOTICE = Pattern.compile("(?i)\\b(?:no|not|without|except|excluding)\\s+(?:the\\s+)?([A-Za-z][A-Za-z0-9._-]{1,30})"
        + "\\s+(?:notifications?|notices?|alerts?|newsletters?|digests?)\\b");
    private static final Pattern SAID_JA = Pattern.compile("([A-Za-z][A-Za-z0-9._-]{1,30})\\s*(?:の\\s*)?通知(?:メール)?(?:は|を)?\\s*(?:除く|除いて|以外)");
    private static final Set<String> NOT_A_NAME = Set.of("the", "a", "an", "any", "all", "mail", "mails", "email", "emails", "message",
        "messages", "attachment", "attachments", "file", "files", "spam", "junk", "newsletter", "newsletters", "reply", "replies",
        "later", "earlier", "more", "less", "than", "one", "longer", "need", "date", "dates", "time", "read", "unread");

    /** Adds what the sentence clearly leaves out when the model did not (only when it gave no exclusion at all). */
    void exclusionsSaid(String sentence) {
        if (sentence == null || !excludeFrom.isEmpty() || !excludeTerms.isEmpty()) {
            return;
        }
        String s = sentence.length() > MAX_TEXT ? sentence.substring(0, MAX_TEXT) : sentence;
        java.util.regex.Matcher m = SAID_ZH.matcher(s);
        while (m.find()) {
            said(m.group(1), m.group(2) != null);
        }
        for (Pattern p : new Pattern[] { SAID_NOT_FROM, SAID_NOTICE, SAID_JA }) {
            m = p.matcher(s);
            while (m.find()) {
                said(m.group(1), true);
            }
        }
    }

    private void said(String name, boolean sender) {
        String v = clean(name);
        if (v == null || NOT_A_NAME.contains(v.toLowerCase(Locale.ROOT)) || excludeFrom.size() + excludeTerms.size() >= MAX_TERMS) {
            return;
        }
        List<String> into = sender ? excludeFrom : excludeTerms;
        if (!into.contains(v)) {
            into.add(v);
        }
        bodyTerms.removeIf(t -> t.equalsIgnoreCase(v));
        people.removeIf(t -> t.equalsIgnoreCase(v));
        notes.add("exclude_from_sentence");
    }

    /** "X 通知", "X notifications", "X の通知": X is the sender of notification mails (checked on terms of at most 60 characters) */
    private static final Pattern NOTICE = Pattern.compile("(?i)^(\\S.{0,40}?)\\s*(?:的)?(?:通知(?:信|郵件|信件|メール)?|notifications?|notices?|alerts?|の通知)$");

    /** Moves a body term to people (the server found it is a person the user writes with). */
    boolean termToPerson(String term) {
        if (!bodyTerms.remove(term)) {
            return false;
        }
        if (people.size() < MAX_PEOPLE && !people.contains(term)) {
            people.add(term);
        }
        notes.add("terms_to_people");
        return true;
    }

    /** The names (not addresses) of from / to / cc to look up, each once, at most max of them. */
    List<String> namesToLookUp(int max) {
        List<String> out = new ArrayList<>();
        for (List<String> l : List.of(from, to, cc, people, excludeFrom)) {
            for (String p : l) {
                if (out.size() < max && !isAddress(p) && !out.contains(p)) {
                    out.add(p);
                }
            }
        }
        return out;
    }

    /** Valid plain addresses among the candidates (lower case, each once), at most max. */
    static List<String> addresses(Iterable<String> candidates, int max) {
        List<String> out = new ArrayList<>();
        for (String c : candidates) {
            if (out.size() >= max) {
                break;
            }
            String a = c == null ? null : person(c.length() > 300 ? c.substring(0, 300) : c);
            if (a != null && isAddress(a) && !out.contains(a)) {
                out.add(a);
            }
        }
        return out;
    }

    boolean empty() {
        return from.isEmpty() && to.isEmpty() && cc.isEmpty() && people.isEmpty() && excludeFrom.isEmpty() && excludeTerms.isEmpty()
            && subjectTerms.isEmpty() && bodyTerms.isEmpty()
            && keywords.isEmpty() && after == null && before == null && hasAttachment == Tri.ANY && unread == Tri.ANY
            && flagged == Tri.ANY && folder == Folder.ANY;
    }

    // ---------------------------------------------------------------- fallback

    private static final Pattern WORD_SPLIT = Pattern.compile("[\\s\\p{Z},.;:!?()\\[\\]{}<>\"'`|/\\\\、，。；：！？「」『』（）【】《》〈〉・…]+");

    /** The plain keyword search of the user's own words, used when the AI's answer cannot be used. */
    static SearchCriteria fallback(String sentence) {
        SearchCriteria c = new SearchCriteria();
        for (String w : WORD_SPLIT.split(sentence == null ? "" : sentence)) {
            if (c.keywords.size() >= MAX_TERMS) {
                break;
            }
            String t = clean(w.length() > MAX_TERM ? w.substring(0, MAX_TERM) : w);
            if (t != null && (t.length() > 1 || !t.matches("[A-Za-z0-9]")) && !c.keywords.contains(t)) {
                c.keywords.add(t);
            }
        }
        return c;
    }

    // ---------------------------------------------------------------- JSON for the browser

    JSONObject toJson() throws JSONException {
        JSONObject o = new JSONObject();
        o.put("from", new JSONArray(from)).put("to", new JSONArray(to)).put("cc", new JSONArray(cc))
            .put("people", new JSONArray(people)).put("people_match", peopleAny ? "any" : "all")
            .put("exclude_from", new JSONArray(excludeFrom)).put("exclude_terms", new JSONArray(excludeTerms))
            .put("subject_terms", new JSONArray(subjectTerms)).put("body_terms", new JSONArray(bodyTerms))
            .put("keywords", new JSONArray(keywords))
            .put("after", after == null ? "" : after.toString()).put("before", before == null ? "" : before.toString())
            .put("has_attachment", name(hasAttachment)).put("unread", name(unread)).put("flagged", name(flagged))
            .put("folder", folder.name().toLowerCase(Locale.ROOT));
        return o;
    }

    private static String name(Tri t) {
        return t.name().toLowerCase(Locale.ROOT);
    }

    // ---------------------------------------------------------------- the Zimbra query

    /**
     * The Zimbra search query for these criteria. Every value is quoted after {@link #clean}; names may carry the
     * addresses found for them in the user's address books and GAL (resolved: name -> addresses).
     *
     * @param resolved    addresses found for a name (may be empty or missing)
     * @param archiveId   the id of the user's archive folder, or 0 when there is none (then "archive" searches everywhere)
     * @param zone        the user's time zone: a date means the whole day there
     */
    String query(Map<String, List<String>> resolved, int archiveId, ZoneId zone) {
        return query(resolved, archiveId, zone, false);
    }

    /**
     * Zimbra indexes the parts of a message separately, so "-content:x" does not leave out a message whose attachment
     * part lacks x. The server therefore also runs excludedOnly = true: the same search with the excluded words as a
     * positive OR group, and drops those messages from the results.
     */
    String query(Map<String, List<String>> resolved, int archiveId, ZoneId zone, boolean excludedOnly) {
        List<String> parts = new ArrayList<>();
        orGroup(parts, "from", from, resolved);
        orGroup(parts, "to", to, resolved);
        orGroup(parts, "cc", cc, resolved);
        // people: (from:"x" OR to:"x" OR cc:"x" ...) per person, every person or any of them
        List<String> groups = new ArrayList<>();
        for (String p : people) {
            Set<String> alts = new LinkedHashSet<>();
            for (String v : withAddresses(p, resolved)) {
                for (String f : new String[] { "from", "to", "cc" }) {
                    alts.add(f + ":" + personQuote(v));
                }
            }
            groups.add("(" + String.join(" OR ", alts) + ")");
        }
        if (peopleAny && groups.size() > 1) {
            parts.add("(" + String.join(" OR ", groups) + ")");
        } else {
            parts.addAll(groups);
        }
        for (String t : subjectTerms) {
            parts.add("subject:" + quote(t));
        }
        for (String t : bodyTerms) {
            parts.add("content:" + quote(t));
        }
        for (String t : keywords) {
            parts.add(quote(t));
        }
        for (String p : excludeFrom) {   // left out: from that sender (the name and the addresses found for it)
            for (String v : withAddresses(p, resolved)) {
                parts.add("-from:" + personQuote(v));
            }
        }
        if (excludedOnly) {
            List<String> any = new ArrayList<>();
            for (String t : excludeTerms) {
                any.add("content:" + quote(t));
            }
            parts.add(any.size() == 1 ? any.get(0) : "(" + String.join(" OR ", any) + ")");
        } else {
            for (String t : excludeTerms) {
                parts.add("-content:" + quote(t));
            }
        }
        if (after != null) {   // after: is exclusive in Zimbra: one second before the first day starts
            parts.add("after:" + (after.atStartOfDay(zone).toInstant().toEpochMilli() - 1001));
        }
        if (before != null) {  // before: is exclusive: the start of the day after the last one
            parts.add("before:" + before.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli());
        }
        tri(parts, hasAttachment, "has:attachment", "-has:attachment");
        tri(parts, unread, "is:unread", "is:read");
        tri(parts, flagged, "is:flagged", "is:unflagged");
        switch (folder) {
            case INBOX:
                parts.add("inid:" + INBOX);
                break;
            case SENT:
                parts.add("underid:" + SENT);
                break;
            case DRAFTS:
                parts.add("inid:" + DRAFTS);
                break;
            case JUNK:
                parts.add("underid:" + JUNK);
                break;
            case TRASH:
                parts.add("underid:" + TRASH);
                break;
            case ARCHIVE:
                if (archiveId > 0) {
                    parts.add("underid:" + archiveId);
                    break;
                }
                // no archive folder: everywhere except Junk and Trash
                // fall through
            default:
                parts.add("-underid:" + TRASH);
                parts.add("-underid:" + JUNK);
                break;
        }
        return String.join(" ", parts);
    }

    private static void tri(List<String> parts, Tri t, String yes, String no) {
        if (t == Tri.YES) {
            parts.add(yes);
        } else if (t == Tri.NO) {
            parts.add(no);
        }
    }

    /** field:"a" OR field:"b" OR field:"found@address" ... in parentheses when more than one */
    /** a name or address in quotes; a one-character CJK name gets the server's prefix search */
    static String personQuote(String v) {
        String q = quote(v);
        if (oneCjkCharacter(v)) {
            // a one-character name (a Chinese surname such as 王): Zimbra indexes CJK names in pairs of characters,
            // so only a prefix search finds it. The * is added here by the server, never taken from a value.
            q = q.substring(0, q.length() - 1) + "*\"";
        }
        return q;
    }

    /** the person itself and the valid addresses found for it */
    private static List<String> withAddresses(String p, Map<String, List<String>> resolved) {
        List<String> out = new ArrayList<>();
        out.add(p);
        List<String> found = resolved == null ? null : resolved.get(p);
        for (String a : found == null ? Collections.<String>emptyList() : found) {
            if (ADDRESS.matcher(a).matches() && !out.contains(a)) {
                out.add(a);
            }
        }
        return out;
    }

    private static void orGroup(List<String> parts, String field, List<String> values, Map<String, List<String>> resolved) {
        Set<String> alts = new LinkedHashSet<>();
        for (String v : values) {
            String q = personQuote(v);
            alts.add(field + ":" + q);
            List<String> found = resolved == null ? null : resolved.get(v);
            for (Iterator<String> it = (found == null ? Collections.<String>emptyList() : found).iterator(); it.hasNext();) {
                String a = it.next();
                if (ADDRESS.matcher(a).matches()) {
                    alts.add(field + ":" + quote(a));
                }
            }
        }
        if (alts.size() == 1) {
            parts.add(alts.iterator().next());
        } else if (alts.size() > 1) {
            parts.add("(" + String.join(" OR ", alts) + ")");
        }
    }

    /** a value in quotes; clean() already removed every quote and backslash, this only makes sure of it */
    static String quote(String v) {
        String c = clean(v);
        return "\"" + (c == null ? "" : c) + "\"";
    }

    // ---------------------------------------------------------------- dates for the prompt

    /** Today and the usual relative ranges in the user's time zone, so the model does not have to count days. */
    static String dateHints(LocalDate today) {
        LocalDate monday = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
        LocalDate firstOfMonth = today.withDayOfMonth(1);
        LocalDate lastMonthStart = firstOfMonth.minusMonths(1);
        return "today = " + today + " (" + today.getDayOfWeek().getDisplayName(java.time.format.TextStyle.FULL, Locale.ENGLISH) + ")\n"
            + "yesterday = " + today.minusDays(1) + "\n"
            + "this week = " + monday + " to " + monday.plusDays(6) + " (weeks start on Monday)\n"
            + "last week = " + monday.minusDays(7) + " to " + monday.minusDays(1) + "\n"
            + "this month = " + firstOfMonth + " to " + firstOfMonth.plusMonths(1).minusDays(1) + "\n"
            + "last month = " + lastMonthStart + " to " + firstOfMonth.minusDays(1) + "\n"
            + "this year = " + today.withDayOfYear(1) + " to " + today.withDayOfYear(1).plusYears(1).minusDays(1) + "\n"
            + "last year = " + today.withDayOfYear(1).minusYears(1) + " to " + today.withDayOfYear(1).minusDays(1);
    }
}
