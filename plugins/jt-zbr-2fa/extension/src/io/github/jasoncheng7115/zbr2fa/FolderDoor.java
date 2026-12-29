package io.github.jasoncheng7115.zbr2fa;

import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.EnumSet;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;

import javax.servlet.DispatcherType;
import javax.servlet.Filter;
import javax.servlet.FilterChain;
import javax.servlet.FilterConfig;
import javax.servlet.ServletException;
import javax.servlet.ServletRequest;
import javax.servlet.ServletResponse;
import javax.servlet.http.Cookie;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletRequestWrapper;
import javax.servlet.http.HttpServletResponse;
import javax.servlet.http.HttpServletResponseWrapper;

import com.zimbra.common.account.Key;
import com.zimbra.common.account.ZAttrProvisioning;
import com.zimbra.common.service.ServiceException;
import com.zimbra.common.util.HttpUtil;
import com.zimbra.common.util.ZimbraCookie;
import com.zimbra.common.util.ZimbraLog;
import com.zimbra.cs.account.Account;
import com.zimbra.cs.account.AuthToken;
import com.zimbra.cs.account.AuthTokenException;
import com.zimbra.cs.account.Domain;
import com.zimbra.cs.account.Provisioning;
import com.zimbra.cs.account.auth.AuthContext;
import com.zimbra.cs.service.AuthProvider;
import com.zimbra.cs.servlet.ZimbraServlet;
import com.zimbra.cs.servlet.util.AuthUtil;

/**
 * Folder addresses (/home and /user) opened by a program with a name and a password: subscribed calendars, feeds,
 * export and import. Zimbra compares only the normal password there, never an application code, and answers with the
 * cookie of a web session.
 *
 * For accounts with a second step this door checks the application code (the check is Zimbra's own, the one for CalDAV:
 * same log lines, same lockout) and passes the request on with a session that lives as long as the request. The program
 * never gets that session. Everybody else goes through untouched; {@link SecondStep} still refuses what does not come
 * through here.
 */
final class FolderDoor implements Filter {

    private static final String BASIC = "Basic ";
    private static final int MAX_HEADER = 4096;
    private static volatile boolean open;

    /** false: the web server did not take the filter; such addresses stay refused, as in earlier versions. */
    static boolean works() {
        return open;
    }

    /**
     * Called while the web application starts. Its own way to add a filter is closed by then (Zimbra loads extensions
     * from a servlet), so this asks Jetty's handler, which allows it at any time. By name: Jetty hides its classes here.
     */
    static void open() {
        try {
            ClassLoader l = Thread.currentThread().getContextClassLoader();
            Object app = call(l, "getContext");
            Object handler = call(app, "getServletHandler");
            Class<?> holderClass = handler.getClass().getClassLoader().loadClass("org.eclipse.jetty.servlet.FilterHolder");
            Object holder = holderClass.getConstructor(Filter.class).newInstance(new FolderDoor());
            holderClass.getMethod("setName", String.class).invoke(holder, JtZbr2faExtension.PRODUCT);
            Method add = handler.getClass().getMethod("addFilterWithMapping", holderClass, String.class, EnumSet.class);
            for (String path : new String[] {"/home/*", "/user/*"}) {
                add.invoke(handler, holder, path, EnumSet.of(DispatcherType.REQUEST, DispatcherType.FORWARD));
            }
            call(holder, "start");
            call(holder, "initialize");
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            ZimbraLog.extensions.error("%s: calendar subscriptions and other folder addresses do not take application codes", JtZbr2faExtension.PRODUCT, e);
        }
    }

    private static Object call(Object o, String method) throws ReflectiveOperationException {
        return o.getClass().getMethod(method).invoke(o);
    }

    @Override
    public void init(FilterConfig config) {
        open = true;
    }

    @Override
    public void destroy() {
        open = false;
    }

    @Override
    public void doFilter(ServletRequest rq, ServletResponse rs, FilterChain chain) throws IOException, ServletException {
        HttpServletRequest req = (HttpServletRequest) rq;
        HttpServletResponse resp = (HttpServletResponse) rs;
        String[] given = given(req);
        Account a = given == null ? null : withSecondStep(req, given[0]);
        if (a == null) {
            chain.doFilter(rq, rs);
            return;
        }
        AuthToken session = null;
        ZimbraLog.clearContext();   // the address of the client in the log line, as at Zimbra's own doors
        ZimbraServlet.addRemoteIpToLoggingContext(req);
        ZimbraServlet.addUAToLoggingContext(req);
        try {
            session = login(req, a, given);
        } catch (ServiceException e) {
            ZimbraLog.account.debug("folder address", e);
        } finally {
            ZimbraLog.clearContext();
        }
        if (session == null) {
            resp.setHeader("WWW-Authenticate", AuthUtil.getRealmHeader(req, null));
            resp.sendError(HttpServletResponse.SC_UNAUTHORIZED, "must authenticate");   // Zimbra's words
            return;
        }
        try {
            chain.doFilter(new WithSession(req, session.getEncoded()), new WithoutCookies(resp));
        } catch (AuthTokenException e) {
            throw new ServletException(e);
        } finally {
            end(session);
        }
    }

    /** @return the account, when this door is for it; otherwise null, and Zimbra decides as ever */
    private static Account withSecondStep(HttpServletRequest req, String name) {
        try {
            if (AuthUtil.isAdminRequest(req) || !basicWanted(req.getQueryString()) || signedIn(req)) {
                return null;
            }
            Account a = account(req, name);
            if (a == null || !new SecondStep(a, name).needed()) {
                return null;
            }
            Domain d = Provisioning.getInstance().getDomain(a);
            // where the login method leaves out the second step, the password alone would be enough here
            return d != null && Health.skipsHook(d, ZAttrProvisioning.A_zimbraAuthMech) ? null : a;
        } catch (ServiceException e) {
            ZimbraLog.account.debug("folder address", e);
            return null;   // SecondStep refuses it there
        }
    }

