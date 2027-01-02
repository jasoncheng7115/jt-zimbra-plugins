package io.github.jasoncheng7115.zbrdlp;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;

import org.json.JSONException;
import org.json.JSONObject;

import com.zimbra.common.service.ServiceException;
import com.zimbra.cs.account.AuthToken;
import com.zimbra.cs.account.Provisioning;
import com.zimbra.cs.service.AuthProvider;
import com.zimbra.cs.servlet.util.CsrfUtil;

/** Small helpers of the HTTP handlers. */
final class Http {

    static final String CSRF_HEADER = "X-Zimbra-Csrf-Token";
    static final String MARKER_HEADER = "X-JtZbrDlp";

    private Http() {
    }

    /** Ends a request with an HTTP status and a short error code. */
    static final class Reject extends Exception {
        private static final long serialVersionUID = 1L;
        final int status;
        final String code;
        final transient JSONObject more;

        Reject(int status, String code) { this(status, code, new JSONObject()); }

        Reject(int status, String code, JSONObject more) {
            super(code, null, false, false);
            this.more = more;
            this.status = status;
            this.code = code;
        }
    }

    /** A valid admin session, its CSRF token, and the marker header (forces a preflight for cross-site attempts). */
    static AuthToken adminSession(HttpServletRequest req) throws Reject {
        return checked(req, session(req, true));
    }

    /** The same for a user. */
    static AuthToken userSession(HttpServletRequest req) throws Reject {
        return checked(req, session(req, false));
    }

    static boolean marked(HttpServletRequest req) {
        return "1".equals(req.getHeader(MARKER_HEADER));
    }

    private static AuthToken checked(HttpServletRequest req, AuthToken at) throws Reject {
        String csrf = req.getHeader(CSRF_HEADER);
        if (!marked(req) || csrf == null || !CsrfUtil.isValidCsrfToken(csrf, at)) {
            throw new Reject(403, "csrf");
        }
        return at;
    }

    /** Only for showing a page: whoever changes something calls one of the two above. */
    static AuthToken session(HttpServletRequest req, boolean admin) throws Reject {
        AuthToken at;
        try {
            at = AuthProvider.getAuthToken(req, admin);
        } catch (Exception e) {
            at = null;
        }
        try {   // all of Zimbra's own checks: a finished login, not ended, account still active
            if (at == null || at.getUsage() != AuthToken.Usage.AUTH || !at.isRegistered()) {
                throw new Reject(401, "session");
            }
            AuthProvider.validateAuthToken(Provisioning.getInstance(), at, false);
        } catch (ServiceException e) {
            throw new Reject(401, "session");
        }
        return at;
    }

    static JSONObject readJson(HttpServletRequest req, int max) throws IOException, Reject {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        InputStream in = req.getInputStream();
        int n;
        while ((n = in.read(buf)) != -1) {
            if (bos.size() + n > max) {
                throw new Reject(413, "too_large");
            }
            bos.write(buf, 0, n);
        }
        String raw = new String(bos.toByteArray(), StandardCharsets.UTF_8);
        int open = 0;
        for (int i = 0; i < raw.length(); i++) {   // the parser is recursive: this page never nests deeper
            char c = raw.charAt(i);
            open += c == '{' || c == '[' ? 1 : 0;   // all of them: one inside a text would hide others
            if (open > 200) {
                throw new Reject(400, "body");
            }
        }
        try {
            return new JSONObject(raw);
        } catch (JSONException e) {
            throw new Reject(400, "body");
        }
    }

    static void send(HttpServletResponse resp, int status, JSONObject body) throws IOException {
        resp.setStatus(status);
        resp.setContentType("application/json; charset=utf-8");
        resp.setHeader("Cache-Control", "no-store");
        resp.setHeader("X-Content-Type-Options", "nosniff");
        resp.getOutputStream().write(body.toString().getBytes(StandardCharsets.UTF_8));
    }

    static void error(HttpServletResponse resp, int status, String code) throws IOException { error(resp, status, code, new JSONObject()); }

    static void error(HttpServletResponse resp, int status, String code, JSONObject more) throws IOException {
        try {
            send(resp, status, more.put("error", code));
        } catch (JSONException e) {
            throw new IOException(e);
        }
    }
}
