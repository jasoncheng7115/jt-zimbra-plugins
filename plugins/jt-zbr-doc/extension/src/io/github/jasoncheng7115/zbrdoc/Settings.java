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
 * { "rev": 1, "zimbraUrl": "https://mail.example.com",
 *   "servers": [ {"id","name","type":"wopi","url","allowIps":["192.0.2.10/32"],"default":true[,"secretEnc"]} ],
 *   "formatMap": {"odt": "oxool1"}, "allowedFormats": [],          (empty: DEFAULT_FORMATS)
 *   "viewOnly": false, "maxSizeMB": 100, "tokenTtlMin": 600, "openIn": "tab", "zimbraDocs": "offer",
 *   "generation": 1 }
 * </pre>
 *
 * Cached 60 seconds; on expiry the zimlet entry is reloaded from LDAP, so a save on another mailbox server takes
 * effect here within a minute. Every save is also written to /opt/zimbra/conf/jt-zbr-doc/settings.json (0600),
 * because undeploying the zimlet deletes its LDAP config; an empty config is restored from that copy.
 */
final class Settings {

    static final String ADMIN_ZIMLET = "jt_zbr_doc_admin";
    static final String USER_ZIMLET = "jt_zbr_doc";

    static final int MAX_SERVERS = 10;
    static final int MAX_IPS = 50;
    static final int MAX_FORMATS = 300;
    private static final long CACHE_MS = 60_000;
    static final Pattern ID = Pattern.compile("^[a-z0-9][a-z0-9-]{0,19}$");
    private static final Pattern CTRL = Pattern.compile("[\\p{Cntrl}<>\"]");

    private static volatile Settings cached;
    private static volatile long cachedAt;

    final JSONObject json;
    private final List<Server> servers;
    private final Map<String, String> formatMap;
    private final Set<String> allowedFormats;

    private Settings(JSONObject json) {
        this.json = json;
        List<Server> list = new ArrayList<>();
        Map<String, String> fm = new LinkedHashMap<>();
        Set<String> af = new LinkedHashSet<>();
        try {
            JSONArray a = json.getJSONArray("servers");
            for (int i = 0; i < a.length(); i++) {
                list.add(new Server(a.getJSONObject(i)));
            }
            JSONObject m = json.getJSONObject("formatMap");
            for (Iterator<?> it = m.keys(); it.hasNext();) {
                String k = (String) it.next();
                fm.put(k, m.getString(k));
            }
            JSONArray f = json.getJSONArray("allowedFormats");
            for (int i = 0; i < f.length(); i++) {
                af.add(f.getString(i));
            }
        } catch (JSONException e) {
            throw new IllegalArgumentException("json");
        }
        this.servers = Collections.unmodifiableList(list);
        this.formatMap = Collections.unmodifiableMap(fm);
        this.allowedFormats = Collections.unmodifiableSet(af);
    }

    // ---------------------------------------------------------------- typed views

    static final class Server {
        final String id, name, type, url, secretEnc;
        final boolean isDefault;
        final List<Cidr> allow;
        final List<String> allowIps;

        Server(JSONObject s) throws JSONException {
            this.id = s.getString("id");
            this.name = s.optString("name", id);
            this.type = s.optString("type", "wopi");
            this.url = s.getString("url");
            this.isDefault = s.optBoolean("default", false);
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

    Server defaultServer() {
        for (Server s : servers) {
            if (s.isDefault) {
                return s;
            }
        }
        return null;
    }

    /** The server a format goes to: the format table, otherwise the default server. Never a fallback to another one. */
    Server serverFor(String ext) {
        String id = formatMap.get(ext);
        return id != null ? server(id) : defaultServer();
    }

    Map<String, String> formatMap() {
        return formatMap;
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

    int generation() {
        return json.optInt("generation", 1);
    }

    String zimbraUrl() {
        return json.optString("zimbraUrl", "");
    }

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
            try {
                Provisioning prov = Provisioning.getInstance();
                Zimlet z = prov.getZimlet(ADMIN_ZIMLET);
                if (z != null) {
                    prov.reload(z);   // another mailbox server may have saved meanwhile
                    stored = parseConfig(z.getAttr(Provisioning.A_zimbraZimletHandlerConfig, null));
                    if (stored == null) {
                        stored = restoreBackup(prov, z);
                    }
                }
            } catch (Exception e) {
                ZimbraLog.extensions.warn("%s: cannot read settings: %s", JtZbrDocExtension.NAME, e.getMessage());
            }
            Settings fresh;
            try {
                fresh = new Settings(normalize(stored == null ? new JSONObject() : stored, null, false));
            } catch (IllegalArgumentException e) {
                ZimbraLog.extensions.warn("%s: stored settings invalid (%s), using defaults (no doc server)", JtZbrDocExtension.NAME,
                    e.getMessage());
                fresh = new Settings(normalize(new JSONObject(), null, false));
            }
            cached = fresh;
            cachedAt = System.currentTimeMillis();
            return fresh;
        }
    }

