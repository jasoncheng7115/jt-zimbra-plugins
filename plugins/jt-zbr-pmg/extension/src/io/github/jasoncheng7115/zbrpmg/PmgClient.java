package io.github.jasoncheng7115.zbrpmg;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.KeyStore;
import java.security.SecureRandom;
import java.security.cert.Certificate;
import java.security.cert.CertificateException;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

import javax.net.ssl.HostnameVerifier;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSession;
import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509TrustManager;

import org.json.JSONArray;
import org.json.JSONObject;

import com.zimbra.common.util.ZimbraLog;

/**
 * Everything the Zimbra side does with the PMG host.
 *
 * 1. jt-zbr-pmg API (:8008), mutual TLS: this server presents its own client key (generated on
 *    this host, pinned on PMG by fingerprint); PMG's certificate is verified against the JVM truststore
 *    or, for a self-signed / company-CA certificate, the trust anchor the installer saved after checking
 *    the fingerprint printed by the PMG installer — plus the host name in both cases. Used only to obtain a quser ticket or a
 *    one-time browser SSO code for the logged-in account, and to rotate our own key.
 * 2. PMG's own REST API (:8006) with that user's quser ticket — quarantine count, welcome/block
 *    lists — so the integration never has more rights than the user has in PMG.
 * 3. Automatic yearly key rotation: {@code rotateDaysBefore} days before the client certificate
 *    expires, a new key pair is generated here and registered through the current (still valid)
 *    key; PMG keeps the old key for a short overlap. No CA, no manual renewal.
 */
final class PmgClient {

    private static final String ALIAS = "jt-zbr-pmg";
    private static final long TICKET_CACHE_MS = 60L * 60 * 1000;        // PMG tickets live 2 h
    private static final long ROTATE_RETRY_MS = 6L * 60 * 60 * 1000;

    private static volatile SSLContext ctx;
    private static volatile String ctxStamp = "";
    private static volatile long certNotAfter;
    private static volatile long lastRotateAttempt;
    static final TicketCache TICKETS = new TicketCache(5000);

    private PmgClient() {
    }

    // ------------------------------------------------------------------ high level

    /** One-time code for the browser SSO URL. */
    static String ssoCode(Config cfg, String email, String lang) throws Exception {
        JSONObject req = new JSONObject().put("email", email);
        if (!lang.isEmpty()) {
            req.put("lang", lang);
        }
        String code = api(cfg, "/sso", req).optString("code", "");
        if (!code.matches("[0-9a-f]{64}")) {
            throw new IOException("bad code from PMG");
        }
        return code;
    }

    /** Spam-quarantine items for the user received since {@code since} (epoch seconds). */
    static int quarantineCount(Config cfg, String email, long since) throws Exception {
        long now = System.currentTimeMillis() / 1000;
        JSONObject res = rest(cfg, email, "GET", "/quarantine/spam?starttime=" + since + "&endtime=" + (now + 60), null);
        JSONArray data = res.optJSONArray("data");
        return data == null ? 0 : data.length();
    }

    /** Adds a sender to the user's own PMG welcomelist ("welcome") or blocklist ("block"). */
    static void addToList(Config cfg, String email, String verb, String sender) throws Exception {
        String list = "block".equals(verb) ? "blocklist" : "welcomelist";
        rest(cfg, email, "POST", "/quarantine/" + list, "address=" + URLEncoder.encode(sender, "UTF-8"));
    }

    /** Removes a sender from the user's own PMG welcomelist ("unwelcome") or blocklist ("unblock"). */
    static void removeFromList(Config cfg, String email, String verb, String sender) throws Exception {
        String list = "unblock".equals(verb) ? "blocklist" : "welcomelist";
        // PMG: DELETE /quarantine/<list> with the address as a parameter (not in the path)
        rest(cfg, email, "DELETE", "/quarantine/" + list + "?address=" + URLEncoder.encode(sender, "UTF-8"), null);
    }

