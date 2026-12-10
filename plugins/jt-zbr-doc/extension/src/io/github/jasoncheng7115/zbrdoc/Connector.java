package io.github.jasoncheng7115.zbrdoc;

import java.io.IOException;
import java.util.Map;

import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;

import org.json.JSONObject;

/**
 * The protocol-specific part of a doc server type. The core (tokens, permissions, Briefcase read/write, conflicts,
 * logging, settings, forwarding between mailbox servers) does not depend on the protocol; a new server type
 * (e.g. the ONLYOFFICE Docs API) is one more implementation registered in {@link Connectors}.
 */
interface Connector {

    /** Settings value of servers[].type, e.g. "wopi". */
    String type();

    /** Formats the server supports (from the server itself), never null. */
    Formats formats(Settings.Server s);

    /** What the host page posts to the editor. */
    Launch launch(Settings.Server s, LaunchRequest r) throws Exception;

    /** Console status of a configured server (may use a cache). */
    JSONObject status(Settings.Server s) throws Exception;

    /** Console "test connection" (no cache). */
    JSONObject test(Settings.Server s) throws Exception;

    /** First path segment of the doc server's callbacks below /service/extension/jt-zbr-doc, e.g. "/wopi/". */
    String callbackPrefix();

    /** A callback from the doc server (or forwarded from another mailbox server when forwarded is true). */
    void callback(HttpServletRequest req, HttpServletResponse resp, String method, String sub, boolean forwarded) throws IOException;

    interface Formats {
        boolean ok();

        boolean canView(String ext);

        boolean canEdit(String ext);

        java.util.Set<String> all();
    }

    final class LaunchRequest {
        final String fileId, ext, token, lang, publicBase;
        final boolean edit;
        final long tokenExpiry;
        /** the Zimbra page around the editor is dark (the editor follows it where the product allows) */
        boolean dark;

        LaunchRequest(String fileId, String ext, boolean edit, String token, long tokenExpiry, String lang, String publicBase) {
            this.fileId = fileId;
            this.ext = ext;
            this.edit = edit;
            this.token = token;
            this.tokenExpiry = tokenExpiry;
            this.lang = lang;
            this.publicBase = publicBase;
        }
    }

    final class Launch {
        /** Form action (the editor URL). */
        final String action;
        /** Hidden form fields (contain the access token: only in the host page body, never in a URL). */
        final Map<String, String> fields;
        /** scheme://host[:port] of the editor, for the host page's CSP. */
        final String origin;

        Launch(String action, Map<String, String> fields, String origin) {
            this.action = action;
            this.fields = fields;
            this.origin = origin;
        }
    }
}
