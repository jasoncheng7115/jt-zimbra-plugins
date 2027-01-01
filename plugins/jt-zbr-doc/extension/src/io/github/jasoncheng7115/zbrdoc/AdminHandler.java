package io.github.jasoncheng7115.zbrdoc;

import java.io.IOException;
import java.util.concurrent.atomic.AtomicBoolean;

import javax.servlet.ServletException;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;

import org.json.JSONObject;

import com.zimbra.common.util.ZimbraLog;
import com.zimbra.cs.account.Account;
import com.zimbra.cs.account.AuthToken;
import com.zimbra.cs.account.Provisioning;
import com.zimbra.cs.extension.ExtensionHttpHandler;

/**
 * POST /service/extension/jt-zbr-doc-admin   body: {"action": ..., ...}   (admin port only)
 *
 *   get                         → {"settings" (no secrets), "status": {serverId: discovery status}, "version", "server"}
 *   save {"settings", "rev"}    → validates and stores; 409 {"error":"stale"} when the stored rev differs
 *   test {"server": {...}}      → reads that URL's discovery now (no redirects, 10 s, 5 MB): formats, proof key
 *   regenerate                  → generation + 1: every access token becomes invalid at once
 *   sessions                    → recent opens and saves on this mailbox server (account, file name, time, doc server)
 *   anomalies {"days"}          → unusual use on this mailbox server
 *
 * Requires: the admin port (zimbraAdminPort), a GLOBAL administrator (delegated admins refused), not a delegated
 * session, CSRF token + X-JtZbrDoc: 1. Every change is audit-logged (secrets only as "changed").
 */
public class AdminHandler extends ExtensionHttpHandler {

    private static final AtomicBoolean TESTING = new AtomicBoolean();

    @Override
    public String getPath() {
        return "/" + JtZbrDocExtension.NAME + "-admin";
    }

    @Override
    public void doGet(HttpServletRequest req, HttpServletResponse resp) throws IOException, ServletException {
        resp.setHeader("Allow", "POST");
        Http.sendError(resp, 405, "method");
    }

    @Override
    public void doPost(HttpServletRequest req, HttpServletResponse resp) throws IOException, ServletException {
        try {
            Provisioning prov = Provisioning.getInstance();
            int adminPort = prov.getLocalServer().getIntAttr(Provisioning.A_zimbraAdminPort, 7071);
            // the connection's own local port (Jetty's end point); getLocalPort() only when that cannot be read
            int port = Anomalies.localPortStrict(req);
            if ((port > 0 ? port : req.getLocalPort()) != adminPort) {
                Anomalies.record("admin_wrong_port", Anomalies.HIGH, "", Anomalies.ip(req), "", 3);
                throw new Http.Reject(404, "not_found");
            }
            AuthToken at = Http.authenticate(req, true);
            Account admin = prov.getAccountById(at.getAccountId());
            if (!at.isAdmin() || admin == null || !admin.getBooleanAttr(Provisioning.A_zimbraIsAdminAccount, false)
                || !Provisioning.ACCOUNT_STATUS_ACTIVE.equals(admin.getAccountStatus(prov))) {
                Anomalies.record("admin_denied", Anomalies.HIGH, Http.name(at), Anomalies.ip(req), "");
                throw new Http.Reject(403, "global_admin_only");
            }
            JSONObject body = Http.readJson(req, 262144);
            String server = prov.getLocalServer().getName();
            switch (body.optString("action", "")) {
                case "get": {
                    Settings cur;
                    try {
                        cur = Settings.loadStrict();
                    } catch (Exception e) {
                        cur = Settings.get();
                    }
                    Http.sendJson(resp, 200, view(cur, true));
                    return;
                }
                case "save":
                    save(admin.getName(), body, resp);
                    return;
                case "test":
                    test(body, resp);
                    return;
                case "regenerate": {
                    Settings cur = Settings.loadStrict();
                    Settings next = cur.regenerated();
                    Settings.save(next, cur.rev());
                    Events.log("admin", "admin", admin.getName(), "what", "regenerated token key, generation "
                        + next.generation());
                    Http.sendJson(resp, 200, view(next, false));
                    return;
                }
                case "sessions":
                    Http.sendJson(resp, 200, new JSONObject().put("sessions", Events.sessions()).put("locks", Locks.size())
                        .put("server", server).put("now", System.currentTimeMillis()));
                    return;
                case "anomalies":
                    Http.sendJson(resp, 200, Anomalies.list(Math.max(1, Math.min(30, body.optInt("days", 7)))).put("server", server));
                    return;
                default:
                    throw new Http.Reject(400, "action");
            }
        } catch (Http.Reject r) {
            Http.sendError(resp, r.status, r.code);
        } catch (Settings.Stale e) {
            Http.sendJson(resp, 409, "{\"error\":\"stale\"}");
        } catch (Exception e) {
            ZimbraLog.extensions.warn("%s: admin request failed: %s", JtZbrDocExtension.NAME, e.getClass().getSimpleName());
            Http.sendError(resp, 500, "internal");
        }
    }

