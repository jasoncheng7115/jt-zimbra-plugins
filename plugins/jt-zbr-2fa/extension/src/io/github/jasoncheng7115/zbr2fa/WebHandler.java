package io.github.jasoncheng7115.zbr2fa;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.List;

import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import com.zimbra.common.service.ServiceException;
import com.zimbra.common.soap.AccountConstants;
import com.zimbra.common.soap.Element;
import com.zimbra.common.soap.HeaderConstants;
import com.zimbra.common.util.RemoteIP;
import com.zimbra.common.util.ZimbraLog;
import com.zimbra.cs.account.Account;
import com.zimbra.cs.account.AccountServiceException;
import com.zimbra.cs.account.AccountServiceException.AuthFailedServiceException;
import com.zimbra.cs.account.AuthToken;
import com.zimbra.cs.account.Domain;
import com.zimbra.cs.account.Provisioning;
import com.zimbra.cs.account.TrustedDeviceToken;
import com.zimbra.cs.account.auth.twofactor.AppSpecificPasswordData;
import com.zimbra.cs.extension.ExtensionHttpHandler;
import com.zimbra.cs.servlet.ZimbraInvalidLoginFilter;
import com.zimbra.cs.servlet.ZimbraServlet;
import com.zimbra.soap.SoapEngine;

/**
 * /service/extension/jt-zbr-2fa/...   our own pages and what they ask
 *
 *   GET login      login: password, code, and what has to come first (setup, new password)
 *   GET account    the user's settings, shown inside Preferences
 *   POST           {"action": ...}
 *     begin {"name", "password"}            setup: a new secret with its QR code, and a token
 *     confirm {"name", "token", "code", "keep"}   setup: turns it on, gives the one-time codes and a new session
 *   and with a session:
 *     status                                what the settings page shows
 *     code {"code"}                         a code for the changes of the next ten minutes
 *     phone, phoneConfirm {"token", "code"} another phone, everything else stays
 *     codes                                 new one-time codes
 *     addApp {"name"}, removeApp {"name"}
 *     untrust {"id"}, untrustAll
 *     off
 *
 * The login itself is Zimbra's request (AuthRequest), see {@link LoginDoor}.
 */
public final class WebHandler extends ExtensionHttpHandler {

    static final String PATH = "/service/extension/" + JtZbr2faExtension.PRODUCT;
    private static final int MAX_BODY = 8192;
    private static final int MAX_ISSUER = 60;
    private static final long PHONE_MS = 10 * 60_000L;
    private static final String PHONE = "another phone ";   // see Conf.seal: never the id of an account

    @Override
    public String getPath() {
        return "/" + JtZbr2faExtension.PRODUCT;
    }

    @Override
    public void doGet(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        String uri = req.getRequestURI();
        try {
            if (uri.equals(PATH + "/login")) {
                Pages.login(req, resp);
            } else if (uri.equals(PATH + "/account")) {
                AuthToken at = null;
                try {
                    at = Http.session(req, false);
                } catch (Http.Reject e) {
                    ZimbraLog.extensions.debug("settings page without a session");
                }
                Pages.account(req, resp, at == null ? null : at.getAccount(), at == null ? null : Setup.csrfToken(req, at));
            } else {
                resp.sendError(HttpServletResponse.SC_NOT_FOUND);
            }
        } catch (ServiceException | JSONException e) {
            ZimbraLog.extensions.warn("%s: page failed", JtZbr2faExtension.PRODUCT, e);
            resp.sendError(HttpServletResponse.SC_INTERNAL_SERVER_ERROR);
        }
    }

    @Override
    public void doPost(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        ZimbraLog.addIpToContext(ZimbraServlet.getClientIp(req));
        ZimbraLog.addOrigIpToContext(ZimbraServlet.getOrigIp(req));
        try {
            if (!req.getRequestURI().equals(PATH)) {
                throw new Http.Reject(404, "not_found");
            }
            if (!Http.marked(req)) {   // another site cannot send this header
                throw new Http.Reject(403, "csrf");
            }
            JSONObject in = Http.readJson(req, MAX_BODY);
            String action = in.optString("action", "");
            JSONObject out;
            switch (action) {
                case "begin":
                    out = begin(in, req, resp);
                    break;
                case "confirm":
                    out = confirm(in, req, resp);
                    break;
                default:
                    AuthToken at = Http.userSession(req);
                    Account a = at.getAccount();
                    ZimbraLog.addAccountNameToContext(a.getName());
                    out = own(action, in, a, at, req);
            }
            Http.send(resp, 200, out);
        } catch (Http.Reject r) {
            Http.error(resp, r.status, r.code);
        } catch (ServiceException e) {
            if (e instanceof AuthFailedServiceException) {   // Zimbra counts these for each address and shuts it out for a while
                req.setAttribute(ZimbraInvalidLoginFilter.AUTH_FAILED, Boolean.TRUE);
                req.setAttribute(SoapEngine.REQUEST_IP, new RemoteIP(req, ZimbraServlet.getTrustedIPs()).getRequestIP());
            }
            Http.error(resp, 403, code(e));
        } catch (JSONException | GeneralSecurityException e) {
            ZimbraLog.extensions.warn("%s: request failed", JtZbr2faExtension.PRODUCT, e);
            Http.error(resp, 500, "internal");
        }
    }

