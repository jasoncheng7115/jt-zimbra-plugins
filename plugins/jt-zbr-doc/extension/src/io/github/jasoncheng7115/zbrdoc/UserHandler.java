package io.github.jasoncheng7115.zbrdoc;

import java.io.IOException;
import java.util.Map;

import javax.servlet.ServletException;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;

import org.json.JSONObject;

import com.zimbra.common.util.ZimbraLog;
import com.zimbra.cs.account.Account;
import com.zimbra.cs.account.AuthToken;
import com.zimbra.cs.extension.ExtensionHttpHandler;

/**
 * /service/extension/jt-zbr-doc and everything below it:
 *
 *   POST ""                  user API, JSON {"action": ...}: info, open, saveAttachment (see PLAN 11.2), convert and
 *                            convertStatus (see {@link Convert})
 *   GET /converted           where a converted copy's HostEditUrl points: a short note, see {@link Convert}
 *   POST /host               host page (form field "ticket"), see {@link HostPage}; GET /host: HostPage.reloaded
 *   GET|POST /wopi/files/... doc server callbacks, see {@link Wopi}
 *   GET|POST /fwd/...        requests forwarded from another mailbox server, see {@link Forward}
 *
 * User API: valid non-delegated session + X-Zimbra-Csrf-Token + X-JtZbrDoc: 1, active account, the jt_zbr_doc zimlet
 * enabled for the account. Who the user is comes only from the session; every permission is checked on the server.
 */
public class UserHandler extends ExtensionHttpHandler {

    /** per account, checked before any mailbox work: "open" 60 and "saveAttachment" 20 per minute */
    static final RateLimit OPEN_RATE = new RateLimit(60, 60_000L, 50_000);
    static final RateLimit SAVE_RATE = new RateLimit(20, 60_000L, 50_000);

    @Override
    public String getPath() {
        return "/" + JtZbrDocExtension.NAME;
    }

    @Override
    public void doGet(HttpServletRequest req, HttpServletResponse resp) throws IOException, ServletException {
        route(req, resp, "GET");
    }

    @Override
    public void doPost(HttpServletRequest req, HttpServletResponse resp) throws IOException, ServletException {
        route(req, resp, "POST");
    }

    private void route(HttpServletRequest req, HttpServletResponse resp, String method) throws IOException {
        // Zimbra names the request thread after the full URL, and mailbox.log prints the thread name on every line:
        // without the query string, WOPI access tokens do not end up in the lines written while this request runs.
        Thread th = Thread.currentThread();
        String threadName = th.getName();
        int q = threadName.indexOf('?');
        if (q > 0) {
            th.setName(threadName.substring(0, q));
        }
        try {
            route0(req, resp, method);
        } finally {
            th.setName(threadName);
        }
    }

    private void route0(HttpServletRequest req, HttpServletResponse resp, String method) throws IOException {
        String sub = Http.sub(req, JtZbrDocExtension.NAME);
        try {
            if (sub == null || !(sub.isEmpty() || sub.startsWith("/"))) {
                Http.sendStatus(resp, 404);
            } else if (sub.isEmpty()) {
                if (!"POST".equals(method)) {
                    resp.setHeader("Allow", "POST");
                    Http.sendError(resp, 405, "method");
                } else {
                    api(req, resp);
                }
            } else if (sub.equals("/host")) {
                if ("GET".equals(method)) {
                    HostPage.reloaded(req, resp);   // a reload or history entry of the host page: never the editor again
                } else if (!"POST".equals(method)) {
                    resp.setHeader("Allow", "GET, POST");
                    Http.sendStatus(resp, 405);
                } else {
                    HostPage.post(req, resp);
                }
            } else if (sub.equals(Convert.CONVERTED_PATH) && "GET".equals(method)) {
                Convert.convertedPage(req, resp);
            } else if (sub.startsWith("/fwd/")) {
                Forward.receive(req, resp, method, sub.substring(4));
            } else {
                for (Connector c : Connectors.all()) {
                    if (sub.startsWith(c.callbackPrefix())) {
                        c.callback(req, resp, method, sub, false);
                        return;
                    }
                }
                Http.sendStatus(resp, 404);
            }
        } catch (Exception e) {
            ZimbraLog.extensions.warn("%s: request failed: %s", JtZbrDocExtension.NAME, e.getClass().getSimpleName());
            if (!resp.isCommitted()) {
                Http.sendStatus(resp, 500);
            }
        }
    }

    // ---------------------------------------------------------------- user API

