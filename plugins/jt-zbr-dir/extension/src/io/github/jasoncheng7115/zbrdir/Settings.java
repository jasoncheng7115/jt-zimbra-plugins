package io.github.jasoncheng7115.zbrdir;

import java.net.URI;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Global settings, /opt/zimbra/conf/jt-zbr-dir/config.json (SPEC 8.1.1, 8.3). Only the admin console writes it, via
 * {@link #validate}; every value is checked and bounded. Nothing in here is secret.
 */
final class Settings {

    static final Path PATH = Util.DIR.resolve("config.json");
    /** Default LDAPS port of the gateway shown to users (0.1.1: was 636; an installed system keeps its stored port, the
     * installer writes 636 into a 0.1.0 config.json that has none). */
    static final int LDAPS_PORT = 50636;

    // Labels of 1 to 63 letters, digits or inner hyphens, at least two labels, at most 253 characters. A plain loop,
    // not a regex: Java's regex engine recurses once per repetition of a group (stack overflow on a long input), and
    // a loop is linear in the length with no backtracking at all.
    static boolean domain(String d) {
        if (d == null || d.isEmpty() || d.length() > 253) {
            return false;
        }
        int labels = 0;
        int start = 0; // index where the current label begins
        for (int i = 0; i <= d.length(); i++) {
            if (i == d.length() || d.charAt(i) == '.') {
                int len = i - start;
                if (len < 1 || len > 63 || d.charAt(start) == '-' || d.charAt(i - 1) == '-') {
                    return false; // empty label (leading, trailing or double dot), too long, or hyphen at an edge
                }
                labels++;
                start = i + 1;
            } else {
                char c = d.charAt(i);
                if (!((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '-')) {
                    return false;
                }
            }
        }
        return labels >= 2;
    }

    static final Pattern PIN = Pattern.compile("^[0-9a-f]{64}$");
    static final Pattern SERVER = Pattern.compile("^[a-z0-9.-]{1,253}$");
    static final Pattern ACCOUNT = Pattern.compile("^[a-z0-9._%+\\-]{1,64}@[a-z0-9.\\-]{1,190}$");
    static final Pattern COS_ID = Pattern.compile("^[0-9a-f-]{36}$");

    /** Optional fields; cn, sn, givenName, displayName and mail are always published. */
    static final List<String> OPTIONAL_FIELDS = Arrays.asList("telephoneNumber", "mobile", "title", "department",
        "company", "physicalDeliveryOfficeName");

    private static volatile JSONObject cached;
    private static volatile long cachedMtime = -1;

    private final JSONObject o;

    private Settings(JSONObject o) {
        this.o = o;
    }

    private static volatile long badAt;
    /** Since when config.json cannot be used (0 = fine); shown as a critical alert. */
    private static volatile long badSince;
    private static volatile long lastTry;
    /** Copy of the last config.json that validated: used at start when config.json itself cannot be used. */
    static final java.nio.file.Path GOOD = PATH.resolveSibling("config.json.good");

    static long badSince() {
        return badSince;
    }

    static Settings get() {
        long mt = -1;
        try {
            mt = java.nio.file.Files.getLastModifiedTime(PATH).toMillis();
        } catch (Exception e) {
            // missing file: defaults
        }
        long now = System.currentTimeMillis();
        if (cached == null || mt != cachedMtime && (badSince == 0 || now - lastTry >= 30_000L)) {
            // Defaults only when there is really no file. A file that cannot be read now, or that no longer
            // validates, keeps the last good settings (at start: the last good copy), is tried again every 30 s,
            // and shows a critical alert: never an empty gateway address that silently stops every push.
            lastTry = now;
            try {
                JSONObject j = Util.readJsonStrict(PATH);
                if (j == null && java.nio.file.Files.exists(GOOD)) {
                    throw new java.io.IOException("config.json is missing"); // it was there before: not a new install
                }
                if (j != null && !j.optBoolean(DL_MIGRATED, false)) {
                    j = upgrade(j);
                }
                JSONObject v = validate(j == null ? new JSONObject() : j);
                cached = v;
                cachedMtime = mt;
                badSince = 0;
                if (j != null) {
                    keepGood(v);
                }
            } catch (Exception e) {
                String used = "the previous settings stay in effect";
                if (cached == null) {
                    try {
                        JSONObject g = Util.readJsonStrict(GOOD);
                        migrateDownload(g); // (an older good copy: downloads off, like the upgrade of config.json)
                        cached = g == null ? defaults() : validate(g);
                        used = g == null ? "defaults are in use" : "the last good copy (config.json.good) is in use";
                    } catch (java.io.IOException | org.json.JSONException | RuntimeException x) {
                        cached = defaults();
                        used = "defaults are in use";
                    }
                }
                if (badSince == 0) {
                    badSince = now;
                }
                if (now - badAt > 3_600_000L) {
                    badAt = now;
                    com.zimbra.common.util.ZimbraLog.extensions.error("%s: config.json cannot be used (%s); %s",
                        JtZbrDirExtension.NAME, e.toString(), used);
                    Audit.local("settings_unreadable", "crit", "error", Util.logSafe(e.toString(), 200));
                }
            }
        }
        return new Settings(cached);
    }

    /**
     * Upgrade of a 0.1.x config.json (no DL_MIGRATED marker): downloads turned off once, the result saved with the next
     * revision and logged like an administrator's change (admin "upgrade"), so the logs and the Administration Console
     * show why downloads stopped. Under the lock the file is read again first: when another thread upgraded it in the
     * meantime, that result is used (no second save or event). A failed save keeps the migrated settings in memory
     * (downloads off) without the event; the file itself is upgraded when it is read again after it changes or after a
     * restart of mailboxd.
     */
    private static boolean upgrading; // (guarded by Settings.class) a read of the settings from inside upgrade()

    private static synchronized JSONObject upgrade(JSONObject read) throws Exception {
        JSONObject j = read;
        if (!upgrading) {
            JSONObject now = Util.readJsonStrict(PATH);   // (a race: another thread may have upgraded it already)
            if (now != null && now.optBoolean(DL_MIGRATED, false)) {
                return validate(now);
            }
            if (now != null) {
                j = now;
            }
        }
        boolean was = migrateDownload(j);
        JSONObject v = validate(j);
        if (upgrading) {
            return v; // re-entered (the audit event below read the settings): in memory only, no second save or event
        }
        v.put("rev", v.optLong("rev", 0) + 1);
        boolean saved = false;
        try {
            save(v);
            saved = true;
        } catch (java.io.IOException e) {
            com.zimbra.common.util.ZimbraLog.extensions.warn("%s: cannot save the upgraded settings: %s", JtZbrDirExtension.NAME,
                e.toString());
        }
        if (was && saved) { // (not saved: no event; see above)
            upgrading = true;
            try {
                logUpgrade(v);
            } finally {
                upgrading = false;
            }
        }
        return v;
    }

    private static void logUpgrade(JSONObject v) throws org.json.JSONException {
        com.zimbra.common.util.ZimbraLog.extensions.info(
            "%s: upgrade to 0.8.0: whole address book downloads turned off (the new default); turn them on in Settings if wanted",
            JtZbrDirExtension.NAME);
        Audit.local("admin_settings_saved", "notice", "admin", "upgrade", "ip", "", "key", "download", "before",
            "on", "after", "off (0.8.0 default)", "rev", String.valueOf(v.getLong("rev")));
    }

    private static volatile String goodHash = "";

    /** Keeps config.json.good equal to the last config.json that validated (written only when it changed). */
    private static void keepGood(JSONObject v) {
        try {
            byte[] b = v.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8);
            String h = Util.hex(Util.sha256(b));
            if (!h.equals(goodHash)) {
                Util.writeAtomic(GOOD, b);
                goodHash = h;
            }
        } catch (Exception e) {
            com.zimbra.common.util.ZimbraLog.extensions.warn("%s: cannot write config.json.good: %s", JtZbrDirExtension.NAME,
                e.toString());
        }
    }

    /**
     * Saves validated settings: the good copy first, then config.json. A failure of either fails the save, so the good
     * copy is never older than what the administrator saved (it is used at start when config.json cannot be).
     */
    static void save(JSONObject v) throws java.io.IOException {
        byte[] b = v.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8);
        Util.writeAtomic(GOOD, b);
        goodHash = Util.hex(Util.sha256(b));
        Util.writeJson(PATH, v);
    }

    /** Settings from already validated values (preview and connection test of unsaved values). */
    static Settings of(JSONObject validated) {
        return new Settings(validated);
    }

    static JSONObject defaults() {
        try {
            return validate(new JSONObject());
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    JSONObject json() throws org.json.JSONException {
        return new JSONObject(o.toString());
    }

    String gatewayUrl() {
        return o.optString("gateway_url", "");
    }

    String gatewayPin() {
        return o.optString("gateway_pin", "");
    }

    String pushServer() {
        return o.optString("push_server", "");
    }

    String baseDn() {
        return o.optString("base_dn");
    }

    List<String> domains() {
        return strings(o.optJSONArray("domains"));
    }

    List<String> extraMailDomains() {
        return strings(o.optJSONArray("extra_mail_domains"));
    }

    List<String> fields() {
        return strings(o.optJSONArray("fields"));
    }

    Set<String> excludeCos() {
        return new HashSet<>(strings(o.optJSONArray("exclude_cos")));
    }

    Set<String> excludeAccounts() {
        return new HashSet<>(strings(o.optJSONArray("exclude_accounts")));
    }

    boolean publishGroups() {
        return o.optBoolean("publish_groups", false);
    }

    /** CJK name order (SPEC 3.2): sn and givenName both CJK -> cn and displayName "surname given name", no space. */
    boolean cjkNameOrder() {
        return o.optBoolean("cjk_name_order", true);
    }

    /** Shortest search term the gateway takes: letters and digits (min_alnum), CJK characters (min_cjk). */
    int minAlnum() {
        JSONObject l = o.optJSONObject("limits");
        return l == null ? 2 : l.optInt("min_alnum", 2);
    }

    int minCjk() {
        JSONObject l = o.optJSONObject("limits");
        return l == null ? 1 : l.optInt("min_cjk", 1);
    }

    String treeSource() {
        return o.optString("tree_source", "none");
    }

    String sources() {
        return o.optString("sources", "gal");
    }

    boolean useGal() {
        return !"ad".equals(sources());
    }

    boolean useAd() {
        return !"gal".equals(sources());
    }

    List<String> importAllow() {
        return strings(o.optJSONArray("import_allow"));
    }

    int pushIntervalMin() {
        return o.optInt("push_interval_min", 15);
    }

    JSONObject password() {
        return o.optJSONObject("password");
    }

    /** Accounts hidden in the GAL may create LDAP address book passwords and sign in, as sign-in only accounts that no
     *  search returns (PROTOCOL 3.2.1). */
    boolean allowHidden() {
        JSONObject p = o.optJSONObject("password");
        return p == null || p.optBoolean("allow_hidden", true);
    }

    JSONObject safety() {
        return o.optJSONObject("safety");
    }

    private JSONObject download() {
        JSONObject d = o.optJSONObject("download");
        return d == null ? new JSONObject() : d;
    }

    /** Signed-in mail programs may download the whole address book they may see (PROTOCOL 3.1 allow_download). Off
     *  unless the administrator turned it on (0.8.0; 0.1.1 and 0.1.2 had it on by default). */
    boolean allowDownload() {
        return download().optBoolean("allow", false);
    }

    /**
     * Marker of the 0.8.0 settings: validate() writes it into every settings object. A config.json without it comes
     * from 0.1.x, where downloads were on by default (and written as on): migrateDownload turns them off once. An
     * administrator who turns them on again afterwards keeps them on (the saved file carries the marker).
     */
    static final String DL_MIGRATED = "download_off_080";

    /**
     * One-time upgrade step for a settings object read from disk: without the marker, downloads are turned off.
     * Returns true when downloads were on and are now off (worth an event), else false. Pure: the unit test calls it.
     */
    static boolean migrateDownload(JSONObject j) throws org.json.JSONException {
        if (j == null || j.optBoolean(DL_MIGRATED, false)) {
            return false;
        }
        JSONObject d = j.optJSONObject("download");
        boolean was = d != null && d.optBoolean("allow", false);
        if (d == null) {
            d = new JSONObject();
            j.put("download", d);
        }
        d.put("allow", false);
        j.put(DL_MIGRATED, true);
        return was;
    }

    int downloadPerAccount() {
        return download().optInt("per_account", 4);
    }

    int downloadPerNet() {
        return download().optInt("per_net", 100);
    }

    int downloadIntervalMin() {
        return download().optInt("interval_min", 5);
    }

    String ldapsHost() {
        return o.optString("ldaps_host", "");
    }

    int ldapsPort() {
        return o.optInt("ldaps_port", LDAPS_PORT);
    }

    /** Which certificate the gateway's LDAPS port uses (0.1.2): "zimbra" (Zimbra's own, pushed with its key) or
     *  "gateway" (its own key, 0.1.1). */
    String ldapsCert() {
        return o.optString("ldaps_cert", "gateway");
    }

    /** The paired gateway runs on this host (mode B): its address is 127.0.0.1 or ::1. */
    static boolean localGateway(String url) {
        try {
            String h = new URI(url).getHost();
            return h != null && ("127.0.0.1".equals(h) || "[::1]".equals(h) || "::1".equals(h));
        } catch (Exception e) {
            return false;
        }
    }

    boolean localGateway() {
        return localGateway(gatewayUrl());
    }

    /** Mail notices to the person (new password, new network, failed guesses, expiry): on by default. */
    boolean notifyUsers() {
        return o.optBoolean("notify_users", true);
    }

    /** The sender of notices (empty: postmaster of the recipient's domain). */
    List<String> notifyFrom() {
        return strings(o.optJSONArray("notify_from"));
    }

    List<String> alertRecipients() {
        return strings(o.optJSONArray("alert_recipients"));
    }

    long rev() {
        return o.optLong("rev", 0);
    }

    static List<String> strings(JSONArray a) {
        List<String> out = new ArrayList<>();
        if (a == null) {
            return out;
        }
        for (int i = 0; i < a.length(); i++) {
            out.add(a.optString(i));
        }
        return out;
    }

    private static int bounded(JSONObject in, String key, int def, int lo, int hi) {
        int v = in.optInt(key, def);
        if (v < lo || v > hi) {
            throw new IllegalArgumentException(key);
        }
        return v;
    }

    private static JSONArray domainList(JSONArray in, String key, int max) throws org.json.JSONException {
        JSONArray out = new JSONArray();
        Set<String> seen = new HashSet<>();
        if (in == null) {
            return out;
        }
        if (in.length() > max) {
            throw new IllegalArgumentException(key);
        }
        for (int i = 0; i < in.length(); i++) {
            String d = in.optString(i, "").trim().toLowerCase(Locale.ROOT);
            if (!domain(d)) {
                throw new IllegalArgumentException(key);
            }
            if (seen.add(d)) {
                out.put(d);
            }
        }
        return out;
    }

    /** Checks and normalises a settings object; throws IllegalArgumentException(field) on any bad value. */
    static JSONObject validate(JSONObject in) throws org.json.JSONException {
        JSONObject out = new JSONObject();
        String url = in.optString("gateway_url", "").trim();
        if (!url.isEmpty()) {
            URI u;
            try {
                u = new URI(url);
            } catch (Exception e) {
                throw new IllegalArgumentException("gateway_url");
            }
            if (!"https".equals(u.getScheme()) || u.getHost() == null || u.getRawQuery() != null || u.getRawFragment() != null
                || u.getUserInfo() != null || (u.getPath() != null && !u.getPath().isEmpty() && !"/".equals(u.getPath()))) {
                throw new IllegalArgumentException("gateway_url");
            }
            url = "https://" + u.getHost() + (u.getPort() > 0 ? ":" + u.getPort() : "");
        }
        out.put("gateway_url", url);
        String pin = in.optString("gateway_pin", "").trim().toLowerCase(Locale.ROOT).replace(":", "");
        if (!pin.isEmpty() && !PIN.matcher(pin).matches()) {
            throw new IllegalArgumentException("gateway_pin");
        }
        out.put("gateway_pin", pin);
        String ps = in.optString("push_server", "").trim().toLowerCase(Locale.ROOT);
        if (!ps.isEmpty() && !SERVER.matcher(ps).matches()) {
            throw new IllegalArgumentException("push_server");
        }
        out.put("push_server", ps);
        String host = in.optString("ldaps_host", "").trim().toLowerCase(Locale.ROOT);
        if (!host.isEmpty() && !SERVER.matcher(host).matches()) {
            throw new IllegalArgumentException("ldaps_host");
        }
        out.put("ldaps_host", host);
        out.put("ldaps_port", bounded(in, "ldaps_port", LDAPS_PORT, 1, 65535));
        // LDAPS certificate (0.1.2): without a stored choice (a new install, or an upgrade from 0.1.1) Zimbra's own
        // certificate when the gateway is on this host (mode B), the gateway's own one otherwise (mode A: Zimbra's
        // private key would be copied to another host).
        String lc = in.optString("ldaps_cert", "");
        if (lc.isEmpty()) {
            lc = localGateway(url) ? "zimbra" : "gateway";
        }
        if (!"zimbra".equals(lc) && !"gateway".equals(lc)) {
            throw new IllegalArgumentException("ldaps_cert");
        }
        out.put("ldaps_cert", lc);
        String base = in.optString("base_dn", "ou=people,dc=directory").trim();
        // Each value starts and ends with a non-space character (the gateway refuses empty or all-space values).
        String rdn = "[a-zA-Z]{1,16}=[A-Za-z0-9_.-](?:[A-Za-z0-9 _.-]{0,62}[A-Za-z0-9_.-])?";
        if (base.length() > 256 || !base.matches("^" + rdn + "(," + rdn + "){0,7}$")) {
            throw new IllegalArgumentException("base_dn");
        }
        out.put("base_dn", base);
        out.put("domains", domainList(in.optJSONArray("domains"), "domains", 1000));
        out.put("extra_mail_domains", domainList(in.optJSONArray("extra_mail_domains"), "extra_mail_domains", 100));
        if (out.getJSONArray("domains").length() + out.getJSONArray("extra_mail_domains").length() > 1000) {
            throw new IllegalArgumentException("domains"); // the gateway accepts at most 1000 in all
        }
        JSONArray groups = new JSONArray();
        JSONArray vg = in.optJSONArray("visibility_groups");
        if (vg != null) {
            if (vg.length() > 100) {
                throw new IllegalArgumentException("visibility_groups");
            }
            for (int i = 0; i < vg.length(); i++) {
                JSONArray g = domainList(vg.optJSONArray(i), "visibility_groups", 1000);
                if (g.length() >= 2) {
                    groups.put(g);
                }
            }
        }
        out.put("visibility_groups", groups);
        out.put("publish_groups", in.optBoolean("publish_groups", false));
        out.put("cjk_name_order", in.optBoolean("cjk_name_order", true)); // 0.8.0, on by default (also after an upgrade)
        JSONArray fields = new JSONArray();
        JSONArray fin = in.optJSONArray("fields");
        Set<String> seen = new HashSet<>();
        if (fin == null) {
            fin = new JSONArray(Arrays.asList("telephoneNumber", "title", "department", "company", "physicalDeliveryOfficeName"));
        }
        for (int i = 0; i < fin.length(); i++) {
            String f = fin.optString(i, "");
            if (!OPTIONAL_FIELDS.contains(f)) {
                throw new IllegalArgumentException("fields");
            }
            if (seen.add(f)) {
                fields.put(f);
            }
        }
        out.put("fields", fields);
        JSONArray cos = new JSONArray();
        JSONArray cin = in.optJSONArray("exclude_cos");
        if (cin != null) {
            if (cin.length() > 200) {
                throw new IllegalArgumentException("exclude_cos");
            }
            for (int i = 0; i < cin.length(); i++) {
                String c = cin.optString(i, "").toLowerCase(Locale.ROOT);
                if (!COS_ID.matcher(c).matches()) {
                    throw new IllegalArgumentException("exclude_cos");
                }
                cos.put(c);
            }
        }
        out.put("exclude_cos", cos);
        JSONArray accts = new JSONArray();
        JSONArray ain = in.optJSONArray("exclude_accounts");
        if (ain != null) {
            if (ain.length() > 5000) {
                throw new IllegalArgumentException("exclude_accounts");
            }
            for (int i = 0; i < ain.length(); i++) {
                String a = ain.optString(i, "").trim().toLowerCase(Locale.ROOT);
                if (!ACCOUNT.matcher(a).matches()) {
                    throw new IllegalArgumentException("exclude_accounts");
                }
                accts.put(a);
            }
        }
        out.put("exclude_accounts", accts);
        String tree = in.optString("tree_source", "none");
        if (!Arrays.asList("none", "company_department", "ad_ou").contains(tree)) {
            throw new IllegalArgumentException("tree_source");
        }
        // A tree built from company and department publishes both: they must be ticked (SPEC 3.2: no unticked field
        // leaves Zimbra).
        if ("company_department".equals(tree) && !(seen.contains("company") && seen.contains("department"))) {
            throw new IllegalArgumentException("tree_source");
        }
        out.put("tree_source", tree);
        String src = in.optString("sources", "gal");
        if (!Arrays.asList("gal", "ad", "both").contains(src)) {
            throw new IllegalArgumentException("sources");
        }
        out.put("sources", src);
        JSONArray allow = new JSONArray();
        JSONArray ain2 = in.optJSONArray("import_allow");
        if (ain2 != null) {
            if (ain2.length() > 20) {
                throw new IllegalArgumentException("import_allow");
            }
            for (int i = 0; i < ain2.length(); i++) {
                String a = ain2.optString(i, "").trim().toLowerCase(Locale.ROOT);
                if (Cidr.parse(a) == null) {
                    throw new IllegalArgumentException("import_allow");
                }
                allow.put(a);
            }
        }
        out.put("import_allow", allow);
        out.put("push_interval_min", bounded(in, "push_interval_min", 15, 5, 1440));

        JSONObject lim = in.optJSONObject("limits");
        if (lim == null) {
            lim = new JSONObject();
        }
        JSONObject l = new JSONObject();
        l.put("max_results", bounded(lim, "max_results", 50, 1, 500));
        l.put("daily_quota_account", bounded(lim, "daily_quota_account", 500, 1, 1000000));
        l.put("daily_quota_ip", bounded(lim, "daily_quota_ip", 1000, 1, 1000000));
        l.put("min_alnum", bounded(lim, "min_alnum", 2, 1, 10));
        l.put("min_cjk", bounded(lim, "min_cjk", 1, 1, 10));
        out.put("limits", l);

        // Whole address book downloads by mail programs (Thunderbird: Offline > Download Now): off by default (user
        // decision 2026-12-19, 0.8.0; 0.1.1 and 0.1.2 had them on; an upgrade turns them off once, see migrateDownload).
        // Searching keeps the limits above; a download has its own.
        JSONObject dl = in.optJSONObject("download");
        if (dl == null) {
            dl = new JSONObject();
        }
        JSONObject d = new JSONObject();
        d.put("allow", dl.optBoolean("allow", false));
        d.put("per_account", bounded(dl, "per_account", 4, 1, 100));
        d.put("per_net", bounded(dl, "per_net", 100, 1, 10000));
        d.put("interval_min", bounded(dl, "interval_min", 5, 1, 1440));
        out.put("download", d);
        out.put(DL_MIGRATED, true); // every validated settings object is a 0.8.0 one (migrateDownload)

        JSONObject sec = in.optJSONObject("security");
        if (sec == null) {
            sec = new JSONObject();
        }
        JSONObject s = new JSONObject();
        s.put("ip_fail_limit", bounded(sec, "ip_fail_limit", 10, 3, 1000));
        s.put("ip_block_sec", bounded(sec, "ip_block_sec", 1800, 60, 86400));
        s.put("emergency", sec.optBoolean("emergency", false));
        s.put("multi_location_suspend", sec.optBoolean("multi_location_suspend", false));
        out.put("security", s);

        JSONObject pw = in.optJSONObject("password");
        if (pw == null) {
            pw = new JSONObject();
        }
        JSONObject p = new JSONObject();
        p.put("min_length", bounded(pw, "min_length", 12, 12, 64));
        p.put("expiry_days", bounded(pw, "expiry_days", 365, 0, 3650));
        p.put("max_per_user", bounded(pw, "max_per_user", 3, 1, 3));
        p.put("allow_custom", pw.optBoolean("allow_custom", true));
        // Accounts hidden in the GAL may still create passwords and sign in (never found by anyone): on by default
        // (user decision 2026-12-18).
        p.put("allow_hidden", pw.optBoolean("allow_hidden", true));
        out.put("password", p);

        JSONObject sf = in.optJSONObject("safety");
        if (sf == null) {
            sf = new JSONObject();
        }
        JSONObject f = new JSONObject();
        f.put("drop_pct", bounded(sf, "drop_pct", 20, 1, 100));
        f.put("add_max", bounded(sf, "add_max", 20, 1, 100000));
        f.put("add_pct", bounded(sf, "add_pct", 5, 1, 100));
        out.put("safety", f);

        JSONArray rc = new JSONArray();
        JSONArray rin = in.optJSONArray("alert_recipients");
        if (rin != null) {
            if (rin.length() > 20) {
                throw new IllegalArgumentException("alert_recipients");
            }
            for (int i = 0; i < rin.length(); i++) {
                String a = rin.optString(i, "").trim().toLowerCase(Locale.ROOT);
                if (!ACCOUNT.matcher(a).matches() || !mailOk(a)) {
                    throw new IllegalArgumentException("alert_recipients");
                }
                rc.put(a);
            }
        }
        out.put("alert_recipients", rc);
        out.put("notify_users", in.optBoolean("notify_users", true));
        JSONArray nf = new JSONArray();
        JSONArray nin = in.optJSONArray("notify_from");
        if (nin != null) {
            if (nin.length() > 1) {
                throw new IllegalArgumentException("notify_from");
            }
            for (int i = 0; i < nin.length(); i++) {
                String a = nin.optString(i, "").trim().toLowerCase(Locale.ROOT);
                if (!ACCOUNT.matcher(a).matches() || !mailOk(a)) {
                    throw new IllegalArgumentException("notify_from");
                }
                nf.put(a);
            }
        }
        out.put("notify_from", nf);
        out.put("rev", Math.max(0, in.optLong("rev", 0)));
        return out;
    }

    /** The policy part sent to the gateway (PROTOCOL 3.1). */
    JSONObject gatewayConfig() throws org.json.JSONException {
        JSONObject c = new JSONObject();
        c.put("base_dn", baseDn());
        c.put("fields", o.getJSONArray("fields"));
        JSONArray doms = new JSONArray();
        Set<String> all = new HashSet<>();
        for (String d : domains()) {
            if (all.add(d)) {
                doms.put(d);
            }
        }
        for (String d : extraMailDomains()) {
            if (all.add(d)) {
                doms.put(d);
            }
        }
        c.put("domains", doms);
        c.put("visibility_groups", o.getJSONArray("visibility_groups"));
        c.put("publish_groups", publishGroups());
        JSONObject l = o.getJSONObject("limits");
        for (String k : JSONObject.getNames(l)) {   // all keys are ints set by validate
            c.put(k, l.get(k));
        }
        JSONObject s = o.getJSONObject("security");
        c.put("ip_fail_limit", s.getInt("ip_fail_limit"));
        c.put("ip_block_sec", s.getInt("ip_block_sec"));
        c.put("emergency", s.getBoolean("emergency"));
        c.put("multi_location_suspend", s.getBoolean("multi_location_suspend"));
        c.put("snapshot_drop_pct", o.getJSONObject("safety").getInt("drop_pct"));
        c.put("allow_download", allowDownload());
        // 0.8.0: marks allow_download as the administrator's choice. A gateway honours allow_download only with this
        // marker, so a stored 0.1.x policy (on by default then) keeps downloads off until a 0.8.0 push.
        c.put("download_policy", DOWNLOAD_POLICY);
        c.put("download_per_account", downloadPerAccount());
        c.put("download_per_net", downloadPerNet());
        c.put("download_interval_min", downloadIntervalMin());
        return c;
    }

    /** The download keys of {@link #gatewayConfig}: a gateway before 0.1.1 refuses them (strict JSON), Sync then pushes
     *  the policy without them (downloads stay off there, as before). */
    static final List<String> DOWNLOAD_KEYS = Arrays.asList("allow_download", "download_per_account", "download_per_net",
        "download_interval_min", "download_policy");

    /** Version of the download policy pushed with the settings (PROTOCOL 3.1 download_policy): 2 since 0.8.0. */
    static final int DOWNLOAD_POLICY = 2;

    /** The address is one the mail library will send to (strict syntax), not only our own pattern. */
    static boolean mailOk(String a) {
        try {
            new javax.mail.internet.InternetAddress(a, true).validate();
            return !a.endsWith(".") && !a.contains("..") && !a.contains("@.");
        } catch (Exception e) {
            return false;
        }
    }
}
