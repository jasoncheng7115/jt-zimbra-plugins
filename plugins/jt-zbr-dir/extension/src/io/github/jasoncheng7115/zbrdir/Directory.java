package io.github.jasoncheng7115.zbrdir;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import org.json.JSONArray;
import org.json.JSONObject;

import com.zimbra.cs.account.Account;
import com.zimbra.cs.account.Cos;
import com.zimbra.cs.account.DistributionList;
import com.zimbra.cs.account.Domain;
import com.zimbra.cs.account.Provisioning;

/**
 * Builds the published directory from Zimbra (SPEC 3.1 source one, 3.2): accounts and, when enabled, distribution
 * lists of the published domains, with the exclusions, the field policy and the normalisation applied. Fields the
 * administrator did not tick never leave this class.
 */
final class Directory {

    /** Largest serialized AD person entry (characters). */
    static final int MAX_AD_ENTRY_CHARS = 8192;

    static final int MAX_VALUE = 256;
    /** Dot-atom local part (no leading, trailing or double dot), so every address passes the gateway's parser too.
     *  A plain loop, not a regex (see Settings.domain): linear, no recursion. */
    static boolean localPart(String s) {
        if (s == null || s.isEmpty() || s.charAt(0) == '.' || s.charAt(s.length() - 1) == '.') {
            return false;
        }
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '.') {
                if (s.charAt(i - 1) == '.') {
                    return false; // ".." (i > 0: a leading dot was refused above)
                }
            } else if (!((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '_' || c == '%' || c == '+' || c == '-')) {
                return false;
            }
        }
        return true;
    }

    static boolean validMail(String m) {
        return m != null && m.length() <= MAX_VALUE && m.indexOf('@') > 0 && m.indexOf('@') <= 64 && m.indexOf('@') == m.lastIndexOf('@')
            && localPart(m.substring(0, m.indexOf('@'))) && Settings.domain(m.substring(m.indexOf('@') + 1));
    }
    static final Pattern UID = Pattern.compile("^[a-z0-9._+\\-]{1,64}$");

    /** Zimbra attribute behind each published field. */
    static final Map<String, String> SOURCE = new HashMap<>();
    static {
        SOURCE.put("cn", "cn");
        SOURCE.put("sn", "sn");
        SOURCE.put("givenName", "givenName");
        SOURCE.put("displayName", "displayName");
        SOURCE.put("telephoneNumber", "telephoneNumber");
        SOURCE.put("mobile", "mobile");
        SOURCE.put("title", "title");
        SOURCE.put("department", "ou");
        SOURCE.put("company", "company");
        SOURCE.put("physicalDeliveryOfficeName", "physicalDeliveryOfficeName");
    }

    /** Excluded reason of a hidden account that becomes a sign-in only account (counted, shown to the admin). */
    static final String HIDDEN_SIGNIN = "hidden_signin";
    /** Excluded reason of a hidden account (or group) that may not sign in (setting off, or a group). */
    static final String HIDDEN = "hidden_in_gal";

    /**
     * Why an account of a read domain is left out, or null when it may be published and own passwords. The checks run in
     * this order, so an account that is hidden AND closed (or excluded, or a system account) counts under that other
     * reason and never signs in; only a hidden account that passes every other check is "hidden_signin" (allowed) or
     * "hidden_in_gal" (setting off). Pure: the unit test calls it directly.
     */
    static String accountReason(boolean hidden, boolean active, boolean system, boolean excludedByName, boolean excludedCos,
        boolean allowHidden) {
        if (!active) {
            return "not_active";
        }
        if (system) {
            return "system";
        }
        if (excludedByName) {
            return "excluded_account";
        }
        if (excludedCos) {
            return "excluded_cos";
        }
        if (hidden) {
            return allowHidden ? HIDDEN_SIGNIN : HIDDEN;
        }
        return null;
    }

    /** A sign-in only entry (PROTOCOL 3.2.1): exactly id, domain and the primary address, nothing else. */
    static JSONObject signinEntry(String pid, String domain, String mail) {
        try {
            return new JSONObject().put("id", pid).put("domain", domain).put("mail", mail);
        } catch (org.json.JSONException e) {
            throw new IllegalStateException(e); // (string values: cannot happen)
        }
    }

    /** A built directory plus what was left out and why (shown to the administrator, logged). */
    static final class Result {
        final List<JSONObject> entries = new ArrayList<>();
        /** Sign-in only accounts (hidden in the GAL, setting password.allow_hidden): pushed in the snapshot's own "signin"
         *  list, never published, never counted by the safety valve. At most one per account. */
        final List<JSONObject> signin = new ArrayList<>();
        final Map<String, String> entryByAccountId = new HashMap<>(); // zimbraId -> published or sign-in only id
        final Map<String, Integer> excluded = new HashMap<>();        // reason -> count
        final List<String> rejected = new ArrayList<>();               // "address: reason", capped
        final List<String[]> lookalikes = new ArrayList<>();           // pairs of addresses with near-identical names
        /** Published id -> where the entry came from ("gal", "group", "ad:<exporter>", "merged:<exporter>"): only for the
         *  admin console's directory browser (null otherwise, so the push path keeps no extra map). One value per entry. */
        final Map<String, String> origin;

        Result(boolean trackOrigin) {
            origin = trackOrigin ? new HashMap<>() : null;
        }

        void from(String id, String where) {
            if (origin != null && where == null) {
                origin.remove(id);
            } else if (origin != null) {
                origin.put(id, where);
            }
        }

        void exclude(String reason) {
            excluded.merge(reason, 1, Integer::sum);
        }

        /** Adds a sign-in only account (once per account): it may own passwords, it is never published. */
        boolean addSignin(String accountId, String pid, String domain, String mail) {
            if (entryByAccountId.containsKey(accountId)) {
                return false;
            }
            signin.add(signinEntry(pid, domain, mail));
            entryByAccountId.put(accountId, pid);
            exclude(HIDDEN_SIGNIN);
            return true;
        }

        /**
         * Drops sign-in only accounts whose address (or id) is also a published entry's (never expected: Zimbra keeps
         * addresses unique, but the gateway would refuse the whole snapshot). Called once, after everything is built.
         */
        void dropSigninCollisions() {
            if (signin.isEmpty()) {
                return;
            }
            Set<String> mails = new HashSet<>();
            Set<String> ids = new HashSet<>();
            for (JSONObject e : entries) {
                mails.add(e.optString("mail"));
                ids.add(e.optString("id"));
            }
            Set<String> seen = new HashSet<>();
            for (java.util.Iterator<JSONObject> it = signin.iterator(); it.hasNext();) {
                JSONObject s = it.next();
                String m = s.optString("mail");
                if (mails.contains(m) || ids.contains(s.optString("id")) || !seen.add(m)) {
                    it.remove();
                    entryByAccountId.values().remove(s.optString("id"));
                    excluded.merge(HIDDEN_SIGNIN, -1, Integer::sum);
                    excluded.remove(HIDDEN_SIGNIN, 0);
                    reject(m, "collision");
                }
            }
        }

        void reject(String what, String reason) {
            exclude("rejected_" + reason);
            if (rejected.size() < 200) {
                rejected.add(Util.logSafe(what) + ": " + reason);
            }
        }
    }

    private Directory() {
    }

    /** Values of a Zimbra attribute after cleaning; empty values dropped, at most 8. */
    private static List<String> values(com.zimbra.cs.account.Entry e, String attr) {
        List<String> out = new ArrayList<>();
        for (String v : e.getMultiAttr(attr)) {
            String c = Util.clean(v, MAX_VALUE);
            if (!c.isEmpty() && out.size() < 8 && !out.contains(c)) {
                out.add(c);
            }
        }
        return out;
    }

    /**
     * The name fields of a person entry (SPEC 3.2). Outlook and Thunderbird show cn as the name, so cn is the display
     * name whenever there is one: a source cn is often "Given Surname" (AD, Samba, Zimbra accounts created that way) or
     * out of date, while displayName is the name as the organisation writes it. Without a displayName the source cn
     * stays; without either, the fallback (the address part before "@"). displayName is then cn when it is missing.
     * The values in attrs were cleaned already; only the entry's own values are used (nothing else is read).
     */
    static void names(JSONObject attrs, String fallback) throws org.json.JSONException {
        names(attrs, fallback, false);
    }

    /**
     * As names(attrs, fallback); with cjkOrder (SPEC 3.2, setting cjk_name_order, on by default) a person whose sn and givenName
     * are both CJK is published as surname + given name without a space (cn and displayName, see cjkName), before the
     * look-alike check, sorting, the tree and the browser see the entry. The DN does not depend on names.
     */
    static void names(JSONObject attrs, String fallback, boolean cjkOrder) throws org.json.JSONException {
        JSONArray dn = attrs.optJSONArray("displayName");
        String first = dn == null || dn.length() == 0 ? "" : dn.optString(0, "");
        if (cjkOrder) {
            JSONArray sn = attrs.optJSONArray("sn");
            JSONArray gn = attrs.optJSONArray("givenName");
            String c = cjkName(sn == null || sn.length() == 0 ? "" : sn.optString(0, ""),
                gn == null || gn.length() == 0 ? "" : gn.optString(0, ""), first);
            if (c != null && !c.equals(first)) {
                JSONArray nd = new JSONArray().put(c);
                for (int i = 1; dn != null && i < dn.length(); i++) { // further values (rare) stay after it
                    String v = dn.optString(i, "");
                    if (!v.isEmpty() && !v.equals(c)) {
                        nd.put(v);
                    }
                }
                attrs.put("displayName", nd);
                first = c;
            }
        }
        if (!first.isEmpty()) {
            attrs.put("cn", new JSONArray().put(first));
        } else if (attrs.optJSONArray("cn") == null || attrs.getJSONArray("cn").length() == 0) {
            attrs.put("cn", new JSONArray().put(fallback));
        }
        if (first.isEmpty()) {
            attrs.put("displayName", attrs.getJSONArray("cn"));
        }
    }

    /** Largest name part looked at by cjkName (characters); longer parts are left as they are. */
    static final int MAX_NAME_PART = MAX_VALUE;

    /** Han (with the compatibility and extension blocks), Hiragana, Katakana (with half-width forms) and Hangul letters,
     *  plus the marks Japanese names use inside kana (prolonged sound mark, voiced sound marks, iteration marks). */
    static boolean cjkLetter(int cp) {
        if (cp == 0x30FC || cp == 0xFF70 || cp == 0xFF9E || cp == 0xFF9F || (cp >= 0x3099 && cp <= 0x309E) || cp == 0x30FD
            || cp == 0x30FE || cp == 0x3005 || cp == 0x3006 || cp == 0x303B) {
            return true; // ー ｰ, voiced marks (also half-width ﾞ ﾟ), kana iteration marks, 々 〆 〻 (COMMON or INHERITED)
        }
        Character.UnicodeScript sc;
        try {
            sc = Character.UnicodeScript.of(cp);
        } catch (IllegalArgumentException e) {
            return false;
        }
        return sc == Character.UnicodeScript.HAN || sc == Character.UnicodeScript.HIRAGANA || sc == Character.UnicodeScript.KATAKANA
            || sc == Character.UnicodeScript.HANGUL;
    }

    /** Middle dots allowed inside a Japanese name (・ U+30FB, · U+00B7, half-width ･ U+FF65), never first or last. */
    static boolean nameDot(int cp) {
        return cp == 0x30FB || cp == 0x00B7 || cp == 0xFF65;
    }

    /** White space for name matching: Unicode white space and the ideographic space U+3000 (also no-break spaces). */
    static boolean nameSpace(int cp) {
        return Character.isWhitespace(cp) || Character.isSpaceChar(cp) || cp == 0x3000;
    }

    /** s trimmed, every run of white space (U+3000 included) one ASCII space. A plain code point loop. */
    static String collapse(String s) {
        StringBuilder sb = new StringBuilder(s.length());
        boolean space = false;
        for (int i = 0; i < s.length();) {
            int cp = s.codePointAt(i);
            i += Character.charCount(cp);
            if (nameSpace(cp)) {
                space = sb.length() > 0;
            } else {
                if (space) {
                    sb.append(' ');
                    space = false;
                }
                sb.appendCodePoint(cp);
            }
        }
        return sb.toString();
    }

    /**
     * The name part without white space when every other character is a CJK letter (middle dots allowed inside, not
     * first or last, at least one letter), else null. A plain code point loop: linear, no regex.
     */
    static String cjkPart(String s) {
        if (s == null || s.isEmpty() || s.length() > MAX_NAME_PART) {
            return null;
        }
        StringBuilder sb = new StringBuilder(s.length());
        boolean letter = false;
        int last = -1;
        for (int i = 0; i < s.length();) {
            int cp = s.codePointAt(i);
            i += Character.charCount(cp);
            if (nameSpace(cp)) {
                continue;
            }
            if (cjkLetter(cp)) {
                letter = true;
            } else if (!nameDot(cp) || sb.length() == 0) {
                return null; // another script, a digit or a sign, or a leading dot
            }
            last = cp;
            sb.appendCodePoint(cp);
        }
        return letter && !nameDot(last) ? sb.toString() : null;
    }

    /**
     * CJK name order (SPEC 3.2, setting cjk_name_order): when sn and givenName are both CJK, the name is surname +
     * given name without a space ("鄭" + "大王" = "鄭大王"). Returned only when displayName is empty or is just the two
     * parts written another way ("given sn", "given+sn", "sn given" or the result itself, compared after trimming and
     * collapsing white space, U+3000 included); a displayName with anything else (a department, an English name) is
     * the organisation's own choice and stays (null). Null as well for Latin, mixed or single parts.
     */
    static String cjkName(String sn, String given, String displayName) {
        String s = cjkPart(sn);
        String g = s == null ? null : cjkPart(given);
        if (g == null) {
            return null;
        }
        String canon = s + g;
        String d = displayName == null ? "" : collapse(displayName);
        if (d.isEmpty()) {
            return canon;
        }
        String cs = collapse(sn);
        String cg = collapse(given);
        if (d.equals(canon) || d.equals(cg + " " + cs) || d.equals(cg + cs) || d.equals(cs + " " + cg) || d.equals(cs + cg)
            || d.equals(g + " " + s) || d.equals(g + s) || d.equals(s + " " + g)) {
            return canon;
        }
        return null;
    }

    static Result build(Settings st, Keys keys) throws Exception {
        return build(st, keys, false);
    }

    /** As build(st, keys); with trackOrigin the result also says where each entry came from (Result.origin). */
    static Result build(Settings st, Keys keys, boolean trackOrigin) throws Exception {
        Provisioning prov = Provisioning.getInstance();
        Result r = new Result(trackOrigin);
        Set<String> okMailDomains = new HashSet<>(st.domains());
        okMailDomains.addAll(st.extraMailDomains());
        Set<String> exCos = st.excludeCos();
        Set<String> exAcct = st.excludeAccounts();
        List<String> fields = new ArrayList<>();
        fields.add("cn");
        fields.add("sn");
        fields.add("givenName");
        fields.add("displayName");
        fields.addAll(st.fields());
        Map<String, String> nameKeyToMail = new HashMap<>();
        Map<String, String> eligible = new HashMap<>(); // mail -> zimbraId of accounts that may own a password
        Set<String> excludedMail = new HashSet<>();      // accounts left out by the SPEC 3.2 rules: AD may not add them back
        Map<String, JSONObject> galByMail = new HashMap<>();
        boolean gal = st.useGal();
        boolean allowHidden = st.allowHidden();
        // Hidden accounts that pass every other check, where only an AD entry could publish them (AD source, or a
        // domain that is only an extra mail domain): their address (and aliases) -> {zimbraId, primary address, domain}.
        // They become sign-in only when an export lists them, exactly as such an account would be published.
        Map<String, String[]> hiddenByMail = new HashMap<>();

        // Domains listed only as extra mail domains are read too, but never published from the GAL: their exclusions
        // (hidden, closed, excluded) must still stop an AD export from publishing those accounts.
        java.util.LinkedHashSet<String> readDomains = new java.util.LinkedHashSet<>(st.domains());
        readDomains.addAll(st.extraMailDomains());
        for (String dname : readDomains) {
            boolean pub = st.domains().contains(dname);
            Domain dom = prov.getDomainByName(dname);
            if (dom == null) {
                if (pub) {
                    r.exclude("domain_missing");
                }
                continue;
            }
            Set<String> galSync = new HashSet<>();
            for (String id : dom.getMultiAttr("zimbraGalAccountId")) {
                galSync.add(id);
            }
            List<?> accts = prov.getAllAccounts(dom);
            for (Object o : accts) {
                if (!(o instanceof Account)) {
                    continue;
                }
                Account a = (Account) o;
                String mail = a.getName().toLowerCase(Locale.ROOT);
                List<String> aliases = new ArrayList<>();
                for (String al : a.getMultiAttr("zimbraMailAlias")) {
                    aliases.add(al.toLowerCase(Locale.ROOT));
                }
                String deliv = a.getAttr("zimbraMailDeliveryAddress", "");
                if (deliv != null && !deliv.isEmpty()) {
                    aliases.add(deliv.toLowerCase(Locale.ROOT));
                }
                boolean hidden = a.getBooleanAttr("zimbraHideInGal", false);
                boolean active = Provisioning.ACCOUNT_STATUS_ACTIVE.equals(a.getAccountStatus(prov));
                boolean system = a.getBooleanAttr("zimbraIsSystemResource", false) || a.getBooleanAttr("zimbraIsSystemAccount", false)
                    || galSync.contains(a.getId());
                boolean byName = exAcct.contains(mail);
                for (String al : aliases) {
                    byName |= exAcct.contains(al);
                }
                boolean exCosHit = false;
                if (active && !system && !byName) { // (the COS is read only when it can still matter)
                    Cos cos = prov.getCOS(a);
                    exCosHit = cos != null && exCos.contains(cos.getId());
                }
                String why = accountReason(hidden, active, system, byName, exCosHit, allowHidden);
                if (why != null) {
                    // Left out (hidden ones too, sign-in only or not): no published entry, from the GAL or from AD.
                    excludedMail.add(mail);
                    excludedMail.addAll(aliases);
                }
                if (why != null && !HIDDEN_SIGNIN.equals(why)) {
                    r.exclude(why);
                    continue;
                }
                if (!validMail(mail)) {
                    r.reject(mail, "bad_mail");
                    continue;
                }
                if (!okMailDomains.contains(mail.substring(mail.indexOf('@') + 1))) {
                    r.reject(mail, "foreign_mail");
                    continue;
                }
                if (why != null) { // hidden, sign-in allowed: id, domain and address only (no names, no OU)
                    if (gal && pub) {
                        r.addSignin(a.getId(), keys.publicId("acct", a.getId()), dname, mail);
                    } else if (st.useAd()) {
                        String[] cand = new String[] { a.getId(), mail, dname };
                        hiddenByMail.put(mail, cand);
                        for (String al : aliases) {
                            hiddenByMail.putIfAbsent(al, cand);
                        }
                    } else {
                        r.exclude(HIDDEN); // a domain that is only an extra mail domain, GAL source: nothing publishes it
                    }
                    continue;
                }
                eligible.put(mail, a.getId());
                for (String al : aliases) {
                    eligible.putIfAbsent(al, a.getId()); // an AD entry may carry an alias as its address
                }
                if (!gal || !pub) {
                    continue; // the account may own a password; its entry comes from AD
                }
                JSONObject e = new JSONObject();
                String pid = keys.publicId("acct", a.getId());
                e.put("id", pid);
                e.put("type", "person");
                e.put("domain", dname);
                String uid = mail.substring(0, mail.indexOf('@'));
                if (UID.matcher(uid).matches()) {
                    e.put("uid", uid);
                }
                e.put("mail", mail);
                JSONObject attrs = new JSONObject();
                for (String f : fields) {
                    List<String> v = values(a, SOURCE.get(f));
                    if (!v.isEmpty()) {
                        attrs.put(f, new JSONArray(v));
                    }
                }
                names(attrs, uid, st.cjkNameOrder());
                e.put("attrs", attrs);
                JSONArray path = treePath(st, a);
                if (path.length() > 0) {
                    e.put("path", path);
                }
                galByMail.put(mail, e);
                r.entries.add(e);
                r.from(pid, "gal");
                r.entryByAccountId.put(a.getId(), pid);
            }
            // AD publishes people: never the address of a group (static or dynamic, hidden or not, aliases included)
            // or of a calendar resource.
            for (Object o : prov.getAllGroups(dom)) { // static and dynamic groups
                if (o instanceof com.zimbra.cs.account.Group) {
                    com.zimbra.cs.account.Group dl = (com.zimbra.cs.account.Group) o;
                    excludedMail.add(dl.getName().toLowerCase(Locale.ROOT));
                    for (String al : dl.getMultiAttr("zimbraMailAlias")) {
                        excludedMail.add(al.toLowerCase(Locale.ROOT));
                    }
                }
            }
            for (Object o : prov.getAllCalendarResources(dom)) {
                if (o instanceof com.zimbra.cs.account.CalendarResource) {
                    com.zimbra.cs.account.CalendarResource cr = (com.zimbra.cs.account.CalendarResource) o;
                    excludedMail.add(cr.getName().toLowerCase(Locale.ROOT));
                    for (String al : cr.getMultiAttr("zimbraMailAlias")) {
                        excludedMail.add(al.toLowerCase(Locale.ROOT));
                    }
                }
            }
            if (st.publishGroups() && gal && pub) {
                for (Object o : prov.getAllDistributionLists(dom)) {
                    if (!(o instanceof DistributionList)) {
                        continue;
                    }
                    DistributionList dl = (DistributionList) o;
                    String mail = dl.getName().toLowerCase(Locale.ROOT);
                    if (dl.getBooleanAttr("zimbraHideInGal", false)) {
                        r.exclude("hidden_in_gal");
                        continue;
                    }
                    if (!validMail(mail) || !okMailDomains.contains(mail.substring(mail.indexOf('@') + 1))) {
                        r.reject(mail, "bad_mail");
                        continue;
                    }
                    JSONObject e = new JSONObject();
                    e.put("id", keys.publicId("dl", dl.getId()));
                    e.put("type", "group");
                    e.put("domain", dname);
                    e.put("mail", mail);
                    String name = Util.clean(dl.getAttr("displayName", ""), MAX_VALUE);
                    if (name.isEmpty()) {
                        name = mail.substring(0, mail.indexOf('@'));
                    }
                    e.put("attrs", new JSONObject().put("cn", new JSONArray().put(name)).put("displayName", new JSONArray().put(name)));
                    r.entries.add(e);
                    r.from(e.getString("id"), "group");
                }
            }
        }
        if (st.useAd()) {
            mergeAd(st, keys, r, fields, okMailDomains, exAcct, eligible, galByMail, excludedMail, hiddenByMail);
        }
        r.dropSigninCollisions();
        for (JSONObject e : r.entries) {
            JSONArray dn = e.getJSONObject("attrs").optJSONArray("displayName");
            if (dn != null && dn.length() > 0) {
                lookalike(r, nameKeyToMail, dn.getString(0), e.getString("mail"));
            }
        }
        return r;
    }

    /**
     * Adds the people of the AD exports (SPEC 3.1: AD is the primary source for people; the GAL adds what AD does not
     * have). An AD person replaces the GAL entry with the same address; a Zimbra account with that address can own
     * address-book passwords through the AD entry.
     */
    private static void mergeAd(Settings st, Keys keys, Result r, List<String> fields, Set<String> okMailDomains, Set<String> exAcct,
        Map<String, String> eligible, Map<String, JSONObject> galByMail, Set<String> excludedMail, Map<String, String[]> hiddenByMail)
        throws Exception {
        Set<String> published = new HashSet<>(st.domains());
        Set<String> replaced = new HashSet<>();
        List<JSONObject> add = new ArrayList<>();
        Set<String> seenMail = new HashSet<>();
        Set<String> seenIds = new HashSet<>();
        Set<String> groupMails = new HashSet<>();
        for (JSONObject g : r.entries) {
            seenIds.add(g.optString("id"));
            if ("group".equals(g.optString("type"))) {
                groupMails.add(g.optString("mail"));
            }
        }
        for (JSONObject d : ImportHandler.adData()) {
            Map<String, JSONObject> ous = new HashMap<>();
            JSONArray oa = d.optJSONArray("ous");
            for (int i = 0; oa != null && i < oa.length(); i++) {
                ous.put(oa.getJSONObject(i).getString("id"), oa.getJSONObject(i));
            }
            JSONArray pa = d.optJSONArray("people");
            for (int i = 0; pa != null && i < pa.length(); i++) {
                JSONObject p = pa.getJSONObject(i);
                String mail = p.getString("mail");
                String dom = mail.substring(mail.indexOf('@') + 1);
                String[] hid = exAcct.contains(mail) ? null : hiddenByMail.get(mail);
                if (hid != null && validMail(mail) && okMailDomains.contains(dom)
                    && (published.contains(dom) || st.extraMailDomains().contains(dom))) {
                    // A hidden account the export lists: it would be published if it were not hidden, so it signs in
                    // (with its own primary address; nothing from the export is used).
                    if (!r.addSignin(hid[0], keys.publicId("acct", hid[0]), hid[2], hid[1])) {
                        r.exclude("excluded_account"); // (a second export entry for the same account)
                    }
                    continue;
                }
                if (exAcct.contains(mail) || excludedMail.contains(mail)) {
                    r.exclude("excluded_account");
                    continue;
                }
                if (!validMail(mail)) {
                    r.reject(mail, "bad_mail");
                    continue;
                }
                if (!okMailDomains.contains(dom)) {
                    r.reject(mail, "foreign_mail");
                    continue;
                }
                if (!published.contains(dom) && !st.extraMailDomains().contains(dom)) {
                    r.exclude("domain_not_published");
                    continue;
                }
                if (!seenMail.add(mail)) {
                    r.exclude("ad_duplicate");
                    continue;
                }
                JSONObject src = p.optJSONObject("attrs");
                JSONObject attrs = new JSONObject();
                for (String f : fields) {
                    JSONArray v = src == null ? null : src.optJSONArray(f);
                    if (v != null && v.length() > 0) {
                        // Cleaned again here: stored files may come from an older version with other rules.
                        JSONArray cv = new JSONArray();
                        for (int k = 0; k < v.length() && k < 8; k++) {
                            String x = Util.clean(v.optString(k), 256);
                            if (!x.isEmpty()) {
                                cv.put(x);
                            }
                        }
                        if (cv.length() > 0) {
                            attrs.put(f, cv);
                        }
                    }
                }
                String local = mail.substring(0, mail.indexOf('@'));
                names(attrs, local, st.cjkNameOrder());
                // Ids are kept apart per exporter: one exporter cannot push out another's people by reusing their GUIDs.
                String pid = keys.publicId("ad", d.optString("_exporter") + ":" + p.getString("id"));
                if (!seenIds.add(pid) || groupMails.contains(mail)) {
                    r.reject(mail, "collision"); // same id twice from one exporter, or the address of a published group
                    continue;
                }
                JSONObject e = new JSONObject();
                e.put("id", pid).put("type", "person").put("domain", dom).put("mail", mail).put("attrs", attrs);
                String acct = eligible.get(mail);
                if (acct != null && UID.matcher(local).matches()) {
                    e.put("uid", local);
                }
                JSONArray path = new JSONArray();
                if ("ad_ou".equals(st.treeSource())) {
                    List<String> names = new ArrayList<>();
                    String cur = p.getString("ou");
                    for (int depth = 0; cur != null && !cur.isEmpty() && depth < 16; depth++) {
                        JSONObject o = ous.get(cur);
                        if (o == null) {
                            break;
                        }
                        String on = Util.clean(o.optString("name"), 64); // cleaned again (older stored files)
                        if (on.isEmpty()) {
                            break;
                        }
                        names.add(0, on);
                        cur = o.optString("parent", "");
                    }
                    for (String n : names) {
                        path.put(n);
                    }
                } else if ("company_department".equals(st.treeSource()) && src != null) {
                    String c = src.optJSONArray("company") == null ? "" : Util.clean(src.getJSONArray("company").optString(0), 64);
                    String dpt = src.optJSONArray("department") == null ? "" : Util.clean(src.getJSONArray("department").optString(0), 64);
                    if (!c.isEmpty()) {
                        path.put(c);
                    }
                    if (!dpt.isEmpty()) {
                        path.put(dpt);
                    }
                }
                if (path.length() > 0) {
                    e.put("path", path);
                }
                // One person's entry stays small whatever the export sends (deep OU paths of long escaped names):
                // a hostile exporter cannot blow the snapshot up past mailboxd's memory or the gateway's limits.
                if (e.toString().length() > MAX_AD_ENTRY_CHARS) {
                    r.reject(mail, "too_large");
                    continue;
                }
                if (galByMail.containsKey(mail)) {
                    replaced.add(mail);
                    r.from(galByMail.get(mail).optString("id"), null); // that GAL entry leaves the result
                }
                r.from(pid, (galByMail.containsKey(mail) ? "merged:" : "ad:") + d.optString("_exporter"));
                if (acct != null) {
                    r.entryByAccountId.put(acct, pid);
                }
                add.add(e);
            }
        }
        if (!replaced.isEmpty()) {
            r.entries.removeIf(e -> replaced.contains(e.optString("mail")) && "person".equals(e.optString("type")));
        }
        r.entries.addAll(add);
    }

    private static JSONArray treePath(Settings st, Account a) {
        JSONArray p = new JSONArray();
        if ("company_department".equals(st.treeSource())) {
            String c = Util.clean(a.getAttr("company", ""), 64);
            String d = Util.clean(a.getAttr("ou", ""), 64);
            if (!c.isEmpty()) {
                p.put(c);
                if (!d.isEmpty()) {
                    p.put(d);
                }
            } else if (!d.isEmpty()) {
                p.put(d);
            }
        }
        return p;
    }

    /**
     * Comparison key for display names: NFKC, lower case, white space and punctuation removed. Two different addresses
     * with the same key look identical to a reader (SPEC 3.2: suspected impersonation).
     */
    static String nameKey(String s) {
        String n = java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
        StringBuilder sb = new StringBuilder();
        n.codePoints().filter(Character::isLetterOrDigit).forEach(sb::appendCodePoint);
        return sb.toString();
    }

    private static void lookalike(Result r, Map<String, String> seen, String displayName, String mail) {
        String k = nameKey(displayName);
        if (k.isEmpty()) {
            return;
        }
        String other = seen.putIfAbsent(k, mail);
        if (other != null && !other.equals(mail) && r.lookalikes.size() < 100) {
            r.lookalikes.add(new String[] { other, mail });
        }
    }
}
