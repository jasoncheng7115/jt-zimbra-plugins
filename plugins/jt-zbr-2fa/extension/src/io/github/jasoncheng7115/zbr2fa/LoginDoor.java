package io.github.jasoncheng7115.zbr2fa;

import java.lang.reflect.Field;
import java.util.Map;

import javax.servlet.http.HttpServletRequest;

import com.zimbra.common.account.Key;
import com.zimbra.common.service.ServiceException;
import com.zimbra.common.soap.AccountConstants;
import com.zimbra.common.soap.Element;
import com.zimbra.common.util.ZimbraLog;
import com.zimbra.cs.account.Account;
import com.zimbra.cs.account.AccountServiceException.AuthFailedServiceException;
import com.zimbra.cs.account.AuthToken;
import com.zimbra.cs.account.AuthTokenException;
import com.zimbra.cs.account.Provisioning;
import com.zimbra.cs.service.account.Auth;
import com.zimbra.soap.SoapServlet;
import com.zimbra.soap.ZimbraSoapContext;

/**
 * Zimbra's own login request (AuthRequest). All checks are Zimbra's; this class only makes sure of the door the
 * request came in at.
 *
 * Web: an app password must not open the web client. The port that decides it is the one of the real connection.
 *
 * SMTP: the login helper asks at the admin servlet and takes any token as success, so {@link SecondStep} refuses there
 * what is not a finished login. The session made for the helper is ended at once: nobody uses it.
 *
 * Z-Push: asks with a request name of its own (its setting ZIMBRA_CUSTOM_AUTH_PAGE) that has a random part only the two
 * servers know. App passwords are accepted there as they are for IMAP; the normal password is not.
 */
final class LoginDoor extends Auth {

    /** Set while a login runs that a mail program or phone made, not a browser: the port that counts for it. */
    private static final ThreadLocal<Integer> PROGRAM = new ThreadLocal<>();
    private static final ThreadLocal<String> BROWSER = new ThreadLocal<>();
    private static final Field PORT = field(ZimbraSoapContext.class, "mPort");
    private static final Field NAME = field(Element.class, "mName");

    private final boolean sync;
    private final boolean smtp;

    private LoginDoor(boolean sync, boolean smtp) {
        this.sync = sync;
        this.smtp = smtp;
    }

    static LoginDoor forWeb() {
        return new LoginDoor(false, false);
    }

    /** For the admin servlet (ports zimbraAdminPort and zimbraMtaAuthPort): only the SMTP helper uses this request there. */
    static LoginDoor forSmtp() {
        return new LoginDoor(false, true);
    }

    static LoginDoor forSync() {
        return new LoginDoor(true, false);
    }

    private static Field field(Class<?> c, String name) {
        try {
            Field f = c.getDeclaredField(name);
            f.setAccessible(true);
            return f;
        } catch (ReflectiveOperationException | RuntimeException e) {
            ZimbraLog.extensions.error("%s: this Zimbra version is not supported (%s)", JtZbr2faExtension.PRODUCT, name, e);
            return null;
        }
    }

    /** false: Zimbra changed inside, a newer version of this extension is needed. */
    static boolean works() {
        return PORT != null && NAME != null && SecondStep.namesExist();
    }

    /** @return the port that counts for a login made by a program (SMTP, Z-Push), or 0 for a normal one. */
    static int programPort() {
        Integer p = PROGRAM.get();
        return p == null ? 0 : p;
    }

    /** @return the browser that logs in at this moment, for the list of trusted browsers. */
    static String browser() {
        String b = BROWSER.get();
        return b == null ? Browser.UNKNOWN : b;
    }

