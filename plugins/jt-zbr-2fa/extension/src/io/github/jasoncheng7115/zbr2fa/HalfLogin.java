package io.github.jasoncheng7115.zbr2fa;

import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;

import com.zimbra.common.account.Key;
import com.zimbra.common.service.ServiceException;
import com.zimbra.common.soap.AccountConstants;
import com.zimbra.common.soap.Element;
import com.zimbra.common.util.BlobMetaData;
import com.zimbra.common.util.ZimbraCookie;
import com.zimbra.common.util.ZimbraLog;
import com.zimbra.cs.account.Account;
import com.zimbra.cs.account.AccountServiceException;
import com.zimbra.cs.account.AccountServiceException.AuthFailedServiceException;
import com.zimbra.cs.account.AuthToken;
import com.zimbra.cs.account.AuthTokenException;
import com.zimbra.cs.account.Domain;
import com.zimbra.cs.account.Provisioning;
import com.zimbra.cs.extension.ZimbraExtensionNotification;
import com.zimbra.cs.service.AuthProvider;
import com.zimbra.cs.service.util.JWTUtil;
import com.zimbra.cs.util.AccountUtil;
import com.zimbra.soap.SoapServlet;

/**
 * Between the right password and the right code, a login has a token that is good for the second request only. It leaves
 * the server sealed, so that only this extension can read it and nothing else takes it for a session.
 * Used by all login requests: {@link LoginDoor} (web, SMTP, Z-Push) and {@link AdminLogin} (Administration Console).
 */
final class HalfLogin {

    /**
     * Shape of Zimbra's own tokens (key version, signature, data), because its login page reads from the data whether a
     * code is needed. There is no such key version, so everything that wants a real token refuses it.
     */
    private static final String PREFIX = "jt2f_";
    private static final String PURPOSE = "half login ";   // never the id of an account, see Conf.seal
    static final String TRUST_DAYS = "jtTrustDays";
    private static final String DOOR = JtZbr2faExtension.PRODUCT + ".door";
    /** What Zimbra calls at the start of its login handlers, whoever runs them. */
    private static final String[] STARTS = {"com.zimbra.cs.service.account.Auth:validate", "com.zimbra.cs.service.admin.Auth:validate"};

    private static volatile boolean watching;

    /** The rest of a request handler. */
    interface Stock {
        Element handle(Element req) throws ServiceException;
    }

    private HalfLogin() {
    }

    /**
     * Other extensions can run Zimbra's login handlers themselves and would skip everything below. Zimbra tells one listener
     * about the start of each login and ignores a second one: go in front of one that is there and call it afterwards.
     */
    static void watchOtherDoors() {
        try {
            Field f = ZimbraExtensionNotification.class.getDeclaredField("mHandlers");
            f.setAccessible(true);
            for (String key : STARTS) {
                @SuppressWarnings("unchecked")
                Map<String, ZimbraExtensionNotification> all = (Map<String, ZimbraExtensionNotification>) f.get(null);
                ZimbraExtensionNotification mine = listener(all == null ? null : all.get(key));
                if (all == null || all.get(key) == null) {
                    ZimbraExtensionNotification.register(key, mine);
                } else {
                    all.put(key, mine);
                }
                if (((Map<?, ?>) f.get(null)).get(key) != mine) {
                    throw new IllegalStateException("not registered: " + key);
                }
            }
            watching = true;
        } catch (ReflectiveOperationException | RuntimeException e) {
            ZimbraLog.extensions.error("%s: this Zimbra version is not supported", JtZbr2faExtension.PRODUCT, e);
        }
    }

    /** false: logins that other extensions start are not checked. */
    static boolean isWatching() {
        return watching;
    }

    private static ZimbraExtensionNotification listener(ZimbraExtensionNotification next) {
        return new ZimbraExtensionNotification() {
            @Override
            public void execute(Object[] args) throws ServiceException {
                refuseOtherDoors((Element) args[0], (Map<?, ?>) args[1]);
                if (next != null) {
                    next.execute(args);
                }
            }
        };
    }

