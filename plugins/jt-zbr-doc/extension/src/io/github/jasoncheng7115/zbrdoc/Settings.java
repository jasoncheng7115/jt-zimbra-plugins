package io.github.jasoncheng7115.zbrdoc;

import java.io.StringReader;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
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

import com.zimbra.common.util.ZimbraLog;
import com.zimbra.cs.account.Provisioning;
import com.zimbra.cs.account.Zimlet;

/**
 * Administrator settings, stored in LDAP as the config of the admin zimlet (jt_zbr_doc_admin), so every mailbox
 * server shares one copy (same scheme as jt-zbr-ai). Users never receive them: the admin zimlet is in no user COS.
 *
 * <pre>
 * { "rev": 1, "zimbraUrl": "https://mail.example.com", "strategy": "priority",   (priority | balance | format | fixed)
 *   "servers": [ {"id","name","kind":"oxool","type":"wopi","url","allowIps":["192.0.2.10/32"],"enabled":true,
 *                 "maxDocs":0,"use":true[,"formats":["docx"]],"default":true[,"secretEnc"]} ],   (list order = priority)
 *   "formatMap": {}, "allowedFormats": [],          (empty: DEFAULT_FORMATS)
 *   "viewOnly": false, "maxSizeMB": 100, "tokenTtlMin": 600, "openIn": "tab", "zimbraDocs": "offer",
 *   "hideZimbraDocs": true, "generation": 1 }
 * </pre>
 * "hideZimbraDocs" (0.9.3): absent = true, also in settings stored by 0.9.2 and older (the user's choice: on after
 * installing). It only takes effect with "zimbraDocs": "offer" ({@link #hidesZimbraDocs}).
 * "formats" absent = every format the server's discovery offers. "default" is written for older builds only (true on
 * the first server). Settings without "strategy" come from 0.1 (a default server and a format table "formatMap") and
 * are migrated on reading: see {@link #migrate}. Routing itself: {@link Router}; docs/ROUTING.md.
 *
 * Cached 60 seconds; on expiry the zimlet entry is reloaded from LDAP, so a save on another mailbox server takes
 * effect here within a minute. Every save is also written to /opt/zimbra/conf/jt-zbr-doc/settings.json (0600),
 * because undeploying the zimlet deletes its LDAP config; an empty config is restored from that copy. Since 0.9.2
 * every server keeps that copy of the last good settings, not only the one where they were saved.
 *
 * Signed ({@link SettingsSig}, field "sig"): Zimbra lets any delegated administrator replace the admin zimlet's config
 * through ConfigureZimletRequest. Stored settings are used only with this extension's signature and when they are not
 * an older revision than the last good ones; otherwise nothing of them is used (not even to narrow), the last good
 * settings stay (in memory, else the local copy, else none: no document server) and a HIGH anomaly is recorded.
 */
final class Settings {

    static final String ADMIN_ZIMLET = "jt_zbr_doc_admin";
    static final String USER_ZIMLET = "jt_zbr_doc";

    static final int MAX_SERVERS = 10;
    static final int MAX_DOCS_LIMIT = 10_000;
    static final java.util.List<String> STRATEGIES = java.util.List.of("priority", "balance", "format", "fixed");

    /**
     * Doc server kinds the settings page offers: kind -> {connector type, product name, lower-case product-name
     * fragments that "test connection" expects, code family of its discovery (Discovery.family)}. ncods: Nextcloud
     * Office Document Server (Euro-Office DocumentServer, an ONLYOFFICE fork) over WOPI; it reports no product name.
     */
    static final Map<String, String[]> KINDS;

    static {
        Map<String, String[]> k = new LinkedHashMap<>();
        k.put("oxool", new String[] { "wopi", "OxOOL", "oxool|oxoffice", "lool" });
        k.put("collabora", new String[] { "wopi", "Collabora Online", "collabora", "lool" });
        k.put("ncods", new String[] { "wopi", "Nextcloud Office Document Server", "nextcloud|euro-office|eurooffice|onlyoffice", "eo" });
        KINDS = Collections.unmodifiableMap(k);
    }

    /** true when a reported product name does not look like the chosen kind (unknown or empty names: false). */
    static boolean kindMismatch(String kind, String product) {
        return kindMismatch(kind, product, "");
    }

    /**
     * true when the server does not look like the chosen kind: its discovery is of another code family (when the
     * family is known), or its product name has none of the kind's fragments (when it reports one). Display only.
     */
    static boolean kindMismatch(String kind, String product, String family) {
        String[] k = KINDS.get(kind);
        if (k == null) {
            return false;
        }
        if (family != null && !family.isEmpty() && !family.equals(k[3])) {
            return true;
        }
        if (product == null || product.trim().isEmpty()) {
            return false;
        }
        String p = product.toLowerCase(Locale.ROOT);
        for (String frag : k[2].split("\\|")) {
            if (p.contains(frag)) {
                return false;
            }
        }
        return true;
    }
    static final int MAX_IPS = 50;
    static final int MAX_FORMATS = 300;
    private static final long CACHE_MS = 60_000;
    static final Pattern ID = Pattern.compile("^[a-z0-9][a-z0-9-]{0,19}$");
    private static final Pattern CTRL = Pattern.compile("[\\p{Cntrl}<>\"]");

    private static volatile Settings cached;
    private static volatile long cachedAt;

    final JSONObject json;
    private final List<Server> servers;
    private final Set<String> allowedFormats;
    /** what decides where a document goes: strategy, server order, enabled, "Use", formats and URL (not maxDocs) */
    private final String routingKey;

    private Settings(JSONObject json) {
        this.json = json;
        List<Server> list = new ArrayList<>();
        Set<String> af = new LinkedHashSet<>();
        try {
            JSONArray a = json.getJSONArray("servers");
            for (int i = 0; i < a.length(); i++) {
                list.add(new Server(a.getJSONObject(i)));
            }
            JSONArray f = json.getJSONArray("allowedFormats");
            for (int i = 0; i < f.length(); i++) {
                af.add(f.getString(i));
            }
        } catch (JSONException e) {
            throw new IllegalArgumentException("json");
        }
        this.servers = Collections.unmodifiableList(list);
        this.allowedFormats = Collections.unmodifiableSet(af);
        StringBuilder k = new StringBuilder(strategy());
        for (Server s : list) {
            k.append('\n').append(s.id).append(' ').append(s.url).append(' ').append(s.enabled).append(' ').append(s.use).append(' ')
                .append(s.formats == null ? "*" : String.join(",", s.formats));
        }
        this.routingKey = k.toString();
    }

