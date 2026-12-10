package io.github.jasoncheng7115.zbrdoc;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Map;

import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;

import com.zimbra.common.util.ZimbraLog;
import com.zimbra.cs.account.Account;
import com.zimbra.cs.account.AuthToken;

/**
 * POST /service/extension/jt-zbr-doc/host (form field "ticket").
 *
 * Needs the Zimbra session cookie and a one-time ticket from the user API "open" of the same account (Referer and
 * Origin are not used: the Modern zimlet posts from a blank tab it opened itself). The ticket is used up, an access
 * token is made, and the page posts it to the editor inside a full-page iframe (the token is in the form body,
 * never in a URL). Strict headers: no caching, no referrer, CSP that allows only the doc server as frame and form
 * target, frame-ancestors 'self', scripts and styles only with this response's nonce. The script drops
 * window.opener first, so a frame of the doc server cannot navigate the Zimbra tab that opened this one.
 */
final class HostPage {

    private static final SecureRandom RNG = new SecureRandom();

    /**
     * Sandbox of the editor frame. The same flags as the Classic zimlet's in-app frame (JtZbrDoc.FRAME_SANDBOX), so
     * the editor behaves the same in a Zimbra tab and in a browser tab: scripts, its own origin (cookies, WebSocket),
     * forms, pop-ups (help, print preview), downloads and dialogs; never top-level navigation of the page around it.
     * No allow-popups-to-escape-sandbox: a window the editor opens (for example a link in a hostile document) keeps
     * this sandbox, so it cannot navigate the Zimbra tab that opened the document (reverse tabnabbing).
     */
    static final String SANDBOX = "allow-scripts allow-same-origin allow-forms allow-popups allow-downloads allow-modals";

    private HostPage() {
    }

    static void post(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        long now = System.currentTimeMillis();
        String ip = Anomalies.ip(req);
        String lang = "en";
        String user = "";
        try {
            AuthToken at = Http.session(req, false);
            Account acct = Http.activeAccount(at.getAccountId());
            user = acct.getName();
            lang = Core.lang(acct);
            if (!Http.zimletEnabled(acct)) {
                throw new Http.Reject(403, "not_enabled");
            }
            String ticket = req.getParameter("ticket");   // a form post from the zimlet (not a WOPI request)
            Tickets.Ticket t = Tickets.take(ticket, acct.getId(), now);
            if (t == null) {
                Events.log("deny", "reason", "ticket", "user", user, "ip", ip);
                Anomalies.record("ticket_bad", Anomalies.WARN, user, ip, "unknown, used or expired open ticket", 3);
                throw new Http.Reject(403, "ticket");
            }
            Settings cfg = Settings.get();
            Settings.Server s = cfg.server(t.serverId);
            Connector conn = s == null || !s.enabled ? null : Connectors.get(s.type);   // see Wopi.usable
            if (conn == null) {
                throw new Http.Reject(503, "no_server");   // removed or disabled since the open
            }
            boolean edit = "edit".equals(t.mode) && !cfg.viewOnly();   // settings may have changed since "open"
            Tokens.Claims c = new Tokens.Claims(acct.getId(), t.fileId, edit ? "edit" : "view", now + cfg.tokenTtlMs(), Tokens.newId(), s.id);
            String token = Tokens.mint(Keys.tokenKey(cfg.generation()), c);
            Connector.Launch l = conn.launch(s, new Connector.LaunchRequest(t.fileId, t.ext, edit, token, c.exp, Core.lang(acct),
                Core.publicBase(acct, cfg)));
            if (browserOrigins(req).contains(l.origin)) {
                // the editor would run on the origin this page (and the Zimbra session) came from: never post the token there
                Events.log("deny", "reason", "zimbra_origin", "user", user, "server", s.id, "ip", ip);
                Anomalies.record("doc_server_on_zimbra_origin", Anomalies.HIGH, user, ip, s.id, 1);
                throw new Http.Reject(503, "no_server");
            }
            Events.log("open", "user", user, "file", t.name, "mode", edit ? "edit" : "view", "server", s.id, "ip", ip);
            Events.session("open", user, t.name, edit ? "edit" : "view", s.id);
            page(resp, t.name, l, lang);
        } catch (Http.Reject r) {
            if (r.code.equals("session")) {
                Anomalies.record("no_session", Anomalies.WARN, "", ip, "host page", 20);
            }
            error(resp, r.status, lang);
        } catch (Exception e) {
            ZimbraLog.extensions.warn("%s: host page failed: %s", JtZbrDocExtension.NAME, e.getClass().getSimpleName());
            error(resp, 500, lang);
        }
    }