    private static String code(ServiceException e) {
        switch (e.getCode()) {
            case "account.AUTH_FAILED":
                return "auth";
            case "account.TWO_FACTOR_AUTH_FAILED":
                return "code";
            case "account.TWO_FACTOR_AUTH_REQUIRED":
                return "need_code";
            case "account.MAINTENANCE_MODE":
            case "account.ACCOUNT_INACTIVE":
                return "inactive";
            case "service.PERM_DENIED":
                return "denied";
            default:
                ZimbraLog.extensions.warn("%s: request failed", JtZbr2faExtension.PRODUCT, e);
                return "internal";
        }
    }

    private static Element request(String name, JSONObject in, String field, String key) {
        Element r = new Element.XMLElement("setup");
        r.addNonUniqueElement(AccountConstants.E_NAME).setText(name);
        r.addNonUniqueElement(field).setText(in.optString(key, ""));
        return r;
    }

    private static JSONObject begin(JSONObject in, HttpServletRequest req, HttpServletResponse resp)
            throws ServiceException, JSONException, Http.Reject {
        String name = full(in.optString("name", "").trim(), req);
        if (in.optString("password", "").isEmpty()) {
            throw new Http.Reject(400, "auth");
        }
        Element res = Setup.run(request(name, in, AccountConstants.E_PASSWORD, "password"), new Element.XMLElement("answer"), req, resp);
        Account a = Provisioning.getInstance().get(com.zimbra.common.account.Key.AccountBy.name, name);
        return secret(a, res.getElement(AccountConstants.E_TWO_FACTOR_SECRET).getText(),
                res.getElement(AccountConstants.E_AUTH_TOKEN).getText());
    }

    /** A name without a domain belongs to the domain of the address in the browser, as in Zimbra's login. */
    private static String full(String name, HttpServletRequest req) throws ServiceException {
        Domain d = name.isEmpty() || name.indexOf('@') >= 0 ? null : Pages.domainOf(req);
        return d == null ? name : name + "@" + d.getName();
    }

    /** What the app has to know, as text and as a picture. */
    private static JSONObject secret(Account a, String secret, String token) throws ServiceException, JSONException {
        String domain = a.getName().substring(a.getName().indexOf('@') + 1);
        // the app lists the entry by the mail server: a person can have accounts on several servers
        String server = Pages.serverName(Provisioning.getInstance().getDomain(a));
        String[] qr = Qr.rows(address(a.getName(), secret, server.isEmpty() || server.length() > MAX_ISSUER ? domain : server));
        if (qr == null) {
            qr = Qr.rows(address(a.getName(), secret, domain));
        }
        return new JSONObject().put("secret", secret).put("token", token).put("name", a.getName())
                .put("qr", qr == null ? new JSONArray() : new JSONArray(List.of(qr)));
    }

    private static String address(String name, String secret, String issuer) {
        String by = enc(issuer.replace(":", " "));   // a colon separates the two parts
        return "otpauth://totp/" + by + ":" + enc(name) + "?secret=" + secret + "&issuer=" + by + "&algorithm=SHA1&digits="
                + Totp.DIGITS + "&period=" + Totp.STEP_MS / 1000;
    }