    private void api(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        String user = "";
        try {
            AuthToken at = Http.authenticate(req, false);
            user = Http.name(at);
            Account acct = Http.activeAccount(at.getAccountId());
            if (!Http.zimletEnabled(acct)) {
                throw new Http.Reject(403, "not_enabled");
            }
            JSONObject body = Http.readJson(req, 8192);
            switch (body.optString("action", "")) {
                case "info":
                    info(resp);
                    return;
                case "open":
                    open(acct, body, req, resp);
                    return;
                case "saveAttachment":
                    saveAttachment(acct, body, req, resp);
                    return;
                case "convert":
                    Convert.start(acct, body, req, resp);
                    return;
                case "convertStatus":
                    Convert.status(acct, body, resp);
                    return;
                default:
                    throw new Http.Reject(400, "action");
            }
        } catch (Http.Reject r) {
            unusual(r.code, user, req);
            Http.sendError(resp, r.status, r.code);
        } catch (Exception e) {
            ZimbraLog.extensions.warn("%s: user request failed: %s", JtZbrDocExtension.NAME, e.getClass().getSimpleName());
            Http.sendError(resp, 500, "internal");
        }
    }

    private static void unusual(String code, String user, HttpServletRequest req) {
        String ip = Anomalies.ip(req);
        switch (code) {
            case "session":
                Anomalies.record("no_session", Anomalies.WARN, "", ip, "", 20);
                break;
            case "not_enabled":
                Anomalies.record("not_enabled", Anomalies.WARN, user, ip, "");
                break;
            case "body": case "too_large": case "action": case "id": case "mode": case "src": case "revision":
                Anomalies.record("bad_request", Anomalies.WARN, user, ip, code);
                break;
            case "not_found":
                Anomalies.record("item_not_found", Anomalies.WARN, user, ip, "", 5);
                break;
            case "rate":
                Anomalies.record("rate_limited", Anomalies.WARN, user, ip, "", 1);
                break;
            default:
                break;
        }
    }

    private void info(HttpServletResponse resp) throws Exception {
        Settings cfg = Settings.get();
        JSONObject formats = new JSONObject();
        for (Map.Entry<String, boolean[]> e : Core.formats(cfg).entrySet()) {
            JSONObject f = new JSONObject().put("view", e.getValue()[0]).put("edit", e.getValue()[1]);
            if (!e.getValue()[1]) {
                Convert.Offer o = Convert.offer(cfg, e.getKey(), Routing.FETCHING);
                if (o != null) {
                    f.put("convert", o.target);   // no server edits it, NCODS converts it (PLAN 14)
                }
            }
            formats.put(e.getKey(), f);
        }
        Http.sendJson(resp, 200, new JSONObject().put("version", JtZbrDocExtension.version())
            .put("enabled", cfg.anyEnabled()).put("viewOnly", cfg.viewOnly()).put("openIn", cfg.openIn())
            .put("zimbraDocs", cfg.zimbraDocs()).put("hideZimbraDocs", cfg.hidesZimbraDocs()).put("maxSize", cfg.maxBytes())
            .put("formats", formats));
    }

