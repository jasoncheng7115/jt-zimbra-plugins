package io.github.jasoncheng7115.zbr2fa;

import java.io.IOException;
import java.io.InputStream;
import java.io.StringReader;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.util.Enumeration;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.TreeMap;

import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;

import org.json.JSONException;
import org.json.JSONObject;

import com.zimbra.common.account.Key;
import com.zimbra.common.account.ZAttrProvisioning;
import com.zimbra.common.service.ServiceException;
import com.zimbra.cs.account.Account;
import com.zimbra.cs.account.Domain;
import com.zimbra.cs.account.Provisioning;

/**
 * Our own pages: login and settings. Each is one document with its style, script and texts inside; everything variable is
 * data for the script, which writes it as text. Nothing is loaded from elsewhere except the logo of the domain.
 */
final class Pages {

    private static final String[] LANGUAGES = {"en", "zh_TW", "ja"};
    private static final Map<String, JSONObject> TEXTS = new TreeMap<>();
    private static final String CSS = file("page.css");
    private static final String COMMON = file("common.js");
    private static final String LOGIN = file("login.js");
    private static final String ACCOUNT = file("account.js");
    private static final String TOKEN = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789";

    static {
        for (String l : LANGUAGES) {
            try {
                Properties p = new Properties();
                p.load(new StringReader(file("pages_" + l + ".properties")));
                JSONObject o = new JSONObject();
                for (String k : p.stringPropertyNames()) {
                    o.put(k, p.getProperty(k));
                }
                TEXTS.put(l, o);
            } catch (IOException | JSONException e) {
                throw new IllegalStateException(e);
            }
        }
    }

    private Pages() {
    }

    private static String file(String name) {
        try (InputStream in = Pages.class.getResourceAsStream(name)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException(name, e);
        }
    }

    /** @return the language of ours for a locale like zh_TW, ja, en_US; null when there is none */
    private static String language(String locale) {
        String l = locale == null ? "" : locale.toLowerCase(Locale.ROOT);
        return l.startsWith("zh") ? "zh_TW" : l.startsWith("ja") ? "ja" : l.startsWith("en") ? "en" : null;
    }

    private static String language(HttpServletRequest req, String first) {
        String l = language(first);
        for (Enumeration<Locale> e = req.getLocales(); l == null && e.hasMoreElements();) {
            l = language(e.nextElement().toString());
        }
        return l == null ? "en" : l;
    }

    static void login(HttpServletRequest req, HttpServletResponse resp) throws IOException, ServiceException, JSONException {
        Domain d = domainOf(req);
        if (d == null) {
            d = Provisioning.getInstance().getDefaultDomain();
        }
        String logo = d == null ? "" : logo(d.getAttr(ZAttrProvisioning.A_zimbraSkinLogoLoginBanner, ""));
        JSONObject data = new JSONObject().put("org", organisation(d)).put("logo", logo)
                .put("forgot", d != null && "enabled".equals(d.getAttr(ZAttrProvisioning.A_zimbraFeatureResetPasswordStatus, "")));
        send(req, resp, language(req, req.getParameter("locale")), "login", LOGIN, data, origin(logo), "'none'");
    }

    /** @param csrf for the requests of the page; null: there is no session, the page says so */
    static void account(HttpServletRequest req, HttpServletResponse resp, Account a, String csrf)
            throws IOException, ServiceException, JSONException {
        JSONObject data = new JSONObject().put("csrf", csrf == null ? "" : csrf).put("name", a == null ? "" : a.getName())
                .put("org", a == null ? "" : organisation(Provisioning.getInstance().getDomain(a)));
        send(req, resp, language(req, a == null ? null : a.getAttr(ZAttrProvisioning.A_zimbraPrefLocale, null)), "account", ACCOUNT, data,
                "", "'self'");
    }

    /** @return the domain that has the host name in the browser, or null */
    static Domain domainOf(HttpServletRequest req) throws ServiceException {
        String host = req.getServerName();
        return host == null ? null : Provisioning.getInstance().get(Key.DomainBy.virtualHostname, host.toLowerCase(Locale.ROOT));
    }

