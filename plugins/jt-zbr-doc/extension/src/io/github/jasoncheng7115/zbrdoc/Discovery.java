package io.github.jasoncheng7115.zbrdoc;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.PublicKey;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;

import org.json.JSONArray;
import org.json.JSONObject;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

/**
 * WOPI discovery of a doc server: which formats it can view / edit (urlsrc per extension) and its proof keys.
 * Fetched only from the configured URL: no redirects, 10 s timeouts, at most 5 MB, link-local / multicast /
 * unspecified addresses refused. Kept in memory only (never written to the settings): 1 hour, a failure 30 seconds.
 */
final class Discovery {

    static final int MAX_BYTES = 5 * 1024 * 1024;
    static final int TIMEOUT_MS = 10_000;
    private static final long TTL_MS = 3600_000L;
    private static final long FAIL_TTL_MS = 30_000L;
    private static final long PROOF_REFRESH_MS = 60_000L;

    private static final Map<String, Info> CACHE = new ConcurrentHashMap<>();

    private Discovery() {
    }

    static final class Info {
        /** ext → urlsrc (placeholders removed) */
        final Map<String, String> view, edit;
        final PublicKey key, oldKey;
        final String product, version, error;
        /**
         * Code family, from the urlsrc paths only: "eo" (Euro-Office / ONLYOFFICE: /hosting/wopi/), "lool" (LibreOffice
         * Online: OxOOL, Collabora Online), "" (unknown or mixed). Shown in the console and used for the kind-mismatch
         * warning only; it never relaxes a check (the editor's behaviour follows the configured kind).
         */
        final String family;
        final long fetched;
        /**
         * "convert" actions (Euro-Office / NCODS: convert-and-edit): ext → target ext, ext → urlsrc. Used only by
         * {@link Convert}; never for viewing or editing.
         */
        final Map<String, String> convTarget, convUrl;

        Info(Map<String, String> view, Map<String, String> edit, PublicKey key, PublicKey oldKey, String product, String version,
            String error, long fetched) {
            this(view, edit, key, oldKey, product, version, family(view, edit), error, fetched);
        }

        Info(Map<String, String> view, Map<String, String> edit, PublicKey key, PublicKey oldKey, String product, String version,
            String family, String error, long fetched) {
            this(view, edit, key, oldKey, product, version, family, error, fetched, new TreeMap<>(), new TreeMap<>());
        }

        Info(Map<String, String> view, Map<String, String> edit, PublicKey key, PublicKey oldKey, String product, String version,
            String family, String error, long fetched, Map<String, String> convTarget, Map<String, String> convUrl) {
            this.convTarget = Collections.unmodifiableMap(convTarget);
            this.convUrl = Collections.unmodifiableMap(convUrl);
            this.family = family == null ? "" : family;
            this.view = Collections.unmodifiableMap(view);
            this.edit = Collections.unmodifiableMap(edit);
            this.key = key;
            this.oldKey = oldKey;
            this.product = product;
            this.version = version;
            this.error = error;
            this.fetched = fetched;
        }

        static Info failed(String error) {
            return new Info(new TreeMap<>(), new TreeMap<>(), null, null, "", "", error, System.currentTimeMillis());
        }

        boolean ok() {
            return error == null;
        }

        boolean canView(String ext) {
            return view.containsKey(ext) || edit.containsKey(ext);
        }

        boolean canEdit(String ext) {
            return edit.containsKey(ext);
        }

        /** urlsrc for the mode: view prefers a view action and falls back to edit (opened read-only). */
        String urlsrc(String ext, boolean editMode) {
            if (editMode) {
                return edit.get(ext);
            }
            String v = view.get(ext);
            return v != null ? v : edit.get(ext);
        }

        /** Console status: {ok, product, version, family, view:[ext], edit:[ext], proofKey, proofKeyOld, lastError, checked}. */
        JSONObject status() throws org.json.JSONException {
            JSONArray v = new JSONArray();
            for (String e : union()) {
                v.put(e);
            }
            JSONArray ed = new JSONArray();
            for (String e : edit.keySet()) {
                ed.put(e);
            }
            return new JSONObject().put("ok", ok()).put("product", product).put("version", version).put("family", family)
                .put("view", v).put("edit", ed).put("convert", new JSONObject(convTarget))
                .put("proofKey", key != null).put("proofKeyOld", oldKey != null)
                .put("lastError", error == null ? JSONObject.NULL : error).put("checked", fetched);
        }

