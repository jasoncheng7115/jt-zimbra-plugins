package io.github.jasoncheng7115.zbrai;

import java.io.IOException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicBoolean;

import javax.servlet.ServletException;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;

import org.json.JSONArray;
import org.json.JSONObject;

import com.zimbra.common.util.ZimbraLog;
import com.zimbra.cs.account.Account;
import com.zimbra.cs.account.AuthToken;
import com.zimbra.cs.account.Provisioning;
import com.zimbra.cs.extension.ExtensionHttpHandler;

/**
 * POST /service/extension/jt-zbr-ai-admin   body: {"action": ..., ...}   (admin port only)
 *
 *   get                                   → settings without key material ({"hasKey": bool} per server)
 *   save {"settings": {...}}              → validates, stores in LDAP, returns the new settings
 *   test {"server": {...}, "model", "allowExternal"}
 *                                         → models on the server + one real json_schema call
 *   models {"server": {...}, "allowExternal"} → {"ok", "models": [...]}  model list only (for the drop-down)
 *   jobs                                  → running jobs of this mailbox server (and those finished in the last 10 min)
 *   kill {"job"}                          → stops any user's job (audit-logged)
 *   stats {"days"}                        → per-day usage counters of this mailbox server, top users
 *
 * Requires: the request arrived on the admin port (zimbraAdminPort), a valid admin session of a
 * GLOBAL administrator (delegated / domain admins are refused), not a delegated session, CSRF
 * token + marker header. Every change is written to the audit log (keys only as "changed").
 */
public class AdminHandler extends ExtensionHttpHandler {

    private static final AtomicBoolean TESTING = new AtomicBoolean();
    /** model-list requests running at once (they are quick GETs; the page sends one per server) */
    private static final Semaphore LISTING = new Semaphore(5);

