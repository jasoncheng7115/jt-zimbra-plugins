package io.github.jasoncheng7115.zbrpmg;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.util.LinkedHashSet;
import java.util.Set;

import javax.servlet.http.HttpServletResponse;

/**
 * GET /service/extension/jt-zbr-pmg/tab (+ /tab.js, /tab.css): the user's PMG quarantine in a browser tab of its own.
 *
 * The Modern zimlet opens it (noopener, noreferrer) when the web client's Content Security Policy does not allow PMG
 * inside the Proxmox MG tab (Zimbra 10.1.23: frame-src 'self'). Served by the extension, so it exists wherever the
 * extension does, whatever zimlets a class of service has. The page itself is static and holds nothing secret: its
 * script runs only for a one-time hand-off the zimlet left in localStorage a moment before (see tab.js), then gets a
 * fresh one-time sign-in code with the usual POST (session cookie + CSRF token) and frames PMG with it (PMG takes its
 * codes only in a frame). Strict headers: CSP with only this origin's script and style, PMG's addresses as the only
 * frames, no framing of this page, no forms, no base, no referrer, no caching.
 */
final class TabPage {

    private static final byte[] HTML = load("tab.html");
    private static final byte[] JS = load("tab.js");
    private static final byte[] CSS = load("tab.css");

    private TabPage() {
    }

    /** sub = the path after /service/extension/jt-zbr-pmg; false when it is not one of the page's files */
    static boolean serve(String sub, HttpServletResponse resp) throws IOException {
        byte[] body;
        String type;
        if ("/tab".equals(sub)) {
            body = HTML;
            type = "text/html; charset=utf-8";
        } else if ("/tab.js".equals(sub)) {
            body = JS;
            type = "application/javascript; charset=utf-8";
        } else if ("/tab.css".equals(sub)) {
            body = CSS;
            type = "text/css; charset=utf-8";
        } else {
            return false;
        }
        if (body == null) {
            resp.sendError(500);
            return true;
        }
        resp.setStatus(200);
        resp.setContentType(type);
        resp.setHeader("Cache-Control", "no-store");
        resp.setHeader("X-Content-Type-Options", "nosniff");
        resp.setHeader("Referrer-Policy", "no-referrer");
        resp.setHeader("X-Frame-Options", "DENY");
        resp.setHeader("Content-Security-Policy", csp(Config.get()));
        resp.setContentLength(body.length);
        resp.getOutputStream().write(body);
        return true;
    }

    /**
     * frame-src: the sign-in address (sso.baseUrl, PMG port 8007) and the quarantine page it redirects to (PMG's GUI on
     * the same host, port 8006). Not pmg.rest.url: this page needs no session, and that address may be an internal one.
     * connect-src: this origin (the extension) and the sign-in origin (the sign-out beacon when the session has ended).
     */
    static String csp(Config cfg) {
        Set<String> frames = new LinkedHashSet<>();
        String sso = origin(cfg.ssoBaseUrl);
        if (sso != null) {
            frames.add(sso);
            String h = host(cfg.ssoBaseUrl);
            if (h != null) {
                frames.add("https://" + h + ":8006");
            }
        }
        String fs = frames.isEmpty() ? "'none'" : String.join(" ", frames);
        return "default-src 'none'; script-src 'self'; style-src 'self'; connect-src 'self'" + (sso != null ? " " + sso : "")
            + "; frame-src " + fs + "; frame-ancestors 'none'; base-uri 'none'; form-action 'none'";
    }

    /** https://host[:port] of an https URL with a plain host name or address, else null (never anything to inject) */
    static String origin(String url) {
        try {
            URI u = new URI(url == null ? "" : url.trim());
            String h = u.getHost();
            if (!"https".equalsIgnoreCase(u.getScheme()) || h == null || !h.matches("[A-Za-z0-9.\\-]{1,253}")) {
                return null;
            }
            return "https://" + h.toLowerCase(java.util.Locale.ROOT) + (u.getPort() > 0 ? ":" + u.getPort() : "");
        } catch (Exception e) {
            return null;
        }
    }

    private static String host(String url) {
        String o = origin(url);
        return o == null ? null : o.substring("https://".length()).replaceFirst(":\\d+$", "");
    }

    private static byte[] load(String name) {
        try (InputStream in = TabPage.class.getResourceAsStream("/jt-zbr-pmg-tab/" + name)) {
            if (in == null) {
                return null;
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
            return out.toByteArray();
        } catch (IOException e) {
            return null;
        }
    }
}
