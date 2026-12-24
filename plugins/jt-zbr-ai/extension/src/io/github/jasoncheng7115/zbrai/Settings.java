package io.github.jasoncheng7115.zbrai;

import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.net.URI;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;

import com.zimbra.cs.account.Provisioning;
import com.zimbra.cs.account.Zimlet;

/**
 * Administrator settings, stored in LDAP as the config of the admin zimlet (jt_zbr_ai_admin), so
 * every mailbox server shares one copy. Users never receive them: the admin zimlet is not in any
 * user COS. API keys are stored encrypted ({@link SecretBox}) and never leave the server.
 *
 * Signed ({@link SettingsSig}, field "sig"): Zimbra lets any delegated administrator replace the admin zimlet's config
 * through ConfigureZimletRequest, so stored settings are used only with this extension's signature and never when
 * they are an older revision than the ones used here; otherwise the last good settings stay in use (in memory, else
 * the local copy {@link #BACKUP}, which every server now keeps) and a HIGH anomaly is recorded.
 *
 * <pre>
 * { "servers":  [ {"id","name","type":"openai","url":".../v1","keyEnc"} ],
 *   "allowExternal": false,
 *   "features": { "verdict"|"summary"|"reply"|"translate"|"search": {"enabled","server","model","maxTokens","timeoutSec","external","cos":[]} },
 *                 (search may carry "auto": true = follows the mail features until set up, see autoSearch)
 *   "history":  { "enabled", "cos": [] },
 *   "searchRelax": { "max": 0..4, "steps": [ subset of RELAX_STEPS, in that order ] },   (1.1.2, AI search finds nothing)
 *   "limits":   { "perUserDaily", "maxConcurrent", "maxInputChars", "threadMessages" } }
 * </pre>
 */
final class Settings {

    static final String ADMIN_ZIMLET = "jt_zbr_ai_admin";
    static final String USER_ZIMLET = "jt_zbr_ai";
    static final String[] FEATURES = { "verdict", "summary", "reply", "translate", "search" };
    /** the features that read mail (before 1.1.0); AI search follows them until the administrator sets it up */
    private static final String[] MAIL_FEATURES = { "summary", "translate", "reply", "verdict" };
    /**
     * AI search that finds nothing: the ways the criteria may be relaxed for another search, in the order they are
     * tried (split long words / drop generic words, any of the words, sender and recipients in either direction, any
     * of the people). Stored in this order, without duplicates.
     */
    static final String[] RELAX_STEPS = { "split", "any_word", "direction", "any_person" };
    /** at most this many relaxed searches; also the default (0 = off) */
    static final int RELAX_MAX = 4;

    private static final long CACHE_MS = 60_000;
    private static final Pattern ID = Pattern.compile("^[a-z0-9][a-z0-9-]{0,19}$");
    private static final Pattern MODEL = Pattern.compile("^[A-Za-z0-9._:/@+\\-]{1,100}$");
    private static final Pattern COS = Pattern.compile("^[A-Za-z0-9._\\-]{1,64}$");
    private static final Pattern CTRL = Pattern.compile("[\\p{Cntrl}<>\"]");

    private static volatile Settings cached;
    private static volatile long cachedAt;

    final JSONObject json;
    /** loadStrict(): why the settings stored in LDAP were not used (null: they were), and their revision */
    String rejected;
    int storedRev = -1;

    private Settings(JSONObject json) {
        this.json = json;
    }

    // ---------------------------------------------------------------- typed views

    static final class Server {
        final String id, name, url;
        final String key;            // plain API key, or null
        final boolean keyUnreadable; // stored but cannot be decrypted
        /** 1.2.4: internal or external when it was checked, right before use; every connection must match it. null = not checked */
        final UrlGuard.Kind kind;

        Server(String id, String name, String url, String key, boolean keyUnreadable) {
            this(id, name, url, key, keyUnreadable, null);
        }

        private Server(String id, String name, String url, String key, boolean keyUnreadable, UrlGuard.Kind kind) {
            this.kind = kind;
            this.id = id;
            this.name = name;
            this.url = url;
            this.key = key;
            this.keyUnreadable = keyUnreadable;
        }

        Server checked(UrlGuard.Kind k) {
            return new Server(id, name, url, key, keyUnreadable, k);
        }
    }

    static final class Feature {
        final String name, server, model;
        /** reasoning_effort for thinking models: "" = the model's default, none, low, medium, high */
        final String think;
        final boolean enabled, external;
        final int maxTokens, timeoutSec;
        final List<String> cos;

        Feature(String name, JSONObject f) throws JSONException {
            this.name = name;
            this.enabled = f.optBoolean("enabled", false);
            this.server = f.optString("server", "");
            this.model = f.optString("model", "");
            this.think = f.optString("think", "");
            this.maxTokens = f.optInt("maxTokens", 4096);
            this.timeoutSec = f.optInt("timeoutSec", 120);
            this.external = f.optBoolean("external", false);
            List<String> c = new ArrayList<>();
            JSONArray a = f.optJSONArray("cos");
            for (int i = 0; a != null && i < a.length(); i++) {
                c.add(a.getString(i));
            }
            this.cos = c;
        }
    }

