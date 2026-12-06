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
 * <pre>
 * { "servers":  [ {"id","name","type":"openai","url":".../v1","keyEnc"} ],
 *   "allowExternal": false,
 *   "features": { "verdict"|"summary"|"reply": {"enabled","server","model","maxTokens","timeoutSec","external","cos":[]} },
 *   "limits":   { "perUserDaily", "maxConcurrent", "maxInputChars", "threadMessages" } }
 * </pre>
 */
final class Settings {

    static final String ADMIN_ZIMLET = "jt_zbr_ai_admin";
    static final String USER_ZIMLET = "jt_zbr_ai";
    static final String[] FEATURES = { "verdict", "summary", "reply", "translate" };

    private static final long CACHE_MS = 60_000;
    private static final Pattern ID = Pattern.compile("^[a-z0-9][a-z0-9-]{0,19}$");
    private static final Pattern MODEL = Pattern.compile("^[A-Za-z0-9._:/@+\\-]{1,100}$");
    private static final Pattern COS = Pattern.compile("^[A-Za-z0-9._\\-]{1,64}$");
    private static final Pattern CTRL = Pattern.compile("[\\p{Cntrl}<>\"]");

    private static volatile Settings cached;
    private static volatile long cachedAt;

    final JSONObject json;

    private Settings(JSONObject json) {
        this.json = json;
    }

    // ---------------------------------------------------------------- typed views

    static final class Server {
        final String id, name, url;
        final String key;            // plain API key, or null
        final boolean keyUnreadable; // stored but cannot be decrypted

        Server(String id, String name, String url, String key, boolean keyUnreadable) {
            this.id = id;
            this.name = name;
            this.url = url;
            this.key = key;
            this.keyUnreadable = keyUnreadable;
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
            try {
                Provisioning prov = Provisioning.getInstance();
                Zimlet z = prov.getZimlet(ADMIN_ZIMLET);
                if (z != null) {
                    prov.reload(z);   // other mailbox servers may have saved meanwhile
                    stored = parseConfig(z.getAttr(Provisioning.A_zimbraZimletHandlerConfig, null));
                    if (stored == null) {
                        stored = restoreBackup(prov, z);
                    }
                }
            } catch (Exception e) {
                com.zimbra.common.util.ZimbraLog.extensions.warn("%s: cannot read settings: %s", JtZbrAiExtension.NAME, e.getMessage());
            }
            Settings fresh;
            try {
                fresh = new Settings(normalize(stored == null ? new JSONObject() : stored, null, false));
            } catch (IllegalArgumentException e) {
                com.zimbra.common.util.ZimbraLog.extensions.warn("%s: stored settings invalid (%s), using defaults", JtZbrAiExtension.NAME, e.getMessage());
                fresh = new Settings(normalize(new JSONObject(), null, false));
            }
            cached = fresh;
            cachedAt = System.currentTimeMillis();
            return fresh;
        }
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
     * Reads the stored settings directly from LDAP, without the cache and without writing anything.
     * Throws when they cannot be read or are invalid (a caller must not then overwrite them with defaults).
     */
    static Settings loadStrict() throws Exception {
        Provisioning prov = Provisioning.getInstance();
        Zimlet z = prov.getZimlet(ADMIN_ZIMLET);
        if (z == null) {
            throw new IllegalStateException("the settings page (zimlet " + ADMIN_ZIMLET + ") is not deployed");
        }
        prov.reload(z);
        JSONObject stored = parseConfig(z.getAttr(Provisioning.A_zimbraZimletHandlerConfig, null));
        if (stored == null && Files.isRegularFile(BACKUP)) {   // not restored into LDAP yet: start from the copy
            if (Files.size(BACKUP) > 1_000_000) {
                throw new IllegalStateException("settings copy too large: " + BACKUP);
            }
            stored = new JSONObject(new String(Files.readAllBytes(BACKUP), StandardCharsets.UTF_8));
        }
        try {
            return new Settings(normalize(stored == null ? new JSONObject() : stored, null, false));
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException("stored settings are invalid (" + e.getMessage() + "); fix them in the Administration Console");
        }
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
        s.json.put("rev", current.rev() + 1);
        save(s);
    }

    static synchronized void save(Settings s) throws Exception {
        Provisioning prov = Provisioning.getInstance();
        Zimlet z = prov.getZimlet(ADMIN_ZIMLET);
        if (z == null) {
            throw new IllegalStateException("admin zimlet not deployed");
        }
        String xml = "<zimletConfig name=\"" + ADMIN_ZIMLET + "\" version=\"1\"><global><property name=\"settings\">"
            + xmlEscape(s.json.toString()) + "</property></global></zimletConfig>";
        Map<String, Object> attrs = new HashMap<>();
        attrs.put(Provisioning.A_zimbraZimletHandlerConfig, xml);
        prov.modifyAttrs(z, attrs);
        cached = s;
        cachedAt = System.currentTimeMillis();
        writeBackup(s.json.toString());
    }

    /** Which parts changed, for the audit log. Key material is reported only as "key changed". */
    static String describe(Settings old, Settings next) throws JSONException {
        StringBuilder sb = new StringBuilder();
        JSONObject o = old.adminView();
        JSONObject n = next.adminView();
        for (String k : new String[] { "servers", "allowExternal", "features", "history", "limits" }) {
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
        } catch (Exception e) {
            com.zimbra.common.util.ZimbraLog.extensions.warn("%s: cannot write settings backup: %s", JtZbrAiExtension.NAME, e.toString());
        }
    }

    private static JSONObject restoreBackup(Provisioning prov, Zimlet z) {
        try {
            if (!Files.isRegularFile(BACKUP) || Files.size(BACKUP) > 1_000_000) {
                return null;
            }
            JSONObject j = new JSONObject(new String(Files.readAllBytes(BACKUP), StandardCharsets.UTF_8));
            normalize(j, null, false);   // must still be valid
            String xml = "<zimletConfig name=\"" + ADMIN_ZIMLET + "\" version=\"1\"><global><property name=\"settings\">"
                + xmlEscape(j.toString()) + "</property></global></zimletConfig>";
            Map<String, Object> attrs = new HashMap<>();
            attrs.put(Provisioning.A_zimbraZimletHandlerConfig, xml);
            prov.modifyAttrs(z, attrs);
            com.zimbra.common.util.ZimbraLog.extensions.info("%s: settings restored from %s", JtZbrAiExtension.NAME, BACKUP);
            return j;
        } catch (Exception e) {
            com.zimbra.common.util.ZimbraLog.extensions.warn("%s: cannot restore settings backup: %s", JtZbrAiExtension.NAME, e.toString());
            return null;
        }
    }

    private static JSONObject parseConfig(String xml) throws Exception {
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
                return new JSONObject(p.getTextContent());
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
        for (String name : FEATURES) {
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
