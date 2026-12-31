package io.github.jasoncheng7115.zbrdlp;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import javax.servlet.http.HttpServletResponse;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** What a person sees of the cases of this server and does with them; the same for the web client, the own page and other servers. */
final class Desk {

    static final int MAX_ROWS = 500;
    private final Service service;

    Desk(Service service) { this.service = service; }

    /** answers one request about cases that are on this server */
    void serve(Service.Who w, JSONObject in, HttpServletResponse resp) throws IOException, Http.Reject, JSONException {
        String action = in.optString("action", ""), id = in.optString("id", "");
        switch (action) {
            case "list":
                Http.send(resp, 200, list(w));
                return;
            case "count":
                Http.send(resp, 200, count(w));
                return;
            case "all":
                if (!w.admin()) { throw new Http.Reject(403, "not_yours"); }
                Http.send(resp, 200, all(in));
                return;
            case "view":
                Http.send(resp, 200, view(w, id));
                return;
            case "file":
                file(w, id, in.optInt("number", -1), resp);
                return;
            case "approve":
            case "reject":
            case "withdraw":
                Http.send(resp, 200, new JSONObject().put("case", brief(service.decide(id, w, action, in.optString("note", "")), w)));
                return;
            default:
                throw new Http.Reject(400, "action");
        }
    }

    JSONObject list(Service.Who w) throws JSONException {
        JSONArray mine = new JSONArray(), ask = new JSONArray(), done = new JSONArray();
        for (Cases.Case c : service.cases.list(x -> !x.state().equals("recorded") && !x.state().equals("watching") && Service.sender(x, w), MAX_ROWS)) { mine.put(brief(c, w)); }
        List<Cases.Case> l = service.cases.list(x -> !x.by().isEmpty() && Service.approver(x, w), MAX_ROWS);
        for (Cases.Case c : l) { (c.state().equals("open") ? ask : done).put(brief(c, w)); }
        return new JSONObject().put("mine", mine).put("ask", ask).put("done", done);
    }

    /** how many mails wait for this person, and after how many seconds it is worth asking again */
    JSONObject count(Service.Who w) throws JSONException {
        int n = service.cases.count(x -> x.state().equals("open") && !x.by().isEmpty() && Service.approver(x, w));
        return new JSONObject().put("count", n).put("next", n > 0 || service.holds() ? 180 : 1800);
    }

    JSONObject all(JSONObject in) throws JSONException {
        String which = in.optString("which", "live");
        long since = System.currentTimeMillis() - Math.max(1, Math.min(3650, in.optInt("days", 30))) * 86_400_000L;
        JSONArray a = new JSONArray();
        Service.Who w = new Service.Who("", "", true);
        for (Cases.Case c : service.cases.list(x -> which.equals("live") ? x.live() : x.time() >= since && (which.equals("all") || which.equals("recorded") == x.state().equals("recorded")), MAX_ROWS)) { a.put(brief(c, w)); }
        return new JSONObject().put("rows", a);
    }

    private static JSONObject brief(Cases.Case c, Service.Who w) throws JSONException {
        JSONObject j = c.json(), o = new JSONObject();
        for (String k : new String[] {"id", "server", "time", "until", "state", "subject", "fromName", "userName", "verified", "size", "itemCount", "toCount", "would", "observed", "hits"}) { if (j.has(k)) { o.put(k, j.get(k)); } }
        JSONArray t = j.optJSONArray("to");
        return o.put("to", t == null || t.length() == 0 ? "" : t.getString(0)).put("canDecide", c.state().equals("open") && Service.approver(c, w)).put("canWithdraw", c.state().equals("open") && Service.sender(c, w));
    }

    private Cases.Case mine(Service.Who w, String id) throws Http.Reject {
        Cases.Case c = service.cases.get(id);
        if (c == null || !Service.sender(c, w) && !Service.approver(c, w)) { throw new Http.Reject(404, "no_case"); }
        return c;
    }

    /** the sender knows the content; an approver sees it when the line of the settings says so; the administrator does not */
    private static boolean content(Cases.Case c, Service.Who w) { return Service.sender(c, w) || !w.admin() && c.json().optBoolean("may") && Service.approver(c, w); }

    private JSONObject view(Service.Who w, String id) throws Http.Reject, JSONException, IOException {
        Cases.Case c = mine(w, id);
        JSONObject j = c.json(), o = brief(c, w);
        for (String k : new String[] {"to", "items", "history", "allCount", "ai"}) { if (j.has(k)) { o.put(k, j.get(k)); } }
        JSONArray by = new JSONArray();
        for (String a : c.by()) { by.put(People.name(a)); }
        Path mail = content(c, w) ? service.cases.mail(c) : null;
        if (mail != null) {
            if (!Service.sender(c, w)) { com.zimbra.common.util.ZimbraLog.security.info("%s: content shown, case=%s, by=%s", JtZbrDlpExtension.PRODUCT, c.id(), w.name()); }
            o.put("text", Letter.read(mail, t -> { }).preview);
        }
        return new JSONObject().put("case", o.put("by", by).put("content", mail != null));
    }

    private void file(Service.Who w, String id, int number, HttpServletResponse resp) throws Http.Reject, IOException {
        Cases.Case c = mine(w, id);
        Path mail = content(c, w) ? service.cases.mail(c) : null;
        if (mail == null || number < 0) { throw new Http.Reject(404, "no_content"); }
        Path t = Run.file(".part");
        try {
            boolean ok;
            try (java.io.OutputStream out = java.nio.file.Files.newOutputStream(t)) { ok = Letter.copy(mail, number, out); }
            if (!ok) { throw new Http.Reject(404, "no_content"); }
            com.zimbra.common.util.ZimbraLog.security.info("%s: attachment opened, case=%s, number=%d, by=%s", JtZbrDlpExtension.PRODUCT, c.id(), number, w.name());
            resp.setStatus(200);
            resp.setContentType("application/octet-stream");
            resp.setHeader("Content-Disposition", "attachment");
            resp.setHeader("Cache-Control", "no-store");
            resp.setHeader("X-Content-Type-Options", "nosniff");
            resp.setHeader("Content-Security-Policy", "default-src 'none'; sandbox");
            resp.setContentLengthLong(java.nio.file.Files.size(t));
            java.nio.file.Files.copy(t, resp.getOutputStream());
        } finally {
            java.nio.file.Files.deleteIfExists(t);
        }
    }
}
