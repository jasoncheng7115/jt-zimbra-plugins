package io.github.jasoncheng7115.zbr2fa;

import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import com.zimbra.common.account.Key;
import com.zimbra.common.account.ZAttrProvisioning;
import com.zimbra.common.service.ServiceException;
import com.zimbra.common.util.ZimbraLog;
import com.zimbra.cs.account.Account;
import com.zimbra.cs.account.Cos;
import com.zimbra.cs.account.Entry;
import com.zimbra.cs.account.NamedEntry;
import com.zimbra.cs.account.Provisioning;
import com.zimbra.cs.account.SearchAccountsOptions;
import com.zimbra.cs.extension.ExtensionHttpHandler;
import com.zimbra.cs.ldap.LdapUtil;
import com.zimbra.cs.ldap.ZLdapFilterFactory.FilterId;
import com.zimbra.soap.admin.type.CacheEntryType;

/**
 * POST /service/extension/jt-zbr-2fa-admin   body: {"action": ..., ...}   (admin port, global administrators only)
 *
 *   status                                 state of this server, and the classes of service with their switches
 *   cos {"id", "mode", "apps", "trust"}    changes a class of service; mode: off, allow, require
 *   login {"on"}                           our login page for all domains without an address of their own
 *   users {"q", "all"}                     accounts with a second step; with "all" every account that matches q
 *   user {"id", "mode"}                    one account; mode: inherit, off, allow, require
 *   reset {"id"}                           removes the second step of an account (lost phone)
 */
public final class AdminHandler extends ExtensionHttpHandler {

    static final int MAX_USERS = 200;
    private static final String AVAILABLE = ZAttrProvisioning.A_zimbraFeatureTwoFactorAuthAvailable;
    private static final String REQUIRED = ZAttrProvisioning.A_zimbraFeatureTwoFactorAuthRequired;
    private static final String APPS = ZAttrProvisioning.A_zimbraFeatureAppSpecificPasswordsEnabled;
    private static final String TRUST = ZAttrProvisioning.A_zimbraFeatureTrustedDevicesEnabled;

    @Override
    public String getPath() {
        return "/" + JtZbr2faExtension.PRODUCT + "-admin";
    }

    @Override
    public void doPost(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        try {
            Provisioning prov = Provisioning.getInstance();
            if (req.getLocalPort() != prov.getLocalServer().getAdminPort()) {
                throw new Http.Reject(404, "not_found");
            }
            Account admin;
            try {
                admin = AdminService.globalAdmin(Http.adminSession(req));
            } catch (ServiceException e) {
                throw new Http.Reject(403, "global_admin_only");
            }
            JSONObject in = Http.readJson(req, 16_384);
            switch (in.optString("action", "")) {
                case "status":
                    Http.send(resp, 200, status(prov));
                    return;
                case "cos":
                    setCos(prov, in, admin);
                    Http.send(resp, 200, status(prov));
                    return;
                case "login":
                    LoginPage.set(prov, in.optBoolean("on", false), req.getServletContext());
                    log(admin, "own login page: " + LoginPage.state(prov));
                    Http.send(resp, 200, status(prov));
                    return;
                case "users":
                    Http.send(resp, 200, users(prov, in));
                    return;
                case "user": {
                    Account a = account(prov, in);
                    mode(prov, a, in.optString("mode", ""), true);
                    log(admin, "account " + a.getName() + " set to " + in.optString("mode", ""));
                    Http.send(resp, 200, user(a));
                    return;
                }
                case "reset": {
                    Account a = account(prov, in);
                    AdminService.reset(a, admin);
                    Http.send(resp, 200, user(a));
                    return;
                }
                default:
                    throw new Http.Reject(400, "action");
            }
        } catch (Http.Reject r) {
            Http.error(resp, r.status, r.code);
        } catch (ServiceException | JSONException e) {
            ZimbraLog.extensions.warn("%s: admin request failed", JtZbr2faExtension.PRODUCT, e);
            Http.error(resp, 500, "internal");
        }
    }

    private static void log(Account admin, String what) {
        ZimbraLog.security.info("%s: %s, admin=%s", JtZbr2faExtension.PRODUCT, what, admin.getName());
    }

    private static JSONObject status(Provisioning prov) throws ServiceException, JSONException {
        JSONArray cos = new JSONArray();
        for (Cos c : prov.getAllCos()) {
            cos.put(new JSONObject().put("id", c.getId()).put("name", c.getName()).put("mode", modeOf(c))
                    .put("apps", c.getBooleanAttr(APPS, true)).put("trust", c.getBooleanAttr(TRUST, true)));
        }
        return new JSONObject().put("version", JtZbr2faExtension.version()).put("server", prov.getLocalServer().getName())
                .put("servers", prov.getAllServers(Provisioning.SERVICE_MAILBOX).size())
                .put("key", Conf.fingerprint()).put("sync", JtZbr2faExtension.syncOn())
                .put("login", LoginPage.state(prov)).put("loginOthers", LoginPage.others(prov))
                .put("problems", new JSONArray(Health.problems())).put("cos", cos);
    }

