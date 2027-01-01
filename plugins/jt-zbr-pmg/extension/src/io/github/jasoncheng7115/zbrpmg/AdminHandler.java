package io.github.jasoncheng7115.zbrpmg;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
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
import com.zimbra.cs.account.Server;
import com.zimbra.cs.extension.ExtensionHttpHandler;
import com.zimbra.cs.service.AuthProvider;
import com.zimbra.cs.servlet.util.CsrfUtil;

/**
 * POST /service/extension/jt-zbr-pmg-admin   body: {"action": ..., ...}   (admin port only)
 *
 *   get                              → {"values": {key: value} of this server's file, "shared", "local", "console":
 *                                       {"rev","by","at"} or null, "applied", "server", "servers", "version"}
 *   test {"values"}                  → connection test with these values (nothing is saved)
 *   save {"values", "rev", "force"?} → checks every value, runs the connection test (a failure stops the save unless
 *                                       force), stores the shared keys in LDAP (every mailbox server applies them within a
 *                                       minute) and writes this server's config.properties; 409 {"error":"stale"} when
 *                                       someone saved since rev was read
 *   status                           → checklist of this server + PMG's own settings (read only)
 *   activity                         → recent actions on this server (who opened the quarantine, trusted / blocked whom)
 *   anomalies {"days"}               → unusual use on this server
 *
 * Requires: the admin port (zimbraAdminPort), a GLOBAL administrator (delegated admins refused), not a delegated
 * session, CSRF token + X-JtZbrPmg: 1. Every save is written to the system log with the administrator and the values
 * before and after. PMG's own security settings (allow lists, rates, domains, LDAP, keys) cannot be changed here:
 * the page shows them read only; they are changed on PMG with the jt-zbr-pmg command.
 */
public class AdminHandler extends ExtensionHttpHandler {

    static final String CSRF_HEADER = "X-Zimbra-Csrf-Token";
    static final String MARKER_HEADER = "X-JtZbrPmg";
    private static final int MAX_BODY = 16384;
    private static final AtomicBoolean BUSY = new AtomicBoolean();

    @Override
    public String getPath() {
        return "/" + JtZbrPmgExtension.NAME + "-admin";
    }

    @Override
    public void doGet(HttpServletRequest req, HttpServletResponse resp) throws IOException, ServletException {
        resp.setHeader("Allow", "POST");
        try {
            send(resp, 405, new JSONObject().put("error", "method"));
        } catch (org.json.JSONException e) {
            resp.setStatus(405);
        }
    }

    @Override
    public void doPost(HttpServletRequest req, HttpServletResponse resp) throws IOException, ServletException {
        String ip = Anomalies.ip(req);
        try {
            Provisioning prov = Provisioning.getInstance();
            int adminPort = prov.getLocalServer().getIntAttr(Provisioning.A_zimbraAdminPort, 7071);
            if (req.getLocalPort() != adminPort) {
                Anomalies.record("admin_wrong_port", Anomalies.HIGH, "", ip, "", 3);
                send(resp, 404, new JSONObject().put("error", "not_found"));
                return;
            }
            AuthToken at;
            try {
                at = AuthProvider.getAuthToken(req, true);
            } catch (Exception e) {
                at = null;
            }
            if (!Session.good(at)) {
                send(resp, 401, new JSONObject().put("error", "session"));
                return;
            }
            String who = name(at);
            if (at.isDelegatedAuth()) {
                Anomalies.record("admin_delegated_session", Anomalies.HIGH, who, ip, "");
                send(resp, 403, new JSONObject().put("error", "delegated"));
                return;
            }
            String csrf = req.getHeader(CSRF_HEADER);
            if (!"1".equals(req.getHeader(MARKER_HEADER)) || csrf == null || !CsrfUtil.isValidCsrfToken(csrf, at)) {
                Anomalies.record("admin_csrf", Anomalies.HIGH, who, ip, csrf == null ? "no token" : "invalid token or header");
                send(resp, 403, new JSONObject().put("error", "csrf"));
                return;
            }
            Account admin = prov.getAccountById(at.getAccountId());
            if (!at.isAdmin() || admin == null || !admin.getBooleanAttr(Provisioning.A_zimbraIsAdminAccount, false)
                || !Provisioning.ACCOUNT_STATUS_ACTIVE.equals(admin.getAccountStatus(prov))) {
                Anomalies.record("admin_denied", Anomalies.HIGH, who, ip, "");
                send(resp, 403, new JSONObject().put("error", "global_admin_only"));
                return;
            }
            JSONObject body = readJson(req);
            if (body == null) {
                send(resp, 400, new JSONObject().put("error", "body"));
                return;
            }
            switch (body.optString("action", "")) {
                case "get":
                    send(resp, 200, view());
                    return;
                case "test":
                case "save":
                    testOrSave(admin.getName(), ip, body, resp);
                    return;
                case "status":
                    if (!BUSY.compareAndSet(false, true)) {
                        send(resp, 409, new JSONObject().put("error", "busy"));
                        return;
                    }
                    try {
                        send(resp, 200, Status.overview());
                    } finally {
                        BUSY.set(false);
                    }
                    return;
                case "activity":
                    send(resp, 200, new JSONObject().put("entries", Activity.list()).put("server", Status.localName())
                        .put("now", System.currentTimeMillis()).put("keep", Activity.KEEP));
                    return;
                case "anomalies":
                    send(resp, 200, Anomalies.list(Math.max(1, Math.min(30, body.optInt("days", 7)))).put("server", Status.localName()));
                    return;
                default:
                    send(resp, 400, new JSONObject().put("error", "action"));
            }
        } catch (Exception e) {
            ZimbraLog.extensions.warn("%s: admin request failed: %s", JtZbrPmgExtension.NAME, e.getClass().getSimpleName());
            try {
                send(resp, 500, new JSONObject().put("error", "internal"));
            } catch (Exception e2) {
                // response already committed
            }
        }
    }

