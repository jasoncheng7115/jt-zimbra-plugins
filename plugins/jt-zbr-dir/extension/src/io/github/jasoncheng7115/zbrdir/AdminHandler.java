package io.github.jasoncheng7115.zbrdir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;

import javax.servlet.ServletException;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;

import org.json.JSONArray;
import org.json.JSONObject;

import com.zimbra.cs.account.Account;
import com.zimbra.cs.account.AuthToken;
import com.zimbra.cs.account.Provisioning;
import com.zimbra.cs.extension.ExtensionHttpHandler;
import com.zimbra.cs.service.AuthProvider;
import com.zimbra.cs.servlet.util.CsrfUtil;

/**
 * POST /service/extension/jt-zbr-dir-admin   body {"action": ...}   (admin port, global administrators only; SPEC 8.3)
 *
 *   get                         → settings, version, pairing values (signing public key, client certificate pin)
 *   save    {"values", "rev"}   → validated and written; 409 {"error":"stale"} if someone saved since rev was read
 *   status                      → gateway health, push and pull state, safety-valve hold, alerts, counters
 *   preview                     → the first 5 entries that would be published, exclusions, rejected items, look-alikes
 *   browse  {"tree", "fresh", "node", "q", "page"} → the published directory with the saved settings: OU tree with
 *                                 counts, a page of entries with their origin, exclusions and sources (Browse.java)
 *   confirm {"hash"}            → release a snapshot held by the safety valve
 *   creds   {"q"}               → passwords (no hashes), filtered by address
 *   revoke  {"id"} | {"account"} | {"all": true, "confirm": "REVOKE ALL"}
 *   unblock {"net"}             → lift a gateway IP block
 *   events  {"days", "q", "names"} → event log (gateway and Zimbra side)
 *   stats   {"range": "24h"|"7d"|"30d"|"13m"} → series for the charts
 *   test                        → one pull from the gateway now
 *   push_cert {"cert_pem"}      → send the CA-signed LDAPS certificate (for the gateway's CSR in status.health.csr)
 *   cert_sync                   → read Zimbra's certificate again and push it now if the gateway has another (0.1.2)
 *   exporter_code / exporters / exporter_revoke {"id"} / ad_accept_once   → AD export tools (SPEC 3.1.1)
 *
 * Every change is written to audit.log (cmd=JtZbrDir; action=admin_*) with the administrator and source IP (SPEC 8.1.2).
 */
public class AdminHandler extends ExtensionHttpHandler {

    private static final int MAX_BODY = 65536;
    private static final java.util.Set<String> WRITES = new java.util.HashSet<>(Arrays.asList("save", "confirm", "revoke", "unblock",
        "test", "exporter_code", "exporter_revoke", "ad_accept_once", "preview", "push_cert", "cert_sync",
        "browse")); // (preview and browse read the push server's keys and AD data: push server only too)

    /** Enrolled AD export tools (no keys), plus a pending enrolment code's expiry and an AD safety-valve hold. */
    private static JSONObject exporters() throws Exception {
        JSONObject all = ImportHandler.exporters().getJSONObject("exporters");
        JSONArray out = new JSONArray();
        for (Iterator<?> it = all.keys(); it.hasNext();) {
            String k = String.valueOf(it.next());
            JSONObject e = all.getJSONObject(k);
            JSONObject v = new JSONObject().put("id", k);
            for (String f : new String[] { "name", "host", "ip", "enrolled", "last_import", "last_people", "last_ous", "last_ip", "revoked",
                "revoked_at", "revoked_by", "domains" }) {
                if (e.has(f)) {
                    v.put(f, e.get(f));
                }
            }
            out.put(v);
        }
        JSONObject code = State.getObject("enroll_code");
        JSONObject r = new JSONObject().put("exporters", out).put("import_path", ImportHandler.PATH);
        if (code != null && code.optLong("expires") > System.currentTimeMillis()) {
            r.put("code_expires", code.optLong("expires"));
        }
        JSONObject hold = State.getObject("ad_hold");
        if (hold != null) {
            r.put("ad_hold", hold);
        }
        return r;
    }

    @Override
    public String getPath() {
        return "/" + JtZbrDirExtension.NAME + "-admin";
    }

