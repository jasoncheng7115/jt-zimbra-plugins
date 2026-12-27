package io.github.jasoncheng7115.zbrsso;

import java.lang.reflect.Field;
import java.util.Map;
import java.util.regex.Pattern;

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
import com.zimbra.cs.account.Domain;
import com.zimbra.cs.account.Provisioning;
import com.zimbra.cs.service.account.Auth;
import com.zimbra.cs.extension.ZimbraExtensionNotification;
import com.zimbra.soap.DocumentDispatcher;
import com.zimbra.soap.DocumentHandler;
import com.zimbra.soap.DocumentService;
import com.zimbra.soap.SoapServlet;

import org.dom4j.QName;

/**
 * Goes around the login request (AuthRequest) that is there already, Zimbra's own or the one of jt-zbr-2fa, and lets it do
 * the work. This class only
 *
 *   - tells {@link PasswordGate} whether the SMTP login helper is asking: by the port of the real connection,
 *   - ends the session made for that helper, which nobody uses,
 *   - lets Z-Push in with application codes. It asks with a request name of its own (its setting ZIMBRA_CUSTOM_AUTH_PAGE)
 *     that has a random part only the two servers know,
 *   - refuses the recovery code of a forgotten password: Zimbra does not ask the gate there.
 */
final class Door extends Auth {

    /** Set while a mail program or phone logs in through a web request: SMTP or Z-Push. */
    private static final ThreadLocal<Boolean> PROGRAM = new ThreadLocal<>();
    /** The same kind of request of jt-zbr-2fa. */
    private static final Pattern OTHER_SYNC = Pattern.compile("JtZbr2fa[A-Za-z]{32}Request");
    private static final Field NAME = nameField();
    private static final String START = "com.zimbra.cs.service.account.Auth:validate";

    private final DocumentHandler inner;
    private final boolean adminServlet;
    /** Not null: this is the door for Z-Push, and this one does the login: the same kind of door of jt-zbr-2fa, or Zimbra. */
    private final DocumentHandler others;

    private Door(DocumentHandler inner, boolean adminServlet, DocumentHandler others) {
        this.inner = inner;
        this.adminServlet = adminServlet;
        this.others = others;
    }

    private static Field nameField() {
        try {
            Field f = Element.class.getDeclaredField("mName");
            f.setAccessible(true);
            return f;
        } catch (ReflectiveOperationException | RuntimeException e) {
            ZimbraLog.extensions.error("%s: no login for Z-Push with this Zimbra version", JtZbrSsoExtension.PRODUCT, e);
            return null;
        }
    }

    static final class Service implements DocumentService {
        private final boolean adminServlet;
        private final String syncName;

        Service(boolean adminServlet, String syncName) {
            this.adminServlet = adminServlet;
            this.syncName = syncName;
        }

        @Override
        public void registerHandlers(DocumentDispatcher d) {
            DocumentHandler there = d.getHandlers().get(AccountConstants.AUTH_REQUEST);
            if (there != null) {
                d.registerHandler(AccountConstants.AUTH_REQUEST, new Door(there, adminServlet, null));
                if (syncName != null) {
                    DocumentHandler others = d.getHandlers().entrySet().stream()
                            .filter(e -> OTHER_SYNC.matcher(e.getKey().getName()).matches())
                            .map(Map.Entry::getValue).findFirst().orElse(there);
                    d.registerHandler(QName.get(syncName, AccountConstants.NAMESPACE), new Door(there, false, others));
                }
                Health.door(adminServlet);
            }
        }
    }

    /** true while the SMTP login helper or Z-Push is served. Anything else counts as the web client. */
    static boolean isMailProgram() {
        return Boolean.TRUE.equals(PROGRAM.get());
    }

    @Override
    public Element handle(Element req, Map<String, Object> context) throws ServiceException {
        if (others != null) {
            return sync(req, context);
        }
        refuseRecovery(req);
        HttpServletRequest http = (HttpServletRequest) context.get(SoapServlet.SERVLET_REQUEST);
        boolean smtp = adminServlet && http != null
                && http.getLocalPort() == Provisioning.getInstance().getLocalServer().getMtaAuthPort();
        if (!smtp) {
            return inner.handle(req, context);
        }
        PROGRAM.set(Boolean.TRUE);
        try {
            Element res = inner.handle(req, context);
            endSession(http);
            return res;
        } finally {
            PROGRAM.remove();
        }
    }

