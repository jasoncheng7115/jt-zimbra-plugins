package io.github.jasoncheng7115.zbrwho;

import java.io.IOException;
import java.util.LinkedHashSet;
import java.util.Set;

import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import com.zimbra.common.service.ServiceException;
import com.zimbra.common.util.ZimbraLog;
import com.zimbra.cs.account.Account;
import com.zimbra.cs.account.AuthToken;
import com.zimbra.cs.account.Provisioning;
import com.zimbra.cs.extension.ExtensionHttpHandler;

/**
 * What another mailbox server of this Zimbra asks: POST :7071/service/extension/jt-zbr-who-peer. Only with a token of Zimbra's own system
 * account, which no person signs in with; a global administrator has a page that leaves a trace. Reads the records of this
 * server only and never asks a server itself.
 */
public final class PeerHandler extends ExtensionHttpHandler {
    static final String PATH = "/service/extension/" + JtZbrWhoExtension.PRODUCT + "-peer";
    private static final int MAX_NAMES = 5000;
    private final Service service;

    PeerHandler(Service service) { this.service = service; }

    @Override
    public String getPath() { return "/" + JtZbrWhoExtension.PRODUCT + "-peer"; }

    @Override
    public void doPost(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        try {
            Provisioning prov = Provisioning.getInstance();
            if (req.getLocalPort() != prov.getLocalServer().getAdminPort() || !req.getRequestURI().equals(PATH)) { throw new Http.Reject(404, "not_found"); }
            if (!Http.marked(req)) { throw new Http.Reject(403, "servers_only"); }
            AuthToken at = Http.session(req, true);
            Account system = ZimbraLink.system();
            if (!at.isAdmin() || at.isDelegatedAuth() || system == null || !system.getId().equals(at.getAccountId())) { throw new Http.Reject(403, "servers_only"); }
            byte[] question = Http.read(req, Wire.MAX_QUESTION);
            JSONObject in = Http.parse(question);
            if (in.optInt("v") != Wire.PROTOCOL) { throw new Http.Reject(400, "version"); }
            if (!in.optString("to").equals(prov.getLocalServer().getId())) { throw new Http.Reject(409, "other_server"); }
            long created = Math.max(0, in.optLong("created")), from = Math.max(0, in.optLong("from"));
            byte[] answer;
            switch (in.optString("action", "")) {
                case "account": {
                    JSONArray a = in.optJSONArray("names");
                    Set<String> names = new LinkedHashSet<>();
                    if (a == null || a.length() == 0 || a.length() > MAX_NAMES) { throw new Http.Reject(400, "names"); }
                    for (int i = 0; i < a.length(); i++) { names.add(a.optString(i, "")); }
                    answer = service.answerAccount(names, created, from, Wire.hash(question));
                    break;
                }
                case "overview":
                    answer = service.answerWhole(from, null, Wire.hash(question));
                    break;
                case "source":
                    answer = service.answerWhole(from, Address.clean(in.optString("ip", "")), Wire.hash(question));
                    break;
                case "state":
                    answer = service.answerState(Wire.hash(question));
                    break;
                default:
                    throw new Http.Reject(400, "action");
            }
            resp.setStatus(200);
            resp.setContentType("text/plain; charset=utf-8");
            resp.setHeader("Cache-Control", "no-store");
            resp.setHeader("X-Content-Type-Options", "nosniff");
            resp.setContentLength(answer.length);
            resp.getOutputStream().write(answer);
        } catch (Http.Reject r) {
            Http.error(resp, r.status, r.code);
        } catch (ServiceException | JSONException e) {
            ZimbraLog.extensions.warn("%s: request of another server failed", JtZbrWhoExtension.PRODUCT, e);
            Http.error(resp, 500, "internal");
        }
    }
}