    static JSONObject view() throws Exception {
        JSONObject st = null;
        String err = null;
        boolean malformed = false;
        try {
            st = Console.stored();
        } catch (Console.Malformed e) {
            malformed = true;   // unreadable stored settings: rejected, the page can save over them
        } catch (Exception e) {
            err = "ldap";
        }
        JSONObject values = new JSONObject();
        for (Map.Entry<String, String> e : Console.current().entrySet()) {
            values.put(e.getKey(), e.getValue());
        }
        JSONArray servers = new JSONArray();
        try {
            for (Server s : Provisioning.getInstance().getAllServers(Provisioning.SERVICE_MAILBOX)) {
                servers.put(s.getName());
            }
        } catch (Exception e) {
            // not essential
        }
        JSONObject o = new JSONObject().put("values", values).put("shared", new JSONArray(Console.SHARED))
            .put("local", new JSONArray(Console.LOCAL)).put("server", Status.localName()).put("servers", servers)
            .put("version", JtZbrPmgExtension.version());
        String why = malformed ? Console.MALFORMED : null;
        if (st != null) {
            try {
                why = Console.rejection(st);
            } catch (Exception e) {
                why = "the signature cannot be checked";
            }
        }
        o.put("rev", Console.rev(st));   // what a save is based on (also when the stored settings are rejected)
        if (why != null) {
            o.put("console", JSONObject.NULL).put("applied", true).put("rejected", why)   // by and at are not trusted
                .put("rejectedCode", Console.rejectedCode(why));
        } else if (st != null && Console.rev(st) > 0) {
            o.put("console", new JSONObject().put("rev", Console.rev(st)).put("by", st.optString("by", ""))
                .put("at", st.optLong("at", 0)));
            o.put("applied", Console.marker(st).equals(Console.appliedMarker()));
        } else {
            o.put("console", JSONObject.NULL).put("applied", true);
        }
        if (err != null) {
            o.put("consoleError", err);
        }
        return o;
    }