    private void open(Account acct, JSONObject body, HttpServletRequest req, HttpServletResponse resp) throws Exception {
        if (!OPEN_RATE.allow(acct.getId().toLowerCase(java.util.Locale.ROOT), System.currentTimeMillis())) {
            throw new Http.Reject(429, "rate");
        }
        String src = body.optString("src", "");
        String mode = body.optString("mode", "view");
        if (!mode.equals("view") && !mode.equals("edit")) {
            throw new Http.Reject(400, "mode");
        }
        Store.Ref ref;
        if (src.equals("doc")) {
            ref = Store.fromClient(body.optString("id", null), acct.getId(), false, null);
            int ver = Store.clientVersion(body.opt("ver"));
            if (ver < 0) {
                throw new Http.Reject(400, "id");
            }
            if (ref != null && ver > 0) {
                if (mode.equals("edit")) {
                    throw new Http.Reject(403, "revision");   // older versions: view only
                }
                ref = new Store.Ref(false, ref.ownerId, ref.id, null, ver);
            }
        } else if (src.equals("att")) {
            ref = Store.fromClient(body.optString("msgId", null), acct.getId(), true, body.optString("part", null));
            if (ref != null && mode.equals("edit")) {
                throw new Http.Reject(403, "perm");   // attachments: view only (save to Briefcase to edit)
            }
        } else {
            throw new Http.Reject(400, "src");
        }
        if (ref == null) {
            throw new Http.Reject(400, "id");
        }
        Settings cfg = Settings.get();
        long now = System.currentTimeMillis();
        boolean edit = mode.equals("edit");
        Account owner = Store.owner(ref);
        Store.Meta m;
        Settings.Server s;
        if (Store.local(owner)) {
            m = Store.meta(acct, owner, ref, cfg.maxBytes());
            checkOpen(cfg, acct, m, edit);
            s = Routing.route(cfg, ref.fileId(), m.ext, edit, acct.getId(), acct.getName(), m.name);
        } else {
            // the owner's mailbox server routes (it keeps the file's binding and sees the doc server's requests)
            Forward.Routed r = Forward.meta(owner, acct.getId(), ref.fileId(), cfg.maxBytes(), edit);
            m = r.meta;
            checkOpen(cfg, acct, m, edit);
            if (r.error != null) {
                throw Routing.reject(r.error);
            }
            if (r.routed) {
                s = cfg.server(r.server);
                if (s == null || !s.enabled) {
                    // chosen with settings this server has not loaded yet (cached up to a minute): try again shortly
                    Events.log("deny", "reason", "settings_differ", "user", acct.getName(), "file", m.name);
                    throw new Http.Reject(503, "busy");
                }
            } else {   // an older home server that does not route: choose here, without a binding
                Routing.warm(cfg);
                Router.Pick p = Router.choose(cfg, m.ext, edit, null, Routing.LIVE);
                if (p.server == null) {
                    Events.log("deny", "reason", p.error, "op", edit ? "open_edit" : "open_view", "user", acct.getName(),
                        "file", m.name);
                    throw Routing.reject(p.error);
                }
                s = p.server;
            }
        }
        Connector conn = Connectors.get(s.type);
        Connector.Formats f = conn == null ? null : Routing.formats(s);
        if (!Router.supports(f, m.ext, edit)) {
            throw new Http.Reject(503, "busy");   // changed since the routing decision
        }
        String ext = m.ext;
        Anomalies.record("open_burst", Anomalies.WARN, acct.getName(), Anomalies.ip(req), "many documents opened", 100);
        String ticket = Tickets.create(acct.getId(), ref.fileId(), mode, s.id, m.name, ext, now);
        if (ticket == null) {
            throw new Http.Reject(429, "rate");
        }
        Http.sendJson(resp, 200, new JSONObject().put("ticket", ticket).put("name", m.name).put("mode", mode));
    }

    /** Checks of an open that do not depend on the doc server (the same on the owner's mailbox server). */
    static void checkOpen(Settings cfg, Account acct, Store.Meta m, boolean edit) throws Http.Reject {
        if (!cfg.formatAllowed(m.ext)) {
            throw new Http.Reject(415, "format");
        }
        if (m.size < 0 || m.size > cfg.maxBytes()) {
            throw new Http.Reject(413, "size");
        }
        if (edit) {
            if (cfg.viewOnly()) {
                throw new Http.Reject(403, "view_only");
            }
            if (!m.canWrite) {
                Events.log("deny", "reason", "perm", "op", "open_edit", "user", acct.getName(), "file", m.name);
                throw new Http.Reject(403, "perm");
            }
        }
    }

    private void saveAttachment(Account acct, JSONObject body, HttpServletRequest req, HttpServletResponse resp) throws Exception {
        if (!SAVE_RATE.allow(acct.getId().toLowerCase(java.util.Locale.ROOT), System.currentTimeMillis())) {
            throw new Http.Reject(429, "rate");
        }
        Store.Ref ref = Store.fromClient(body.optString("msgId", null), acct.getId(), true, body.optString("part", null));
        if (ref == null) {
            throw new Http.Reject(400, "id");
        }
        Object folder = body.opt("folderId");
        String folderId = folder == null || folder == JSONObject.NULL ? null : String.valueOf(folder);
        String name = body.optString("name", "");
        if (name.length() > 1000) {
            throw new Http.Reject(400, "name");
        }
        Settings cfg = Settings.get();
        Account owner = Store.owner(ref);
        if (!Store.local(owner)) {
            throw new Http.Reject(400, "remote");
        }
        Store.Meta m = Store.meta(acct, owner, ref, cfg.maxBytes());
        if (!Core.formats(cfg).containsKey(m.ext)) {
            throw new Http.Reject(415, "format");
        }
        if (m.size < 0) {
            throw new Http.Reject(413, "size");
        }
        Anomalies.record("save_burst", Anomalies.WARN, acct.getName(), Anomalies.ip(req), "many attachments saved", 60);
        Store.Saved s = Store.saveAttachment(acct, ref, owner, folderId, name, cfg.maxBytes());
        Events.log("save", "op", "attachment_to_briefcase", "user", acct.getName(), "file", s.name);
        Http.sendJson(resp, 200, new JSONObject().put("id", s.clientId).put("name", s.name).put("ver", s.version));
    }
}