    /** A save based on settings that someone else has changed meanwhile. */
    static final class Stale extends Exception {
        private static final long serialVersionUID = 1L;

        Stale() {
            super("stale", null, false, false);
        }
    }

    /** Reads the stored settings directly from LDAP (no cache). Throws when they cannot be read or are invalid. */
    static Settings loadStrict() throws Exception {
        Provisioning prov = Provisioning.getInstance();
        Zimlet z = prov.getZimlet(ADMIN_ZIMLET);
        if (z == null) {
            throw new IllegalStateException("the settings page (zimlet " + ADMIN_ZIMLET + ") is not deployed");
        }
        prov.reload(z);
        JSONObject stored = parseConfig(z.getAttr(Provisioning.A_zimbraZimletHandlerConfig, null));
        if (stored == null && Files.isRegularFile(BACKUP)) {
            if (Files.size(BACKUP) > 1_000_000) {
                throw new IllegalStateException("settings copy too large: " + BACKUP);
            }
            stored = new JSONObject(new String(Files.readAllBytes(BACKUP), StandardCharsets.UTF_8));
        }
        try {
            return new Settings(normalize(stored == null ? new JSONObject() : stored, null, false));
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException("stored settings are invalid (" + e.getMessage() + ")");
        }
    }

    /** Saves after checking that nobody saved since expectedRev was read (expectedRev < 0: no check). */
    static synchronized void save(Settings s, int expectedRev) throws Exception {
        Settings current = loadStrict();
        if (expectedRev >= 0 && current.rev() != expectedRev) {
            throw new Stale();
        }
        s.json.put("rev", current.rev() + 1);
        Provisioning prov = Provisioning.getInstance();
        Zimlet z = prov.getZimlet(ADMIN_ZIMLET);
        if (z == null) {
            throw new IllegalStateException("admin zimlet not deployed");
        }
        Map<String, Object> attrs = new HashMap<>();
        attrs.put(Provisioning.A_zimbraZimletHandlerConfig, configXml(s.json.toString()));
        prov.modifyAttrs(z, attrs);
        cached = s;
        cachedAt = System.currentTimeMillis();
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
        for (String k : new String[] { "zimbraUrl", "servers", "formatMap", "allowedFormats", "viewOnly", "maxSizeMB",
            "tokenTtlMin", "openIn", "zimbraDocs", "generation" }) {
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
        } catch (Exception e) {
            ZimbraLog.extensions.warn("%s: cannot write settings backup: %s", JtZbrDocExtension.NAME, e.toString());
        }
    }

    private static JSONObject restoreBackup(Provisioning prov, Zimlet z) {
        try {
            if (!Files.isRegularFile(BACKUP) || Files.size(BACKUP) > 1_000_000) {
                return null;
            }
            JSONObject j = new JSONObject(new String(Files.readAllBytes(BACKUP), StandardCharsets.UTF_8));
            normalize(j, null, false);   // must still be valid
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
            JSONObject o = new JSONObject().put("id", id).put("name", name).put("type", type).put("url", url)
                .put("allowIps", ips).put("default", def && defaults == 1);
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
        if (servers.length() > 0 && defaults != 1) {
            if (fromAdmin) {
                throw new IllegalArgumentException("servers.default");
            }
            if (defaults == 0) {
                servers.getJSONObject(0).put("default", true);
            }
        }
        out.put("servers", servers);

        // ---- format table: extension → existing server id
        JSONObject fm = new JSONObject();
        Object rawFm = in.opt("formatMap");
        if (rawFm != null && !(rawFm instanceof JSONObject)) {
            throw new IllegalArgumentException("formatMap");
        }
        JSONObject inFm = (JSONObject) rawFm;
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
                fm.put(ext, sid);
            }
        }
        out.put("formatMap", fm);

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
        out.put("generation", fromAdmin ? (old == null ? 1 : old.generation()) : Math.max(1, in.optInt("generation", 1)));
        return out;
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
