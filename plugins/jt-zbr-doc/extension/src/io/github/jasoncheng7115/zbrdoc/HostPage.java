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
            Connector.LaunchRequest lr = new Connector.LaunchRequest(t.fileId, t.ext, edit, token, c.exp, Core.lang(acct),
                Core.publicBase(acct, cfg));
            lr.dark = "dark".equals(req.getParameter("theme"));   // form fields from the zimlet; anything else: light
            boolean pane = "1".equals(req.getParameter("pane")) && !edit;
            // 0.9.8: the Modern zimlet opened this page in the web client's own tab (a phone): the editor's close or back
            // button returns there with the browser history instead of leaving an empty page
            boolean back = "1".equals(req.getParameter("back"));
            Connector.Launch l = conn.launch(s, lr);
            if (browserOrigins(req).contains(l.origin)) {
                // the editor would run on the origin this page (and the Zimbra session) came from: never post the token there
                Events.log("deny", "reason", "zimbra_origin", "user", user, "server", s.id, "ip", ip);
                Anomalies.record("doc_server_on_zimbra_origin", Anomalies.HIGH, user, ip, s.id, 1);
                throw new Http.Reject(503, "no_server");
            }
            Events.log("open", "user", user, "file", t.name, "mode", edit ? "edit" : "view", "server", s.id, "ip", ip);
            Events.session("open", user, t.name, edit ? "edit" : "view", s.id);
            page(resp, t.name, l, lang, pane ? s.kind : null, docClass(t.ext), s.kind, edit, back);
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

    /** Every page here: a phone shows it at its own width instead of a zoomed-out 980 px desktop page. */
    static final String VIEWPORT = "<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">";

    static void page(HttpServletResponse resp, String name, Connector.Launch l, String lang) throws IOException {
        page(resp, name, l, lang, null, "", "oxool", false);
    }

    /** text, drawing, presentation or spreadsheet (by extension; only for the reading-pane fit, never for access). */
    static String docClass(String ext) {
        String e = ext == null ? "" : ext;
        if (e.matches("^(odt|ott|fodt|doc|docx|docm|dot|dotx|dotm|rtf|wpd)$")) {
            return "text";
        }
        if (e.matches("^(odg|otg|fodg|vsd|vsdx)$")) {
            return "drawing";
        }
        if (e.matches("^(odp|otp|fodp|ppt|pptx|pptm|pot|potx|potm|pps|ppsx)$")) {
            return "presentation";
        }
        return "spreadsheet";
    }

    /**
     * paneKind: the kind of the doc server when this page is the Briefcase reading-pane preview (read only), else
     * null. docClass: see {@link #docClass}. kind: the server's configured kind (how its editor talks to this page);
     * edit: opened for editing.
     */
    static void page(HttpServletResponse resp, String name, Connector.Launch l, String lang, String paneKind, String docClass,
        String kind, boolean edit) throws IOException {
        page(resp, name, l, lang, paneKind, docClass, kind, edit, false);
    }

    static void page(HttpServletResponse resp, String name, Connector.Launch l, String lang, String paneKind, String docClass,
        String kind, boolean edit, boolean back) throws IOException {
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
            + VIEWPORT
            + "<title>" + title + "</title>"
            + "<style nonce=\"" + n + "\">html,body{margin:0;padding:0;height:100%;overflow:hidden}"
            + "iframe{display:block;border:0;width:100%;height:100%}.jtnote{font:16px/1.4 sans-serif;margin:2em}"
            + "#jtzbrdoc_toast{position:fixed;left:50%;bottom:56px;transform:translateX(-50%);z-index:10;padding:8px 18px;"
            + "border-radius:18px;background:#1f2937;color:#fff;font:14px/1.4 sans-serif;box-shadow:0 2px 8px rgba(0,0,0,.3);"
            + "opacity:0;transition:opacity .25s;pointer-events:none}#jtzbrdoc_toast.on{opacity:1}</style></head><body>"
            + "<form id=\"f\" method=\"post\" action=\"" + esc(l.action) + "\" target=\"jtzbrdoc_editor\">" + f + "</form>"
            + "<iframe name=\"jtzbrdoc_editor\" id=\"jtzbrdoc_editor\" title=\"" + title + "\" sandbox=\"" + SANDBOX + "\" allowfullscreen"
            + " allow=\"clipboard-read " + esc(o) + "; clipboard-write " + esc(o) + "; fullscreen " + esc(o) + "\"></iframe>"
            + "<div id=\"jtzbrdoc_toast\" role=\"status\" aria-live=\"polite\"></div>"
            + "<script nonce=\"" + n + "\">try{window.opener=null;}catch(e){}"
            // the browser must never post this form again from its history (reload, back, a frame the browser reloads:
            // Firefox shows "Document Expired"): the entry becomes a plain GET, which answers with reloaded()
            + "try{history.replaceState(null,'',location.href);}catch(e){}"
            // a browser tab of its own (no Zimbra page around it, no opener, COOP) needs no sandbox, and without one
            // the editor can print; inside a Zimbra tab the sandbox stays (the Zimbra frame is sandboxed anyway)
            + "try{if(window.top===window.self){document.getElementById('jtzbrdoc_editor').removeAttribute('sandbox');}}catch(e){}"
            + saveNotice(o, "ncods".equals(kind) ? closeSaveText(lang) : savedText(lang), paneKind, docClass, againText(lang),
                kind, edit)
            + "var jh0=history.length,jclosed=false;"
            + closeScript(back)
            + "var f=document.getElementById('f');f.submit();f.parentNode.removeChild(f);</script></body></html>";
        resp.setStatus(200);
        resp.getOutputStream().write(html.getBytes(StandardCharsets.UTF_8));
    }

    static String againText(String lang) {
        return lang.equals("zh-TW") ? "請從 Zimbra 重新開啟文件。" : lang.equals("ja") ? "Zimbra から文書を開き直してください。"
            : "Open the document again from Zimbra.";
    }

    static String savedText(String lang) {
        return lang.equals("zh-TW") ? "已儲存" : lang.equals("ja") ? "保存しました" : "Saved";
    }

    /**
     * The editor's close or back button (WOPI postMessage UI_Close; the phone layout of Collabora Online and OxOffice
     * Online always shows one) closes the document and then leaves an empty page. In a browser tab of its own this page
     * goes back instead: to the web client when the zimlet opened it in the web client's tab ("back"), otherwise the tab
     * is closed (it was opened by the zimlet, so the browser allows it). Inside a Zimbra tab nothing changes. Only
     * messages from the editor frame and its origin count, as in saveNotice.
     */
    static String closeScript(boolean back) {
        return "window.addEventListener('message',function(e){var fr=document.getElementById('jtzbrdoc_editor');"
            + "if(e.origin!==jo||!fr||e.source!==fr.contentWindow||typeof e.data!=='string'||e.data.length>65536){return;}"
            + "var m;try{m=JSON.parse(e.data);}catch(x){return;}"
            + "if(!m||m.MessageId!=='UI_Close'||window.top!==window.self||jclosed){return;}jclosed=true;"
            // back: the Navigation API lists this tab's top-level entries of this origin only (no editor frame entries),
            // so the entry before this page is the web client whatever the frame added or the browser dropped (Chrome
            // keeps 50). Without it, one step past the frame's entries (k: what the frame added; fails safe, no retry:
            // a retry could step past the web client while it is still loading)
            + (back ? "try{if(window.navigation&&navigation.currentEntry){var en=navigation.entries(),i=navigation.currentEntry.index;"
                + "if(i>0&&en[i-1]){navigation.traverseTo(en[i-1].key);return;}}}catch(x){}"
                + "var k=history.length-jh0;history.go(-(k>0?k+1:1));"
                : "try{window.close();}catch(x){}")
            + "});";
    }

    /** NCODS writes back only after the last editor closes the document: shown once when it loads for editing. */
    static String closeSaveText(String lang) {
        return lang.equals("zh-TW") ? "關閉編輯器後，修改才會存回公事包。"
            : lang.equals("ja") ? "変更内容は、エディターを閉じたときにブリーフケースに保存されます。"
            : "Changes are saved to the Briefcase when you close the editor.";
    }

    /**
     * Script part: "Saved" notice. The editor tells its parent (this page, PostMessageOrigin) when the document's
     * modified state changes; modified -> not modified means a save went through. Only messages from the editor frame
     * and the doc server's origin count; only MessageId and Values.Modified are read; text goes in with textContent.
     * The page answers Frame_Ready with Host_PostmessageReady, as the WOPI postMessage protocol expects.
     */
    static String saveNotice(String origin, String text) {
        return saveNotice(origin, text, null, "", "", "oxool", false);
    }

    /**
     * Also, in the reading-pane preview (paneKind != null):
     *  - Collabora Online, text documents: the editor fits the page width to its frame once, when the document
     *    loads, and keeps that zoom afterwards. The frame starts as narrow as a whole portrait page needs to fit the
     *    height (A4, the editor's bars about 70 px) and gets its full width back two seconds after Document_Loaded,
     *    so the whole first page shows. Nothing is sent to the editor for this.
     *  - OxOOL: its status bar does not wrap, so in a narrow pane the zoom controls at its right end were cut off; the
     *    page style, word count and read-only items are removed from it (WOPI postMessage Remove_Statusbar_Element).
     * Only App_LoadingStatus and Doc_ModifiedStatus from the editor frame and its origin are acted on.
     *
     * Editor reloads: a document server can tell its page to reload (Collabora / OxOOL "reload"). The page came from
     * a form post, which Firefox does not post again ("Document Expired"). When the editor frame loads again and no
     * Frame_Ready follows that load within 10 seconds (both editors send Frame_Ready after their page's load event;
     * measured with OxOOL 5.0.1 and Collabora 26.04), the page asks the Zimbra page around it ("jtzbrdoc-reopen", same origin)
     * to open the document again with a new ticket; in a browser tab of its own it says to open it again from Zimbra.
     *
     * Nextcloud Office Document Server (kind "ncods", Euro-Office): its editor sends no Frame_Ready and no
     * Doc_ModifiedStatus; it sends App_LoadingStatus "Document_Loaded" once the document is open, which counts as
     * ready here (within 30 seconds of a frame load, since it comes after the whole document has loaded). It saves to
     * the Briefcase only after the last editor leaves, so instead of "Saved" the page shows `text` once, when the
     * document loads for editing. The reading-pane fit and status-bar trimming are not used with it.
     */
    static String saveNotice(String origin, String text, String paneKind, String docClass, String again, String kind, boolean edit) {
        boolean fit = "collabora".equals(paneKind) && "text".equals(docClass);
        boolean bar = "oxool".equals(paneKind);
        boolean eo = "ncods".equals(kind);
        return "var jo=" + org.json.JSONObject.quote(origin) + ",jt=" + org.json.JSONObject.quote(text) + ",jm=false,jh=null,jw=false,"
            + "ja=" + org.json.JSONObject.quote(again) + ",jready=0,jlast=0,jgone=false,jonce=false;"
            + "(function(){var fr=document.getElementById('jtzbrdoc_editor');fr.addEventListener('load',function(){var prev=jlast,me=Date.now();"
            + "jlast=me;if(!prev){return;}setTimeout(function(){if(jready>=me||jgone){return;}jgone=true;"
            + "if(window.top!==window.self){try{parent.postMessage('jtzbrdoc-reopen',location.protocol+'//'+location.host);}catch(x){}}"
            + "else{var d=document.createElement('p');d.textContent=ja;d.className='jtnote';"
            + "fr.parentNode.replaceChild(d,fr);}}," + (eo ? "30000" : "10000") + ");});})();"
            + "function jtoast(ms){var t=document.getElementById('jtzbrdoc_toast');t.textContent=jt;t.className='on';"
            + "if(jh){clearTimeout(jh);}jh=setTimeout(function(){t.className='';},ms);}"
            + (fit ? "(function(){var fr=document.getElementById('jtzbrdoc_editor'),W=window.innerWidth,H=window.innerHeight;"
                + "var w=Math.round((H-70)/1.414+40);if(w>=260&&w<W-20){fr.style.width=w+'px';fr.style.margin='0 auto';jw=true;}})();" : "")
            + "function jpost(id,v){var fr=document.getElementById('jtzbrdoc_editor');fr.contentWindow.postMessage(JSON.stringify("
            + "{MessageId:id,SendTime:Date.now(),Values:v}),jo);}"
            + "window.addEventListener('message',function(e){var fr=document.getElementById('jtzbrdoc_editor');"
            + "if(e.origin!==jo||!fr||e.source!==fr.contentWindow||typeof e.data!=='string'||e.data.length>65536){return;}"
            + "var m;try{m=JSON.parse(e.data);}catch(x){return;}if(!m||typeof m!=='object'){return;}var v=m.Values||{};"
            + "if(m.MessageId==='App_LoadingStatus'&&v.Status==='Frame_Ready'){jready=Date.now();jpost('Host_PostmessageReady',{});return;}"
            + "if(m.MessageId==='App_LoadingStatus'&&v.Status==='Document_Loaded'){"
            + (eo ? "jready=Date.now();" + (edit ? "if(!jonce){jonce=true;jtoast(8000);}" : "") : "")
            + (fit ? "if(jw){jw=false;setTimeout(function(){fr.style.width='';fr.style.margin='';},2000);}" : "")
            + (bar ? "var ids=['PageStyleName','pagestylebreak','StateWordCount','break2','PermissionMode','break8'];"
                + "if(window.innerWidth<520){ids=ids.concat(['search','searchprev','searchnext','cancelsearch','break1']);}"
                + "ids.forEach(function(i){jpost('Remove_Statusbar_Element',{id:i});});" : "")
            + "return;}"
            + (eo ? "});" : "if(m.MessageId==='Doc_ModifiedStatus'){var now=v.Modified===true;if(jm&&!now){jtoast(2500);}jm=now;}});")
            + (paneKind == null ? "" : READY);
    }

    /**
     * Script part, reading pane only: tells the Zimbra page around this one (same origin) once that the editor answered
     * ("jtzbrdoc-ready"). Without that word the Modern zimlet offers Zimbra's own preview after a while. The message
     * carries no data; the same source and origin rules as in saveNotice.
     */
    private static final String READY = "(function(){var said=false;window.addEventListener('message',function(e){"
        + "var fr=document.getElementById('jtzbrdoc_editor');"
        + "if(said||e.origin!==jo||!fr||e.source!==fr.contentWindow||typeof e.data!=='string'||e.data.length>65536){return;}"
        + "var m;try{m=JSON.parse(e.data);}catch(x){return;}if(!m||m.MessageId!=='App_LoadingStatus'||window.top===window.self){return;}"
        + "said=true;try{parent.postMessage('jtzbrdoc-ready',location.protocol+'//'+location.host);}catch(x){}});})();";

    /**
     * GET of the host page: what a browser loads when it reloads the page or goes back to it in its history (the host
     * page replaces its POST entry with a GET, see page()). No ticket, no token, no editor: a short note, and the
     * marker data-jtzbrdoc="reload" that the Classic zimlet looks for to open its reading-pane preview again with a
     * new ticket.
     */
    static void reloaded(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        String lang = "en";
        try {
            lang = Core.lang(Http.activeAccount(Http.session(req, false).getAccountId()));
        } catch (Exception e) {
            // no session: English
        }
        String n = nonce();
        headers(resp, "default-src 'none'; style-src 'nonce-" + n + "'; frame-ancestors 'self'; base-uri 'none'; form-action 'none'");
        String msg = lang.equals("zh-TW") ? "請從 Zimbra 重新開啟文件。" : lang.equals("ja") ? "Zimbra から文書を開き直してください。"
            : "Open the document again from Zimbra.";
        String html = "<!doctype html><html data-jtzbrdoc=\"reload\"><head><meta charset=\"utf-8\"><meta name=\"color-scheme\" "
            + "content=\"light dark\">" + VIEWPORT + "<title>jt-zbr-doc</title><style nonce=\"" + n + "\">body{font-family:sans-serif;margin:2em}</style>"
            + "</head><body><p>" + esc(msg) + "</p></body></html>";
        resp.setStatus(200);
        resp.getOutputStream().write(html.getBytes(StandardCharsets.UTF_8));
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
        String html = "<!doctype html><html><head><meta charset=\"utf-8\"><meta name=\"color-scheme\" content=\"light dark\">" + VIEWPORT
            + "<title>" + esc(title) + "</title><style nonce=\"" + n + "\">body{font-family:sans-serif;margin:2em}</style></head><body><h1>"
            + esc(title) + "</h1><p>" + esc(msg) + "</p></body></html>";
        resp.setStatus(status);
        resp.getOutputStream().write(html.getBytes(StandardCharsets.UTF_8));
    }
}
