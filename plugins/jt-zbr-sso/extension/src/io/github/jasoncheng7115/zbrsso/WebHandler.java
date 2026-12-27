package io.github.jasoncheng7115.zbrsso;

import java.io.IOException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.text.ParseException;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import javax.servlet.http.Cookie;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import com.zimbra.common.service.ServiceException;
import com.zimbra.common.util.ZimbraCookie;
import com.zimbra.common.util.ZimbraLog;
import com.zimbra.cs.account.Account;
import com.zimbra.cs.account.AuthToken;
import com.zimbra.cs.account.AuthTokenException;
import com.zimbra.cs.account.Provisioning;
import com.zimbra.cs.account.auth.AuthContext;
import com.zimbra.cs.extension.ExtensionHttpHandler;
import com.zimbra.cs.service.AuthProvider;
import com.zimbra.cs.servlet.ZimbraServlet;

import io.github.jasoncheng7115.zbrsso.Provider.Refused;
import io.github.jasoncheng7115.zbrsso.lib.nimbus.jwt.JWTClaimsSet;

/**
 * /service/extension/jt-zbr-sso/...
 *
 *   GET login?d=domain       to the identity provider (zimbraWebClientLoginURL points here)
 *       login?d=..&confirm=1   the same, but the person must log in again there; allows new application codes for 10 minutes
 *       login?d=..&client=advanced   opens the Classic web client also on phones and small screens
 *       login?d=..&t=ticket    test login of an administrator: no session
 *   GET callback             back from the provider: makes the Zimbra session
 *   POST saml                the same for SAML
 *   GET metadata?d=domain    SAML: what the provider has to know about us
 *   GET logout?d=domain      ends the session here and at the provider (zimbraWebClientLogoutURL)
 *   GET bye                  after it
 *   POST backchannel?d=domain   from the provider itself: somebody has logged out there
 *   POST                     the user's application codes: {"action": "status" | "create" | "revoke", ...}
 *
 * What a login has to remember until the browser comes back is in a sealed cookie: with several mailbox servers the
 * browser may come back to another one.
 */
public final class WebHandler extends ExtensionHttpHandler {

    private static final String PATH = "/service/extension/" + JtZbrSsoExtension.PRODUCT;
    private static final String STATE_COOKIE = "JTSSO_S_";
    private static final String CONFIRMED_COOKIE = "JTSSO_C";
    private static final String ID_COOKIE = "JTSSO_I";
    private static final String OPENED_COOKIE = "JTSSO_O";
    private static final int LOGIN_SECONDS = 600;
    /** Back at the login so soon after one: the web client has closed the session itself. */
    private static final int OPENED_SECONDS = 20;
    private static final int CONFIRMED_SECONDS = 600;
    private static final int ID_SECONDS = 7 * 86_400;
    private static final int MAX_COOKIE = 3500;
    private static final int MAX_LOGOUT = 32_768;
    private static final int MAX_SAML = 2 * Saml.MAX_ANSWER;
    private static final Pattern STATE = Pattern.compile("[A-Za-z0-9_-]{43}");
    /** States that came back already: each is good for one login. */
    private static final Set<String> USED = Collections.newSetFromMap(new Bounded<>(20_000));

    @Override
    public String getPath() {
        return "/" + JtZbrSsoExtension.PRODUCT;
    }

    @Override
    public void doGet(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        String uri = req.getRequestURI();
        String path = uri.startsWith(PATH + "/") ? uri.substring(PATH.length() + 1) : "";
        int slash = path.indexOf('/');
        String page = path.startsWith(Provider.CALLBACK) ? "callback" : path;
        String domain = slash < 0 ? "" : path.substring(slash + 1);
        page(req, resp, page, () -> {
            switch (page) {
                case "login":
                    login(req, resp);
                    return;
                case "callback":
                    callback(req, resp, domain);
                    return;
                case "logout":
                    logout(req, resp);
                    return;
                case "metadata":
                    metadata(req, resp);
                    return;
                case "bye":
                    Pages.of(req).show(resp, 200, "bye_title",
                            req.getParameter("saml") == null ? "bye_text" : "bye_saml_text", "/", "again");
                    return;
                default:
                    resp.sendError(HttpServletResponse.SC_NOT_FOUND);
            }
        });
    }

    private interface Work {
        void run() throws IOException, Refused, ServiceException, JSONException, GeneralSecurityException;
    }