    private static void refuseOtherDoors(Element req, Map<?, ?> context) throws ServiceException {
        if (context.get(DOOR) != null) {
            return;
        }
        Account a = named(req);
        boolean refuse = a != null && needed(a);
        Element t = req.getOptionalElement(AccountConstants.E_AUTH_TOKEN);
        Element jwt = req.getOptionalElement(AccountConstants.E_JWT_TOKEN);
        if (t != null) {
            refuse |= needed(ownerOf(() -> AuthProvider.getAuthToken(t.getText())));
        }
        if (jwt != null) {
            refuse |= needed(ownerOf(() -> AuthProvider.getJWToken(jwt.getText(), JWTUtil.getJWTSalt(jwt.getText()))));
        }
        if (refuse) {
            throw refused(req);
        }
    }

    /** A login of the Administration Console and its tools. */
    static Element adminLogin(Element req, Map<String, Object> context, Stock stock) throws ServiceException {
        Account a;
        String name = nameGiven(req);
        try {
            Element host = req.getOptionalElement(AccountConstants.E_VIRTUAL_HOST);
            a = name == null ? null : AccountUtil.getAccount(by(req), typed(req), host == null ? null : host.getText().toLowerCase(java.util.Locale.ROOT),
                    null, Provisioning.getInstance());
        } catch (ServiceException e) {
            return login(req, context, stock, false);   // not a name; Zimbra says what it says
        }
        boolean admin = a != null && (a.isIsAdminAccount() || a.isIsDomainAdminAccount() || a.isIsDelegatedAdminAccount());
        return Directory.login(a, name, typed(req), req.getAttribute(AccountConstants.E_PASSWORD, null), admin,
                (HttpServletRequest) context.get(SoapServlet.SERVLET_REQUEST), () -> login(req, context, stock, false));
    }

    private static String typed(Element req) {
        Element e = req.getOptionalElement(AccountConstants.E_ACCOUNT);
        return e == null ? req.getAttribute(AccountConstants.E_NAME, null) : e.getText();
    }

    /** A login that a person makes in the web client. */
    static Element personLogin(Element req, Map<String, Object> context, Stock stock) throws ServiceException {
        return Directory.login(named(req), nameGiven(req), typed(req), req.getAttribute(AccountConstants.E_PASSWORD, null), true,
                (HttpServletRequest) context.get(SoapServlet.SERVLET_REQUEST), () -> login(req, context, stock));
    }

    /** A login, for all doors: {@code stock} is Zimbra's own handler. */
    static Element login(Element req, Map<String, Object> context, Stock stock) throws ServiceException {
        // this login may make the account (zimbraAutoProvMode LAZY); the rules count from the start
        return login(req, context, stock, has(req, AccountConstants.E_PASSWORD) && named(req) == null);
    }

    private static Element login(Element req, Map<String, Object> context, Stock stock, boolean unknown) throws ServiceException {
        refuseSideDoors(req, context);
        context.put(DOOR, Boolean.TRUE);
        try {
            return check(opened(req, AuthToken.Usage.TWO_FACTOR_AUTH, stock), context, unknown);
        } finally {
            context.remove(DOOR);
        }
    }

    /** @param owner readable in the result for the password change: Zimbra's login page looks up the password rules with it. */
    static void seal(Element token, AuthToken.Usage usage, Account owner) throws ServiceException {
        seal(token, usage, owner, "");
    }