    private static String enc(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8).replace("+", "%20");
    }

    private static JSONObject confirm(JSONObject in, HttpServletRequest req, HttpServletResponse resp)
            throws ServiceException, JSONException {
        Element r = request(in.optString("name", "").trim(), in, AccountConstants.E_AUTH_TOKEN, "token");
        r.addNonUniqueElement(AccountConstants.E_TWO_FACTOR_CODE).setText(in.optString("code", ""));
        r.addAttribute(AccountConstants.A_CSRF_SUPPORT, true);
        r.addAttribute(AccountConstants.A_PERSIST_AUTH_TOKEN_COOKIE, in.optBoolean("keep", false));
        Element res = Setup.run(r, new Element.XMLElement("answer"), req, resp);
        JSONArray codes = new JSONArray();
        for (Element c : res.getElement(AccountConstants.E_TWO_FACTOR_SCRATCH_CODES).listElements()) {
            codes.put(c.getText());
        }
        Element csrf = res.getOptionalElement(HeaderConstants.E_CSRFTOKEN);
        return new JSONObject().put("codes", codes).put("csrf", csrf == null ? "" : csrf.getText());
    }

    private static JSONObject own(String action, JSONObject in, Account a, AuthToken at, HttpServletRequest req)
            throws ServiceException, JSONException, GeneralSecurityException, Http.Reject {
        if (at.isDelegatedAuth() || !a.getId().equals(at.getAccountId())) {
            throw new Http.Reject(403, "own_session_only");
        }
        switch (action) {
            case "status":
                return status(a, req);
            case "code":
                Confirmed.needOwn(a, at, in.optString("code", ""));
                return new JSONObject();
            case "phone": {
                Confirmed.needOwn(a, at, null);
                String secret = Totp.newSecret();
                return secret(a, secret, Conf.sealShort(PHONE + a.getId(), secret + " " + (System.currentTimeMillis() + PHONE_MS)));
            }
            case "phoneConfirm": {
                Confirmed.needOwn(a, at, null);
                new SecondStep(a, a.getName()).replaceSecret(phone(a, in.optString("token", "")), in.optString("code", ""));
                ZimbraLogs.event("authenticator app moved to another phone", a);
                return status(a, req);
            }
            case "codes": {
                Confirmed.needOwn(a, at, null);
                JSONArray codes = new JSONArray(new BackupCodes(a).generateCodes(null));
                ZimbraLogs.event("new backup codes made", a);
                return status(a, req).put("codes", codes);
            }
            case "addApp": {
                Confirmed.needOwn(a, at, null);
                String code = newApp(a, in.optString("name", "").trim());
                ZimbraLogs.event("app password made", a);
                return status(a, req).put("appCode", code);
            }
            case "removeApp":
                new AppPasswords(a, a.getName()).revoke(in.optString("name", ""));
                ZimbraLogs.event("app password removed", a);
                return status(a, req);
            case "untrust":
                new TrustedBrowsers(a).revoke(in.optInt("id", 0));
                return status(a, req);
            case "untrustAll":
                new TrustedBrowsers(a).revokeAllTrustedDevices();
                return status(a, req);
            case "off":
                Confirmed.needOwn(a, at, null);
                new SecondStep(a, a.getName()).disableTwoFactorAuth(true);
                ZimbraLogs.event("two-factor authentication turned off", a);
                return status(a, req);
            default:
                throw new Http.Reject(400, "action");
        }
    }

    private static String phone(Account a, String token) throws ServiceException {
        try {
            String[] p = Conf.openShort(PHONE + a.getId(), token).split(" ");
            if (p.length == 2 && Long.parseLong(p[1]) > System.currentTimeMillis()) {
                return p[0];
            }
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            ZimbraLog.account.debug("bad token for another phone", e);
        }
        throw AccountServiceException.TWO_FACTOR_AUTH_REQUIRED();   // too late: begin again
    }

    private static String newApp(Account a, String name) throws ServiceException, Http.Reject {
        AppPasswords all = new AppPasswords(a, a.getName());
        if (!all.isEnabled()) {
            throw new Http.Reject(403, "denied");
        }
        if (name.isEmpty() || name.length() > AppPasswords.MAX_NAME) {
            throw new Http.Reject(400, "app_name");
        }
        int n = 0;
        for (AppSpecificPasswordData p : all.getPasswords()) {
            if (p.getName().equals(name)) {
                throw new Http.Reject(409, "app_used");
            }
            n++;
        }
        if (n >= AppPasswords.max(a)) {
            throw new Http.Reject(409, "app_many");
        }
        return all.generatePassword(name).getPassword();
    }

    private static JSONObject status(Account a, HttpServletRequest req) throws ServiceException, JSONException {
        Store.refresh(a);
        SecondStep second = new SecondStep(a, a.getName());
        boolean on = second.isSetUp();
        JSONArray apps = new JSONArray();
        for (AppSpecificPasswordData p : new AppPasswords(a, a.getName()).getPasswords()) {
            apps.put(new JSONObject().put("name", p.getName()).put("created", p.getDateCreated())
                    .put("used", p.getDateLastUsed() == null ? 0 : p.getDateLastUsed()));
        }
        TrustedBrowsers t = new TrustedBrowsers(a);
        TrustedDeviceToken mine = t.known(null, req);
        return new JSONObject().put("on", on).put("available", a.isFeatureTwoFactorAuthAvailable())
                .put("required", a.isFeatureTwoFactorAuthRequired()).put("left", new BackupCodes(a).getCodes().size())
                .put("total", BackupCodes.COUNT).put("appsOn", a.isFeatureAppSpecificPasswordsEnabled()).put("apps", apps)
                .put("trustOn", a.isFeatureTrustedDevicesEnabled()).put("trusted", t.list(mine));
    }
}
