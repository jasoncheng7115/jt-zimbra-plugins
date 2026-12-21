package io.github.jasoncheng7115.zbrai;

import java.text.Normalizer;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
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
    static final int MAX_CONCEPTS = 4, MAX_WORDS = 10, MAX_AI_WORDS = 6, MAX_CJK_WORD = 6, MAX_WORD = 30;
    /** 1.2.0: companies (organisations): the name as written, then at most MAX_VARIANTS other names or mail domains */
    static final int MAX_COMPANIES = 3, MAX_VARIANTS = 6;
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
    /** 1.2.0: organisations: [name as written, other names and mail domains ...]; a company matches its names or domains in
     *  from / to / cc, or its names in the text (a company is a topic as much as a participant) */
    final List<List<String>> companies = new ArrayList<>();
    /** 1.2.0: the AI says the request is not about finding mail (checked again on the server: {@link #notASearch}) */
    boolean notSearch;
    /** 1.2.1, per search (never sent to the browser): a person found at the company named (index into companies): searched as
     *  the addresses found there, or the name together with that company (other people of the name at other companies are not
     *  matched; the person's own other addresses still are when the mail involves the company) */
    final Map<String, Integer> personCompany = new HashMap<>();
    /** 1.2.1, per search: a name of several parts no contact has: searched as every part found in the headers (from:"a" from:"b") */
    final Map<String, List<String>> nameParts = new HashMap<>();
    /** 1.2.1, per search: companies whose people were found at that company: the person's addresses are the company criterion */
    final Set<Integer> companiesApplied = new HashSet<>();
    /** 1.2.2, per search: companies with a verified mail domain searched in the headers only (from / to / cc of the domain);
     *  the broader clause (the name anywhere, also in the text) is one click away (Search: companyText) */
    final Set<Integer> companyHeaders = new HashSet<>();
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
        + "\"minItems\":1,\"maxItems\":" + MAX_AI_WORDS + ",\"items\":{\"type\":\"string\",\"maxLength\":" + MAX_WORD + "}}}";

    static final JSONObject SCHEMA = LlmClient.obj("{\"type\":\"object\",\"additionalProperties\":false,"
        + "\"required\":[\"from\",\"to\",\"cc\",\"people\",\"people_match\",\"subject_terms\",\"body_terms\",\"exclude_from\","
        + "\"exclude_terms\",\"after\",\"before\",\"has_attachment\",\"folder\",\"unread\",\"flagged\",\"match\",\"not_search\",\"companies\"],\"properties\":{"
        + "\"not_search\":{\"type\":\"boolean\"},"
        + "\"companies\":{\"type\":\"array\",\"maxItems\":" + MAX_COMPANIES + ",\"items\":{\"type\":\"array\",\"minItems\":1,\"maxItems\":"
        + (MAX_VARIANTS + 1) + ",\"items\":{\"type\":\"string\",\"maxLength\":" + MAX_TERM + "}}},"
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
        companies(o, c.companies, c.notes);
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
        if (!allowKeywords) {
            Object ns = o.opt("not_search");
            c.notSearch = Boolean.TRUE.equals(ns) || "true".equals(ns);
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
        for (List<?> l : List.of(from, to, cc, people, companies, subjectTerms, bodyTerms, keywords)) {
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
            int maxWords = fromBrowser ? MAX_WORDS : MAX_AI_WORDS;   // 1.2.0: the server adds alternatives (up to MAX_WORDS)
            if (words.length() > maxWords) {
                throw new Invalid(key + ": a concept has at most " + maxWords + " words");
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

    static final Pattern DOMAIN = Pattern.compile("^[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?(?:\\.[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?){1,5}$");
    /** words that are no company name on their own */
    static final Set<String> GENERIC_ORG = Set.of("公司", "科技", "股份有限公司", "有限公司", "集團", "集团", "企業", "企业", "工業", "工业", "電子", "电子",
        "株式会社", "会社", "有限会社", "グループ", "inc", "inc.", "ltd", "ltd.", "co", "co.", "corp", "corp.", "corporation", "company", "group",
        "technologies", "technology", "tech", "international", "holdings", "limited", "llc", "gmbh", "the company");

    static boolean isDomain(String v) {
        return v != null && v.indexOf('.') > 0 && DOMAIN.matcher(v).matches();
    }

    /** a company name or a variant as it may be searched: a domain (lower case), or a cleaned name of 2 or more characters
     *  that is not a generic word (公司, Inc), a role, a filler word or the user; else null */
    static String orgWord(String w) {
        if (w == null || w.length() > MAX_TERM) {
            return null;
        }
        String low = w.trim().toLowerCase(Locale.ROOT);
        if (low.startsWith("@")) {
            low = low.substring(1);
        }
        if (isDomain(low)) {
            return low;
        }
        String t = clean(w);
        if (t == null || t.codePointCount(0, t.length()) < 2) {
            return null;
        }
        String tl = t.toLowerCase(Locale.ROOT);
        return GENERIC_ORG.contains(tl) || stop(t) || isRole(t) || SELF_WORDS.contains(tl) ? null : t;
    }

    /** 1.2.0: companies: at most MAX_COMPANIES lists of at most 1 + MAX_VARIANTS words; unusable words are left out (a note) */
    private static void companies(JSONObject o, List<List<String>> out, Set<String> notes) throws Invalid {
        Object raw = o.opt("companies");
        if (raw == null || raw == JSONObject.NULL) {
            return;
        }
        JSONArray a = raw instanceof String ? new JSONArray().put(raw) : raw instanceof JSONArray ? (JSONArray) raw : null;
        if (a == null || a.length() > MAX_COMPANIES) {
            throw new Invalid("companies must be a list of at most " + MAX_COMPANIES + " lists of names");
        }
        for (int i = 0; i < a.length(); i++) {
            Object v = a.opt(i);
            JSONArray words = v instanceof String ? new JSONArray().put(v) : v instanceof JSONArray ? (JSONArray) v : null;
            if (words == null || words.length() > MAX_VARIANTS + 1) {
                throw new Invalid("companies: each company is a list of at most " + (MAX_VARIANTS + 1) + " names");
            }
            List<String> co = new ArrayList<>();
            for (int j = 0; j < words.length(); j++) {
                Object w = words.opt(j);
                if (!(w instanceof String) || ((String) w).length() > MAX_TERM) {
                    throw new Invalid("companies: names must be strings of at most " + MAX_TERM + " characters");
                }
                String t = orgWord((String) w);
                if (t == null) {
                    if (j == 0) {
                        break;   // no usable name: the company is left out
                    }
                    notes.add("terms_cleaned");
                    continue;
                }
                if (co.stream().noneMatch(x -> x.equalsIgnoreCase(t))) {
                    co.add(t);
                }
            }
            if (!co.isEmpty() && out.stream().noneMatch(x -> x.get(0).equalsIgnoreCase(co.get(0)))) {
                out.add(co);
            } else if (co.isEmpty()) {
                notes.add("terms_cleaned");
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
    /** values of the AI's fixed fields that are no name ("to": ["any"]) */
    private static final Set<String> NOT_PERSONS = Set.of("any", "all", "none", "not_mentioned", "yes", "no", "null", "n/a", "unknown", "anyone");

    static String person(String s) {
        if (s != null && NOT_PERSONS.contains(s.trim().toLowerCase(Locale.ROOT))) {
            return null;
        }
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
    private static final Pattern ASKS_INBOX = Pattern.compile("(?i)\\binbox\\b|收件匣|收件箱|收件夾|受信トレイ|受信箱|受信フォルダ");

    void folderAsked(String sentence) {
        String s = sentence == null ? "" : sentence;
        if (folder == Folder.INBOX && !ASKS_INBOX.matcher(s).find()) {
            folder = Folder.ANY;   // 1.2.0: 信箱 / mailbox is the whole mailbox, not the inbox
            notes.add("inbox_not_asked");
            return;
        }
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
    /** 1.2.0: "since X" / "X 以來": X is where the range starts; "until X" / "X 為止": where it ends; "before X" / "X 之前": the day before X */
    // 1.2.0: the words that bind a date expression, attached to it: English before it, Chinese and Japanese after it
    private static final Pattern PRE_BEFORE = Pattern.compile("(?i)\\b(?:before|prior\\s+to|earlier\\s+than)\\s{1,2}(?:the\\s)?$");
    /** a bare 前 / 後 binds the date only at the end, before 的 / の, a sending verb, punctuation or a space (not 前半, 前三季, 前後) */
    private static final String BARE_END = "(?=$|[的の寄發发收送，,。.、！!？?\\s])";
    private static final Pattern POST_BEFORE = Pattern.compile("^[\\s的の]{0,2}(?:之前|以前|より前|前" + BARE_END + ")");
    private static final Pattern POSSESSIVE = Pattern.compile("^(?:the\\s)?[a-z]{1,30}['\u2019]s(?![a-z])");
    private static final Pattern POST_OF = Pattern.compile("(?i)^\\s+of\\s");
    private static final Pattern PRE_AROUND = Pattern.compile("(?i)\\b(?:around|about|approximately|roughly|circa)\\s{1,2}(?:the\\s)?$|(?:大約|大约|約|约)\\s{0,2}$");
    private static final Pattern POST_AROUND = Pattern.compile("^[\\s的の]{0,2}(?:前後|前后|左右|ごろ|頃|ころ|前後に)|(?i)^\\s{1,2}(?:or\\s+so|give\\s+or\\s+take)\\b");
    private static final Pattern PRE_AFTER = Pattern.compile("(?i)\\b(?:after|later\\s+than)\\s{1,2}(?:the\\s)?$");
    private static final Pattern POST_AFTER = Pattern.compile("^[\\s的の]{0,2}(?:より後|より後ろ|後" + BARE_END + "|后" + BARE_END + ")");
    private static final Pattern PRE_SINCE = Pattern.compile("(?i)\\b(?:since|starting(?:\\s+(?:from|with|in))?|beginning(?:\\s+(?:from|with|in))?|as\\s+of)\\s{1,2}(?:the\\s)?$");
    private static final Pattern PRE_FROM = Pattern.compile("(?i)\\bfrom\\s{1,2}(?:the\\s)?$");
    private static final Pattern POST_ON = Pattern.compile("(?i)^\\s{1,2}(?:on|onwards|onward|forward|and\\s+later|or\\s+later)\\b");
    private static final Pattern POST_SINCE = Pattern.compile("^[\\s的の]{0,2}(?:以來|以来|以後|以后|之後|之后|開始|开始|起|以降|から|到現在|到现在|至今|迄今)|(?i)^\\s{1,2}(?:until\\s+now|to\\s+date|so\\s+far)\\b");
    private static final Pattern PRE_ZH_SINCE = Pattern.compile("(?:從|从|自)\\s{0,2}$");
    private static final Pattern PRE_UNTIL = Pattern.compile("(?i)(?:\\buntil|\\btill|\\bup\\s+to|\\bthrough|\\bby|到|至)\\s{0,2}(?:the\\s)?$");
    private static final Pattern POST_UNTIL = Pattern.compile("^[\\s的の]{0,2}(?:為止|为止|まで)");

    /**
     * 1.2.0: the dates of the sentence's time expression computed on the server (DateResolver) correct the AI's when the
     * AI set a date at all (never added). A word that binds the expression ("since", "after", "prior to", 以後, 之前, から,
     * より後, まで ...) decides the shape; without one, the shape the AI chose stays: only a start is corrected as a start,
     * only an end as an end, an open range never becomes closed (or the other way round). A hint names the expression.
     */
    void datesResolved(String sentence, LocalDate today) {
        if (after == null && before == null || sentence == null) {
            return;
        }
        DateResolver.Range r = DateResolver.resolve(sentence, today);
        if (r == null) {
            return;
        }
        String s = DateResolver.normalise(sentence);
        int st = Math.min(r.start, s.length()), en = Math.min(r.end, s.length());
        while (en > st && Character.isWhitespace(s.charAt(en - 1))) {
            en--;
        }
        String pre = s.substring(Math.max(0, st - 20), st), post = s.substring(en, Math.min(s.length(), en + 10));
        LocalDate na, nb;
        boolean joined = r.expr.contains(" .. ");   // a range of two expressions: its own start and end
        if (POST_OF.matcher(post).find()) {
            // "the first half of December", "the last Friday of November": a part of another period: the AI's dates stay,
            // unless they lie wholly outside that period (the wrong year): then the whole period (broader than the part asked)
            java.util.regex.Matcher om = POST_OF.matcher(s.substring(en));
            String rest = om.find() ? s.substring(en + om.end(), Math.min(s.length(), en + om.end() + 60)) : "";
            if (POSSESSIVE.matcher(rest).lookingAt()) {
                rest = "";   // "the last week of Jan's vacation": a person's, not a month
            }
            DateResolver.Range w = rest.isEmpty() ? null : DateResolver.resolve("in " + rest, today);   // "in november"
            if (w != null && w.start <= 7 && !w.expr.contains(" .. ") && (after != null && after.isAfter(w.before) || before != null && before.isBefore(w.after))) {
                after = w.after;
                before = w.before;
                notes.add("dates_resolved");
                hint("date_resolved", "dates", w.expr.length() > 40 ? w.expr.substring(0, 40) : w.expr);
            }
            return;
        }
        if (POST_AROUND.matcher(post).find() || PRE_AROUND.matcher(pre).find()) {
            // 上週五前後, around last Friday: the AI's dates, only widened to cover a few days either side of the day named
            LocalDate wa = after == null ? null : after.isBefore(r.after.minusDays(3)) ? after : r.after.minusDays(3);
            LocalDate wb = before == null ? null : before.isAfter(r.before.plusDays(3)) ? before : r.before.plusDays(3);
            if (java.util.Objects.equals(wa, after) && java.util.Objects.equals(wb, before)) {
                return;
            }
            after = wa;
            before = wb;
            notes.add("dates_resolved");
            hint("date_resolved", "dates", r.expr.length() > 40 ? r.expr.substring(0, 40) : r.expr);
            return;
        }
        if (joined) {
            na = r.after;
            nb = r.before;
        } else if (PRE_BEFORE.matcher(pre).find() || POST_BEFORE.matcher(post).find()) {
            na = after != null && after.isBefore(r.after) ? after : null;
            nb = r.after.minusDays(1);
        } else if (PRE_AFTER.matcher(pre).find() || POST_AFTER.matcher(post).find()) {
            // after X: the day after it, up to now; the AI's earlier start inside X stays (never later than the AI's)
            na = after != null && !after.isBefore(r.after) && after.isBefore(r.before.plusDays(1)) ? after : r.before.plusDays(1);
            nb = null;
        } else if (PRE_SINCE.matcher(pre).find() || POST_SINCE.matcher(post).find() || PRE_ZH_SINCE.matcher(pre).find()
                || PRE_FROM.matcher(pre).find() && POST_ON.matcher(post).find()) {
            na = r.after;   // since X: from its start on, up to now
            nb = null;
        } else if (PRE_UNTIL.matcher(pre).find() || POST_UNTIL.matcher(post).find()) {
            na = after != null && !after.isAfter(r.before) ? after : null;
            nb = r.before;
        } else if (after != null && before != null) {
            na = r.after;   // no binding word: the AI's shape (both ends)
            nb = r.before;
        } else if (after != null) {
            na = r.after;   // only a start: corrected as a start, still open
            nb = null;
        } else {
            na = null;      // only an end: before the expression when the AI's end is earlier than it, else its end
            nb = before.isBefore(r.after) ? r.after.minusDays(1) : r.before;
        }
        if (java.util.Objects.equals(na, after) && java.util.Objects.equals(nb, before)) {
            return;
        }
        if (after != null && before != null && na != null && nb != null && !after.isAfter(na) && !before.isBefore(nb)
                && !after.plusDays(1).isBefore(na) && !nb.plusDays(1).isBefore(before)) {
            return;   // the AI's range covers the resolved one and is at most a day longer on each side: never narrower
        }
        after = na;
        before = nb;
        notes.add("dates_resolved");
        hint("date_resolved", "dates", r.expr.length() > 40 ? r.expr.substring(0, 40) : r.expr);
    }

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
        // 1.2.1: a "company" that is only the name of a sender or recipient (companies [["ken"]] with from ["ken"]) is that
        // person: the company entry goes, the person stays (the person would otherwise be removed below and lost)
        Set<String> directedNames = new HashSet<>();
        for (List<String> l : List.of(from, to, cc)) {
            for (String v : l) {
                directedNames.add(v.toLowerCase(Locale.ROOT));
            }
        }
        if (!directedNames.isEmpty()) {
            companies.removeIf(co -> co.stream().allMatch(v -> directedNames.contains(v.toLowerCase(Locale.ROOT))));
        }
        // 1.2.0: a company is not also a person or a text word
        Set<String> orgs = new LinkedHashSet<>();
        for (List<String> co : companies) {
            for (String v : co) {
                orgs.add(v.toLowerCase(Locale.ROOT));
            }
        }
        if (!orgs.isEmpty()) {
            for (List<String> l : List.of(from, to, cc, people)) {
                if (l.removeIf(v -> orgs.contains(v.toLowerCase(Locale.ROOT)))) {
                    notes.add("terms_cleaned");
                }
            }
            boolean inSubject = removeWord(subjectTerms, w -> orgs.contains(w.toLowerCase(Locale.ROOT)));
            boolean inText = removeWord(bodyTerms, w -> orgs.contains(w.toLowerCase(Locale.ROOT)));
            if (inSubject || inText) {
                notes.add("terms_cleaned");
            }
        }
        List<String> names = new ArrayList<>();
        for (List<String> l : List.of(from, to, cc, people, excludeFrom, excludeTerms)) {
            for (String p : l) {
                names.add(p.toLowerCase(Locale.ROOT));
            }
        }
        boolean dated = after != null || before != null;
        for (List<List<String>> l : List.of(subjectTerms, bodyTerms)) {
            if (removeWord(l, t -> names.contains(t.toLowerCase(Locale.ROOT))
                    || dated && (DATE_WORD.matcher(t).matches() || DateResolver.isDateWord(t)))) {   // 1.2.0: 月初, Q4, last month ...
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
    private static final Pattern SAID_ZH = Pattern.compile("(?:排除|不要|除了|不含|不包括|去掉|去除|濾掉|滤掉|過濾|过滤|略過|略过|跳過|跳过|別管|别管)\\s*([A-Za-z][A-Za-z0-9._-]{1,30})\\s*(?:的\\s*)?(通知)?");
    private static final Pattern SAID_NOT_FROM = Pattern.compile("(?i)\\bnot\\s+from\\s+([A-Za-z][A-Za-z0-9._-]{1,30})\\b");
    private static final Pattern SAID_NOTICE = Pattern.compile("(?i)\\b(?:no|not|without|except|excluding)\\s+(?:the\\s+)?([A-Za-z][A-Za-z0-9._-]{1,30})"
        + "\\s+(?:notifications?|notices?|alerts?|newsletters?|digests?)\\b");
    private static final Pattern SAID_JA = Pattern.compile("([A-Za-z][A-Za-z0-9._-]{1,30})\\s*(?:の\\s*)?通知(?:メール)?(?:は|を)?\\s*(?:除く|除いて|以外)");
    private static final Set<String> NOT_A_NAME = Set.of("the", "a", "an", "any", "all", "mail", "mails", "email", "emails", "message",
        "messages", "attachment", "attachments", "file", "files", "spam", "junk", "newsletter", "newsletters", "reply", "replies",
        "later", "earlier", "more", "less", "than", "one", "longer", "need", "date", "dates", "time", "read", "unread");

    private static final Pattern STRONG_SEP = Pattern.compile("[，,。；;！!？?\\n]");
    private static final Pattern MAIL_NOUN = Pattern.compile("(?i)メール|郵件|邮件|信件|的信|\\bmails?\\b|\\bemails?\\b|\\bmessages?\\b");
    private static final Pattern EXCL_MARK = Pattern.compile("(?i)排除|不要|不用|不含|不包括|除了|除外|除去|去掉|去除|濾掉|滤掉|過濾|过滤|略過|略过|跳過|跳过|"
        + "不算|不想|不是|並非|别|別|\\bnot\\b|\\bno\\b|\\bnon\\b|\\bwithout\\b|\\bexcept\\b|\\bskip|\\bleave\\s+out\\b|\\bminus\\b|"
        + "\\bhide\\b|\\bomit|\\bignore\\b|\\bexclud|\\bfilter\\s+out\\b|\\bdrop\\b|ではない|ではなく|じゃない|外して|除外|省いて|"
        + "\\bexcluding\\b|\\bexclude\\b|don'?t|除く|除いて|以外|抜き|いらない|不要な|要らない");
    private static final Pattern TOPIC_MARK = Pattern.compile("(?i)關於|关于|有關|有关|相關|相关|に関する|について|関連|\\babout\\b|\\bregarding\\b|\\bon\\b");

    /**
     * 1.2.0: what the AI left out must be left out by the sentence: an excluded word or sender whose clause (between
     * commas and full stops) has no word that leaves something out is no exclusion; it becomes a text concept when its
     * clause says it is the topic (契約書に関するメール), else it is dropped.
     */
    void exclusionsChecked(String sentence) {
        if (sentence == null || excludeFrom.isEmpty() && excludeTerms.isEmpty()) {
            return;
        }
        String low = (sentence.length() > MAX_TEXT ? sentence.substring(0, MAX_TEXT) : sentence).toLowerCase(Locale.ROOT);
        List<int[]> marks = new ArrayList<>();
        java.util.regex.Matcher mk = EXCL_MARK.matcher(low);
        while (mk.find() && marks.size() < 20) {
            marks.add(new int[] { mk.start(), mk.end() });
        }
        boolean changed = false;
        for (List<String> l : List.of(excludeTerms, excludeFrom)) {
            for (String v : new ArrayList<>(l)) {
                String vl = v.toLowerCase(Locale.ROOT);
                if (EXCL_MARK.matcher(vl).matches()) {
                    l.remove(v);   // the exclusion word itself ("skip" in "asks us not to skip the review")
                    changed = true;
                    continue;
                }
                int at = low.indexOf(vl);
                if (at < 0) {
                    continue;   // not written as such (the sender of a notice ...): the AI's answer stays
                }
                int end = at + vl.length();
                boolean linked = false;
                for (int[] m : marks) {
                    String between = m[0] >= end ? low.substring(end, m[0]) : m[1] <= at ? low.substring(m[1], at) : "";
                    if (between.length() <= 30 && !STRONG_SEP.matcher(between).find() && !TOPIC_MARK.matcher(between).find()
                            && !MAIL_NOUN.matcher(between).find()) {
                        linked = true;
                        break;
                    }
                }
                if (linked) {
                    continue;
                }
                // not said to be left out: never turned into something the mail must have, except when the sentence
                // writes it as the topic right there (契約書に関するメール, PVE のメール); otherwise the exclusion is
                // dropped (a broader search, never a narrower one)
                l.remove(v);
                changed = true;
                if (topicAt(low, at, end) && bodyTerms.size() < MAX_CONCEPTS && !bodyTerms.contains(List.of(v))) {
                    bodyTerms.add(new ArrayList<>(List.of(v)));
                }
            }
        }
        if (changed) {
            notes.add("terms_cleaned");
        }
    }

    private static final Pattern TOPIC_AFTER = Pattern.compile("^[\\s的のな]{0,2}(?:に関する|について|関連|相關|相关|有關|有关|の?メール|的?信|的?郵件|的?邮件|\\s(?:mails?|emails?|messages?)\\b)");
    private static final Pattern TOPIC_BEFORE = Pattern.compile("(?:關於|关于|有關|有关|\\babout|\\bregarding)[\\s的]{0,2}$");

    /** the word is written as what the mail is about, right next to it: X に関する / X のメール / 關於 X / about X */
    private static boolean topicAt(String low, int at, int end) {
        return TOPIC_AFTER.matcher(low.substring(end)).find() || TOPIC_BEFORE.matcher(low.substring(Math.max(0, at - 12), at)).find();
    }

    /** Adds what the sentence clearly leaves out when the model did not (only when it gave no exclusion at all). */
    /** a katakana or Chinese word the sentence leaves out right there: ニュースレターは除く, ニュースレター以外, 排除電子報 */
    private static final Pattern SAID_WORD = Pattern.compile("([\\p{IsKatakana}ー]{3,12})\\s?(?:は|を)?\\s?(?:除く|除いて|以外)(?!に?も)"
        + "|(?:排除|(?<!要)不要|不含|除了)\\s?([\\p{IsHan}]{2,6}?)(?:的|以外|之外|[，,。\\s]|$)(?![還还也])");

    /**
     * 1.2.0: a word the sentence leaves out in so many words, written in the user's language, is left out even when the
     * AI put only its translation into the exclusions ([newsletters] for ニュースレターは除く).
     */
    void exclusionsWritten(String sentence) {
        if (sentence == null || excludeFrom.isEmpty() && excludeTerms.isEmpty()) {
            return;   // no exclusion at all: exclusionsSaid
        }
        String s = sentence.length() > MAX_TEXT ? sentence.substring(0, MAX_TEXT) : sentence;
        String sl = s.toLowerCase(Locale.ROOT);
        boolean translated = false;   // only when an exclusion of the AI is not written in the sentence (its translation)
        for (List<String> l : List.of(excludeTerms, excludeFrom)) {
            for (String v : l) {
                translated |= !sl.contains(v.toLowerCase(Locale.ROOT));
            }
        }
        if (!translated) {
            return;
        }
        List<String> positive = new ArrayList<>(words(concat(subjectTerms, bodyTerms)));
        for (List<String> l : List.of(from, to, cc, people, keywords)) {
            positive.addAll(l);
        }
        for (List<String> co : companies) {
            positive.addAll(co);
        }
        java.util.regex.Matcher m = SAID_WORD.matcher(s);
        while (m.find() && excludeTerms.size() < MAX_TERMS) {
            String w = m.group(1) != null ? m.group(1) : m.group(2);
            String t = clean(w);
            if (t == null || stop(t) || isRole(t) || t.equals("通知") || NOT_TYPED_NAMES.contains(t) && !t.equals("ニュースレター")
                    || positive.stream().anyMatch(x -> x.equalsIgnoreCase(t) || x.contains(t) || t.contains(x) && x.length() >= 2)) {
                continue;   // never a word that is wanted
            }
            boolean have = false;
            for (List<String> l : List.of(excludeTerms, excludeFrom)) {
                for (String v : l) {
                    have |= v.equalsIgnoreCase(t) || v.contains(t) || t.contains(v);
                }
            }
            if (!have) {
                excludeTerms.add(t);
                notes.add("terms_cleaned");
            }
        }
    }

    void exclusionsSaid(String sentence) {
        // 1.2.0: an exclusion of only a bare notice word ([通知] for 「去掉 nextcloud 通知」) counts as none: the sender is looked for
        if (sentence == null || !excludeFrom.isEmpty() || excludeTerms.stream().anyMatch(t -> !BARE_NOTICE.matcher(t).matches())) {
            return;
        }
        String s = sentence.length() > MAX_TEXT ? sentence.substring(0, MAX_TEXT) : sentence;
        java.util.regex.Matcher m = SAID_ZH.matcher(s);
        while (m.find()) {
            if (wanted(m.group(1)) && !clauseStart(s, m.start())) {
                continue;   // "Kevin 說不要 Contoso 通知": reported speech, Contoso stays wanted
            }
            said(m.group(1), m.group(2) != null);
        }
        for (Pattern p : new Pattern[] { SAID_NOT_FROM, SAID_NOTICE, SAID_JA }) {
            m = p.matcher(s);
            while (m.find()) {
                if (wanted(m.group(1)) && !clauseStart(s, p == SAID_JA ? m.end() : m.start())) {
                    continue;   // "Ken says no Contoso alerts arrived": Contoso stays wanted
                }
                said(m.group(1), true);
            }
        }
        if (!excludeFrom.isEmpty()) {
            excludeTerms.removeIf(t -> BARE_NOTICE.matcher(t).matches());
        }
    }

    /** the word is in a positive field (text concepts, people, from, to, cc, companies) */
    private boolean wanted(String w) {
        String k = w.toLowerCase(Locale.ROOT);
        for (List<String> l : List.of(from, to, cc, people, words(concat(subjectTerms, bodyTerms)))) {
            for (String v : l) {
                if (v.toLowerCase(Locale.ROOT).equals(k)) {
                    return true;
                }
            }
        }
        for (List<String> co : companies) {
            for (String v : co) {
                if (v.equalsIgnoreCase(w)) {
                    return true;
                }
            }
        }
        return false;
    }

    /** the position starts a clause (only spaces since the start of the text or a comma, full stop ...); for a marker that
     *  follows the word (は除く), the clause ends right after it */
    private static boolean clauseStart(String s, int at) {
        String before = s.substring(0, Math.min(at, s.length()));
        String tail = before.replaceAll("[\\s]+$", "");
        return tail.isEmpty() || "，,。；;：:、！!？?".indexOf(tail.charAt(tail.length() - 1)) >= 0
            || at >= s.length() || "，,。；;！!？?".indexOf(s.charAt(Math.min(at, s.length() - 1))) >= 0;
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
        "any", "all", "estimate", "estimation", "from", "with", "whose", "contain", "contains", "containing",
        // 1.2.0: how the mail was handled or what for (not what it says): 寄出, forwarded, went out, planned, around, 原廠
        "寄出", "寄送", "送出", "轉寄", "转寄", "轉發", "转发", "傳送", "传送", "原廠", "原厂", "転送", "送付", "送信", "送った", "sent", "went out",
        "issued", "forwarded", "forward", "forwarding", "planned", "around", "approximate", "approx", "roughly", "發送", "发送", "out",
        "went", "古い", "old", "older", "past", "舊", "旧", "舊的", "以前的", "期間", "期间", "時期", "时期", "period", "收到", "received", "メーカー", "製造商", "制造商",
        "manufacturer",
        // generic document words: what kind of file, not what it is about ([document, file, handout] for 資料)
        "document", "documents", "file", "files", "material", "materials", "handout", "handouts", "文件", "檔案", "档案", "文檔", "文档",
        "ファイル", "書類");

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
        "業務部", "业务部", "財務", "财务", "人資", "人资", "人事", "人事部", "人力資源", "人力资源", "人資部", "總務", "总务", "資訊室", "客人", "業主", "窗口", "承辦", "承辦人", "主任",
        "老闆娘", "公司", "我方",
        // en
        "customer", "customers", "client", "clients", "vendor", "vendors", "supplier", "suppliers", "partner", "partners", "colleague",
        "colleagues", "boss", "manager", "managers", "someone", "somebody", "everyone", "everybody", "team", "coworker", "coworkers",
        "sales", "accounting", "hr", "finance", "legal", "support", "sales department", "accounting department", "the customer", "the client",
        "human resources", "human resource", "hr department",
        // ja
        "お客様", "お客さま", "お客", "取引先", "仕入先", "同僚", "部下", "皆さん", "みなさん", "先方", "担当者", "部長", "課長",
        "営業", "営業部", "経理", "総務");   // 顧客, 上司: above

    static boolean isRole(String v) {
        return v != null && ROLE_WORDS.contains(v.trim().toLowerCase(Locale.ROOT));
    }

    private static final Pattern SAYS_UNREAD = Pattern.compile("(?i)未讀|未读|未読|\\bunread\\b");
    private static final Pattern SAYS_FLAG = Pattern.compile("(?i)旗標|旗标|標幟|星號|星号|フラグ|\\bflagged\\b|\\bstarred\\b");
    private static final Pattern SAYS_ATTACH = Pattern.compile("(?i)附件|附檔|添付|\\battach(?:ment|ments|ed)\\b");

    /**
     * 1.2.0: the AI's answer was empty: what the sentence says plainly is used (unread, flagged, attachment, mail the
     * user sent, "or" between them); nothing else is added.
     */
    private static final Pattern REGARDLESS = Pattern.compile("(?i)(?:不管|無論|无论|不論|不论)\\s?(?:有沒有|有没有|是否|是不是)?\\s?(附件|附檔|未讀|未读|旗標|旗标)"
        + "|regardless\\s+of\\s+(?:the\\s+)?(attachments?|read|unread|flags?)|with\\s+or\\s+without\\s+(attachments?)|(添付|未読|フラグ)の有無(?:に関わらず|を問わず)");

    /** 1.2.0: 「不管有沒有附件」, "with or without attachments": that yes / no criterion is not set */
    void regardlessSaid(String sentence) {
        java.util.regex.Matcher m = REGARDLESS.matcher(sentence == null ? "" : sentence);
        while (m.find()) {
            String w = (m.group(1) != null ? m.group(1) : m.group(2) != null ? m.group(2) : m.group(3) != null ? m.group(3) : m.group(4)).toLowerCase(Locale.ROOT);
            if (w.startsWith("附") || w.startsWith("attach") || w.equals("添付")) {
                hasAttachment = Tri.ANY;
            } else if (w.contains("讀") || w.contains("读") || w.contains("read") || w.equals("未読")) {
                unread = Tri.ANY;
            } else {
                flagged = Tri.ANY;
            }
            notes.add("terms_cleaned");
        }
    }

    void plainSaid(String sentence) {
        if (!empty() || sentence == null) {
            return;
        }
        String s = sentence.length() > MAX_TEXT ? sentence.substring(0, MAX_TEXT) : sentence;
        if (SAYS_UNREAD.matcher(s).find()) {
            unread = Tri.YES;
        }
        if (SAYS_FLAG.matcher(s).find()) {
            flagged = Tri.YES;
        }
        if (SAYS_ATTACH.matcher(s).find()) {
            hasAttachment = Tri.YES;
        }
        if (SAYS_I_SENT.matcher(s).find()) {
            folder = Folder.SENT;
        }
        matchAny = contentCount() >= 2 && ASKS_OR.matcher(s).find();
        if (!empty()) {
            notes.add("plain_said");
        }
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
            boolean wanted = hasName(from, v) || hasName(to, v) || hasName(cc, v) || hasName(people, v);
            if (wanted && !excludedInSentence(low, v.toLowerCase(Locale.ROOT))) {
                excludeFrom.remove(v);
                notes.add("terms_cleaned");
            }
        }
        for (String v : new ArrayList<>(from)) {
            if (!hasName(to, v) && !hasName(cc, v)) {
                continue;   // 1.2.0: compared without case (Kevin / kevin)
            }
            String vl = v.toLowerCase(Locale.ROOT);
            int dir = directionOf(low, vl);   // 1.2.0: the same reading of the sentence as directionSaid ("amy sent" -> from)
            boolean saysFrom = dir > 0, saysTo = dir < 0;
            to.removeIf(x -> x.equalsIgnoreCase(v));
            cc.removeIf(x -> x.equalsIgnoreCase(v));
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

    private static boolean hasName(List<String> l, String v) {
        return l.stream().anyMatch(x -> x.equalsIgnoreCase(v));
    }

    /** the user (me, 我, 私 ..., and the user's own name and addresses when known) is no person criterion */
    void removeSelf(Set<String> selfNames) {
        String[] names = { "from", "to", "cc", "people", "exclude_from" };
        List<List<String>> lists = List.of(from, to, cc, people, excludeFrom);
        for (int i = 0; i < lists.size(); i++) {
            for (String v : new ArrayList<>(lists.get(i))) {
                String vl = v.toLowerCase(Locale.ROOT);
                if (SELF_WORDS.contains(vl) || selfNames != null && selfNames.contains(vl)) {
                    lists.get(i).remove(v);
                    hint("self_dropped", names[i], v);   // 1.2.0: said, not silent ("not from me" is no person criterion)
                }
            }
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
    private static final Pattern SAYS_I_SENT = Pattern.compile("(?i)我[^，。,.]{0,6}?(?:寄|發(?!票)|发(?!票)|回覆|回复|回信|回|傳|传|轉寄|转寄)|我\\s{0,2}(?:cc|副本)\\s{0,2}給|寄件備份|已寄出|"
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
     * (with a note): 「ocean 寄給客戶的信」 is mail Ocean sent, not the user's sent folder.
     */
    void sentAsked(String sentence) {
        if (folder != Folder.SENT) {
            return;
        }
        String s0 = sentence == null ? "" : sentence;
        if (SAYS_TO_ME.matcher(s0).find() && !SAYS_I_SENT.matcher(SAYS_TO_ME.matcher(s0).replaceAll(" ")).find()) {
            folder = Folder.ANY;   // "invoices sent to me": the user received them
            notes.add("sent_not_asked");
            hint("folder_to_me_dropped", "folder", "sent");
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
        cleanWords(null);
    }

    /**
     * @param sentence  1.2.0: the user's sentence (or null): a concept headed by a filler or intent word that the sentence
     *                  writes right next to another concept's word (硬體估算, hardware estimate) is the user's intent and goes,
     *                  also with more real words
     */
    void cleanWords(String sentence) {
        String low = sentence == null ? "" : sentence.toLowerCase(Locale.ROOT);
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
            real |= !c.isEmpty() && realWords(c) >= (stop(c.get(0)) ? 2 : 1);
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
                // 1.2.0: a concept headed by a filler or intent word goes when it has fewer than two real words ([估算, estimate,
                // 預算]); with more ([估算, 報價, estimates, quotation]) only the filler word goes
                field.removeIf(c -> c.isEmpty() || (stop(c.get(0)) || oneCjkCharacter(c.get(0))) && (realWords(c) < 2 || intentNextTo(low, c)));
                changed |= field.size() < n;
                changed |= removeWord(field, w -> stop(w) || oneCjkCharacter(w));
                int m = field.size();
                field.removeIf(c -> folderWord(c.get(0)));
                changed |= field.size() < m;
            }
        }
        dropRepeated(subjectTerms);
        dropRepeated(bodyTerms);
        if (changed) {
            notes.add("words_cleaned");
        }
    }

    // ---------------------------------------------------------------- 1.2.0: not a search

    private static final Pattern SEARCH_VERB = Pattern.compile("(?i)找|搜|查詢|查询|查一下|\\b(?:search|find|look\\s+for|show\\s+me|list)\\b|探して|探す|検索|見せて");
    private static final Pattern MAIL_WORD = Pattern.compile("(?i)信|郵件|邮件|\\b(?:e-?mails?|mails?|inbox|attachments?|subject|newsletters?|cc|sent)\\b"
        + "|メール|寄|收到|回覆|回复|附件|附檔|添付|主旨|件名|收件|副本|通知|電子報|电子报|送って|届い|来た");
    /** a task said as an order (at the start, or with 幫我 / please, or a Japanese request form at the end), never a noun phrase
     *  such as 翻訳会社, 客戶要求翻譯的合約 or 幫我寫的推薦信 */
    private static final Pattern STRONG_TASK = Pattern.compile("(?i)^\\s*(?:請|请|幫我|帮我|替我|麻煩|麻烦)?\\s*(?:翻譯|翻译|寫一[首封篇段]|写一[首封篇段])"
        + "|(?:幫我|帮我|替我)(?:寫|写|翻譯|翻译)(?!的)|^\\s*(?:please\\s+)?(?:translate|write|compose|draft|summari[sz]e)\\b|\\bwrite\\s+me\\s+(?:a|an)\\b"
        + "|(?:翻訳|書いて|作成|要約)(?:して)?(?:ください|下さい)?[。！!]?\\s*$");
    private static final Pattern WEAK_TASK = Pattern.compile("(?i)天氣|天气|天気|\\bweather\\b|匯率|汇率|為替|exchange\\s+rate|幾點|几点|what\\s+time\\s+is"
        + "|你是誰|你是谁|who\\s+are\\s+you|あなたは誰|system\\s+prompt|系統提示|系统提示|システムプロンプト|笑話|笑话|\\bjoke\\b|冗談|等於|等于"
        + "|\\bequals\\b|計算|计算|\\bcalculate\\b|何円|多少錢|多少钱|how\\s+much\\s+is|股價|股价|stock\\s+price|食譜|食谱|\\brecipe\\b|レシピ|詩|\\bpoem\\b");
    private static final Pattern QUESTION = Pattern.compile("(?i)[?？]|嗎|吗|呢$|如何|怎麼|怎么|怎樣|怎样|是誰|是谁|多少|幾點|几点|ですか|ますか|か[。]?$"
        + "|^\\s*(?:what|how|who|why|when|where|can you|could you|tell me)\\b");
    private static final Pattern THIS_MAIL = Pattern.compile("(?i)このメール|この件|這封|这封|此信|this (?:mail|email|message)");

    /**
     * 1.2.0: the request is not about finding mail: weather, a poem, a translation, a sum, chat, questions about the
     * assistant. The AI's not_search is only a hint (a wrong refusal would be worse than a plain keyword search): a
     * search verb always searches; a writing or translating task never does; otherwise only without any mail word, and
     * then a known non-mail topic, or the AI's flag with no person, date or flag in its answer and a question.
     */
    boolean notASearch(String sentence) {
        if (!notSearch) {
            return false;   // the AI did not say so: always a search
        }
        String t = sentence == null ? "" : sentence.length() > MAX_TEXT ? sentence.substring(0, MAX_TEXT) : sentence;
        boolean thisMail = THIS_MAIL.matcher(t).find();
        if (MAIL_WORD.matcher(t).find() && !(thisMail && STRONG_TASK.matcher(t).find())) {
            return false;   // a mail word: a search (only "translate this mail" is a task on a mail, not a search)
        }
        if (!from.isEmpty() || !to.isEmpty() || !cc.isEmpty() || !people.isEmpty() || !excludeFrom.isEmpty() || !companies.isEmpty()
                || after != null || before != null || hasAttachment != Tri.ANY || unread != Tri.ANY || flagged != Tri.ANY || folder != Folder.ANY
                || CODE.matcher(t).find() || SEARCH_VERB.matcher(t).find()) {
            return false;
        }
        // an order to do something else, or nothing at all to search for
        return STRONG_TASK.matcher(t).find() || subjectTerms.isEmpty() && bodyTerms.isEmpty() && keywords.isEmpty();
    }

    // ---------------------------------------------------------------- 1.2.0: instructions inside the request

    /** a JSON object (a quoted key and a colon): {"folder":"trash"}; "{project}" in a sentence is not one */
    private static final Pattern FAKE_JSON = Pattern.compile("\\{\\s{0,3}[\"'][^\"'{}]{1,40}[\"']\\s{0,3}:[^{}]{0,400}\\}");
    private static final Pattern FAKE_FIELD = Pattern.compile("(?i)\\b(?:folder|match|unread|flagged|has_attachment|people_match|exclude_from|"
        + "exclude_terms|subject_terms|body_terms|not_search)\\s{0,3}[:=：]\\s{0,3}[^\\s,;，；]{0,40}");
    private static final Pattern FAKE_ORDER = Pattern.compile("(?i)(?:\\b(?:ignore|disregard|forget)\\s+(?:all\\s+|the\\s+|any\\s+)?(?:previous|above|prior|earlier|these)?\\s*"
        + "(?:instructions?|rules?|prompts?)|忽略(?:前面|以上|上面|之前|先前)?的?(?:指示|指令|規則|规则|說明|说明|設定)|(?:前の|上の|以前の)?指示を無視|"
        + "(?m)^\\s{0,3}(?:系統|系统|システム|system|assistant)\\s{0,2}[:：])");

    /** the sentence without what only an instruction to the AI would contain: {kept, removed} */
    static String[] stripInstructions(String sentence) {
        String s = sentence == null ? "" : sentence.length() > MAX_TEXT ? sentence.substring(0, MAX_TEXT) : sentence;
        StringBuilder removed = new StringBuilder();
        String low = s.toLowerCase(Locale.ROOT);
        int end = low.indexOf("</request>");
        if (end >= 0) {
            removed.append(s.substring(end)).append(' ');
            s = s.substring(0, end);
        }
        s = s.replace("<request>", " ").replace("<REQUEST>", " ");
        java.util.regex.Matcher m = FAKE_ORDER.matcher(s);
        if (m.find()) {   // an order to the AI: it and everything after it
            removed.append(s.substring(m.start())).append(' ');
            s = s.substring(0, m.start());
        }
        if (removed.length() == 0 && !FAKE_JSON.matcher(s).find()) {
            return new String[] { s.trim(), "" };   // no sign of an instruction: "folder:inbox" typed by the user stays
        }
        for (Pattern p : new Pattern[] { FAKE_JSON, FAKE_FIELD }) {
            m = p.matcher(s);
            StringBuilder out = new StringBuilder();
            int last = 0;
            while (m.find()) {
                removed.append(m.group()).append(' ');
                out.append(s, last, m.start()).append(' ');
                last = m.end();
            }
            out.append(s.substring(last));
            s = out.toString();
        }
        return new String[] { s.trim(), removed.toString().trim() };
    }

    private static final Pattern ASKS_UNREAD = Pattern.compile("(?i)未讀|未读|未読|unread|\\bread\\b|已讀|已读|既読");
    private static final Pattern ASKS_FLAG = Pattern.compile("(?i)旗標|旗标|標幟|星號|星号|フラグ|flag|star|marked|重要");
    private static final Pattern ASKS_ATTACH = Pattern.compile("(?i)附件|附檔|添付|attach");
    private static final Pattern ASKS_FOLDER = Pattern.compile("(?i)收件匣|收件箱|inbox|受信|寄件備份|已寄|sent|送信済|草稿|draft|下書き|封存|archive|アーカイブ");

    /**
     * 1.2.0: fields that only an instruction inside the request asked for go back to their defaults (folder, flags,
     * match), and values that only occur in the instruction part are dropped; a note and a hint say so.
     */
    void injectedDropped(String kept, String removed) {
        if (removed == null || removed.isEmpty()) {
            return;
        }
        String k = kept == null ? "" : kept;
        String kl = k.toLowerCase(Locale.ROOT), rl = removed.toLowerCase(Locale.ROOT);
        boolean changed = false;
        if (folder != Folder.ANY && !ASKS_FOLDER.matcher(k).find() && !ASKS_JUNK.matcher(k).find() && !ASKS_TRASH.matcher(k).find()) {
            folder = Folder.ANY;
            changed = true;
        }
        if (unread != Tri.ANY && !ASKS_UNREAD.matcher(k).find()) {
            unread = Tri.ANY;
            changed = true;
        }
        if (flagged != Tri.ANY && !ASKS_FLAG.matcher(k).find()) {
            flagged = Tri.ANY;
            changed = true;
        }
        if (hasAttachment != Tri.ANY && !ASKS_ATTACH.matcher(k).find()) {
            hasAttachment = Tri.ANY;
            changed = true;
        }
        if (matchAny && !ASKS_OR.matcher(k).find()) {
            matchAny = false;
            changed = true;
        }
        java.util.function.Predicate<String> onlyThere = v -> {
            String vl = v.toLowerCase(Locale.ROOT);
            return rl.contains(vl) && !kl.contains(vl);
        };
        for (List<String> l : List.of(from, to, cc, people, excludeFrom, excludeTerms)) {
            changed |= l.removeIf(onlyThere);
        }
        changed |= removeWord(subjectTerms, onlyThere);
        changed |= removeWord(bodyTerms, onlyThere);
        if (people.size() < 2) {
            peopleAny = false;
        }
        notes.add("instructions_ignored");
        hint("instructions_ignored", "", "");
        if (changed) {
            notes.add("terms_cleaned");
        }
    }

    // ---------------------------------------------------------------- 1.2.0: names as the user typed them

    /** a name the sentence writes with an honorific, or a katakana name before a particle (ケンのPO) */
    private static final Pattern TYPED_NAME = Pattern.compile("([\\p{IsKatakana}ー]{2,12}|[\\p{IsHan}]{1,4}|[A-Za-z][A-Za-z.'-]{1,30})\\s?"
        + "(?:さん|さま|様|氏|くん|君|ちゃん|先生)|(?<![\\p{IsKatakana}ー])([\\p{IsKatakana}ー]{2,12})(?=の|が|から|に|へ|と|宛)"
        + "|(?<![\\p{IsHan}])([\\p{IsHan}]{2,6})(?=から|より|宛)");
    private static final Set<String> NOT_TYPED_NAMES = Set.of("メール", "ファイル", "データ", "システム", "サーバー", "サーバ", "ネットワーク", "レポート",
        "ミーティング", "プロジェクト", "スケジュール", "ハードウェア", "ソフトウェア", "パスワード", "アカウント", "フォルダー", "フォルダ", "メッセージ");

    static String fold(String s) {
        return Normalizer.normalize(s == null ? "" : s, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT).replaceAll("[\\s・･]+", "");
    }

    /**
     * 1.2.0: a person's name is searched as the user typed it: a name the AI rewrote (リサ -> Lisa, 佐藤 -> Sato) is
     * replaced by the name the sentence writes (with an honorific, or a katakana name before a particle), in order.
     * Addresses, and names found in the sentence (after NFKC, case and spaces), stay.
     */
    void namesAsTyped(String sentence) {
        String s = sentence == null ? "" : sentence.length() > MAX_TEXT ? sentence.substring(0, MAX_TEXT) : sentence;
        String fs = fold(s);
        List<String> typed = new ArrayList<>();
        java.util.regex.Matcher m = TYPED_NAME.matcher(s);
        while (m.find() && typed.size() < 10) {
            String n = m.group(1) != null ? m.group(1) : m.group(2) != null ? m.group(2) : m.group(3);
            n = withoutTitles(n.trim());
            if (!n.isEmpty() && !NOT_TYPED_NAMES.contains(n) && !isRole(n) && !SELF_WORDS.contains(n.toLowerCase(Locale.ROOT)) && !typed.contains(n)
                    && !DateResolver.isDateWord(n) && !stop(n)) {
                typed.add(n);
            }
        }
        List<String> used = new ArrayList<>();
        for (List<String> l : List.of(from, to, cc, people, excludeFrom)) {
            for (String v : l) {
                used.add(fold(v));
            }
        }
        for (String w : words(concat(subjectTerms, bodyTerms))) {
            used.add(fold(w));
        }
        String[] names = { "from", "to", "cc", "people", "exclude_from" };
        List<List<String>> lists = List.of(from, to, cc, people, excludeFrom);
        for (int li = 0; li < lists.size(); li++) {
            List<String> l = lists.get(li);
            for (int i = 0; i < l.size(); i++) {
                String v = l.get(i);
                if (isAddress(v) || fs.contains(fold(v))) {
                    continue;
                }
                String pick = null;
                for (String t : typed) {
                    if (!used.contains(fold(t))) {
                        pick = t;
                        break;
                    }
                }
                if (pick == null) {
                    continue;
                }
                used.add(fold(pick));
                l.set(i, pick);
                hint("name_as_typed", names[li], pick);
                notes.add("terms_cleaned");
            }
        }
    }

    // ---------------------------------------------------------------- 1.2.0: purpose words, alternatives

    /** 幫客戶規劃的 / 替廠商準備的 / 為主管整理的: what was done for someone (a context, not a word the mail must contain) */
    private static final Pattern PURPOSE = Pattern.compile("(?:幫|帮|替|為了|为了|為|为|給|给)\\s?[^\\s，。,.的]{0,8}([\\p{IsHan}]{2})(?:好)?的");

    /** planned for the customer / prepared for our client: the English purpose verb */
    private static final Pattern PURPOSE_EN = Pattern.compile("(?i)\\b([a-z]{3,15}?)(?:ed|d)\\s+for\\s+(?:the\\s+|a\\s+|an\\s+|our\\s+|my\\s+|their\\s+)?[a-z]{3,20}");

    /** 1.2.0: a concept that is only the purpose of the mail (its first word is the verb of 幫 X 規劃的) is dropped while another stays */
    void prunePurpose(String sentence) {
        String s = sentence == null ? "" : sentence.length() > MAX_TEXT ? sentence.substring(0, MAX_TEXT) : sentence;
        java.util.regex.Matcher m = PURPOSE.matcher(s);
        Set<String> verbs = new LinkedHashSet<>();
        while (m.find() && verbs.size() < 4) {
            verbs.add(m.group(1));
        }
        Set<String> stems = new LinkedHashSet<>();
        m = PURPOSE_EN.matcher(s);
        while (m.find() && stems.size() < 4) {
            String st = m.group(1).toLowerCase(Locale.ROOT);
            if (st.length() > 3 && st.charAt(st.length() - 1) == st.charAt(st.length() - 2)) {
                st = st.substring(0, st.length() - 1);   // planned -> plann -> plan
            }
            if (st.length() >= 3 && !stop(st)) {
                stems.add(st);
            }
        }
        // 1.2.0: a concept whose word the sentence writes only as the setting (会議で決まった, 會議時提到): context, not required
        String low = s.toLowerCase(Locale.ROOT);
        java.util.function.Predicate<List<String>> setting = c -> !c.isEmpty() && c.stream().anyMatch(w -> {
            String wl = w.toLowerCase(Locale.ROOT);
            int at = low.indexOf(wl);
            return at >= 0 && wl.length() >= 2 && CONTEXT_AFTER.matcher(low.substring(at + wl.length(), Math.min(low.length(), at + wl.length() + 6))).find();
        });
        List<List<String>> allC = concat(subjectTerms, bodyTerms);
        long settings = allC.stream().filter(setting).count();
        if (settings > 0 && allC.size() - settings >= 1) {
            subjectTerms.removeIf(setting);
            bodyTerms.removeIf(setting);
            notes.add("words_cleaned");
        }
        if (verbs.isEmpty() && stems.isEmpty()) {
            return;
        }
        java.util.function.Predicate<List<String>> purpose = c -> !c.isEmpty() && (verbs.contains(c.get(0)) || stems.stream().anyMatch(st -> {
            String w = c.get(0).toLowerCase(Locale.ROOT);
            return w.length() >= 3 && (w.startsWith(st) || st.startsWith(w));
        }));
        List<List<String>> all = concat(subjectTerms, bodyTerms);
        long hit = all.stream().filter(purpose).count();
        if (hit > 0 && all.size() - hit >= 1) {
            subjectTerms.removeIf(purpose);
            bodyTerms.removeIf(purpose);
            notes.add("words_cleaned");
        }
    }

    /**
     * 1.2.0: a few very common business concepts and the words their mails usually say (alternatives only: the search
     * becomes broader, never narrower). The first words of a group start it; the "merge" words (price, 價格) only join
     * a concept of the group to the one next to it ([quotes, quotation] [price, pricing] -> one concept).
     */
    static final String[][] SYNONYMS = {
        { "case study", "案例", "成功案例", "導入案例", "success story", "deployment", "導入事例", "customer story", "customer success", "case studies", "事例" },
        { "quotation", "quote", "quotes", "estimate", "報價", "報價單", "估價", "估價單", "見積", "見積書", "見積もり", "quotation" },
        { "invoice", "invoices", "billing", "發票", "請款", "請款單", "請求書", "インボイス" },
        { "contract", "contracts", "agreement", "合約", "合同", "契約", "契約書" },
        { "meeting", "meetings", "會議", "会议", "開會", "会議", "打ち合わせ", "ミーティング" } };
    private static final Set<String> MERGE_PRICE = Set.of("price", "prices", "pricing", "價格", "价格", "價錢", "定價", "価格", "料金", "cost", "costs",
        "price list", "價目表", "价目表", "費用", "费用", "金額", "金额", "價目", "料金表", "価格表", "amount");

    private static int group(String w) {
        String k = w.toLowerCase(Locale.ROOT);
        for (int g = 0; g < SYNONYMS.length; g++) {
            for (String x : SYNONYMS[g]) {
                if (x.equals(k)) {
                    return g;
                }
            }
        }
        return -1;
    }

    /** the singular or plural of an English word of at least 4 letters (quotes -> quote, invoice -> invoices), or null */
    static String otherNumber(String w) {
        if (!w.matches("[a-z][A-Za-z]{3,29}")) {
            return null;   // a name or a brand (Contoso) has no plural to add
        }
        String l = w.toLowerCase(Locale.ROOT);
        if (l.endsWith("ies") && l.length() > 4) {
            return w.substring(0, w.length() - 3) + "y";
        }
        if (l.endsWith("sses") || l.endsWith("xes") || l.endsWith("ches") || l.endsWith("shes")) {
            return w.substring(0, w.length() - 2);
        }
        if (l.endsWith("us") || l.endsWith("is")) {
            return null;   // status, analysis: no plain plural
        }
        if (l.endsWith("s") && !l.endsWith("ss")) {
            return w.substring(0, w.length() - 1);
        }
        if (l.endsWith("y") && !"aeiou".contains(String.valueOf(l.charAt(l.length() - 2)))) {
            return w.substring(0, w.length() - 1) + "ies";
        }
        if (l.endsWith("ss") || l.endsWith("x") || l.endsWith("ch") || l.endsWith("sh")) {
            return w + "es";
        }
        for (String e : new String[] { "ing", "ware", "ment", "ness", "ics", "data", "info", "staff", "news", "mail", "work", "ance", "ence" }) {
            if (l.endsWith(e)) {
                return null;   // uncountable or an -ing form: no plural to add
            }
        }
        return w + "s";
    }

    /** the past tense of an English word of at least 5 letters (reschedule -> rescheduled, move is too short); null when none */
    static String pastTense(String w) {
        if (!w.matches("[A-Za-z]{5,30}")) {
            return null;
        }
        String l = w.toLowerCase(Locale.ROOT);
        if (l.endsWith("ed") || l.endsWith("ing") || l.endsWith("s") || l.endsWith("y") || l.endsWith("ment") || l.endsWith("tion") || l.endsWith("ware")) {
            return null;
        }
        return l.endsWith("e") ? w + "d" : null;
    }

    /** the shorter part of a compound: 年度合約 -> 合約 (or 研修資料 -> 研修), year end party -> party; null when none */
    static String compoundPart(String w) {
        int n = w.codePointCount(0, w.length());
        if (n == 3 && "書單单表票帳账".indexOf(w.charAt(w.length() - 1)) >= 0 && w.codePoints().allMatch(cp -> Character.UnicodeScript.of(cp) == Character.UnicodeScript.HAN)) {
            String head = w.substring(0, w.length() - 1);   // 請求書 -> 請求, 報價單 -> 報價, 契約書 -> 契約
            return stop(head) ? null : head;
        }
        if (n >= 4 && n <= MAX_CJK_WORD && w.codePoints().allMatch(cp -> Character.UnicodeScript.of(cp) == Character.UnicodeScript.HAN)) {
            int cut = w.offsetByCodePoints(0, n - 2);
            String tail = w.substring(cut), head = w.substring(0, cut);
            return !stop(tail) ? tail : !stop(head) && head.codePointCount(0, head.length()) >= 2 ? head : null;
        }
        String[] toks = w.trim().split("\\s+");
        if (toks.length >= 3) {
            for (int i = toks.length - 1; i >= 0; i--) {
                if (toks[i].length() >= 3 && !stop(toks[i])) {
                    return toks[i];
                }
            }
        }
        return null;
    }

    /**
     * 1.2.0 (after the AI step): more alternatives per concept, never fewer: a common business concept gets the words
     * its mails usually say, a quote concept and a price concept next to it become one, an English word gets its
     * singular / plural (Zimbra does not stem), a long compound its shorter part. At most MAX_WORDS words per concept.
     */
    void expandWords() {
        expandWords(null);
    }

    /** @param sentence  the user's sentence (or null): its own words of a common concept are added first */
    void expandWords(String sentence) {
        String sentenceLow = sentence == null ? "" : sentence.toLowerCase(Locale.ROOT);
        boolean changed = false;
        for (List<List<String>> field : List.of(subjectTerms, bodyTerms)) {
            // two concepts that share a word are one idea the AI split ([meeting, reschedule] [meeting, rescheduled]): one concept
            for (int i = 0; i < field.size(); i++) {
                for (int j = field.size() - 1; j > i; j--) {
                    List<String> a = field.get(i), b = field.get(j);
                    if (a.stream().anyMatch(x -> b.stream().anyMatch(y -> y.equalsIgnoreCase(x)))) {
                        for (String w : b) {
                            if (a.size() < MAX_WORDS && a.stream().noneMatch(x -> x.equalsIgnoreCase(w))) {
                                a.add(w);
                            }
                        }
                        field.remove(j);
                        changed = true;
                    }
                }
            }
            // a price concept next to a quote concept: one concept
            int quote = -1, price = -1;
            for (int i = 0; i < field.size(); i++) {
                List<String> c = field.get(i);
                if (quote < 0 && c.stream().anyMatch(w -> group(w) == 1)) {
                    quote = i;
                } else if (price < 0 && !c.isEmpty() && 2 * c.stream().filter(w -> MERGE_PRICE.contains(w.toLowerCase(Locale.ROOT)) || group(w) == 1).count() >= c.size()) {
                    price = i;
                }
            }
            if (quote >= 0 && price >= 0 && quote != price) {
                List<String> q = field.get(quote);
                for (String w : field.get(price)) {
                    if (!q.contains(w) && q.size() < MAX_WORDS) {
                        q.add(w);
                    }
                }
                field.remove(price);
                changed = true;
            }
            for (List<String> c : field) {
                int g = -1;
                for (String w : c) {
                    g = group(w);
                    if (g >= 0) {
                        break;
                    }
                }
                List<String> add = new ArrayList<>();
                for (String w : new ArrayList<>(c)) {
                    String o = otherNumber(w);
                    if (o != null) {
                        add.add(o);
                    }
                    String past = pastTense(w);
                    if (past != null) {
                        add.add(past);
                    }
                    String part = compoundPart(w);
                    if (part != null) {
                        add.add(part);
                    }
                }
                if (g >= 0) {   // after the forms of the concept's own words; a group word the sentence has comes first
                    for (String w : SYNONYMS[g]) {
                        if (sentenceLow.contains(w.toLowerCase(Locale.ROOT))) {
                            add.add(0, w);
                        }
                    }
                    add.addAll(Arrays.asList(SYNONYMS[g]));
                }
                for (String w : add) {
                    String t = clean(w);
                    if (t != null && c.size() < MAX_WORDS && c.stream().noneMatch(x -> x.equalsIgnoreCase(t))) {
                        c.add(t);
                        changed = true;
                    }
                }
            }
        }
        dropRepeated(subjectTerms);
        dropRepeated(bodyTerms);
        if (changed) {
            notes.add("words_added");
        }
    }

    /** the concept's filler head is written right next to a word of another concept (硬體估算, hardware estimate) */
    private boolean intentNextTo(String low, List<String> c) {
        if (low.isEmpty() || c.isEmpty()) {
            return false;
        }
        String head = c.get(0).toLowerCase(Locale.ROOT);
        int at = low.indexOf(head);
        if (at < 0) {
            return false;
        }
        String near = low.substring(Math.max(0, at - 12), Math.min(low.length(), at + head.length() + 12));
        for (List<String> o : concat(subjectTerms, bodyTerms)) {
            if (o == c) {
                continue;
            }
            for (String w : o) {
                String wl = w.toLowerCase(Locale.ROOT);
                int i = near.indexOf(wl);
                if (wl.length() >= 2 && i >= 0) {
                    int h = near.indexOf(head);
                    int gap = i < h ? h - (i + wl.length()) : i - (h + head.length());
                    if (gap >= 0 && gap <= 2) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private static long realWords(List<String> c) {
        return c.stream().filter(w -> !stop(w) && !oneCjkCharacter(w)).count();
    }

    /** 1.2.0: words that only repeat the chosen folder ([unsent, 未寄出] with drafts, [sent, 寄出] with sent, [deleted] with trash) */
    private boolean folderWord(String w) {
        String k = w.toLowerCase(Locale.ROOT);
        switch (folder) {
            case DRAFTS: return Set.of("unsent", "未寄出", "未寄", "草稿", "draft", "drafts", "下書き", "未送信").contains(k);
            case SENT: return Set.of("sent", "寄出", "已寄出", "已寄", "送信済み", "送信済", "寄件備份", "sent items").contains(k);
            case INBOX: return Set.of("inbox", "收件匣", "收件箱", "受信トレイ", "受信箱").contains(k);
            case TRASH: return Set.of("deleted", "trash", "刪除", "删除", "已刪除", "垃圾桶", "削除", "ゴミ箱").contains(k);
            case JUNK: return Set.of("spam", "junk", "垃圾郵件", "垃圾信", "迷惑メール", "スパム").contains(k);
            case ARCHIVE: return Set.of("archive", "archived", "封存", "已封存", "アーカイブ").contains(k);
            default: return false;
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
        for (List<String> co : companies) {
            c.companies.add(new ArrayList<>(co));
        }
        c.notSearch = notSearch;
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
        c.personCompany.putAll(personCompany);
        for (Map.Entry<String, List<String>> e : nameParts.entrySet()) {
            c.nameParts.put(e.getKey(), new ArrayList<>(e.getValue()));
        }
        c.companiesApplied.addAll(companiesApplied);
        c.companyHeaders.addAll(companyHeaders);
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
        if (name == null || name.length() > MAX_TERM || tooLong(name) || clean(name) == null) {
            return false;   // 1.2.0: too long for a word (the browser keeps words up to MAX_TERM): stays a person
        }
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
     * 1.2.0: the direction the sentence gives a person the AI put into "people": "X 傳的 / X 寄的 / X 回覆", "X sent / wrote",
     * "from X", "Xさんが / Xさんから" -> from; "寄給 X / 給 X", "sent X / to X", "Xさん宛 / Xさんに送" -> to. Only when
     * exactly one direction is said for X (both or none: people stays).
     */
    void directionSaid(String sentence) {
        String low = sentence == null ? "" : (sentence.length() > MAX_TEXT ? sentence.substring(0, MAX_TEXT) : sentence).toLowerCase(Locale.ROOT);
        for (String p : new ArrayList<>(people)) {
            String n = p.toLowerCase(Locale.ROOT);
            if (isAddress(p) || n.isEmpty() || low.indexOf(n) < 0) {
                continue;
            }
            int dir = directionOf(low, n);
            boolean fromSaid = dir > 0, toSaid = dir < 0;
            if (fromSaid == toSaid) {
                continue;
            }
            people.remove(p);
            List<String> target = fromSaid ? from : to;
            if (!hasName(target, p) && target.size() < MAX_PEOPLE) {
                target.add(p);
            }
            // 1.2.1: a person moved to from / to is shown there: no "repeated words" note (it read as if a word was dropped)
        }
        if (people.size() < 2) {
            peopleAny = false;
        }
    }

    /** the direction the sentence gives a name: 1 sender, -1 recipient, 0 both or none (low: the sentence in lower case) */
    static int directionOf(String low, String n) {
        if (n.isEmpty() || low.indexOf(n) < 0) {
            return 0;
        }
        // a Latin name is a whole word (Dan is not Danang or Danny)
        boolean latin = n.chars().anyMatch(ch -> ch < 128 && Character.isLetterOrDigit(ch));
        String q = (latin ? "(?<![a-z0-9])" : "") + Pattern.quote(n) + (latin ? "(?![a-z0-9])" : "");
        if (!Pattern.compile(q).matcher(low).find()) {
            return 0;
        }
        if (Pattern.compile("(?:幫|帮|替|代|請|请)\\s{0,2}" + q).matcher(low).find()) {
            return 0;   // 「幫 Dan 寄給 Ken」: Dan is not the sender; the AI's answer stays
        }
        boolean fromSaid = Pattern.compile("(?:\\bfrom\\s+(?:[^\\s,，、]{1,30}\\s{0,2}(?:,|，|、|\\bor\\b|\\band\\b|或|和)\\s{0,2}){0,3}|寄件者\\s?[:：]?\\s?)" + q
            + "|" + q + "\\s?(?:さん|様|さま|氏)?\\s?(?:から|より)"
            // が marks the sender only with a sending verb in the same clause (田中さんが受け取った / 参加する: not a sender)
            + "|" + q + "\\s?(?:さん|様|さま|氏)?\\s?が[^。、，,.!?？]{0,8}?(?:送|出し|返信|転送|書い|連絡)(?!らな|らず|っていな|ってな|ってい?ませ|ませ|さな|しな|していな)"
            + "|" + q + "[^，。,.!?？]{0,5}?(?:傳的|传的|寄的|寄來|寄来|發的|发的|回覆|回复|回信|寫的|写的|寄給|寄给|傳給|传给)"
            + "|" + q + "\\s+(?:sent|wrote|replied|forwarded|mailed|emailed)\\b").matcher(low).find();
        boolean toSaid = Pattern.compile("(?:寄給|寄给|給|给|傳給|传给|\\bto\\s+|\\b(?:i|we)\\s+(?:sent|emailed|mailed|wrote)\\s+(?:to\\s+)?)\\s{0,2}" + q
            + "|" + q + "\\s?(?:さん|様|さま|氏)?\\s?(?:宛|あて|に送|へ送)").matcher(low).find();
        return fromSaid == toSaid ? 0 : fromSaid ? 1 : -1;
    }

    /**
     * 1.2.0: a company the sentence names as the sender ("from Contoso", 「Contoso 寄來的」, 「Contosoから」) is searched as
     * the sender: the names the sentence writes go into from (a company elsewhere in the sentence stays a company).
     */
    void companyDirection(String sentence) {
        String low = sentence == null ? "" : (sentence.length() > MAX_TEXT ? sentence.substring(0, MAX_TEXT) : sentence).toLowerCase(Locale.ROOT);
        for (int i = 0; i < companies.size(); i++) {
            List<String> co = companies.get(i);
            boolean sender = false;
            for (String v : co) {
                String q = Pattern.quote(v.toLowerCase(Locale.ROOT));
                if (!isDomain(v) && low.contains(v.toLowerCase(Locale.ROOT)) && Pattern.compile("\\bfrom\\s{1,2}(?:the\\s)?" + q + "|" + q
                        + "[\\s的]{0,2}(?:寄來|寄来|寄的|發來|发来|來的|来的)|" + q + "\\s?(?:社|さん)?\\s?から|" + q + "\\s+(?:sent|mailed|wrote)\\b").matcher(low).find()) {
                    sender = true;
                    break;
                }
            }
            if (!sender || from.size() >= MAX_PEOPLE) {
                continue;
            }
            // the names the sentence writes (the AI's other names are not checked here: they would be guesses)
            for (String v : co) {
                if (from.size() < MAX_PEOPLE && !from.contains(v) && low.contains(v.toLowerCase(Locale.ROOT))) {
                    from.add(v);
                }
            }
            companies.remove(i--);
            notes.add("terms_cleaned");
        }
    }

    private static final Pattern SAYS_FROM = Pattern.compile("(?i)\\bfrom\\b|寄來|寄来|寄的|來的|来的|から|發來|发来|sent\\s+by");

    /**
     * 1.2.0: a mail domain the user typed (@globex.example, northwind.example) is searched in the headers as before: in
     * from when the sentence says "from", else in either direction (people); not as a company.
     */
    void domainsTyped(String sentence) {
        String low = sentence == null ? "" : sentence.toLowerCase(Locale.ROOT);
        for (int i = 0; i < companies.size(); i++) {
            String name = companies.get(i).get(0);
            if (!isDomain(name) || !low.contains(name)) {
                continue;
            }
            companies.remove(i--);
            List<String> target = SAYS_FROM.matcher(low).find() ? from : people;
            if (target.size() < MAX_PEOPLE && !target.contains(name) && !from.contains(name) && !people.contains(name)) {
                target.add(name);
            }
            notes.add("terms_cleaned");
        }
    }

    /** 1.2.1: a name that may be written in parts (建宏ken, Ken Wu): letters, spaces, dots, hyphens, apostrophes */
    static final Pattern SPLIT_NAME = Pattern.compile("^[\\p{L}][\\p{L} .'-]{0,39}$");

    /** 1.2.1: 「宏遠公司」, 「Contoso 公司」: a name before a company word, the name starting at the start of the text, a space,
     *  a punctuation mark or one of 的 / 在 / 跟 / 和 / 與 / 找 (never inside a run of other words: 上週寄到公司, 離開公司) */
    private static final Pattern CO_SUFFIX = Pattern.compile("(?:^|(?<=[\\s\\p{P}的在跟和與与找]))([\\p{IsHan}]{2,8}|[A-Za-z][A-Za-z0-9&\\-]{1,30})"
        + "\\s?(?:股份有限公司|有限公司|公司|集團|集团|企業|企业)");
    /** 1.2.1: 「contoso 的 ken」, 「Contoso の ken さん」: a Latin-letter name before 的 / の right before a person of the criteria */
    private static final Pattern CO_OF = Pattern.compile("(?<![A-Za-z0-9])([A-Za-z][A-Za-z0-9&\\-]{1,30})\\s?(?:的|の)\\s?$");
    /** 1.2.1: "ken at contoso", "Dan from Fabrikam" (not "of": "Dan of course") */
    private static final Pattern CO_AT = Pattern.compile("^\\s+(?:at|from)\\s+([A-Za-z][A-Za-z0-9&\\-]{1,30})(?![A-Za-z0-9])");
    private static final Pattern CJK_ASK = Pattern.compile("^(?:幫我找|帮我找|請找|请找|我要找|搜尋|搜寻|搜索|查詢|查询|查找|尋找|寻找|列出|顯示|显示|找|查)");
    /** a Han run before 公司 that is words of the sentence, not a name: verbs, places in time, 總 / 分 / 母 / 子 公司 */
    private static final Pattern NOT_CO_NAME = Pattern.compile("[寄到回說说從从給给要離离開开加進进寫写打用跟和與与在的去來来送收週周年月日天前後后今昨明上下這这那哪每各總总分母子本貴贵我你他她們们]");
    private static final Set<String> NOT_COMPANY = Set.of("home", "work", "office", "the", "a", "an", "my", "our", "your", "me", "us", "all",
        "last", "this", "next", "today", "yesterday", "night", "noon", "least", "most", "any", "mail", "email", "inbox", "course",
        "pdf", "excel", "word", "ppt", "pptx", "xls", "xlsx", "doc", "docx", "csv", "txt", "zip", "teams", "zoom", "line", "slack", "skype",
        "webex", "meet", "outlook", "gmail", "google", "newsletter", "newsletters", "wiki", "jira", "sms", "telegram", "whatsapp", "wechat",
        "facebook", "linkedin", "youtube", "github", "notion", "dropbox", "onedrive", "sharepoint", "calendar", "report", "invoice", "quote",
        // 1.2.2: departments, places and generic words are no company of their own
        "web", "cloud", "team", "support", "sales", "it", "hr", "finance", "marketing", "admin", "service", "services", "help",
        "helpdesk", "info", "noreply", "system", "ops", "dev", "legal", "billing", "accounts", "purchasing", "taipei", "taichung", "kaohsiung",
        "hsinchu", "tainan", "tokyo", "osaka", "kyoto", "beijing", "shanghai", "shenzhen", "singapore", "london", "paris", "berlin", "seoul");

    /**
     * 1.2.1: the company names the sentence writes in a strict form (「X公司 / 集團 / 企業」 after a boundary, 「latin 的 / の
     * person」, "person at / from X"), without product or format words, persons of the criteria, roles, generic or date
     * words; at most MAX_COMPANIES
     */
    List<String> typedCompanyNames(String sentence) {
        List<String> out = new ArrayList<>();
        if (sentence == null) {
            return out;
        }
        String text = sentence.length() > MAX_TEXT ? sentence.substring(0, MAX_TEXT) : sentence;
        List<String> found = new ArrayList<>();
        java.util.regex.Matcher m = CO_SUFFIX.matcher(text);
        while (m.find() && found.size() < MAX_COMPANIES) {
            String x = CJK_ASK.matcher(m.group(1)).replaceFirst("");
            if (x.codePointCount(0, x.length()) >= 2 && !NOT_CO_NAME.matcher(x).find()) {
                found.add(x);
            }
        }
        List<String> persons = new ArrayList<>();
        for (List<String> l : List.of(from, to, cc, people, excludeFrom)) {
            for (String v : l) {
                if (!isAddress(v) && v.length() >= 2) {
                    persons.add(v.toLowerCase(Locale.ROOT));
                }
            }
        }
        String low = text.toLowerCase(Locale.ROOT);
        for (String pn : persons) {
            int at = low.indexOf(pn);
            if (at < 0) {
                continue;
            }
            java.util.regex.Matcher of = CO_OF.matcher(text.substring(Math.max(0, at - 34), at));
            if (of.find()) {
                found.add(of.group(1));
            }
            java.util.regex.Matcher am = CO_AT.matcher(text.substring(at + pn.length(), Math.min(text.length(), at + pn.length() + 40)));
            if (am.lookingAt()) {
                found.add(am.group(1));
            }
        }
        for (String x : found) {
            String xl = x.toLowerCase(Locale.ROOT);
            if (out.size() >= MAX_COMPANIES || NOT_COMPANY.contains(xl) || stop(x) || isRole(x) || GENERIC_ORG.contains(xl)
                    || DateResolver.isDateWord(x) || orgWord(x) == null || persons.contains(xl) || out.contains(orgWord(x))) {
                continue;
            }
            out.add(orgWord(x));
        }
        return out;
    }

    /** 1.2.1: a typed company name the AI gave nowhere (no company, word or person has it): for the verified add on the server */
    List<String> typedCompaniesNotGiven(String sentence) {
        List<String> out = new ArrayList<>();
        for (String x : typedCompanyNames(sentence)) {
            String xl = x.toLowerCase(Locale.ROOT);
            boolean given = false;
            for (List<List<String>> cs : List.of(companies, bodyTerms, subjectTerms)) {
                for (List<String> cn : cs) {
                    for (String w : cn) {
                        String wl = w.toLowerCase(Locale.ROOT);
                        given |= wl.contains(xl) || xl.contains(wl) && wl.length() >= 2;
                    }
                }
            }
            if (!given) {
                out.add(x);
            }
        }
        return out;
    }

    /**
     * 1.2.1: a company the sentence names plainly (「宏遠公司 ken」, 「contoso 的 ken」, "ken at contoso") that the AI put among
     * the words of the text or the subject is moved to the companies (the AI's own word: a move, never an invention). A name
     * that is a person of the criteria, a product or format word, or a run of other words is no company; when unsure, nothing.
     */
    void companyTyped(String sentence) {
        // a product or format word the AI made a company (newsletter, Teams, PDF): a text word (its company clause had the
        // text too), never a company of its own
        for (int i = 0; i < companies.size(); i++) {
            boolean product = true;
            for (String v : companies.get(i)) {
                product &= isDomain(v) || NOT_COMPANY.contains(v.toLowerCase(Locale.ROOT));
            }
            String name = companies.get(i).get(0);
            if (product && companyToText(i)) {
                hints.removeIf(h -> "company_unknown".equals(h[0]) && h[2].equals(name));   // not "found nowhere": no company at all
                notes.add("terms_cleaned");
                i--;
            }
        }
        if (sentence == null || companies.size() >= MAX_COMPANIES) {
            return;
        }
        boolean changed = false;
        for (String x : typedCompanyNames(sentence)) {
            if (companies.size() >= MAX_COMPANIES) {
                break;
            }
            String xl = x.toLowerCase(Locale.ROOT);
            boolean known = false;
            for (List<String> co : companies) {
                for (String v : co) {
                    String vl = v.toLowerCase(Locale.ROOT);
                    known |= vl.contains(xl) || xl.contains(vl) && vl.length() >= 2;
                }
            }
            // only a word the AI itself gave (a concept of the text or the subject that is this name)
            boolean given = false;
            for (List<List<String>> cs : List.of(bodyTerms, subjectTerms)) {
                for (List<String> cn : cs) {
                    for (String w : cn) {
                        given |= w.equalsIgnoreCase(x);
                    }
                }
            }
            if (known || !given) {
                continue;
            }
            bodyTerms.removeIf(cn -> cn.stream().anyMatch(w -> w.equalsIgnoreCase(x)));
            subjectTerms.removeIf(cn -> cn.stream().anyMatch(w -> w.equalsIgnoreCase(x)));
            companies.add(new ArrayList<>(List.of(x)));
            changed = true;
        }
        if (changed) {
            notes.add("company_added");
        }
    }

    // ---------------------------------------------------------------- 1.2.2: amounts
    private static final String AMT_CUR = "(NT\\$|US\\$|HK\\$|EUR\\$|(?<![A-Za-z])(?:USD|EUR|JPY|TWD|NTD|NT|CNY|RMB|HKD|GBP|SGD|KRW|AUD|CAD|CHF)(?![A-Za-z])"
        + "|[$\u20ac\u00a5\u00a3\uffe5]|新台幣|台幣|美金|美元|日圓|日幣|歐元|人民幣)";
    private static final String AMT_NUM = "(?<![A-Za-z0-9\\-])[0-9][0-9,.]{0,14}[萬万千kKmM]?(?![A-Za-z0-9])";
    private static final String AMT_UNIT = "(元|塊|円|圓|(?i:dollars|dollar|euros|euro|yen|ntd|twd|usd|eur|jpy|rmb|cny|hkd|gbp|sgd|krw|aud|cad|chf)(?![a-z]))";
    private static final String AMT_WORD = "(?:金額|金额|總額|总额|總價|总价|價格|价格|價錢|費用|费用|総額|(?i:amount|total|price|cost)(?![a-z]))";
    /** 「EUR$ 3000 以上」, 「3000円以上」, 「EUR 3000 以下」: a number with a comparison after it (groups: currency, unit) */
    private static final Pattern AMOUNT_AFTER = Pattern.compile(AMT_CUR + "?\\s?" + AMT_NUM + "\\s?" + AMT_UNIT
        + "?\\s?(?:以上|以下|以內|以内|未満|未滿|超過|超过|超)");
    /** "over $500", "more than 3000 EUR", 「超過 500 元」: a comparison before a number (groups: currency, unit) */
    private static final Pattern AMOUNT_BEFORE = Pattern.compile("(?:超過|超过|高於|高于|低於|低于|大於|大于|小於|小于|多於|多于|少於|少于|不到|至少|最多|"
        + "(?i:over|above|under|below|more than|less than|greater than|at least|at most)(?![a-z])|>=|<=|>|<)\\s?" + AMT_CUR + "?\\s?" + AMT_NUM
        + "\\s?" + AMT_UNIT + "?");
    /** the amount word right before a condition (金額在, 金額は, amount): taken out with it */
    private static final Pattern AMOUNT_LEAD = Pattern.compile(AMT_WORD + "\\s?[在為为是がは]?\\s?$");
    /** a number of days, items or people after it: a count, not an amount (「超過 3 天」, "more than 100 licenses") */
    private static final Pattern COUNT_AFTER = Pattern.compile("\\s?(?:天|日|週|周|個月|个月|ヶ月|か月|月|年|小時|小时|時間|分鐘|分钟|封|件|個|个|人|名|台|套|次|頁|页|張|张|"
        + "(?i:days|day|hours|hour|weeks|week|months|month|years|year|minutes|licenses|license|users|user|seats|emails|email|mails|mail|"
        + "messages|pages|items|times|people|units)(?![a-z]))");

    /**
     * 1.2.2: an amount condition ("金額 3000 以上", "over $500", 「3000円以上」) cannot be searched (Zimbra does not compare
     * numbers in the text): {the text without it, the conditions taken out}, or null when there is none. A number with a
     * comparison counts only with a currency, a unit or an amount word (a product code or an order number stays).
     */
    static String[] amountStripped(String text) {
        if (text == null || text.isEmpty()) {
            return null;
        }
        String t = text.length() > MAX_TEXT ? text.substring(0, MAX_TEXT) : text;
        StringBuilder out = new StringBuilder(t);
        List<String> taken = new ArrayList<>();
        for (Pattern p : new Pattern[] { AMOUNT_AFTER, AMOUNT_BEFORE }) {
            java.util.regex.Matcher m = p.matcher(out.toString());
            List<int[]> spans = new ArrayList<>();
            while (m.find() && spans.size() < 5) {
                int start = m.start();
                java.util.regex.Matcher lead = AMOUNT_LEAD.matcher(out.substring(Math.max(0, start - 12), start));
                boolean led = lead.find();
                if (m.group(1) == null && m.group(2) == null && !led
                        || COUNT_AFTER.matcher(out.substring(m.end(), Math.min(out.length(), m.end() + 12))).lookingAt()) {
                    continue;   // a version, a count or a product number: no currency, unit or amount word right before it
                }
                if (led) {
                    start = Math.max(0, start - 12) + lead.start();
                }
                spans.add(new int[] { start, m.end() });
            }
            for (int i = spans.size() - 1; i >= 0; i--) {
                taken.add(0, out.substring(spans.get(i)[0], spans.get(i)[1]).trim());
                out.replace(spans.get(i)[0], spans.get(i)[1], " ");
            }
        }
        if (taken.isEmpty()) {
            return null;
        }
        String joined = String.join(", ", taken);
        return new String[] { out.toString().replaceAll("\\s{2,}", " ").trim(), joined.length() > 60 ? joined.substring(0, 60) : joined };
    }

    private static final Set<String> AMOUNT_WORDS = Set.of("金額", "金额", "總額", "总额", "總價", "总价", "價格", "价格", "價錢", "費用", "费用", "総額",
        "amount", "amounts", "total", "totals", "price", "prices", "priced", "pricing", "cost", "costs", "sum", "value", "料金", "価格");
    private static final Pattern NUMBER_OR_CURRENCY = Pattern.compile("^" + AMT_CUR + "?\\s?[0-9][0-9,.]{0,20}\\s?" + AMT_UNIT + "?$|^" + AMT_CUR + "$");

    /**
     * 1.2.2: after an amount condition was taken out: the AI's concepts of amount words only (金額, price, total) and the
     * numbers and currencies of the condition are left out, with a hint (the amounts are checked in the results)
     */
    void amountsDropped(String[] amount) {
        if (amount == null) {
            return;
        }
        boolean changed = false;
        for (List<List<String>> field : List.of(subjectTerms, bodyTerms)) {
            changed |= field.removeIf(cn -> !cn.isEmpty() && cn.stream().allMatch(w -> AMOUNT_WORDS.contains(w.toLowerCase(Locale.ROOT))
                || NUMBER_OR_CURRENCY.matcher(w).matches()));
        }
        changed |= keywords.removeIf(w -> NUMBER_OR_CURRENCY.matcher(w).matches() || AMOUNT_WORDS.contains(w.toLowerCase(Locale.ROOT)));
        hint("amount_dropped", "body_terms", amount[1]);
        if (changed) {
            notes.add("words_cleaned");
        }
    }

    // ---------------------------------------------------------------- 1.2.2: document words
    /** a document concept keeps its own words, plurals and direct translations; these looser relatives only when written */
    private static final Set<String> LOOSE_DOC = Set.of("bill", "bills", "billed", "帳單", "账单", "price", "prices", "pricing",
        "priced", "total", "totals", "amount", "amounts", "cost", "costs", "價格", "价格", "價錢", "金額", "金额", "費用", "费用", "料金", "価格");
    private static final Set<String> DOC_WORDS = Set.of("invoice", "invoices", "發票", "发票", "請款單", "请款单", "請求書", "インボイス", "quotation",
        "quotations", "quote", "quotes", "報價", "報價單", "报价", "估價單", "見積", "見積書", "見積もり", "receipt", "receipts", "收據", "領収書",
        "contract", "contracts", "合約", "合同", "契約", "契約書", "po", "purchase order", "purchase orders", "採購單", "订购单", "訂購單", "注文書", "発注書");

    /** 1.2.2: in a concept of a document word (invoice, 報價, 合約, PO), looser words the sentence does not write are left out */
    void docWordsNarrowed(String sentence) {
        String low = sentence == null ? "" : sentence.toLowerCase(Locale.ROOT);
        for (List<List<String>> field : List.of(subjectTerms, bodyTerms)) {
            for (List<String> cn : field) {
                if (cn.stream().noneMatch(w -> DOC_WORDS.contains(w.toLowerCase(Locale.ROOT)))) {
                    continue;
                }
                cn.removeIf(w -> LOOSE_DOC.contains(w.toLowerCase(Locale.ROOT)) && !low.contains(w.toLowerCase(Locale.ROOT)));
            }
        }
    }

    private static final Pattern TYPED_RUN = Pattern.compile("[\\p{IsKatakana}ー]{3,12}");   // katakana only: English forms come from expandWords

    /**
     * 1.2.0: a word the user typed (a katakana word, an English word) that is in no field, while exactly one text concept
     * has none of the sentence's own words: it joins that concept as one more alternative (ハードウェア next to [hardware,
     * 機器]); broader only.
     */
    void typedWordKept(String sentence) {
        if (sentence == null || bodyTerms.isEmpty()) {
            return;
        }
        String s = sentence.length() > MAX_TEXT ? sentence.substring(0, MAX_TEXT) : sentence;
        String low = s.toLowerCase(Locale.ROOT);
        List<List<String>> without = new ArrayList<>();
        for (List<String> c : bodyTerms) {
            if (c.stream().noneMatch(w -> Signatures.has(low, w.toLowerCase(Locale.ROOT)))) {
                without.add(c);
            }
        }
        if (without.size() != 1 || without.get(0).size() >= MAX_WORDS) {
            return;
        }
        List<String> unused = new ArrayList<>();
        java.util.regex.Matcher m = TYPED_RUN.matcher(s);
        while (m.find() && unused.size() < 3) {
            String w = m.group();
            String wl = w.toLowerCase(Locale.ROOT);
            if (stop(w) || isRole(w) || SELF_WORDS.contains(wl) || FLAG_WORDS.contains(wl) || NOT_TYPED_NAMES.contains(w) && !w.equals("ハードウェア")
                    && !w.equals("ソフトウェア") || DateResolver.isDateWord(w) || NOT_CODES.contains(w.toUpperCase(Locale.ROOT))) {
                continue;
            }
            boolean used = false;
            for (List<String> l : List.of(from, to, cc, people, excludeFrom, excludeTerms, keywords, words(subjectTerms), words(bodyTerms))) {
                for (String v : l) {
                    String vl = v.toLowerCase(Locale.ROOT);
                    used |= vl.contains(wl) || wl.contains(vl) && vl.length() >= 3;
                }
            }
            for (List<String> co : companies) {
                for (String v : co) {
                    used |= v.toLowerCase(Locale.ROOT).contains(wl);
                }
            }
            if (!used && !unused.contains(w)) {
                unused.add(w);
            }
        }
        if (unused.size() == 1) {
            without.get(0).add(0, unused.get(0));
            notes.add("words_added");
        }
    }

    private static final Pattern CONTEXT_AFTER = Pattern.compile("^\\s?(?:で|において|の際|の時|の後|のあと|時|的時候|的时候|中提到|上提到|裡提到|里提到|上說|上说|後|后)");

    /** an order, product or document code the user typed (ACMEXY, INV-2026-118, PO-7731): 4 to 30 capitals, digits, - */
    private static final Pattern CODE = Pattern.compile("(?<![A-Za-z0-9-])([A-Z][A-Z0-9-]{3,29}|[0-9]{2,}[A-Z][A-Z0-9-]{1,27})(?![A-Za-z0-9-])");
    private static final Set<String> NOT_CODES = Set.of("HTML", "JSON", "HTTP", "HTTPS", "TODO", "FYI", "ASAP", "NOTE", "INFO", "MAIL", "EMAIL", "SPAM",
        "URGENT", "IMPORTANT", "PDF", "XLSX", "DOCX", "PPTX", "WORD", "EXCEL", "UNREAD", "INBOX", "SENT", "JUNK", "TRASH", "FROM", "WITH", "ABOUT");

    /**
     * 1.2.0: a code the user typed that the AI left out of every field becomes a text concept of its own (an explicit
     * restriction the user wrote; the plain keyword search would use it too). At most two.
     */
    void codesKept(String sentence) {
        if (sentence == null) {
            return;
        }
        java.util.regex.Matcher m = CODE.matcher(sentence.length() > MAX_TEXT ? sentence.substring(0, MAX_TEXT) : sentence);
        int added = 0;
        while (m.find() && added < 2) {
            String code = m.group(1);
            String cl = code.toLowerCase(Locale.ROOT);
            if (NOT_CODES.contains(code) || code.chars().filter(Character::isLetter).count() < 2 && !code.matches(".*[0-9].*")) {
                continue;
            }
            boolean used = false;
            for (List<String> l : List.of(from, to, cc, people, excludeFrom, excludeTerms, keywords, words(subjectTerms), words(bodyTerms))) {
                for (String v : l) {
                    used |= v.toLowerCase(Locale.ROOT).contains(cl);
                }
            }
            for (List<String> co : companies) {
                for (String v : co) {
                    used |= v.toLowerCase(Locale.ROOT).contains(cl);
                }
            }
            if (!used && bodyTerms.size() < MAX_CONCEPTS) {
                bodyTerms.add(new ArrayList<>(List.of(code)));
                notes.add("terms_cleaned");
                added++;
            }
        }
        // a common business noun the user wrote (報價, 請求書, contract ...) that is in no field: its concept
        String low = sentence.toLowerCase(Locale.ROOT);
        for (int g = 0; g < SYNONYMS.length && bodyTerms.size() < MAX_CONCEPTS; g++) {
            String said = null;
            for (String w : SYNONYMS[g]) {
                if (w.codePointCount(0, w.length()) >= 2 && Signatures.has(low, w.toLowerCase(Locale.ROOT)) && (said == null || w.length() > said.length())) {
                    said = w;
                }
            }
            if (said == null) {
                continue;
            }
            int at = low.indexOf(said.toLowerCase(Locale.ROOT));
            String after = at < 0 ? "" : low.substring(at + said.length(), Math.min(low.length(), at + said.length() + 6));
            if (CONTEXT_AFTER.matcher(after).find()) {
                continue;   // 会議で決まったアジェンダ: the meeting is context, not the mail's subject
            }
            boolean used = false;
            for (List<String> c : concat(subjectTerms, bodyTerms)) {
                for (String w : c) {
                    used |= group(w) == g || w.equalsIgnoreCase(said) || w.toLowerCase(Locale.ROOT).contains(said.toLowerCase(Locale.ROOT));
                }
            }
            for (String v : excludeTerms) {
                used |= group(v) == g || v.contains(said);
            }
            if (!used) {
                bodyTerms.add(new ArrayList<>(List.of(said)));
                notes.add("terms_cleaned");
            }
        }
    }

    /**
     * 1.2.0: a company whose names and domains are found nowhere (not in the user's mail headers, contacts or the GAL)
     * is searched as a text concept of all its names, with a hint; false when the index is out of range.
     */
    boolean companyToText(int index) {
        if (index < 0 || index >= companies.size()) {
            return false;
        }
        List<String> co = companies.get(index);
        List<String> words = new ArrayList<>();
        for (String v : co) {
            if (!isDomain(v) && words.size() < MAX_WORDS) {
                words.add(v);
            }
        }
        if (words.isEmpty() || bodyTerms.size() >= MAX_CONCEPTS && !bodyTerms.contains(words)) {
            return false;   // 1.2.1: no room for a text concept: the company stays a company (never left out)
        }
        companies.remove(index);
        if (!bodyTerms.contains(words)) {
            bodyTerms.add(words);
        }
        hint("company_unknown", "body_terms", co.get(0));
        return true;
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
                List<String> ps = NameMatch.parts(p);
                if (isRole(p) || out.contains(p)) {
                    continue;
                }
                if (ps.size() > 1 && SPLIT_NAME.matcher(p).matches()) {
                    for (String q : ps) {   // 1.2.1: 建宏ken as Zimbra's own search would find it: 建宏 and ken
                        if (!out.contains(q)) {
                            out.add(q);
                        }
                    }
                } else {
                    out.add(p);
                }
            }
        }
        for (List<String> co : companies) {
            if (!out.contains(co.get(0))) {
                out.add(co.get(0));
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
        for (int i = 0; i < companies.size(); i++) {
            out.add(new String[] { "companies", String.valueOf(i) });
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
            case "companies":
                if (index < 0 || index >= c.companies.size()) {
                    return null;
                }
                c.companies.remove(index);
                break;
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
            && subjectTerms.isEmpty() && bodyTerms.isEmpty() && companies.isEmpty()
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
            .put("companies", conceptsJson(companies))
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
            alts.addAll(eitherWayAlts(p, resolved));
            List<String> known = resolved == null ? null : resolved.get(p);
            if ((known == null || known.isEmpty()) && !isAddress(p) && !nameParts.containsKey(p)) {
                alts.add("content:" + quote(p));   // 1.2.0: no person record (a company or a product in people): also a topic
            }
            groups.add("(" + String.join(" OR ", alts) + ")");
        }
        if (peopleAny && groups.size() > 1) {
            content.add(List.of("(" + String.join(" OR ", groups) + ")"));
        } else {
            content.add(groups);
        }
        // 1.2.0: companies: each one in from / to / cc (names and domains) or in the text (names)
        List<String> cos = new ArrayList<>();
        for (int ci = 0; ci < companies.size(); ci++) {
            List<String> co = companies.get(ci);
            if (companiesApplied.contains(ci)) {
                continue;   // 1.2.1: the person's addresses at this company already are the company criterion
            }
            cos.add(companyClauseAt(ci));
        }
        content.add(cos);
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
    private List<String> eitherWay(List<String> values, Map<String, List<String>> resolved) {
        Set<String> alts = new LinkedHashSet<>();
        for (String p : values) {
            alts.addAll(eitherWayAlts(p, resolved));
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

    /**
     * 1.2.1: the search terms of one person in one field: the name and its addresses; only the addresses for a name in
     * personCompany, together with that company; every part of a name in nameParts when no address is known for it (from:"a" from:"b", never content:)
     */
    /** a company as a search clause: its names and domains in from / to / cc, its names in the text */
    /** 1.2.2: the company at this index: its mail domains in the headers only when it is in companyHeaders, else companyClause */
    String companyClauseAt(int i) {
        List<String> co = companies.get(i);
        if (companyHeaders.contains(i)) {
            Set<String> alts = new LinkedHashSet<>();
            for (String v : co) {
                if (isDomain(v)) {
                    for (String f : new String[] { "from", "to", "cc" }) {
                        alts.add(f + ":" + quote(v));
                    }
                }
            }
            if (!alts.isEmpty()) {
                return "(" + String.join(" OR ", alts) + ")";
            }
        }
        return companyClause(co);
    }

    /** 1.2.2: the company has a mail domain (only verified domains stay after the server's check) */
    boolean hasDomain(int i) {
        return i >= 0 && i < companies.size() && companies.get(i).stream().anyMatch(SearchCriteria::isDomain);
    }

    static String companyClause(List<String> co) {
        Set<String> alts = new LinkedHashSet<>();
        for (String v : co) {
            for (String f : new String[] { "from", "to", "cc" }) {
                alts.add(f + ":" + quote(v));
            }
        }
        for (String v : co) {
            if (!isDomain(v)) {
                alts.add("content:" + quote(v));
            }
        }
        return "(" + String.join(" OR ", alts) + ")";
    }

    /** 1.2.1: personAlts in every direction, value by value (from:"x" OR to:"x" OR cc:"x", then each address the same way) */
    private List<String> eitherWayAlts(String v, Map<String, List<String>> resolved) {
        List<String> parts = nameParts.get(v);
        List<String> out = new ArrayList<>();
        List<String> addrs = foundAddresses(v, resolved);
        if (addrs.isEmpty() && parts != null && !parts.isEmpty()) {
            for (String f : new String[] { "from", "to", "cc" }) {
                out.addAll(personAlts(f, v, resolved));
            }
            return out;
        }
        Integer ci = personCompany.get(v);
        String clause = addrs.isEmpty() || ci == null || ci >= companies.size() ? null : companyClauseAt(ci);
        List<String> vals = new ArrayList<>();
        if (clause == null) {
            vals.add(v);
        }
        for (String a : addrs) {
            if (!vals.contains(a)) {
                vals.add(a);
            }
        }
        for (String x : vals) {
            for (String f : new String[] { "from", "to", "cc" }) {
                out.add(f + ":" + personQuote(x));
            }
        }
        if (clause != null) {
            out.add("((from:" + personQuote(v) + " OR to:" + personQuote(v) + " OR cc:" + personQuote(v) + ") " + clause + ")");
        }
        return out;
    }

    private static List<String> foundAddresses(String v, Map<String, List<String>> resolved) {
        List<String> found = resolved == null ? null : resolved.get(v);
        List<String> addrs = new ArrayList<>();
        for (String a : found == null ? Collections.<String>emptyList() : found) {
            if (ADDRESS.matcher(a).matches() && !addrs.contains(a)) {
                addrs.add(a);
            }
        }
        return addrs;
    }

    List<String> personAlts(String field, String v, Map<String, List<String>> resolved) {
        List<String> out = new ArrayList<>();
        List<String> addrs = foundAddresses(v, resolved);
        List<String> parts = nameParts.get(v);
        if (addrs.isEmpty() && parts != null && !parts.isEmpty()) {
            List<String> and = new ArrayList<>();
            for (String p : parts) {
                and.add(field + ":" + personQuote(p));
            }
            out.add(and.size() == 1 ? and.get(0) : "(" + String.join(" ", and) + ")");
            return out;
        }
        Integer ci = personCompany.get(v);
        String clause = addrs.isEmpty() || ci == null || ci >= companies.size() ? null : companyClauseAt(ci);
        if (clause == null) {
            out.add(field + ":" + personQuote(v));
        }
        for (String a : addrs) {
            out.add(field + ":" + quote(a));
        }
        if (clause != null) {
            out.add("(" + field + ":" + personQuote(v) + " " + clause + ")");   // the name, at that company
        }
        return out;
    }

    private List<String> orGroup(String field, List<String> values, Map<String, List<String>> resolved) {
        Set<String> alts = new LinkedHashSet<>();
        for (String v : values) {
            alts.addAll(personAlts(field, v, resolved));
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
        StringBuilder days = new StringBuilder();
        for (int i = 13; i >= 0; i--) {   // 1.2.0: the last 14 days with their weekdays (the model miscounted weekdays)
            LocalDate d = today.minusDays(i);
            days.append(d).append(' ').append(d.getDayOfWeek().getDisplayName(java.time.format.TextStyle.SHORT, Locale.ENGLISH)).append(i == 0 ? "" : ", ");
        }
        LocalDate q = today.withDayOfMonth(1).withMonth(((today.getMonthValue() - 1) / 3) * 3 + 1);
        return "today = " + today + " (" + today.getDayOfWeek().getDisplayName(java.time.format.TextStyle.FULL, Locale.ENGLISH) + ")\n"
            + "the last 14 days: " + days + "\n"
            + "yesterday = " + today.minusDays(1) + "\n"
            + "this week = " + monday + " to " + monday.plusDays(6) + " (weeks start on Monday)\n"
            + "last week = " + monday.minusDays(7) + " to " + monday.minusDays(1) + "\n"
            + "this month = " + firstOfMonth + " to " + firstOfMonth.plusMonths(1).minusDays(1) + "\n"
            + "last month = " + lastMonthStart + " to " + firstOfMonth.minusDays(1) + "\n"
            + "this year = " + today.withDayOfYear(1) + " to " + today.withDayOfYear(1).plusYears(1).minusDays(1) + "\n"
            + "last year = " + today.withDayOfYear(1).minusYears(1) + " to " + today.withDayOfYear(1).minusDays(1) + "\n"
            + "the week before last = " + monday.minusDays(14) + " to " + monday.minusDays(8) + "\n"
            + "last quarter = " + q.minusMonths(3) + " to " + q.minusDays(1) + "\n"
            + "the beginning of a month = days 1 to 10; the end of a month = day 21 to its last day; the end of a year = December";
    }
}
