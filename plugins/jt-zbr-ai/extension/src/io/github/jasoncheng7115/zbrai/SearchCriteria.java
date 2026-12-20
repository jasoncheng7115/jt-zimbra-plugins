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
 * 1.1.2: match (all | any): how the "content" criteria combine (see {@link #contentCount}); dates, folder, exclusions and
 * the Junk / Trash rule always apply on top.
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
    /** 1.1.2: subject and text words are concepts: 1-6 alternative words each (ORed), at most 4 concepts per field (ANDed);
     *  a word from the AI is short: at most 6 Chinese / Japanese / Korean characters, else 30 characters */
    static final int MAX_CONCEPTS = 4, MAX_WORDS = 6, MAX_CJK_WORD = 6, MAX_WORD = 30;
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
    /** 1.1.2: the content criteria (from, to, cc, people, subject_terms, body_terms, keywords, has_attachment, unread,
     *  flagged) are joined with OR instead of AND; effective only with two or more of them ({@link #anyOf}) */
    boolean matchAny;
    /** 1.1.1: senders and words that must not be in the mail */
    final List<String> excludeFrom = new ArrayList<>(), excludeTerms = new ArrayList<>();
    /** 1.1.2: concepts (each a list of alternative words) */
    final List<List<String>> subjectTerms = new ArrayList<>(), bodyTerms = new ArrayList<>();
    final List<String> keywords = new ArrayList<>();
    /** relaxation (1.1.2, set by {@link #relax} only): all words of all concepts as one OR group in the text;
     *  from / to / cc in either direction */
    boolean wordsAny, anyDirection;
    LocalDate after, before;
    Tri hasAttachment = Tri.ANY, unread = Tri.ANY, flagged = Tri.ANY;
    Folder folder = Folder.ANY;
    /** what the server changed or left out (shown to the user): dates_swapped, range_capped, date_out_of_range, junk_not_asked, ... */
    final Set<String> notes = new LinkedHashSet<>();
    /** 1.1.4: what the server changed, per criterion: {code, field, value} (codes, never free text), at most 20 */
    final List<String[]> hints = new ArrayList<>();

    void hint(String code, String field, String value) {
        if (hints.size() < 20) {
            hints.add(new String[] { code, field, value == null ? "" : value });
        }
    }

    JSONArray hintsJson() throws JSONException {
        JSONArray a = new JSONArray();
        for (String[] h : hints) {
            a.put(new JSONObject().put("code", h[0]).put("field", h[1]).put("value", h[2]));
        }
        return a;
    }

    /** Invalid criteria: the reason (sent back to the model once, or a 400 for the browser). */
    static final class Invalid extends Exception {
        private static final long serialVersionUID = 1L;

        Invalid(String why) {
            super(why, null, false, false);
        }
    }

    // ---------------------------------------------------------------- the AI's answer format

    private static final String CONCEPTS_SCHEMA = "{\"type\":\"array\",\"maxItems\":" + MAX_CONCEPTS + ",\"items\":{\"type\":\"array\","
        + "\"minItems\":1,\"maxItems\":" + MAX_WORDS + ",\"items\":{\"type\":\"string\",\"maxLength\":" + MAX_WORD + "}}}";

    static final JSONObject SCHEMA = LlmClient.obj("{\"type\":\"object\",\"additionalProperties\":false,"
        + "\"required\":[\"from\",\"to\",\"cc\",\"people\",\"people_match\",\"subject_terms\",\"body_terms\",\"exclude_from\","
        + "\"exclude_terms\",\"after\",\"before\",\"has_attachment\",\"folder\",\"unread\",\"flagged\",\"match\"],\"properties\":{"
        + "\"from\":{\"type\":\"array\",\"maxItems\":" + MAX_PEOPLE + ",\"items\":{\"type\":\"string\",\"maxLength\":" + MAX_PERSON + "}},"
        + "\"to\":{\"type\":\"array\",\"maxItems\":" + MAX_PEOPLE + ",\"items\":{\"type\":\"string\",\"maxLength\":" + MAX_PERSON + "}},"
        + "\"cc\":{\"type\":\"array\",\"maxItems\":" + MAX_PEOPLE + ",\"items\":{\"type\":\"string\",\"maxLength\":" + MAX_PERSON + "}},"
        + "\"people\":{\"type\":\"array\",\"maxItems\":" + MAX_PEOPLE + ",\"items\":{\"type\":\"string\",\"maxLength\":" + MAX_PERSON + "}},"
        + "\"people_match\":{\"type\":\"string\",\"enum\":[\"all\",\"any\"]},"
        + "\"exclude_from\":{\"type\":\"array\",\"maxItems\":" + MAX_PEOPLE + ",\"items\":{\"type\":\"string\",\"maxLength\":" + MAX_PERSON + "}},"
        + "\"exclude_terms\":{\"type\":\"array\",\"maxItems\":" + MAX_TERMS + ",\"items\":{\"type\":\"string\",\"maxLength\":" + MAX_TERM + "}},"
        + "\"subject_terms\":" + CONCEPTS_SCHEMA + ","
        + "\"body_terms\":" + CONCEPTS_SCHEMA + ","
        + "\"after\":{\"type\":\"string\",\"maxLength\":10},"
        + "\"before\":{\"type\":\"string\",\"maxLength\":10},"
        + "\"has_attachment\":{\"type\":\"string\",\"enum\":[\"not_mentioned\",\"yes\",\"no\"]},"
        + "\"folder\":{\"type\":\"string\",\"enum\":[\"any\",\"inbox\",\"sent\",\"drafts\",\"archive\",\"junk\",\"trash\"]},"
        + "\"unread\":{\"type\":\"string\",\"enum\":[\"not_mentioned\",\"yes\",\"no\"]},"
        + "\"flagged\":{\"type\":\"string\",\"enum\":[\"not_mentioned\",\"yes\",\"no\"]},"
        + "\"match\":{\"type\":\"string\",\"enum\":[\"all\",\"any\"]}}}");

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
        concepts(o, "subject_terms", c.subjectTerms, allowKeywords, c.notes);
        concepts(o, "body_terms", c.bodyTerms, allowKeywords, c.notes);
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
        Object mt = o.opt("match");
        if (mt != null && mt != JSONObject.NULL) {
            String v = mt instanceof String ? ((String) mt).trim().toLowerCase(Locale.ROOT) : null;
            if (v == null || !(v.isEmpty() || v.equals("all") || v.equals("any"))) {
                throw new Invalid("match must be all or any");
            }
            c.matchAny = v.equals("any");
        }
        if (c.matchAny && c.contentCount() == 0) {
            if (allowKeywords) {   // the browser: refused (the page never sends it)
                throw new Invalid("match any needs search criteria joined by or (people, from, to, cc, subject_terms, body_terms, "
                    + "has_attachment, unread or flagged); dates, folder and exclusions always apply: use all");
            }
            c.matchAny = false;    // the AI: the same search either way (nothing to join), not worth throwing the answer away
        }
        return c;
    }

    /**
     * How many "content" criteria are set: from, to, cc, people (each list counts once), subject_terms, body_terms,
     * keywords (each list once: its words stay ANDed), has_attachment, unread, flagged. match = any joins these with OR.
     */
    int contentCount() {
        int n = 0;
        for (List<?> l : List.of(from, to, cc, people, subjectTerms, bodyTerms, keywords)) {
            n += l.isEmpty() ? 0 : 1;
        }
        for (Tri t : new Tri[] { hasAttachment, unread, flagged }) {
            n += t == Tri.ANY ? 0 : 1;
        }
        return n;
    }

    /** match = any in effect: asked for and at least two content criteria (with one it is the same as all) */
    boolean anyOf() {
        return matchAny && contentCount() >= 2;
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

    /**
     * Concepts: a list of at most MAX_CONCEPTS entries, each a list of 1-MAX_WORDS alternative words, or a single string
     * (a concept of one word: the browser's flat lists of 1.1.1 and words typed by the user). From the AI (fromBrowser
     * false) every word is short (MAX_CJK_WORD characters when it has a CJK character, else MAX_WORD); from the browser at
     * most MAX_TERM. Words without a letter or digit are dropped, so are concepts left empty and repeated concepts.
     */
    private static void concepts(JSONObject o, String key, List<List<String>> out, boolean fromBrowser, Set<String> notes) throws Invalid {
        Object raw = o.opt(key);
        if (raw == null || raw == JSONObject.NULL) {
            return;
        }
        JSONArray a = raw instanceof String ? new JSONArray().put(raw) : raw instanceof JSONArray ? (JSONArray) raw : null;
        if (a == null) {
            throw new Invalid(key + " must be a list of concepts (lists of words)");
        }
        if (a.length() > MAX_CONCEPTS) {
            throw new Invalid(key + " has more than " + MAX_CONCEPTS + " concepts");
        }
        for (int i = 0; i < a.length(); i++) {
            Object v = a.opt(i);
            JSONArray words = v instanceof String ? new JSONArray().put(v) : v instanceof JSONArray ? (JSONArray) v : null;
            if (words == null) {
                throw new Invalid(key + " must be a list of concepts (lists of words)");
            }
            if (words.length() > MAX_WORDS) {
                throw new Invalid(key + ": a concept has at most " + MAX_WORDS + " words");
            }
            List<String> concept = new ArrayList<>();
            for (int j = 0; j < words.length(); j++) {
                Object w = words.opt(j);
                if (!(w instanceof String)) {
                    throw new Invalid(key + ": words must be strings");
                }
                String ws = (String) w;
                if (ws.length() > MAX_TERM) {
                    throw new Invalid(key + ": words must be short: one word per entry, never a sentence or a clause");
                }
                if (!fromBrowser && tooLong(ws)) {
                    notes.add("words_cleaned");   // a clause from the AI: left out (the other words of the concept stay)
                    continue;
                }
                String t = clean(ws);
                if (t != null && !concept.contains(t)) {
                    concept.add(t);
                }
            }
            if (!concept.isEmpty() && !out.contains(concept)) {
                out.add(concept);
            }
        }
    }

    /** a word from the AI: too long (Chinese characters: more than MAX_CJK_WORD; with kana, which spells words out
     *  (ネットワーク障害): more than twice that; else more than MAX_WORD) */
    static boolean tooLong(String w) {
        int n = w.codePointCount(0, w.length());
        boolean kana = w.codePoints().anyMatch(cp -> Character.UnicodeScript.of(cp) == Character.UnicodeScript.HIRAGANA
            || Character.UnicodeScript.of(cp) == Character.UnicodeScript.KATAKANA);
        return kana ? n > MAX_CJK_WORD * 2 : w.codePoints().anyMatch(SearchCriteria::cjk) ? n > MAX_CJK_WORD : n > MAX_WORD;
    }

    static boolean cjk(int cp) {
        Character.UnicodeScript sc = Character.UnicodeScript.of(cp);
        return sc == Character.UnicodeScript.HAN || sc == Character.UnicodeScript.HIRAGANA || sc == Character.UnicodeScript.KATAKANA
            || sc == Character.UnicodeScript.HANGUL;
    }

    /** every word of the concepts, in order */
    static List<String> words(List<List<String>> concepts) {
        List<String> out = new ArrayList<>();
        for (List<String> c : concepts) {
            out.addAll(c);
        }
        return out;
    }

    /** removes a word (case-insensitive) from every concept; concepts left empty are dropped; true when one was removed */
    static boolean removeWord(List<List<String>> concepts, java.util.function.Predicate<String> which) {
        boolean any = false;
        for (List<String> c : concepts) {
            any |= c.removeIf(which);
        }
        concepts.removeIf(List::isEmpty);
        return any;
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
        return clean(s, MAX_TERM);
    }

    /** clean() with a cap: NFC can make a value longer (U+0958 -> two characters); the result stays within max
     *  characters (cut at a code point), so it is accepted again when the browser sends it back */
    static String clean(String s, int max) {
        if (s == null) {
            return null;
        }
        String t = Normalizer.normalize(s, Normalizer.Form.NFC);
        if (t.length() > max) {
            int end = t.offsetByCodePoints(0, t.codePointCount(0, max));
            if (end > max) {
                end = t.offsetByCodePoints(end, -1);   // a surrogate pair across the cap: left out whole
            }
            t = t.substring(0, end);
        }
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
        String t = clean(s, MAX_PERSON);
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

    /** the words that join criteria with "or" (1.1.2): match = any from the AI only when the sentence has one
     *  (Japanese か, but not in から, ですか, どうか) */
    private static final Pattern ASKS_OR = Pattern.compile("(?i)\\b(?:or|either)\\b|或|還是|还是|(?<![すう])か(?!ら)|または|もしくは|いずれか|あるいは");
    /** at most this many characters between two values of one field and the "or" that joins them (王經理或陳小姐: 經理或) */
    private static final int OR_GAP = 12;

    /**
     * The AI may choose match = any only when the sentence says "or" in some form, and not when every "or" only stands
     * between two values the AI put into one field ("Peter or Mary", 王經理或陳小姐, 報價或估價單: those values are
     * already alternatives, or words of one field); otherwise all and a note.
     */
    void matchAsked(String sentence) {
        if (!matchAny) {
            return;
        }
        String s = sentence == null ? "" : sentence.length() > MAX_TEXT ? sentence.substring(0, MAX_TEXT) : sentence;
        String low = s.toLowerCase(Locale.ROOT);
        java.util.regex.Matcher m = ASKS_OR.matcher(s);
        boolean said = false, joinsCriteria = false;
        while (m.find()) {
            said = true;
            if (!betweenValues(low, m.start(), m.end())) {
                joinsCriteria = true;
                break;
            }
        }
        if (!said) {
            matchAny = false;
            notes.add("match_not_asked");
        } else if (!joinsCriteria) {
            matchAny = false;
            notes.add("match_same_field");
        }
    }

    /** an "or" at [start, end) that stands between two values of one list field (each found in the sentence) */
    private boolean betweenValues(String low, int start, int end) {
        for (List<String> l : List.of(from, to, cc, people, words(subjectTerms), words(bodyTerms))) {
            for (int i = 0; i < l.size(); i++) {
                String a = l.get(i).toLowerCase(Locale.ROOT);
                int ia = low.lastIndexOf(a, start - a.length());
                if (a.isEmpty() || ia < 0 || start - (ia + a.length()) > OR_GAP) {
                    continue;
                }
                for (int j = 0; j < l.size(); j++) {
                    String b = l.get(j).toLowerCase(Locale.ROOT);
                    int ib = j == i || b.isEmpty() ? -1 : low.indexOf(b, end);
                    if (ib >= 0 && ib - end <= OR_GAP) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /**
     * Re-checks the date range against today in the user's time zone: dates before 1990 or more than a year ahead are
     * dropped, a reversed range is swapped, a range longer than MAX_SPAN_DAYS is shortened from the start.
     */
    void checkDates(LocalDate today) {
        LocalDate max = today.plusYears(1);
        if (after != null && (after.isBefore(MIN_DATE) || after.isAfter(max))) {
            hint("date_dropped", "after", after.toString());
            after = null;
            notes.add("date_out_of_range");
        }
        if (before != null && (before.isBefore(MIN_DATE) || before.isAfter(max))) {
            hint("date_dropped", "before", before.toString());
            before = null;
            notes.add("date_out_of_range");
        }
        if (after != null && before != null && after.isAfter(before)) {
            LocalDate x = after;
            after = before;
            before = x;
            notes.add("dates_swapped");
            hint("date_swapped", "after", after.toString());
        }
        if (after != null && before != null && after.plusDays(MAX_SPAN_DAYS).isBefore(before)) {
            after = before.minusDays(MAX_SPAN_DAYS);
            notes.add("range_capped");
        }
    }

    /** 1.1.2: a whole year said with a year marker: 2025年 (also 年中, 年の, 年的), in / during / throughout / for / of 2025,
     *  the year 2025; not 年度 (a fiscal year) */
    private static final Pattern ANY_YEAR = Pattern.compile("(?<![0-9])(?:19|20)[0-9]{2}(?![0-9])");
    private static final String[] YEAR_BEFORE = { "in", "during", "throughout", "for", "of", "year" };

    /**
     * The first year written as a whole year (checked in code, no regular expression: linear): 2025年 (not 2025年度),
     * in / during / throughout / for / of 2025, (the whole) year 2025. null when there is none.
     */
    static String yearMarked(String s) {
        java.util.regex.Matcher m = ANY_YEAR.matcher(s);
        String low = s.toLowerCase(Locale.ROOT);
        while (m.find()) {
            int e = m.end();
            while (e < s.length() && Character.isWhitespace(s.charAt(e))) {
                e++;
            }
            if (e < s.length() && s.charAt(e) == '年') {
                int k = e + 1;
                while (k < s.length() && Character.isWhitespace(s.charAt(k))) {
                    k++;
                }
                if (k >= s.length() || s.charAt(k) != '度') {
                    return m.group();
                }
                continue;
            }
            String before = low.substring(Math.max(0, m.start() - 40), m.start()).trim();
            for (String strip : new String[] { "the whole year", "the year" }) {
                if (before.endsWith(strip) && (before.length() == strip.length() || !Character.isLetter(before.charAt(before.length() - strip.length() - 1)))) {
                    before = before.substring(0, before.length() - strip.length()).trim();
                    if (before.isEmpty()) {
                        return m.group();   // "the year 2025"
                    }
                    break;
                }
            }
            for (String w : YEAR_BEFORE) {
                if (before.endsWith(w) && (before.length() == w.length() || !Character.isLetter(before.charAt(before.length() - w.length() - 1)))) {
                    return m.group();
                }
            }
        }
        return null;
    }

    /** anything that narrows or opens the year: months, days, quarters, halves, relative dates, range words (anywhere) */
    private static final Pattern NOT_WHOLE_YEAR = Pattern.compile("(?i)[0-9０-９一二三四五六七八九十]\\s*(?:月|日|號|号)"
        + "|(?<![0-9])[0-9]{1,2}\\s*[/.]\\s*[0-9]{1,2}(?![0-9])"
        + "|\\b(?:jan|feb|mar|apr|may|jun|jul|aug|sep|sept|oct|nov|dec)(?:[a-z]*)\\b|\\b(?:q[1-4]|h[12]|quarters?|half|weeks?|months?|today"
        + "|yesterday|tomorrow|ago|recent|recently|since|after|before|until|till|onwards?|later|earlier|between)\\b"
        + "|\\b(?:last|this|next|past)\\s+years?\\b"
        + "|[個个今先来來本下上]\\s*月|季|半年|上旬|中旬|下旬|前半|後半|週|今天|昨天|今日|昨日|去年|今年|明年|昨年|來年|来年|最近"
        + "|以降|以後|以后|之後|之后|以前|之前|以來|以来|為止|为止|至今|今まで|現在まで"
        // a range word right before or after the year: 從 2025 年, to 2025, by 2025, 2025年から / まで / 起 / 前 / 後
        + "|(?:從|从|自|到|至|迄|\\bby|\\bfrom|\\bto|\\bthrough)\\s*(?:the\\s+(?:end|start|beginning)\\s+of\\s+)?(?:the\\s+year\\s+)?(?:19|20)[0-9]{2}"
        + "|(?:19|20)[0-9]{2}\\s*年?\\s*(?:的\\s*)?(?:から|まで|より|起|開始|开始|前|後|后)");

    /**
     * 1.1.2: "2025年の…", "in 2025", "during 2025" means the whole year. When the sentence names exactly one year that way and
     * nothing that narrows or opens it (no month, day, quarter, relative date or range word such as since / 以降 / 之後), a
     * missing bound is set to the year's first or last day: only when the model gave no bound or one bound inside that
     * year; a bound outside the year, or both bounds, are left as they are.
     */
    void yearSaid(String sentence) {
        String s = sentence == null ? "" : sentence.length() > MAX_TEXT ? sentence.substring(0, MAX_TEXT) : sentence;
        String y = yearMarked(s);
        if (y == null) {
            return;
        }
        java.util.regex.Matcher all = ANY_YEAR.matcher(s);
        while (all.find()) {
            if (!all.group().equals(y)) {
                return;   // another year in the sentence (a range, a document number ...)
            }
        }
        if (NOT_WHOLE_YEAR.matcher(s).find()) {
            return;
        }
        LocalDate start = LocalDate.of(Integer.parseInt(y), 1, 1), end = LocalDate.of(Integer.parseInt(y), 12, 31);
        boolean afterIn = after != null && !after.isBefore(start) && !after.isAfter(end);
        boolean beforeIn = before != null && !before.isBefore(start) && !before.isAfter(end);
        if (after == null && before == null) {
            after = start;
            before = end;
        } else if (after != null && before == null && afterIn) {
            before = end;
        } else if (before != null && after == null && beforeIn) {
            after = start;
        } else {
            return;
        }
        notes.add("year_completed");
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
        for (List<List<String>> l : List.of(subjectTerms, bodyTerms)) {
            if (removeWord(l, t -> names.contains(t.toLowerCase(Locale.ROOT)) || dated && DATE_WORD.matcher(t).matches())) {
                notes.add("terms_cleaned");
            }
        }
        // a concept both in the subject and in the text: the subject alone means the same (the text search covers the subject)
        bodyTerms.removeIf(subjectTerms::contains);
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
        // "排除nextcloud通知" read as the sender Nextcloud plus the word 通知: the bare word would leave out every notice
        if (!excludeFrom.isEmpty() && excludeTerms.removeIf(t -> BARE_NOTICE.matcher(t).matches())) {
            notes.add("terms_cleaned");
        }
        // a person named in from / to / cc is not also an "any direction" person
        List<String> directed = new ArrayList<>();
        for (List<String> l : List.of(from, to, cc)) {
            for (String p : l) {
                directed.add(p.toLowerCase(Locale.ROOT));
            }
        }
        people.removeIf(p -> directed.contains(p.toLowerCase(Locale.ROOT)));
        if (people.size() < 2) {
            peopleAny = false;   // after the cleaning above (1.1.2 fix: a person also in from was counted)
        }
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
        removeWord(bodyTerms, t -> t.equalsIgnoreCase(v));
        people.removeIf(t -> t.equalsIgnoreCase(v));
        notes.add("exclude_from_sentence");
    }

    /** a notification word alone (1.1.2): the excluded sender already says whose notices are meant */
    private static final Pattern BARE_NOTICE = Pattern.compile("(?i)^(?:通知(?:信|郵件|信件|メール)?|お知らせ|notifications?|notices?|alerts?|の通知)$");

    /** "X 通知", "X notifications", "X の通知": X is the sender of notification mails (checked on terms of at most 60 characters) */
    private static final Pattern NOTICE = Pattern.compile("(?i)^(\\S.{0,40}?)\\s*(?:的)?(?:通知(?:信|郵件|信件|メール)?|notifications?|notices?|alerts?|の通知)$");

    /** Moves a body term to people (the server found it is a person the user writes with). */
    boolean termToPerson(String term) {
        if (!bodyTerms.remove(List.of(term))) {   // a concept of this one word only
            return false;
        }
        if (people.size() < MAX_PEOPLE && !people.contains(term)) {
            people.add(term);
        }
        notes.add("terms_to_people");
        return true;
    }

    // ---------------------------------------------------------------- 1.1.2: words of the AI, relaxation

    /**
     * Filler, intent and generic words that rarely stand verbatim in the mail that is wanted ("相關" in "硬體相關郵件",
     * "about", "の件"). Documented in docs/PLAN.md section 21. Removed from a concept; a concept left empty is dropped, but
     * only while another concept with a real word remains (a request of generic words only keeps them).
     */
    static final Set<String> STOP_WORDS = Set.of(
        // zh
        "相關", "相关", "有關", "有关", "關於", "关于", "問題", "问题", "事情", "事項", "事项", "內容", "内容", "資料", "资料", "東西", "东西",
        "部分", "方面", "情況", "情况", "狀況", "状况", "郵件", "邮件", "信件", "信", "的事", "幫", "帮", "估算", "那封", "這封", "一封",
        "有的", "所有", "全部", "東東",
        // ja
        "件", "関連", "関係", "について", "に関する", "こと", "もの", "メール", "の件", "あれ", "それ", "など", "ほど",
        // en
        "the", "a", "an", "about", "regarding", "re", "related", "relating", "stuff", "things", "thing", "matter", "matters", "issue",
        "issues", "info", "information", "content", "mail", "mails", "email", "emails", "message", "messages", "concerning", "some",
        "any", "all", "estimate", "estimation", "from", "with", "whose", "contain", "contains", "containing");

    /** words that only repeat the attachment / unread / flagged criteria (1.1.2) */
    static final Set<String> FLAG_WORDS = Set.of("附件", "附檔", "附加檔案", "添付", "添付ファイル", "attachment", "attachments", "attached",
        "attached file", "未讀", "未讀信", "未読", "unread", "旗標", "星號", "フラグ", "flagged", "flag", "starred");

    /** the particles 的 / の between two parts of a CJK word: "硬體的規格" -> 硬體, 規格 */
    private static final Pattern PARTICLE = Pattern.compile("(?<=[\\p{IsHan}\\p{IsKatakana}A-Za-z0-9])[的の](?=[\\p{IsHan}\\p{IsKatakana}A-Za-z0-9])");

    static boolean stop(String w) {
        return STOP_WORDS.contains(w.toLowerCase(Locale.ROOT)) || isRole(w);
    }

    /**
     * 1.1.4: role and generic person words: not a person to search for (no name, no address) and, as a text word, only
     * when nothing else is asked ("主旨有客戶兩個字"). Documented in docs/PLAN.md section 23.
     */
    static final Set<String> ROLE_WORDS = Set.of(
        // zh
        "客戶", "客户", "顧客", "顾客", "廠商", "厂商", "供應商", "供应商", "經銷商", "经销商", "同事", "主管", "老闆", "老板", "上司", "部屬",
        "部属", "老師", "老师", "朋友", "對方", "对方", "大家", "所有人", "某人", "經理", "经理", "業務", "業者", "會計", "会计", "甲方", "乙方",
        "業務部", "业务部", "財務", "财务", "人資", "人资", "人事", "總務", "总务", "資訊室", "客人", "業主", "窗口", "承辦", "承辦人", "主任",
        "老闆娘", "公司", "我方",
        // en
        "customer", "customers", "client", "clients", "vendor", "vendors", "supplier", "suppliers", "partner", "partners", "colleague",
        "colleagues", "boss", "manager", "managers", "someone", "somebody", "everyone", "everybody", "team", "coworker", "coworkers",
        "sales", "accounting", "hr", "finance", "legal", "support", "sales department", "accounting department", "the customer", "the client",
        // ja
        "お客様", "お客さま", "お客", "取引先", "仕入先", "同僚", "部下", "皆さん", "みなさん", "先方", "担当者", "部長", "課長",
        "営業", "営業部", "経理", "総務");   // 顧客, 上司: above

    static boolean isRole(String v) {
        return v != null && ROLE_WORDS.contains(v.trim().toLowerCase(Locale.ROOT));
    }

    /** the user, never a person to search for */
    static final Set<String> SELF_WORDS = Set.of("me", "myself", "i", "user", "the user", "我", "我自己", "自己", "本人", "私", "自分", "わたし", "僕", "俺");

    /**
     * 1.1.4: person consistency (the AI's answer): the user is no person criterion (me, 我, 私 and the user's own name or
     * addresses, selfNames); a name both left out and wanted stays wanted unless the sentence leaves it out explicitly;
     * a name in from and in to / cc keeps the sentence's direction, else becomes "people".
     */
    void peopleConsistent(String sentence, Set<String> selfNames) {
        String s = sentence == null ? "" : sentence.length() > MAX_TEXT ? sentence.substring(0, MAX_TEXT) : sentence;
        String low = s.toLowerCase(Locale.ROOT);
        removeSelf(selfNames);
        for (String v : new ArrayList<>(excludeFrom)) {
            boolean wanted = from.contains(v) || to.contains(v) || cc.contains(v) || people.contains(v);
            if (wanted && !excludedInSentence(low, v.toLowerCase(Locale.ROOT))) {
                excludeFrom.remove(v);
                notes.add("terms_cleaned");
            }
        }
        for (String v : new ArrayList<>(from)) {
            if (!to.contains(v) && !cc.contains(v)) {
                continue;
            }
            String vl = v.toLowerCase(Locale.ROOT);
            boolean saysFrom = low.contains("from " + vl) || low.contains(vl + "寄") || low.contains(vl + " 寄") || low.contains(vl + "から")
                || low.contains(vl + "さんから");
            boolean saysTo = low.contains("to " + vl) || low.contains("給" + vl) || low.contains("給 " + vl) || low.contains(vl + "宛")
                || low.contains(vl + "さん宛");
            to.remove(v);
            cc.remove(v);
            if (saysFrom == saysTo) {
                from.remove(v);
                if (!people.contains(v) && people.size() < MAX_PEOPLE) {
                    people.add(v);
                }
            } else if (saysTo) {
                from.remove(v);
                if (!to.contains(v)) {
                    to.add(v);
                }
            }
        }
        if (people.size() < 2) {
            peopleAny = false;
        }
    }

    /** the user (me, 我, 私 ..., and the user's own name and addresses when known) is no person criterion */
    void removeSelf(Set<String> selfNames) {
        for (List<String> l : List.of(from, to, cc, people, excludeFrom)) {
            l.removeIf(v -> SELF_WORDS.contains(v.toLowerCase(Locale.ROOT)) || selfNames != null && selfNames.contains(v.toLowerCase(Locale.ROOT)));
        }
        if (people.size() < 2) {
            peopleAny = false;
        }
    }

    private static final Pattern EXCL_BEFORE = Pattern.compile("(?:排除|不要|除了|不含|不包括|\\bnot|\\bexcept|\\bwithout|\\bexcluding|\\bno)\\s{0,3}(?:from\\s{1,3})?$");
    private static final Pattern EXCL_AFTER = Pattern.compile("^\\s{0,3}(?:さん|様)?(?:から)?(?:の\\s{0,2}\\S{0,4}?)?(?:は)?\\s{0,2}(?:除く|除いて|以外)");

    /** the sentence leaves this name out explicitly: 排除 / 不要 / 除了 X, not / except / without (from) X, X 以外 / X は除く */
    private static boolean excludedInSentence(String low, String name) {
        int i = low.indexOf(name);
        while (i >= 0) {
            String before = low.substring(Math.max(0, i - 12), i);
            String after = low.substring(i + name.length(), Math.min(low.length(), i + name.length() + 12));
            if (EXCL_BEFORE.matcher(before).find() || EXCL_AFTER.matcher(after).find()) {
                return true;
            }
            i = low.indexOf(name, i + 1);
        }
        return false;
    }

    /** 1.1.4: role words are left out of from / to / cc / people / exclude_from (the AI's answer); a note says so */
    void dropRoles() {
        boolean any = false;
        String[] fields = { "from", "to", "cc", "people", "exclude_from" };
        List<List<String>> lists = List.of(from, to, cc, people, excludeFrom);
        for (int i = 0; i < lists.size(); i++) {
            for (String v : new ArrayList<>(lists.get(i))) {
                if (isRole(v)) {
                    lists.get(i).remove(v);
                    hint("role_word_dropped", fields[i], v);
                    any = true;
                }
            }
        }
        if (people.size() < 2) {
            peopleAny = false;
        }
        if (any) {
            notes.add("roles_dropped");
        }
    }

    /** the user as the sender: 我寄的 / 我寄給 / 我發的 / 我回覆, I sent / my sent, 私が送った / 送信済み, 寄件備份 ... */
    private static final Pattern SAYS_I_SENT = Pattern.compile("(?i)我[^，。,.]{0,6}?(?:寄|發(?!票)|发(?!票)|回覆|回复|回信|回|傳|传|轉寄|转寄|cc|副本)|寄件備份|已寄出|"
        + "\\b(?:i|we)\\s+(?:have\\s+|had\\s+|just\\s+)?(?:sent|send|wrote|write|replied|reply|emailed|forwarded|mailed|cc'?d|ccd|copied)\\b|"
        + "\\bmy\\s+(?:sent|replies|reply|answers?|response|forwards?|emails?\\s+to|mails?\\s+to|messages?\\s+to)\\b|\\bsent\\s+(?:items|folder)\\b|"
        + "(?:私|わたし|自分|僕|俺)(?:が|の|から)?[^。、,.]{0,12}?(?:送|出し|返信|転送)|送信済み|送信したメール|送信トレイ");
    /** the user as the RECIPIENT: 寄給我 / 給我的 / 發給我, sent to me / to me, 私宛 / 私に送 */
    private static final Pattern SAYS_TO_ME = Pattern.compile("(?i)(?:寄|發|发|傳|传|轉|转|回)給我|給我的|\\b(?:sent|mailed|forwarded|addressed|written)\\s+to\\s+me\\b|"
        + "\\bto\\s+me\\b|私宛|私あて|私に(?:送|届)|自分宛");

    /** Japanese leaves the subject out: 「今月送信した…」 is the user; 「佐藤さんが（顧客に）送った」 names another sender (が before it) */
    private static final Pattern JA_SENT = Pattern.compile("送信した|送った|送付した");

    /**
     * 1.1.4: folder "sent" only when the user is the sender. When the AI also names someone else as sender or
     * correspondent (from / people) and the sentence has no first-person sending phrase, the folder goes back to all
     * (with a note): 「freedom 寄給客戶的信」 is mail Freedom sent, not the user's sent folder.
     */
    void sentAsked(String sentence) {
        if (folder != Folder.SENT) {
            return;
        }
        String s0 = sentence == null ? "" : sentence;
        if (SAYS_TO_ME.matcher(s0).find() && !SAYS_I_SENT.matcher(SAYS_TO_ME.matcher(s0).replaceAll(" ")).find()) {
            folder = Folder.ANY;   // "invoices sent to me": the user received them
            notes.add("sent_not_asked");
            hint("folder_inferred_dropped", "folder", "sent");
            return;
        }
        if (from.isEmpty() && people.isEmpty()) {
            return;
        }
        String sx = sentence == null ? "" : sentence;
        java.util.regex.Matcher ja = JA_SENT.matcher(sx);
        boolean jaSelf = ja.find() && sx.substring(0, ja.start()).indexOf('が') < 0;
        if (!SAYS_I_SENT.matcher(sx).find() && !jaSelf) {
            folder = Folder.ANY;
            notes.add("sent_not_asked");
            hint("folder_inferred_dropped", "folder", "sent");
        }
    }

    /**
     * The AI's words made searchable (1.1.2, after the AI step): a word joined by 的 / の is split into its parts (each an
     * alternative of the same concept; a part of one character is left out), filler and generic words are dropped
     * (STOP_WORDS) unless nothing else would remain, repeated words and concepts are removed, at most MAX_WORDS words.
     */
    void cleanWords() {
        boolean changed = false;
        for (List<List<String>> field : List.of(subjectTerms, bodyTerms)) {
            for (int i = 0; i < field.size(); i++) {
                List<String> out = new ArrayList<>();
                for (String w : field.get(i)) {
                    String[] parts = PARTICLE.split(w);
                    boolean split = parts.length > 1;
                    for (String part : parts) {
                        String t = clean(part);
                        if (t != null && (!split || t.codePointCount(0, t.length()) > 1) && !out.contains(t)) {
                            out.add(t);
                        }
                    }
                    changed |= split;
                }
                field.set(i, out.size() > MAX_WORDS ? new ArrayList<>(out.subList(0, MAX_WORDS)) : out);
            }
            field.removeIf(List::isEmpty);   // "A的B": parts of one character only, nothing left
        }
        // a concept headed by a filler or intent word (its first word: 估算 in [估算, estimate, 預算]) is what the user wants
        // to do, not what the mail says: dropped, like filler words and single CJK characters in a concept, as long as a
        // concept with a real word remains
        boolean real = false;
        for (List<String> c : concat(subjectTerms, bodyTerms)) {
            real |= !c.isEmpty() && !stop(c.get(0)) && c.stream().anyMatch(w -> !stop(w) && !oneCjkCharacter(w));
        }
        // a concept that only repeats a yes / no criterion ([附件, attachment] next to "has an attachment"): the mail's text
        // does not have to say it
        if (hasAttachment != Tri.ANY || unread != Tri.ANY || flagged != Tri.ANY) {
            for (List<List<String>> field : List.of(subjectTerms, bodyTerms)) {
                int n = field.size();
                field.removeIf(c -> c.isEmpty() || FLAG_WORDS.contains(c.get(0).toLowerCase(Locale.ROOT)));
                changed |= field.size() < n;
            }
        }
        if (real) {
            for (List<List<String>> field : List.of(subjectTerms, bodyTerms)) {
                int n = field.size();
                field.removeIf(c -> c.isEmpty() || stop(c.get(0)) || oneCjkCharacter(c.get(0)));
                changed |= field.size() < n;
                changed |= removeWord(field, w -> stop(w) || oneCjkCharacter(w));
            }
        }
        dropRepeated(subjectTerms);
        dropRepeated(bodyTerms);
        if (changed) {
            notes.add("words_cleaned");
        }
    }

    private static List<List<String>> concat(List<List<String>> a, List<List<String>> b) {
        List<List<String>> out = new ArrayList<>(a);
        out.addAll(b);
        return out;
    }

    private static final Pattern ASKS_SUBJECT = Pattern.compile("(?i)\\b(?:subject|title|titled|headline)\\b|主旨|標題|标题|主題|件名|タイトル|題名");

    /** Subject words only when the sentence speaks of the subject; otherwise they are text words (the text covers the subject). */
    void subjectAsked(String sentence) {
        if (subjectTerms.isEmpty() || ASKS_SUBJECT.matcher(sentence == null ? "" : sentence).find()) {
            return;
        }
        for (List<String> c : subjectTerms) {
            if (!bodyTerms.contains(c) && bodyTerms.size() < MAX_CONCEPTS) {
                bodyTerms.add(c);
            }
        }
        subjectTerms.clear();
        notes.add("words_cleaned");
    }

    private static void dropRepeated(List<List<String>> concepts) {
        List<List<String>> seen = new ArrayList<>();
        concepts.removeIf(c -> {
            if (seen.contains(c)) {
                return true;
            }
            seen.add(c);
            return false;
        });
        concepts.removeIf(List::isEmpty);
    }

    /** the relaxation steps, in the order they are tried */
    static final String[] RELAX_STEPS = { "split", "any_word", "direction", "any_person" };

    /** a copy of these criteria (the strict ones stay as they are while relaxed ones are tried) */
    SearchCriteria copy() {
        SearchCriteria c = new SearchCriteria();   // a deep copy of the fields (no parse round trip)
        for (List<String>[] pair : pairs(c)) {
            pair[1].addAll(pair[0]);
        }
        for (List<String> concept : subjectTerms) {
            c.subjectTerms.add(new ArrayList<>(concept));
        }
        for (List<String> concept : bodyTerms) {
            c.bodyTerms.add(new ArrayList<>(concept));
        }
        c.peopleAny = peopleAny;
        c.matchAny = matchAny;
        c.after = after;
        c.before = before;
        c.hasAttachment = hasAttachment;
        c.unread = unread;
        c.flagged = flagged;
        c.folder = folder;
        c.notes.addAll(notes);
        c.wordsAny = wordsAny;
        c.anyDirection = anyDirection;
        return c;
    }

    @SuppressWarnings("unchecked")
    private List<String>[][] pairs(SearchCriteria c) {
        return new List[][] { { from, c.from }, { to, c.to }, { cc, c.cc }, { people, c.people }, { excludeFrom, c.excludeFrom },
            { excludeTerms, c.excludeTerms }, { keywords, c.keywords } };
    }

    /**
     * One relaxation step (1.1.2), on top of the steps before it. Never touches people's names, exclusions, dates, folder
     * or the yes / no flags. Returns false when the step has nothing to change.
     *   split       long CJK words split into two-character words, Latin phrases into words; filler words dropped
     *   any_word    every word of every concept (subject words searched in the text too) as one OR group
     *   direction   from / to / cc in either direction
     *   any_person  several people: any of them
     */
    boolean relax(String step) {
        switch (step) {
            case "split":
                return splitWords(subjectTerms) | splitWords(bodyTerms);
            case "any_word":
                if (wordsAny || words(subjectTerms).size() + words(bodyTerms).size() + keywords.size() < 2 && subjectTerms.isEmpty()) {
                    return false;
                }
                wordsAny = true;
                return true;
            case "direction":
                if (anyDirection || from.isEmpty() && to.isEmpty() && cc.isEmpty()) {
                    return false;
                }
                anyDirection = true;
                return true;
            case "any_person":
                if (peopleAny || people.size() < 2) {
                    return false;
                }
                peopleAny = true;
                return true;
            default:
                return false;
        }
    }

    private static final Pattern LATIN_SPACE = Pattern.compile("\\s+");

    /** step "split": in each concept, a CJK run of 3 or more characters becomes 2-character words, a Latin phrase its words */
    private static boolean splitWords(List<List<String>> concepts) {
        boolean changed = false;
        for (int i = 0; i < concepts.size(); i++) {
            List<String> out = new ArrayList<>();
            for (String w : concepts.get(i)) {
                List<String> parts = splitWord(w);
                changed |= parts.size() != 1 || !parts.get(0).equals(w);
                for (String p : parts) {
                    if (!out.contains(p) && out.size() < MAX_WORDS * 2) {
                        out.add(p);
                    }
                }
            }
            List<String> kept = new ArrayList<>(out);
            kept.removeIf(SearchCriteria::stop);
            if (!kept.isEmpty() && kept.size() < out.size()) {
                changed = true;
                out = kept;
            }
            concepts.set(i, out);
        }
        concepts.removeIf(List::isEmpty);
        return changed;
    }

    /** "硬體估算" -> 硬體, 估算; "報價單" -> 報價, 價單; "quarterly report" -> quarterly, report; a stop word alone stays */
    static List<String> splitWord(String w) {
        List<String> out = new ArrayList<>();
        if (w.contains(" ")) {
            for (String p : LATIN_SPACE.split(w)) {
                String t = clean(p);
                if (t != null && !out.contains(t)) {
                    out.add(t);
                }
            }
            return out.isEmpty() ? List.of(w) : out;
        }
        int[] cps = w.codePoints().toArray();
        boolean allHan = cps.length >= 3;
        for (int cp : cps) {
            allHan &= Character.UnicodeScript.of(cp) == Character.UnicodeScript.HAN;
        }
        if (!allHan) {
            return List.of(w);
        }
        if (cps.length == 3) {
            out.add(new String(cps, 0, 2));
            out.add(new String(cps, 1, 2));
            return out;
        }
        for (int k = 0; k < cps.length; k += 2) {
            int len = cps.length - k == 3 ? 3 : Math.min(2, cps.length - k);
            out.add(new String(cps, k, len));
            if (len == 3) {
                break;
            }
        }
        return out;
    }

    /**
     * 1.1.4: a name found nowhere (address books, GAL, the user's mail headers) is not used as a person: it becomes a text
     * word (an excluded sender becomes an excluded word), with a hint. Returns false when nothing was changed.
     */
    boolean personToText(String name) {
        boolean moved = false;
        for (List<String> l : List.of(from, to, cc, people)) {
            if (l.remove(name)) {
                moved = true;
            }
        }
        if (moved) {
            if (bodyTerms.size() < MAX_CONCEPTS && !bodyTerms.contains(List.of(name))) {
                bodyTerms.add(new ArrayList<>(List.of(name)));
            }
            hint("person_unknown", "body_terms", name);
        }
        if (excludeFrom.remove(name)) {
            if (excludeTerms.size() < MAX_TERMS && !excludeTerms.contains(name)) {
                excludeTerms.add(name);
            }
            hint("person_unknown", "exclude_terms", name);
            moved = true;
        }
        if (people.size() < 2) {
            peopleAny = false;
        }
        return moved;
    }

    /**
     * 1.1.4: the built-in style query a user would type into Zimbra's search box: the names and the significant words
     * (per concept a word of the sentence when one is there, else its first word; no filler or role words) as plain
     * terms, the exclusions, nothing else (no direction, folder, flag or date). At most MAX_TERMS terms; empty: none.
     */
    List<String> baselineTerms(String sentence) {
        String low = sentence == null ? "" : sentence.toLowerCase(Locale.ROOT);
        List<String> out = new ArrayList<>();
        for (List<String> l : List.of(from, to, cc, people)) {
            for (String p : l) {
                if (!isRole(p) && !out.contains(p)) {
                    out.add(p);
                }
            }
        }
        for (List<String> c : concat(subjectTerms, bodyTerms)) {
            String pick = null;
            for (String w : c) {
                if (!stop(w) && low.contains(w.toLowerCase(Locale.ROOT))) {
                    pick = w;
                    break;
                }
            }
            if (pick == null && !c.isEmpty() && !stop(c.get(0))) {
                pick = c.get(0);
            }
            if (pick != null && !out.contains(pick)) {
                out.add(pick);
            }
        }
        for (String k : keywords) {
            if (!stop(k) && !out.contains(k)) {
                out.add(k);
            }
        }
        return out.size() > MAX_TERMS ? new ArrayList<>(out.subList(0, MAX_TERMS)) : out;
    }

    /** the baseline criteria: the terms as plain keywords, the exclusions; everything else left out */
    SearchCriteria baseline(String sentence) {
        SearchCriteria b = new SearchCriteria();
        b.keywords.addAll(baselineTerms(sentence));
        b.excludeFrom.addAll(excludeFrom);
        b.excludeTerms.addAll(excludeTerms);
        return b;
    }

    /**
     * 1.1.4: the criteria a zero-result diagnosis may leave out, one at a time: {field, index}; never an exclusion. Order:
     * the narrowing yes / no and folder choices, dates, directions, people, words.
     */
    List<String[]> removable() {
        List<String[]> out = new ArrayList<>();
        if (folder != Folder.ANY) {
            out.add(new String[] { "folder", "0" });
        }
        for (String[] t : new String[][] { { "has_attachment", hasAttachment.name() }, { "unread", unread.name() }, { "flagged", flagged.name() } }) {
            if (!t[1].equals("ANY")) {
                out.add(new String[] { t[0], "0" });
            }
        }
        if (after != null || before != null) {
            out.add(new String[] { "dates", "0" });
        }
        for (String[] t : new String[][] { { "to", String.valueOf(to.size()) }, { "cc", String.valueOf(cc.size()) }, { "from", String.valueOf(from.size()) },
                { "people", String.valueOf(people.size()) } }) {
            if (!t[1].equals("0")) {
                out.add(new String[] { t[0], "0" });   // the whole list (any of its values matched before)
            }
        }
        for (int i = 0; i < subjectTerms.size(); i++) {
            out.add(new String[] { "subject_terms", String.valueOf(i) });
        }
        for (int i = 0; i < bodyTerms.size(); i++) {
            out.add(new String[] { "body_terms", String.valueOf(i) });
        }
        return out;
    }

    /** a copy without one removable criterion (a list field: the whole list; a concept field: that concept), or null */
    SearchCriteria without(String field, int index) {
        SearchCriteria c = copy();
        switch (field) {
            case "folder": c.folder = Folder.ANY; break;
            case "has_attachment": c.hasAttachment = Tri.ANY; break;
            case "unread": c.unread = Tri.ANY; break;
            case "flagged": c.flagged = Tri.ANY; break;
            case "dates": c.after = null; c.before = null; break;
            case "to": c.to.clear(); break;
            case "cc": c.cc.clear(); break;
            case "from": c.from.clear(); break;
            case "people": c.people.clear(); c.peopleAny = false; break;
            case "subject_terms":
                if (index < 0 || index >= c.subjectTerms.size()) {
                    return null;
                }
                c.subjectTerms.remove(index);
                break;
            case "body_terms":
                if (index < 0 || index >= c.bodyTerms.size()) {
                    return null;
                }
                c.bodyTerms.remove(index);
                break;
            default:
                return null;
        }
        if (c.matchAny && c.contentCount() == 0) {
            c.matchAny = false;
        }
        return c;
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
            .put("match", matchAny && contentCount() > 0 ? "any" : "all")   // no content criterion left: all (any would be invalid)
            .put("exclude_from", new JSONArray(excludeFrom)).put("exclude_terms", new JSONArray(excludeTerms))
            .put("subject_terms", conceptsJson(subjectTerms)).put("body_terms", conceptsJson(bodyTerms))
            .put("keywords", new JSONArray(keywords))
            .put("after", after == null ? "" : after.toString()).put("before", before == null ? "" : before.toString())
            .put("has_attachment", name(hasAttachment)).put("unread", name(unread)).put("flagged", name(flagged))
            .put("folder", folder.name().toLowerCase(Locale.ROOT));
        return o;
    }

    private static JSONArray conceptsJson(List<List<String>> concepts) {
        JSONArray a = new JSONArray();
        for (List<String> c : concepts) {
            a.put(new JSONArray(c));
        }
        return a;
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
        // the content criteria, each as the AND parts it adds: joined with OR as a group for match = any
        List<List<String>> content = new ArrayList<>();
        if (anyDirection) {   // relaxed: a person named as sender or recipient in either direction
            content.add(eitherWay(from, resolved));
            content.add(eitherWay(to, resolved));
            content.add(eitherWay(cc, resolved));
        } else {
            content.add(orGroup("from", from, resolved));
            content.add(orGroup("to", to, resolved));
            content.add(orGroup("cc", cc, resolved));
        }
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
            content.add(List.of("(" + String.join(" OR ", groups) + ")"));
        } else {
            content.add(groups);
        }
        if (wordsAny) {   // relaxed: any word of any concept, subject words also in the text
            List<String> all = new ArrayList<>();
            for (String w : words(subjectTerms)) {
                all.add("content:" + quote(w));
            }
            for (String w : words(bodyTerms)) {
                all.add("content:" + quote(w));
            }
            for (String w : keywords) {
                all.add(quote(w));
            }
            List<String> uniq = new ArrayList<>(new LinkedHashSet<>(all));
            content.add(uniq.isEmpty() ? List.of() : List.of(uniq.size() == 1 ? uniq.get(0) : "(" + String.join(" OR ", uniq) + ")"));
        } else {
            content.add(conceptParts("subject:", subjectTerms));
            content.add(conceptParts("content:", bodyTerms));
            content.add(prefixed("", keywords));
        }
        List<List<String>> flags = new ArrayList<>();
        flags.add(tri(hasAttachment, "has:attachment", "-has:attachment"));
        flags.add(tri(unread, "is:unread", "is:read"));
        flags.add(tri(flagged, "is:flagged", "is:unflagged"));

        List<String> parts = new ArrayList<>();
        boolean any = anyOf();
        if (any) {
            // (criterion OR criterion ...): a criterion of several parts in parentheses; empty ones are left out
            List<String> alts = new ArrayList<>();
            for (List<List<String>> l : List.of(content, flags)) {
                for (List<String> one : l) {
                    if (one.size() == 1) {
                        alts.add(one.get(0));
                    } else if (one.size() > 1) {
                        alts.add("(" + String.join(" ", one) + ")");
                    }
                }
            }
            parts.add("(" + String.join(" OR ", alts) + ")");   // anyOf(): at least two
        } else {
            for (List<String> one : content) {
                parts.addAll(one);
            }
        }
        // always applied (also with match = any): exclusions, dates, folder and the Junk / Trash rule
        for (String p : excludeFrom) {   // left out: from that sender (the name and the addresses found for it)
            for (String v : withAddresses(p, resolved)) {
                parts.add("-from:" + personQuote(v));
            }
        }
        if (excludedOnly) {
            List<String> ex = new ArrayList<>();
            for (String t : excludeTerms) {
                ex.add("content:" + quote(t));
            }
            if (!ex.isEmpty()) {
                parts.add(ex.size() == 1 ? ex.get(0) : "(" + String.join(" OR ", ex) + ")");
            }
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
        if (!any) {
            for (List<String> one : flags) {
                parts.addAll(one);
            }
        }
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

    /** one part per concept: field:"word", or (field:"a" OR field:"b" ...) for alternatives */
    private static List<String> conceptParts(String prefix, List<List<String>> concepts) {
        List<String> out = new ArrayList<>();
        for (List<String> c : concepts) {
            List<String> alts = prefixed(prefix, c);
            out.add(alts.size() == 1 ? alts.get(0) : "(" + String.join(" OR ", alts) + ")");
        }
        return out;
    }

    /** relaxed direction: (from:"x" OR to:"x" OR cc:"x" ...) for every value of a list and its addresses */
    private static List<String> eitherWay(List<String> values, Map<String, List<String>> resolved) {
        Set<String> alts = new LinkedHashSet<>();
        for (String p : values) {
            for (String v : withAddresses(p, resolved)) {
                for (String f : new String[] { "from", "to", "cc" }) {
                    alts.add(f + ":" + personQuote(v));
                }
            }
        }
        return alts.isEmpty() ? List.of() : List.of("(" + String.join(" OR ", alts) + ")");
    }

    /** prefix:"value" per value (prefix "" for plain keywords) */
    private static List<String> prefixed(String prefix, List<String> values) {
        List<String> out = new ArrayList<>();
        for (String t : values) {
            out.add(prefix + quote(t));
        }
        return out;
    }

    private static List<String> tri(Tri t, String yes, String no) {
        return t == Tri.YES ? List.of(yes) : t == Tri.NO ? List.of(no) : List.of();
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

    private static List<String> orGroup(String field, List<String> values, Map<String, List<String>> resolved) {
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
        if (alts.isEmpty()) {
            return List.of();
        }
        return List.of(alts.size() == 1 ? alts.iterator().next() : "(" + String.join(" OR ", alts) + ")");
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