    @Override
    public void doGet(HttpServletRequest req, HttpServletResponse resp) throws IOException, ServletException {
        resp.setHeader("Allow", "POST");
        Util.send(resp, 405, Util.err("method"));
    }

    @Override
    public void doPost(HttpServletRequest req, HttpServletResponse resp) throws IOException, ServletException {
        String ip = UserHandler.ip(req);
        String admin;
        try {
            Provisioning prov = Provisioning.getInstance();
            int adminPort = prov.getLocalServer().getIntAttr(Provisioning.A_zimbraAdminPort, 7071);
            if (req.getLocalPort() != adminPort) {
                // Unauthenticated and reachable from anywhere: counted, logged at most once a minute per source network.
                Stats.inc("admin_wrong_port", 1);
                if (DeniedLog.due(ip)) {
                    Audit.local("admin_denied", "warning", "reason", "wrong_port", "ip", ip);
                }
                Util.send(resp, 404, Util.err("not_found"));
                return;
            }
            AuthToken at;
            try {
                at = AuthProvider.getAuthToken(req, true);
            } catch (Exception e) {
                at = null;
            }
            if (at == null || at.isExpired() || !at.isRegistered() || at.getUsage() != AuthToken.Usage.AUTH) {
                Util.send(resp, 401, Util.err("session"));
                return;
            }
            if (at.isDelegatedAuth()) {
                if (DeniedLog.due(ip, DeniedLog.AUTH)) {
                    Audit.local("admin_denied", "warning", "reason", "delegated", "ip", ip);
                }
                Util.send(resp, 403, Util.err("delegated"));
                return;
            }
            String csrf = req.getHeader(UserHandler.CSRF_HEADER);
            if (!"1".equals(req.getHeader(UserHandler.MARKER_HEADER)) || csrf == null || !CsrfUtil.isValidCsrfToken(csrf, at)) {
                if (DeniedLog.due(ip, DeniedLog.AUTH)) {
                    Audit.local("admin_denied", "warning", "reason", "csrf", "ip", ip);
                }
                Util.send(resp, 403, Util.err("csrf"));
                return;
            }
            Account a = prov.getAccountById(at.getAccountId());
            if (!at.isAdmin() || a == null || !a.getBooleanAttr(Provisioning.A_zimbraIsAdminAccount, false)
                || !Provisioning.ACCOUNT_STATUS_ACTIVE.equals(a.getAccountStatus(prov))) {
                if (DeniedLog.due(ip, DeniedLog.AUTH)) {
                    Audit.local("admin_denied", "warning", "reason", "not_global_admin", "ip", ip,
                    "account", a == null ? "" : a.getName());
                }
                Util.send(resp, 403, Util.err("global_admin_only"));
                return;
            }
            admin = a.getName();
        } catch (com.zimbra.common.service.ServiceException | IOException | RuntimeException e) {
            Util.send(resp, 500, Util.err("internal"));
            return;
        }
        JSONObject body;
        try {
            byte[] b = Util.readLimited(req.getInputStream(), MAX_BODY);
            if (b == null) {
                Util.send(resp, 413, Util.err("body"));
                return;
            }
            String raw = new String(b, StandardCharsets.UTF_8).trim();
            if (!Util.depthOk(raw, Util.MAX_JSON_DEPTH)) {
                throw new IllegalArgumentException("nested too deeply");
            }
            body = raw.isEmpty() ? new JSONObject() : new JSONObject(raw);
        } catch (Exception | StackOverflowError e) {
            Util.send(resp, 400, Util.err("body"));
            return;
        }
        String action = body.optString("action", "");
        // Everything is stored on the push server only (SPEC 8.1.1): elsewhere the page may read, never change.
        if (WRITES.contains(action) && !Sync.isPushServer()) {
            Util.send(resp, 409, Util.err("not_push_server"));
            return;
        }
        try {
            switch (action) {
                case "get":
                    Util.send(resp, 200, get());
                    return;
                case "save":
                    save(admin, ip, body, resp);
                    return;
                case "status":
                    Util.send(resp, 200, status());
                    return;
                case "preview":
                    Settings ps = unsaved(body, resp);
                    if (ps != null) {
                        Util.send(resp, 200, preview(ps));
                    }
                    return;
                case "browse":
                    Browse.handle(admin, ip, body, resp);
                    return;
                case "confirm":
                    confirm(admin, ip, body, resp);
                    return;
                case "creds":
                    String q = body.optString("q", "").trim().toLowerCase(Locale.ROOT);
                    Util.send(resp, 200, new JSONObject().put("creds", Creds.adminList(q.isEmpty() ? null : Util.logSafe(q)))
                        .put("revoked", Creds.revoked()));
                    return;
                case "revoke":
                    revoke(admin, ip, body, resp);
                    return;
                case "unblock":
                    unblock(admin, ip, body, resp);
                    return;
                case "events":
                    events(body, resp);
                    return;
                case "stats":
                    stats(body, resp);
                    return;
                case "test":
                    if (body.has("values")) { // unsaved gateway address and pin: probe only, nothing stored
                        Settings ts = unsaved(body, resp);
                        if (ts == null) {
                            return;
                        }
                        Gateway.Result pr = Gateway.probe(ts);
                        JSONObject h = pr.ok() ? Health.clean(pr.body.optJSONObject("health")) : new JSONObject();
                        Util.send(resp, 200, new JSONObject().put("ok", pr.ok()).put("error", pr.ok() ? "" : pr.error()).put("health", h));
                        return;
                    }
                    if (!Sync.pullNow()) {
                        Util.send(resp, 409, Util.err("busy"));
                        return;
                    }
                    Util.send(resp, 200, status());
                    return;
                case "exporter_code":
                    try {
                        Util.send(resp, 200, new JSONObject().put("code", ImportHandler.newCode(admin, ip, body.optJSONArray("domains")))
                            .put("expires_in", 900));
                    } catch (IllegalArgumentException e) {
                        Util.send(resp, 400, new JSONObject().put("error", "invalid").put("field", "domains"));
                    }
                    return;
                case "exporters":
                    Util.send(resp, 200, exporters());
                    return;
                case "exporter_revoke":
                    String kid = body.optString("id", "");
                    if (!ImportHandler.KEYID.matcher(kid).matches()) {
                        Util.send(resp, 400, Util.err("id"));
                        return;
                    }
                    Util.send(resp, ImportHandler.revoke(kid, admin, ip) ? 200 : 404, new JSONObject().put("ok", true));
                    return;
                case "push_cert":
                    String pem = body.optString("cert_pem", "");
                    if (pem.length() > 65536 || !pem.contains("-----BEGIN CERTIFICATE-----") || Util.hasBadChar(pem.replace("\n", "").replace("\r", ""))) {
                        Util.send(resp, 400, Util.err("cert"));
                        return;
                    }
                    Gateway.Result cr = Gateway.tryPush("cert", new JSONObject().put("cert_pem", pem), 15_000);
                    Audit.local("admin_cert_pushed", "notice", "admin", admin, "ip", ip, "result", cr.ok() ? "ok" : cr.error());
                    Util.send(resp, cr.ok() ? 200 : 502, cr.ok() ? new JSONObject().put("ok", true) : Util.err(cr.error()));
                    return;
                case "cert_sync":
                    String res = Sync.certNow();
                    Audit.local("admin_cert_sync", "notice", "admin", admin, "ip", ip, "result", res);
                    if ("busy".equals(res)) {
                        Util.send(resp, 409, Util.err("busy"));
                        return;
                    }
                    Util.send(resp, 200, status().put("cert_result", res));
                    return;
                case "ad_accept_once":
                    if (!ImportHandler.acceptHold(admin, ip, body.optString("key", ""), body.optLong("at", -1))) {
                        Util.send(resp, 409, Util.err("no_such_hold"));
                        return;
                    }
                    Util.send(resp, 200, new JSONObject().put("ok", true));
                    return;
                default:
                    Util.send(resp, 400, Util.err("action"));
            }
        } catch (Exception e) {
            com.zimbra.common.util.ZimbraLog.extensions.warn("%s: admin %s failed: %s", JtZbrDirExtension.NAME, Util.logSafe(action),
                e.toString());
            Util.send(resp, 500, Util.err("internal"));
        }
    }