    /**
     * Where a sender and its domain ("*@domain") are in the user's own lists: "welcome", "block" or "none" each.
     * Only the answer leaves this method, never the lists themselves. PMG keeps an address in one list at most.
     */
    static JSONObject listStatus(Config cfg, String email, String sender) throws Exception {
        int at = sender.lastIndexOf('@');
        String domain = at > 0 ? "*" + sender.substring(at) : null;
        String s = "none", d = "none";
        for (String list : new String[] { "welcomelist", "blocklist" }) {
            JSONArray data = rest(cfg, email, "GET", "/quarantine/" + list, null).optJSONArray("data");
            for (int i = 0; data != null && i < data.length(); i++) {
                JSONObject o = data.optJSONObject(i);
                String a = o == null ? "" : o.optString("address", "").toLowerCase(java.util.Locale.ROOT);
                String which = "welcomelist".equals(list) ? "welcome" : "block";
                if (a.equals(sender)) {
                    s = which;
                }
                if (domain != null && a.equals(domain)) {
                    d = which;
                }
            }
        }
        return new JSONObject().put("ok", true).put("sender", s).put("domain", d);
    }

    /**
     * For the zimlets: the IP addresses PMG delivers mail from (pmg.relays, else the host of pmg.api.url, resolved),
     * the PMG sign-out URL on the SSO port and PMG's spam score thresholds. Nothing secret: all of it is visible to the
     * user anyway (the score and what PMG did with the mail). The same for every user: the part that needs DNS and LDAP
     * is kept for a minute and looked up by one thread at a time, so page loads cannot pile up behind a slow name server.
     */
    static JSONObject info(Config cfg) throws Exception {
        JSONObject out = new JSONObject(INFO.get(cfg.id, () -> infoBase(cfg), INFO_WAIT_MS));
        JSONObject levels = spamLevels(cfg);
        if (levels != null && levels.length() > 0) {
            out.put("spam", levels);
        }
        return out;
    }

    private static final OneFlight<String> INFO = new OneFlight<>();
    private static final long INFO_MS = 60_000, INFO_FAIL_MS = 10_000, INFO_WAIT_MS = 5000;

    private static OneFlight.Loaded<String> infoBase(Config cfg) throws Exception {
        boolean complete = true;
        JSONArray ips = new JSONArray();
        java.util.Set<String> seen = new java.util.LinkedHashSet<>();
        String hosts = cfg.relays.isEmpty() ? hostOf(cfg.apiUrl) : cfg.relays;
        for (String h : hosts.split("[\\s,]+")) {
            if (!h.matches("[A-Za-z0-9.:\\-]{1,253}")) {
                continue;
            }
            try {
                for (java.net.InetAddress a : java.net.InetAddress.getAllByName(h)) {
                    seen.add(a.getHostAddress().toLowerCase(Locale.ROOT).replaceAll("%.*$", ""));
                }
            } catch (Exception e) {
                complete = false;
                ZimbraLog.extensions.warn("%s: cannot resolve the PMG relay host %s: %s", JtZbrPmgExtension.NAME, h, e.getMessage());
            }
        }
        for (String ip : seen) {
            ips.put(ip);
        }
        // the Zimbra servers that write the trusted Received headers: this mailbox server (LMTP delivery) and every
        // MTA server (they receive the mail from PMG); zimbra.hosts in config.properties adds or replaces names
        JSONArray hostNames = new JSONArray();
        java.util.Set<String> hn = new java.util.LinkedHashSet<>();
        try {
            com.zimbra.cs.account.Provisioning prov = com.zimbra.cs.account.Provisioning.getInstance();
            java.util.List<com.zimbra.cs.account.Server> servers = new ArrayList<>();
            servers.add(prov.getLocalServer());
            servers.addAll(prov.getAllServers("mta"));
            for (com.zimbra.cs.account.Server sv : servers) {
                hn.add(sv.getName().toLowerCase(Locale.ROOT));
                for (String h : sv.getMultiAttr(com.zimbra.cs.account.Provisioning.A_zimbraServiceHostname)) {
                    hn.add(h.toLowerCase(Locale.ROOT));
                }
            }
        } catch (Exception e) {
            complete = false;
            ZimbraLog.extensions.warn("%s: cannot list the Zimbra servers: %s", JtZbrPmgExtension.NAME, e.getMessage());
        }
        for (String h : (cfg.zimbraHosts + "," + cfg.zimbraRelays).split("[\\s,]+")) {
            if (h.matches("[A-Za-z0-9.\\-]{1,253}") && !h.matches("[0-9.]+")) {
                hn.add(h.toLowerCase(Locale.ROOT));
            }
        }
        // trusted upstream Zimbra MTAs: their addresses
        JSONArray zr = new JSONArray();
        java.util.Set<String> zrs = new java.util.LinkedHashSet<>();
        for (String h : cfg.zimbraRelays.split("[\\s,]+")) {
            if (!h.matches("[A-Za-z0-9.:\\-]{1,253}")) {
                continue;
            }
            try {
                for (java.net.InetAddress a : java.net.InetAddress.getAllByName(h)) {
                    zrs.add(a.getHostAddress().toLowerCase(Locale.ROOT).replaceAll("%.*$", ""));
                }
            } catch (Exception e) {
                complete = false;
                ZimbraLog.extensions.warn("%s: cannot resolve the upstream Zimbra relay %s: %s", JtZbrPmgExtension.NAME, h, e.getMessage());
            }
        }
        for (String ip : zrs) {
            zr.put(ip);
        }
        JSONArray ports = new JSONArray();
        for (String pt : cfg.amavisPorts.split("[\\s,]+")) {
            if (pt.matches("[0-9]{1,5}")) {
                ports.put(pt);
            }
        }
        for (String h : hn) {
            if (h.matches("[a-z0-9.\\-]{1,253}")) {
                hostNames.put(h);
            }
        }
        String sso = cfg.ssoBaseUrl;
        String logout = sso.matches("https://[A-Za-z0-9.\\-]+(:\\d+)?/sso") ? sso.substring(0, sso.length() - 4) + "/logout" : "";
        JSONObject out = new JSONObject().put("relays", ips).put("hosts", hostNames).put("zrelays", zr).put("amavisPorts", ports)
                .put("logout", logout).put("version", JtZbrPmgExtension.version());
        return new OneFlight.Loaded<>(out.toString(), complete ? INFO_MS : INFO_FAIL_MS);   // a failed lookup: soon again
    }

