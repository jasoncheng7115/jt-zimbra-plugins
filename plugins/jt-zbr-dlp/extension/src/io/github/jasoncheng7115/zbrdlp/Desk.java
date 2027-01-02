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
    private static final int RAW = -2;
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
                if (!w.admin() && !service.auditor(w)) { throw new Http.Reject(403, "not_yours"); }
                Http.send(resp, 200, all(w, in));
                return;
            case "view":
                Http.send(resp, 200, view(w, id));
                return;
            case "file":
                file(w, id, Math.max(-1, in.optInt("number", -1)), resp);
                return;
            case "raw":
                file(w, id, RAW, resp);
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
        return new JSONObject().put("mine", mine).put("ask", ask).put("done", done).put("auditor", service.auditor(w));
    }

    /** how many mails wait for this person, and after how many seconds it is worth asking again */
    JSONObject count(Service.Who w) throws JSONException {
        int n = service.cases.count(x -> x.state().equals("open") && !x.by().isEmpty() && Service.approver(x, w));
        return new JSONObject().put("count", n).put("next", n > 0 || service.holds() ? 180 : 1800);
    }

    /**
     * Records of everybody, the newest first. which: live, done, recorded or all; days back; q: text in subject, people, rules and file names; before: only older
     * ones, in ms. "more" has the time of the last one given when there are others.
     */
    JSONObject all(Service.Who w, JSONObject in) throws JSONException {
        String which = in.optString("which", "live");
        long since = System.currentTimeMillis() - Math.max(1, Math.min(3650, in.optInt("days", 30))) * 86_400_000L;
        long before = in.optLong("before", 0);
        String q = Letter.clean(in.optString("q", ""), 200).trim().toLowerCase(java.util.Locale.ROOT);
        Service.Who who = w.admin() ? new Service.Who("", "", true) : w;
        List<Cases.Case> l = service.cases.list(x -> (before <= 0 || x.time() < before) && (which.equals("live") ? x.live()
            : x.time() >= since && (which.equals("all") || !x.live() && which.equals("recorded") == x.state().equals("recorded"))) && (q.isEmpty() || found(x, q)), MAX_ROWS + 1);
        JSONArray a = new JSONArray(), more = new JSONArray();
        for (Cases.Case c : l.subList(0, Math.min(MAX_ROWS, l.size()))) { a.put(brief(c, who)); }
        if (l.size() > MAX_ROWS) { more.put(l.get(MAX_ROWS - 1).time()); }
        return new JSONObject().put("rows", a).put("more", more);
    }

    private static boolean found(Cases.Case c, String q) {
        JSONObject j = c.json();
        for (String k : new String[] {"id", "subject", "userName", "fromName"}) { if (has(j.optString(k), q)) { return true; } }
        JSONArray to = j.optJSONArray("to"), items = j.optJSONArray("items"), hits = j.optJSONArray("hits");
        for (int i = 0; to != null && i < to.length(); i++) { if (has(to.optString(i), q)) { return true; } }
        for (int i = 0; items != null && i < items.length(); i++) { if (has(items.optJSONObject(i).optString("name"), q)) { return true; } }
        for (int i = 0; hits != null && i < hits.length(); i++) { if (has(hits.optJSONObject(i).optString("name"), q)) { return true; } }
        return false;
    }

    private static boolean has(String s, String q) { return s.toLowerCase(java.util.Locale.ROOT).contains(q); }

    private static JSONObject brief(Cases.Case c, Service.Who w) throws JSONException {
        JSONObject j = c.json(), o = new JSONObject();
        for (String k : new String[] {"id", "server", "time", "until", "state", "subject", "fromName", "userName", "verified", "size", "itemCount", "toCount", "would", "observed", "hits"}) { if (j.has(k)) { o.put(k, j.get(k)); } }
        JSONArray t = j.optJSONArray("to");
        return o.put("to", t == null || t.length() == 0 ? "" : t.getString(0)).put("canDecide", c.state().equals("open") && Service.approver(c, w)).put("canWithdraw", c.state().equals("open") && Service.sender(c, w));
    }

    private Cases.Case mine(Service.Who w, String id) throws Http.Reject {
        Cases.Case c = service.cases.get(id);
        if (c == null || !Service.sender(c, w) && !Service.approver(c, w) && !w.admin() && !service.auditor(w)) { throw new Http.Reject(404, "no_case"); }
        return c;
    }

    /**
     * As what somebody sees the content, or an empty text. The sender knows it; an approver sees it when the line of the settings says so, as long as the mail
     * waits; an auditor sees all that is there; the administrator when the setting allows it.
     */
    private String role(Cases.Case c, Service.Who w, boolean auditor) {
        if (w.admin()) { return service.shared.get().adminContent ? "admin" : ""; }
        if (auditor) { return "auditor"; }
        return Service.sender(c, w) ? "sender" : c.json().optBoolean("may") && Service.approver(c, w) ? "approver" : "";
    }

    private Path mail(Cases.Case c, String role) {
        return role.isEmpty() ? null : role.equals("admin") || role.equals("auditor") ? service.cases.kept(c) : service.cases.mail(c);
    }

    private JSONObject view(Service.Who w, String id) throws Http.Reject, JSONException, IOException {
        Cases.Case c = mine(w, id);
        JSONObject j = c.json(), o = brief(c, w);
        boolean auditor = service.auditor(w);
        for (String k : new String[] {"to", "items", "history", "allCount", "ai"}) { if (j.has(k)) { o.put(k, j.get(k)); } }
        JSONArray by = new JSONArray();
        for (String a : c.by()) { by.put(People.name(a)); }
        String role = role(c, w, auditor);
        Path mail = mail(c, role);
        if (mail != null) {
            note(c, w, role, "content shown");
            o.put("text", Letter.read(mail, t -> { }).preview);
        }
        if (w.admin() || auditor) {
            JSONArray why = new JSONArray(), views = new JSONArray(), v = service.cases.get(c.id()) == null ? null : service.cases.get(c.id()).json().optJSONArray("views");
            if (role.isEmpty()) { why.put("adminOff"); }
            if (service.cases.kept(c) == null) { why.put("noCopy"); }
            for (int i = 0; v != null && i < v.length(); i++) {
                JSONObject x = new JSONObject();
                for (String k : new String[] {"who", "role", "first", "last", "n", "files"}) { x.put(k, v.getJSONObject(i).opt(k)); }
                views.put(x);
            }
            o.put("whyNot", why).put("views", views).put("raw", mail != null);
            if (j.has("sha256")) {
                o.put("sha256", j.getString("sha256"));
                if (mail != null) { o.put("same", sha(mail).equals(j.getString("sha256"))); }
            }
        }
        return new JSONObject().put("case", o.put("by", by).put("content", mail != null));
    }

    /** everybody but the sender is noted in the record and in the log */
    private void note(Cases.Case c, Service.Who w, String role, String what) throws IOException {
        if (role.equals("sender")) { return; }
        service.seen(c.id(), w, role, !what.equals("content shown"));
        com.zimbra.common.util.ZimbraLog.security.info("%s: %s, case=%s, by=%s, as=%s", JtZbrDlpExtension.PRODUCT, what, c.id(), w.name(), role);
    }

    private static String sha(Path p) throws IOException {
        try (java.io.InputStream in = new java.security.DigestInputStream(java.nio.file.Files.newInputStream(p), java.security.MessageDigest.getInstance("SHA-256"))) {
            in.transferTo(java.io.OutputStream.nullOutputStream());
            return java.util.HexFormat.of().formatHex(((java.security.DigestInputStream) in).getMessageDigest().digest());
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IOException(e);
        }
    }

    /** @param number of the attachment, or RAW for the whole mail as it arrived */
    private void file(Service.Who w, String id, int number, HttpServletResponse resp) throws Http.Reject, IOException {
        Cases.Case c = mine(w, id);
        String role = role(c, w, service.auditor(w));
        Path mail = mail(c, role);
        boolean all = role.equals("admin") || role.equals("auditor");
        if (mail == null || number < 0 && !(number == RAW && all)) { throw new Http.Reject(404, "no_content"); }
        Path t = Run.file(".part");
        try {
            boolean ok;
            try (java.io.OutputStream out = java.nio.file.Files.newOutputStream(t)) {
                if (number == RAW) { java.nio.file.Files.copy(mail, out); }
                ok = number == RAW || Letter.copy(mail, number, out);
            }
            if (!ok) { throw new Http.Reject(404, "no_content"); }
            note(c, w, role, number == RAW ? "whole mail saved" : "attachment " + number + " opened");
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
