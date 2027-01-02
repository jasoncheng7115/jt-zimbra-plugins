package io.github.jasoncheng7115.zbrdlp;

import com.zimbra.common.service.ServiceException;
import com.zimbra.cs.account.Account;
import com.zimbra.cs.account.AuthToken;
import com.zimbra.cs.account.Server;
import com.zimbra.cs.extension.ExtensionHttpHandler;
import java.io.IOException;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import org.json.JSONException;
import org.json.JSONObject;

/** GET: the own page, for people without the web client. POST: the cases of the person who is signed in. */
public final class UserHandler extends ExtensionHttpHandler {

    private final Desk desk;

    private final Service service;

    UserHandler(Service service) {
        this.service = service;
        this.desk = new Desk(service);
    }

    @Override
    public String getPath() { return "/" + JtZbrDlpExtension.PRODUCT; }

    @Override
    public void doGet(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        if (!req.getRequestURI().matches("/service/extension/jt-zbr-dlp/?")) {
            resp.sendError(HttpServletResponse.SC_NOT_FOUND);
            return;
        }
        Account a = null;
        try {
            AuthToken at = Http.session(req, false);
            a = at.isDelegatedAuth() ? null : at.getAccount();
Page.show(req, resp, a, a == null ? "" : token(req, at));
        } catch (Http.Reject e) {
            show(req, resp);
        } catch (ServiceException | JSONException e) {
            JtZbrDlpExtension.log("page", e);
            resp.sendError(HttpServletResponse.SC_INTERNAL_SERVER_ERROR);
        }
    }

    /** the CSRF token that belongs to this session; empty when Zimbra has not prepared the request for one */
    private static String token(HttpServletRequest req, AuthToken at) throws ServiceException {
        Object salt = req.getAttribute(com.zimbra.cs.servlet.CsrfFilter.CSRF_SALT);
        return salt instanceof Integer ? com.zimbra.cs.servlet.util.CsrfUtil.generateCsrfToken(at.getAccountId(), at.getExpires(), (Integer) salt, at) : "";
    }

    private static void show(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        try {
            Page.show(req, resp, null, "");
        } catch (ServiceException | JSONException e) {
            JtZbrDlpExtension.log("page", e);
            resp.sendError(HttpServletResponse.SC_INTERNAL_SERVER_ERROR);
        }
    }

    @Override
    public void doPost(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        try {
            if (!req.getRequestURI().matches("/service/extension/jt-zbr-dlp/?")) { throw new Http.Reject(404, "not_found"); }
            AuthToken at = Http.userSession(req);
            if (at.isDelegatedAuth()) { throw new Http.Reject(403, "delegated"); }   // nobody approves in another person's name
            Account a = at.getAccount();
            Service.Who w = new Service.Who(a.getId(), a.getName(), false);
            JSONObject in = Http.readJson(req, 65536);
            if (in.optString("action").equals("list")) {
                Http.send(resp, 200, Peers.gather(desk.list(w), w, in));
                return;
            }
            if (in.optString("action").equals("all")) {
                if (!service.auditor(w)) { throw new Http.Reject(403, "not_yours"); }
                Http.send(resp, 200, Peers.gather(desk.all(w, in), w, in));
                return;
            }
            if (in.optString("action").equals("count")) {
                Http.send(resp, 200, Peers.gather(desk.count(w), w, in));
                return;
            }
            Server s = Peers.other(in.optString("server", ""));
            if (s != null) { Peers.relay(s, w, in, resp); } else { desk.serve(w, in, resp); }
        } catch (Http.Reject r) {
            Http.error(resp, r.status, r.code);
        } catch (ServiceException | JSONException e) {
            JtZbrDlpExtension.log("request failed", e);
            Http.error(resp, 500, "internal");
        }
    }
}