    @Override
    public String getPath() {
        return "/" + JtZbrAiExtension.NAME + "-admin";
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
            if (req.getLocalPort() != adminPort) {
                Anomalies.record("admin_wrong_port", Anomalies.HIGH, "", Anomalies.ip(req), "", 3);
                throw new Http.Reject(404, "not_found");
            }
            AuthToken at = Http.authenticate(req, true);
            Account admin = prov.getAccountById(at.getAccountId());
            if (!at.isAdmin() || admin == null || !admin.getBooleanAttr(Provisioning.A_zimbraIsAdminAccount, false)) {
                Anomalies.record("admin_denied", Anomalies.HIGH, Http.name(at), Anomalies.ip(req),
                    "");
                throw new Http.Reject(403, "global_admin_only");
            }
            JSONObject body = Http.readJson(req, 65536);
            switch (body.optString("action", "")) {
                case "get":
                    Http.sendJson(resp, 200, view(Settings.get()));
                    return;
                case "save":
                    save(admin.getName(), body, resp);
                    return;
                case "test":
                    test(body, resp);
                    return;
                case "models":
                    models(body, resp);
                    return;
                case "jobs":
                    Http.sendJson(resp, 200, new JSONObject().put("jobs", Jobs.list()).put("now", System.currentTimeMillis())
                        .put("server", prov.getLocalServer().getName()));
                    return;
                case "kill": {
                    Jobs.Job j = Jobs.kill(body.optString("job", null), admin.getName());
                    if (j == null) {
                        throw new Http.Reject(404, "job");
                    }
                    Audit.admin(admin.getName(), "stopped job of " + j.user + " (" + j.feature + ")");
                    Http.sendJson(resp, 200, new JSONObject().put("ok", true));
                    return;
                }
                case "anomalies":
                    Http.sendJson(resp, 200, Anomalies.list(Math.max(1, Math.min(30, body.optInt("days", 7))))
                        .put("server", prov.getLocalServer().getName()));
                    return;
                case "stats":
                    Http.sendJson(resp, 200, Stats.range(body.optInt("days", 30)).put("server", prov.getLocalServer().getName()));
                    return;
                default:
                    throw new Http.Reject(400, "action");
            }
        } catch (Http.Reject r) {
            Http.sendError(resp, r.status, r.code);
        } catch (Exception e) {
            ZimbraLog.extensions.warn("%s: admin request failed: %s", JtZbrAiExtension.NAME, e.getClass().getSimpleName());
            Http.sendError(resp, 500, "internal");
        }
    }

    private static JSONObject view(Settings s) throws org.json.JSONException {
        return new JSONObject().put("settings", s.adminView()).put("version", JtZbrAiExtension.version());
    }

    private void save(String admin, JSONObject body, HttpServletResponse resp) throws Exception {
        JSONObject in = body.optJSONObject("settings");
        if (in == null) {
            throw new Http.Reject(400, "settings");
        }
        Settings old = Settings.get();
        Settings next;
        try {
            next = Settings.merge(old, in);
        } catch (IllegalArgumentException e) {
            Http.sendJson(resp, 400, new JSONObject().put("error", "invalid").put("field", e.getMessage()));
            return;
        }
        Settings.save(next);
        Audit.admin(admin, "saved settings: " + describe(old, next));
        Http.sendJson(resp, 200, view(next));
    }

    /** Which parts changed, for the audit log. Key material is reported only as "key changed". */
    private static String describe(Settings old, Settings next) throws org.json.JSONException {
        StringBuilder sb = new StringBuilder();
        JSONObject o = old.adminView();
        JSONObject n = next.adminView();
        for (String k : new String[] { "servers", "allowExternal", "features", "limits" }) {
            if (!String.valueOf(o.opt(k)).equals(String.valueOf(n.opt(k)))) {
                sb.append(k).append(' ');
            }
        }
        JSONArray os = old.json.getJSONArray("servers");
        JSONArray ns = next.json.getJSONArray("servers");
        for (int i = 0; i < ns.length(); i++) {
            JSONObject s = ns.getJSONObject(i);
            String prevEnc = "";
            for (int j = 0; j < os.length(); j++) {
                if (os.getJSONObject(j).getString("id").equals(s.getString("id"))) {
                    prevEnc = os.getJSONObject(j).optString("keyEnc", "");
                }
            }
            if (!prevEnc.equals(s.optString("keyEnc", ""))) {
                sb.append("key-changed:").append(s.getString("id")).append(' ');
            }
        }
        sb.append("external=").append(next.allowExternal());
        return sb.length() == 0 ? "no change" : sb.toString().trim();
    }

    /** Model list of one server, for the model drop-down; no chat request, so it is quick. */
    private void models(JSONObject body, HttpServletResponse resp) throws Exception {
        JSONObject out = new JSONObject();
        Settings.Server s = server(body, out);
        if (s == null) {
            Http.sendJson(resp, 200, out);
            return;
        }
        if (!LISTING.tryAcquire()) {
            throw new Http.Reject(409, "busy");
        }
        try {
            out.put("ok", true).put("models", LlmClient.listModels(s, 15));
        } catch (LlmClient.LlmException e) {
            out.put("ok", false).put("error", e.code);
        } finally {
            LISTING.release();
        }
        Http.sendJson(resp, 200, out);
    }

    /**
     * The server described in body.server: URL checked by {@link UrlGuard}, external servers only when allowed,
     * key typed now or the stored one while id and URL are unchanged. null (and out.ok/error set) when refused.
     */
    private static Settings.Server server(JSONObject body, JSONObject out) throws Exception {
        JSONObject in = body.optJSONObject("server");
        if (in == null) {
            throw new Http.Reject(400, "server");
        }
        String url = in.optString("url", "").trim().replaceAll("/+$", "");
        UrlGuard.Kind kind;
        try {
            url = UrlGuard.parse(url).toString();
            kind = UrlGuard.classify(UrlGuard.parse(url));
        } catch (IllegalArgumentException e) {
            out.put("ok", false).put("error", "url_" + e.getMessage());
            return null;
        }
        if (kind == UrlGuard.Kind.EXTERNAL && !body.optBoolean("allowExternal", false)) {
            out.put("ok", false).put("error", "external_not_allowed");
            return null;
        }
        if (kind == UrlGuard.Kind.EXTERNAL && !url.toLowerCase(java.util.Locale.ROOT).startsWith("https://")) {
            out.put("ok", false).put("error", "external_needs_https");
            return null;
        }
        out.put("external", kind == UrlGuard.Kind.EXTERNAL);
        String key = in.optString("key", "");
        if (key.isEmpty()) {
            Settings.Server stored = Settings.get().server(in.optString("id", ""));
            if (stored != null && stored.url.equals(url) && stored.key != null) {
                key = stored.key;
            }
        }
        return new Settings.Server(in.optString("id", "test"), in.optString("name", "test"), url, key, false);
    }

    private void test(JSONObject body, HttpServletResponse resp) throws Exception {
        String model = body.optString("model", "").trim();
        JSONObject out = new JSONObject();
        Settings.Server s = server(body, out);
        if (s == null) {
            Http.sendJson(resp, 200, out);
            return;
        }

        if (!TESTING.compareAndSet(false, true)) {
            throw new Http.Reject(409, "test_running");
        }
        try {
            JSONArray models = LlmClient.listModels(s, 15);
            out.put("models", models);
            if (model.isEmpty()) {
                out.put("ok", true);
            } else {
                boolean found = false;
                for (int i = 0; i < models.length(); i++) {
                    found |= models.getString(i).equals(model);
                }
                out.put("modelFound", found);
                JSONObject schema = LlmClient.obj("{\"type\":\"object\",\"additionalProperties\":false,"
                    + "\"required\":[\"ok\",\"reply\"],\"properties\":{\"ok\":{\"type\":\"boolean\"},"
                    + "\"reply\":{\"type\":\"string\",\"maxLength\":20}}}");
                JSONArray msgs = new JSONArray()
                    .put(new JSONObject().put("role", "system").put("content", "You are a connectivity test. Answer with the JSON object only."))
                    .put(new JSONObject().put("role", "user").put("content", "Return ok=true and reply=\"pong\"."));
                LlmClient.Result r = LlmClient.chatJson(s, model, msgs, "ping", schema, 1024, 180,
                    a -> a.optBoolean("ok", false) ? null : "ok must be true");
                out.put("ok", true).put("schemaMode", r.mode).put("seconds", Math.round(r.seconds * 10) / 10.0)
                    .put("model", r.model);
            }
        } catch (LlmClient.LlmException e) {
            out.put("ok", false).put("error", e.code);
        } finally {
            TESTING.set(false);
        }
        Http.sendJson(resp, 200, out);
    }
}
