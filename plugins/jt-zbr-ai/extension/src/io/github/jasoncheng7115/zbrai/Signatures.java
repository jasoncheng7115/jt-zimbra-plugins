/*
 * jt-zbr-ai - AI features for Zimbra
 * Copyright (C) 2026 Jason Cheng (jasoncheng7115)
 * SPDX-License-Identifier: AGPL-3.0-or-later
 */
package io.github.jasoncheng7115.zbrai;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import com.zimbra.cs.account.Account;
import com.zimbra.cs.account.Provisioning;
import com.zimbra.cs.account.Signature;

/**
 * 1.2.0: signature-aware search. A search word that is also in the user's own signature (a product list, the company
 * name) matches nearly every mail the user sent and every reply that quotes them; Zimbra's text search cannot skip
 * signatures. The user's signatures are read here (text and HTML, as text), cached per account for a short time
 * (rebuilt when they change), and used to (a) tell which search words are "weak" and (b) remove the signature lines
 * from a message's text before the server checks again that such a word is really in the mail.
 *
 * Bounded: at most MAX_SIGS signatures of MAX_SIG_CHARS characters, MAX_LINES lines, MAX_ACCOUNTS cached accounts.
 */
final class Signatures {

    private Signatures() {
    }

    static final int MAX_SIGS = 10, MAX_SIG_CHARS = 4000, MAX_LINES = 200, MAX_ACCOUNTS = 1000;
    /** all signatures of one account together (the cached entry), at most this many characters */
    static final int MAX_TOTAL_CHARS = 16_000;
    static final long TTL_MS = 5 * 60_000L;
    /** a signature line shorter than this (after normalising) is not removed from mail: too likely real text */
    static final int MIN_LINE = 4;

    /** the user's signature lines, normalised (see {@link #norm}), and the whole signatures as text (lower case) */
    static final class Sig {
        final Set<String> lines;
        final List<String> texts;
        final int hash;
        final long at;

        Sig(Set<String> lines, List<String> texts, int hash, long at) {
            this.lines = lines;
            this.texts = texts;
            this.hash = hash;
            this.at = at;
        }

        boolean isEmpty() {
            return lines.isEmpty();
        }
    }

    static final Sig NONE = new Sig(Collections.emptySet(), Collections.emptyList(), 0, 0);