    /**
     * Changes whenever the administrator changes how documents are routed (strategy, order, enabled, "Use", formats,
     * URL). Bindings remember it: an unlocked binding made under other routing settings is not followed any more.
     */
    String routingKey() {
        return routingKey;
    }

    // ---------------------------------------------------------------- typed views

    static final class Server {
        final String id, name, kind, type, url, secretEnc;
        final boolean enabled, use;
        final int maxDocs;
        /** formats the "format" strategy may send here; null = every format the server offers */
        final Set<String> formats;
        final List<Cidr> allow;
        final List<String> allowIps;

        Server(JSONObject s) throws JSONException {
            this.id = s.getString("id");
            this.name = s.optString("name", id);
            this.kind = s.optString("kind", "oxool");
            this.type = s.optString("type", "wopi");
            this.url = s.getString("url");
            this.enabled = s.optBoolean("enabled", true);
            this.use = s.optBoolean("use", true);
            this.maxDocs = Math.max(0, s.optInt("maxDocs", 0));
            JSONArray fa = s.optJSONArray("formats");
            if (fa == null) {
                this.formats = null;
            } else {
                Set<String> fs = new TreeSet<>();
                for (int i = 0; i < fa.length(); i++) {
                    fs.add(fa.getString(i));
                }
                this.formats = Collections.unmodifiableSet(fs);
            }
            this.secretEnc = s.optString("secretEnc", "");
            List<Cidr> c = new ArrayList<>();
            List<String> raw = new ArrayList<>();
            JSONArray a = s.optJSONArray("allowIps");
            for (int i = 0; a != null && i < a.length(); i++) {
                c.add(Cidr.parse(a.getString(i)));
                raw.add(a.getString(i));
            }
            this.allow = Collections.unmodifiableList(c);
            this.allowIps = Collections.unmodifiableList(raw);
        }

        /** For later connectors (JWT): the decrypted per-server secret, or null. */
        String secret() {
            return secretEnc.isEmpty() ? null : SecretBox.open(secretEnc, aad(id, url));
        }
    }

    List<Server> servers() {
        return servers;
    }

    Server server(String id) {
        for (Server s : servers) {
            if (s.id.equals(id)) {
                return s;
            }
        }
        return null;
    }

    /** The first server in the list (highest priority), or null. */
    Server defaultServer() {
        return servers.isEmpty() ? null : servers.get(0);
    }

    /** Is any doc server enabled? (Otherwise the user zimlet offers nothing.) */
    boolean anyEnabled() {
        for (Server s : servers) {
            if (s.enabled) {
                return true;
            }
        }
        return false;
    }

    /** priority | balance | format | fixed */
    String strategy() {
        return json.optString("strategy", "priority");
    }

    /**
     * Office formats offered when the administrator's list is empty. Discovery also lists images, PDF and more, which
     * are not offered unless the administrator lists them.
     */
    static final Set<String> DEFAULT_FORMATS = Collections.unmodifiableSet(new TreeSet<>(Arrays.asList(
        "doc", "docx", "docm", "dot", "dotx", "odt", "ott", "rtf",
        "xls", "xlsx", "xlsm", "xlt", "xltx", "ods", "ots", "csv",
        "ppt", "pptx", "pptm", "pot", "potx", "odp", "otp", "odg")));

    /** Formats the administrator allows; empty list = {@link #DEFAULT_FORMATS}; a list replaces the built-in one. */
    boolean formatAllowed(String ext) {
        return !ext.isEmpty() && (allowedFormats.isEmpty() ? DEFAULT_FORMATS : allowedFormats).contains(ext);
    }

    boolean viewOnly() {
        return json.optBoolean("viewOnly", false);
    }

    long maxBytes() {
        return json.optInt("maxSizeMB", 100) * 1024L * 1024L;
    }

    long tokenTtlMs() {
        return json.optInt("tokenTtlMin", 600) * 60_000L;
    }

    String openIn() {
        return json.optString("openIn", "tab");
    }

    String zimbraDocs() {
        return json.optString("zimbraDocs", "offer");
    }

    /** The administrator's "Hide Zimbra Docs" choice as stored (absent: true). */
    boolean hideZimbraDocs() {
        return json.optBoolean("hideZimbraDocs", true);
    }

    /**
     * What the web clients get as "hideZimbraDocs": the choice, but never with "zimbraDocs": "yield" (the Briefcase is
     * left to Zimbra Docs then, so nothing of Zimbra's own is hidden either).
     */
    boolean hidesZimbraDocs() {
        return hideZimbraDocs() && !"yield".equals(zimbraDocs());
    }

    int generation() {
        return json.optInt("generation", 1);
    }

    String zimbraUrl() {
        return json.optString("zimbraUrl", "");
    }

    /** loadStrict(): why the settings stored in LDAP were not used (null: they were), and their revision */
    String rejected;
    int storedRev = -1;

