package io.github.jasoncheng7115.zbrai;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;

import org.json.JSONObject;

import com.zimbra.cs.account.AuthToken;
import com.zimbra.cs.service.AuthProvider;
import com.zimbra.cs.servlet.util.CsrfUtil;

/** Small helpers shared by the two HTTP handlers. */
final class Http {

    static final String CSRF_HEADER = "X-Zimbra-Csrf-Token";
    static final String MARKER_HEADER = "X-JtZbrAi";

    private Http() {
    }

    /** Thrown to end a request with an HTTP status and a short error code. */
    static final class Reject extends Exception {
        private static final long serialVersionUID = 1L;
        final int status;
        final String code;

        Reject(int status, String code) {
            super(code, null, false, false);
            this.status = status;
            this.code = code;
        }
    }

    /**
     * Valid, registered, non-delegated session + CSRF token + marker header (the custom header
     * forces a CORS preflight for any cross-site attempt).
     */
    static AuthToken authenticate(HttpServletRequest req, boolean admin) throws Reject {
        AuthToken at;
        try {
            at = AuthProvider.getAuthToken(req, admin);
        } catch (Exception e) {
            at = null;
        }
        if (at == null || at.isExpired() || !at.isRegistered()) {
            throw new Reject(401, "session");
        }
        if (at.isDelegatedAuth()) {
            Anomalies.record(admin ? "admin_delegated_session" : "delegated_session", Anomalies.HIGH, name(at), Anomalies.ip(req),
                "");
            throw new Reject(403, "delegated");
        }
        String csrf = req.getHeader(CSRF_HEADER);
        if (!"1".equals(req.getHeader(MARKER_HEADER)) || csrf == null || !CsrfUtil.isValidCsrfToken(csrf, at)) {
            Anomalies.record(admin ? "admin_csrf" : "csrf", Anomalies.HIGH, name(at), Anomalies.ip(req),
                csrf == null ? "no token" : "invalid token or header");
            throw new Reject(403, "csrf");
        }
        return at;
    }

    /** Account name of a session (its id when the account cannot be looked up). */
    static String name(AuthToken at) {
        try {
            com.zimbra.cs.account.Account a = com.zimbra.cs.account.Provisioning.getInstance().getAccountById(at.getAccountId());
            return a != null ? a.getName() : at.getAccountId();
        } catch (Exception e) {
            return String.valueOf(at.getAccountId());
        }
    }

    static JSONObject readJson(HttpServletRequest req, int max) throws Reject {
        try {
            String raw = new String(readLimited(req.getInputStream(), max), StandardCharsets.UTF_8).trim();
            if (!LlmClient.depthOk(raw)) {
                throw new Reject(400, "body");
            }
            return raw.isEmpty() ? new JSONObject() : new JSONObject(raw);
        } catch (Reject r) {
            throw r;
        } catch (Exception e) {
            throw new Reject(400, "body");
        }
    }

    /** Reads at most max bytes; a longer body is rejected instead of silently cut. */
    static byte[] readLimited(InputStream in, int max) throws IOException, Reject {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while ((n = in.read(buf)) != -1) {
            if (bos.size() + n > max) {
                throw new Reject(413, "too_large");
            }
            bos.write(buf, 0, n);
        }
        return bos.toByteArray();
    }

    static void sendJson(HttpServletResponse resp, int status, JSONObject body) throws IOException {
        sendJson(resp, status, body.toString());
    }

    static void sendError(HttpServletResponse resp, int status, String code) throws IOException {
        sendJson(resp, status, "{\"error\":" + JSONObject.quote(code) + "}");
    }

    static void sendJson(HttpServletResponse resp, int status, String body) throws IOException {
        resp.setStatus(status);
        resp.setContentType("application/json; charset=utf-8");
        resp.setHeader("Cache-Control", "no-store");
        resp.setHeader("X-Content-Type-Options", "nosniff");
        resp.getOutputStream().write(body.getBytes(StandardCharsets.UTF_8));
    }
}
