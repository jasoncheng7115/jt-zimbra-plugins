package io.github.jasoncheng7115.zbrdir;

import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.Semaphore;

import javax.net.ssl.HttpsURLConnection;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;

import org.json.JSONObject;

import com.zimbra.common.util.ZimbraLog;
import com.zimbra.cs.account.AuthToken;
import com.zimbra.cs.account.Provisioning;
import com.zimbra.cs.account.Server;

/**
 * Forwarding of the zimlet calls from another mailbox server to the push server (multi-server installations).
 *
 * The user's own session travels with the call: the auth token cookie, the CSRF token and the marker header. The
 * push server checks all of them again itself, so forwarding gives no right the user does not already have there.
 * The connection uses Zimbra's own server-to-server TLS settings (truststore, ssl_allow_untrusted_certs,
 * ssl_allow_mismatched_certs) and the admin port, which is always HTTPS.
 *
 * The original client address is passed in a header that the push server accepts only when it is signed with a
 * key derived from Zimbra's auth token key (shared by the servers, never by clients), at most 60 s old, bound to the
 * same session, and the connection comes from the address of another mailbox server (resolved in the background).
 * The peer check alone is not enough: a Zimbra proxy on a mailbox server passes client headers on unchanged.
 *
 * Known limit: the 27 s deadline starts after the push server's name is resolved; a hanging name lookup can take
 * longer (at most 16 such calls at a time).
 */
final class Forward {

    static final String FWD_HEADER = "X-JtZbrDir-Fwd";
    static final String IP_HEADER = "X-JtZbrDir-Client-IP";
    static final String PATH = "/service/extension/jt-zbr-dir";
    private static final int MAX_RESPONSE = 256 * 1024;
    private static final int MAX_SERVERS = 64;
    private static final int MAX_ADDRS = 8;
    /** At most this many forwarded calls at a time: a slow push server never ties up this server's threads. */
    private static final Semaphore SLOTS = new Semaphore(16);
    private static final java.util.concurrent.ScheduledThreadPoolExecutor WATCHDOG = watchdogPool();

    private static java.util.concurrent.ScheduledThreadPoolExecutor watchdogPool() {
        java.util.concurrent.ScheduledThreadPoolExecutor p = new java.util.concurrent.ScheduledThreadPoolExecutor(1, r -> {
            Thread t = new Thread(r, "jt-zbr-dir-forward-watchdog");
            t.setDaemon(true);
            return t;
        });
        p.setRemoveOnCancelPolicy(true); // cancelled deadlines leave the queue at once
        return p;
    }

    static void shutdown() {
        WATCHDOG.shutdownNow();
    }

    private static final long MAX_AGE_S = 60;
    private static final String SIG_LABEL = "jt-zbr-dir forwarded client address v1";