    private void testOrSave(String admin, String ip, JSONObject body, HttpServletResponse resp) throws Exception {
        boolean save = "save".equals(body.optString("action"));
        JSONObject in = body.optJSONObject("values");
        if (in == null) {
            send(resp, 400, new JSONObject().put("error", "values"));
            return;
        }
        Map<String, String> vals;
        try {
            vals = Console.validate(in);
        } catch (Console.Invalid e) {
            send(resp, 400, new JSONObject().put("error", "invalid").put("field", e.getMessage()));
            return;
        }
        if (!BUSY.compareAndSet(false, true)) {
            send(resp, 409, new JSONObject().put("error", "busy"));
            return;
        }
        try {
            Config cand = Console.candidate(vals);
            JSONObject test = Status.test(cand);
            boolean ok = test.getJSONObject("api").getBoolean("ok") && test.getJSONObject("rest").getBoolean("ok");
            // every connection test is written to the system log: who made this server connect to which hosts
            Activity.log("connection_test", "admin", admin, "ip", ip, "for", save ? "save" : "test",
                "api", hostOf(cand.apiUrl) + ":" + (test.getJSONObject("api").getBoolean("ok") ? "ok" : test.getJSONObject("api").optString("code", "fail")),
                "rest", hostOf(cand.restUrl) + ":" + (test.getJSONObject("rest").getBoolean("ok") ? "ok" : test.getJSONObject("rest").optString("code", "fail")),
                "sso", hostOf(cand.ssoBaseUrl) + ":" + (test.optJSONObject("sso") != null && test.getJSONObject("sso").optBoolean("ok") ? "ok"
                    : test.optJSONObject("sso") == null ? "-" : test.getJSONObject("sso").optString("code", "fail")));
            JSONObject pmg = test.optJSONObject("pmg");
            int max = 400;
            if (pmg != null && pmg.optJSONObject("conf") != null) {
                try {
                    max = Integer.parseInt(pmg.getJSONObject("conf").optString("max_cert_days", "400").trim());
                } catch (NumberFormatException e) {
                    max = 400;
                }
            }
            if (cand.clientValidityDays > max) {
                send(resp, 400, new JSONObject().put("error", "invalid").put("field", "client.validityDays").put("max", max));
                return;
            }
            JSONObject res = new JSONObject().put("test", strip(test)).put("ok", ok);
            if (!save) {
                send(resp, 200, res);
                return;
            }
            boolean force = body.optBoolean("force", false);
            if (!ok && !force) {
                send(resp, 200, res.put("saved", false));
                return;
            }
            int rev = body.has("rev") ? body.optInt("rev", -1) : -1;
            Map<String, String> before = Console.current();
            Map<String, String> shared = new LinkedHashMap<>(), all = new LinkedHashMap<>();
            for (Map.Entry<String, String> e : vals.entrySet()) {
                if (Console.SHARED.contains(e.getKey())) {
                    shared.put(e.getKey(), e.getValue());
                }
                all.put(e.getKey(), e.getValue());
            }
            JSONObject st;
            try {
                st = Console.store(shared, rev, admin);
            } catch (Console.Stale e) {
                send(resp, 409, new JSONObject().put("error", "stale"));
                return;
            }
            Console.apply(all);
            Console.writeMarker(Console.marker(st));
            Map<String, String> after = Console.current();
            List<String> diff = new ArrayList<>();   // also what the minute sync wrote meanwhile (same values)
            for (String k : Console.KEYS) {
                if (!before.get(k).equals(after.get(k))) {
                    diff.add(k);
                }
            }
            List<String> changed = diff;
            Activity.log("admin", "admin", admin, "ip", ip, "rev", String.valueOf(Console.rev(st)),
                "what", "saved settings: " + Console.describe(before, after, changed)
                    + (ok ? "" : " (saved without a passing connection test)"));
            send(resp, 200, view().put("saved", true).put("changed", new JSONArray(changed)).put("test", strip(test)).put("ok", ok));
        } finally {
            BUSY.set(false);
        }
    }

    /** host[:port] of a URL for the log (the value was validated: https, a host name or address). */
    static String hostOf(String url) {
        try {
            java.net.URI u = new java.net.URI(url);
            return u.getHost() == null ? "-" : u.getHost() + (u.getPort() > 0 ? ":" + u.getPort() : "");
        } catch (Exception e) {
            return "-";
        }
    }

    /** The test result for the page: the reachability flags and codes only (PMG's status is shown by "status"). */
    private static JSONObject strip(JSONObject test) throws Exception {
        JSONObject o = new JSONObject();
        for (String k : new String[] { "api", "rest", "sso" }) {
            o.put(k, test.getJSONObject(k));
        }
        JSONObject pmg = test.optJSONObject("pmg");
        if (pmg != null) {
            o.put("pmgVersion", pmg.optString("version", ""));
        }
        return o;
    }

    private static String name(AuthToken at) {
        try {
            Account a = Provisioning.getInstance().getAccountById(at.getAccountId());
            return a != null ? a.getName() : String.valueOf(at.getAccountId());
        } catch (Exception e) {
            return String.valueOf(at.getAccountId());
        }
    }

    private static JSONObject readJson(HttpServletRequest req) {
        try {
            if (req.getContentLengthLong() > MAX_BODY) {
                return null;
            }
            byte[] b = SsoHandler.readLimited(req.getInputStream(), MAX_BODY);
            if (b == null) {
                return null;
            }
            String raw = new String(b, StandardCharsets.UTF_8).trim();
            if (!depthOk(raw)) {
                return null;
            }
            return raw.isEmpty() ? new JSONObject() : new JSONObject(raw);
        } catch (Exception | StackOverflowError e) {
            return null;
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
                if (++d > 10) {
                    return false;
                }
            } else if (c == '}' || c == ']') {
                d--;
            }
        }
        return true;
    }

    private static void send(HttpServletResponse resp, int status, JSONObject body) throws IOException {
        resp.setStatus(status);
        resp.setContentType("application/json; charset=utf-8");
        resp.setHeader("Cache-Control", "no-store");
        resp.setHeader("X-Content-Type-Options", "nosniff");
        resp.setHeader("Referrer-Policy", "no-referrer");
        resp.getOutputStream().write(body.toString().getBytes(StandardCharsets.UTF_8));
    }
}