    /** Shows a page also when it does not work. */
    private static void page(HttpServletRequest req, HttpServletResponse resp, String page, Work work) throws IOException {
        try {
            work.run();
        } catch (Refused e) {
            ZimbraLog.security.warn("%s: %s refused: %s%s, ip=%s", JtZbrSsoExtension.PRODUCT, page, e.code,
                    e.getCause() == null ? "" : " (" + clean(e.getCause()) + ")", address(req));
            Pages.of(req).refused(resp, e.code);
        } catch (ServiceException e) {
            // the account's state (locked, closed, maintenance): Zimbra has written the reason to its log
            ZimbraLog.account.warn("%s: %s failed", JtZbrSsoExtension.PRODUCT, page, e);
            Pages.of(req).refused(resp, "account_state");
        } catch (GeneralSecurityException | JSONException e) {
            ZimbraLog.extensions.warn("%s: %s failed", JtZbrSsoExtension.PRODUCT, page, e);
            Pages.of(req).refused(resp, "internal");
        }
    }

    /** The browser's address; behind a trusted proxy the one the proxy tells. */
    private static String address(HttpServletRequest req) {
        String ip = ZimbraServlet.getOrigIp(req);
        return ip == null ? ZimbraServlet.getClientIp(req) : ip;
    }

    /** One line, no control characters: parts of it come from outside. */
    private static String clean(Throwable t) {
        String m = t.getClass().getSimpleName() + ": " + t.getMessage();
        return (m.length() > 300 ? m.substring(0, 300) : m).replaceAll("\\p{Cntrl}", " ");
    }

    private static void login(HttpServletRequest req, HttpServletResponse resp)
            throws IOException, Refused, GeneralSecurityException, JSONException {
        DomainSettings s = Settings.of(req.getParameter("d"));
        if (s == null) {
            throw new Refused("settings");
        }
        String purpose = "login";
        String account = "";
        if (req.getParameter("t") != null) {
            JSONObject t = Settings.open("test", req.getParameter("t"));
            s = t == null || !s.domain.equals(t.getString("d")) ? null : Settings.of(s.domain, t.getString("f"));
            if (s == null) {
                throw new Refused("test_ticket");
            }
            purpose = "test";
        } else if (s.mode == DomainSettings.Mode.off) {
            throw new Refused("switched_off");
        } else if (req.getParameter("confirm") != null) {
            purpose = "confirm";
            if (s.saml && !s.samlSigned) {
                throw new Refused("saml_unsigned");   // the provider's answer does not say whether it has asked for the password
            }
            account = session(req).getAccountId();
        }
        // On phones and small screens Zimbra logs out when it has no Modern UI. The provider would log in again without
        // a question, and so on without end: stop, and let the person choose.
        boolean classic = "advanced".equals(req.getParameter("client"));
        if ("login".equals(purpose) && !classic && cookie(req, OPENED_COOKIE) != null) {
            cookie(resp, OPENED_COOKIE, "", 0, "Lax");
            Pages.of(req).choose(resp, "loop_title", "loop_text", PATH + "/login?client=advanced&d=" + s.domain, "loop_open", "/", "again");
            return;
        }
        String state = Rand.token();
        String nonce = Rand.token();
        String verifier = Rand.token();
        long now = System.currentTimeMillis();
        boolean fresh = "confirm".equals(purpose);
        if (s.saml) {
            Referers.forget(req.getServletContext(), s.host());
        }
        String to = s.saml ? Saml.loginAddress(s, "_" + nonce, state, fresh) : Provider.of(s).loginAddress(state, nonce, verifier, fresh);
        cookie(resp, STATE_COOKIE + state.substring(0, 8), Settings.seal("state", new JSONObject().put("d", s.domain)
                .put("f", s.fingerprint()).put("s", state).put("n", nonce).put("v", verifier).put("p", purpose)
                .put("a", account).put("c", classic).put("at", now).put("exp", now + LOGIN_SECONDS * 1000L)), LOGIN_SECONDS, "Lax");
        resp.setHeader("Cache-Control", "no-store");
        resp.setHeader("Referrer-Policy", "no-referrer");
        resp.sendRedirect(to);
    }

    /** The web client session of this browser. */
    private static AuthToken session(HttpServletRequest req) throws Refused {
        AuthToken at;
        try {
            at = AuthProvider.getAuthToken(req, false);
            if (at == null || at.getUsage() != AuthToken.Usage.AUTH || !at.isRegistered() || at.isDelegatedAuth()) {
                throw new Refused("no_session");
            }
            AuthProvider.validateAuthToken(Provisioning.getInstance(), at, false);
        } catch (AuthTokenException | ServiceException e) {
            throw new Refused("no_session", e);
        }
        return at;
    }

