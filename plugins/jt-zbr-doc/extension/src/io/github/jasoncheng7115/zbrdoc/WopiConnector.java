package io.github.jasoncheng7115.zbrdoc;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;

import org.json.JSONObject;

/** WOPI (OxOOL; later Collabora Online and other LibreOffice Online servers). */
final class WopiConnector implements Connector {

    static final String CALLBACK = "/wopi/files/";

    @Override
    public String type() {
        return "wopi";
    }

    @Override
    public Formats formats(Settings.Server s) {
        return of(Discovery.get(s));
    }

    /** Formats of a discovery result (a failed one: ok() false, nothing supported). */
    static Formats of(final Discovery.Info i) {
        return new Formats() {
            @Override
            public boolean ok() {
                return i.ok();
            }

            @Override
            public boolean canView(String ext) {
                return i.canView(ext);
            }

            @Override
            public boolean canEdit(String ext) {
                return i.canEdit(ext);
            }

            @Override
            public java.util.Set<String> all() {
                return i.union();
            }
        };
    }

    @Override
    public Launch launch(Settings.Server s, LaunchRequest r) throws Exception {
        Discovery.Info i = Discovery.get(s);
        String urlsrc = i.urlsrc(r.ext, r.edit);
        if (urlsrc == null) {
            throw new IllegalStateException("format");
        }
        if (!Discovery.origin(urlsrc).equals(Discovery.origin(s.url))) {
            throw new IllegalStateException("origin");   // checked at discovery already; never post a token elsewhere
        }
        String wopiSrc = r.publicBase + "/service/extension/" + JtZbrDocExtension.NAME + CALLBACK + r.fileId;
        String sep = urlsrc.endsWith("?") || urlsrc.endsWith("&") ? "" : (urlsrc.indexOf('?') >= 0 ? "&" : "?");
        String action = urlsrc + sep + "WOPISrc=" + URLEncoder.encode(wopiSrc, StandardCharsets.UTF_8) + "&lang="
            + URLEncoder.encode(r.lang, StandardCharsets.UTF_8);
        if ("collabora".equals(s.kind)) {
            // Collabora Online takes its light or dark look from the browser (prefers-color-scheme) unless the editor
            // URL says otherwise: follow the Zimbra page instead (OxOOL starts light and has no such parameter)
            action += "&darkTheme=" + (r.dark ? "true" : "false");
        }
        Map<String, String> f = new LinkedHashMap<>();
        f.put("access_token", r.token);
        f.put("access_token_ttl", String.valueOf(r.tokenExpiry));
        return new Launch(action, f, Discovery.origin(urlsrc));
    }

    @Override
    public JSONObject status(Settings.Server s) throws Exception {
        return Discovery.get(s).status();
    }

    @Override
    public JSONObject test(Settings.Server s) throws Exception {
        Discovery.Info i = Discovery.fetch(s.url);
        JSONObject o = i.status();
        o.put("error", i.error == null ? JSONObject.NULL : i.error);
        return o;
    }

    @Override
    public String callbackPrefix() {
        return CALLBACK;
    }

    @Override
    public void callback(HttpServletRequest req, HttpServletResponse resp, String method, String sub, boolean forwarded)
        throws IOException {
        Wopi.handle(req, resp, method, sub.substring(CALLBACK.length()), forwarded);
    }
}
