package io.github.jasoncheng7115.zbrdir;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.cert.X509Certificate;
import java.util.Base64;
import java.util.Locale;
import java.util.zip.GZIPOutputStream;

import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

import org.json.JSONObject;

/**
 * Client of the gateway's push channel (PROTOCOL.md): TLS 1.3, our pinned client certificate, the gateway's pinned
 * server certificate (no CA, no host name check: the pin is the identity), and an Ed25519 signature over every
 * request. Pushes and pulls are serialised per channel so sequence numbers arrive in order.
 */
final class Gateway {

    static final int PROTO = 1;
    private static final java.util.concurrent.locks.ReentrantLock PUSH_LOCK = new java.util.concurrent.locks.ReentrantLock();
    private static final Object PULL_LOCK = new Object();
    /** Replies are small (pull: at most PULL_LIMIT events); anything bigger is refused, not parsed. */
    private static final int MAX_RESPONSE = 2 << 20;
    static final int PULL_LIMIT = 500;
    /** Whole-request deadline: a gateway that trickles bytes cannot hold a thread. */
    private static final long DEADLINE_MS = 90_000;
    /** A snapshot near the limits takes the gateway a minute or more to build (measured up to about 65 s). */
    private static final long SNAPSHOT_DEADLINE_MS = 270_000;
    /** Stops the watchdog thread (extension unloaded). */
    static void shutdown() {
        WATCHDOG.shutdownNow();
    }

    private static final java.util.concurrent.ScheduledThreadPoolExecutor WATCHDOG_POOL = watchdogPool();

    private static java.util.concurrent.ScheduledThreadPoolExecutor watchdogPool() {
        java.util.concurrent.ScheduledThreadPoolExecutor p = new java.util.concurrent.ScheduledThreadPoolExecutor(1, r -> {
            Thread t = new Thread(r, "jt-zbr-dir-gateway-watchdog");
            t.setDaemon(true);
            return t;
        });
        p.setRemoveOnCancelPolicy(true); // cancelled deadlines leave the queue at once
        return p;
    }

    private static final java.util.concurrent.ScheduledExecutorService WATCHDOG = WATCHDOG_POOL;
    private static final java.util.regex.Pattern ERR = java.util.regex.Pattern.compile("^[a-z0-9_]{1,40}$");

    /** Result of one request. */
    static final class Result {
        final int status;
        final JSONObject body;

        Result(int status, JSONObject body) {
            this.status = status;
            this.body = body;
        }

        boolean ok() {
            return status == 200 && body != null && body.optBoolean("ok", false);
        }

        /** The error code, only ever one of a fixed shape (the gateway may be hostile). */
        String error() {
            if (body != null && body.has("error")) {
                String e = body.optString("error");
                return ERR.matcher(e).matches() ? e : "invalid";
            }
            return status < 0 ? "unreachable" : "http_" + status;
        }
    }

    private Gateway() {
    }

    static String signingString(String path, String kind, long seq, long ts, byte[] body) {
        return "jt-zbr-dir/" + PROTO + "\nPOST\n" + path + "\n" + kind + "\n" + seq + "\n" + ts + "\n" + Util.hex(Util.sha256(body));
    }

    private static SSLSocketFactory socketFactory(Keys k, final String pin) throws Exception {
        char[] pw = Util.hex(Util.random(16)).toCharArray();
        KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        kmf.init(k.keyStore(pw), pw);
        TrustManager tm = new X509TrustManager() {
            @Override
            public void checkClientTrusted(X509Certificate[] chain, String authType) throws java.security.cert.CertificateException {
                throw new java.security.cert.CertificateException("client role only");
            }

            @Override
            public void checkServerTrusted(X509Certificate[] chain, String authType) throws java.security.cert.CertificateException {
                if (chain == null || chain.length == 0) {
                    throw new java.security.cert.CertificateException("no server certificate");
                }
                String got = Util.hex(Util.sha256(chain[0].getEncoded()));
                if (pin.isEmpty() || !Util.constantEq(got.getBytes(StandardCharsets.US_ASCII), pin.getBytes(StandardCharsets.US_ASCII))) {
                    throw new java.security.cert.CertificateException("gateway certificate does not match the pin");
                }
            }

            @Override
            public X509Certificate[] getAcceptedIssuers() {
                return new X509Certificate[0];
            }
        };
        SSLContext ctx = SSLContext.getInstance("TLSv1.3");
        ctx.init(kmf.getKeyManagers(), new TrustManager[] { tm }, Util.RNG);
        return new Tls13Only(ctx.getSocketFactory());
    }

    static Result push(String kind, JSONObject payload) {
        PUSH_LOCK.lock();
        try {
            return send("/v1/push", kind, payload);
        } finally {
            PUSH_LOCK.unlock();
        }
    }