    /** What the login that this answer belongs to has remembered. Each is good for one answer, in the browser that began it. */
    private static JSONObject pending(HttpServletRequest req, HttpServletResponse resp, String state) throws Refused, JSONException {
        if (state == null || !STATE.matcher(state).matches()) {
            throw new Refused("state");
        }
        String name = STATE_COOKIE + state.substring(0, 8);
        String sealed = cookie(req, name);
        JSONObject o = sealed == null ? null : Settings.open("state", sealed);
        if (o == null || !Rand.same(state, o.getString("s"))) {
            throw new Refused("state");
        }
        cookie(resp, name, "", 0, "Lax");
        synchronized (USED) {
            if (!USED.add(state)) {
                throw new Refused("state");
            }
        }
        return o;
    }

    /**
     * Every mail domain has its own address here. So the code of one provider cannot be passed off as an answer of another
     * domain's provider, and is not sent to that one (mix-up): the provider only answers to the address it knows.
     */
    private static void callback(HttpServletRequest req, HttpServletResponse resp, String domain)
            throws IOException, Refused, ServiceException, JSONException, GeneralSecurityException {
        JSONObject o = pending(req, resp, req.getParameter("state"));
        DomainSettings s = Settings.of(o.getString("d"), o.getString("f"));
        if (s == null || s.saml || !s.domain.equals(domain)) {   // before anything is sent to the provider
            throw new Refused("state");
        }
        Provider p = Provider.of(s);
        String iss = req.getParameter("iss");
        if (iss == null ? p.namesItself() : !iss.equals(s.issuer)) {
            throw new Refused("provider_issuer");
        }
        String error = req.getParameter("error");
        String code = req.getParameter("code");
        if (error != null || code == null || code.isEmpty() || code.length() > 8000) {
            throw new Refused("provider_refused", new IOException(error == null ? "no code" : error));
        }
        String idToken = p.token(code, o.getString("v"));
        finish(req, resp, s, o, p.verify(idToken, o.getString("n")), idToken);
    }

    /** The answer of a SAML provider. It comes from there as a form, so the first time without our cookies. */
    private static void saml(HttpServletRequest req, HttpServletResponse resp)
            throws IOException, Refused, ServiceException, JSONException, GeneralSecurityException, Http.Reject {
        String body = Http.readText(req, MAX_SAML);
        String answer = query(body, "SAMLResponse");
        String state = query(body, "RelayState");
        if (answer == null || state == null || !STATE.matcher(state).matches()) {
            throw new Refused("state");
        }
        if (query(body, "again") == null) {
            Pages.of(req).sendAgain(resp, PATH + "/saml", answer, state);
            return;
        }
        JSONObject o = pending(req, resp, state);
        DomainSettings s = Settings.of(o.getString("d"), o.getString("f"));
        if (s == null || !s.saml) {
            throw new Refused("state");
        }
        finish(req, resp, s, o, Saml.verify(s, answer, "_" + o.getString("n")), null);
    }

    private static void metadata(HttpServletRequest req, HttpServletResponse resp) throws IOException, Refused, JSONException {
        DomainSettings s = Settings.of(req.getParameter("d"));
        DomainSettings next = s == null ? null : s.next();
        s = next != null && next.saml ? next : s;
        if (s == null || !s.saml) {
            throw new Refused("settings");
        }
        resp.setContentType("application/samlmetadata+xml; charset=utf-8");
        resp.setHeader("Cache-Control", "no-store");
        resp.setHeader("X-Content-Type-Options", "nosniff");
        resp.setHeader("Content-Disposition", "attachment; filename=\"zimbra-metadata.xml\"");
        // a file to save, not a page; everything variable in it is escaped
        resp.getOutputStream().write(Saml.metadata(s).getBytes(StandardCharsets.UTF_8));   // nosemgrep: no-direct-response-writer
    }

    /** From here on it does not matter how the provider was asked. */
    private static void finish(HttpServletRequest req, HttpServletResponse resp, DomainSettings s, JSONObject o, JWTClaimsSet claims,
            String idToken) throws IOException, Refused, ServiceException, JSONException, GeneralSecurityException {
        switch (o.getString("p")) {
            case "test":
                test(req, resp, s, claims);
                return;
            case "confirm":
                confirm(req, resp, s, claims, o);
                return;
            default:
                if (s.mode == DomainSettings.Mode.off) {
                    throw new Refused("switched_off");
                }
                open(req, resp, s, claims, idToken, o.optBoolean("c"));
        }
    }