        java.util.Set<String> union() {
            java.util.Set<String> s = new java.util.TreeSet<>(view.keySet());
            s.addAll(edit.keySet());
            return s;
        }
    }

    /** Cached discovery of a configured server (fetched on first use or after expiry). */
    static Info get(Settings.Server s) {
        String k = s.id + "|" + s.url;
        Info i = CACHE.get(k);
        long now = System.currentTimeMillis();
        if (i != null && now - i.fetched < (i.ok() ? TTL_MS : FAIL_TTL_MS)) {
            return i;
        }
        synchronized (k.intern()) {
            i = CACHE.get(k);
            if (i != null && System.currentTimeMillis() - i.fetched < (i.ok() ? TTL_MS : FAIL_TTL_MS)) {
                return i;
            }
            Info f = fetch(s.url);
            if (!f.ok() && i != null && i.ok() && now - i.fetched < 4 * TTL_MS) {
                return i;   // keep a good copy a while when the server is briefly unreachable
            }
            CACHE.put(k, f);
            return f;
        }
    }

    static final long REFRESH_SKIP_MS = 5_000L;

    /**
     * Fetch again now (a health probe found the server reachable again); stored when it worked. Under the same
     * per-server lock as {@link #get}, and skipped when a good copy was fetched in the last few seconds: an open that is
     * fetching the same discovery at this moment is not duplicated.
     */
    static void refresh(Settings.Server s) {
        String k = s.id + "|" + s.url;
        synchronized (k.intern()) {
            Info i = CACHE.get(k);
            if (i != null && i.ok() && System.currentTimeMillis() - i.fetched < REFRESH_SKIP_MS) {
                return;
            }
            Info f = fetch(s.url);
            if (f.ok()) {
                CACHE.put(k, f);
            }
        }
    }

    /** For tests: put a discovery result into the cache. */
    static void put(Settings.Server s, Info i) {
        CACHE.put(s.id + "|" + s.url, i);
    }

    /** The cached discovery of a server, whatever its age, without fetching; null when there is none. */
    static Info peek(Settings.Server s) {
        return CACHE.get(s.id + "|" + s.url);
    }

    /** After a proof failure: fetch again (keys may have been rotated), at most once a minute. */
    static Info refreshForProof(Settings.Server s) {
        String k = s.id + "|" + s.url;
        synchronized (k.intern()) {
            Info i = CACHE.get(k);
            if (i != null && System.currentTimeMillis() - i.fetched < PROOF_REFRESH_MS) {
                return i;
            }
            Info f = fetch(s.url);
            if (f.ok()) {
                CACHE.put(k, f);
                return f;
            }
            return i == null ? f : i;
        }
    }

    static void clear() {
        CACHE.clear();
    }

    /** Uncached fetch (the console's "test connection" uses this). Never throws. */
    static Info fetch(String serverUrl) {
        long now = System.currentTimeMillis();
        if (serverUrl == null || !serverUrl.toLowerCase(Locale.ROOT).startsWith("https://")) {
            return Info.failed("https");   // an http entry from an older settings version: fail closed
        }
        try {
            Settings.checkNotZimbra(serverUrl, Settings.zimbraOrigins(Settings.get().zimbraUrl()));
        } catch (IllegalArgumentException e) {
            return Info.failed("zimbra_origin");   // never frame Zimbra itself with allow-same-origin
        }
        byte[] xml;
        try {
            xml = httpGet(serverUrl + "/hosting/discovery", MAX_BYTES);
        } catch (IOException e) {
            return Info.failed(e.getMessage() == null ? "io" : e.getMessage());
        } catch (Exception e) {
            return Info.failed("io");
        }
        Info parsed;
        try {
            parsed = parse(xml, now);
        } catch (Exception e) {
            return Info.failed("parse");
        }
        String bad = foreignOrigin(parsed, serverUrl);
        if (bad != null) {
            return Info.failed("origin");   // the browser would post the access token there
        }
        String product = "", version = "";
        try {
            JSONObject c = new JSONObject(new String(httpGet(serverUrl + "/hosting/capabilities", 65536), StandardCharsets.UTF_8));
            product = Anomalies.clean(c.optString("productName", ""), 80);
            version = Anomalies.clean(c.optString("productVersion", ""), 40);
        } catch (Exception e) {
            // optional
        }
        return new Info(new TreeMap<>(parsed.view), new TreeMap<>(parsed.edit), parsed.key, parsed.oldKey, product, version,
            parsed.family, parsed.error, now, new TreeMap<>(parsed.convTarget), new TreeMap<>(parsed.convUrl));
    }