    private static JSONObject get() throws Exception {
        JSONObject out = new JSONObject().put("values", Settings.get().json()).put("version", JtZbrDirExtension.version());
        try {
            Keys k = Keys.get();
            out.put("pairing", new JSONObject().put("sign_key", k.signPubB64()).put("client_pin", k.clientPin)
                .put("command", "systemctl stop jt-zbr-dir-gw && su -s /bin/sh jtzbrdir -c '/opt/jt-zbr-dir-gw/bin/jt-zbr-dir-gw pair"
                    + " -c /etc/jt-zbr-dir-gw/gw.json --sign-key " + k.signPubB64() + " --client-pin " + k.clientPin
                    + "' && systemctl start jt-zbr-dir-gw"));
        } catch (Exception e) {
            out.put("pairing", new JSONObject().put("error", "keys_missing"));
        }
        out.put("server", Provisioning.getInstance().getLocalServer().getName());
        JSONArray doms = new JSONArray();
        for (Object d : Provisioning.getInstance().getAllDomains()) {
            doms.put(((com.zimbra.cs.account.Domain) d).getName());
        }
        out.put("zimbra_domains", doms);
        JSONArray cos = new JSONArray();
        for (Object c : Provisioning.getInstance().getAllCos()) {
            com.zimbra.cs.account.Cos co = (com.zimbra.cs.account.Cos) c;
            cos.put(new JSONObject().put("id", co.getId()).put("name", co.getName()));
        }
        out.put("cos", cos);
        return out;
    }

