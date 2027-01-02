package io.github.jasoncheng7115.zbrwho;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import com.zimbra.common.service.ServiceException;
import com.zimbra.common.util.RemoteIP;
import com.zimbra.common.util.ZimbraLog;
import com.zimbra.cs.account.Account;
import com.zimbra.cs.account.AuthToken;
import com.zimbra.cs.extension.ExtensionHttpHandler;
import com.zimbra.cs.servlet.ZimbraServlet;

/** POST /service/extension/jt-zbr-who {"action": "mine", "days"} or {"action": "sources", "ips"}: only the account of the session. */
public final class UserHandler extends ExtensionHttpHandler {
    private final Service service;
    private final Elsewhere elsewhere = new Elsewhere();

    UserHandler(Service service) { this.service = service; }

    @Override
    public String getPath() { return "/" + JtZbrWhoExtension.PRODUCT; }

    private static final Pattern MAP = Pattern.compile("/service/extension/jt-zbr-who/map/(world|[A-Z]{2})\\.json");

    /** outlines of the map: public data, the same for everybody */
    @Override
    public void doGet(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        Matcher m = MAP.matcher(req.getRequestURI());
        try (InputStream in = m.matches() ? UserHandler.class.getResourceAsStream("map/" + m.group(1) + ".json") : null) {
            if (in == null) {
                resp.sendError(HttpServletResponse.SC_NOT_FOUND);
                return;
            }
            resp.setContentType("application/json");
            resp.setHeader("X-Content-Type-Options", "nosniff");
            resp.setHeader("Cache-Control", "public, max-age=2592000");   // the page adds its version to the address
            in.transferTo(resp.getOutputStream());
        }
    }

    @Override
    public void doPost(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        try {
            if (!req.getRequestURI().equals("/service/extension" + getPath())) { throw new Http.Reject(404, "not_found"); }
            AuthToken session = Http.userSession(req);
            if (session.isDelegatedAuth()) { throw new Http.Reject(403, "delegated"); }   // an administrator has a page that leaves a trace
            Account a = session.getAccount();
            JSONObject in = Http.readJson(req, 65536);
            Set<String> names = new LinkedHashSet<>();
            names.add(a.getName().toLowerCase(Locale.ROOT));
            for (String n : a.getMailAlias()) { names.add(n.toLowerCase(Locale.ROOT)); }
            String here = Address.client(new RemoteIP(req, ZimbraServlet.getTrustedIPs()).getRequestIP(), ip -> ZimbraServlet.getTrustedIPs().isIpTrusted(ip));
            int max = service.settings().userDays;
            java.util.Date made = a.getGeneralizedTimeAttr(com.zimbra.cs.account.Provisioning.A_zimbraCreateTimestamp, null);
            long created = made == null ? 0 : made.getTime();   // what an earlier account of this name did is not for this one
            switch (in.optString("action", "")) {
                case "mine":
                    JSONObject out = service.account(names, Math.max(1, in.optInt("days", 7)), max, here, created, "", false);
                    if (out.has("parts")) { elsewhere.keep(a.getId(), out.optJSONArray("waiting")); }
                    Http.send(resp, 200, out);
                    return;
                case "sources":
                    Http.send(resp, 200, service.reading(() -> service.sources(own(in, names, max, created, elsewhere.of(a.getId())))));
                    return;
                default:
                    throw new Http.Reject(400, "action");
            }
        } catch (Http.Reject r) {
            Http.error(resp, r.status, r.code);
        } catch (ServiceException | JSONException | IllegalStateException e) {
            ZimbraLog.extensions.warn("%s: request failed", JtZbrWhoExtension.PRODUCT, e);
            Http.error(resp, 500, "internal");
        }
    }

    /** names and places only of addresses that are in the user's own records: this is no lookup service */
    private List<String> own(JSONObject in, Set<String> names, int days, long created, Set<String> also) throws IOException, JSONException {
        JSONArray a = in.optJSONArray("ips");
        List<String> ask = new ArrayList<>();
        if (a == null) { return ask; }
        long now = System.currentTimeMillis();
        Set<String> mine = new LinkedHashSet<>(also);
        for (String n : names) { for (Store.Key k : service.store.of(n, Math.max(created, now - days * 86_400_000L), now).keySet()) { mine.add(k.ip()); } }
        for (int i = 0; i < Math.min(a.length(), Service.MAX_IPS); i++) { if (mine.contains(a.optString(i, ""))) { ask.add(a.optString(i, "")); } }
        return ask;
    }

    /**
     * Addresses without a name yet that were just shown to an account and can be from the records of another server: the page asks for
     * them again a moment later. Without this every such question would go to all servers.
     */
    static final class Elsewhere {
        private static final int ACCOUNTS = 200;
        private static final long KEEP = 600_000;

        private record Shown(Set<String> ips, long time) { }

        private final java.util.LinkedHashMap<String, Shown> all = new java.util.LinkedHashMap<>();

        synchronized void keep(String account, JSONArray waiting) {
            long now = System.currentTimeMillis();
            all.values().removeIf(s -> now - s.time() > KEEP);
            if (waiting == null || waiting.length() == 0) { return; }   // another window can still be asking for the ones before
            Shown before = all.remove(account);
            Set<String> ips = new java.util.HashSet<>();
            for (int i = 0; i < Math.min(waiting.length(), Service.MAX_IPS); i++) { ips.add(waiting.optString(i, "")); }
            if (before != null && ips.size() + before.ips().size() <= Service.MAX_IPS) { ips.addAll(before.ips()); }
            if (all.size() >= ACCOUNTS) { all.remove(all.keySet().iterator().next()); }
            all.put(account, new Shown(ips, now));
        }

        synchronized Set<String> of(String account) {
            Shown s = all.get(account);
            return s == null || System.currentTimeMillis() - s.time() > KEEP ? Set.of() : s.ips();
        }
    }
}