    private static String modeOf(Entry e) {
        return !e.getBooleanAttr(AVAILABLE, false) ? "off" : e.getBooleanAttr(REQUIRED, false) ? "require" : "allow";
    }

    private static void mode(Provisioning prov, Entry e, String mode, boolean mayInherit) throws ServiceException, Http.Reject {
        // one after the other: Zimbra refuses to change "available" while the account is required to use it
        switch (mode) {
            case "off":
                set(prov, e, REQUIRED, "FALSE");
                set(prov, e, AVAILABLE, "FALSE");
                break;
            case "allow":
                set(prov, e, REQUIRED, "FALSE");
                set(prov, e, AVAILABLE, "TRUE");
                break;
            case "require":
                set(prov, e, AVAILABLE, "TRUE");
                set(prov, e, REQUIRED, "TRUE");
                break;
            case "inherit":
                if (!mayInherit) {
                    throw new Http.Reject(400, "mode");
                }
                set(prov, e, REQUIRED, "FALSE");   // first: the class of service may require it
                set(prov, e, AVAILABLE, "");
                set(prov, e, REQUIRED, "");
                break;
            default:
                throw new Http.Reject(400, "mode");
        }
    }

    private static void set(Provisioning prov, Entry e, String name, String value) throws ServiceException {
        Map<String, Object> m = new HashMap<>();
        m.put(name, value);
        prov.modifyAttrs(e, m, true);
    }

    private static void setCos(Provisioning prov, JSONObject in, Account admin) throws ServiceException, JSONException, Http.Reject {
        Cos c = prov.get(Key.CosBy.id, in.optString("id", ""));
        if (c == null) {
            throw new Http.Reject(404, "cos");
        }
        if (in.has("mode")) {
            mode(prov, c, in.optString("mode", ""), false);
        }
        Map<String, Object> m = new HashMap<>();
        for (String[] k : new String[][] {{"apps", APPS}, {"trust", TRUST}}) {
            if (in.has(k[0])) {
                m.put(k[1], in.getBoolean(k[0]) ? "TRUE" : "FALSE");
            }
        }
        if (!m.isEmpty()) {
            prov.modifyAttrs(c, m, true);
        }
        // accounts this server remembers may still hold an older copy of the class of service, for up to 15 minutes
        prov.flushCache(CacheEntryType.account, null);
        log(admin, "class of service " + c.getName() + ": mode=" + modeOf(c) + ", app passwords=" + c.getBooleanAttr(APPS, true)
                + ", trusted browsers=" + c.getBooleanAttr(TRUST, true));
    }

    private static Account account(Provisioning prov, JSONObject in) throws ServiceException, Http.Reject {
        Account a = prov.get(Key.AccountBy.id, in.optString("id", ""));
        if (a == null) {
            throw new Http.Reject(404, "account");
        }
        return a;
    }

    private static JSONObject users(Provisioning prov, JSONObject in) throws ServiceException, JSONException {
        String q = in.optString("q", "").trim().toLowerCase(Locale.ROOT);
        if (q.length() > 100) {
            q = q.substring(0, 100);
        }
        StringBuilder f = new StringBuilder("(&(!(zimbraIsSystemAccount=TRUE))");
        if (!in.optBoolean("all", false)) {
            f.append('(').append(ZAttrProvisioning.A_zimbraTwoFactorAuthEnabled).append("=TRUE)");
        }
        if (!q.isEmpty()) {
            String s = LdapUtil.escapeSearchFilterArg(q);
            f.append("(|(mail=*").append(s).append("*)(uid=*").append(s).append("*)(displayName=*").append(s).append("*))");
        }
        SearchAccountsOptions o = new SearchAccountsOptions();
        o.setFilterString(FilterId.ADMIN_SEARCH, f.append(')').toString());
        o.setMaxResults(MAX_USERS);
        JSONArray list = new JSONArray();
        boolean more = false;
        try {
            List<NamedEntry> found = prov.searchDirectory(o);
            for (NamedEntry e : found) {
                if (e instanceof Account) {
                    list.put(user((Account) e));
                }
            }
        } catch (com.zimbra.cs.account.AccountServiceException e) {
            if (!com.zimbra.cs.account.AccountServiceException.TOO_MANY_SEARCH_RESULTS.equals(e.getCode())) {
                throw e;
            }
            more = true;
        }
        return new JSONObject().put("users", list).put("tooMany", more);
    }

    private static JSONObject user(Account a) throws JSONException {
        SecondStep s = new SecondStep(a, a.getName());
        boolean own = a.getAttr(AVAILABLE, false) != null || a.getAttr(REQUIRED, false) != null;
        int apps = 0;
        for (com.zimbra.cs.account.auth.twofactor.AppSpecificPasswordData p : new AppPasswords(a, a.getName()).getPasswords()) {
            apps += p == null ? 0 : 1;
        }
        return new JSONObject().put("id", a.getId()).put("name", a.getName()).put("display", a.getAttr("displayName", ""))
                .put("mode", modeOf(a)).put("own", own).put("setUp", s.isSetUp()).put("apps", apps)
                .put("backup", new BackupCodes(a).getCodes().size()).put("trusted", new TrustedBrowsers(a).getTrustedDevices().size());
    }
}