    @Override
    public Element handle(Element req, Map<String, Object> context) throws ServiceException {
        HttpServletRequest http = (HttpServletRequest) context.get(SoapServlet.SERVLET_REQUEST);
        if (http == null) {   // a call inside mailboxd, not from outside
            return super.handle(req, context);
        }
        Account a = null;
        if (sync) {
            hideName(req);
            a = syncAccount(req);
        }
        int port = sync ? a.getServer().getMtaAuthPort() : http.getLocalPort();
        if (PORT != null) {
            try {
                PORT.set(getZimbraSoapContext(context), port);
            } catch (IllegalAccessException e) {
                throw ServiceException.FAILURE("login port", e);
            }
        } else if (sync) {
            throw ServiceException.FAILURE("login port", null);
        }
        if (!works() && !smtp) {   // an application code could open the web client here
            HalfLogin.refuseSecondStep(req);
        }
        if (!sync && !smtp) {
            BROWSER.set(Browser.of(http.getHeader("User-Agent")));
            try {
                return HalfLogin.personLogin(req, context, r -> super.handle(r, context));
            } finally {
                BROWSER.remove();
            }
        }
        PROGRAM.set(port);
        try {
            Element res = HalfLogin.login(req, context, r -> super.handle(r, context));
            if (smtp) {
                endSession(http);
            }
            if (HalfLogin.isHalf(res)) {   // the program would take any answer as success
                throw AuthFailedServiceException.AUTH_FAILED("the login is not finished");
            }
            return res;
        } finally {
            PROGRAM.remove();
        }
    }

    /** Only accounts with a second step: everything else stays exactly as Zimbra does it. */
    private static void endSession(HttpServletRequest http) {
        Object o = http.getAttribute(SoapServlet.ZIMBRA_AUTH_TOKEN);
        if (!(o instanceof AuthToken)) {
            o = http.getAttribute("AuthToken");
        }
        try {
            if (o instanceof AuthToken && ((AuthToken) o).getUsage() == AuthToken.Usage.AUTH) {
                AuthToken t = (AuthToken) o;
                Account a = t.getAccount();
                if (new SecondStep(a, a.getName()).isSetUp()) {
                    t.deRegister();
                }
            }
        } catch (AuthTokenException | ServiceException e) {
            ZimbraLog.account.warn("%s: session of an SMTP login not ended", JtZbr2faExtension.PRODUCT, e);
        }
    }

    /** Zimbra writes the name of every request to its log, and this one works like a password. */
    private static void hideName(Element req) throws ServiceException {
        try {
            if (NAME != null) {
                NAME.set(req, AccountConstants.E_AUTH_REQUEST);
                return;
            }
        } catch (IllegalAccessException e) {
            ZimbraLog.extensions.debug("name of the request", e);
        }
        throw ServiceException.FAILURE("this Zimbra version is not supported", null);
    }

    /** Z-Push sends a name and a password, nothing else: refuse every other way in here. */
    private static Account syncAccount(Element req) throws ServiceException {
        for (String no : new String[] {AccountConstants.E_AUTH_TOKEN, AccountConstants.E_JWT_TOKEN, AccountConstants.E_PREAUTH,
            AccountConstants.E_RECOVERY_CODE, AccountConstants.E_TWO_FACTOR_CODE, AccountConstants.E_TRUSTED_TOKEN,
            AccountConstants.E_VIRTUAL_HOST}) {
            if (req.getOptionalElement(no) != null || req.getAttribute(no, null) != null) {
                throw ServiceException.INVALID_REQUEST("only account and password are allowed here", null);
            }
        }
        Element e = req.getElement(AccountConstants.E_ACCOUNT);
        String by = e.getAttribute(AccountConstants.A_BY, Key.AccountBy.name.name());
        Account a = Key.AccountBy.name.name().equals(by) ? Provisioning.getInstance().get(Key.AccountBy.name, e.getText()) : null;
        if (a == null || a.getServer() == null || req.getAttribute(AccountConstants.E_PASSWORD, null) == null) {
            throw AuthFailedServiceException.AUTH_FAILED(e.getText(), e.getText(), "account not found");
        }
        return a;
    }
}
