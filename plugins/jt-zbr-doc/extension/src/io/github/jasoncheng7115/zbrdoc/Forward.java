package io.github.jasoncheng7115.zbrdoc;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.util.HexFormat;

import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLException;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManager;
import javax.servlet.ReadListener;
import javax.servlet.ServletInputStream;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletRequestWrapper;
import javax.servlet.http.HttpServletResponse;

import org.json.JSONObject;

import com.zimbra.common.net.TrustManagers;
import com.zimbra.common.util.ZimbraLog;
import com.zimbra.cs.account.Account;
import com.zimbra.cs.account.Provisioning;
import com.zimbra.cs.account.Server;
import com.zimbra.cs.httpclient.URLUtil;

/**
 * Requests between mailbox servers (PLAN 11.5). A doc server's WOPI request may arrive at any mailbox server; once
 * the token, source address and proof key are checked there, a request for a mailbox on another server is
 * forwarded to /service/extension/jt-zbr-doc/fwd/... on the owner's server, signed with
 *   X-JtZbrDoc-Fwd: &lt;ts&gt;.&lt;length&gt;.&lt;hex(sha256(body))&gt;.&lt;nonce&gt;.&lt;base64url(HMAC(forward key,
 *                   method|path|query|ts|length|hex(sha256(body))|nonce|signed headers))&gt;
 * (forward key from zimbraAuthTokenKey, {@link Keys#forwardKey()}; at most 60 seconds old; each nonce is accepted
 * once). The signed headers are the WOPI headers that are passed on (override, locks, time stamps, save flags) and
 * the client address header, each as name=length:value, or name= when absent. The body's length and hash
 * are inside the signed header, so the receiver checks the HMAC before it reads a single byte of the body (an
 * unauthenticated caller cannot make it buffer anything), then reads exactly the signed length (Content-Length must
 * match; more data is refused) and compares the hash. The receiving server checks the token and the permissions again. The target comes only from Zimbra's server list (Provisioning.getServer of the
 * owner account), never from the request. Calls go over HTTPS only, to a certificate that Zimbra's trust store accepts and that is for the
 * target's service host name ({@link #open}); otherwise nothing is sent. With every mailbox on one server nothing is ever
 * forwarded.
 */
final class Forward {

    static final String HEADER = "X-JtZbrDoc-Fwd";
    static final String IP_HEADER = "X-JtZbrDoc-Fwd-Ip";
    private static final long MAX_SKEW_MS = 60_000L;
    private static final String[] REQUEST_HEADERS = { "X-WOPI-Override", "X-WOPI-Lock", "X-WOPI-OldLock", "X-OXOOL-WOPI-Timestamp",
        "X-LOOL-WOPI-Timestamp", "X-COOL-WOPI-Timestamp", "X-OXOOL-WOPI-IsAutosave", "X-LOOL-WOPI-IsAutosave",
        "X-COOL-WOPI-IsAutosave", "X-OXOOL-WOPI-IsExitSave", "X-LOOL-WOPI-IsExitSave", "X-COOL-WOPI-IsExitSave",
        "X-OXOOL-WOPI-IsModifiedByUser", "X-LOOL-WOPI-IsModifiedByUser", "X-COOL-WOPI-IsModifiedByUser", "Content-Type",
        "X-WOPI-SuggestedTarget", "X-WOPI-RelativeTarget", "X-WOPI-OverwriteRelativeTarget", "X-WOPI-FileConversion", "X-WOPI-Size" };
    /** passed-on request headers that are covered by the signature (Content-Type is not: the HTTP client may set it) */
    static final String[] SIGNED_HEADERS = { "X-WOPI-Override", "X-WOPI-Lock", "X-WOPI-OldLock", "X-OXOOL-WOPI-Timestamp",
        "X-LOOL-WOPI-Timestamp", "X-COOL-WOPI-Timestamp", "X-OXOOL-WOPI-IsAutosave", "X-LOOL-WOPI-IsAutosave",
        "X-COOL-WOPI-IsAutosave", "X-OXOOL-WOPI-IsExitSave", "X-LOOL-WOPI-IsExitSave", "X-COOL-WOPI-IsExitSave",
        "X-OXOOL-WOPI-IsModifiedByUser", "X-LOOL-WOPI-IsModifiedByUser", "X-COOL-WOPI-IsModifiedByUser", IP_HEADER };
    /**
     * Passed-on request headers of PutRelativeFile (0.9.1), also signed, but each one only when present: a request
     * without them signs exactly as in 0.9.0 (servers of both versions keep forwarding to each other during an
     * upgrade), and adding or removing one still breaks the signature.
     */
    static final String[] SIGNED_HEADERS_2 = { "X-WOPI-SuggestedTarget", "X-WOPI-RelativeTarget", "X-WOPI-OverwriteRelativeTarget",
        "X-WOPI-FileConversion", "X-WOPI-Size" };
    private static final int MAX_NONCES = 200_000;
    private static final java.util.LinkedHashMap<String, Long> NONCES = new java.util.LinkedHashMap<>();   // nonce -> ts
    private static final java.security.SecureRandom RNG = new java.security.SecureRandom();
    private static final String[] RESPONSE_HEADERS = { "X-WOPI-Lock", "X-WOPI-ItemVersion", "X-WOPI-LockFailureReason", "Content-Type" };