    /** Z-Push sends a name and a password, nothing else: refuse every other way in here. */
    private Element sync(Element req, Map<String, Object> context) throws ServiceException {
        hideName(req);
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
        if (a == null || req.getAttribute(AccountConstants.E_PASSWORD, null) == null) {
            throw AuthFailedServiceException.AUTH_FAILED(e.getText(), e.getText(), "account not found");
        }
        if (!isOurs(a)) {
            return others.handle(req, context);
        }
        PROGRAM.set(Boolean.TRUE);
        try {
            return others.handle(req, context);   // jt-zbr-2fa must know too that no person is there to answer
        } finally {
            PROGRAM.remove();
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

    /**
     * GraphQL runs Zimbra's login handler itself and does not come through here. Zimbra tells one listener about the start
     * of each login and ignores a second one: go in front of the one that is there (jt-zbr-2fa has one) and call it
     * afterwards. Only after all extensions have loaded.
     */
    static void watchOtherDoors() {
        try {
            Field f = ZimbraExtensionNotification.class.getDeclaredField("mHandlers");
            f.setAccessible(true);
            @SuppressWarnings("unchecked")
            Map<String, ZimbraExtensionNotification> all = (Map<String, ZimbraExtensionNotification>) f.get(null);
            ZimbraExtensionNotification next = all == null ? null : all.get(START);
            ZimbraExtensionNotification mine = new ZimbraExtensionNotification() {
                @Override
                public void execute(Object[] args) throws ServiceException {
                    refuseRecovery((Element) args[0]);
                    if (next != null) {
                        next.execute(args);
                    }
                }
            };
            if (next == null) {
                ZimbraExtensionNotification.register(START, mine);
            } else {
                all.put(START, mine);
            }
            if (((Map<?, ?>) f.get(null)).get(START) != mine) {
                throw new IllegalStateException("not registered");
            }
        } catch (ReflectiveOperationException | RuntimeException e) {
            Health.recoveryOpen();
            ZimbraLog.extensions.error("%s: recovery codes are not refused everywhere with this Zimbra version", JtZbrSsoExtension.PRODUCT, e);
        }
    }

    private static void refuseRecovery(Element req) throws ServiceException {
        if (req.getOptionalElement(AccountConstants.E_RECOVERY_CODE) == null
                && req.getAttribute(AccountConstants.E_RECOVERY_CODE, null) == null) {
            return;
        }
        Element e = req.getOptionalElement(AccountConstants.E_ACCOUNT);
        String name = e == null ? "" : e.getText();
        Key.AccountBy by = e == null ? Key.AccountBy.name
                : Key.AccountBy.fromString(e.getAttribute(AccountConstants.A_BY, Key.AccountBy.name.name()));
        Account a = by == Key.AccountBy.name && name.indexOf('@') < 0 ? null : Provisioning.getInstance().get(by, name);
        // without a full address the account is not known here yet
        boolean ours = a == null ? Settings.all().stream().anyMatch(s -> s.mode == DomainSettings.Mode.required) : isOurs(a);
        if (ours) {
            throw AuthFailedServiceException.AUTH_FAILED(name, name, "login through the identity provider is needed");
        }
    }

    static boolean isOurs(Account a) throws ServiceException {
        Domain d = Provisioning.getInstance().getDomain(a);
        return d != null && JtZbrSsoExtension.MECH.equals(d.getAuthMech());
    }

    private static void endSession(HttpServletRequest http) {
        Object o = http.getAttribute(SoapServlet.ZIMBRA_AUTH_TOKEN);
        if (!(o instanceof AuthToken)) {
            o = http.getAttribute("AuthToken");
        }
        try {
            if (o instanceof AuthToken && ((AuthToken) o).getUsage() == AuthToken.Usage.AUTH && isOurs(((AuthToken) o).getAccount())) {
                ((AuthToken) o).deRegister();
            }
        } catch (AuthTokenException | ServiceException e) {
            ZimbraLog.account.warn("%s: session of an SMTP login not ended", JtZbrSsoExtension.PRODUCT, e);
        }
    }
}