    /** Parses a discovery document (no DTDs, no external entities). */
    static Info parse(byte[] xml, long now) throws Exception {
        DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
        f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        f.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
        f.setFeature("http://xml.org/sax/features/external-general-entities", false);
        f.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
        f.setExpandEntityReferences(false);
        f.setXIncludeAware(false);
        f.setNamespaceAware(false);
        Document d = f.newDocumentBuilder().parse(new ByteArrayInputStream(xml));
        Map<String, String> view = new TreeMap<>(), edit = new TreeMap<>(), convT = new TreeMap<>(), convU = new TreeMap<>();
        NodeList actions = d.getElementsByTagName("action");
        for (int i = 0; i < actions.getLength(); i++) {
            Element a = (Element) actions.item(i);
            String name = a.getAttribute("name");
            String ext = a.getAttribute("ext").toLowerCase(Locale.ROOT);
            String src = cleanUrlsrc(a.getAttribute("urlsrc"));
            if (!Names.EXT.matcher(ext).matches() || src == null) {
                continue;
            }
            if (name.equals("edit")) {
                edit.putIfAbsent(ext, src);
            } else if (name.equals("view")) {
                view.putIfAbsent(ext, src);
            } else if (name.equals("convert")) {
                String to = a.getAttribute("targetext").toLowerCase(Locale.ROOT);
                if (Names.EXT.matcher(to).matches() && !convT.containsKey(ext)) {
                    convT.put(ext, to);
                    convU.put(ext, src);
                }
            }
        }
        PublicKey key = null, old = null;
        NodeList pk = d.getElementsByTagName("proof-key");
        if (pk.getLength() > 0) {
            Element p = (Element) pk.item(0);
            key = Proof.key(p.getAttribute("modulus"), p.getAttribute("exponent"));
            old = Proof.key(p.getAttribute("oldmodulus"), p.getAttribute("oldexponent"));
        }
        String error = view.isEmpty() && edit.isEmpty() ? "no_formats" : null;
        return new Info(view, edit, key, old, "", "", family(view, edit), error, now, convT, convU);
    }

    /**
     * urlsrc without the optional placeholders ("&lt;ui=UI_LLCC&amp;&gt;"); only http(s) without user info,
     * otherwise null.
     */
    static String cleanUrlsrc(String raw) {
        if (raw == null || raw.isEmpty() || raw.length() > 2000) {
            return null;
        }
        String s = raw.replaceAll("<[^>]*>", "").trim();
        try {
            URI u = URI.create(s);
            String scheme = u.getScheme() == null ? "" : u.getScheme().toLowerCase(Locale.ROOT);
            if (!(scheme.equals("https") || scheme.equals("http")) || u.getHost() == null || u.getRawUserInfo() != null
                || u.getRawFragment() != null) {
                return null;
            }
        } catch (Exception e) {
            return null;
        }
        return s;
    }

    /**
     * Code family of a discovery's view and edit urlsrc paths: "eo" when every one is under /hosting/wopi/
     * (Euro-Office, ONLYOFFICE, Nextcloud Office Document Server), "lool" when every one is under /browser/,
     * /loleaflet/ or /oxool/ (LibreOffice Online: OxOOL, Collabora Online), otherwise "".
     */
    static String family(Map<String, String> view, Map<String, String> edit) {
        String fam = null;
        for (Map<String, String> m : List.of(view, edit)) {
            for (String src : m.values()) {
                String path;
                try {
                    path = URI.create(src).getRawPath();
                } catch (Exception e) {
                    return "";
                }
                path = path == null ? "" : path.toLowerCase(Locale.ROOT);
                String f = path.startsWith("/hosting/wopi/") ? "eo"
                    : path.startsWith("/browser/") || path.startsWith("/loleaflet/") || path.startsWith("/oxool/") ? "lool" : "";
                if (f.isEmpty() || fam != null && !fam.equals(f)) {
                    return "";
                }
                fam = f;
            }
        }
        return fam == null ? "" : fam;
    }