    private Forward() {
    }

    /**
     * Signed header for a request whose body has the given length and SHA-256; headers: the values of
     * {@link #SIGNED_HEADERS} the request will carry (name -> value; null for absent).
     */
    static String sign(byte[] key, String method, String path, String query, long ts, long length, byte[] bodySha,
        java.util.function.Function<String, String> headers) throws Exception {
        String hex = HexFormat.of().formatHex(bodySha);
        byte[] n = new byte[16];
        RNG.nextBytes(n);
        String nonce = Tokens.b64(n);
        return ts + "." + length + "." + hex + "." + nonce + "."
            + Tokens.b64(Tokens.hmac(key, data(method, path, query, ts, length, hex, nonce, headers)));
    }

    private static String data(String method, String path, String query, long ts, long length, String hex, String nonce,
        java.util.function.Function<String, String> headers) {
        StringBuilder sb = new StringBuilder(method).append('|').append(path).append('|').append(query == null ? "" : query)
            .append('|').append(ts).append('|').append(length).append('|').append(hex).append('|').append(nonce);
        for (String h : SIGNED_HEADERS) {
            String v = headers == null ? null : headers.apply(h);
            sb.append('|').append(h.toLowerCase(java.util.Locale.ROOT)).append('=');
            if (v != null) {
                sb.append(v.length()).append(':').append(v);
            }
        }
        for (String h : SIGNED_HEADERS_2) {
            String v = headers == null ? null : headers.apply(h);
            if (v != null) {
                sb.append('|').append(h.toLowerCase(java.util.Locale.ROOT)).append('=').append(v.length()).append(':').append(v);
            }
        }
        return sb.toString();
    }

    /** true the first time a nonce is seen within the signing window; bounded, fails closed when full. */
    static boolean freshNonce(String nonce, long ts, long now) {
        synchronized (NONCES) {
            NONCES.values().removeIf(t -> Math.abs(now - t) > 2 * MAX_SKEW_MS);
            if (NONCES.containsKey(nonce) || NONCES.size() >= MAX_NONCES) {
                return false;
            }
            NONCES.put(nonce, ts);
            return true;
        }
    }

    /** A header that passed {@link #verify}: the body that must follow. */
    static final class Signed {
        final long length;
        final byte[] sha;

        Signed(long length, byte[] sha) {
            this.length = length;
            this.sha = sha;
        }
    }

    /**
     * Checks the signed header before anything of the body is read: format, time window, HMAC over method, path,
     * query, time stamp, length and body hash. Returns the signed length and hash, or null.
     */
    static Signed verify(byte[] key, String header, String method, String path, String query,
        java.util.function.Function<String, String> headers, long now) {
        try {
            if (header == null || header.length() > 240) {
                return null;
            }
            String[] p = header.split("\\.", -1);
            if (p.length != 5 || !p[0].matches("[0-9]{1,15}") || !p[1].matches("[0-9]{1,15}") || !p[2].matches("[0-9a-f]{64}")
                || !p[3].matches("[A-Za-z0-9_-]{22}") || !p[4].matches("[A-Za-z0-9_-]{43}")) {
                return null;
            }
            long ts = Long.parseLong(p[0]), length = Long.parseLong(p[1]);
            if (Math.abs(now - ts) > MAX_SKEW_MS) {
                return null;
            }
            byte[] expect = Tokens.hmac(key, data(method, path, query, ts, length, p[2], p[3], headers));
            byte[] got = java.util.Base64.getUrlDecoder().decode(p[4]);
            if (!MessageDigest.isEqual(expect, got)) {
                return null;
            }
            if (!freshNonce(p[3], ts, now)) {
                return null;   // a replay of a request that was already accepted
            }
            return new Signed(length, HexFormat.of().parseHex(p[2]));
        } catch (Exception e) {
            return null;
        }
    }