    /** Like push, but waits at most waitMs for a push in progress (admin requests answer "busy" instead of hanging). */
    static Result tryPush(String kind, JSONObject payload, long waitMs) {
        try {
            if (!PUSH_LOCK.tryLock(waitMs, java.util.concurrent.TimeUnit.MILLISECONDS)) {
                return new Result(-1, Util.err("push_busy"));
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new Result(-1, Util.err("push_busy"));
        }
        try {
            return send("/v1/push", kind, payload);
        } finally {
            PUSH_LOCK.unlock();
        }
    }

    static Result pull(JSONObject req) {
        synchronized (PULL_LOCK) {
            return send(Settings.get(), "/v1/pull", "pull", req);
        }
    }

    /**
     * Connection test with possibly unsaved settings: one pull that asks for no events (the event cursor is not
     * touched). Returns the gateway's reply.
     */
    static Result probe(Settings st) {
        synchronized (PULL_LOCK) {
            try {
                return send(st, "/v1/pull", "pull", new JSONObject().put("events_after", Long.MAX_VALUE / 2).put("limit", 1)
                    .put("stats_since", Long.MAX_VALUE / 2));
            } catch (Exception e) {
                return new Result(-1, Util.err("error"));
            }
        }
    }

    private static Result send(String path, String kind, JSONObject payload) {
        return send(Settings.get(), path, kind, payload);
    }

    /**
     * Pushes a body that holds a private key (the "cert" kind with Zimbra's certificate, PROTOCOL 3.4): built by the
     * caller as bytes (never a String), and every buffer this side owns (the plain body, the compressed copies) is zeroed
     * after the request, whatever its outcome. Waits at most waitMs for a push in progress.
     */
    static Result pushSecret(String kind, byte[] plain, long waitMs, Settings snap) {
        try {
            if (!PUSH_LOCK.tryLock(waitMs, java.util.concurrent.TimeUnit.MILLISECONDS)) {
                ZimbraCert.zero(plain);
                return new Result(-1, Util.err("push_busy"));
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            ZimbraCert.zero(plain);
            return new Result(-1, Util.err("push_busy"));
        }
        try {
            // The key goes only where the administrator's settings said when it was read: the gateway address, its pin
            // and the choice of Zimbra's certificate must not have changed in between (checked under the push lock).
            Settings now = Settings.get();
            if (!now.gatewayUrl().equals(snap.gatewayUrl()) || !now.gatewayPin().equals(snap.gatewayPin())
                || !"zimbra".equals(now.ldapsCert()) || !"zimbra".equals(snap.ldapsCert())) {
                return new Result(-1, Util.err("settings_changed"));
            }
            return sendBytes(snap, "/v1/push", kind, plain, true);
        } finally {
            PUSH_LOCK.unlock();
            ZimbraCert.zero(plain);
        }
    }

    /** A ByteArrayOutputStream whose buffer can be zeroed. */
    private static final class WipeableBuffer extends ByteArrayOutputStream {
        WipeableBuffer(int size) {
            super(size);
        }

        void wipe() {
            java.util.Arrays.fill(buf, (byte) 0);
            count = 0;
        }
    }

    private static Result send(Settings st, String path, String kind, JSONObject payload) {
        return sendBytes(st, path, kind, payload.toString().getBytes(StandardCharsets.UTF_8), false);
    }

    private static Result sendBytes(Settings st, String path, String kind, byte[] plain, boolean secret) {
        if (st.gatewayUrl().isEmpty() || st.gatewayPin().isEmpty()) {
            return new Result(-1, Util.err("not_configured"));
        }
        HttpsURLConnection c = null;
        java.util.concurrent.ScheduledFuture<?> watchdog = null;
        // sized so it never grows (a grown buffer leaves the old copy behind, unzeroed); compressed data is smaller
        WipeableBuffer bos = new WipeableBuffer(secret ? plain.length + 1024 : 8192);
        byte[] body = null;
        try {
            Keys k = Keys.get();
            try (GZIPOutputStream gz = new GZIPOutputStream(bos)) {
                gz.write(plain);
            }
            body = bos.toByteArray();
            long seq = State.nextSeq();
            long ts = System.currentTimeMillis() / 1000;
            byte[] sig = k.signBytes(signingString(path, kind, seq, ts, body).getBytes(StandardCharsets.UTF_8));

            // The URL is the gateway address a global administrator saved (Settings.validate: https only, host and
            // port checked); path is one of this class's constants. No user value reaches it. The connection is
            // made only to the certificate pinned at pairing (socketFactory), so a wrong address cannot read the
            // signed body: the TLS handshake fails before anything is sent. (CodeQL java/ssrf: by design.)
            c = (HttpsURLConnection) new URL(st.gatewayUrl() + path).openConnection(java.net.Proxy.NO_PROXY);
            final HttpsURLConnection conn = c;
            boolean big = "snapshot".equals(kind); // the gateway builds the whole directory before it answers
            watchdog = WATCHDOG.schedule(conn::disconnect, big ? SNAPSHOT_DEADLINE_MS : DEADLINE_MS,
                java.util.concurrent.TimeUnit.MILLISECONDS);
            c.setSSLSocketFactory(socketFactory(k, st.gatewayPin()));
            // Host names are not checked on purpose: the gateway's identity is the SHA-256 pin of its certificate
            // (pinned at pairing, checked by socketFactory's trust manager on every connection), which is stricter
            // than a host-name match and also works for a gateway reached by IP address. A certificate other than
            // the pinned one fails the handshake before the verifier runs. (CodeQL java/unsafe-hostname-verification:
            // by design.)
            c.setHostnameVerifier((h, s) -> true);
            c.setInstanceFollowRedirects(false);
            c.setUseCaches(false);
            c.setConnectTimeout(10_000);
            c.setReadTimeout(big ? 240_000 : 30_000);
            c.setRequestMethod("POST");
            c.setDoOutput(true);
            c.setFixedLengthStreamingMode(body.length);
            c.setRequestProperty("Content-Type", "application/json");
            c.setRequestProperty("Content-Encoding", "gzip");
            c.setRequestProperty("X-JtDir-Proto", String.valueOf(PROTO));
            c.setRequestProperty("X-JtDir-Kind", kind);
            c.setRequestProperty("X-JtDir-Seq", String.valueOf(seq));
            c.setRequestProperty("X-JtDir-Time", String.valueOf(ts));
            c.setRequestProperty("X-JtDir-Key", k.keyId);
            c.setRequestProperty("X-JtDir-Sig", Base64.getEncoder().encodeToString(sig));
            try (OutputStream os = c.getOutputStream()) {
                os.write(body);
            }
            int code = c.getResponseCode();
            InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
            byte[] resp = in == null ? new byte[0] : Util.readLimited(in, MAX_RESPONSE);
            if (resp == null) {
                return new Result(-1, Util.err("response_too_large"));
            }
            JSONObject j;
            try {
                String txt = new String(resp, StandardCharsets.UTF_8);
                if (!Util.depthOk(txt, Util.MAX_JSON_DEPTH)) {
                    throw new IllegalArgumentException("nested too deeply");
                }
                j = new JSONObject(txt);
            } catch (Exception | StackOverflowError e) {
                j = Util.err("bad_response");
            }
            return new Result(code, j);
        } catch (Exception e) {
            String m = String.valueOf(e.getMessage());
            String reason = m.toLowerCase(Locale.ROOT).contains("pin") ? "pin_mismatch" : "unreachable";
            com.zimbra.common.util.ZimbraLog.extensions.warn("%s: gateway %s %s failed: %s", JtZbrDirExtension.NAME, path, kind,
                Util.logSafe(e.getClass().getSimpleName() + ": " + m));
            return new Result(-1, Util.err(reason));
        } finally {
            if (watchdog != null) {
                watchdog.cancel(false);
            }
            if (c != null) {
                c.disconnect();
            }
            if (secret) {
                bos.wipe();
                ZimbraCert.zero(body);
            }
        }
    }

    /** Socket factory that enables TLS 1.3 only (the context alone would still offer 1.2). */
    private static final class Tls13Only extends SSLSocketFactory {
        private final SSLSocketFactory f;

        Tls13Only(SSLSocketFactory f) {
            this.f = f;
        }

        private java.net.Socket fix(java.net.Socket s) {
            if (s instanceof javax.net.ssl.SSLSocket) {
                ((javax.net.ssl.SSLSocket) s).setEnabledProtocols(new String[] { "TLSv1.3" });
            }
            return s;
        }

        @Override
        public String[] getDefaultCipherSuites() {
            return f.getDefaultCipherSuites();
        }

        @Override
        public String[] getSupportedCipherSuites() {
            return f.getSupportedCipherSuites();
        }

        @Override
        public java.net.Socket createSocket(java.net.Socket s, String host, int port, boolean autoClose) throws java.io.IOException {
            return fix(f.createSocket(s, host, port, autoClose));
        }

        @Override
        public java.net.Socket createSocket() throws java.io.IOException {
            return fix(f.createSocket());
        }

        @Override
        public java.net.Socket createSocket(String host, int port) throws java.io.IOException {
            return fix(f.createSocket(host, port));
        }

        @Override
        public java.net.Socket createSocket(String host, int port, java.net.InetAddress la, int lp) throws java.io.IOException {
            return fix(f.createSocket(host, port, la, lp));
        }

        @Override
        public java.net.Socket createSocket(java.net.InetAddress host, int port) throws java.io.IOException {
            return fix(f.createSocket(host, port));
        }

        @Override
        public java.net.Socket createSocket(java.net.InetAddress a, int port, java.net.InetAddress la, int lp) throws java.io.IOException {
            return fix(f.createSocket(a, port, la, lp));
        }
    }
}
