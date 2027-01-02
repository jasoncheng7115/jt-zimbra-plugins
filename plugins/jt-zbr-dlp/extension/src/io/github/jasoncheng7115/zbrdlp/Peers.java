package io.github.jasoncheng7115.zbrdlp;

import com.zimbra.common.service.ServiceException;
import com.zimbra.cs.account.Provisioning;
import com.zimbra.cs.account.Server;
import com.zimbra.cs.httpclient.URLUtil;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import javax.net.ssl.HttpsURLConnection;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Several mailbox servers: a case is on the server that held the message. Requests go there over the administration port,
 * signed with a key only the servers of this Zimbra can make; the person was checked by the server that sends them on.
 */
final class Peers {

    static final String PATH = "/service/extension/" + JtZbrDlpExtension.PRODUCT + "-peer", SIGN = "X-JtZbrDlp-Sign";
    private static final String[] LISTS = {"mine", "ask", "done", "rows", "servers", "more"};
    private static final long AGE = 60_000;
    private static final int MAX_NONCES = 100_000;
    private static final ExecutorService POOL = pool();
    private final Map<String, Long> used = new LinkedHashMap<>();

    private static ExecutorService pool() {
        ThreadPoolExecutor p = new ThreadPoolExecutor(8, 8, 30, TimeUnit.SECONDS, new LinkedBlockingQueue<>(200), r -> {
            Thread t = new Thread(r, "jt-zbr-dlp-peer");
            t.setDaemon(true);
            return t;
        });
        p.allowCoreThreadTimeOut(true);
        return p;
    }

    static List<Server> others() throws ServiceException {
        Provisioning prov = Provisioning.getInstance();
        List<Server> l = new ArrayList<>(prov.getAllServers(Provisioning.SERVICE_MAILBOX));
        l.removeIf(s -> s.getId().equals(prov.getLocalServerIfDefined() == null ? "" : prov.getLocalServerIfDefined().getId()));
        return l;
    }

    /** @return the other server with this name, or null when it is this one */
    static Server other(String name) throws ServiceException, Http.Reject {
        if (name.isEmpty() || name.equalsIgnoreCase(Provisioning.getInstance().getLocalServer().getName())) { return null; }
        for (Server s : others()) { if (s.getName().equalsIgnoreCase(name)) { return s; } }
        throw new Http.Reject(404, "no_case");
    }

    private static String sign(String stamp, String nonce, byte[] body) throws GeneralSecurityException, ServiceException {
        Mac m = Mac.getInstance("HmacSHA256");
        m.init(new SecretKeySpec(SettingsSig.base(Provisioning.getInstance().getConfig().getMultiAttr(Provisioning.A_zimbraAuthTokenKey)), "HmacSHA256"));
        byte[] key = m.doFinal("jt-zbr-dlp server to server v1".getBytes(StandardCharsets.US_ASCII));
        m.init(new SecretKeySpec(key, "HmacSHA256"));
        m.update((stamp + "|" + nonce + "|").getBytes(StandardCharsets.US_ASCII));
        return Base64.getUrlEncoder().withoutPadding().encodeToString(m.doFinal(MessageDigest.getInstance("SHA-256").digest(body)));
    }

    private static HttpsURLConnection open(Server s, Service.Who w, JSONObject in) throws IOException {
        try {
            byte[] body = new JSONObject().put("id", w.id()).put("name", w.name()).put("admin", w.admin()).put("in", in).toString().getBytes(StandardCharsets.UTF_8);
            String url = URLUtil.getAdminURL(s, PATH), stamp = String.valueOf(System.currentTimeMillis()), nonce = Cases.newId();
            if (url == null || !url.startsWith("https://")) { throw new IOException("no HTTPS address of " + s.getName()); }
            HttpsURLConnection c = (HttpsURLConnection) new URL(url).openConnection(java.net.Proxy.NO_PROXY);
            c.setSSLSocketFactory(com.zimbra.common.net.SocketFactories.defaultSSLSocketFactory());
            c.setHostnameVerifier(new com.zimbra.common.net.CustomHostnameVerifier());
            c.setInstanceFollowRedirects(false);
            c.setConnectTimeout(5_000);
            c.setReadTimeout(90_000);
            c.setRequestMethod("POST");
            c.setDoOutput(true);
            c.setFixedLengthStreamingMode(body.length);
            c.setRequestProperty("Content-Type", "application/json");
            c.setRequestProperty(SIGN, stamp + "|" + nonce + "|" + sign(stamp, nonce, body));
            c.getOutputStream().write(body);
            return c;
        } catch (JSONException | GeneralSecurityException | ServiceException e) {
            throw new IOException(e);
        }
    }