    private static final java.util.regex.Pattern HOST_HDR = java.util.regex.Pattern.compile("^[A-Za-z0-9.\\-\\[\\]:]{1,300}$");

    /**
     * The origins the browser may have used for this request: the Host and X-Forwarded-Host headers (first value),
     * each with https and http. A header can be forged, but only to add origins, which can only cause a refusal.
     */
    static java.util.Set<String> browserOrigins(HttpServletRequest req) {
        java.util.Set<String> out = new java.util.HashSet<>();
        for (String hn : new String[] { "Host", "X-Forwarded-Host" }) {
            String h = req.getHeader(hn);
            if (h == null) {
                continue;
            }
            h = h.split(",", 2)[0].trim();
            if (!HOST_HDR.matcher(h).matches()) {
                continue;
            }
            for (String scheme : new String[] { "https", "http" }) {
                try {
                    out.add(Discovery.origin(scheme + "://" + h));
                } catch (Exception e) {
                    // not a usable host: skip
                }
            }
        }
        return out;
    }

    static String esc(String v) {
        StringBuilder sb = new StringBuilder(v.length() + 16);
        for (int i = 0; i < v.length(); i++) {
            char ch = v.charAt(i);
            switch (ch) {
                case '&': sb.append("&amp;"); break;
                case '<': sb.append("&lt;"); break;
                case '>': sb.append("&gt;"); break;
                case '"': sb.append("&quot;"); break;
                case '\'': sb.append("&#39;"); break;
                default: sb.append(ch);
            }
        }
        return sb.toString();
    }

    private static String nonce() {
        byte[] b = new byte[18];
        RNG.nextBytes(b);
        return java.util.Base64.getEncoder().encodeToString(b);
    }

    private static void headers(HttpServletResponse resp, String csp) {
        resp.setHeader("Cache-Control", "no-store");
        resp.setHeader("Pragma", "no-cache");
        resp.setHeader("Referrer-Policy", "no-referrer");
        resp.setHeader("X-Content-Type-Options", "nosniff");
        resp.setHeader("X-Frame-Options", "SAMEORIGIN");
        resp.setHeader("Cross-Origin-Opener-Policy", "same-origin");
        resp.setHeader("Content-Security-Policy", csp);
        resp.setContentType("text/html; charset=utf-8");
    }

    static void page(HttpServletResponse resp, String name, Connector.Launch l, String lang) throws IOException {
        String n = nonce();
        String o = l.origin;
        headers(resp, "default-src 'none'; frame-src " + o + "; form-action " + o + "; frame-ancestors 'self'; script-src 'nonce-" + n
            + "'; style-src 'nonce-" + n + "'; base-uri 'none'");
        StringBuilder f = new StringBuilder();
        for (Map.Entry<String, String> e : l.fields.entrySet()) {
            f.append("<input type=\"hidden\" name=\"").append(esc(e.getKey())).append("\" value=\"").append(esc(e.getValue())).append("\">");
        }
        String title = esc(name);
        String html = "<!doctype html><html lang=\"" + esc(lang) + "\"><head><meta charset=\"utf-8\">"
            + "<meta name=\"referrer\" content=\"no-referrer\"><meta name=\"color-scheme\" content=\"light dark\">"
            + "<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">"
            + "<title>" + title + "</title>"
            + "<style nonce=\"" + n + "\">html,body{margin:0;padding:0;height:100%;overflow:hidden}"
            + "iframe{display:block;border:0;width:100%;height:100%}"
            + "#jtzbrdoc_toast{position:fixed;left:50%;bottom:56px;transform:translateX(-50%);z-index:10;padding:8px 18px;"
            + "border-radius:18px;background:#1f2937;color:#fff;font:14px/1.4 sans-serif;box-shadow:0 2px 8px rgba(0,0,0,.3);"
            + "opacity:0;transition:opacity .25s;pointer-events:none}#jtzbrdoc_toast.on{opacity:1}</style></head><body>"
            + "<form id=\"f\" method=\"post\" action=\"" + esc(l.action) + "\" target=\"jtzbrdoc_editor\">" + f + "</form>"
            + "<iframe name=\"jtzbrdoc_editor\" id=\"jtzbrdoc_editor\" title=\"" + title + "\" sandbox=\"" + SANDBOX + "\" allowfullscreen"
            + " allow=\"clipboard-read " + esc(o) + "; clipboard-write " + esc(o) + "; fullscreen " + esc(o) + "\"></iframe>"
            + "<div id=\"jtzbrdoc_toast\" role=\"status\" aria-live=\"polite\"></div>"
            + "<script nonce=\"" + n + "\">try{window.opener=null;}catch(e){}"
            // a browser tab of its own (no Zimbra page around it, no opener, COOP) needs no sandbox, and without one
            // the editor can print; inside a Zimbra tab the sandbox stays (the Zimbra frame is sandboxed anyway)
            + "try{if(window.top===window.self){document.getElementById('jtzbrdoc_editor').removeAttribute('sandbox');}}catch(e){}"
            + saveNotice(o, savedText(lang))
            + "var f=document.getElementById('f');f.submit();f.parentNode.removeChild(f);</script></body></html>";
        resp.setStatus(200);
        resp.getOutputStream().write(html.getBytes(StandardCharsets.UTF_8));
    }