    private static final long SPAM_CACHE_MS = 10L * 60 * 1000;
    private static final long SPAM_FAIL_MS = 5L * 60 * 1000;
    private static volatile Object[] spamCache;   // {JSONObject or null, valid until}
    private static final java.util.concurrent.atomic.AtomicBoolean spamRefreshing = new java.util.concurrent.atomic.AtomicBoolean();

    /**
     * PMG's spam score thresholds for the verdict bar: {"mark","quarantine","block"} with the levels PMG's own rules use
     * (a key is missing when PMG has no such rule), or null when they are not known (PMG unreachable, or a PMG-side
     * jt-zbr-pmg older than 1.0.1). Cached for 10 minutes (a failure for 5). One thread asks PMG; requests meanwhile get
     * the previous value (null before the first answer) instead of waiting: no lock is held during the PMG call.
     */
    static JSONObject spamLevels(Config cfg) {
        Object[] c = spamCache;
        long now = System.currentTimeMillis();
        if (c != null && now < (Long) c[1]) {
            return (JSONObject) c[0];
        }
        if (!spamRefreshing.compareAndSet(false, true)) {
            return c == null ? null : (JSONObject) c[0];
        }
        JSONObject out = null;
        try {
            JSONObject res = api(cfg, "/spamlevels", new JSONObject());
            out = new JSONObject();
            for (String k : new String[] { "mark", "quarantine", "block" }) {
                Object v = res.opt(k);
                if (v instanceof Number) {
                    double d = ((Number) v).doubleValue();
                    if (d >= 0 && d <= 999 && d == Math.floor(d)) {
                        out.put(k, (int) d);
                    }
                }
            }
        } catch (Exception | StackOverflowError e) {
            ZimbraLog.extensions.info("%s: PMG spam levels not available (the verdict bar uses PMG's defaults): %s",
                    JtZbrPmgExtension.NAME, e.getMessage());
            out = null;
        } finally {
            if (out == null && c != null && c[0] != null) {
                out = (JSONObject) c[0];   // PMG not reachable now: keep the last levels it gave, ask again later
                spamCache = new Object[] { out, System.currentTimeMillis() + SPAM_FAIL_MS };
            } else {
                spamCache = new Object[] { out, System.currentTimeMillis() + (out != null ? SPAM_CACHE_MS : SPAM_FAIL_MS) };
            }
            spamRefreshing.set(false);
        }
        return out;
    }

    private static String hostOf(String url) {
        try {
            return new URL(url).getHost();
        } catch (Exception e) {
            return "";
        }
    }