    private static Server homeServer(Account owner) throws Exception {
        Server s = Provisioning.getInstance().getServer(owner);
        if (s == null) {
            throw new IOException("no home server");
        }
        return s;
    }

    /** A call that was not made (or got no answer); reason: a short code, {@link #explain} has the text. */
    static final class LinkException extends IOException {
        private static final long serialVersionUID = 1L;
        final String reason;

        LinkException(String reason) {
            super(reason);
            this.reason = reason;
        }

        /** the other server has no secure connection to offer: the administrator must change something */
        boolean insecure() {
            return reason.equals("https_required") || reason.startsWith("tls");
        }
    }

    /**
     * Zimbra gives an http URL for a server with zimbraMailMode "http", also when https is asked for
     * (URLUtil.getServiceURL): refused, the request would carry the access token and the file in clear text.
     */
    static String httpsOnly(String url) throws LinkException {
        java.net.URI u;
        try {
            u = java.net.URI.create(url);
        } catch (IllegalArgumentException e) {
            throw new LinkException("url");
        }
        if (!"https".equalsIgnoreCase(u.getScheme())) {
            throw new LinkException("https_required");
        }
        if (u.getHost() == null || u.getRawUserInfo() != null) {
            throw new LinkException("url");
        }
        return url;
    }

    /** built once; the unit tests put their own here */
    static volatile SSLSocketFactory tls;

    /**
     * Certificates are checked against Zimbra's trust store (public authorities and Zimbra's own CA, which
     * "zmcertmgr deployca" puts there), always: SocketFactories.defaultSSLSocketFactory() would accept any certificate
     * when ssl_allow_untrusted_certs is set.
     */
    private static SSLSocketFactory tls() throws LinkException {
        SSLSocketFactory f = tls;
        if (f == null) {
            try {
                SSLContext c = SSLContext.getInstance("TLSv1.3")   /* TLS 1.3 and 1.2 */;
                c.init(null, new TrustManager[] { TrustManagers.customTrustManager() }, null);
                tls = f = c.getSocketFactory();
            } catch (Exception | LinkageError e) {
                throw new LinkException("tls_setup");
            }
        }
        return f;
    }

    /**
     * Prepares a call to another mailbox server: HTTPS only, certificate chain and host name checked during the
     * handshake, before anything of the request is sent; no redirects, no proxy, one connection per call (a connection
     * kept from an earlier call could be closed by the other side just when a file is being saved).
     */
    static HttpURLConnection open(String url, String method) throws IOException {
        HttpsURLConnection c = (HttpsURLConnection) new URL(httpsOnly(url)).openConnection(java.net.Proxy.NO_PROXY);
        c.setSSLSocketFactory(tls());
        // the JDK compares the names itself and asks this verifier only on a mismatch; Zimbra's global one accepts
        // mismatches by default (ssl_allow_mismatched_certs)
        c.setHostnameVerifier((h, session) -> false);
        c.setInstanceFollowRedirects(false);
        c.setConnectTimeout(10_000);
        c.setReadTimeout(180_000);
        c.setUseCaches(false);
        c.setRequestMethod(method);
        c.setRequestProperty("Connection", "close");
        return c;
    }

    /** Short code of a failed call. */
    static String reason(Exception e) {
        if (e instanceof LinkException) {
            return ((LinkException) e).reason;
        }
        String m = String.valueOf(e.getMessage());
        if (m.contains("HTTPS hostname wrong")) {
            return "tls_name";
        }
        if (e instanceof SSLException) {
            Throwable t = e;
            for (int i = 0; t != null && i < 10; i++, t = t.getCause()) {
                if (t instanceof java.security.cert.CertificateException || t instanceof java.security.cert.CertPathBuilderException
                    || t instanceof java.security.cert.CertPathValidatorException) {
                    return "tls_untrusted";
                }
            }
            return "tls";
        }
        return e instanceof java.net.SocketTimeoutException ? "timeout" : e instanceof java.net.UnknownHostException ? "dns"
            : e instanceof java.net.ConnectException || e instanceof java.net.NoRouteToHostException ? "connect"
            : e.getClass().getSimpleName();
    }