    Server server(String id) throws JSONException {
        JSONArray a = json.getJSONArray("servers");
        for (int i = 0; i < a.length(); i++) {
            JSONObject s = a.getJSONObject(i);
            if (s.getString("id").equals(id)) {
                String enc = s.optString("keyEnc", "");
                String key = enc.isEmpty() ? null : SecretBox.open(enc, aad(s.getString("id"), s.getString("url")));
                return new Server(s.getString("id"), s.optString("name", id), s.getString("url"), key, !enc.isEmpty() && key == null);
            }
        }
        return null;
    }

    Feature feature(String name) throws JSONException {
        return new Feature(name, json.getJSONObject("features").getJSONObject(name));
    }

    /** Correspondence history: enabled, and the COS list it is limited to (empty: every COS). */
    boolean historyEnabled() {
        JSONObject h = json.optJSONObject("history");
        return h == null || h.optBoolean("enabled", true);
    }

    List<String> historyCos() {
        List<String> c = new ArrayList<>();
        JSONObject h = json.optJSONObject("history");
        JSONArray a = h == null ? null : h.optJSONArray("cos");
        for (int i = 0; a != null && i < a.length(); i++) {
            c.add(a.optString(i));
        }
        return c;
    }

    boolean allowExternal() {
        return json.optBoolean("allowExternal", false);
    }

    /** AI search that finds nothing: at most this many searches with relaxed criteria (0 = off; default 4). */
    int searchRelaxMax() {
        JSONObject r = json.optJSONObject("searchRelax");
        int m = r == null ? RELAX_MAX : r.optInt("max", RELAX_MAX);
        return Math.max(0, Math.min(RELAX_MAX, m));
    }

    /** The ways the criteria may be relaxed, in the canonical order of {@link #RELAX_STEPS} (default: all of them). */
    List<String> searchRelaxSteps() {
        JSONObject r = json.optJSONObject("searchRelax");
        JSONArray a = r == null ? null : r.optJSONArray("steps");
        List<String> out = new ArrayList<>();
        for (String k : RELAX_STEPS) {
            boolean on = a == null;
            for (int i = 0; a != null && i < a.length() && !on; i++) {
                on = k.equals(a.opt(i));
            }
            if (on) {
                out.add(k);
            }
        }
        return java.util.Collections.unmodifiableList(out);
    }

    private static final Map<String, Integer> LIMIT_DEFAULTS = Map.of("perUserDaily", 100, "maxConcurrent", 2,
        "maxInputChars", 40000, "threadMessages", 10);
    static final java.util.Set<String> THINK = java.util.Set.of("", "none", "low", "medium", "high");

    int limit(String name) throws JSONException {
        return json.getJSONObject("limits").optInt(name, LIMIT_DEFAULTS.getOrDefault(name, 0));   // older settings lack new limits
    }

    // ---------------------------------------------------------------- load / save

    static Settings get() {
        Settings s = cached;
        if (s != null && System.currentTimeMillis() - cachedAt < CACHE_MS) {
            return s;
        }
        synchronized (Settings.class) {
            if (cached != null && System.currentTimeMillis() - cachedAt < CACHE_MS) {
                return cached;
            }
            JSONObject stored = null;
            String malformed = null;
            boolean readOk = false;
            try {
                Provisioning prov = Provisioning.getInstance();
                Zimlet z = prov.getZimlet(ADMIN_ZIMLET);
                if (z != null) {
                    prov.reload(z);   // other mailbox servers may have saved meanwhile
                    String raw = z.getAttr(Provisioning.A_zimbraZimletHandlerConfig, null);
                    readOk = true;
                    try {
                        stored = parseConfig(raw);
                    } catch (Exception e) {
                        malformed = raw;   // not even readable: rejected like unsigned settings
                    }
                    if (stored == null && malformed == null) {
                        stored = restoreBackup(prov, z);
                    }
                }
            } catch (Exception e) {
                com.zimbra.common.util.ZimbraLog.extensions.warn("%s: cannot read settings: %s", JtZbrAiExtension.NAME, e.getMessage());
            }
            if (malformed != null) {
                s = acceptMalformed(malformed);
            } else if (!readOk) {
                s = keepLastGood();   // LDAP or the admin zimlet not there (redeploy): the last good settings
            } else {
                s = accept(stored);
            }
            if (stored != null && s == good && !s.json.toString().equals(lastBackup)) {
                writeBackup(s.json.toString());   // every server keeps the last good settings read from LDAP
            }
        }
        String[] an = takePendingAnomaly();
        if (an != null) {
            Anomalies.record(an[0], Anomalies.HIGH, "", "", an[1], 1);
        }
        return s;
    }

    /** the last settings read from LDAP with a valid signature (or saved here) */
    private static volatile Settings good;
    /** what writeBackup wrote last */
    private static volatile String lastBackup;
    /** a HIGH anomaly to record outside the Settings lock: {kind, detail} */
    private static String[] pendingAnomaly;
    private static String lastRejected = "";

    static final String MALFORMED = "the stored settings cannot be read (malformed)";