    private static void save(String admin, String ip, JSONObject body, HttpServletResponse resp) throws Exception {
        JSONObject in = body.optJSONObject("values");
        if (in == null) {
            Util.send(resp, 400, Util.err("values"));
            return;
        }
        synchronized (AdminHandler.class) {
            Settings cur = Settings.get();
            if (body.optLong("rev", -1) != cur.rev()) {
                Util.send(resp, 409, Util.err("stale"));
                return;
            }
            JSONObject v;
            try {
                in.put("rev", cur.rev() + 1);
                v = Settings.validate(in);
                // The push server must be a real mailbox server (or empty on a single-server installation):
                // a wrong name would stop every push, revocations included.
                // The push server holds the keys, the passwords and the pairing, so the console can only name the server it
                // runs on (moving the role is a migration: copy /opt/zimbra/conf/jt-zbr-dir, then re-pair). Empty is
                // stored as this server's name, so adding a mailbox server later cannot leave nobody pushing.
                String ps = v.optString("push_server", "");
                String local = Provisioning.getInstance().getLocalServer().getName().toLowerCase(Locale.ROOT);
                if (!ps.isEmpty() && !ps.equalsIgnoreCase(local)) {
                    throw new IllegalArgumentException("push_server");
                }
                v.put("push_server", local);
            } catch (IllegalArgumentException e) {
                Util.send(resp, 400, new JSONObject().put("error", "invalid").put("field", e.getMessage()));
                return;
            }
            JSONObject before = cur.json();
            Settings.save(v);
            // One audit event per changed setting, with the whole value before and after (SPEC 8.1.2).
            int n = 0;
            for (Iterator<?> it = v.keys(); it.hasNext();) {
                String k = String.valueOf(it.next());
                if (!String.valueOf(v.opt(k)).equals(String.valueOf(before.opt(k))) && !"rev".equals(k)) {
                    Object b0 = before.opt(k);
                    Object a0 = v.opt(k);
                    if (b0 instanceof JSONArray && a0 instanceof JSONArray) { // lists: what was added and removed
                        java.util.List<String> bl = Settings.strings((JSONArray) b0);
                        java.util.List<String> al = Settings.strings((JSONArray) a0);
                        java.util.List<String> added = new ArrayList<>(al);
                        added.removeAll(bl);
                        java.util.List<String> removed = new ArrayList<>(bl);
                        removed.removeAll(al);
                        // Long lists are cut in the log line: counts and a hash of the full lists are written too.
                        Audit.local("admin_settings_saved", "notice", "admin", admin, "ip", ip, "key", k, "added",
                            String.join(",", added), "removed", String.join(",", removed), "added_count", String.valueOf(added.size()),
                            "removed_count", String.valueOf(removed.size()), "after_sha256",
                            Util.hex(Util.sha256(String.join("\n", al).getBytes(java.nio.charset.StandardCharsets.UTF_8))),
                            "rev", String.valueOf(v.getLong("rev")));
                    } else {
                        Audit.local("admin_settings_saved", "notice", "admin", admin, "ip", ip, "key", k, "before",
                            String.valueOf(b0), "after", String.valueOf(a0), "rev", String.valueOf(v.getLong("rev")));
                    }
                    n++;
                }
            }
            if (n == 0) {
                Audit.local("admin_settings_saved", "notice", "admin", admin, "ip", ip, "key", "", "rev", String.valueOf(v.getLong("rev")));
            }
            Sync.kick();
            Util.send(resp, 200, new JSONObject().put("ok", true).put("rev", v.getLong("rev")));
        }
    }