    static String explain(String reason) {
        switch (reason) {
            case "https_required":
                return "that server offers only http (zimbraMailMode). Nothing was sent. Requests between mailbox servers need "
                    + "https: set zimbraMailMode of that server to https, both or redirect";
            case "tls_name":
                return "its certificate is for another host name. Nothing was sent. The certificate must contain the server's "
                    + "zimbraServiceHostname";
            case "tls_untrusted":
                return "its certificate is not from an authority in this server's Zimbra trust store, or has expired. Nothing was "
                    + "sent. Deploy a valid certificate there, or its CA here (zmcertmgr deployca), then restart "
                    + "mailboxd on this server: it reads the trust store only when it starts";
            case "tls":
                return "the TLS handshake failed. Nothing was sent";
            case "tls_setup":
                return "this server's Zimbra trust store cannot be read. Nothing was sent";
            default:
                return "no usable answer";
        }
    }

    /** target|reason -> when it was written to mailbox.log with the full explanation */
    private static final java.util.Map<String, Long> TOLD = new java.util.HashMap<>();
    private static final int MAX_TOLD = 500;
    private static final long TELL_MS = 10 * 60_000L;

    /** true when this failure has not been explained in the last ten minutes (an editor repeats its calls). */
    static boolean tell(String target, String reason, long now) {
        synchronized (TOLD) {
            TOLD.values().removeIf(t -> now - t > TELL_MS || now < t);
            if (TOLD.size() >= MAX_TOLD || TOLD.containsKey(target + "|" + reason)) {
                return false;
            }
            TOLD.put(target + "|" + reason, now);
            return true;
        }
    }

    /** Logs a failed call for the administrator (never a URL: it would carry the token) and returns its reason. */
    private static String failed(Exception e, String target, String user) {
        String why = reason(e);
        Events.log("fwd", "user", user, "target", target, "status", "failed", "reason", why);
        if (tell(target, why, System.currentTimeMillis())) {
            ZimbraLog.extensions.warn("%s: call to mailbox server %s failed (%s): %s", JtZbrDocExtension.NAME, target, why, explain(why));
        }
        if (new LinkException(why).insecure()) {
            Anomalies.record("fwd_insecure", Anomalies.HIGH, "", "", target + ": " + explain(why), 1);
        }
        return why;
    }

