package io.github.jasoncheng7115.zbr2fa;

import java.util.List;
import java.util.Map;

import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;

import org.dom4j.QName;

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
import com.zimbra.cs.account.TrustedDeviceToken;
import com.zimbra.cs.account.auth.AuthContext;
import com.zimbra.cs.account.auth.twofactor.AppSpecificPasswordData;
import com.zimbra.cs.service.AuthProvider;
import com.zimbra.cs.service.account.AccountDocumentHandler;
import com.zimbra.cs.servlet.CsrfFilter;
import com.zimbra.cs.servlet.util.CsrfUtil;
import com.zimbra.soap.DocumentDispatcher;
import com.zimbra.soap.RemovableDocumentService;
import com.zimbra.soap.SoapServlet;
import com.zimbra.soap.ZimbraSoapContext;

/**
 * The account requests that Zimbra's own login page and preferences already send, but that the open source edition
 * does not answer. Names and formats are Zimbra's (urn:zimbraAccount).
 */
final class AccountService implements RemovableDocumentService {

    /** Name of the login request for Z-Push, or null. */
    private final QName syncName;
    private final boolean adminServlet;

    /** Zimbra answers account requests at two servlets: the one for users, and the one for administrators. */
    static AccountService forUsers(String syncName) {
        return new AccountService(syncName, false);
    }

    static AccountService forAdminServlet() {
        return new AccountService(null, true);
    }

    private AccountService(String syncName, boolean adminServlet) {
        this.adminServlet = adminServlet;
        this.syncName = syncName == null ? null : QName.get(syncName, AccountConstants.NAMESPACE);
    }

    @Override
    public void registerHandlers(DocumentDispatcher d) {
        d.registerHandler(AccountConstants.ENABLE_TWO_FACTOR_AUTH_REQUEST, new Enable());
        d.registerHandler(AccountConstants.DISABLE_TWO_FACTOR_AUTH_REQUEST, new Disable());
        d.registerHandler(AccountConstants.CREATE_APP_SPECIFIC_PASSWORD_REQUEST, new CreateApp());
        d.registerHandler(AccountConstants.GET_APP_SPECIFIC_PASSWORDS_REQUEST, new ListApps());
        d.registerHandler(AccountConstants.REVOKE_APP_SPECIFIC_PASSWORD_REQUEST, new RevokeApp());
        d.registerHandler(AccountConstants.GET_SCRATCH_CODES_REQUEST, new Codes(false));
        d.registerHandler(AccountConstants.GENERATE_SCRATCH_CODES_REQUEST, new Codes(true));
        d.registerHandler(AccountConstants.GET_TRUSTED_DEVICES_REQUEST, new Devices(Devices.LIST));
        d.registerHandler(AccountConstants.REVOKE_TRUSTED_DEVICE_REQUEST, new Devices(Devices.FORGET_THIS));
        d.registerHandler(AccountConstants.REVOKE_OTHER_TRUSTED_DEVICES_REQUEST, new Devices(Devices.FORGET_OTHERS));
        d.registerHandler(AccountConstants.SEND_TWO_FACTOR_AUTH_CODE_REQUEST,
                new CodeByMail(AccountConstants.SEND_TWO_FACTOR_AUTH_CODE_RESPONSE));
        d.registerHandler(AccountConstants.AUTH_REQUEST, adminServlet ? LoginDoor.forSmtp() : LoginDoor.forWeb());
        d.registerHandler(AccountConstants.CHANGE_PASSWORD_REQUEST, new PasswordChange());
        if (syncName != null) {
            d.registerHandler(syncName, LoginDoor.forSync());
        }
    }