    private static String clip(String s) {
        return s.length() > 200 ? s.substring(0, 200) + "..." : s;
    }

    static JSONObject status() throws Exception {
        JSONObject s = State.copy();
        JSONObject out = new JSONObject();
        out.put("version", JtZbrDirExtension.version());
        out.put("push_server", Sync.isPushServer());
        for (String k : Arrays.asList("health", "push_ok_at", "push_error", "push_fail_since", "pull_ok_at", "pull_error",
            "pull_fail_since", "pull_lag_ms", "skew_sec", "hold", "snap_count", "snap_built", "snap_at", "gateway_version",
            "push_last_config", "push_last_snapshot", "push_last_credentials", "push_last_cert", "zcert_push", "zcert_try", "zcert_ok", "zcert_repeat")) {
            if (s.has(k)) {
                out.put(k, s.get(k));
            }
        }
        try {
            out.put("creds", Creds.counts());
        } catch (RuntimeException e) {
            out.put("creds", new JSONObject()); // unreadable now: the alerts below say so (never a 500)
        }
        // LDAPS certificate (0.1.2): the choice, whether the gateway is on this host, and Zimbra's certificate as found
        Settings st = Settings.get();
        out.put("ldaps_cert", st.ldapsCert()).put("gateway_local", st.localGateway());
        // (Zimbra's certificate files are not read at all while the gateway's own certificate is chosen)
        out.put("zcert", "zimbra".equals(st.ldapsCert()) ? ZimbraCert.status(false).json() : new JSONObject().put("status", "not_used"));
        out.put("alerts", Alerts.current(s));
        return out;
    }

    /** Settings from the request's unsaved "values" (validated), the saved ones when absent; null after a 400 reply. */
    private static Settings unsaved(JSONObject body, HttpServletResponse resp) throws Exception {
        JSONObject in = body.optJSONObject("values");
        if (in == null) {
            return Settings.get();
        }
        try {
            return Settings.of(Settings.validate(in));
        } catch (IllegalArgumentException e) {
            Util.send(resp, 400, new JSONObject().put("error", "invalid").put("field", e.getMessage()));
            return null;
        }
    }

    private static JSONObject preview(Settings st) throws Exception {
        Directory.Result d = Directory.build(st, Keys.get());
        JSONArray first = new JSONArray();
        for (int i = 0; i < d.entries.size() && i < 5; i++) {
            first.put(d.entries.get(i));
        }
        JSONArray look = new JSONArray();
        for (String[] p : d.lookalikes) {
            look.put(new JSONArray(Arrays.asList(p)));
        }
        return new JSONObject().put("count", d.entries.size()).put("signin", d.signin.size()).put("first", first)
            .put("excluded", new JSONObject(d.excluded))
            .put("rejected", new JSONArray(d.rejected)).put("lookalikes", look);
    }

    private static void confirm(String admin, String ip, JSONObject body, HttpServletResponse resp) throws Exception {
        JSONObject hold = State.getObject("hold");
        String hash = body.optString("hash", "");
        if (hold == null || !hold.optString("hash").equals(hash)) {
            Util.send(resp, 409, Util.err("no_such_hold"));
            return;
        }
        State.put("confirm_hash", hash);
        Audit.local("admin_safety_valve_confirmed", "notice", "admin", admin, "ip", ip, "reason", hold.optString("reason"),
            "from", String.valueOf(hold.optLong("from")), "to", String.valueOf(hold.optLong("to")));
        Sync.kick();
        Util.send(resp, 200, new JSONObject().put("ok", true));
    }