    /** The JDK reports a certificate for another host name as a plain IOException ("HTTPS hostname wrong ..."). */
    static boolean tlsName(IOException e) {
        String m = String.valueOf(e.getMessage());
        return m.contains("HTTPS hostname wrong") || m.contains("hostname") && m.contains("certificate");
    }

    static String origin(String url) {
        URI u = URI.create(url);
        String scheme = u.getScheme().toLowerCase(Locale.ROOT);
        int port = u.getPort();
        boolean dflt = port < 0 || (scheme.equals("https") && port == 443) || (scheme.equals("http") && port == 80);
        return scheme + "://" + hostKey(u.getHost()) + (dflt ? "" : ":" + port);
    }

    /**
     * Host part in one canonical form for origin comparisons: lower case; an IPv6 literal "[...]" in the short RFC 5952
     * form (2001:db8::5), whatever way it was written, so "[2001:0db8:0:0:0:0:0:5]" and "[2001:db8::5]" compare equal.
     */
    static String hostKey(String host) {
        if (host == null || host.isEmpty()) {
            throw new IllegalArgumentException("host");   // never let two host-less URLs compare equal
        }
        String h = host.toLowerCase(Locale.ROOT);
        if (h.startsWith("[") && h.endsWith("]")) {
            try {
                java.net.InetAddress a = java.net.InetAddress.getByName(h.substring(1, h.length() - 1));   // a literal: no DNS
                if (a instanceof java.net.Inet6Address) {
                    return "[" + ipv6Short(a.getAddress()) + "]";
                }
            } catch (Exception e) {
                return h;
            }
        }
        return h;
    }

    /** RFC 5952 text of 16 IPv6 address bytes: no leading zeros, the longest run (2+) of zero groups as "::". */
    static String ipv6Short(byte[] b) {
        int[] g = new int[8];
        for (int i = 0; i < 8; i++) {
            g[i] = ((b[2 * i] & 0xff) << 8) | (b[2 * i + 1] & 0xff);
        }
        int bestStart = -1, bestLen = 0;
        for (int i = 0; i < 8; ) {
            if (g[i] != 0) {
                i++;
                continue;
            }
            int j = i;
            while (j < 8 && g[j] == 0) {
                j++;
            }
            if (j - i > bestLen && j - i >= 2) {
                bestStart = i;
                bestLen = j - i;
            }
            i = j;
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 8; i++) {
            if (i == bestStart) {
                sb.append(i == 0 ? "::" : ":");
                i += bestLen - 1;
                continue;
            }
            sb.append(Integer.toHexString(g[i]));
            if (i < 7) {
                sb.append(':');
            }
        }
        return sb.toString();
    }

    /**
     * The first urlsrc (view or edit) whose origin differs from the configured server URL, or null when all match.
     * The host page posts the access token to urlsrc and allows only its origin in the CSP, so a discovery document
     * must never be able to send the token anywhere else.
     */
    static String foreignOrigin(Info i, String serverUrl) {
        String want;
        try {
            want = origin(serverUrl);
        } catch (Exception e) {
            return serverUrl;
        }
        for (Map<String, String> m : List.of(i.view, i.edit, i.convUrl)) {
            for (String src : m.values()) {
                String o;
                try {
                    o = origin(src);
                } catch (Exception e) {
                    return src;
                }
                if (!o.equals(want)) {
                    return src;
                }
            }
        }
        return null;
    }

    /** GET with no redirects, timeouts and a size limit. IOException message = short error code. */
    static byte[] httpGet(String url, int max) throws IOException {
        return httpGet(url, max, TIMEOUT_MS);
    }

    /** GET with the given connect and read timeout (the health probe uses a short one). */
    static byte[] httpGet(String url, int max, int timeoutMs) throws IOException {
        return http(url, null, max, timeoutMs);
    }