    @Override
    public void deregisterHandlers(DocumentDispatcher d) {
        d.unRegisterHandler(AccountConstants.ENABLE_TWO_FACTOR_AUTH_REQUEST);
        d.unRegisterHandler(AccountConstants.DISABLE_TWO_FACTOR_AUTH_REQUEST);
        d.unRegisterHandler(AccountConstants.CREATE_APP_SPECIFIC_PASSWORD_REQUEST);
        d.unRegisterHandler(AccountConstants.GET_APP_SPECIFIC_PASSWORDS_REQUEST);
        d.unRegisterHandler(AccountConstants.REVOKE_APP_SPECIFIC_PASSWORD_REQUEST);
        d.unRegisterHandler(AccountConstants.GET_SCRATCH_CODES_REQUEST);
        d.unRegisterHandler(AccountConstants.GENERATE_SCRATCH_CODES_REQUEST);
        d.unRegisterHandler(AccountConstants.GET_TRUSTED_DEVICES_REQUEST);
        d.unRegisterHandler(AccountConstants.REVOKE_TRUSTED_DEVICE_REQUEST);
        d.unRegisterHandler(AccountConstants.REVOKE_OTHER_TRUSTED_DEVICES_REQUEST);
        d.unRegisterHandler(AccountConstants.SEND_TWO_FACTOR_AUTH_CODE_REQUEST);
        d.registerHandler(AccountConstants.AUTH_REQUEST, new com.zimbra.cs.service.account.Auth());   // Zimbra's own again
        d.registerHandler(AccountConstants.CHANGE_PASSWORD_REQUEST, new com.zimbra.cs.service.account.ChangePassword());
        if (syncName != null) {
            d.unRegisterHandler(syncName);
        }
    }

    /**
     * Setup, two requests: name and password give a secret and a short-lived token; that token and a code of the
     * authenticator app turn it on. No session is needed, because an account that must use 2FA has none before setup.
     */
    private static final class Enable extends AccountDocumentHandler {

        @Override
        public boolean needsAuth(Map<String, Object> context) {
            return false;
        }

        @Override
        public Element handle(Element req, Map<String, Object> context) throws ServiceException {
            String secret = HalfLogin.along(req, AuthToken.Usage.ENABLE_TWO_FACTOR_AUTH);
            return HalfLogin.opened(req, AuthToken.Usage.ENABLE_TWO_FACTOR_AUTH, r -> setUp(r, context, secret));
        }

