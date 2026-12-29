package io.github.jasoncheng7115.zbrdlp;

import com.zimbra.common.account.ZAttrProvisioning;
import com.zimbra.common.service.ServiceException;
import com.zimbra.cs.account.Account;
import java.io.IOException;
import java.io.InputStream;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import org.json.JSONException;
import org.json.JSONObject;

/** The own page: one document with everything in it. Nothing is loaded from elsewhere; what is variable is data for the script. */
final class Page {

    private static final Map<String, Properties> TEXTS = load();
    private static final String CSS = file("page.css"), JS = file("page.js");

    private Page() { }

    private static Map<String, Properties> load() {
        Map<String, Properties> m = new HashMap<>();
        for (String l : new String[] {"en", "zh_TW", "ja"}) {
            Properties p = new Properties();
            try {
                p.load(new StringReader(file("texts_" + l + ".properties")));
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
            m.put(l, p);
        }
        return Collections.unmodifiableMap(m);
    }

    private static String file(String name) {
        try (InputStream in = Page.class.getResourceAsStream(name)) {
            if (in == null) { throw new IllegalStateException(name + " is missing"); }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException(name, e);
        }
    }

    static Properties texts(String lang) { return TEXTS.get(lang == null ? "en" : lang); }

    /** one of ours for a locale like zh_TW, ja, en_US; null when there is none */
    static String language(String locale) {
        String l = locale == null ? "" : locale.toLowerCase(Locale.ROOT);
        return l.startsWith("zh") ? "zh_TW" : l.startsWith("ja") ? "ja" : l.startsWith("en") ? "en" : null;
    }

    static void show(HttpServletRequest req, HttpServletResponse resp, Account a, String csrf) throws IOException, ServiceException, JSONException {
        String lang = a == null ? null : language(a.getAttr(ZAttrProvisioning.A_zimbraPrefLocale, null));
        for (Enumeration<Locale> e = req.getLocales(); lang == null && e.hasMoreElements();) { lang = language(e.nextElement().toString()); }
        lang = lang == null ? "en" : lang;
        JSONObject t = new JSONObject();
        Properties p = texts(lang);
        for (String k : p.stringPropertyNames()) { t.put(k, p.getProperty(k)); }
        JSONObject data = new JSONObject().put("t", t).put("lang", lang.replace('_', '-')).put("name", a == null ? "" : a.getName()).put("csrf", csrf);
        String nonce = Cases.newId() + Cases.newId();
        resp.setContentType("text/html; charset=utf-8");
        resp.setHeader("Cache-Control", "no-store");
        resp.setHeader("X-Content-Type-Options", "nosniff");
        resp.setHeader("X-Frame-Options", "DENY");
        resp.setHeader("Referrer-Policy", "no-referrer");
        resp.setHeader("Content-Security-Policy", "default-src 'none'; base-uri 'none'; form-action 'none'; connect-src 'self'; frame-ancestors 'none'; img-src 'self'; style-src 'nonce-" + nonce + "'; script-src 'nonce-" + nonce + "'");
        String json = data.toString().replace("<", "\\u003c").replace("\u2028", "\\u2028").replace("\u2029", "\\u2029");
        String html = "<!DOCTYPE html><html lang=\"" + lang.replace('_', '-') + "\"><head><meta charset=\"utf-8\"><meta name=\"viewport\" content=\"width=device-width,initial-scale=1\"><meta name=\"robots\" content=\"noindex\"><title>-</title><style nonce=\""
            + nonce + "\">" + CSS + "</style></head><body><div id=\"app\"></div><noscript>JavaScript</noscript><script nonce=\"" + nonce + "\">(function(){\nvar D=" + json + ";\n" + JS + "\n})();</script></body></html>";
        resp.getOutputStream().write(html.getBytes(StandardCharsets.UTF_8));
    }
}