    private static JSONObject view(Settings s, boolean withStatus) throws Exception {
        long failing = Settings.failingSince();
        JSONObject o = new JSONObject().put("settings", s.adminView()).put("version", JtZbrDocExtension.version())
            .put("settingsUnreadableSince", failing > 0 ? (Object) failing : JSONObject.NULL)
            .put("settingsRejected", s.rejected != null ? (Object) s.rejected : JSONObject.NULL)   // what LDAP holds now
            .put("settingsRejectedRev", s.storedRev)
            .put("settingsRejectedCode", s.rejected != null ? (Object) Settings.rejectedCode(s.rejected) : JSONObject.NULL)
            .put("server", Provisioning.getInstance().getLocalServer().getName());
        if (withStatus) {
            JSONObject st = new JSONObject();
            long now = System.currentTimeMillis();
            java.util.Map<String, Integer> open = Bindings.openCounts(now, Routing.maxDocs(s));
            java.util.Map<String, Integer> bound = Bindings.boundCounts(now);
            for (Settings.Server sv : s.servers()) {
                Connector c = Connectors.get(sv.type);
                JSONObject one = c == null ? new JSONObject().put("ok", false).put("lastError", "type") : c.status(sv);
                one.put("kindMismatch", Settings.kindMismatch(sv.kind, one.optString("product", ""), one.optString("family", "")));
                one.put("open", open.getOrDefault(sv.id, 0));   // counted for busy / balance on this mailbox server
                one.put("bound", bound.getOrDefault(sv.id, 0));  // documents bound to it here (uncapped)
                Boolean up = Health.known(sv);
                if (up != null) {
                    one.put("up", up.booleanValue());
                }
                st.put(sv.id, one);
            }
            o.put("status", st);
        }
        return o;
    }

    private void save(String admin, JSONObject body, HttpServletResponse resp) throws Exception {
        JSONObject in = body.optJSONObject("settings");
        if (in == null) {
            throw new Http.Reject(400, "settings");
        }
        int rev = body.has("rev") ? body.optInt("rev", -1) : (in.has("rev") ? in.optInt("rev", -1) : -1);
        Settings old = Settings.loadStrict();
        Settings next;
        try {
            next = Settings.merge(old, in);
        } catch (IllegalArgumentException e) {
            Http.sendJson(resp, 400, new JSONObject().put("error", "invalid").put("field", e.getMessage()));
            return;
        }
        Settings.save(next, rev);
        Events.log("admin", "admin", admin, "what", "saved settings: " + Settings.describe(old, next));
        Http.sendJson(resp, 200, view(next, false));
    }

    private void test(JSONObject body, HttpServletResponse resp) throws Exception {
        JSONObject in = body.optJSONObject("server");
        if (in == null) {
            throw new Http.Reject(400, "server");
        }
        String kind = in.optString("kind", "oxool");
        String[] k = Settings.KINDS.get(kind);
        if (k == null) {
            Http.sendJson(resp, 200, new JSONObject().put("ok", false).put("error", "kind"));
            return;
        }
        String type = k[0];
        Connector c = Connectors.get(type);
        if (c == null) {
            Http.sendJson(resp, 200, new JSONObject().put("ok", false).put("error", "type"));
            return;
        }
        String url;
        try {
            url = Settings.serverUrl(in.optString("url", ""));
            Settings.checkNotZimbra(url, Settings.zimbraOrigins(Settings.get().zimbraUrl()));
        } catch (IllegalArgumentException e) {
            String m = e.getMessage();
            Http.sendJson(resp, 200, new JSONObject().put("ok", false).put("error",
                "servers.url_https".equals(m) ? "https" : "servers.url_zimbra".equals(m) ? "zimbra_origin" : "url"));
            return;
        }
        if (!TESTING.compareAndSet(false, true)) {
            throw new Http.Reject(409, "test_running");
        }
        try {
            Settings.Server s = new Settings.Server(new JSONObject().put("id", "test").put("kind", kind).put("type", type).put("url", url));
            JSONObject r = c.test(s);
            r.put("kindMismatch", Settings.kindMismatch(kind, r.optString("product", ""), r.optString("family", "")));
            Http.sendJson(resp, 200, r);
        } finally {
            TESTING.set(false);
        }
    }
}