        private static Element setUp(Element req, Map<String, Object> context, String sealedSecret) throws ServiceException {
            ZimbraSoapContext zsc = getZimbraSoapContext(context);
            Provisioning prov = Provisioning.getInstance();
            String name = req.getElement(AccountConstants.E_NAME).getTextTrim();
            String password = text(req, AccountConstants.E_PASSWORD);
            String method = text(req, AccountConstants.E_METHOD);
            Account a = prov.get(com.zimbra.common.account.Key.AccountBy.name, name);
            if (a == null) {
                throw AuthFailedServiceException.AUTH_FAILED(name, name, "account not found");
            }
            if (method != null && !AccountConstants.E_TWO_FACTOR_METHOD_APP.equals(method)) {
                throw ServiceException.INVALID_REQUEST("only the authenticator app is supported", null);
            }
            SecondStep second = new SecondStep(a, name);
            Element res = zsc.createElement(AccountConstants.ENABLE_TWO_FACTOR_AUTH_RESPONSE);
            if (password != null) {
                prov.authAccount(a, password, AuthContext.Protocol.soap);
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
            addCodes(res.addNonUniqueElement(AccountConstants.E_TWO_FACTOR_SCRATCH_CODES), codes);
            AuthToken session = AuthProvider.getAuthToken(a);
            boolean csrf = req.getAttributeBool(AccountConstants.A_CSRF_SUPPORT, false);
            HttpServletRequest hreq = (HttpServletRequest) context.get(SoapServlet.SERVLET_REQUEST);
            HttpServletResponse hres = (HttpServletResponse) context.get(SoapServlet.SERVLET_RESPONSE);
            session.setCsrfTokenEnabled(csrf);
            Confirmed.note(session);   // after the flag: it is part of the token
            session.encodeAuthResp(res, false);
            session.encode(hres, false, ZimbraCookie.secureCookie(hreq));
            Object salt = hreq.getAttribute(CsrfFilter.CSRF_SALT);
            if (csrf && salt instanceof Integer) {
                // The page goes on with the new session, so it needs the CSRF token that belongs to it.
                res.addNonUniqueElement(HeaderConstants.E_CSRFTOKEN)
                        .setText(CsrfUtil.generateCsrfToken(a.getId(), session.getExpires(), (Integer) salt, session));
            }
            return res;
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

    private abstract static class Own extends AccountDocumentHandler {

        @Override
        public Element handle(Element req, Map<String, Object> context) throws ServiceException {
            ZimbraSoapContext zsc = getZimbraSoapContext(context);
            Account a = getRequestedAccount(zsc);
            if (!canModifyOptions(zsc, a)) {
                throw ServiceException.PERM_DENIED("can not modify options");
            }
            return answer(req, zsc, a);
        }

        abstract Element answer(Element req, ZimbraSoapContext zsc, Account a) throws ServiceException;

        /** For everything that weakens the protection: only the user, not an administrator viewing the mailbox; with a code. */
        static void needCode(Element req, ZimbraSoapContext zsc, Account a) throws ServiceException {
            AuthToken at = zsc.getAuthToken();
            if (at == null || at.isDelegatedAuth() || !a.getId().equals(at.getAccountId())) {
                throw ServiceException.PERM_DENIED("only the user can do this; administrators reset the account instead");
            }
            needSetUp(a);
            Element c = req.getOptionalElement(AccountConstants.E_TWO_FACTOR_CODE);
            Confirmed.need(a, at, c == null ? req.getAttribute(AccountConstants.E_TWO_FACTOR_CODE, null) : c.getText());
        }

        static void needSetUp(Account a) throws ServiceException {
            if (!new SecondStep(a, a.getName()).isSetUp()) {
                throw ServiceException.PERM_DENIED("two-factor authentication is not set up");
            }
        }
    }

    private static final class Disable extends Own {
        @Override
        Element answer(Element req, ZimbraSoapContext zsc, Account a) throws ServiceException {
            needCode(req, zsc, a);
            new SecondStep(a, a.getName()).disableTwoFactorAuth(true);
            ZimbraLogs.event("two-factor authentication turned off", a);
            return zsc.createElement(AccountConstants.DISABLE_TWO_FACTOR_AUTH_RESPONSE);
        }
    }

    private static final class CreateApp extends Own {
        @Override
        Element answer(Element req, ZimbraSoapContext zsc, Account a) throws ServiceException {
            needCode(req, zsc, a);
            Element n = req.getOptionalElement(AccountConstants.A_APP_NAME);
            String name = n == null ? req.getAttribute(AccountConstants.A_APP_NAME, null) : n.getText();
            String pw = new AppPasswords(a, a.getName()).generatePassword(name).getPassword();
            ZimbraLogs.event("app password made", a);
            Element res = zsc.createElement(AccountConstants.CREATE_APP_SPECIFIC_PASSWORD_RESPONSE);
            res.addAttribute("pw", pw, Element.Disposition.CONTENT);
            return res;
        }
    }

    private static final class ListApps extends Own {
        @Override
        Element answer(Element req, ZimbraSoapContext zsc, Account a) throws ServiceException {
            Element res = zsc.createElement(AccountConstants.GET_APP_SPECIFIC_PASSWORDS_RESPONSE);
            Element list = res.addUniqueElement(AccountConstants.E_APP_SPECIFIC_PASSWORDS);
            for (AppSpecificPasswordData p : new AppPasswords(a, a.getName()).getPasswords()) {
                Element e = list.addNonUniqueElement(AccountConstants.E_APP_SPECIFIC_PASSWORD_DATA);
                e.addAttribute(AccountConstants.A_APP_NAME, p.getName());
                e.addAttribute(AccountConstants.A_DATE_CREATED, p.getDateCreated().longValue());
                if (p.getDateLastUsed() != null) {
                    e.addAttribute(AccountConstants.A_DATE_LAST_USED, p.getDateLastUsed().longValue());
                }
            }
            res.addAttribute("maxAppPasswords", AppPasswords.max(a), Element.Disposition.CONTENT);
            return res;
        }
    }

    private static final class RevokeApp extends Own {
        @Override
        Element answer(Element req, ZimbraSoapContext zsc, Account a) throws ServiceException {
            Element n = req.getOptionalElement(AccountConstants.A_APP_NAME);
            String name = n == null ? req.getAttribute(AccountConstants.A_APP_NAME) : n.getText();
            new AppPasswords(a, a.getName()).revoke(name);
            ZimbraLogs.event("app password removed", a);
            return zsc.createElement(AccountConstants.REVOKE_APP_SPECIFIC_PASSWORD_RESPONSE);
        }
    }

    private static final class Codes extends Own {
        private final boolean fresh;

        Codes(boolean fresh) {
            this.fresh = fresh;
        }

        @Override
        Element answer(Element req, ZimbraSoapContext zsc, Account a) throws ServiceException {
            if (fresh) {
                needCode(req, zsc, a);
            } else {
                needSetUp(a);
            }
            Element res = zsc.createElement(fresh ? AccountConstants.GENERATE_SCRATCH_CODES_RESPONSE
                    : AccountConstants.GET_SCRATCH_CODES_RESPONSE);
            BackupCodes b = new BackupCodes(a);
            addCodes(res.addUniqueElement(AccountConstants.E_TWO_FACTOR_SCRATCH_CODES), fresh ? b.generateCodes(null) : b.getCodes());
            if (fresh) {
                ZimbraLogs.event("new backup codes made", a);
            }
            return res;
        }
    }

    private static final class Devices extends Own {
        static final int LIST = 0;
        static final int FORGET_THIS = 1;
        static final int FORGET_OTHERS = 2;
        private final int what;

        Devices(int what) {
            this.what = what;
        }

        @Override
        public Element handle(Element req, Map<String, Object> context) throws ServiceException {
            ZimbraSoapContext zsc = getZimbraSoapContext(context);
            Account a = getRequestedAccount(zsc);
            if (!canModifyOptions(zsc, a)) {
                throw ServiceException.PERM_DENIED("can not modify options");
            }
            TrustedBrowsers t = new TrustedBrowsers(a);
            TrustedDeviceToken mine = t.getTokenFromRequest(req, context);
            if (what == FORGET_THIS) {
                t.revokeTrustedDevice(mine);
                HttpServletResponse hres = (HttpServletResponse) context.get(SoapServlet.SERVLET_RESPONSE);
                if (hres != null) {
                    ZimbraCookie.clearCookie(hres, ZimbraCookie.COOKIE_ZM_TRUST_TOKEN);
                }
                return zsc.createElement(AccountConstants.REVOKE_TRUSTED_DEVICE_RESPONSE);
            }
            if (what == FORGET_OTHERS) {
                t.revokeOtherTrustedDevices(mine);
                return zsc.createElement(AccountConstants.REVOKE_OTHER_TRUSTED_DEVICES_RESPONSE);
            }
            boolean here = mine != null && !mine.isExpired();
            Element res = zsc.createElement(AccountConstants.GET_TRUSTED_DEVICES_RESPONSE);
            res.addAttribute(AccountConstants.A_NUM_OTHER_TRUSTED_DEVICES, t.getTrustedDevices().size() - (here ? 1 : 0));
            res.addAttribute(AccountConstants.A_THIS_DEVICE_TRUSTED, here);
            return res;
        }

        @Override
        Element answer(Element req, ZimbraSoapContext zsc, Account a) {
            throw new IllegalStateException();   // handle() does it all
        }
    }

    /** The answers must look exactly as Zimbra's own pages read them: here an array, there a single object. */
    private static void addCodes(Element list, List<String> codes) {
        for (String c : codes) {
            list.addNonUniqueElement(AccountConstants.E_TWO_FACTOR_SCRATCH_CODE).setText(c);
        }
    }
}
