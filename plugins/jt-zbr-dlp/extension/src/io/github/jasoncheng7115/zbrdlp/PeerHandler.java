package io.github.jasoncheng7115.zbrdlp;

import com.zimbra.common.service.ServiceException;
import com.zimbra.cs.account.Provisioning;
import com.zimbra.cs.extension.ExtensionHttpHandler;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import org.json.JSONException;
import org.json.JSONObject;

/** Requests of the other mailbox servers of this Zimbra; only on the administration port. */
public final class PeerHandler extends ExtensionHttpHandler {

    private final Service service;
    private final Desk desk;
    private final Peers peers = new Peers();

    PeerHandler(Service service) {
        this.service = service;
        this.desk = new Desk(service);
    }

    @Override
    public String getPath() { return "/" + JtZbrDlpExtension.PRODUCT + "-peer"; }

    @Override
    public void doPost(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        try {
            if (req.getLocalPort() != Provisioning.getInstance().getLocalServer().getAdminPort()) { throw new Http.Reject(404, "not_found"); }
            JSONObject o = new JSONObject(new String(peers.accept(req), StandardCharsets.UTF_8)), in = o.getJSONObject("in");
            Service.Who w = new Service.Who(o.getString("id"), o.getString("name"), o.getBoolean("admin"));
            if (w.admin() && in.optString("action").equals("state")) {
                Http.send(resp, 200, AdminHandler.status(service));
                return;
            }
            desk.serve(w, in, resp);
        } catch (Http.Reject r) {
            Http.error(resp, r.status, r.code);
        } catch (ServiceException | JSONException e) {
            JtZbrDlpExtension.log("request of another server failed", e);
            Http.error(resp, 500, "internal");
        }
    }
}