    /**
     * The settings to use for what was read from LDAP. Signed, not older than the last good revision and, at the
     * same revision, with the same content: used (and they become the last good). Anything else is not used at all:
     * the last good settings stay (in memory, else the local copy, else the defaults), and a HIGH anomaly is noted once.
     * Nothing stored (null): the defaults on a new installation; when there are last good settings (an emptied config
     * that could not be restored from the local copy) those stay.
     */
    static synchronized Settings accept(JSONObject stored) {
        Settings fresh = null;
        if (stored == null) {
            Settings g = lastGood();
            if (g != null) {
                com.zimbra.common.util.ZimbraLog.extensions.warn("%s: the stored settings are empty and were not restored; the last good "
                    + "settings stay in use", JtZbrAiExtension.NAME);
                fresh = g;
            } else {
                fresh = new Settings(normalize(new JSONObject(), null, false));
            }
        } else {
            String why;
            try {
                why = rejection(stored);
            } catch (Exception e) {
                why = "the signature cannot be checked (" + e.getClass().getSimpleName() + ")";
            }
            if (why == null) {
                try {
                    fresh = new Settings(normalize(stored, null, false));
                    good = fresh;
                } catch (IllegalArgumentException e) {
                    com.zimbra.common.util.ZimbraLog.extensions.warn("%s: stored settings invalid (%s), using the last good ones",
                        JtZbrAiExtension.NAME, e.getMessage());
                }
            } else {
                noteRejected(stored.optInt("rev", 0) + "|" + SettingsSig.canonical(stored).hashCode(), "rev " + stored.optInt("rev", 0), why);
            }
        }
        if (fresh == null) {
            fresh = fallback();
        }
        cached = fresh;
        cachedAt = System.currentTimeMillis();
        return fresh;
    }

    /** Stored settings that cannot even be parsed: not used, like unsigned ones (the last good settings stay). */
    static synchronized Settings acceptMalformed(String raw) {
        noteRejected("malformed|" + String.valueOf(raw).hashCode(), "(unreadable)", MALFORMED);
        Settings out = fallback();
        cached = out;
        cachedAt = System.currentTimeMillis();
        return out;
    }

    private static synchronized Settings keepLastGood() {
        Settings out = fallback();
        cached = out;
        cachedAt = System.currentTimeMillis() - CACHE_MS + 10_000;   // try again in 10 seconds
        return out;
    }

    /**
     * Why stored settings must not be used, or null when they may: they need this extension's signature, must not be
     * older than the last good revision (a signed copy written back later) and, at the same revision, must have the
     * same content. Throws when the key cannot be read. A server without any last good settings (new, or its local
     * copy deleted) has nothing to compare with and takes any signed settings.
     */
    static String rejection(JSONObject stored) throws Exception {
        SettingsSig.State st = SettingsSig.check(stored);
        if (st != SettingsSig.State.OK) {
            return SettingsSig.reason(st);
        }
        Settings g = lastGood();
        int rev = stored.optInt("rev", 0);
        if (g != null && g.rev() > 0) {
            if (rev < g.rev()) {
                return OLDER + " (" + g.rev() + ")";
            }
            if (rev == g.rev()) {
                try {
                    if (!SettingsSig.canonical(normalize(stored, null, false)).equals(SettingsSig.canonical(g.json))) {
                        return SAME_REV + " (" + rev + ")";
                    }
                } catch (IllegalArgumentException e) {
                    // not valid: the caller does not use them either
                }
            }
        }
        return null;
    }

    static final String OLDER = "older revision than the one used here";
    static final String SAME_REV = "same revision as the one used here but other content";

    /** For the settings page: "sig" (not signed, wrong signature), "old" (older or replaced revision), "malformed". */
    static String rejectedCode(String why) {
        if (why == null) {
            return null;
        }
        if (why.startsWith(OLDER) || why.startsWith(SAME_REV)) {
            return "old";
        }
        return why.startsWith(MALFORMED) || why.startsWith(INVALID) ? "malformed" : "sig";
    }

    static final String INVALID = "the stored settings do not validate";

    /** the revision of the last good settings (0: none) */
    private static int floorRev() {
        Settings g = lastGood();
        return g == null ? 0 : Math.max(0, g.rev());
    }

    /** the last good settings: in memory, else the local copy; null when there are none */
    private static synchronized Settings lastGood() {
        Settings g = good;
        if (g != null) {
            return g;
        }
        JSONObject local = readBackup();
        if (local != null) {
            try {
                local.remove(SettingsSig.FIELD);
                return good = new Settings(normalize(local, null, false));
            } catch (IllegalArgumentException e) {
                // not valid any more
            }
        }
        return null;
    }

    /** the last good settings, else the defaults (no AI server, every feature off) */
    private static Settings fallback() {
        Settings g = lastGood();
        return g != null ? g : new Settings(normalize(new JSONObject(), null, false));
    }

    private static void noteRejected(String key, String what, String why) {
        if (key.equals(lastRejected)) {
            return;
        }
        lastRejected = key;
        com.zimbra.common.util.ZimbraLog.extensions.warn("%s: stored settings %s not used: %s", JtZbrAiExtension.NAME, what, why);
        pendingAnomaly = new String[] { "settings_rejected", "stored settings " + what + " not used: " + why
            + ". They were not saved by jt-zbr-ai (for example written with ConfigureZimletRequest by a delegated administrator); "
            + "the last good settings stay in use. Check them and save the settings page again." };
    }