    /** Spools the request body (at most max bytes) to a private temporary file while hashing it. */
    private static Path spool(InputStream in, long max, MessageDigest md) throws IOException {
        Path tmp = Files.createTempFile("jt-zbr-doc-fwd", ".tmp", PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
        try (OutputStream out = Files.newOutputStream(tmp, StandardOpenOption.WRITE)) {
            byte[] buf = new byte[65536];
            long n = 0;
            int r;
            while ((r = in.read(buf)) != -1) {
                n += r;
                if (n > max) {
                    throw new IOException("too large");
                }
                md.update(buf, 0, r);
                out.write(buf, 0, r);
            }
        } catch (IOException e) {
            Files.deleteIfExists(tmp);
            throw e;
        }
        return tmp;
    }

    /**
     * Reads exactly length bytes (the signed length) into a private temporary file while hashing them; null when the
     * stream ends early or carries more than that.
     */
    private static Path spoolExact(InputStream in, long length, MessageDigest md) throws IOException {
        Path tmp = Files.createTempFile("jt-zbr-doc-fwd", ".tmp", PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
        boolean ok = false;
        try (OutputStream out = Files.newOutputStream(tmp, StandardOpenOption.WRITE)) {
            byte[] buf = new byte[65536];
            long left = length;
            while (left > 0) {
                int r = in.read(buf, 0, (int) Math.min(buf.length, left));
                if (r == -1) {
                    return null;
                }
                md.update(buf, 0, r);
                out.write(buf, 0, r);
                left -= r;
            }
            if (in.read() != -1) {
                return null;   // more than the signed length
            }
            ok = true;
            return tmp;
        } finally {
            if (!ok) {
                Files.deleteIfExists(tmp);
            }
        }
    }

    /** Forwards a WOPI request (already checked here) to the owner's mailbox server and relays the answer. */
    static void wopi(HttpServletRequest req, HttpServletResponse resp, String method, String rest, Account owner, String user,
        String ip, long maxBytes) throws IOException {
        Path body = null;
        HttpURLConnection c = null;
        String name = "-";
        try {
            Server target = homeServer(owner);
            name = target.getName();
            String path = "/service/extension/" + JtZbrDocExtension.NAME + "/fwd" + WopiConnector.CALLBACK + rest;
            String query = req.getQueryString();
            c = open(URLUtil.getServiceURL(target, path, true) + (query == null ? "" : "?" + query), method);   // before the body is read
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            if ("POST".equals(method)) {
                body = spool(req.getInputStream(), maxBytes, md);
            }
            byte[] sha = md.digest();
            long len = body == null ? 0 : Files.size(body);
            long ts = System.currentTimeMillis();
            java.util.Map<String, String> sent = new java.util.HashMap<>();
            for (String h : REQUEST_HEADERS) {
                String v = req.getHeader(h);
                if (v != null) {
                    c.setRequestProperty(h, v);
                    sent.put(h, v);
                }
            }
            String fwdIp = ip == null ? "" : ip;
            c.setRequestProperty(IP_HEADER, fwdIp);
            sent.put(IP_HEADER, fwdIp);
            c.setRequestProperty(HEADER, sign(Keys.forwardKey(), method, path, query, ts, len, sha, sent::get));
            if (body != null) {
                c.setDoOutput(true);
                c.setFixedLengthStreamingMode(Files.size(body));
                try (OutputStream out = c.getOutputStream()) {
                    Files.copy(body, out);
                }
            }
            int code = c.getResponseCode();
            Events.log("fwd", "user", user, "target", name, "status", String.valueOf(code));
            resp.setStatus(code);
            Http.noStore(resp);
            for (String h : RESPONSE_HEADERS) {
                String v = c.getHeaderField(h);
                if (v != null) {
                    resp.setHeader(h, v);
                }
            }
            InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
            if (in != null) {
                try (InputStream i = in) {
                    i.transferTo(resp.getOutputStream());
                }
            }
        } catch (Exception e) {
            failed(e, name, user);
            if (!resp.isCommitted()) {
                Http.sendStatus(resp, 502);
            }
        } finally {
            if (c != null) {
                c.disconnect();
            }
            if (body != null) {
                Files.deleteIfExists(body);
            }
        }
    }

    /** Answer of the owner's mailbox server to an open: the file's meta, and the doc server it chose (or why not). */
    static final class Routed {
        final Store.Meta meta;
        /** the doc server id chosen there, or null */
        final String server;
        /** the routing error answered there (an unknown or malformed answer becomes "busy"), or null */
        final String error;
        /** false: the answer has neither: an older home server that does not route, or a check failed there */
        final boolean routed;

        Routed(Store.Meta meta, String server, String error, boolean routed) {
            this.meta = meta;
            this.server = server;
            this.error = error;
            this.routed = routed;
        }
    }

    /** routing error codes the owner's server may answer */
    private static final java.util.Set<String> ROUTE_ERRORS = java.util.Set.of("busy", "format", "no_server", "rate", "size",
        "view_only", "perm");

    /** The routing part of a /fwd/meta answer (package-private for the unit tests). */
    static Routed parseRouted(Store.Meta m, JSONObject j) {
        boolean hasServer = j.has("server"), hasError = j.has("routeError");
        if (!hasServer && !hasError) {
            return new Routed(m, null, null, false);
        }
        String srv = j.optString("server", "");
        String err = j.optString("routeError", "");
        if (hasError) {
            return new Routed(m, null, ROUTE_ERRORS.contains(err) ? err : "busy", true);
        }
        return Settings.ID.matcher(srv).matches() ? new Routed(m, srv, null, true) : new Routed(m, null, "busy", true);
    }

    /**
     * Meta of a file whose owner mailbox is on another server (user API "open"); that server also chooses the doc
     * server and binds the file ({@link Routing}), because it keeps the bindings and receives the WOPI requests.
     */
    static Routed meta(Account owner, String openerId, String fileId, long maxBytes, boolean edit) throws Http.Reject {
        JSONObject j = metaCall(owner, openerId, fileId, maxBytes, edit, false, true, null);
        return parseRouted(Store.Meta.fromJson(j), j);
    }

    /**
     * Meta of a file on another mailbox server without routing (Convert, 0.9.1); convert: the answer also says
     * whether the opener may add files to the document's folder ("insert"; an older server leaves it out).
     */
    static JSONObject metaJson(Account owner, String openerId, String fileId, long maxBytes, boolean convert) throws Http.Reject {
        return metaCall(owner, openerId, fileId, maxBytes, false, convert, false, null);
    }

    /**
     * Meta of a converted copy on another mailbox server, with "markerOk": its note carries the convert token's marker
     * (the copy that token made; an older server leaves it out).
     */
    static JSONObject metaJson(Account owner, String openerId, String fileId, long maxBytes, boolean convert, String marker)
        throws Http.Reject {
        return metaCall(owner, openerId, fileId, maxBytes, false, convert, false, marker);
    }

    private static JSONObject metaCall(Account owner, String openerId, String fileId, long maxBytes, boolean edit, boolean convert,
        boolean route, String marker) throws Http.Reject {
        HttpURLConnection c = null;
        String name = "-";
        try {
            Server target = homeServer(owner);
            name = target.getName();
            String path = "/service/extension/" + JtZbrDocExtension.NAME + "/fwd/meta";
            JSONObject req = new JSONObject().put("opener", openerId).put("fileId", fileId).put("max", maxBytes);
            if (route) {
                req.put("route", new JSONObject().put("edit", edit));
            }
            if (convert) {
                req.put("convert", true);
            }
            if (marker != null) {
                req.put("marker", marker);
            }
            byte[] body = req.toString().getBytes(StandardCharsets.UTF_8);
            long ts = System.currentTimeMillis();
            c = open(URLUtil.getServiceURL(target, path, true), "POST");
            c.setRequestProperty(HEADER, sign(Keys.forwardKey(), "POST", path, null, ts, body.length,
                MessageDigest.getInstance("SHA-256").digest(body), h -> null));
            c.setRequestProperty("Content-Type", "application/json");
            c.setDoOutput(true);
            c.setFixedLengthStreamingMode(body.length);
            try (OutputStream out = c.getOutputStream()) {
                out.write(body);
            }
            int code = c.getResponseCode();
            if (code == 404) {
                throw new Http.Reject(404, "not_found");
            }
            if (code != 200) {
                throw new Http.Reject(502, "server");
            }
            try (InputStream in = c.getInputStream()) {
                return Bounded.json(new String(Http.readLimited(in, 65536), StandardCharsets.UTF_8), 65536);
            }
        } catch (Http.Reject r) {
            throw r;
        } catch (Exception e) {
            String why = failed(e, name, openerId);
            throw new Http.Reject(502, new LinkException(why).insecure() ? "server_link" : "server");
        } finally {
            if (c != null) {
                c.disconnect();
            }
        }
    }

    /**
     * /fwd/... on the receiving server: the signed header is checked before the body is read; then exactly the signed
     * length is read and its hash compared; then the normal handling without address/proof checks.
     */
    static void receive(HttpServletRequest req, HttpServletResponse resp, String method, String sub) throws IOException {
        Path body = null;
        String ip = Anomalies.ip(req);
        try {
            Signed sig = verify(Keys.forwardKey(), req.getHeader(HEADER), method, req.getRequestURI(), req.getQueryString(),
                req::getHeader, System.currentTimeMillis());
            long declared = req.getContentLengthLong();   // -1 when absent or chunked
            boolean post = "POST".equals(method);
            if (sig == null || (post ? declared != sig.length : (sig.length != 0 || declared > 0))) {
                // nothing of the body has been read: no or bad signature, stale time stamp, length not the signed one
                Events.logUnauth("deny", "fwd_signature", ip);
                Anomalies.record("fwd_signature", Anomalies.HIGH, "", ip, "", 1);
                Http.sendStatus(resp, 403);
                return;
            }
            if (sig.length > Settings.get().maxBytes()) {
                Http.sendStatus(resp, 413);
                return;
            }
            if (post) {
                MessageDigest md = MessageDigest.getInstance("SHA-256");
                body = spoolExact(req.getInputStream(), sig.length, md);
                if (body == null || !MessageDigest.isEqual(md.digest(), sig.sha)) {
                    Events.log("deny", "reason", "fwd_body", "ip", ip);
                    Anomalies.record("fwd_signature", Anomalies.HIGH, "", ip, "body", 1);
                    Http.sendStatus(resp, 403);
                    return;
                }
            }
            final Path b = body;
            HttpServletRequest wrapped = new HttpServletRequestWrapper(req) {
                @Override
                public ServletInputStream getInputStream() throws IOException {
                    final InputStream in = b == null ? new ByteArrayInputStream(new byte[0]) : Files.newInputStream(b);
                    return new ServletInputStream() {
                        @Override
                        public int read() throws IOException {
                            return in.read();
                        }

                        @Override
                        public int read(byte[] buf, int off, int len) throws IOException {
                            return in.read(buf, off, len);
                        }

                        @Override
                        public void close() throws IOException {
                            in.close();
                        }

                        @Override
                        public boolean isFinished() {
                            return false;
                        }

                        @Override
                        public boolean isReady() {
                            return true;
                        }

                        @Override
                        public void setReadListener(ReadListener l) {
                            throw new IllegalStateException();
                        }
                    };
                }

                @Override
                public long getContentLengthLong() {
                    try {
                        return b == null ? 0 : Files.size(b);
                    } catch (IOException e) {
                        return -1;
                    }
                }
            };
            if (sub.equals("/meta") && "POST".equals(method)) {
                meta(wrapped, resp);
                return;
            }
            for (Connector c : Connectors.all()) {
                if (sub.startsWith(c.callbackPrefix())) {
                    c.callback(wrapped, resp, method, sub, true);
                    return;
                }
            }
            Http.sendStatus(resp, 404);
        } catch (Exception e) {
            if (!resp.isCommitted()) {
                Http.sendStatus(resp, e.getMessage() != null && e.getMessage().contains("too large") ? 413 : 500);
            }
        } finally {
            if (body != null) {
                Files.deleteIfExists(body);
            }
        }
    }

    private static void meta(HttpServletRequest req, HttpServletResponse resp) throws Exception {
        JSONObject in = Http.readJson(req, 4096);
        Store.Ref ref = Store.parseFileId(in.optString("fileId", ""));
        if (ref == null) {
            Http.sendStatus(resp, 400);
            return;
        }
        try {
            Account opener = Http.activeAccount(in.optString("opener", ""));
            Account owner = Store.owner(ref);
            if (!Store.local(owner)) {
                Http.sendStatus(resp, 400);
                return;
            }
            Settings cfg = Settings.get();
            long max = Math.min(cfg.maxBytes(), Math.max(0, in.optLong("max", 0)));
            Store.Meta m = Store.meta(opener, owner, ref, max);
            JSONObject out = m.toJson();
            if (in.optBoolean("convert", false)) {
                out.put("insert", !ref.ro() && Store.canInsert(opener, owner, ref.id));
            }
            String mk = in.optString("marker", "");
            if (!mk.isEmpty()) {   // Convert: is this the copy that token made?
                out.put("markerOk", !ref.ro() && Convert.validMarker(mk) && Store.hasMarker(opener, owner, ref.id, mk));
            }
            JSONObject route = in.optJSONObject("route");
            if (route != null) {
                boolean edit = route.optBoolean("edit", false);
                boolean checked;
                try {
                    UserHandler.checkOpen(cfg, opener, m, edit);
                    checked = true;
                } catch (Http.Reject r) {
                    checked = false;   // refused here: say so (the asking server must not choose on its own); nothing bound
                    out.put("routeError", r.code);
                }
                if (checked) {
                    try {
                        out.put("server", Routing.route(cfg, ref.fileId(), m.ext, edit, opener.getId(), opener.getName(), m.name).id);
                    } catch (Http.Reject r) {
                        out.put("routeError", r.code);
                    }
                }
            }
            Http.sendJson(resp, 200, out);
        } catch (Http.Reject r) {
            Http.sendStatus(resp, 404);
        }
    }
}
