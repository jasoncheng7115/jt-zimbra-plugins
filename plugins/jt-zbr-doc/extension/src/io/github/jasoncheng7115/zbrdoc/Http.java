package io.github.jasoncheng7115.zbrdoc;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;

import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;

import org.json.JSONObject;

import com.zimbra.cs.account.Account;
import com.zimbra.cs.account.AuthToken;
import com.zimbra.cs.account.Provisioning;
import com.zimbra.cs.service.AuthProvider;
import com.zimbra.cs.servlet.util.CsrfUtil;

/** Small helpers shared by the handlers. */
final class Http {

    static final String CSRF_HEADER = "X-Zimbra-Csrf-Token";
    static final String MARKER_HEADER = "X-JtZbrDoc";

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

    /** A valid, registered, unexpired, non-delegated Zimbra session (cookie or header), or a Reject. */
    static AuthToken session(HttpServletRequest req, boolean admin) throws Reject {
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
            Anomalies.record(admin ? "admin_delegated_session" : "delegated_session", Anomalies.HIGH, name(at), Anomalies.ip(req), "");
            throw new Reject(403, "delegated");
        }
        return at;
    }

    /**
     * Session + CSRF token + marker header (the custom header forces a CORS preflight for any cross-site attempt).
     */
    static AuthToken authenticate(HttpServletRequest req, boolean admin) throws Reject {
        AuthToken at = session(req, admin);
        String csrf = req.getHeader(CSRF_HEADER);
        if (!"1".equals(req.getHeader(MARKER_HEADER)) || csrf == null || !CsrfUtil.isValidCsrfToken(csrf, at)) {
            Anomalies.record(admin ? "admin_csrf" : "csrf", Anomalies.HIGH, name(at), Anomalies.ip(req),
                csrf == null ? "no token" : "invalid token or header");
            throw new Reject(403, "csrf");
        }
        return at;
    }

    /** Active account of a session, or a Reject. */
    static Account activeAccount(String id) throws Reject {
        Account a;
        try {
            Provisioning prov = Provisioning.getInstance();
            a = prov.getAccountById(id);
            if (a != null && !Provisioning.ACCOUNT_STATUS_ACTIVE.equals(a.getAccountStatus(prov))) {
                a = null;
            }
        } catch (Exception e) {
            a = null;
        }
        if (a == null) {
            throw new Reject(403, "account");
        }
        return a;
    }

    /** The user zimlet jt_zbr_doc is available to the account (directly or through its COS). */
    static boolean zimletEnabled(Account acct) {
        for (String v : acct.getMultiAttr(Provisioning.A_zimbraZimletAvailableZimlets)) {
            if (v.equals(Settings.USER_ZIMLET) || v.equals("+" + Settings.USER_ZIMLET) || v.equals("!" + Settings.USER_ZIMLET)) {
                return true;
            }
        }
        return false;
    }

    /** Account name of a session (its id when the account cannot be looked up). */
    static String name(AuthToken at) {
        try {
            Account a = Provisioning.getInstance().getAccountById(at.getAccountId());
            return a != null ? a.getName() : at.getAccountId();
        } catch (Exception e) {
            return String.valueOf(at.getAccountId());
        }
    }

    static JSONObject readJson(HttpServletRequest req, int max) throws Reject {
        try {
            String raw = new String(readLimited(req.getInputStream(), max), StandardCharsets.UTF_8).trim();
            if (!depthOk(raw)) {
                throw new Reject(400, "body");
            }
            return raw.isEmpty() ? new JSONObject() : new JSONObject(raw);
        } catch (Reject r) {
            throw r;
        } catch (Exception e) {
            throw new Reject(400, "body");
        }
    }

    /** Refuses deeply nested JSON before parsing (org.json is recursive). */
    static boolean depthOk(String s) {
        int d = 0;
        boolean str = false, esc = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (str) {
                if (esc) {
                    esc = false;
                } else if (c == '\\') {
                    esc = true;
                } else if (c == '"') {
                    str = false;
                }
            } else if (c == '"') {
                str = true;
            } else if (c == '{' || c == '[') {
                if (++d > 20) {
                    return false;
                }
            } else if (c == '}' || c == ']') {
                d--;
            }
        }
        return true;
    }

    /** Reads at most max bytes; a longer body is rejected instead of silently cut. */
    static byte[] readLimited(InputStream in, long max) throws IOException, Reject {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[65536];
        int n;
        while ((n = in.read(buf)) != -1) {
            if (bos.size() + (long) n > max) {
                throw new Reject(413, "too_large");
            }
            bos.write(buf, 0, n);
        }
        return bos.toByteArray();
    }

    /**
     * One parameter of the raw query string. Used for WOPI requests instead of req.getParameter(), which would make
     * Jetty parse a POST body (the file) as a form.
     */
    static String queryParam(String rawQuery, String name) {
        if (rawQuery == null || rawQuery.length() > 8192) {
            return null;
        }
        String found = null;
        for (String kv : rawQuery.split("&")) {
            int eq = kv.indexOf('=');
            String k = eq < 0 ? kv : kv.substring(0, eq);
            if (k.equals(name)) {
                if (found != null) {
                    return null;   // given twice: ambiguous, refuse
                }
                try {
                    found = URLDecoder.decode(eq < 0 ? "" : kv.substring(eq + 1), "UTF-8");
                } catch (Exception e) {
                    return null;
                }
            }
        }
        return found;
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
        noStore(resp);
        resp.getOutputStream().write(body.getBytes(StandardCharsets.UTF_8));
    }

    static void sendStatus(HttpServletResponse resp, int status) throws IOException {
        resp.setStatus(status);
        noStore(resp);
        resp.setContentLength(0);
    }

    static void noStore(HttpServletResponse resp) {
        resp.setHeader("Cache-Control", "no-store");
        resp.setHeader("X-Content-Type-Options", "nosniff");
        resp.setHeader("Referrer-Policy", "no-referrer");
    }

    /** Path below the handler's own path ("/jt-zbr-doc/wopi/files/x" → "/wopi/files/x"); "" for the handler itself. */
    static String sub(HttpServletRequest req, String handlerName) {
        String uri = req.getRequestURI();
        String marker = "/service/extension/" + handlerName;
        int i = uri == null ? -1 : uri.indexOf(marker);
        if (i < 0) {
            return null;
        }
        String rest = uri.substring(i + marker.length());
        return rest.equals("/") ? "" : rest;
    }
}
