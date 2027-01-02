package io.github.jasoncheng7115.zbrwho;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import com.zimbra.common.account.Key;
import com.zimbra.common.service.ServiceException;
import com.zimbra.common.util.ZimbraLog;
import com.zimbra.cs.account.Account;
import com.zimbra.cs.account.AuthToken;
import com.zimbra.cs.account.Provisioning;
import com.zimbra.cs.extension.ExtensionHttpHandler;

/** POST :7071/service/extension/jt-zbr-who-admin, only for global administrators. */
public final class AdminHandler extends ExtensionHttpHandler {
    private final Service service;

    AdminHandler(Service service) { this.service = service; }

    @Override
    public String getPath() { return "/" + JtZbrWhoExtension.PRODUCT + "-admin"; }

    @Override
    public void doPost(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        try {
            Provisioning prov = Provisioning.getInstance();
            if (req.getLocalPort() != prov.getLocalServer().getAdminPort()) { throw new Http.Reject(404, "not_found"); }
            AuthToken at = Http.adminSession(req);
            Account admin = at.isExpired() || !at.isAdmin() || at.isDelegatedAuth() ? null : prov.getAccountById(at.getAccountId());
            if (admin == null || !admin.isIsAdminAccount()) { throw new Http.Reject(403, "global_admin_only"); }
            JSONObject in = Http.readJson(req, 65536);
            int days = Math.max(1, in.optInt("days", 7));
            String server = in.optString("server", "");   // only the records of this one; "" for all
            switch (in.optString("action", "")) {
                case "state":
                    Http.send(resp, 200, service.state());
                    return;
                case "save":
                    service.change(object(in));
                    ZimbraLog.security.info("%s: settings changed, admin=%s", JtZbrWhoExtension.PRODUCT, admin.getName());
                    Http.send(resp, 200, service.state());
                    return;
                case "test":
                    Http.send(resp, 200, new JSONObject().put("problem", service.lookup.test(service.settings().with(object(in)))));
                    return;
                case "fetch":
                    service.fetchNow();
                    Http.send(resp, 200, service.state());
                    return;
                case "overview":
                    Http.send(resp, 200, service.overview(days, server));
                    return;
                case "account": {
                    String name = in.optString("name", "").trim().toLowerCase(Locale.ROOT);
                    if (name.isEmpty() || name.length() > 256) { throw new Http.Reject(400, "name"); }
                    // whoever reads somebody's history leaves a trace
                    ZimbraLog.security.info("%s: sign-in history shown, account=%s, admin=%s", JtZbrWhoExtension.PRODUCT, Text.clean(name, 256), admin.getName());
                    Set<String> names = new LinkedHashSet<>();
                    names.add(name);
                    Account a = name.indexOf('@') > 0 ? prov.get(Key.AccountBy.name, name) : null;
                    if (a != null) {   // as the user sees it: all addresses the account signs in with
                        names.add(a.getName().toLowerCase(Locale.ROOT));
                        for (String n : a.getMailAlias()) { names.add(n.toLowerCase(Locale.ROOT)); }
                    }
                    Http.send(resp, 200, service.account(names, days, service.settings().keepDays, "", 0, server, true).put("account", a == null ? name : a.getName()).put("exists", a != null));
                    return;
                }
                case "source": {
                    String ip = Address.clean(in.optString("ip", ""));
                    if (ip.isEmpty() && !in.optString("ip", "").isEmpty()) { throw new Http.Reject(400, "ip"); }
                    ZimbraLog.security.info("%s: accounts of an address shown, ip=%s, admin=%s", JtZbrWhoExtension.PRODUCT, ip, admin.getName());
                    Http.send(resp, 200, service.source(ip, days, server));
                    return;
                }
                case "sources": {
                    JSONArray a = in.optJSONArray("ips");
                    List<String> ips = new ArrayList<>();
                    for (int i = 0; a != null && i < Math.min(a.length(), Service.MAX_IPS); i++) {
                        String ip = Address.clean(a.optString(i, ""));
                        if (!ip.isEmpty()) { ips.add(ip); }
                    }
                    Http.send(resp, 200, service.sources(ips));
                    return;
                }
                default:
                    throw new Http.Reject(400, "action");
            }
        } catch (Http.Reject r) {
            Http.error(resp, r.status, r.code);
        } catch (Settings.Bad e) {
            Http.error(resp, 400, "field_" + e.getMessage());
        } catch (ServiceException | JSONException | IllegalStateException e) {
            ZimbraLog.extensions.warn("%s: admin request failed", JtZbrWhoExtension.PRODUCT, e);
            Http.error(resp, 500, "internal");
        }
    }

    private static JSONObject object(JSONObject in) throws Http.Reject {
        JSONObject o = in.optJSONObject("settings");
        if (o == null) { throw new Http.Reject(400, "settings"); }
        return o;
    }
}