    /** The anomaly accept() noted, once; recorded by the caller outside the Settings lock. */
    static synchronized String[] takePendingAnomaly() {
        String[] a = pendingAnomaly;
        pendingAnomaly = null;
        return a;
    }

    /** For tests. */
    static synchronized void resetForTests() {
        cached = null;
        cachedAt = 0;
        good = null;
        pendingAnomaly = null;
        lastRejected = "";
        lastBackup = null;
    }

    // ---------------------------------------------------------------- upgrade from unsigned settings (before 1.0.4)

    /** What the installer's upgrade step does with the settings stored in LDAP. */
    enum Upgrade {
        /** nothing stored */
        NONE,
        /** signed already: nothing to do */
        SIGNED,
        /** unsigned, the same as this server's local copy (saved here by the settings page or command line): sign */
        SIGN_MATCHES_LOCAL,
        /** unsigned, no local copy or a different one (saved on another server, or written by someone else): sign
         *  and list the AI server addresses for the administrator to check */
        SIGN_CHECK,
        /** a signature that does not match: never signed again automatically (save in the settings page) */
        BAD_SIGNATURE,
        /** unsigned and not valid: left alone */
        INVALID
    }

    static Upgrade upgradeDecision(JSONObject stored, JSONObject local) throws Exception {
        if (stored == null) {
            return Upgrade.NONE;
        }
        SettingsSig.State st = SettingsSig.check(stored);
        if (st == SettingsSig.State.OK) {
            return Upgrade.SIGNED;
        }
        if (st == SettingsSig.State.BAD) {
            return Upgrade.BAD_SIGNATURE;
        }
        JSONObject a;
        try {
            a = normalize(stored, null, false);
        } catch (IllegalArgumentException e) {
            return Upgrade.INVALID;
        }
        if (local != null) {
            try {
                JSONObject l = new JSONObject(local.toString());
                l.remove(SettingsSig.FIELD);
                if (SettingsSig.canonical(a).equals(SettingsSig.canonical(normalize(l, null, false)))) {
                    return Upgrade.SIGN_MATCHES_LOCAL;
                }
            } catch (IllegalArgumentException e) {
                // the local copy is not valid: no match
            }
        }
        return Upgrade.SIGN_CHECK;
    }

    /** The settings stored in LDAP as they are (no signature check), or null. */
    static JSONObject storedRaw() throws Exception {
        Provisioning prov = Provisioning.getInstance();
        Zimlet z = prov.getZimlet(ADMIN_ZIMLET);
        if (z == null) {
            return null;
        }
        prov.reload(z);
        return parseConfig(z.getAttr(Provisioning.A_zimbraZimletHandlerConfig, null));
    }

    /** The stored settings as the extension reads them (normalized, API keys only as "hasKey"), for a review. */
    static String reviewText(JSONObject stored) throws Exception {
        return new Settings(normalizedStored(stored)).adminView().toString(2);
    }

    /**
     * The settings as the extension reads them: normalized, without the signature. Unknown keys are dropped, so they
     * can be neither reviewed nor signed. Throws IllegalArgumentException when they are not valid.
     */
    static JSONObject normalizedStored(JSONObject stored) {
        JSONObject j;
        try {
            j = new JSONObject(stored.toString());
        } catch (JSONException e) {
            throw new IllegalArgumentException("json");
        }
        j.remove(SettingsSig.FIELD);
        return normalize(j, null, false);
    }

    /** Signs the normalized form of the given stored settings and writes it back (installer upgrade step). */
    static void signStored(JSONObject stored) throws Exception {
        Provisioning prov = Provisioning.getInstance();
        Zimlet z = prov.getZimlet(ADMIN_ZIMLET);
        if (z == null) {
            throw new IllegalStateException("admin zimlet not deployed");
        }
        Map<String, Object> attrs = new HashMap<>();
        attrs.put(Provisioning.A_zimbraZimletHandlerConfig, configXml(SettingsSig.sign(normalizedStored(stored))));
        prov.modifyAttrs(z, attrs);
    }

    /** A save based on settings that someone else has changed meanwhile (console page or command line). */
    static final class Stale extends Exception {
        private static final long serialVersionUID = 1L;

        Stale() {
            super("stale", null, false, false);
        }
    }

    int rev() {
        return json.optInt("rev", 0);
    }

    /**
     * Reads the stored settings directly from LDAP, without the cache and without writing anything. Stored settings
     * that are not used (not signed, an older or replaced revision, unreadable, not valid) give a copy of the last good
     * settings with {@link #rejected} set, so the settings page and the command line can save over them. Throws when
     * LDAP cannot be read.
     */
    static Settings loadStrict() throws Exception {
        Provisioning prov = Provisioning.getInstance();
        Zimlet z = prov.getZimlet(ADMIN_ZIMLET);
        if (z == null) {
            throw new IllegalStateException("the settings page (zimlet " + ADMIN_ZIMLET + ") is not deployed");
        }
        prov.reload(z);
        JSONObject stored;
        try {
            stored = parseConfig(z.getAttr(Provisioning.A_zimbraZimletHandlerConfig, null));
        } catch (Exception e) {
            return rejectedView(MALFORMED, -1);   // the settings page can save over it
        }
        if (stored == null && Files.isRegularFile(BACKUP)) {   // not restored into LDAP yet: start from the copy
            if (Files.size(BACKUP) > 1_000_000) {
                throw new IllegalStateException("settings copy too large: " + BACKUP);
            }
            stored = new JSONObject(new String(Files.readAllBytes(BACKUP), StandardCharsets.UTF_8));
            stored.remove(SettingsSig.FIELD);
        } else if (stored != null) {
            String why = rejection(stored);
            if (why != null) {   // not signed by jt-zbr-ai: show and change the last good settings instead
                return rejectedView(why, stored.optInt("rev", 0));
            }
        }
        try {
            return new Settings(normalize(stored == null ? new JSONObject() : stored, null, false));
        } catch (IllegalArgumentException e) {
            return rejectedView(INVALID + " (" + e.getMessage() + ")", stored == null ? -1 : stored.optInt("rev", 0));
        }
    }