    // ------------------------------------------------------------------ jt-zbr-pmg API (mTLS)

    private static JSONObject api(Config cfg, String path, JSONObject req) throws Exception {
        maybeRotate(cfg);
        return apiRaw(cfg, path, req);
    }

    private static JSONObject apiRaw(Config cfg, String path, JSONObject req) throws Exception {
        byte[] body = req.toString().getBytes(StandardCharsets.UTF_8);
        Object[] r = http(cfg, cfg.apiUrl + path, "POST", "application/json", body, null);
        int status = (Integer) r[0];
        JSONObject res = parse((String) r[1], status);
        if (status != 200 || !res.optBoolean("ok", false)) {
            String error = res.optString("error", "?");
            forget(error, req.optString("email", ""));
            throw new IOException("jt-zbr-pmg API " + path + " → HTTP " + status + ": " + error);
        }
        return res;
    }

    /** PMG no longer accepts this server, or the domain of this account: its kept tickets are not used any more. */
    static void forget(String error, String email) {
        if (error.equals("client not enrolled")) {
            TICKETS.clear();
        } else if (!email.isEmpty() && (error.equals("domain not bound") || error.equals("domain not allowed"))) {
            TICKETS.dropDomain(email);
        }
    }

    // ------------------------------------------------------------------ PMG REST API (user ticket)

    private static JSONObject rest(Config cfg, String email, String method, String path, String form) throws Exception {
        for (int attempt = 0; attempt < 2; attempt++) {
            Object[] t = ticket(cfg, email, attempt > 0);
            Map<String, String> hdr = new ConcurrentHashMap<>();
            hdr.put("Cookie", "PMGAuthCookie=" + URLEncoder.encode((String) t[0], "UTF-8"));
            if (!"GET".equals(method)) {
                hdr.put("CSRFPreventionToken", (String) t[1]);
            }
            byte[] body = form == null ? null : form.getBytes(StandardCharsets.UTF_8);
            Object[] r = http(cfg, cfg.restUrl + path, method, "application/x-www-form-urlencoded", body, hdr);
            int status = (Integer) r[0];
            if (status == 401 && attempt == 0) {
                continue;   // ticket no longer valid → mint a fresh one once
            }
            JSONObject res = parse((String) r[1], status);
            if (status != 200) {
                throw new IOException("PMG REST " + path + " → HTTP " + status + ": "
                        + res.optString("message", res.optString("errors", "?")).trim());
            }
            return res;
        }
        throw new IOException("PMG REST " + path + " → unauthorized");
    }

    private static Object[] ticket(Config cfg, String email, boolean fresh) throws Exception {
        long gen = TICKETS.begin(cfg.id + "|" + keyStamp(cfg));   // other settings or another client key: all dropped
        Object[] t = fresh ? null : TICKETS.get(email, System.currentTimeMillis());
        if (t != null) {
            return t;
        }
        JSONObject res = api(cfg, "/ticket", new JSONObject().put("email", email));
        String ticket = res.optString("ticket", "");
        String csrf = res.optString("csrf", "");
        if (!ticket.startsWith("PMG:") || csrf.isEmpty()) {
            throw new IOException("bad ticket from PMG");
        }
        t = new Object[] { ticket, csrf, System.currentTimeMillis() + TICKET_CACHE_MS };
        TICKETS.put(gen, email, t);
        return t;
    }

    // ------------------------------------------------------------------ HTTP / TLS

    // ------------------------------------------------------------------ Administration Console (read only)

    /** PMG's read-only status for this server (POST /api/v1/status, PMG side 1.1.0 or later). No key rotation here. */
    static JSONObject status(Config cfg) throws Exception {
        return apiRaw(cfg, "/status", new JSONObject());
    }

    /** Old PMG side without /status: is the API reachable with our key at all (read only, rate-limited on PMG). */
    static JSONObject spamLevelsRaw(Config cfg) throws Exception {
        return apiRaw(cfg, "/spamlevels", new JSONObject());
    }

    /** GET url over TLS with the same trust as every other call; returns the HTTP status (no body). */
    static int probe(Config cfg, String url) throws Exception {
        return (Integer) http(cfg, url, "GET", null, null, null)[0];
    }