    /**
     * GET (form null) or POST of an application/x-www-form-urlencoded body, with the same rules: no proxy, no
     * redirects, strict host name check, no link-local/any/multicast address, timeouts, size limit.
     */
    static byte[] http(String url, byte[] form, int max, int timeoutMs) throws IOException {
        return http(url, form, max, timeoutMs, 3 * timeoutMs);
    }

    /** As above; totalMs: the whole call (connect, send, read) must end within it. */
    static byte[] http(String url, byte[] form, int max, int timeoutMs, int totalMs) throws IOException {
        long callDeadline = System.currentTimeMillis() + Math.max(1, totalMs);
        URI u;
        try {
            u = URI.create(url);
        } catch (IllegalArgumentException e) {
            throw new IOException("url");
        }
        String scheme = u.getScheme() == null ? "" : u.getScheme().toLowerCase(Locale.ROOT);
        if (!(scheme.equals("http") || scheme.equals("https")) || u.getHost() == null || u.getRawUserInfo() != null) {
            throw new IOException("url");
        }
        InetAddress[] addrs;
        try {
            addrs = InetAddress.getAllByName(u.getHost());
        } catch (Exception e) {
            throw new IOException("dns");
        }
        for (InetAddress a : addrs) {
            if (a.isLinkLocalAddress() || a.isAnyLocalAddress() || a.isMulticastAddress()) {
                throw new IOException("address");
            }
        }
        HttpURLConnection c;
        try {
            c = (HttpURLConnection) u.toURL().openConnection(java.net.Proxy.NO_PROXY);
        } catch (Exception e) {
            throw new IOException("url");
        }
        if (c instanceof javax.net.ssl.HttpsURLConnection) {
            // the JDK checks the certificate's host name first and asks this verifier only on a mismatch; Zimbra's
            // global verifier accepts mismatches by default (ssl_allow_mismatched_certs), so refuse them here: a
            // certificate for another name must never be able to serve discovery (proof keys, editor URLs)
            ((javax.net.ssl.HttpsURLConnection) c).setHostnameVerifier((h, sess) -> false);
        }
        c.setInstanceFollowRedirects(false);
        c.setConnectTimeout(timeoutMs);
        c.setReadTimeout(timeoutMs);
        c.setUseCaches(false);
        c.setRequestProperty("User-Agent", "jt-zbr-doc");
        try {
            if (form != null) {
                c.setRequestMethod("POST");
                c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
                c.setDoOutput(true);
                c.setFixedLengthStreamingMode(form.length);
                try (java.io.OutputStream out = c.getOutputStream()) {
                    out.write(form);
                } catch (javax.net.ssl.SSLException e) {
                    throw new IOException("tls");
                } catch (java.net.SocketTimeoutException e) {
                    throw new IOException("timeout");
                } catch (IOException e) {
                    throw new IOException(tlsName(e) ? "tls" : "connect");
                }
            }
            int code;
            try {
                code = c.getResponseCode();
            } catch (javax.net.ssl.SSLException e) {
                throw new IOException("tls");
            } catch (java.net.SocketTimeoutException e) {
                throw new IOException("timeout");
            } catch (IOException e) {
                throw new IOException(tlsName(e) ? "tls" : "connect");
            }
            if (code >= 300 && code < 400) {
                throw new IOException("redirect");
            }
            if (code != 200) {
                throw new IOException("http_" + code);
            }
            long len = c.getContentLengthLong();
            if (len > max) {
                throw new IOException("too_large");
            }
            try (InputStream in = c.getInputStream()) {
                java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
                byte[] buf = new byte[16384];
                int n;
                long deadline = callDeadline;
                while ((n = in.read(buf)) != -1) {
                    if (bos.size() + n > max) {
                        throw new IOException("too_large");
                    }
                    if (System.currentTimeMillis() > deadline) {
                        throw new IOException("timeout");
                    }
                    bos.write(buf, 0, n);
                }
                return bos.toByteArray();
            } catch (java.net.SocketTimeoutException e) {
                throw new IOException("timeout");
            }
        } finally {
            c.disconnect();
        }
    }
}
