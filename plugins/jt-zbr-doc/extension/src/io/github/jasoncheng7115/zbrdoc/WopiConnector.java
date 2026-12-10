package io.github.jasoncheng7115.zbrdoc;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;

import org.json.JSONObject;

/**
 * WOPI: OxOOL, Collabora Online (LibreOffice Online family) and Nextcloud Office Document Server (kind "ncods":
 * Euro-Office DocumentServer, an ONLYOFFICE fork, with WOPI turned on).
 */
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
        // NCODS 9.3.8 keys a document by the last WOPISrc segment and its print endpoint accepts any key that STARTS
        // with the caller's key (d.O.5 would match d.O.50, d.O.512 ...): a fixed terminator makes the keys prefix-free
        // (".z" never occurs in a file id). Wopi.handle strips it again; tokens and locks keep the plain file id.
        String wopiSrc = r.publicBase + "/service/extension/" + JtZbrDocExtension.NAME + CALLBACK + r.fileId
            + ("ncods".equals(s.kind) ? Wopi.TERMINATOR : "");
        String sep = urlsrc.endsWith("?") || urlsrc.endsWith("&") ? "" : (urlsrc.indexOf('?') >= 0 ? "&" : "?");
        String action = urlsrc + sep + "WOPISrc=" + URLEncoder.encode(wopiSrc, StandardCharsets.UTF_8) + "&lang="
            + URLEncoder.encode(r.lang, StandardCharsets.UTF_8);
        if ("collabora".equals(s.kind)) {
            // Collabora Online takes its light or dark look from the browser (prefers-color-scheme) unless the editor
            // URL says otherwise: follow the Zimbra page instead (OxOOL starts light and has no such parameter)
            action += "&darkTheme=" + (r.dark ? "true" : "false");
        } else if ("ncods".equals(s.kind)) {
            // Euro-Office's WOPI editor page: thm=1 light, 2 dark (editor-wopi.ejs "uiTheme"); without it the editor
            // follows its own default, not the Zimbra page
            action += "&thm=" + (r.dark ? "2" : "1");
        }
        Map<String, String> f = new LinkedHashMap<>();
        f.put("access_token", r.token);
        f.put("access_token_ttl", String.valueOf(r.tokenExpiry));
        return new Launch(action, f, Discovery.origin(urlsrc));
    }

    @Override
    public JSONObject status(Settings.Server s) throws Exception {
        return label(Discovery.get(s).status(), s.kind);
    }

    /**
     * Product name for the console when the server reports none (Euro-Office / Nextcloud Office Document Server has
     * only productVersion in /hosting/capabilities): taken from the discovery's code family. Display only.
     */
    static JSONObject label(JSONObject o, String kind) throws org.json.JSONException {
        if (o.optString("product", "").isEmpty() && "eo".equals(o.optString("family", ""))) {
            o.put("product", "ncods".equals(kind) ? "Nextcloud Office Document Server" : "Euro-Office / ONLYOFFICE");
        }
        return o;
    }

    @Override
    public JSONObject test(Settings.Server s) throws Exception {
        Discovery.Info i = Discovery.fetch(s.url);
        JSONObject o = label(i.status(), s.kind);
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