    private static void open(HttpServletRequest req, HttpServletResponse resp, DomainSettings s, JWTClaimsSet claims,
            String idToken, boolean classic) throws IOException, Refused, ServiceException, JSONException, GeneralSecurityException {
        Account a = Link.find(s, claims, true);
        Map<String, Object> ctx = new HashMap<>();
        ctx.put(AuthContext.AC_ORIGINATING_CLIENT_IP, ZimbraServlet.getOrigIp(req));
        ctx.put(AuthContext.AC_REMOTE_IP, ZimbraServlet.getClientIp(req));
        ctx.put(AuthContext.AC_ACCOUNT_NAME_PASSEDIN, a.getName());
        ctx.put(AuthContext.AC_USER_AGENT, req.getHeader("User-Agent"));
        Provisioning.getInstance().ssoAuthAccount(a, AuthContext.Protocol.soap, ctx);   // status, lockout, last login, log
        noteLogin(a);
        AuthToken at = AuthProvider.getAuthToken(a);
        Provisioning.getInstance().reload(a);
        if (!Link.isLinkedTo(a, Link.person(s, Link.subject(s, claims)))) {   // blocked or released while this login was running
            end(at);
            throw new Refused("blocked");
        }
        at.setCsrfTokenEnabled(true);
        at.encode(resp, false, true, false);
        Sessions.note(s, claims, at);
        long exp = System.currentTimeMillis() + ID_SECONDS * 1000L;
        String id = idToken == null ? "" : Settings.seal("id", new JSONObject().put("t", idToken).put("exp", exp));
        if (!id.isEmpty() && id.length() <= MAX_COOKIE) {   // else the provider asks at logout whether the person is sure
            cookie(resp, ID_COOKIE, id, ID_SECONDS, "Lax");
        }
        Log.event("web login through the identity provider", a);
        // a page, not a redirect: with SameSite=Strict the browser would not send the new cookie on a redirect from outside
        cookie(resp, OPENED_COOKIE, "1", OPENED_SECONDS, "Lax");
        Pages.of(req).forward(resp, classic ? "/?client=advanced" : "/");
    }

    private static void end(AuthToken at) throws ServiceException {
        try {
            at.deRegister();
        } catch (AuthTokenException e) {
            throw ServiceException.FAILURE("session not ended", e);
        }
    }

    /** Only the date for the application codes is lost when LDAP cannot be written. */
    private static void noteLogin(Account a) {
        try {
            Link.noteLogin(a);
        } catch (ServiceException e) {
            ZimbraLog.account.warn("%s: day of the login not stored", JtZbrSsoExtension.PRODUCT, e);
        }
    }

    /** The person of this session has just logged in again at the provider, not merely come back with an old session there. */
    private static void confirm(HttpServletRequest req, HttpServletResponse resp, DomainSettings s, JWTClaimsSet c, JSONObject o)
            throws IOException, Refused, ServiceException, JSONException, GeneralSecurityException {
        if (s.saml && !s.samlSigned) {   // changed since the login began
            throw new Refused("saml_unsigned");
        }
        String id = session(req).getAccountId();
        if (!id.equals(o.getString("a"))) {
            throw new Refused("no_session");
        }
        Date at;
        try {
            at = c.getDateClaim("auth_time");
        } catch (ParseException e) {
            throw new Refused("no_auth_time", e);
        }
        if (at == null) {
            throw new Refused("no_auth_time");
        }
        if (at.getTime() < o.getLong("at") - Provider.CLOCK_SECONDS * 1000L) {
            throw new Refused("old_login");
        }
        Account a = Link.find(s, c, true);
        if (!a.getId().equals(id)) {
            throw new Refused("other_person");
        }
        noteLogin(a);
        cookie(resp, CONFIRMED_COOKIE, Settings.seal("confirmed", new JSONObject().put("a", id)
                .put("exp", System.currentTimeMillis() + CONFIRMED_SECONDS * 1000L)), CONFIRMED_SECONDS, "Strict");
        Pages.of(req).close(resp, "confirmed_title", "confirmed_text");
    }