    /** @param with goes along inside the seal; {@link #along} reads it when the token comes back. */
    static void seal(Element token, AuthToken.Usage usage, Account owner, String with) throws ServiceException {
        try {
            StringBuilder data = new StringBuilder();
            if (usage == AuthToken.Usage.RESET_PASSWORD) {
                BlobMetaData.encodeMetaData("id", owner.getId(), data);
            }
            BlobMetaData.encodeMetaData("u", usage.getCode(), data);
            token.setText(PREFIX + Conf.sealShort(PURPOSE + usage.getCode(), token.getText() + (with.isEmpty() ? "" : " " + with)).replace('_', '.') + "_"
                    + HexFormat.of().formatHex(data.toString().getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) {
            throw ServiceException.FAILURE("login token", e);
        }
    }

    /**
     * Runs {@code stock} with the real token in the request, and takes it out again: Zimbra can log requests.
     * Anything else in that place stays as it is, for Zimbra to judge.
     */
    static Element opened(Element req, AuthToken.Usage usage, Stock stock) throws ServiceException {
        Element t = req.getOptionalElement(AccountConstants.E_AUTH_TOKEN);
        String text = t == null ? null : t.getText();
        if (text == null || !text.startsWith(PREFIX)) {
            return stock.handle(req);
        }
        try {
            t.setText(plain(text, usage).split(" ", 2)[0]);
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            throw AuthFailedServiceException.AUTH_FAILED("bad login token");
        }
        try {
            return stock.handle(req);
        } finally {
            t.setText(text);
        }
    }

    /** @return what went along with the sealed token of this request. */
    static String along(Element req, AuthToken.Usage usage) throws ServiceException {
        Element t = req.getOptionalElement(AccountConstants.E_AUTH_TOKEN);
        String text = t == null ? "" : t.getText();
        try {
            String[] p = text.startsWith(PREFIX) ? plain(text, usage).split(" ", 2) : new String[0];
            return p.length < 2 ? null : p[1];
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            throw AuthFailedServiceException.AUTH_FAILED("bad login token");
        }
    }

    private static String plain(String text, AuthToken.Usage usage) throws GeneralSecurityException {
        int end = text.indexOf('_', PREFIX.length());
        return Conf.openShort(PURPOSE + usage.getCode(),
                text.substring(PREFIX.length(), end < 0 ? text.length() : end).replace('.', '_'));
    }

    /** true: the login is not finished, whatever else the answer says. */
    static boolean isHalf(Element res) {
        Element t = res == null ? null : res.getOptionalElement(AccountConstants.E_AUTH_TOKEN);
        return t != null && t.getText().startsWith(PREFIX);
    }

    /** For a door that cannot do its checks: accounts with a second step stay outside. */
    static void refuseSecondStep(Element req) throws ServiceException {
        refuseOtherDoors(req, Collections.emptyMap());
    }

    /**
     * Ways to log in that have no place for a second step: a code sent to a recovery address, and JWT sessions, which
     * Zimbra exchanges without looking at what they were made for. Refused for accounts with a second step.
     */
    private static void refuseSideDoors(Element req, Map<String, Object> context) throws ServiceException {
        Element jwt = req.getOptionalElement(AccountConstants.E_JWT_TOKEN);
        if (jwt == null && !has(req, AccountConstants.E_RECOVERY_CODE)
                && !"JWT".equalsIgnoreCase(req.getAttribute(AccountConstants.A_TOKEN_TYPE, ""))) {
            return;
        }
        // Zimbra exchanges the text of the element, so that is what counts. Its own reader of such elements looks at other
        // places first (an attribute, the Authorization header), where the token of somebody else can be.
        Account a = jwt == null ? named(req) : ownerOf(() -> AuthProvider.getJWToken(jwt.getText(), JWTUtil.getSalt(null, context)));
        if (needed(a) || jwt != null && (has(jwt, AccountConstants.E_JWT_TOKEN) || has(jwt, "jwtSalt"))) {
            throw refused(req);
        }
    }

    /** Names the account only as the client did: it has not shown yet that it knows the password. */
    private static ServiceException refused(Element req) {
        Element e = req.getOptionalElement(AccountConstants.E_ACCOUNT);
        String who = e == null ? req.getAttribute(AccountConstants.E_NAME, "") : e.getText();
        return AuthFailedServiceException.AUTH_FAILED(who, who, "this kind of login is not possible with a second step");
    }

    private static boolean has(Element req, String name) {
        return req.getOptionalElement(name) != null || req.getAttribute(name, null) != null;
    }

    /** An owner that cannot be found counts as one with a second step. */
    private static boolean needed(Account a) {
        return a == null || new SecondStep(a, a.getName()).needed();
    }

    private interface Token {
        AuthToken read() throws AuthTokenException, ServiceException;
    }

    private static Account ownerOf(Token token) {
        try {
            AuthToken t = token.read();
            return t == null ? null : t.getAccount();
        } catch (AuthTokenException | ServiceException | RuntimeException e) {
            ZimbraLog.account.debug("bad token", e);
            return null;
        }
    }

    /** The account a login names, found as Zimbra does it. */
    private static Account named(Element req) throws ServiceException {
        String value = nameGiven(req);
        return value == null ? null : Provisioning.getInstance().get(by(req), value);
    }

    private static Key.AccountBy by(Element req) throws ServiceException {
        Element e = req.getOptionalElement(AccountConstants.E_ACCOUNT);
        return e == null ? Key.AccountBy.name : Key.AccountBy.fromString(e.getAttribute(AccountConstants.A_BY, Key.AccountBy.name.name()));
    }

    /** @return a short name with the domain of the address in the browser; null when the request names nobody */
    private static String nameGiven(Element req) throws ServiceException {
        Element e = req.getOptionalElement(AccountConstants.E_ACCOUNT);
        String value = e == null ? req.getAttribute(AccountConstants.E_NAME, null) : e.getText();   // the console sends a name
        Element host = req.getOptionalElement(AccountConstants.E_VIRTUAL_HOST);
        if (value != null && by(req) == Key.AccountBy.name && host != null && value.indexOf('@') < 0) {
            Domain d = Provisioning.getInstance().get(Key.DomainBy.virtualHostname, host.getText().toLowerCase(java.util.Locale.ROOT));
            value = d == null ? value : value + "@" + d.getName();
        }
        return value;
    }

    /** Looks at the answer of a login: whatever is not a finished login of an account with a second step goes out sealed. */
    private static Element check(Element res, Map<String, Object> context, boolean unknown) throws ServiceException {
        Element t = res == null ? null : res.getOptionalElement(AccountConstants.E_AUTH_TOKEN);
        if (t == null) {
            return res;
        }
        AuthToken at;
        Account a;
        try {
            at = AuthProvider.getAuthToken(t.getText());
            if (at != null && at.getUsage() == AuthToken.Usage.AUTH && unknown && needed(at.getAccount())) {
                at.deRegister();
                dropCookies((HttpServletResponse) context.get(SoapServlet.SERVLET_RESPONSE));
                throw AccountServiceException.TWO_FACTOR_SETUP_REQUIRED();
            }
            if (at == null || at.getUsage() == AuthToken.Usage.AUTH) {
                return res;
            }
            a = at.getAccount();
        } catch (AuthTokenException e) {   // a JWT: refuseSideDoors() let it through; look again at whose it really is
            if (res.getOptionalElement(AccountConstants.E_TWO_FACTOR_AUTH_REQUIRED) != null
                    || needed(ownerOf(() -> AuthProvider.getJWToken(t.getText(), JWTUtil.getJWTSalt(t.getText()))))) {
                dropCookies((HttpServletResponse) context.get(SoapServlet.SERVLET_RESPONSE));
                throw ServiceException.FAILURE("login token", e);
            }
            return res;
        }
        if (needed(a)) {
            dropCookies((HttpServletResponse) context.get(SoapServlet.SERVLET_RESPONSE));
            if (at.getUsage() == AuthToken.Usage.TWO_FACTOR_AUTH && a != null && a.isFeatureTrustedDevicesEnabled()) {
                res.addAttribute(TRUST_DAYS, a.getTwoFactorAuthTrustedDeviceTokenLifetime() / 86_400_000L);   // for our login page
            }
            seal(t, at.getUsage(), a);   // for the code, or for the password change that must come first
        }
        return res;
    }

    /** Zimbra also sends the token as a cookie. */
    private static void dropCookies(HttpServletResponse res) {
        if (res == null) {
            return;
        }
        List<String> keep = new ArrayList<>();
        boolean found = false;
        for (String c : res.getHeaders("Set-Cookie")) {
            if (c.startsWith(ZimbraCookie.COOKIE_ZM_AUTH_TOKEN + "=") || c.startsWith(ZimbraCookie.COOKIE_ZM_ADMIN_AUTH_TOKEN + "=")) {
                found = true;
            } else {
                keep.add(c);
            }
        }
        if (found) {
            res.setHeader("Set-Cookie", null);
            for (String c : keep) {
                res.addHeader("Set-Cookie", c);
            }
        }
    }
}
