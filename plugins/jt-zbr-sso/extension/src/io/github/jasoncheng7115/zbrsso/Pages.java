package io.github.jasoncheng7115.zbrsso;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Enumeration;
import java.util.Locale;
import java.util.Properties;

import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;

/** The few pages this extension shows itself, in the language of the browser. Everything variable is escaped. */
final class Pages {

    private static final Pages EN = new Pages("en", null);
    private static final Pages ZH_TW = new Pages("zh_TW", EN);
    private static final Pages JA = new Pages("ja", EN);
    private static final String CSS = "body{margin:0;font:15px/1.6 -apple-system,'Segoe UI','Noto Sans','Noto Sans TC','Noto Sans JP',"
            + "'Microsoft JhengHei',Meiryo,sans-serif;background:#f3f5f7;color:#1f2933}"
            + "main{max-width:32rem;margin:12vh auto;padding:2rem;background:#fff;border:1px solid #d9dfe5;border-radius:8px}"
            + "h1{font-size:1.3rem;margin:0 0 .8rem}p{margin:0 0 1rem}a.b{display:inline-block;margin:.3rem .8rem 0 0;padding:.45rem 1.1rem;"
            + "border-radius:5px;background:#0067a5;color:#fff;text-decoration:none}a.l{color:#0067a5}button{padding:.45rem 1.1rem;border:0;border-radius:5px;background:#0067a5;color:#fff;font:inherit}small{color:#5b6b7a}"
            + "table{border-collapse:collapse;width:100%;margin:0 0 1rem}td{border-top:1px solid #d9dfe5;padding:.4rem .5rem .4rem 0;"
            + "vertical-align:top;overflow-wrap:anywhere}td:first-child{color:#5b6b7a;white-space:nowrap}"
            + "@media(prefers-color-scheme:dark){body{background:#15191d;color:#e4e8ec}main{background:#1f252b;border-color:#39424b}"
            + "a.l{color:#6db8ea}small,td:first-child{color:#9aa8b5}td{border-color:#39424b}}";

    private final String lang;
    private final Properties texts = new Properties();
    private final Pages other;

    private Pages(String lang, Pages other) {
        this.lang = lang;
        this.other = other;
        try (InputStream in = Pages.class.getResourceAsStream("pages_" + lang + ".properties");
                InputStreamReader r = new InputStreamReader(in, StandardCharsets.UTF_8)) {
            texts.load(r);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    static Pages of(HttpServletRequest req) {
        for (Enumeration<Locale> e = req.getLocales(); e.hasMoreElements();) {
            String l = e.nextElement().getLanguage();
            if ("zh".equals(l)) {
                return ZH_TW;
            }
            if ("ja".equals(l)) {
                return JA;
            }
            if ("en".equals(l)) {
                return EN;
            }
        }
        return EN;
    }

    String text(String key) {
        String v = texts.getProperty(key);
        return v != null ? v : other != null ? other.text(key) : key;
    }

    private static String esc(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&#39;");
    }

    private void send(HttpServletResponse resp, int status, String title, String body, String script, String head)
            throws IOException {
        String nonce = Rand.token();
        resp.setStatus(status);
        resp.setContentType("text/html; charset=utf-8");
        resp.setHeader("Cache-Control", "no-store");
        resp.setHeader("X-Content-Type-Options", "nosniff");
        resp.setHeader("X-Frame-Options", "DENY");
        resp.setHeader("Referrer-Policy", "no-referrer");
        resp.setHeader("Content-Security-Policy", "default-src 'none'; frame-ancestors 'none'; base-uri 'none'; form-action " + (body.contains("<form ") ? "'self'" : "'none'") + "; "
                + "style-src 'nonce-" + nonce + "'; script-src 'nonce-" + nonce + "'");
        String html = "<!DOCTYPE html><html lang=\"" + lang.replace('_', '-') + "\"><head><meta charset=\"utf-8\">"
                + "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\"><meta name=\"robots\" content=\"noindex\">" + head
                + "<title>" + esc(title) + "</title><style nonce=\"" + nonce + "\">" + CSS + "</style></head><body><main>" + body + "</main>"
                + (script.isEmpty() ? "" : "<script nonce=\"" + nonce + "\">" + script + "</script>") + "</body></html>";
        resp.getOutputStream().write(html.getBytes(StandardCharsets.UTF_8));
    }

    private String head(String title, String text) {
        return "<h1>" + esc(text(title)) + "</h1><p>" + esc(text(text)) + "</p>";
    }

    void show(HttpServletResponse resp, int status, String title, String text, String to, String label) throws IOException {
        send(resp, status, text(title), head(title, text) + "<a class=\"b\" href=\"" + esc(to) + "\">" + esc(text(label)) + "</a>", "", "");
    }

    /** Two ways to go on. */
    void choose(HttpServletResponse resp, String title, String text, String to, String label, String to2, String label2)
            throws IOException {
        send(resp, 200, text(title), head(title, text) + "<a class=\"b\" href=\"" + esc(to) + "\">" + esc(text(label))
                + "</a><a class=\"l\" href=\"" + esc(to2) + "\">" + esc(text(label2)) + "</a>", "", "");
    }

    /** The code is part of the page, so that the user can tell the administrator. */
    void refused(HttpServletResponse resp, String code) throws IOException {
        send(resp, 403, text("refused_title"), head("refused_title", "error_" + code)
                + "<a class=\"b\" href=\"/\">" + esc(text("again")) + "</a><a class=\"l\" href=\"/?ignoreLoginURL=1\">" + esc(text("local")) + "</a>"
                + "<p></p><small>" + esc(text("code")) + " " + esc(code) + "</small>", "", "");
    }

    void forward(HttpServletResponse resp, String to) throws IOException {
        send(resp, 200, text("open_title"), head("open_title", "open_text") + "<a class=\"b\" href=\"" + esc(to) + "\">" + esc(text("open")) + "</a>",
                "location.replace(\"" + to + "\");", "<noscript><meta http-equiv=\"refresh\" content=\"0;url=" + esc(to) + "\"></noscript>");
    }

    /** Sends the answer of a SAML provider once more, now from our own page: only then the browser sends our cookies with it. */
    void sendAgain(HttpServletResponse resp, String to, String answer, String state) throws IOException {
        send(resp, 200, text("open_title"), head("open_title", "saml_text") + "<form method=\"post\" action=\"" + esc(to) + "\">"
                + "<input type=\"hidden\" name=\"again\" value=\"1\"><input type=\"hidden\" name=\"RelayState\" value=\"" + esc(state)
                + "\"><input type=\"hidden\" name=\"SAMLResponse\" value=\"" + esc(answer) + "\"><button>" + esc(text("saml_go"))
                + "</button></form>", "document.forms[0].submit();", "");
    }

    void close(HttpServletResponse resp, String title, String text) throws IOException {
        send(resp, 200, text(title), head(title, text), "window.close();", "");
    }

    void table(HttpServletResponse resp, String title, String text, String[][] rows) throws IOException {
        StringBuilder b = new StringBuilder(head(title, text)).append("<table>");
        for (String[] r : rows) {
            b.append("<tr><td>").append(esc(text(r[0]))).append("</td><td>")
                    .append(esc(r[1] == null || "null".equals(r[1]) ? "-" : r[1])).append("</td></tr>");
        }
        send(resp, 200, text(title), b.append("</table>").toString(), "", "");
    }
}