    /**
     * The name on top of the pages: the organisation, if the administrator entered one in the field o of the domain (Zimbra
     * fills it with "(domain) domain"), otherwise the full name of the mail server.
     */
    static String organisation(Domain d) throws ServiceException {
        String o = d == null ? "" : d.getAttr("o", "").trim();
        return o.isEmpty() || o.equals(d.getName()) || o.equals(d.getName() + " domain") ? serverName(d) : o;
    }

    /** @return the full name users reach the mail server by: the public service name (domain or global), or the server's own */
    static String serverName(Domain d) throws ServiceException {
        String host = d == null ? null : d.getAttr(ZAttrProvisioning.A_zimbraPublicServiceHostname, null);
        if (host == null || host.trim().isEmpty()) {
            host = Provisioning.getInstance().getConfig().getAttr(ZAttrProvisioning.A_zimbraPublicServiceHostname, null);
        }
        if (host == null || host.trim().isEmpty()) {
            host = Provisioning.getInstance().getLocalServer().getAttr(ZAttrProvisioning.A_zimbraServiceHostname, "");
        }
        return host.trim();
    }

    private static String logo(String value) {
        return value.startsWith("/") && !value.startsWith("//") || !origin(value).isEmpty() ? value : "";
    }

    /** @return scheme and host of a web address, in the form a Content-Security-Policy takes, or nothing */
    private static String origin(String address) {
        try {
            URI u = new URI(address);
            String host = u.getHost();
            if (("https".equals(u.getScheme()) || "http".equals(u.getScheme())) && host != null && host.matches("[A-Za-z0-9.-]+")) {
                return u.getScheme() + "://" + host + (u.getPort() < 0 ? "" : ":" + u.getPort());
            }
        } catch (URISyntaxException e) {
            return "";
        }
        return "";
    }

    private static void send(HttpServletRequest req, HttpServletResponse resp, String lang, String page, String script,
            JSONObject data, String images, String frames) throws IOException, JSONException {
        String nonce = Store.random(TOKEN, 32);
        String asked = req.getParameter("theme");
        String theme = "light".equals(asked) ? " data-theme=\"light\"" : "dark".equals(asked) ? " data-theme=\"dark\"" : "";
        data.put("t", TEXTS.get(lang)).put("lang", lang).put("post", WebHandler.PATH);
        resp.setContentType("text/html; charset=utf-8");
        resp.setHeader("Cache-Control", "no-store");
        resp.setHeader("X-Content-Type-Options", "nosniff");
        resp.setHeader("X-Frame-Options", "'none'".equals(frames) ? "DENY" : "SAMEORIGIN");
        resp.setHeader("Referrer-Policy", "no-referrer");
        resp.setHeader("Content-Security-Policy", "default-src 'none'; base-uri 'none'; form-action 'none'; connect-src 'self'; "
                + "frame-ancestors " + frames + "; img-src 'self'" + (images.isEmpty() ? "" : " " + images)
                + "; style-src 'nonce-" + nonce + "'; script-src 'nonce-" + nonce + "'");
        String json = data.toString().replace("<", "\\u003c").replace("\u2028", "\\u2028").replace("\u2029", "\\u2029");
        String html = "<!DOCTYPE html><html lang=\"" + lang.replace('_', '-') + "\""
                + theme
                + "><head><meta charset=\"utf-8\"><meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">"
                + "<meta name=\"robots\" content=\"noindex\"><title>-</title><style nonce=\"" + nonce + "\">" + CSS
                + "</style></head><body class=\"" + page + "\"><div id=\"app\"></div><noscript>JavaScript</noscript><script nonce=\""
                + nonce + "\">(function(){\"use strict\";const D=" + json + ";\n" + COMMON + script + "})();</script></body></html>";
        resp.getOutputStream().write(html.getBytes(StandardCharsets.UTF_8));
    }
}