    static String savedText(String lang) {
        return lang.equals("zh-TW") ? "已儲存" : lang.equals("ja") ? "保存しました" : "Saved";
    }

    /**
     * Script part: "Saved" notice. The editor tells its parent (this page, PostMessageOrigin) when the document's
     * modified state changes; modified -> not modified means a save went through. Only messages from the editor frame
     * and the doc server's origin count; only MessageId and Values.Modified are read; text goes in with textContent.
     * The page answers Frame_Ready with Host_PostmessageReady, as the WOPI postMessage protocol expects.
     */
    static String saveNotice(String origin, String text) {
        return "var jo=" + org.json.JSONObject.quote(origin) + ",jt=" + org.json.JSONObject.quote(text) + ",jm=false,jh=null;"
            + "window.addEventListener('message',function(e){var fr=document.getElementById('jtzbrdoc_editor');"
            + "if(e.origin!==jo||!fr||e.source!==fr.contentWindow||typeof e.data!=='string'||e.data.length>65536){return;}"
            + "var m;try{m=JSON.parse(e.data);}catch(x){return;}if(!m||typeof m!=='object'){return;}var v=m.Values||{};"
            + "if(m.MessageId==='App_LoadingStatus'&&v.Status==='Frame_Ready'){fr.contentWindow.postMessage(JSON.stringify("
            + "{MessageId:'Host_PostmessageReady',SendTime:Date.now(),Values:{}}),jo);return;}"
            + "if(m.MessageId==='Doc_ModifiedStatus'){var now=v.Modified===true;if(jm&&!now){var t=document.getElementById('jtzbrdoc_toast');"
            + "t.textContent=jt;t.className='on';if(jh){clearTimeout(jh);}jh=setTimeout(function(){t.className='';},2500);}jm=now;}});";
    }

    static void error(HttpServletResponse resp, int status, String lang) throws IOException {
        if (resp.isCommitted()) {
            return;
        }
        String n = nonce();
        headers(resp, "default-src 'none'; style-src 'nonce-" + n + "'; frame-ancestors 'self'; base-uri 'none'; form-action 'none'");
        String title, msg;
        if (lang.equals("zh-TW")) {
            title = "無法開啟文件";
            msg = "連結已失效或沒有權限，請從 Zimbra 重新開啟文件。";
        } else if (lang.equals("ja")) {
            title = "文書を開けません";
            msg = "リンクの有効期限が切れているか、権限がありません。Zimbra から文書を開き直してください。";
        } else {
            title = "The document cannot be opened";
            msg = "The link is no longer valid or you have no permission. Open the document again from Zimbra.";
        }
        String html = "<!doctype html><html><head><meta charset=\"utf-8\"><meta name=\"color-scheme\" content=\"light dark\"><title>"
            + esc(title) + "</title><style nonce=\"" + n + "\">body{font-family:sans-serif;margin:2em}</style></head><body><h1>"
            + esc(title) + "</h1><p>" + esc(msg) + "</p></body></html>";
        resp.setStatus(status);
        resp.getOutputStream().write(html.getBytes(StandardCharsets.UTF_8));
    }
}