    /** "auth" in the address can name the ways to sign in; without basic authentication among them Zimbra ignores the header */
    private static boolean basicWanted(String query) {
        for (String p : query == null ? new String[0] : query.split("&")) {
            if (p.startsWith("auth=")) {
                return p.contains("ba") || p.contains("sc");   // as Zimbra looks for them; "nsc" is one of them
            }
        }
        return true;
    }

    /** @return name and password, or null when the request brings none */
    private static String[] given(HttpServletRequest req) {
        String h = req.getHeader("Authorization");
        if (h == null || h.length() > MAX_HEADER || !h.regionMatches(true, 0, BASIC, 0, BASIC.length())) {
            return null;
        }
        try {
            String s = new String(Base64.getDecoder().decode(h.substring(BASIC.length()).trim()), StandardCharsets.UTF_8);
            int colon = s.indexOf(':');
            return colon <= 0 ? null : new String[] {s.substring(0, colon), s.substring(colon + 1)};
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /** A session of the web client counts first, as in Zimbra. */
    private static boolean signedIn(HttpServletRequest req) {
        try {
            AuthToken t = AuthProvider.getAuthToken(req, false);
            return t != null && !t.isExpired() && t.isRegistered();
        } catch (AuthTokenException e) {
            return false;
        }
    }

    /** The same account Zimbra would take: a short name is completed with the domain of the address. */
    private static Account account(HttpServletRequest req, String name) throws ServiceException {
        Provisioning prov = Provisioning.getInstance();
        String full = name;
        if (name.indexOf('@') < 0) {
            String host = HttpUtil.getVirtualHost(req);
            Domain d = host == null ? null : prov.get(Key.DomainBy.virtualHostname, host.toLowerCase(Locale.ROOT));
            full = d == null ? name : name + "@" + d.getName();
        }
        return prov.get(Key.AccountBy.name, full);
    }

    private static AuthToken login(HttpServletRequest req, Account a, String[] given) throws ServiceException {
        Map<String, Object> m = new HashMap<>();
        m.put(AuthContext.AC_ORIGINATING_CLIENT_IP, ZimbraServlet.getOrigIp(req));
        m.put(AuthContext.AC_REMOTE_IP, ZimbraServlet.getClientIp(req));
        m.put(AuthContext.AC_ACCOUNT_NAME_PASSEDIN, given[0]);
        m.put(AuthContext.AC_USER_AGENT, req.getHeader("User-Agent"));
        Provisioning.getInstance().authAccount(a, given[1], AuthContext.Protocol.http_dav, m);
        return AuthProvider.getAuthToken(a);
    }

    private static void end(AuthToken session) {
        try {
            session.deRegister();
        } catch (AuthTokenException e) {
            ZimbraLog.account.warn("%s: session of a folder address not ended", JtZbr2faExtension.PRODUCT, e);
        }
    }

    /** The request as if a signed-in program had made it: a session instead of name and password. */
    private static final class WithSession extends HttpServletRequestWrapper {
        private final String token;

        WithSession(HttpServletRequest req, String token) {
            super(req);
            this.token = token;
        }

        private static boolean hidden(String name) {
            return "Authorization".equalsIgnoreCase(name) || "Cookie".equalsIgnoreCase(name);
        }

        @Override
        public Cookie[] getCookies() {
            return new Cookie[] {new Cookie(ZimbraCookie.COOKIE_ZM_AUTH_TOKEN, token)};
        }

        @Override
        public String getHeader(String name) {
            return hidden(name) ? null : super.getHeader(name);
        }

        @Override
        public Enumeration<String> getHeaders(String name) {
            return hidden(name) ? Collections.emptyEnumeration() : super.getHeaders(name);
        }

        @Override
        public Enumeration<String> getHeaderNames() {
            List<String> names = Collections.list(super.getHeaderNames());
            names.removeIf(WithSession::hidden);
            return Collections.enumeration(names);
        }

        /** Without "auth": it would ask for the way the program came in, and that part is done. */
        @Override
        public String getQueryString() {
            String q = super.getQueryString();
            return q == null ? null : Arrays.stream(q.split("&")).filter(p -> !p.startsWith("auth=")).collect(Collectors.joining("&"));
        }
    }

    /** An application code must never open the web client, so no cookie leaves here. */
    private static final class WithoutCookies extends HttpServletResponseWrapper {
        WithoutCookies(HttpServletResponse resp) {
            super(resp);
        }

        /** Zimbra answers every error of an upload with 401 when there is a cookie: the program would ask for the password again */
        private static int real(int status) {
            return status == SC_UNAUTHORIZED ? SC_NOT_FOUND : status;
        }

        @Override
        public void sendError(int status) throws IOException {
            super.sendError(real(status));
        }

        @Override
        public void sendError(int status, String text) throws IOException {
            super.sendError(real(status), text);
        }

        @Override
        public void addCookie(Cookie c) {
            ZimbraLog.account.debug("cookie left out");
        }

        @Override
        public void addHeader(String name, String value) {
            if (!"Set-Cookie".equalsIgnoreCase(name)) {
                super.addHeader(name, value);
            }
        }

        @Override
        public void setHeader(String name, String value) {
            if (!"Set-Cookie".equalsIgnoreCase(name)) {
                super.setHeader(name, value);
            }
        }
    }
}