    /** A copy of the last good settings (or the defaults) marked with why the stored ones are not used. */
    private static Settings rejectedView(String why, int storedRev) throws JSONException {
        Settings out = new Settings(new JSONObject(fallback().json.toString()));
        out.rejected = why;
        out.storedRev = storedRev;
        return out;
    }

    /**
     * Saves after checking that nobody saved since the settings this change is based on were read
     * (expectedRev < 0: no check, for a settings page of an older version that does not send it).
     */
    static synchronized void save(Settings s, int expectedRev) throws Exception {
        Settings current = loadStrict();
        if (expectedRev >= 0 && current.rev() != expectedRev) {
            throw new Stale();
        }
        // above the revision used here and above what LDAP holds now (also rejected settings): never "older"
        int base = Math.max(current.rev(), current.storedRev >= 0 && current.storedRev < 1_000_000_000 ? current.storedRev : 0);
        s.json.put("rev", Math.max(base, floorRev()) + 1);
        save(s);
    }

    static synchronized void save(Settings s) throws Exception {
        Provisioning prov = Provisioning.getInstance();
        Zimlet z = prov.getZimlet(ADMIN_ZIMLET);
        if (z == null) {
            throw new IllegalStateException("admin zimlet not deployed");
        }
        Map<String, Object> attrs = new HashMap<>();
        attrs.put(Provisioning.A_zimbraZimletHandlerConfig, configXml(SettingsSig.sign(new JSONObject(s.json.toString()))));
        prov.modifyAttrs(z, attrs);
        good = s;
        cached = s;
        cachedAt = System.currentTimeMillis();
        writeBackup(s.json.toString());
    }

    static String configXml(JSONObject signed) {
        return "<zimletConfig name=\"" + ADMIN_ZIMLET + "\" version=\"1\"><global><property name=\"settings\">"
            + xmlEscape(signed.toString()) + "</property></global></zimletConfig>";
    }

    /** Which parts changed, for the audit log. Key material is reported only as "key changed". */
    static String describe(Settings old, Settings next) throws JSONException {
        StringBuilder sb = new StringBuilder();
        JSONObject o = old.adminView();
        JSONObject n = next.adminView();
        for (String k : new String[] { "servers", "allowExternal", "features", "history", "searchRelax", "limits" }) {
            if (!String.valueOf(o.opt(k)).equals(String.valueOf(n.opt(k)))) {
                sb.append(k).append(' ');
            }
        }
        JSONArray os = old.json.getJSONArray("servers");
        JSONArray ns = next.json.getJSONArray("servers");
        for (int i = 0; i < ns.length(); i++) {
            JSONObject s = ns.getJSONObject(i);
            String prevEnc = "";
            for (int j = 0; j < os.length(); j++) {
                if (os.getJSONObject(j).getString("id").equals(s.getString("id"))) {
                    prevEnc = os.getJSONObject(j).optString("keyEnc", "");
                }
            }
            if (!prevEnc.equals(s.optString("keyEnc", ""))) {
                sb.append("key-changed:").append(s.getString("id")).append(' ');
            }
        }
        if (sb.length() == 0) {
            return "no change";
        }
        return sb.append("external=").append(next.allowExternal()).toString();
    }


    // ---------------------------------------------------------------- local backup
    // `zmzimletctl undeploy` deletes the admin zimlet's LDAP entry and with it the settings. Every save is therefore
    // also written to a local file (API keys stay encrypted, mode 0600, owner zimbra); when the zimlet is deployed
    // again with empty settings, the backup is put back. The installer's --purge deletes it.

    static final Path BACKUP_DIR = Paths.get("/opt/zimbra/conf/jt-zbr-ai");
    static final Path BACKUP = BACKUP_DIR.resolve("settings.json");