    private static final Map<String, Sig> CACHE = Collections.synchronizedMap(new LinkedHashMap<String, Sig>(64, 0.75f, true) {
        private static final long serialVersionUID = 1L;

        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Sig> e) {
            return size() > MAX_ACCOUNTS;
        }
    });

    /** the raw signatures of an account: {mime type, content}, at most MAX_SIGS (nothing converted yet: cheap) */
    static List<String[]> rawContents(Account acct) {
        List<String[]> out = new ArrayList<>();
        try {
            for (Signature s : Provisioning.getInstance().getAllSignatures(acct)) {
                if (out.size() >= MAX_SIGS) {
                    break;
                }
                for (Signature.SignatureContent sc : s.getContents()) {
                    String c = sc.getContent();
                    if (c == null || c.isEmpty()) {
                        continue;
                    }
                    c = c.length() > MAX_SIG_CHARS * 4 ? c.substring(0, MAX_SIG_CHARS * 4) : c;
                    String mt = sc.getMimeType() == null ? "" : sc.getMimeType().toLowerCase(Locale.ROOT);
                    out.add(new String[] { mt, c });
                }
            }
        } catch (Exception e) {
            // no signatures readable: nothing is treated as weak
        }
        try {
            String legacy = acct.getAttr(Provisioning.A_zimbraPrefMailSignature);
            if (legacy != null && !legacy.isEmpty() && out.size() < MAX_SIGS) {
                out.add(new String[] { "text/plain", legacy.length() > MAX_SIG_CHARS ? legacy.substring(0, MAX_SIG_CHARS) : legacy });
            }
        } catch (RuntimeException e) {
            // ignored
        }
        return out;
    }

    /** the signatures of an account, from the cache when they did not change and the entry is younger than TTL_MS */
    static Sig of(Account acct) {
        List<String[]> raw = rawContents(acct);
        int hash = 1;
        for (String[] r : raw) {
            hash = 31 * hash + (r[0] + "\u0000" + r[1]).hashCode();   // the raw contents: an unchanged signature is not converted again
        }
        String key = acct.getId();
        long now = System.currentTimeMillis();
        Sig s = CACHE.get(key);
        if (s != null && s.hash == hash && now - s.at < TTL_MS) {
            return s;
        }
        List<String> texts = new ArrayList<>();
        for (String[] r : raw) {
            texts.add(r[0].contains("html") ? htmlText(r[1]) : r[1]);
        }
        s = build(texts, now, hash);
        CACHE.put(key, s);
        return s;
    }

    static Sig build(List<String> raw, long now) {
        return build(raw, now, raw.hashCode());
    }

    static Sig build(List<String> raw, long now, int hash) {
        Set<String> lines = new LinkedHashSet<>();
        List<String> texts = new ArrayList<>();
        int total = 0;
        for (String r : raw) {
            if (total >= MAX_TOTAL_CHARS) {
                break;
            }
            String t = r.length() > MAX_SIG_CHARS ? r.substring(0, MAX_SIG_CHARS) : r;
            if (total + t.length() > MAX_TOTAL_CHARS) {
                t = t.substring(0, MAX_TOTAL_CHARS - total);
            }
            total += t.length();
            texts.add(Normalizer.normalize(t, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT));
            for (String line : t.split("\\r?\\n")) {
                String n = norm(line);
                if (n.length() >= MIN_LINE && lines.size() < MAX_LINES && !n.equals("--")) {
                    lines.add(n);
                }
            }
        }
        return new Sig(Collections.unmodifiableSet(lines), Collections.unmodifiableList(texts), hash, now);
    }

    private static final Pattern QUOTE_PREFIX = Pattern.compile("^[\\s>|]+");
    private static final Pattern NO_TEXT = Pattern.compile("[\\s\\p{Z}\\p{Cf}]+");

    /** a line compared to signature lines: NFKC, lower case, the quote marks at its start (> |) and all spaces removed */
    static String norm(String line) {
        String t = Normalizer.normalize(line == null ? "" : line, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
        t = QUOTE_PREFIX.matcher(t).replaceFirst("");
        return NO_TEXT.matcher(t).replaceAll("");
    }

    /** the word (case-insensitive; a Latin word as a whole word) is in one of the signatures */
    static boolean contains(Sig s, String word) {
        if (s == null || s.isEmpty() || word == null || word.isEmpty()) {
            return false;
        }
        String w = Normalizer.normalize(word, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
        for (String t : s.texts) {
            if (has(t, w)) {
                return true;
            }
        }
        return false;
    }

    /** the text without the lines that are signature lines (also quoted: "> NXLog / Piler"), lower case, NFKC */
    static String strip(Sig s, String text) {
        String t = Normalizer.normalize(text == null ? "" : text, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
        if (s == null || s.isEmpty()) {
            return t;
        }
        StringBuilder out = new StringBuilder(t.length());
        for (String line : t.split("\\r?\\n")) {
            String n = norm(line);
            if (n.length() >= MIN_LINE && s.lines.contains(n)) {
                continue;
            }
            out.append(line).append('\n');
        }
        return out.toString();
    }

    /** text contains the word: CJK as a part of the text, a Latin word as a whole word (case already folded) */
    static boolean has(String text, String w) {
        if (w.isEmpty()) {
            return false;
        }
        boolean latin = w.chars().anyMatch(ch -> ch < 128 && Character.isLetterOrDigit(ch));
        int i = text.indexOf(w);
        while (i >= 0) {
            if (!latin) {
                return true;
            }
            boolean startOk = i == 0 || !Character.isLetterOrDigit(text.charAt(i - 1));
            int e = i + w.length();
            boolean endOk = e >= text.length() || !Character.isLetterOrDigit(text.charAt(e));
            if (startOk && endOk) {
                return true;
            }
            i = text.indexOf(w, i + 1);
        }
        return false;
    }

    /** HTML as plain text, one linear pass: tags removed (style, script and comments with their content), block tags as
     *  line breaks, named and numeric entities */
    static String htmlText(String h) {
        StringBuilder out = new StringBuilder(Math.min(h.length(), MAX_SIG_CHARS * 4));
        String hl = h.toLowerCase(Locale.ROOT);
        int i = 0, n = h.length();
        while (i < n) {
            char ch = h.charAt(i);
            if (ch == '<') {
                if (h.startsWith("<!--", i)) {
                    int e = h.indexOf("-->", i + 4);
                    i = e < 0 ? n : e + 3;
                    continue;
                }
                int e = h.indexOf('>', i);
                if (e < 0) {
                    break;
                }
                String tag = h.substring(i + 1, Math.min(e, i + 12)).toLowerCase(Locale.ROOT);
                if (tag.startsWith("style") || tag.startsWith("script")) {
                    String close = tag.startsWith("style") ? "</style" : "</script";
                    int c = hl.length() == h.length() ? hl.indexOf(close, e) : -1;
                    i = c < 0 ? n : Math.max(e + 1, h.indexOf('>', c) + 1);
                    if (i <= 0) {
                        i = n;
                    }
                    continue;
                }
                if (tag.startsWith("br") || tag.startsWith("p") || tag.startsWith("/p") || tag.startsWith("div") || tag.startsWith("/div")
                        || tag.startsWith("tr") || tag.startsWith("li") || tag.startsWith("/tr")) {
                    out.append('\n');
                }
                i = e + 1;
            } else if (ch == '&') {
                int e = -1;
                for (int k = i + 1; k < n && k <= i + 12; k++) {   // bounded: an entity is short (a row of & costs nothing)
                    if (h.charAt(k) == ';') {
                        e = k;
                        break;
                    }
                }
                String ent = e > i && e - i <= 10 ? h.substring(i + 1, e) : null;
                String dec = ent == null ? null : entity(ent);
                if (dec != null) {
                    out.append(dec);
                    i = e + 1;
                } else {
                    out.append(ch);
                    i++;
                }
            } else {
                out.append(ch);
                i++;
            }
        }
        return out.toString();
    }

    private static String entity(String e) {
        switch (e) {
            case "nbsp": return " ";
            case "amp": return "&";
            case "lt": return "<";
            case "gt": return ">";
            case "quot": return "\"";
            case "apos": return "'";
            default:
                break;
        }
        try {
            int cp = e.startsWith("#x") || e.startsWith("#X") ? Integer.parseInt(e.substring(2), 16) : e.startsWith("#") ? Integer.parseInt(e.substring(1)) : -1;
            return cp > 0 && cp <= 0x10FFFF && Character.isValidCodePoint(cp) && (cp < 0xD800 || cp > 0xDFFF) ? new String(Character.toChars(cp)) : null;
        } catch (NumberFormatException ex) {
            return null;
        }
    }
}