    private static void test(HttpServletRequest req, HttpServletResponse resp, DomainSettings s, JWTClaimsSet c)
            throws IOException, Refused, ServiceException, JSONException {
        String subject = Link.subject(s, c);
        String result;
        try {
            result = Link.find(s, c, false).getName();
        } catch (Refused e) {
            result = Pages.of(req).text("error_" + e.code);
        }
        if (!AdminHandler.tested(s)) {   // changed meanwhile
            throw new Refused("test_ticket");
        }
        LoginPageCache.forget(req.getServletContext());
        ZimbraLog.security.info("%s: test login passed, domain=%s", JtZbrSsoExtension.PRODUCT, s.domain);
        Pages.of(req).table(resp, "test_title", "test_text", new String[][] {{"test_subject", subject},
            {"test_email", String.valueOf(c.getClaim("email"))}, {"test_verified", String.valueOf(c.getClaim("email_verified"))},
            {"test_name", String.valueOf(c.getClaim("preferred_username"))}, {"test_account", result}});
    }

    private static void logout(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        try {
            AuthToken at = AuthProvider.getAuthToken(req, false);
            if (at != null) {
                at.deRegister();
            }
        } catch (AuthTokenException e) {
            ZimbraLog.account.debug("%s: no session to end", JtZbrSsoExtension.PRODUCT, e);
        }
        ZimbraCookie.clearCookie(resp, ZimbraCookie.COOKIE_ZM_AUTH_TOKEN);
        String sealed = cookie(req, ID_COOKIE);
        cookie(resp, ID_COOKIE, "", 0, "Lax");
        cookie(resp, CONFIRMED_COOKIE, "", 0, "Strict");
        cookie(resp, OPENED_COOKIE, "", 0, "Lax");
        String to = null;
        DomainSettings s = Settings.of(req.getParameter("d"));
        if (s != null && s.saml) {
            to = s.logoutUrl.isEmpty() ? PATH + "/bye?saml=1" : s.logoutUrl;
        } else if (s != null) {
            JSONObject o = sealed == null ? null : Settings.open("id", sealed);
            try {
                to = Provider.of(s).logoutAddress(o == null ? null : o.optString("t"));
            } catch (Refused e) {   // provider down: here the session has ended anyway
                ZimbraLog.account.warn("%s: no logout at the provider: %s", JtZbrSsoExtension.PRODUCT, e.code);
            }
        }
        resp.setHeader("Cache-Control", "no-store");
        resp.setHeader("Referrer-Policy", "no-referrer");
        resp.sendRedirect(to == null ? PATH + "/bye" : to);
    }

    private static String cookie(HttpServletRequest req, String name) {
        Cookie[] all = req.getCookies();
        for (int i = 0; all != null && i < all.length; i++) {
            if (name.equals(all[i].getName())) {
                return all[i].getValue();
            }
        }
        return null;
    }

    /** Only for these pages, never readable by a script. */
    private static void cookie(HttpServletResponse resp, String name, String value, int seconds, String sameSite) {
        resp.addHeader("Set-Cookie", name + "=" + value + "; Path=" + PATH + "; Max-Age=" + seconds
                + "; Secure; HttpOnly; SameSite=" + sameSite);
    }

    // ------------------------------------------------------------------------------------------ the user's own codes

    @Override
    public void doPost(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        if ((PATH + "/backchannel").equals(req.getRequestURI())) {
            backchannel(req, resp);
            return;
        }
        if ((PATH + "/saml").equals(req.getRequestURI())) {
            page(req, resp, "saml", () -> {
                try {
                    saml(req, resp);
                } catch (Http.Reject e) {
                    throw new Refused("token_content", e);
                }
            });
            return;
        }
        try {
            AuthToken at = Http.session(req, false);
            if (at.isDelegatedAuth()) {   // an administrator who looks into the mailbox
                throw new Http.Reject(403, "own_session_only");
            }
            Account a = at.getAccount();
            DomainSettings s = Settings.of(a.getDomainName());
            // next to passwords (optional) Zimbra checks mail programs itself: a code would not work there
            if (s == null || s.mode != DomainSettings.Mode.required || !AppCodes.allowed(a)) {
                throw new Http.Reject(404, "switched_off");
            }
            JSONObject in = Http.readJson(req, 4096);
            boolean local = PasswordGate.keepsPassword(s, a);
            switch (in.optString("action", "")) {
                case "status":
                    Http.send(resp, 200, status(req, s, a, local));
                    return;
                case "create":
                    if (local) {
                        password(req, a, in.optString("password", ""));
                    } else if (!isConfirmed(req, a)) {
                        throw new Http.Reject(403, "confirm");
                    }
                    String code = AppCodes.create(a, in.optString("name", ""));
                    Log.event("application code made", a);
                    Http.send(resp, 200, status(req, s, a, local).put("code", code));
                    return;
                case "revoke":
                    if (!AppCodes.remove(a, in.optString("name", ""))) {
                        throw new Http.Reject(404, "name");
                    }
                    Log.event("application code removed", a);
                    Http.send(resp, 200, status(req, s, a, local));
                    return;
                default:
                    throw new Http.Reject(400, "action");
            }
        } catch (Http.Reject r) {
            Http.error(resp, r.status, r.code);
        } catch (ServiceException | JSONException e) {
            ZimbraLog.account.warn("%s: request failed", JtZbrSsoExtension.PRODUCT, e);
            Http.error(resp, 500, "internal");
        }
    }

