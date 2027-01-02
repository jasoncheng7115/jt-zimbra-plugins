package io.github.jasoncheng7115.zbr2fa;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;

import com.zimbra.common.account.Key;
import com.zimbra.common.service.ServiceException;
import com.zimbra.common.soap.AccountConstants;
import com.zimbra.common.soap.Element;
import com.zimbra.common.soap.HeaderConstants;
import com.zimbra.common.util.ZimbraCookie;
import com.zimbra.common.util.ZimbraLog;
import com.zimbra.cs.account.Account;
import com.zimbra.cs.account.AccountServiceException.AuthFailedServiceException;
import com.zimbra.cs.account.AuthToken;
import com.zimbra.cs.account.AuthTokenException;
import com.zimbra.cs.account.Provisioning;
import com.zimbra.cs.account.auth.AuthContext;
import com.zimbra.cs.service.AuthProvider;
import com.zimbra.cs.servlet.CsrfFilter;
import com.zimbra.cs.servlet.ZimbraServlet;
import com.zimbra.cs.servlet.util.CsrfUtil;

/**
 * Setup, two requests: name and password give a secret and a short-lived token; that token and a code of the
 * authenticator app turn it on. No session is needed, because an account that must use 2FA has none before setup.
 * Used by our own pages ({@link WebHandler}) and by the request with Zimbra's name ({@link AccountService}).
 */
final class Setup {

    private Setup() {
    }

    /** @param res empty; the answer is written into it */
    static Element run(Element req, Element res, HttpServletRequest hreq, HttpServletResponse hres) throws ServiceException {
        String secret = HalfLogin.along(req, AuthToken.Usage.ENABLE_TWO_FACTOR_AUTH);
        return HalfLogin.opened(req, AuthToken.Usage.ENABLE_TWO_FACTOR_AUTH, r -> step(r, res, hreq, hres, secret));
    }

    private static Element step(Element req, Element res, HttpServletRequest hreq, HttpServletResponse hres, String sealedSecret)
            throws ServiceException {
        Provisioning prov = Provisioning.getInstance();
        String name = req.getElement(AccountConstants.E_NAME).getTextTrim();
        String password = text(req, AccountConstants.E_PASSWORD);
        String method = text(req, AccountConstants.E_METHOD);
        Account a = prov.get(Key.AccountBy.name, name);
        if (a == null) {
            return Directory.login(null, name, name, password, true, hreq, () -> {
                throw AuthFailedServiceException.AUTH_FAILED(name, name, "account not found");
            });
        }
        if (method != null && !AccountConstants.E_TWO_FACTOR_METHOD_APP.equals(method)) {
            throw ServiceException.INVALID_REQUEST("only the authenticator app is supported", null);
        }
        SecondStep second = new SecondStep(a, name);
        if (password != null) {
            Directory.login(a, name, name, password, true, hreq, () -> {
                prov.authAccount(a, password, AuthContext.Protocol.soap, origin(a, name, hreq));
                return null;
            });
            if (!a.isFeatureTwoFactorAuthAvailable()) {
                throw ServiceException.PERM_DENIED("two-factor authentication is not available for this account");
            }
            Store.refresh(a);
            second.refuseWhenSetUp();
            String secret = Totp.newSecret();
            res.addNonUniqueElement(AccountConstants.E_TWO_FACTOR_SECRET).setText(secret);
            AuthProvider.getAuthToken(a, AuthToken.Usage.ENABLE_TWO_FACTOR_AUTH).encodeAuthResp(res, false);
            HalfLogin.seal(res.getElement(AccountConstants.E_AUTH_TOKEN), AuthToken.Usage.ENABLE_TWO_FACTOR_AUTH, a, secret);
            return res;
        }
        AuthToken setup = setupToken(prov, req, a);
        if (sealedSecret == null) {
            throw AuthFailedServiceException.AUTH_FAILED(a.getName(), a.getName(), "bad setup token");
        }
        List<String> codes = second.turnOn(sealedSecret, text(req, AccountConstants.E_TWO_FACTOR_CODE));
        ZimbraLogs.event("two-factor authentication turned on", a);
        try {
            setup.deRegister();
        } catch (AuthTokenException e) {
            ZimbraLog.account.debug("setup token not removed", e);
        }
        Element list = res.addNonUniqueElement(AccountConstants.E_TWO_FACTOR_SCRATCH_CODES);
        for (String c : codes) {
            list.addNonUniqueElement(AccountConstants.E_TWO_FACTOR_SCRATCH_CODE).setText(c);
        }
        AuthToken session = AuthProvider.getAuthToken(a);
        boolean csrf = req.getAttributeBool(AccountConstants.A_CSRF_SUPPORT, false);
        session.setCsrfTokenEnabled(csrf);
        Confirmed.note(session);   // after the flag: it is part of the token
        session.encodeAuthResp(res, false);
        session.encode(hres, false, ZimbraCookie.secureCookie(hreq), req.getAttributeBool(AccountConstants.A_PERSIST_AUTH_TOKEN_COOKIE, false));
        String token = csrf ? csrfToken(hreq, session) : null;
        if (token != null) {   // the page goes on with the new session, so it needs the CSRF token that belongs to it
            res.addNonUniqueElement(HeaderConstants.E_CSRFTOKEN).setText(token);
        }
        return res;
    }

    /** @return null when Zimbra has not prepared this request for it */
    static String csrfToken(HttpServletRequest req, AuthToken session) throws ServiceException {
        Object salt = req.getAttribute(CsrfFilter.CSRF_SALT);
        return salt instanceof Integer
                ? CsrfUtil.generateCsrfToken(session.getAccountId(), session.getExpires(), (Integer) salt, session) : null;
    }

    /** For Zimbra's log and its own protection against guessing: where the password came from. */
    private static Map<String, Object> origin(Account a, String name, HttpServletRequest req) {
        Map<String, Object> m = new HashMap<>();
        m.put(AuthContext.AC_ORIGINATING_CLIENT_IP, ZimbraServlet.getOrigIp(req));
        m.put(AuthContext.AC_REMOTE_IP, ZimbraServlet.getClientIp(req));
        m.put(AuthContext.AC_ACCOUNT_NAME_PASSEDIN, name);
        m.put(AuthContext.AC_USER_AGENT, req.getHeader("User-Agent"));
        return m;
    }

    private static AuthToken setupToken(Provisioning prov, Element req, Account a) throws ServiceException {
        try {
            Element t = req.getOptionalElement(AccountConstants.E_AUTH_TOKEN);
            AuthToken at = t == null ? null : AuthProvider.getAuthToken(t, a);
            if (at != null) {
                Account owner = AuthProvider.validateAuthToken(prov, at, false, AuthToken.Usage.ENABLE_TWO_FACTOR_AUTH);
                if (owner.getId().equals(a.getId())) {
                    return at;
                }
            }
        } catch (AuthTokenException e) {
            ZimbraLog.account.debug("bad setup token", e);
        }
        throw AuthFailedServiceException.AUTH_FAILED(a.getName(), a.getName(), "bad setup token");
    }

    private static String text(Element req, String name) {
        Element e = req.getOptionalElement(name);
        String t = e == null ? null : e.getText();
        return t == null || t.isEmpty() ? null : t;
    }
}