    private static void revoke(String admin, String ip, JSONObject body, HttpServletResponse resp) throws Exception {
        int n = 0;
        if (body.optBoolean("all", false)) {
            if (!"REVOKE ALL".equals(body.optString("confirm"))) {
                Util.send(resp, 400, Util.err("confirm"));
                return;
            }
            n = Creds.revokeEverything(admin);
            Audit.local("admin_cred_revoked", "notice", "admin", admin, "ip", ip, "scope", "all", "count", String.valueOf(n));
        } else if (body.has("account")) {
            String acct = body.optString("account", "").toLowerCase(Locale.ROOT);
            Account a = Settings.ACCOUNT.matcher(acct).matches() ? Provisioning.getInstance().getAccountByName(acct) : null;
            if (a == null) {
                Util.send(resp, 404, Util.err("not_found"));
                return;
            }
            n = Creds.revokeAll(a.getId(), admin, "admin");
            Audit.local("admin_cred_revoked", "notice", "admin", admin, "ip", ip, "account", acct, "count", String.valueOf(n));
        } else {
            String id = body.optString("id", "");
            if (!id.matches("^[0-9a-f]{32}$")) {
                Util.send(resp, 400, Util.err("id"));
                return;
            }
            JSONObject gone = Creds.revoke(id, null, admin, "admin");
            if (gone == null) {
                Util.send(resp, 404, Util.err("not_found"));
                return;
            }
            n = 1;
            Audit.local("admin_cred_revoked", "notice", "admin", admin, "ip", ip, "account", gone.optString("mail"), "device",
                gone.optString("device"), "cred", id);
        }
        Stats.inc("cred_revoked", n);
        String err = Sync.pushCreds();
        Util.send(resp, 200, new JSONObject().put("ok", true).put("count", n).put("pushed", err == null));
    }

    private static void unblock(String admin, String ip, JSONObject body, HttpServletResponse resp) throws Exception {
        String net = body.optString("net", "").trim();
        if (!net.matches("^[0-9a-fA-F:.]{2,39}/[0-9]{1,3}$")) {
            Util.send(resp, 400, Util.err("net"));
            return;
        }
        Gateway.Result r = Gateway.tryPush("unblock", new JSONObject().put("nets", new JSONArray().put(net)), 15_000);
        Audit.local("admin_ip_unblocked", "notice", "admin", admin, "ip", ip, "net", net, "result", r.ok() ? "ok" : r.error());
        Util.send(resp, r.ok() ? 200 : 502, r.ok() ? new JSONObject().put("ok", true) : Util.err(r.error()));
    }

    private static void events(JSONObject body, HttpServletResponse resp) throws Exception {
        int days = Math.max(1, Math.min(180, body.optInt("days", 1)));
        String q = Util.logSafe(body.optString("q", "")).trim();
        List<String> names = null;
        JSONArray n = body.optJSONArray("names");
        if (n != null && n.length() > 0) {
            names = new ArrayList<>();
            for (int i = 0; i < n.length() && i < 50; i++) {
                names.add(n.optString(i));
            }
        }
        JSONObject res = Audit.queryInfo(days, q, names, null, 1000);
        JSONArray ev = res.optJSONArray("events");
        if (ev == null) {
            ev = new JSONArray();
        }
        Util.send(resp, 200, new JSONObject().put("events", ev).put("truncated", ev.length() >= 1000)
            .put("partial", res.optBoolean("partial")).put("oldest_day", res.optString("oldest_day")));
    }

    private static void stats(JSONObject body, HttpServletResponse resp) throws Exception {
        String range = body.optString("range", "24h");
        long now = System.currentTimeMillis() / 1000;
        long from;
        String bucket;
        switch (range) {
            case "7d":
                from = now - 7 * 86400;
                bucket = "hour";
                break;
            case "30d":
                from = now - 30 * 86400;
                bucket = "day";
                break;
            case "13m":
                from = now - 400 * 86400L;
                bucket = "day";
                break;
            default:
                from = now - 86400;
                bucket = "hour";
        }
        Util.send(resp, 200, new JSONObject().put("bucket", bucket).put("series", Stats.series(bucket, from)));
    }
}