    private static void writeBackup(String json) {
        try {
            if (!Files.isDirectory(BACKUP_DIR)) {
                Files.createDirectories(BACKUP_DIR, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
            }
            Path tmp = Files.createTempFile(BACKUP_DIR, ".settings", ".tmp",
                PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
            Files.write(tmp, json.getBytes(StandardCharsets.UTF_8));
            Files.move(tmp, BACKUP, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            lastBackup = json;
        } catch (Exception e) {
            com.zimbra.common.util.ZimbraLog.extensions.warn("%s: cannot write settings backup: %s", JtZbrAiExtension.NAME, e.toString());
        }
    }

    /** The local copy (written only by this extension as zimbra, mode 0600), or null. */
    static JSONObject readBackup() {
        try {
            if (!Files.isRegularFile(BACKUP) || Files.size(BACKUP) > 1_000_000) {
                return null;
            }
            return new JSONObject(new String(Files.readAllBytes(BACKUP), StandardCharsets.UTF_8));
        } catch (Exception e) {
            return null;
        }
    }

    private static JSONObject restoreBackup(Provisioning prov, Zimlet z) {
        try {
            if (!Files.isRegularFile(BACKUP) || Files.size(BACKUP) > 1_000_000) {
                return null;
            }
            JSONObject j = new JSONObject(new String(Files.readAllBytes(BACKUP), StandardCharsets.UTF_8));
            j.remove(SettingsSig.FIELD);
            j = normalize(j, null, false);   // must still be valid; only what the extension reads is signed
            SettingsSig.sign(j);             // the local copy is trusted (written by this extension only)
            Map<String, Object> attrs = new HashMap<>();
            attrs.put(Provisioning.A_zimbraZimletHandlerConfig, configXml(j));
            prov.modifyAttrs(z, attrs);
            com.zimbra.common.util.ZimbraLog.extensions.info("%s: settings restored from %s", JtZbrAiExtension.NAME, BACKUP);
            return j;
        } catch (Exception e) {
            com.zimbra.common.util.ZimbraLog.extensions.warn("%s: cannot restore settings backup: %s", JtZbrAiExtension.NAME, e.toString());
            return null;
        }
    }

    static final int MAX_CONFIG = 512 * 1024;
    private static final int MAX_TAGS = 1000;

    static JSONObject parseConfig(String xml) throws Exception {
        if (xml == null || xml.isEmpty()) {
            return null;
        }
        // 1.2.4: anybody who may change zimlets can write this attribute, and it is read before its signature is checked:
        // size and nesting are limited first (the DOM and org.json work recursively)
        if (xml.length() > MAX_CONFIG || xml.chars().filter(c -> c == '<').count() > MAX_TAGS) {
            throw new IllegalArgumentException("too large");
        }
        DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
        f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        f.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
        f.setExpandEntityReferences(false);
        f.setXIncludeAware(false);
        Document d = f.newDocumentBuilder().parse(new InputSource(new StringReader(xml)));
        NodeList props = d.getElementsByTagName("property");
        for (int i = 0; i < props.getLength(); i++) {
            Element p = (Element) props.item(i);
            if ("settings".equals(p.getAttribute("name"))) {
                String text = p.getTextContent();
                return LlmClient.parse(text);
            }
        }
        return null;
    }

    // ---------------------------------------------------------------- admin view / merge

    /** What the settings page sees: no key material, only whether a key is set. */
    JSONObject adminView() throws JSONException {
        JSONObject v = new JSONObject(json.toString());
        JSONArray a = v.getJSONArray("servers");
        for (int i = 0; i < a.length(); i++) {
            JSONObject s = a.getJSONObject(i);
            String enc = s.optString("keyEnc", "");
            s.remove("keyEnc");
            s.put("hasKey", !enc.isEmpty());
            s.put("keyUnreadable", !enc.isEmpty() && SecretBox.open(enc, aad(s.getString("id"), s.getString("url"))) == null);
        }
        return v;
    }

    /**
     * Validates settings sent by the settings page and merges the write-only API keys:
     * per server "key" absent/null = keep the stored key (only while the URL is unchanged),
     * "" = remove, any other string = set. Changing a server's URL drops its stored key, so a key
     * can never follow a new URL.
     */
    static Settings merge(Settings old, JSONObject incoming) throws Exception {
        return new Settings(normalize(incoming, old, true));
    }

    /**
     * @param fromAdmin true: incoming came from the settings page (plain "key" fields, no keyEnc);
     *                  false: incoming is the stored form (keyEnc kept as is).
     */
    private static JSONObject normalize(JSONObject in, Settings old, boolean fromAdmin) {
        try {
            return normalize0(in, old, fromAdmin);
        } catch (JSONException e) {
            throw new IllegalArgumentException("json");
        }
    }

    private static JSONArray defaultHistoryCos(JSONObject feats) throws JSONException {
        java.util.Set<String> cos = new java.util.TreeSet<>();
        for (String name : MAIL_FEATURES) {
            JSONObject f = feats.getJSONObject(name);
            if (!f.optBoolean("enabled")) {
                continue;
            }
            JSONArray a = f.getJSONArray("cos");
            if (a.length() == 0) {
                return new JSONArray();   // one feature for every COS: history for every COS too
            }
            for (int i = 0; i < a.length(); i++) {
                cos.add(a.getString(i));
            }
        }
        return new JSONArray(cos);
    }

    /**
     * AI search before the administrator has set it up ("auto": true, also for settings saved before 1.1.0): on, with
     * the AI server and model of the first enabled mail feature that does not use an external AI server, thinking off,
     * for every COS (the users who have the zimlet). Off when there is no such feature. The settings page or the
     * command line turn "auto" off as soon as one of its fields is changed.
     */
    private static JSONObject autoSearch(JSONObject feats) throws JSONException {
        JSONObject o = new JSONObject().put("enabled", false).put("server", "").put("model", "").put("maxTokens", 2048)
            .put("timeoutSec", 120).put("think", "none").put("external", false).put("cos", new JSONArray()).put("auto", true);
        for (String name : MAIL_FEATURES) {
            JSONObject f = feats.optJSONObject(name);
            if (f != null && f.optBoolean("enabled") && !f.optBoolean("external")) {
                o.put("enabled", true).put("server", f.getString("server")).put("model", f.getString("model"))
                    .put("timeoutSec", Math.min(f.optInt("timeoutSec", 120), 120));
                break;
            }
        }
        return o;
    }

    private static JSONObject normalize0(JSONObject in, Settings old, boolean fromAdmin) throws JSONException {
        JSONObject out = new JSONObject();

        // servers
        JSONArray servers = new JSONArray();
        JSONArray inServers = in.optJSONArray("servers");
        Map<String, JSONObject> oldById = new HashMap<>();
        if (old != null) {
            JSONArray a = old.json.getJSONArray("servers");
            for (int i = 0; i < a.length(); i++) {
                oldById.put(a.getJSONObject(i).getString("id"), a.getJSONObject(i));
            }
        }
        Map<String, Boolean> ids = new LinkedHashMap<>();
        for (int i = 0; inServers != null && i < inServers.length(); i++) {
            if (i >= 5) {
                throw new IllegalArgumentException("servers.count");
            }
            JSONObject s = inServers.getJSONObject(i);
            String id = s.optString("id", "");
            if (!ID.matcher(id).matches() || ids.containsKey(id)) {
                throw new IllegalArgumentException("servers.id");
            }
            ids.put(id, true);
            String name = s.optString("name", id).trim();
            if (name.isEmpty() || name.length() > 40 || CTRL.matcher(name).find()) {
                throw new IllegalArgumentException("servers.name");
            }
            String url = s.optString("url", "").trim().replaceAll("/+$", "");
            if (url.length() > 300) {
                throw new IllegalArgumentException("servers.url");
            }
            URI u;
            try {
                u = UrlGuard.parse(url);
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException("servers.url");
            }
            JSONObject o = new JSONObject().put("id", id).put("name", name).put("type", "openai").put("url", u.toString());
            if (fromAdmin) {
                JSONObject prev = oldById.get(id);
                boolean sameUrl = prev != null && prev.getString("url").equals(o.getString("url"));
                Object k = s.opt("key");
                if (k instanceof String && !((String) k).isEmpty()) {
                    String key = ((String) k).trim();
                    if (key.length() > 500 || CTRL.matcher(key).find()) {
                        throw new IllegalArgumentException("servers.key");
                    }
                    try {
                        o.put("keyEnc", SecretBox.seal(key, aad(id, o.getString("url"))));
                    } catch (Exception e) {
                        throw new IllegalArgumentException("servers.key");
                    }
                } else if (k == null || k == JSONObject.NULL) {
                    if (sameUrl && !prev.optString("keyEnc", "").isEmpty()) {
                        o.put("keyEnc", prev.getString("keyEnc"));
                    }
                } // "" → removed
            } else if (!s.optString("keyEnc", "").isEmpty()) {
                o.put("keyEnc", s.getString("keyEnc"));
            }
            servers.put(o);
        }
        out.put("servers", servers);
        boolean allowExternal = in.optBoolean("allowExternal", false);
        out.put("allowExternal", allowExternal);

        // features
        JSONObject inF = in.optJSONObject("features");
        JSONObject feats = new JSONObject();
        for (String name : FEATURES) {
            JSONObject f = inF == null ? null : inF.optJSONObject(name);
            if ("search".equals(name) && (f == null || f.optBoolean("auto", false))) {
                feats.put(name, autoSearch(feats));   // not set up by the administrator yet: on, like the others
                continue;
            }
            if (f == null) {
                f = new JSONObject();
            }
            JSONObject o = new JSONObject();
            String server = f.optString("server", "");
            boolean enabled = f.optBoolean("enabled", false);
            if (!server.isEmpty() && !ids.containsKey(server)) {
                if (fromAdmin) {
                    throw new IllegalArgumentException("features." + name + ".server");
                }
                server = "";
            }
            String model = f.optString("model", "").trim();
            if (!model.isEmpty() && !MODEL.matcher(model).matches()) {
                throw new IllegalArgumentException("features." + name + ".model");
            }
            if (enabled && (server.isEmpty() || model.isEmpty())) {
                if (fromAdmin) {
                    throw new IllegalArgumentException("features." + name + ".incomplete");
                }
                enabled = false;
            }
            o.put("enabled", enabled).put("server", server).put("model", model);
            o.put("maxTokens", range(f.optInt("maxTokens", 4096), 256, 16384, "features." + name + ".maxTokens"));
            o.put("timeoutSec", range(f.optInt("timeoutSec", 120), 10, 600, "features." + name + ".timeoutSec"));
            String think = f.optString("think", "");
            if (!THINK.contains(think)) {
                throw new IllegalArgumentException("features." + name + ".think");
            }
            o.put("think", think);
            o.put("external", allowExternal && f.optBoolean("external", false));
            JSONArray cos = new JSONArray();
            JSONArray inCos = f.optJSONArray("cos");
            for (int i = 0; inCos != null && i < inCos.length() && i < 100; i++) {
                String c = inCos.optString(i, "");
                if (!COS.matcher(c).matches()) {
                    throw new IllegalArgumentException("features." + name + ".cos");
                }
                cos.put(c);
            }
            o.put("cos", cos);
            feats.put(name, o);
        }
        out.put("features", feats);

        // correspondence history (searches the user's own mailbox; no AI server)
        JSONObject inH = in.optJSONObject("history");
        if (inH == null && old != null && old.json.optJSONObject("history") != null) {
            inH = old.json.getJSONObject("history");   // a settings page of an older version leaves it out: keep it
        }
        JSONObject hist;
        if (inH == null) {
            // settings from before 0.1.2: on, for the COS the AI features are limited to (all if one of them is not)
            hist = new JSONObject().put("enabled", true).put("cos", defaultHistoryCos(feats));
        } else {
            hist = new JSONObject().put("enabled", inH.optBoolean("enabled", true));
            JSONArray hCos = new JSONArray();
            JSONArray inHCos = inH.optJSONArray("cos");
            for (int i = 0; inHCos != null && i < inHCos.length() && i < 100; i++) {
                String c = inHCos.optString(i, "");
                if (!COS.matcher(c).matches()) {
                    throw new IllegalArgumentException("history.cos");
                }
                hCos.put(c);
            }
            hist.put("cos", hCos);
        }
        out.put("history", hist);

        // AI search that finds nothing: relaxed searches (1.1.2). Missing (settings saved before 1.1.2): the defaults;
        // a settings page of an older version leaves it out: the stored value stays.
        Object inR = in.has("searchRelax") ? in.opt("searchRelax") : null;
        if (inR == null && old != null && old.json.optJSONObject("searchRelax") != null) {
            inR = old.json.getJSONObject("searchRelax");
        }
        out.put("searchRelax", searchRelax(inR));
        // revision: counted up by save(); a settings page or the command line sends back the one it read
        out.put("rev", fromAdmin ? (old == null ? 0 : old.rev()) : Math.max(0, in.optInt("rev", 0)));

        // limits
        JSONObject inL = in.optJSONObject("limits");
        if (inL == null) {
            inL = new JSONObject();
        }
        JSONObject lim = new JSONObject();
        lim.put("perUserDaily", range(inL.optInt("perUserDaily", 100), 1, 10000, "limits.perUserDaily"));
        lim.put("maxConcurrent", range(inL.optInt("maxConcurrent", 2), 1, 16, "limits.maxConcurrent"));
        lim.put("maxInputChars", range(inL.optInt("maxInputChars", 40000), 2000, 200000, "limits.maxInputChars"));
        lim.put("threadMessages", range(inL.optInt("threadMessages", 10), 2, 50, "limits.threadMessages"));
        out.put("limits", lim);
        return out;
    }

    /**
     * Strict: "max" a JSON integer 0..4 (not a string, boolean, fraction or null), "steps" an array of known names, each
     * at most once (stored in the order of RELAX_STEPS). A missing part gets its default; null: all defaults.
     */
    static JSONObject searchRelax(Object in) throws JSONException {
        JSONArray all = new JSONArray();
        for (String k : RELAX_STEPS) {
            all.put(k);
        }
        if (in == null) {
            return new JSONObject().put("max", RELAX_MAX).put("steps", all);
        }
        if (!(in instanceof JSONObject)) {
            throw new IllegalArgumentException("searchRelax");
        }
        JSONObject r = (JSONObject) in;
        int max = RELAX_MAX;
        if (r.has("max")) {
            Object m = r.opt("max");
            // a JSON integer only: not "2", true, 2.5, 2.0 or null (a number too large for a long is not one either)
            if (!(m instanceof Integer || m instanceof Long || m instanceof Short || m instanceof Byte)) {
                throw new IllegalArgumentException("searchRelax.max");
            }
            long v = ((Number) m).longValue();
            if (v < 0 || v > RELAX_MAX) {
                throw new IllegalArgumentException("searchRelax.max");
            }
            max = (int) v;
        }
        JSONArray steps = all;
        if (r.has("steps")) {
            Object s = r.opt("steps");
            if (!(s instanceof JSONArray)) {
                throw new IllegalArgumentException("searchRelax.steps");
            }
            JSONArray a = (JSONArray) s;
            java.util.Set<String> seen = new java.util.HashSet<>();
            for (int i = 0; i < a.length(); i++) {
                Object x = a.opt(i);
                // only known names, once each: at most RELAX_STEPS.length entries get through
                if (!(x instanceof String) || !java.util.Arrays.asList(RELAX_STEPS).contains(x) || !seen.add((String) x)) {
                    throw new IllegalArgumentException("searchRelax.steps");
                }
            }
            steps = new JSONArray();
            for (String k : RELAX_STEPS) {
                if (seen.contains(k)) {
                    steps.put(k);
                }
            }
        }
        return new JSONObject().put("max", max).put("steps", steps);
    }

    private static int range(int v, int min, int max, String field) {
        if (v < min || v > max) {
            throw new IllegalArgumentException(field);
        }
        return v;
    }

    static String aad(String id, String url) {
        return "jt-zbr-ai|" + id + "|" + url;
    }

    private static String xmlEscape(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }
}