    /** HMAC of ip|ts|sha256(token) with a key derived from the given auth token key; null on any failure. */
    private static String sign(byte[] authKey, String ip, long ts, String token) {
        try {
            javax.crypto.Mac m = javax.crypto.Mac.getInstance("HmacSHA256");
            m.init(new javax.crypto.spec.SecretKeySpec(authKey, "HmacSHA256"));
            byte[] k = m.doFinal(SIG_LABEL.getBytes(StandardCharsets.UTF_8)); // own key: never the auth key itself
            m.init(new javax.crypto.spec.SecretKeySpec(k, "HmacSHA256"));
            byte[] th = java.security.MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8));
            m.update((ip + "|" + ts + "|").getBytes(StandardCharsets.UTF_8));
            return java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(m.doFinal(th));
        } catch (java.security.GeneralSecurityException | RuntimeException e) {
            return null;
        }
    }

    /** Header value "ip|ts|keyVersion|sig", or null when the key cannot be read. */
    private static String signedIp(String ip, String token) {
        try {
            com.zimbra.cs.account.AuthTokenKey k = com.zimbra.cs.account.AuthTokenKey.getCurrentKey();
            long ts = System.currentTimeMillis() / 1000;
            String sig = sign(k.getKey(), ip, ts, token);
            return sig == null ? null : ip + "|" + ts + "|" + k.getVersion() + "|" + sig;
        } catch (Exception e) {
            return null;
        }
    }

    /** The auth token cookie of the request as sent (the forwarder signs exactly this string). */
    private static String tokenCookie(HttpServletRequest req) {
        javax.servlet.http.Cookie[] cs = req.getCookies();
        if (cs == null) {
            return null;
        }
        for (javax.servlet.http.Cookie c : cs) {
            if ("ZM_AUTH_TOKEN".equals(c.getName())) {
                return c.getValue();
            }
        }
        return null;
    }
    /** Below the zimlets' own 30 s limit: the user sees the push server's answer, not a timeout. */
    private static final long DEADLINE_MS = 27_000L;

    private static volatile Set<String> peers = Collections.emptySet();
    private static volatile long peersAt;
    private static boolean failLogged;

    private Forward() {
    }

    private static final java.util.concurrent.atomic.AtomicBoolean REFRESHING = new java.util.concurrent.atomic.AtomicBoolean();

    /**
     * Starts a refresh of the other mailbox servers' addresses, at most every 5 minutes, on its own thread: slow
     * name lookups never hold up the scheduler or a request. A server whose name does not resolve is left out.
     */
    static void refreshPeersSoon() {
        if (System.currentTimeMillis() - peersAt < 300_000L || !REFRESHING.compareAndSet(false, true)) {
            return;
        }
        peersAt = System.currentTimeMillis();
        try {
            Thread t = new Thread(() -> {
                try {
                    refreshPeers();
                } finally {
                    REFRESHING.set(false);
                }
            }, "jt-zbr-dir-peers");
            t.setDaemon(true);
            t.start();
        } catch (Throwable e) {
            REFRESHING.set(false);
            if (e instanceof VirtualMachineError) {
                throw (VirtualMachineError) e;
            }
        }
    }

    private static void refreshPeers() {
        Set<String> s = new HashSet<>();
        try {
            Provisioning prov = Provisioning.getInstance();
            String local = prov.getLocalServer().getName();
            List<Server> mbs = prov.getAllServers(Provisioning.SERVICE_MAILBOX);
            int n = 0;
            for (Server sv : mbs) {
                if (n++ >= MAX_SERVERS) {
                    break;
                }
                if (sv.getName().equalsIgnoreCase(local)) {
                    continue;
                }
                try {
                    InetAddress[] as = InetAddress.getAllByName(sv.getServiceHostname());
                    for (int i = 0; i < as.length && i < MAX_ADDRS; i++) {
                        s.add(as[i].getHostAddress().toLowerCase(Locale.ROOT));
                    }
                } catch (java.io.IOException | RuntimeException e) {
                    // that server's address stays unknown: its forwarded calls show its own address
                }
            }
        } catch (com.zimbra.common.service.ServiceException | RuntimeException e) {
            return;
        }
        peers = Collections.unmodifiableSet(s);
    }

    /** True when the connection itself (not a header) comes from another mailbox server of this installation. */
    static boolean fromMailboxServer(HttpServletRequest req) {
        String peer = Util.peerIpStrict(req);
        if (peer == null) {
            return false;
        }
        peer = peer.toLowerCase(Locale.ROOT);
        if (peer.startsWith("[") && peer.endsWith("]")) {
            peer = peer.substring(1, peer.length() - 1);
        }
        return peers.contains(peer);
    }

    /** The client address a mailbox server passed on, or null when the call is not a trusted, signed forward. */
    static String forwardedIp(HttpServletRequest req) {
        String h = req.getHeader(IP_HEADER);
        if (h == null || h.length() > 200 || req.getHeader(FWD_HEADER) == null || !fromMailboxServer(req)) {
            return null;
        }
        String[] p = h.trim().split("\\|", -1);
        if (p.length != 4) {
            return null;
        }
        String v = p[0];
        if (v.isEmpty() || v.length() > 45 || v.indexOf('/') >= 0 || Cidr.parse(v.toLowerCase(Locale.ROOT)) == null) {
            return null;
        }
        try {
            long ts = Long.parseLong(p[1]);
            if (Math.abs(System.currentTimeMillis() / 1000 - ts) > MAX_AGE_S || !p[2].matches("^[0-9]{1,19}$")) {
                return null;
            }
            String token = tokenCookie(req);
            com.zimbra.cs.account.AuthTokenKey k = com.zimbra.cs.account.AuthTokenKey.getVersion(p[2]);
            String want = token == null || k == null ? null : sign(k.getKey(), v, ts, token);
            if (want == null || !java.security.MessageDigest.isEqual(want.getBytes(StandardCharsets.US_ASCII),
                p[3].getBytes(StandardCharsets.US_ASCII))) {
                return null;
            }
        } catch (Exception e) {
            return null;
        }
        return Util.logSafe(v);
    }

    /** The push server's Server entry, or null when none is set or it is this server or unknown. */
    static Server pushServer() {
        try {
            Provisioning prov = Provisioning.getInstance();
            String ps = Settings.get().pushServer();
            if (ps.isEmpty() || ps.equalsIgnoreCase(prov.getLocalServer().getName())) {
                return null;
            }
            Server s = prov.getServerByName(ps);
            return s != null && s.hasMailboxService() ? s : null;
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * Sends the already checked call to the push server and relays its answer (status and JSON body only). Never
     * forwards a call that was itself forwarded.
     */
    static void relay(HttpServletRequest req, HttpServletResponse resp, AuthToken at, byte[] body, String ip)
        throws java.io.IOException {
        if (req.getHeader(FWD_HEADER) != null) {
            Util.send(resp, 503, Util.err("not_push_server")); // settings differ between servers: no loop
            return;
        }
        Server ps = pushServer();
        if (ps == null) {
            Util.send(resp, 503, Util.err("not_push_server"));
            return;
        }
        if (!SLOTS.tryAcquire()) {
            Util.send(resp, 503, Util.err("busy"));
            return;
        }
        HttpsURLConnection c = null;
        java.util.concurrent.ScheduledFuture<?> watchdog = null;
        int outCode = 503;
        JSONObject out = Util.err("push_unreachable");
        boolean sent = false;
        try {
            String token = at.getEncoded();
            String url = com.zimbra.cs.httpclient.URLUtil.getAdminURL(ps, PATH);
            if (token == null || url == null || !url.toLowerCase(Locale.ROOT).startsWith("https://")) {
                throw new java.io.IOException("no HTTPS admin URL for the push server");
            }
            c = (HttpsURLConnection) new URL(url).openConnection(java.net.Proxy.NO_PROXY);
            watchdog = WATCHDOG.schedule(c::disconnect, DEADLINE_MS, java.util.concurrent.TimeUnit.MILLISECONDS);
            c.setSSLSocketFactory(com.zimbra.common.net.SocketFactories.defaultSSLSocketFactory());
            c.setHostnameVerifier(new com.zimbra.common.net.CustomHostnameVerifier());
            c.setInstanceFollowRedirects(false);
            c.setUseCaches(false);
            c.setConnectTimeout(5_000);
            c.setReadTimeout(25_000); // a create re-checks the Zimbra password and hashes slowly
            c.setRequestMethod("POST");
            c.setDoOutput(true);
            c.setFixedLengthStreamingMode(body.length);
            c.setRequestProperty("Content-Type", "application/json");
            c.setRequestProperty("Cookie", "ZM_AUTH_TOKEN=" + token);
            c.setRequestProperty(UserHandler.CSRF_HEADER, req.getHeader(UserHandler.CSRF_HEADER));
            c.setRequestProperty(UserHandler.MARKER_HEADER, "1");
            c.setRequestProperty(FWD_HEADER, "1");
            String sip = signedIp(ip, token);
            if (sip != null) {
                c.setRequestProperty(IP_HEADER, sip);
            }
            try (OutputStream os = c.getOutputStream()) {
                os.write(body);
            }
            sent = true; // from here on the push server may have acted on the call
            int code = c.getResponseCode();
            InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
            byte[] b = in == null ? new byte[0] : Util.readLimited(in, MAX_RESPONSE);
            JSONObject j;
            try {
                String txt = b == null ? "" : new String(b, StandardCharsets.UTF_8);
                if (!Util.depthOk(txt, Util.MAX_JSON_DEPTH)) {
                    throw new IllegalArgumentException("nested too deeply");
                }
                j = new JSONObject(txt);
            } catch (Exception | StackOverflowError e) {
                j = null;
            }
            if (j == null || code < 200 || code > 599 || code >= 300 && code < 400) {
                outCode = 502;
            } else {
                failLogged = false;
                outCode = code;
                out = j;
            }
        } catch (java.io.IOException | com.zimbra.cs.account.AuthTokenException | RuntimeException e) {
            if (sent) {
                // Sent, but no answer in time: a create or revoke may have happened. The zimlet reloads the list.
                outCode = 504;
                out = Util.err("timeout_unknown");
            }
            if (!failLogged) {
                failLogged = true;
                ZimbraLog.extensions.warn("%s: forwarding to the push server %s failed: %s", JtZbrDirExtension.NAME,
                    Util.logSafe(ps.getName()), Util.logSafe(e.getClass().getSimpleName() + ": " + e.getMessage()));
            }
        } finally {
            if (watchdog != null) {
                watchdog.cancel(false);
            }
            if (c != null) {
                c.disconnect();
            }
            SLOTS.release();
        }
        Util.send(resp, outCode, out);
    }
}