    /** From server to server, without a cookie: the signature of the message is what counts. */
    private static void backchannel(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        try {
            DomainSettings s = Settings.of(query(req.getQueryString(), "d"));
            if (s == null || s.saml || s.mode == DomainSettings.Mode.off) {
                throw new Refused("switched_off");
            }
            String token = query(Http.readText(req, MAX_LOGOUT), "logout_token");
            if (token == null) {
                throw new Refused("token_content");
            }
            Sessions.end(s, Provider.of(s).verifyLogout(token));
            Http.send(resp, 200, new JSONObject());
        } catch (Refused e) {
            ZimbraLog.security.warn("%s: logout by the provider refused: %s%s, ip=%s", JtZbrSsoExtension.PRODUCT, e.code,
                    e.getCause() == null ? "" : " (" + clean(e.getCause()) + ")", address(req));
            Http.error(resp, 400, "invalid_request");
        } catch (Http.Reject e) {
            Http.error(resp, e.status, "invalid_request");
        } catch (ServiceException e) {
            ZimbraLog.account.warn("%s: logout by the provider failed", JtZbrSsoExtension.PRODUCT, e);
            Http.error(resp, 500, "internal");
        }
    }

    /** Read here and not by the container, which would mix address and body. */
    private static String query(String text, String name) {
        for (String p : text == null ? new String[0] : text.split("&", 20)) {
            if (p.startsWith(name + "=")) {
                try {
                    return URLDecoder.decode(p.substring(name.length() + 1), StandardCharsets.UTF_8);
                } catch (IllegalArgumentException e) {
                    return null;
                }
            }
        }
        return null;
    }

    private static boolean isConfirmed(HttpServletRequest req, Account a) {
        String sealed = cookie(req, CONFIRMED_COOKIE);
        JSONObject o = sealed == null ? null : Settings.open("confirmed", sealed);
        return o != null && a.getId().equals(o.optString("a"));
    }

    /** These accounts have no login at the provider: they type their Zimbra password. Zimbra counts wrong ones. */
    private static void password(HttpServletRequest req, Account a, String password) throws Http.Reject {
        Map<String, Object> ctx = new HashMap<>();
        ctx.put(AuthContext.AC_ORIGINATING_CLIENT_IP, ZimbraServlet.getOrigIp(req));
        ctx.put(AuthContext.AC_ACCOUNT_NAME_PASSEDIN, a.getName());
        ctx.put(AuthContext.AC_USER_AGENT, req.getHeader("User-Agent"));
        try {
            if (password.isEmpty()) {
                throw new Http.Reject(403, "password");
            }
            Provisioning.getInstance().authAccount(a, password, AuthContext.Protocol.soap, ctx);
        } catch (ServiceException e) {
            throw new Http.Reject(403, "password");
        }
    }

    private static JSONObject status(HttpServletRequest req, DomainSettings s, Account a, boolean local) throws JSONException {
        JSONArray codes = new JSONArray();
        for (AppCodes.Code c : AppCodes.all(a)) {
            if (!c.isExpired(a)) {
                codes.put(new JSONObject().put("name", c.name).put("created", c.created).put("used", c.used));
            }
        }
        return new JSONObject().put("codes", codes).put("max", AppCodes.max(a)).put("local", local)
                .put("confirmed", isConfirmed(req, a)).put("required", s.mode == DomainSettings.Mode.required)
                .put("days", local ? 0 : s.codesDays).put("confirm", PATH + "/login?confirm=1&d=" + s.domain);
    }
}