    /** sends a request about one case on and hands the answer through */
    static void relay(Server s, Service.Who w, JSONObject in, HttpServletResponse resp) throws IOException, Http.Reject {
        HttpsURLConnection c = null;
        try {
            c = open(s, w, in);
            int code = c.getResponseCode();
            String type = String.valueOf(c.getContentType());
            boolean file = code == 200 && type.startsWith("application/octet-stream");
            if (!file && !type.startsWith("application/json")) { throw new IOException("answer " + code); }
            resp.setStatus(code);
            resp.setContentType(file ? "application/octet-stream" : "application/json; charset=utf-8");
            resp.setHeader("Cache-Control", "no-store");
            resp.setHeader("X-Content-Type-Options", "nosniff");
            if (file) {
                resp.setHeader("Content-Disposition", "attachment");
                resp.setHeader("Content-Security-Policy", "default-src 'none'; sandbox");
            }
            try (InputStream i = code >= 400 ? c.getErrorStream() : c.getInputStream()) { if (i != null) { i.transferTo(resp.getOutputStream()); } }
        } catch (IOException e) {
            JtZbrDlpExtension.log("server " + s.getName() + " not reached", e);
            throw new Http.Reject(503, "server");
        } finally {
            if (c != null) { c.disconnect(); }
        }
    }

    /** adds the lists of the other servers; the ones that do not answer are named in "missing" */
    static JSONObject gather(JSONObject own, Service.Who w, JSONObject in) throws ServiceException, JSONException {
        List<Server> l = others();
        List<Future<JSONObject>> f = new ArrayList<>();
        JSONArray missing = new JSONArray();
        for (Server s : l) {
            Callable<JSONObject> t = () -> {
                HttpsURLConnection c = open(s, w, in);
                try (InputStream i = c.getInputStream()) {
                    return new JSONObject(new String(i.readNBytes(32 << 20), StandardCharsets.UTF_8));
                } finally {
                    c.disconnect();
                }
            };
            try { f.add(POOL.submit(t)); } catch (java.util.concurrent.RejectedExecutionException e) { f.add(null); }
        }
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
        for (int i = 0; i < l.size(); i++) {
            try {
                if (f.get(i) == null) { throw new java.util.concurrent.TimeoutException(); }
                JSONObject o = f.get(i).get(Math.max(1, end - System.nanoTime()), TimeUnit.NANOSECONDS);
                if (own.has("count")) { own.put("count", own.getInt("count") + Math.max(0, o.optInt("count"))); }
                for (String k : LISTS) {
                    JSONArray to = own.optJSONArray(k), from = o.optJSONArray(k);
                    for (int x = 0; to != null && from != null && x < from.length(); x++) { to.put(from.get(x)); }
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                missing.put(l.get(i).getName());
            } catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException e) {
                if (f.get(i) != null) { f.get(i).cancel(true); }
                missing.put(l.get(i).getName());
            }
        }
        return own.put("missing", missing);
    }

    /** the request of another server, or a refusal */
    byte[] accept(HttpServletRequest req) throws IOException, Http.Reject {
        String h = req.getHeader(SIGN);
        String[] p = h == null || h.length() > 200 ? new String[0] : h.split("\\|", -1);
        if (p.length != 3 || !p[0].matches("\\d{1,15}") || !p[1].matches("[a-z0-9]{20}") || !People.servers().contains(req.getRemoteAddr())) { throw new Http.Reject(403, "server"); }
        if (Math.abs(System.currentTimeMillis() - Long.parseLong(p[0])) > AGE || req.getContentLength() < 2 || req.getContentLength() > 1 << 20) { throw new Http.Reject(403, "server"); }
        byte[] body = req.getInputStream().readNBytes(1 << 20);
        try {
            if (!MessageDigest.isEqual(sign(p[0], p[1], body).getBytes(StandardCharsets.US_ASCII), p[2].getBytes(StandardCharsets.UTF_8))) { throw new Http.Reject(403, "server"); }
        } catch (GeneralSecurityException | ServiceException e) {
            throw new IOException(e);
        }
        synchronized (used) {   // each one once
            long now = System.currentTimeMillis();
            used.values().removeIf(t -> t < now - 2 * AGE);
            if (used.size() >= MAX_NONCES || used.putIfAbsent(p[1], now) != null) { throw new Http.Reject(403, "server"); }
        }
        return body;
    }
}