    int rev() {
        return json.optInt("rev", 0);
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
            READS.incrementAndGet();
            try {
                Provisioning prov = Provisioning.getInstance();
                Zimlet z = prov.getZimlet(ADMIN_ZIMLET);
                if (z != null) {
                    prov.reload(z);   // another mailbox server may have saved meanwhile
                    String raw = z.getAttr(Provisioning.A_zimbraZimletHandlerConfig, null);
                    try {
                        stored = parseConfig(raw);
                    } catch (Exception e) {
                        malformed = raw;   // not even readable: rejected like unsigned settings, not a read failure
                    }
                    if (stored == null && malformed == null) {
                        stored = restoreBackup(prov, z);
                    }
                    readOk = true;
                } else {
                    ZimbraLog.extensions.warn("%s: settings page zimlet %s not found (being redeployed?)", JtZbrDocExtension.NAME,
                        ADMIN_ZIMLET);
                }
            } catch (Exception | LinkageError e) {
                ZimbraLog.extensions.warn("%s: cannot read settings: %s", JtZbrDocExtension.NAME, e.getMessage());
            }
            s = malformed != null ? acceptMalformed(malformed, System.currentTimeMillis()) : accept(stored, readOk, System.currentTimeMillis());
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

    static final long RETRY_MS = 10_000L;
    /** settings reads done (for tests) */
    static final java.util.concurrent.atomic.AtomicInteger READS = new java.util.concurrent.atomic.AtomicInteger();
    /** how long the last good copy is used while the settings cannot be read; then no doc server at all */
    static final long MAX_STALE_MS = 10 * 60_000L;

    /** the last settings that were read and validated (cached may be a fallback derived from them) */
    private static volatile Settings good;
    /** since when reads fail (0: they work) */
    private static volatile long failingSince;
    /** a HIGH anomaly to record outside the Settings lock: {kind, detail} */
    private static String[] pendingAnomaly;

    /**
     * The result of reading the settings. A good read is cached for CACHE_MS. A failed read (LDAP error, the admin
     * zimlet missing during a redeploy, stored settings that do not validate) is not retried for RETRY_MS, and gives:
     *  - within MAX_STALE_MS of the first failure: the last good copy, minus every server that the unreadable data
     *    (when it is JSON with a server list) marks disabled or no longer lists - a short failure must never look like
     *    "every doc server was removed", but a server an administrator turned off stays off;
     *  - after that, or without a good copy: no doc server at all (fail closed).
     * Entering the failure state and failing closed are recorded as HIGH anomalies; the console shows since when.
     */
    static synchronized Settings accept(JSONObject stored, boolean readOk, long now) {
        Settings fresh = null;
        if (readOk && stored != null) {
            String why = null;
            try {
                why = rejection(stored);
            } catch (Exception | LinkageError e) {
                readOk = false;   // the key cannot be read: like a failed read
            }
            if (why != null) {   // not signed by jt-zbr-doc: nothing of it is used, the last good settings stay
                noteRejected(stored.optInt("rev", 0) + "|" + SettingsSig.canonical(stored).hashCode(), "rev " + stored.optInt("rev", 0), why);
                return keep(fallback(), now);
            }
        }
        if (readOk && stored == null) {   // nothing stored and nothing restored from the local copy
            Settings g = lastGood();
            if (g != null) {   // emptied, and the restore failed: the last good settings stay (never the defaults at rev 0)
                ZimbraLog.extensions.warn("%s: the stored settings are empty and were not restored; the last good settings stay in use",
                    JtZbrDocExtension.NAME);
                return keep(g, now);
            }
        }
        if (readOk) {
            try {
                fresh = new Settings(normalize(stored == null ? new JSONObject() : stored, null, false));
            } catch (IllegalArgumentException e) {
                ZimbraLog.extensions.warn("%s: stored settings invalid (%s)", JtZbrDocExtension.NAME, e.getMessage());
            }
        }
        if (fresh != null) {
            good = fresh;
            cached = fresh;
            cachedAt = now;
            failingSince = 0;
            return fresh;
        }
        boolean first = failingSince == 0;
        if (first) {
            failingSince = now;
        }
        Settings out;
        Settings last = good;
        if (last != null && now - failingSince < MAX_STALE_MS) {
            out = restrict(last, readOk ? stored : null);
            if (first) {
                pendingAnomaly = new String[] { "settings_unreadable", "using the last good settings for up to 10 minutes" };
            }
        } else {
            out = new Settings(normalize(new JSONObject(), null, false));
            if (last != null && (cached == null || !cached.servers().isEmpty())) {
                pendingAnomaly = new String[] { "settings_unreadable", "no document server until the settings can be read again" };
            } else if (first) {
                pendingAnomaly = new String[] { "settings_unreadable", "no settings could be read" };
            }
        }
        cached = out;   // no new read before RETRY_MS (also when there is nothing good: requests must not hammer LDAP)
        cachedAt = now - CACHE_MS + RETRY_MS;
        return out;
    }

    /**
     * last, narrowed by raw (the unvalidated JSON that could not be used, or null), never widened by it:
     *  - generation: the higher one (a regenerate revokes the tokens at once), tokenTtlMin: the shorter one;
     *  - viewOnly: on when either is on;
     *  - allowedFormats: only formats in both (none left: every server off);
     *  - servers: off when raw marks them disabled or does not list them (when raw has a readable server list);
     *    allowIps: only the addresses in both lists (none left: the server is off).
     * A value of raw that is missing or malformed is ignored (the value of last stays).
     */
    static Settings restrict(Settings last, JSONObject raw) {
        if (raw == null) {
            return last;
        }
        try {
            JSONObject j = new JSONObject(last.json.toString());
            boolean changed = false;
            Object g = raw.opt("generation");
            if (g instanceof Number && ((Number) g).longValue() > last.generation()
                && ((Number) g).longValue() <= Integer.MAX_VALUE) {
                j.put("generation", (int) ((Number) g).longValue());
                changed = true;
            }
            Object ttl = raw.opt("tokenTtlMin");
            if (ttl instanceof Number && ((Number) ttl).intValue() >= 5 && ((Number) ttl).intValue() < j.optInt("tokenTtlMin", 600)) {
                j.put("tokenTtlMin", ((Number) ttl).intValue());
                changed = true;
            }
            if (Boolean.TRUE.equals(raw.opt("viewOnly")) && !last.viewOnly()) {
                j.put("viewOnly", true);
                changed = true;
            }
            JSONArray servers = j.getJSONArray("servers");
            boolean allOff = false;
            JSONArray rf = raw.optJSONArray("allowedFormats");
            if (rf != null) {
                Set<String> theirs = new TreeSet<>();
                for (int i = 0; i < rf.length() && i < MAX_FORMATS; i++) {
                    Object e = rf.opt(i);
                    String x = e instanceof String ? ((String) e).trim().toLowerCase(Locale.ROOT) : "";
                    if (Names.EXT.matcher(x).matches()) {
                        theirs.add(x);
                    }
                }
                if (rf.length() == 0) {
                    theirs.addAll(DEFAULT_FORMATS);
                }
                Set<String> both = new TreeSet<>(last.allowedFormats.isEmpty() ? DEFAULT_FORMATS : last.allowedFormats);
                both.retainAll(theirs);
                if (both.isEmpty()) {
                    allOff = true;
                } else if (!both.equals(last.allowedFormats.isEmpty() ? DEFAULT_FORMATS : last.allowedFormats)) {
                    j.put("allowedFormats", new JSONArray(both));
                    changed = true;
                }
            }
            JSONArray rs = raw.optJSONArray("servers");
            Set<String> listed = null, off = new HashSet<>();
            Map<String, List<Cidr>> ips = new HashMap<>();
            for (int i = 0; rs != null && i < rs.length(); i++) {
                JSONObject o = rs.optJSONObject(i);
                if (o == null || !(o.opt("id") instanceof String)) {
                    listed = null;   // not even a readable list: nothing to go by for the servers
                    off.clear();
                    ips.clear();
                    break;
                }
                if (listed == null) {
                    listed = new HashSet<>();
                }
                String id = o.getString("id");
                listed.add(id);
                if (Boolean.FALSE.equals(o.opt("enabled"))) {
                    off.add(id);
                }
                JSONArray ra = o.optJSONArray("allowIps");
                if (ra != null) {
                    List<Cidr> c = new ArrayList<>();
                    for (int k = 0; k < ra.length() && k < MAX_IPS; k++) {
                        try {
                            c.add(Cidr.parse(ra.optString(k, "")));
                        } catch (IllegalArgumentException e) {
                            // malformed: left out (the list only gets narrower)
                        }
                    }
                    List<Cidr> before = ips.get(id);
                    if (before != null) {   // listed twice: both apply
                        List<Cidr> n = new ArrayList<>();
                        for (String x : Cidr.intersect(before, c)) {
                            n.add(Cidr.parse(x));
                        }
                        c = n;
                    }
                    ips.put(id, c);
                }
            }
            for (int i = 0; i < servers.length(); i++) {
                JSONObject o = servers.getJSONObject(i);
                String id = o.getString("id");
                boolean disable = allOff || (listed != null && (!listed.contains(id) || off.contains(id)));
                List<Cidr> theirs = ips.get(id);
                Server mine = last.server(id);
                if (theirs != null && mine != null) {
                    List<String> both = Cidr.intersect(mine.allow, theirs);
                    if (!both.equals(mine.allowIps)) {
                        o.put("allowIps", new JSONArray(both));
                        changed = true;
                    }
                    disable |= both.isEmpty();
                }
                if (disable && o.optBoolean("enabled", true)) {
                    o.put("enabled", false);
                    changed = true;
                }
            }
            return changed ? new Settings(j) : last;
        } catch (JSONException | IllegalArgumentException e) {
            return new Settings(normalize(new JSONObject(), null, false));
        }
    }

    /** what writeBackup wrote last */
    private static volatile String lastBackup;
    private static String lastRejected = "";

    static final String MALFORMED = "the stored settings cannot be read (malformed)";
    static final String INVALID = "the stored settings do not validate";
    static final String OLDER = "older revision than the one used here";
    static final String SAME_REV = "same revision as the one used here but other content";

    private static Settings keep(Settings out, long now) {
        cached = out;
        cachedAt = now;
        failingSince = 0;
        return out;
    }

    /** Stored settings that cannot even be parsed: not used, like unsigned ones (the last good settings stay). */
    static synchronized Settings acceptMalformed(String raw, long now) {
        noteRejected("malformed|" + String.valueOf(raw).hashCode(), "(unreadable)", MALFORMED);
        return keep(fallback(), now);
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
                    // not valid: handled by the caller
                }
            }
        }
        return null;
    }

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

    /** the last good settings, else the defaults (no document server) */
    private static Settings fallback() {
        Settings g = lastGood();
        return g != null ? g : new Settings(normalize(new JSONObject(), null, false));
    }

    private static void noteRejected(String key, String what, String why) {
        if (key.equals(lastRejected)) {
            return;
        }
        lastRejected = key;
        ZimbraLog.extensions.warn("%s: stored settings %s not used: %s", JtZbrDocExtension.NAME, what, why);
        pendingAnomaly = new String[] { "settings_rejected", "stored settings " + what + " not used: " + why
            + ". They were not saved by jt-zbr-doc (for example written with ConfigureZimletRequest by a delegated administrator); "
            + "the last good settings stay in use. Check them and save the settings page again." };
    }

    /** Since when the settings cannot be read (0: they can). */
    static long failingSince() {
        return failingSince;
    }

    /** The anomaly accept() noted, once; recorded by the caller outside the Settings lock. */
    static synchronized String[] takePendingAnomaly() {
        String[] a = pendingAnomaly;
        pendingAnomaly = null;
        return a;
    }

    /** For tests: the last good copy (null when none). */
    static synchronized Settings cachedCopy() {
        return good;
    }

    /** For tests. */
    static synchronized void resetCache() {
        cached = null;
        good = null;
        cachedAt = 0;
        failingSince = 0;
        pendingAnomaly = null;
        lastRejected = "";
        lastBackup = null;
    }

    // ---------------------------------------------------------------- upgrade from unsigned settings (before 0.9.2)

    /** What the installer's upgrade step does with the settings stored in LDAP. */
    enum Upgrade {
        /** nothing stored */
        NONE,
        /** signed already: nothing to do */
        SIGNED,
        /** unsigned, the same as this server's local copy (saved here by the settings page or command line): sign */
        SIGN_MATCHES_LOCAL,
        /** unsigned, no local copy or a different one (saved on another server, or written by someone else): sign
         *  and list the document servers for the administrator to check */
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

    /** The stored settings as the extension reads them (normalized, secrets only as "hasSecret"), for a review. */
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
        attrs.put(Provisioning.A_zimbraZimletHandlerConfig, configXml(SettingsSig.sign(normalizedStored(stored)).toString()));
        prov.modifyAttrs(z, attrs);
    }

    /** A save based on settings that someone else has changed meanwhile. */
    static final class Stale extends Exception {
        private static final long serialVersionUID = 1L;

        Stale() {
            super("stale", null, false, false);
        }
    }

    /**
     * Reads the stored settings directly from LDAP (no cache). Stored settings that are not used (not signed, an older
     * or replaced revision, unreadable, not valid) give a copy of the last good settings with {@link #rejected} set, so
     * the settings page and the command line can save over them. Throws when LDAP cannot be read.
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
        if (stored == null && Files.isRegularFile(BACKUP)) {
            if (Files.size(BACKUP) > 1_000_000) {
                throw new IllegalStateException("settings copy too large: " + BACKUP);
            }
            stored = new JSONObject(new String(Files.readAllBytes(BACKUP), StandardCharsets.UTF_8));
            stored.remove(SettingsSig.FIELD);
        } else if (stored != null) {
            String why = rejection(stored);
            if (why != null) {   // not signed by jt-zbr-doc: show and change the last good settings instead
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

    /** Saves after checking that nobody saved since expectedRev was read (expectedRev < 0: no check). */
    static synchronized void save(Settings s, int expectedRev) throws Exception {
        Settings current = loadStrict();
        if (expectedRev >= 0 && current.rev() != expectedRev) {
            throw new Stale();
        }
        // above the revision used here and above what LDAP holds now (also rejected settings): never "older"
        int base = Math.max(current.rev(), current.storedRev >= 0 && current.storedRev < 1_000_000_000 ? current.storedRev : 0);
        s.json.put("rev", Math.max(base, floorRev()) + 1);
        Provisioning prov = Provisioning.getInstance();
        Zimlet z = prov.getZimlet(ADMIN_ZIMLET);
        if (z == null) {
            throw new IllegalStateException("admin zimlet not deployed");
        }
        Map<String, Object> attrs = new HashMap<>();
        attrs.put(Provisioning.A_zimbraZimletHandlerConfig, configXml(SettingsSig.sign(new JSONObject(s.json.toString())).toString()));
        prov.modifyAttrs(z, attrs);
        good = s;
        cached = s;
        cachedAt = System.currentTimeMillis();
        failingSince = 0;
        writeBackup(s.json.toString());
    }

    /** Settings with generation + 1: every access token issued so far becomes invalid. */
    Settings regenerated() throws JSONException {
        JSONObject j = new JSONObject(json.toString());
        j.put("generation", generation() + 1);
        return new Settings(j);
    }

    /** Which parts changed, for the audit log. Secrets only as "secret-changed:ID". */
    static String describe(Settings old, Settings next) throws JSONException {
        StringBuilder sb = new StringBuilder();
        JSONObject o = old.adminView();
        JSONObject n = next.adminView();
        for (String k : new String[] { "zimbraUrl", "strategy", "servers", "allowedFormats", "viewOnly", "maxSizeMB",
            "tokenTtlMin", "openIn", "zimbraDocs", "hideZimbraDocs", "generation" }) {
            if (!String.valueOf(o.opt(k)).equals(String.valueOf(n.opt(k)))) {
                sb.append(k).append(' ');
            }
        }
        for (Server s : next.servers) {
            Server p = old.server(s.id);
            if (!(p == null ? "" : p.secretEnc).equals(s.secretEnc)) {
                sb.append("secret-changed:").append(s.id).append(' ');
            }
        }
        return sb.length() == 0 ? "no change" : sb.toString().trim();
    }

    private static String configXml(String json) {
        return "<zimletConfig name=\"" + ADMIN_ZIMLET + "\" version=\"1\"><global><property name=\"settings\">"
            + xmlEscape(json) + "</property></global></zimletConfig>";
    }

    // ---------------------------------------------------------------- local backup

    static final Path BACKUP_DIR = Paths.get("/opt/zimbra/conf/jt-zbr-doc");
    static final Path BACKUP = BACKUP_DIR.resolve("settings.json");

    static void ensureDir() throws Exception {
        if (!Files.isDirectory(BACKUP_DIR)) {
            Files.createDirectories(BACKUP_DIR, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
        }
    }

    private static void writeBackup(String json) {
        try {
            ensureDir();
            Path tmp = Files.createTempFile(BACKUP_DIR, ".settings", ".tmp",
                PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
            Files.write(tmp, json.getBytes(StandardCharsets.UTF_8));
            Files.move(tmp, BACKUP, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            lastBackup = json;
        } catch (Exception e) {
            ZimbraLog.extensions.warn("%s: cannot write settings backup: %s", JtZbrDocExtension.NAME, e.toString());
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
            attrs.put(Provisioning.A_zimbraZimletHandlerConfig, configXml(j.toString()));
            prov.modifyAttrs(z, attrs);
            ZimbraLog.extensions.info("%s: settings restored from %s", JtZbrDocExtension.NAME, BACKUP);
            return j;
        } catch (Exception e) {
            ZimbraLog.extensions.warn("%s: cannot restore settings backup: %s", JtZbrDocExtension.NAME, e.toString());
            return null;
        }
    }

    static JSONObject parseConfig(String xml) throws Exception {
        if (xml == null || xml.isEmpty()) {
            return null;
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
                String t = p.getTextContent();
                return t == null || t.trim().isEmpty() ? null : new JSONObject(t);
            }
        }
        return null;
    }

    // ---------------------------------------------------------------- admin view / merge

    /** What the settings page sees: no secret material, only whether a secret is set. */
    JSONObject adminView() throws JSONException {
        JSONObject v = new JSONObject(json.toString());
        JSONArray a = v.getJSONArray("servers");
        for (int i = 0; i < a.length(); i++) {
            JSONObject s = a.getJSONObject(i);
            String enc = s.optString("secretEnc", "");
            s.remove("secretEnc");
            s.put("hasSecret", !enc.isEmpty());
        }
        return v;
    }

    /**
     * Validates settings sent by the settings page (or the command line). Per server, "secret" absent/null = keep the
     * stored one (only while the URL is unchanged), "" = remove, other string = set. A URL change drops the secret.
     * rev and generation are never taken from the input.
     */
    static Settings merge(Settings old, JSONObject incoming) {
        return new Settings(normalize(incoming, old, true));
    }

    /** Stored form → settings (for tests and the command line). */
    static Settings fromStored(JSONObject stored) {
        return new Settings(normalize(stored, null, false));
    }

    private static JSONObject normalize(JSONObject in, Settings old, boolean fromAdmin) {
        try {
            return normalize0(in, old, fromAdmin);
        } catch (JSONException e) {
            throw new IllegalArgumentException("json");
        }
    }

    private static JSONObject normalize0(JSONObject in, Settings old, boolean fromAdmin) throws JSONException {
        JSONObject out = new JSONObject();
        out.put("rev", fromAdmin ? (old == null ? 0 : old.rev()) : Math.max(0, in.optInt("rev", 0)));
        String zu;
        try {
            zu = zimbraUrl(in.optString("zimbraUrl", ""));
        } catch (IllegalArgumentException e) {
            if (fromAdmin) {
                throw e;
            }
            zu = "";   // stored by an older build (e.g. http): fall back to Zimbra's own public URL instead of failing
        }
        out.put("zimbraUrl", zu);

        // ---- servers
        JSONArray servers = new JSONArray();
        JSONArray inServers = in.optJSONArray("servers");
        if (in.has("servers") && inServers == null) {
            throw new IllegalArgumentException("servers");
        }
        Map<String, Boolean> ids = new LinkedHashMap<>();
        int defaults = 0;
        for (int i = 0; inServers != null && i < inServers.length(); i++) {
            if (i >= MAX_SERVERS) {
                throw new IllegalArgumentException("servers.count");
            }
            JSONObject s = inServers.optJSONObject(i);
            if (s == null) {
                throw new IllegalArgumentException("servers");
            }
            String id = s.optString("id", "");
            if (!ID.matcher(id).matches() || ids.containsKey(id)) {
                throw new IllegalArgumentException("servers.id");
            }
            ids.put(id, true);
            String name = s.optString("name", id).trim();
            if (name.isEmpty() || name.length() > 40 || CTRL.matcher(name).find()) {
                throw new IllegalArgumentException("servers.name");
            }
            String type = s.optString("type", "wopi");
            if (!Connectors.known(type)) {
                throw new IllegalArgumentException("servers.type");
            }
            Object rawKind = s.opt("kind");
            if (rawKind != null && rawKind != JSONObject.NULL && !(rawKind instanceof String)) {
                throw new IllegalArgumentException("servers.kind");
            }
            String kind = rawKind instanceof String ? (String) rawKind : "oxool";   // 0.1 settings: OxOOL only
            if (!KINDS.containsKey(kind) || !KINDS.get(kind)[0].equals(type)) {
                throw new IllegalArgumentException("servers.kind");
            }
            boolean enabled = bool(s, "enabled", true, "servers.enabled");
            boolean use = bool(s, "use", true, "servers.use");
            int maxDocs = intIn(s, "maxDocs", 0, 0, MAX_DOCS_LIMIT, "servers.maxDocs");
            JSONArray formats = null;
            Object rawF = s.opt("formats");
            if (rawF != null && rawF != JSONObject.NULL) {
                if (!(rawF instanceof JSONArray)) {
                    throw new IllegalArgumentException("servers.formats");
                }
                JSONArray inF = (JSONArray) rawF;
                if (inF.length() > MAX_FORMATS) {
                    throw new IllegalArgumentException("servers.formats");
                }
                Set<String> fs = new TreeSet<>();
                for (int k = 0; k < inF.length(); k++) {
                    String e = inF.optString(k, "").trim().toLowerCase(Locale.ROOT);
                    if (!Names.EXT.matcher(e).matches()) {
                        throw new IllegalArgumentException("servers.formats");
                    }
                    fs.add(e);
                }
                formats = new JSONArray(fs);
            }
            String url = serverUrl(s.optString("url", ""));
            JSONArray ips = new JSONArray();
            Set<String> seen = new LinkedHashSet<>();
            Object rawIps = s.opt("allowIps");
            if (rawIps != null && !(rawIps instanceof JSONArray)) {
                throw new IllegalArgumentException("servers.allowIps");
            }
            JSONArray inIps = (JSONArray) rawIps;
            for (int k = 0; inIps != null && k < inIps.length(); k++) {
                if (k >= MAX_IPS) {
                    throw new IllegalArgumentException("servers.allowIps.count");
                }
                String c;
                try {
                    c = Cidr.parse(inIps.optString(k, "")).toString();
                } catch (IllegalArgumentException e) {
                    throw new IllegalArgumentException("servers.allowIps");
                }
                if (seen.add(c)) {
                    ips.put(c);
                }
            }
            boolean def = s.optBoolean("default", false);
            if (def) {
                defaults++;
            }
            JSONObject o = new JSONObject().put("id", id).put("name", name).put("kind", kind).put("type", type).put("url", url)
                .put("allowIps", ips).put("enabled", enabled).put("maxDocs", maxDocs).put("use", use)
                .put("default", def && defaults == 1);
            if (formats != null) {
                o.put("formats", formats);
            }
            Server prev = old == null ? null : old.server(id);
            if (fromAdmin) {
                Object k = s.opt("secret");
                if (k instanceof String && !((String) k).isEmpty()) {
                    String secret = ((String) k).trim();
                    if (secret.length() > 500 || CTRL.matcher(secret).find()) {
                        throw new IllegalArgumentException("servers.secret");
                    }
                    try {
                        o.put("secretEnc", SecretBox.seal(secret, aad(id, url)));
                    } catch (Exception e) {
                        throw new IllegalArgumentException("servers.secret");
                    }
                } else if ((k == null || k == JSONObject.NULL) && prev != null && prev.url.equals(url) && !prev.secretEnc.isEmpty()) {
                    o.put("secretEnc", prev.secretEnc);
                }
            } else if (!s.optString("secretEnc", "").isEmpty()) {
                o.put("secretEnc", s.getString("secretEnc"));
            }
            servers.put(o);
        }
        if (servers.length() > 0) {
            Set<String> zo = zimbraOrigins(out.getString("zimbraUrl"));
            for (int i = 0; i < servers.length(); i++) {
                checkNotZimbra(servers.getJSONObject(i).getString("url"), zo);
            }
        }
        // ---- format table of 0.1 ("formatMap": extension -> server id): still checked, used only for the migration
        Map<String, String> legacyMap = new LinkedHashMap<>();
        Object rawFm = in.opt("formatMap");
        if (rawFm != null && rawFm != JSONObject.NULL && !(rawFm instanceof JSONObject)) {
            throw new IllegalArgumentException("formatMap");
        }
        JSONObject inFm = rawFm instanceof JSONObject ? (JSONObject) rawFm : null;
        if (inFm != null) {
            if (inFm.length() > MAX_FORMATS) {
                throw new IllegalArgumentException("formatMap.count");
            }
            for (String k : new TreeSet<>(keys(inFm))) {
                String ext = k.toLowerCase(Locale.ROOT);
                String sid = inFm.optString(k, "");
                if (!Names.EXT.matcher(ext).matches()) {
                    throw new IllegalArgumentException("formatMap.ext");
                }
                if (!ids.containsKey(sid)) {
                    if (fromAdmin) {
                        throw new IllegalArgumentException("formatMap.server");
                    }
                    continue;   // stored table pointing to a removed server: drop the entry
                }
                legacyMap.put(ext, sid);
            }
        }

        // ---- switching strategy; settings without one are 0.1 settings (default server + format table)
        Object rawSt = in.opt("strategy");
        String strategy;
        if (rawSt == null || rawSt == JSONObject.NULL) {
            if (servers.length() > 0 && defaults > 1 && fromAdmin) {
                throw new IllegalArgumentException("servers.default");
            }
            strategy = migrate(servers, legacyMap);
        } else {
            if (!(rawSt instanceof String) || !STRATEGIES.contains(rawSt)) {
                throw new IllegalArgumentException("strategy");
            }
            strategy = (String) rawSt;
        }
        if (fromAdmin && strategy.equals("fixed") && servers.length() > 1) {
            boolean any = false;
            for (int i = 0; i < servers.length(); i++) {
                JSONObject o = servers.getJSONObject(i);
                any |= o.getBoolean("enabled") && o.getBoolean("use");
            }
            if (!any) {
                throw new IllegalArgumentException("strategy.fixed");   // "fixed" with nothing to use
            }
        }
        int first = 0;   // for older builds (0.1 uses only the default server): the first enabled server
        for (int i = 0; i < servers.length(); i++) {
            if (servers.getJSONObject(i).getBoolean("enabled")) {
                first = i;
                break;
            }
        }
        for (int i = 0; i < servers.length(); i++) {
            servers.getJSONObject(i).put("default", i == first);
        }
        out.put("strategy", strategy);
        out.put("servers", servers);
        out.put("formatMap", new JSONObject());   // kept (empty) so that an older build can still read the settings

        // ---- allowed formats
        JSONArray af = new JSONArray();
        Object rawAf = in.opt("allowedFormats");
        if (rawAf != null && !(rawAf instanceof JSONArray)) {
            throw new IllegalArgumentException("allowedFormats");
        }
        JSONArray inAf = (JSONArray) rawAf;
        Set<String> exts = new TreeSet<>();
        for (int i = 0; inAf != null && i < inAf.length(); i++) {
            if (i >= MAX_FORMATS) {
                throw new IllegalArgumentException("allowedFormats.count");
            }
            String e = inAf.optString(i, "").trim().toLowerCase(Locale.ROOT);
            if (!Names.EXT.matcher(e).matches()) {
                throw new IllegalArgumentException("allowedFormats");
            }
            exts.add(e);
        }
        for (String e : exts) {
            af.put(e);
        }
        out.put("allowedFormats", af);

        out.put("viewOnly", bool(in, "viewOnly", false));
        out.put("maxSizeMB", range(in.optInt("maxSizeMB", 100), 1, 1024, "maxSizeMB"));
        out.put("tokenTtlMin", range(in.optInt("tokenTtlMin", 600), 5, 1440, "tokenTtlMin"));
        out.put("openIn", choice(in.optString("openIn", "tab"), "openIn", "tab", "window"));
        out.put("zimbraDocs", choice(in.optString("zimbraDocs", "offer"), "zimbraDocs", "offer", "yield"));
        // 0.9.3: absent = on (fresh installs and settings stored by 0.9.2 and older); a settings page that does not
        // know the field yet (cached by the browser over an upgrade) keeps the stored choice
        out.put("hideZimbraDocs", bool(in, "hideZimbraDocs", fromAdmin && old != null ? old.hideZimbraDocs() : true));
        out.put("generation", fromAdmin ? (old == null ? 1 : old.generation()) : Math.max(1, in.optInt("generation", 1)));
        return out;
    }

    /**
     * 0.1 settings -> strategy and server order (keeps what 0.1 did, plus failover):
     *  - no format table: "priority", the default server first; the other servers were never used, so they are
     *    stored disabled (an administrator enables them on purpose);
     *  - a format table: "format", servers named in the table first (each with its formats from the table), the
     *    default server after them with every format; servers neither default nor in the table disabled.
     * The array is reordered in place.
     */
    static String migrate(JSONArray servers, Map<String, String> formatMap) throws JSONException {
        if (servers.length() == 0) {
            return "priority";
        }
        int def = 0;
        for (int i = 0; i < servers.length(); i++) {
            if (servers.getJSONObject(i).optBoolean("default", false)) {
                def = i;
                break;
            }
        }
        List<JSONObject> mapped = new ArrayList<>(), rest = new ArrayList<>();
        JSONObject defObj = servers.getJSONObject(def);
        for (int i = 0; i < servers.length(); i++) {
            JSONObject o = servers.getJSONObject(i);
            if (i == def) {
                continue;
            }
            String id = o.getString("id");
            Set<String> mine = new TreeSet<>();
            for (Map.Entry<String, String> e : formatMap.entrySet()) {
                if (e.getValue().equals(id)) {
                    mine.add(e.getKey());
                }
            }
            if (mine.isEmpty()) {
                o.put("enabled", false);
                rest.add(o);
            } else {
                o.put("formats", new JSONArray(mine));
                mapped.add(o);
            }
        }
        defObj.remove("formats");
        List<JSONObject> order = new ArrayList<>();
        boolean table = !mapped.isEmpty();
        if (table) {
            order.addAll(mapped);
            order.add(defObj);
        } else {
            order.add(defObj);
        }
        order.addAll(rest);
        for (int i = 0; i < order.size(); i++) {
            servers.put(i, order.get(i));
        }
        return table ? "format" : "priority";
    }

    private static int intIn(JSONObject in, String k, int def, int min, int max, String field) {
        Object v = in.opt(k);
        if (v == null || v == JSONObject.NULL) {
            return def;
        }
        if (!(v instanceof Integer) && !(v instanceof Long)) {
            throw new IllegalArgumentException(field);
        }
        long n = ((Number) v).longValue();
        if (n < min || n > max) {
            throw new IllegalArgumentException(field);
        }
        return (int) n;
    }

    private static boolean bool(JSONObject in, String k, boolean def, String field) {
        Object v = in.opt(k);
        if (v == null || v == JSONObject.NULL) {
            return def;
        }
        if (v instanceof Boolean) {
            return (Boolean) v;
        }
        throw new IllegalArgumentException(field);
    }

    private static List<String> keys(JSONObject o) {
        List<String> l = new ArrayList<>();
        for (Iterator<?> it = o.keys(); it.hasNext();) {
            l.add((String) it.next());
        }
        return l;
    }

    private static boolean bool(JSONObject in, String k, boolean def) {
        Object v = in.opt(k);
        if (v == null || v == JSONObject.NULL) {
            return def;
        }
        if (v instanceof Boolean) {
            return (Boolean) v;
        }
        throw new IllegalArgumentException(k);
    }

    private static String choice(String v, String field, String... allowed) {
        for (String a : allowed) {
            if (a.equals(v)) {
                return v;
            }
        }
        throw new IllegalArgumentException(field);
    }

    private static int range(int v, int min, int max, String field) {
        if (v < min || v > max) {
            throw new IllegalArgumentException(field);
        }
        return v;
    }

    /**
     * Doc server URL: https only (the discovery document carries the proof keys and the address that receives the
     * users' access tokens, so it must not be readable or changeable on the way), a host, no user info, no query or
     * fragment; trailing slashes removed. http is refused with "servers.url_https".
     */
    static String serverUrl(String raw) {
        String url = raw == null ? "" : raw.trim().replaceAll("/+$", "");
        if (url.isEmpty() || url.length() > 300 || CTRL.matcher(url).find() || url.contains("\\") || url.contains(" ")) {
            throw new IllegalArgumentException("servers.url");
        }
        URI u;
        try {
            u = URI.create(url);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("servers.url");
        }
        String scheme = u.getScheme() == null ? "" : u.getScheme().toLowerCase(Locale.ROOT);
        if (scheme.equals("http")) {
            throw new IllegalArgumentException("servers.url_https");
        }
        if (!scheme.equals("https")) {
            throw new IllegalArgumentException("servers.url");
        }
        if (u.getHost() == null || u.getHost().isEmpty() || u.getRawUserInfo() != null || u.getRawQuery() != null
            || u.getRawFragment() != null || (u.getRawPath() != null && u.getRawPath().contains(".."))) {
            throw new IllegalArgumentException("servers.url");
        }
        return url;
    }

    /**
     * A document server must not share an origin with the Zimbra web client: its frame runs with allow-same-origin,
     * so a page of the document server on Zimbra's origin would have the user's Zimbra session.
     * Throws "servers.url_zimbra".
     */
    static void checkNotZimbra(String serverUrl, Set<String> zimbraOrigins) {
        String o;
        try {
            o = Discovery.origin(serverUrl);
        } catch (Exception e) {
            throw new IllegalArgumentException("servers.url");
        }
        if (zimbraOrigins.contains(o)) {
            throw new IllegalArgumentException("servers.url_zimbra");
        }
    }

    /** IPv4/IPv6 literals of a host name (as a browser would write them in a URL); empty on any failure. */
    static java.util.List<String> serverAddresses(String host) {
        java.util.List<String> out = new java.util.ArrayList<>();
        if (host == null || host.trim().isEmpty()) {
            return out;
        }
        try {
            for (java.net.InetAddress a : java.net.InetAddress.getAllByName(host.trim())) {
                String lit = a.getHostAddress();
                int pct = lit.indexOf('%');
                if (pct >= 0) {
                    lit = lit.substring(0, pct);
                }
                out.add(a instanceof java.net.Inet6Address ? "[" + Discovery.ipv6Short(a.getAddress()) + "]" : lit);
            }
        } catch (Exception e) {
            // no addresses: nothing to add
        }
        return out;
    }

    private static volatile Set<String> zimbraOriginsCache;
    private static volatile long zimbraOriginsAt;

    /**
     * Origins the Zimbra web client may be served from: the configured external URL, and from Zimbra's own
     * configuration the public service host name (global, per server, per domain) and every mailbox server's service
     * host name, each with the web client, proxy and admin ports (https and http). Without access to Zimbra's
     * configuration (unit tests) only the configured URL.
     */
    static Set<String> zimbraOrigins(String zimbraUrl) {
        Set<String> out = new LinkedHashSet<>();
        if (zimbraUrl != null && !zimbraUrl.isEmpty()) {
            try {
                out.add(Discovery.origin(zimbraUrl));
            } catch (Exception e) {
                // validated elsewhere
            }
        }
        Set<String> z = zimbraOriginsCache;
        if (z == null || System.currentTimeMillis() - zimbraOriginsAt > 10 * 60_000L) {
            z = new LinkedHashSet<>();
            try {
                Provisioning prov = Provisioning.getInstance();
                Set<String> hosts = new LinkedHashSet<>();
                Set<Integer> ports = new LinkedHashSet<>(java.util.List.of(443, 80));
                com.zimbra.cs.account.Config cf = prov.getConfig();
                hosts.add(cf.getAttr(Provisioning.A_zimbraPublicServiceHostname, ""));
                ports.add(cf.getIntAttr(Provisioning.A_zimbraPublicServicePort, 443));
                for (com.zimbra.cs.account.Server sv : prov.getAllServers()) {
                    String svh = sv.getAttr(Provisioning.A_zimbraServiceHostname, "");
                    hosts.add(svh);
                    hosts.add(sv.getAttr(Provisioning.A_zimbraPublicServiceHostname, ""));
                    // the server's own addresses as IP literals (a browser can reach the web client by IP as well)
                    for (String ipa : serverAddresses(svh)) {
                        hosts.add(ipa);
                    }
                    for (String a : new String[] { Provisioning.A_zimbraMailSSLPort, Provisioning.A_zimbraMailSSLProxyPort,
                        Provisioning.A_zimbraMailPort, Provisioning.A_zimbraMailProxyPort, Provisioning.A_zimbraAdminPort,
                        Provisioning.A_zimbraAdminProxyPort, Provisioning.A_zimbraPublicServicePort }) {
                        int v = sv.getIntAttr(a, -1);
                        if (v > 0) {
                            ports.add(v);
                        }
                    }
                }
                int n = 0;
                for (com.zimbra.cs.account.Domain d : prov.getAllDomains()) {
                    if (++n > 20000) {
                        break;
                    }
                    hosts.add(d.getAttr(Provisioning.A_zimbraPublicServiceHostname, ""));
                    for (String vh : d.getMultiAttr(Provisioning.A_zimbraVirtualHostname)) {
                        hosts.add(vh);   // virtual host names: the web client answers on them too
                    }
                    int v = d.getIntAttr(Provisioning.A_zimbraPublicServicePort, -1);
                    if (v > 0) {
                        ports.add(v);
                    }
                }
                for (String h : hosts) {
                    if (h == null || h.trim().isEmpty()) {
                        continue;
                    }
                    for (int port : ports) {
                        for (String scheme : new String[] { "https", "http" }) {
                            try {
                                z.add(Discovery.origin(scheme + "://" + h.trim() + ":" + port));
                            } catch (Exception e) {
                                // odd host name: skip
                            }
                        }
                    }
                }
                zimbraOriginsCache = z;
                zimbraOriginsAt = System.currentTimeMillis();
            } catch (Throwable t) {
                z = new LinkedHashSet<>();   // no Zimbra configuration available
            }
        }
        out.addAll(z);
        return out;
    }

    /** Zimbra's public URL: "" or an origin (https://host[:port]) without path, user info, query. */
    static String zimbraUrl(String raw) {
        String url = raw == null ? "" : raw.trim().replaceAll("/+$", "");
        if (url.isEmpty()) {
            return "";
        }
        if (url.length() > 200 || CTRL.matcher(url).find() || url.contains("\\") || url.contains(" ")) {
            throw new IllegalArgumentException("zimbraUrl");
        }
        URI u;
        try {
            u = URI.create(url);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("zimbraUrl");
        }
        String scheme = u.getScheme() == null ? "" : u.getScheme().toLowerCase(Locale.ROOT);
        // https only: the document server calls this address with the access token and the file content
        if (!scheme.equals("https") || u.getHost() == null || u.getHost().isEmpty()
            || u.getRawUserInfo() != null || u.getRawQuery() != null || u.getRawFragment() != null
            || (u.getRawPath() != null && !u.getRawPath().isEmpty())) {
            throw new IllegalArgumentException("zimbraUrl");
        }
        return scheme + "://" + u.getHost().toLowerCase(Locale.ROOT) + (u.getPort() > 0 ? ":" + u.getPort() : "");
    }

    static String aad(String id, String url) {
        return "jt-zbr-doc|" + id + "|" + url;
    }

    private static String xmlEscape(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }
}