    /** This server's client certificate (the current key), or an exception when the key store cannot be read. */
    static X509Certificate clientCert(Config cfg) throws Exception {
        char[] pw = readPassword(cfg.clientPasswordFile);
        KeyStore ks = KeyStore.getInstance("PKCS12");
        try (InputStream in = new FileInputStream(cfg.clientKeystore)) {
            ks.load(in, pw);
        }
        X509Certificate cert = (X509Certificate) ks.getCertificate(ALIAS);
        if (cert == null) {
            throw new IOException("no '" + ALIAS + "' entry in " + cfg.clientKeystore);
        }
        return cert;
    }

    /** When the last automatic key rotation was tried (0: not since mailboxd started). */
    static long lastRotateAttempt() {
        return lastRotateAttempt;
    }

    /** A short code for what went wrong when calling PMG, for the console (never the raw message). */
    static String errorCode(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof javax.net.ssl.SSLHandshakeException || t instanceof CertificateException
                    || t instanceof javax.net.ssl.SSLPeerUnverifiedException) {
                return "tls";
            }
            if (t instanceof java.net.UnknownHostException) {
                return "unknown_host";
            }
            if (t instanceof java.net.SocketTimeoutException) {
                return "timeout";
            }
            if (t instanceof java.net.ConnectException || t instanceof java.net.NoRouteToHostException) {
                return "refused";
            }
            if (t instanceof java.io.FileNotFoundException || t instanceof java.security.KeyStoreException
                    || t instanceof java.security.UnrecoverableKeyException) {
                return "client_key";
            }
            if (t instanceof javax.net.ssl.SSLException || t instanceof java.net.SocketException) {
                return "tls_closed";   // PMG closed the connection: usually this address is not in its allow list
            }
        }
        String m = String.valueOf(e.getMessage());
        if (m.contains("client not enrolled")) {
            return "not_enrolled";
        }
        java.util.regex.Matcher hm = java.util.regex.Pattern.compile("HTTP (\\d{3})").matcher(m);
        if (hm.find()) {
            return "http_" + hm.group(1);
        }
        if (m.contains("non-JSON")) {
            return "not_json";
        }
        return "error";
    }

    /** total time of one request to PMG: the connect timeout plus the timeout, for everything together */
    static long deadlineMs(Config cfg) {
        return Math.min(cfg.timeoutMs, 5000) + (long) cfg.timeoutMs;
    }

    /** @return {status, body} */
    static Object[] http(Config cfg, String u, String method, String ctype, byte[] body,
            Map<String, String> headers) throws Exception {
        URL url = new URL(u);
        HttpsURLConnection conn = (HttpsURLConnection) url.openConnection();
        conn.setSSLSocketFactory(context(cfg).getSocketFactory());
        conn.setHostnameVerifier(new SanVerifier(url.getHost()));
        conn.setConnectTimeout(Math.min(cfg.timeoutMs, 5000));
        conn.setReadTimeout(cfg.timeoutMs);
        conn.setUseCaches(false);
        conn.setInstanceFollowRedirects(false);
        conn.setRequestMethod(method);
        if (headers != null) {
            for (Map.Entry<String, String> h : headers.entrySet()) {
                conn.setRequestProperty(h.getKey(), h.getValue());
            }
        }
        return bounded(conn, deadlineMs(cfg), () -> {
            if (body != null) {
                conn.setDoOutput(true);
                conn.setRequestProperty("Content-Type", ctype);
                conn.setFixedLengthStreamingMode(body.length);
                try (OutputStream os = conn.getOutputStream()) {
                    os.write(body);
                }
            }
            int status = conn.getResponseCode();
            InputStream in = status < 400 ? conn.getInputStream() : conn.getErrorStream();
            String text = in == null ? "" : new String(readLimited(in, 1 << 20, deadlineMs(cfg)), StandardCharsets.UTF_8);
            return new Object[] { status, text };
        });
    }

    private static final java.util.concurrent.ScheduledExecutorService WATCHDOG =
        java.util.concurrent.Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "jt-zbr-pmg-deadline");
            t.setDaemon(true);
            return t;
        });

    /**
     * Runs one request on conn within ms milliseconds as a whole (connection, TLS, request, status line, headers and
     * body): when the time is up the connection is closed, whatever call waits on it fails, and the result is a
     * timeout. The read timeout alone only limits each single read. The connection is closed afterwards in any case.
     */
    static <T> T bounded(java.net.HttpURLConnection conn, long ms, java.util.concurrent.Callable<T> request) throws Exception {
        java.util.concurrent.atomic.AtomicBoolean fired = new java.util.concurrent.atomic.AtomicBoolean();
        java.util.concurrent.ScheduledFuture<?> kill = WATCHDOG.schedule(() -> {
            fired.set(true);
            conn.disconnect();
        }, ms, TimeUnit.MILLISECONDS);
        try {
            return request.call();
        } catch (Exception e) {
            if (fired.get()) {
                java.net.SocketTimeoutException t = new java.net.SocketTimeoutException("request took longer than " + ms + " ms");
                t.initCause(e);
                throw t;
            }
            throw e;
        } finally {
            kill.cancel(false);
            conn.disconnect();   // also after a reply that was too large or too slow: the connection is not reused
        }
    }

    private static JSONObject parse(String text, int status) throws IOException {
        try {
            return new JSONObject(text);
        } catch (Exception | StackOverflowError e) {   // org.json parses recursively
            throw new IOException("HTTP " + status + ", non-JSON reply");
        }
    }

    /** Changes whenever the client key, its password or the trust anchor is replaced. */
    private static String keyStamp(Config cfg) {
        return cfg.clientKeystore + "@" + new File(cfg.clientKeystore).lastModified() + "|"
                + new File(cfg.clientPasswordFile).lastModified() + "|"
                + cfg.pmgTlsAnchor + "@" + new File(cfg.pmgTlsAnchor).lastModified();
    }

    private static SSLContext context(Config cfg) throws Exception {
        String stamp = keyStamp(cfg);
        SSLContext c = ctx;
        if (c != null && stamp.equals(ctxStamp)) {
            return c;
        }
        synchronized (PmgClient.class) {
            if (ctx != null && stamp.equals(ctxStamp)) {
                return ctx;
            }
            char[] pw = readPassword(cfg.clientPasswordFile);
            KeyStore ks = KeyStore.getInstance("PKCS12");
            try (InputStream in = new FileInputStream(cfg.clientKeystore)) {
                ks.load(in, pw);
            }
            X509Certificate cert = (X509Certificate) ks.getCertificate(ALIAS);
            if (cert == null) {
                throw new IOException("no '" + ALIAS + "' entry in " + cfg.clientKeystore);
            }
            KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
            kmf.init(ks, pw);
            // Server certificate: the JVM truststore, or else the trust anchor the installer saved for this PMG
            // (self-signed certificate or company CA, verified against the fingerprint printed on PMG).
            // The host-name check (SanVerifier) applies in both cases, except for a pinned self-signed anchor.
            // TLS 1.3 context: offers TLS 1.3 and 1.2 only (older versions are disabled by the JDK as well)
            SSLContext n = SSLContext.getInstance("TLSv1.3");
            n.init(kmf.getKeyManagers(), new TrustManager[] { trustManager(cfg) }, null);
            ctx = n;
            ctxStamp = stamp;
            certNotAfter = cert.getNotAfter().getTime();
            ZimbraLog.extensions.info("%s: client key loaded (%s, expires %s)", JtZbrPmgExtension.NAME,
                    cfg.clientKeystore, cert.getNotAfter());
            return n;
        }
    }

    private static X509TrustManager x509(TrustManagerFactory tmf) {
        for (TrustManager t : tmf.getTrustManagers()) {
            if (t instanceof X509TrustManager) {
                return (X509TrustManager) t;
            }
        }
        throw new IllegalStateException("no X509TrustManager");
    }

    /** DER of the saved trust anchor certificate(s); a peer presenting exactly one of them is pinned. */
    private static volatile List<byte[]> anchorDer = java.util.Collections.emptyList();

    /** JVM default trust first; if that fails, the saved PMG trust anchor (if any). */
    private static X509TrustManager trustManager(Config cfg) throws Exception {
        TrustManagerFactory def = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        def.init((KeyStore) null);
        final X509TrustManager jvm = x509(def);
        X509TrustManager anchorTm = null;
        File af = new File(cfg.pmgTlsAnchor);
        if (af.isFile()) {
            KeyStore ts = KeyStore.getInstance(KeyStore.getDefaultType());
            ts.load(null, null);
            int i = 0;
            List<byte[]> der = new java.util.ArrayList<>();
            try (InputStream in = new FileInputStream(af)) {
                for (Certificate c : CertificateFactory.getInstance("X.509").generateCertificates(in)) {
                    ts.setCertificateEntry("pmg-anchor-" + (i++), c);
                    der.add(c.getEncoded());
                }
            }
            anchorDer = der;
            if (i > 0) {
                TrustManagerFactory a = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
                a.init(ts);
                anchorTm = x509(a);
                ZimbraLog.extensions.info("%s: PMG trust anchor loaded (%s, %d certificate(s))", JtZbrPmgExtension.NAME, af, i);
            }
        }
        final X509TrustManager anchor = anchorTm;
        return new X509TrustManager() {
            @Override
            public void checkClientTrusted(X509Certificate[] chain, String authType) throws CertificateException {
                throw new CertificateException("not a server");
            }

            @Override
            public void checkServerTrusted(X509Certificate[] chain, String authType) throws CertificateException {
                try {
                    jvm.checkServerTrusted(chain, authType);
                } catch (CertificateException e) {
                    if (anchor == null) {
                        throw e;
                    }
                    anchor.checkServerTrusted(chain, authType);
                }
            }

            @Override
            public X509Certificate[] getAcceptedIssuers() {
                return jvm.getAcceptedIssuers();
            }
        };
    }

    // ------------------------------------------------------------------ key rotation

    private static void maybeRotate(Config cfg) throws Exception {
        context(cfg);   // loads certNotAfter
        long left = certNotAfter - System.currentTimeMillis();
        if (left > TimeUnit.DAYS.toMillis(cfg.rotateDaysBefore)) {
            return;
        }
        if (System.currentTimeMillis() - lastRotateAttempt < ROTATE_RETRY_MS) {
            return;
        }
        synchronized (PmgClient.class) {
            if (System.currentTimeMillis() - lastRotateAttempt < ROTATE_RETRY_MS) {
                return;
            }
            lastRotateAttempt = System.currentTimeMillis();
            try {
                rotate(cfg);
            } catch (Exception e) {
                ZimbraLog.extensions.warn("%s: client key rotation failed (%d days left): %s", JtZbrPmgExtension.NAME,
                        left / 86400000L, e.getMessage());
            }
        }
    }

    private static void rotate(Config cfg) throws Exception {
        Path ks = new File(cfg.clientKeystore).toPath();
        Path pass = new File(cfg.clientPasswordFile).toPath();
        Path newKs = ks.resolveSibling(ks.getFileName() + ".new");
        Path newPass = pass.resolveSibling(pass.getFileName() + ".new");
        Files.deleteIfExists(newKs);
        generateKeystore(cfg, newKs, newPass);

        // Register the new public certificate using the CURRENT key.
        KeyStore k = KeyStore.getInstance("PKCS12");
        try (InputStream in = Files.newInputStream(newKs)) {
            k.load(in, readPassword(newPass.toString()));
        }
        Certificate cert = k.getCertificate(ALIAS);
        String pem = "-----BEGIN CERTIFICATE-----\n"
                + Base64.getMimeEncoder(64, "\n".getBytes(StandardCharsets.US_ASCII)).encodeToString(cert.getEncoded())
                + "\n-----END CERTIFICATE-----\n";
        apiRaw(cfg, "/rotate", new JSONObject().put("cert", pem));

        // the previous key stays as .prev (owner only, like the current one)
        for (Path src : new Path[] { ks, pass }) {
            Path prev = src.resolveSibling(src.getFileName() + ".prev");
            Files.deleteIfExists(prev);
            Files.createFile(prev, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
            Files.write(prev, Files.readAllBytes(src));   // into the file just created 0600 (no window with other modes)
        }
        Files.move(newPass, pass, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        Files.move(newKs, ks, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        ctxStamp = "";   // force reload
        context(cfg);
        ZimbraLog.extensions.info("%s: client key rotated; new certificate expires %s", JtZbrPmgExtension.NAME,
                ((X509Certificate) cert).getNotAfter());
    }

    /** New EC P-256 key + self-signed certificate via the JDK's keytool; the password never appears on a command line. */
    static void generateKeystore(Config cfg, Path keystore, Path passFile) throws Exception {
        byte[] rnd = new byte[24];
        new SecureRandom().nextBytes(rnd);
        StringBuilder hex = new StringBuilder();
        for (byte b : rnd) {
            hex.append(String.format("%02x", b));
        }
        Files.deleteIfExists(passFile);
        Files.createFile(passFile, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
        Files.write(passFile, hex.toString().getBytes(StandardCharsets.US_ASCII));

        List<String> cmd = new ArrayList<>();
        cmd.add(System.getProperty("java.home") + "/bin/keytool");
        for (String a : new String[] { "-genkeypair", "-alias", ALIAS, "-keyalg", "EC", "-groupname", "secp256r1",
                "-sigalg", "SHA256withECDSA", "-dname", "CN=" + cfg.clientName + ", OU=jt-zbr-pmg",
                "-validity", String.valueOf(cfg.clientValidityDays), "-storetype", "PKCS12",
                "-keystore", keystore.toString(), "-storepass:file", passFile.toString(),
                "-keypass:file", passFile.toString() }) {
            cmd.add(a);
        }
        Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
        p.getOutputStream().close();
        String out = new String(readLimited(p.getInputStream(), 4096, 60_000L), StandardCharsets.UTF_8);
        if (!p.waitFor(60, TimeUnit.SECONDS) || p.exitValue() != 0) {
            p.destroyForcibly();
            throw new IOException("keytool failed: " + out.trim());
        }
        Files.setPosixFilePermissions(keystore, PosixFilePermissions.fromString("rw-------"));
    }

    // ------------------------------------------------------------------ utils

    private static char[] readPassword(String file) throws IOException {
        return new String(Files.readAllBytes(new File(file).toPath()), StandardCharsets.UTF_8).trim().toCharArray();
    }

    /**
     * Server certificate must carry a DNS SAN matching the URL host (exact, or a single-label wildcard) — unless it
     * is byte-for-byte the trust anchor the installer saved after checking its fingerprint (PMG's own self-signed
     * certificate, which often has only a short CN and no SAN): that exact certificate is pinned, so the name adds
     * nothing. A company-CA anchor never equals the server certificate, so the name check still applies there.
     */
    private static final class SanVerifier implements HostnameVerifier {
        private final String host;

        SanVerifier(String host) {
            this.host = host.toLowerCase(Locale.ROOT);
        }

        @Override
        public boolean verify(String hostname, SSLSession session) {
            try {
                Certificate[] chain = session.getPeerCertificates();
                if (chain.length == 0 || !(chain[0] instanceof X509Certificate)) {
                    return false;
                }
                byte[] leaf = chain[0].getEncoded();
                for (byte[] a : anchorDer) {
                    if (java.util.Arrays.equals(a, leaf)) {
                        return true;
                    }
                }
                Collection<List<?>> sans = ((X509Certificate) chain[0]).getSubjectAlternativeNames();
                if (sans == null) {
                    return false;
                }
                for (List<?> san : sans) {
                    if (san.size() >= 2 && Integer.valueOf(7).equals(san.get(0))
                            && host.equals(String.valueOf(san.get(1)).toLowerCase(Locale.ROOT))) {
                        return true;   // IP address SAN, URL uses that IP
                    }
                    if (san.size() < 2 || !Integer.valueOf(2).equals(san.get(0))) {
                        continue;
                    }
                    String name = String.valueOf(san.get(1)).toLowerCase(Locale.ROOT);
                    if (name.equals(host)) {
                        return true;
                    }
                    if (name.startsWith("*.") && host.indexOf('.') > 0
                            && host.substring(host.indexOf('.')).equals(name.substring(1))) {
                        return true;
                    }
                }
            } catch (Exception e) {
                return false;
            }
            return false;
        }
    }

    /**
     * Reads at most max bytes and stops there (the rest is not read), and fails when the whole read takes longer than
     * deadlineMs (a server that sends a byte now and then would otherwise hold the request for timeoutMs per byte).
     */
    static byte[] readLimited(InputStream in, int max, long deadlineMs) throws IOException {
        long end = System.nanoTime() + deadlineMs * 1_000_000L;
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while (bos.size() < max && (n = in.read(buf, 0, Math.min(buf.length, max - bos.size()))) != -1) {
            bos.write(buf, 0, n);
            if (System.nanoTime() - end > 0) {
                throw new IOException("reply took longer than " + deadlineMs + " ms");
            }
        }
        return bos.toByteArray();
    }
}
