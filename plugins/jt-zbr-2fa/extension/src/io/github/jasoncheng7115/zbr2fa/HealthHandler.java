package io.github.jasoncheng7115.zbr2fa;

import java.io.IOException;
import java.net.InetAddress;

import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import com.zimbra.cs.extension.ExtensionHttpHandler;

/**
 * GET /service/extension/jt-zbr-2fa/health, for the watch script on the same machine. When this extension is not
 * loaded nobody answers here, and that is the point: Zimbra itself then says nothing and accepts passwords alone.
 */
public final class HealthHandler extends ExtensionHttpHandler {

    @Override
    public String getPath() {
        return "/" + JtZbr2faExtension.PRODUCT + "/health";
    }

    @Override
    public void doGet(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        String peer = req.getRemoteAddr();
        boolean local = peer != null && peer.matches("[0-9a-fA-F:.%\\[\\]]+")
                && (InetAddress.getByName(peer).isLoopbackAddress() || peer.equals(req.getLocalAddr()));
        if (!local || req.getHeader("X-Forwarded-For") != null) {
            Http.error(resp, 404, "not_found");
            return;
        }
        try {
            Http.send(resp, 200, new JSONObject().put("product", JtZbr2faExtension.PRODUCT)
                    .put("problems", new JSONArray(Health.problems())));
        } catch (JSONException e) {
            throw new IOException(e);
        }
    }
}
