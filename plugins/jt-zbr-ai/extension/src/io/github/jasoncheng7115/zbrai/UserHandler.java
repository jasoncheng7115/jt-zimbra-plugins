package io.github.jasoncheng7115.zbrai;

import java.io.IOException;
import java.util.Locale;

import javax.servlet.ServletException;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;

import org.json.JSONObject;

import com.zimbra.common.util.ZimbraLog;
import com.zimbra.cs.account.Account;
import com.zimbra.cs.account.AuthToken;
import com.zimbra.cs.account.Provisioning;
import com.zimbra.cs.extension.ExtensionHttpHandler;

/**
 * POST /service/extension/jt-zbr-ai   body: {"action": ..., ...}
 *
 *   info                                  → {"version", "features": {"verdict": bool, ...}, "remaining": n}
 *   submit {"feature", "msgId", "lang", "scope"} → {"job": id}     starts a background AI job (scope "thread": whole conversation)
 *   poll   {"job"}                        → {"state", "progress", "result" | "error", ...}
 *   cancel {"job"}                        → {"ok": true}
 *   draft {"msgId", "body", "all", "lang"} → {"draftId"}          saves a reply as a draft (never sent)
 *   history {"msgId"}                     → {"addresses": [...]}   earlier mail with the sender outside the conversation
 *                                                                   (own mailbox only, no AI server)
 *   submit {"feature": "search", "text", "tz", "lang"} → {"job": id}  AI search step 1: the sentence -> criteria
 *                                                                   (only the sentence, today and the time zone go to the AI)
 *   search {"criteria", "offset", "limit", "tz"} → {"query", "results": [...], ...}  AI search step 2: one page of
 *                                                                   results from the user's own mailbox (no AI server)
 *
 *   search {"ids": [...], "offset", "limit", "tz", "sort"} → one page of these mails (those whose amount matches)
 *   searchAmounts {"criteria", "sentence", "relax", "signature", "companyText", "signatureOnly", "cursor", "tz"}
 *                                         → {"matches": [{"id", "text"}], "unclear": [ids], "checked", "left", "more", "cursor", ...}
 *                                                                   the amounts of the mails found, against criteria.amount
 *
 * Who the user is comes only from the Zimbra session. Every action requires: valid session, not a
 * delegated (admin view-mail) session, CSRF token + marker header, active account, the jt_zbr_ai
 * zimlet enabled for the account, and the feature allowed for the account's COS.
 * Messages are read from the user's own mailbox only ({@link MailReader}).
 */
public class UserHandler extends ExtensionHttpHandler {

    @Override
    public void doGet(HttpServletRequest req, HttpServletResponse resp) throws IOException, ServletException {
        resp.setHeader("Allow", "POST");
        Http.sendError(resp, 405, "method");
    }

    @Override
    public void doPost(HttpServletRequest req, HttpServletResponse resp) throws IOException, ServletException {
        String user = "";
        try {
            AuthToken at = Http.authenticate(req, false);
            user = Http.name(at);
            Provisioning prov = Provisioning.getInstance();
            Account acct;
            try {
                acct = prov.getAccountById(at.getAccountId());
            } catch (Exception e) {
                acct = null;
            }
            if (acct == null || !Provisioning.ACCOUNT_STATUS_ACTIVE.equals(acct.getAccountStatus(prov))) {
                Anomalies.record("account_inactive", Anomalies.WARN, user, Anomalies.ip(req), "", 3);
                throw new Http.Reject(403, "account");
            }
            if (!Feature.zimletEnabled(acct)) {
                throw new Http.Reject(403, "not_enabled");
            }
            JSONObject body = Http.readJson(req, 131072);   // a reply draft can be 20000 characters
            String action = body.optString("action", "");
            switch (action) {
                case "info":
                    info(acct, resp);
                    return;
                case "submit":
                    submit(acct, body, resp);
                    return;
                case "poll": {
                    Jobs.Job j = Jobs.get(acct.getId(), body.optString("job", null));
                    if (j == null) {
                        throw new Http.Reject(404, "job");
                    }
                    Http.sendJson(resp, 200, j.view());
                    return;
                }
                case "draft":
                    draft(acct, body, resp);
                    return;
                case "history":
                    history(acct, body, resp);
                    return;
                case "search":
                    search(acct, at, body, resp);
                    return;
                case "searchAmounts":
                    searchAmounts(acct, at, body, resp);
                    return;
                case "cancel":
                    if (!Jobs.cancel(acct.getId(), body.optString("job", null))) {
                        throw new Http.Reject(404, "job");
                    }
                    Http.sendJson(resp, 200, new JSONObject().put("ok", true));
                    return;
                default:
                    throw new Http.Reject(400, "action");
            }
        } catch (Http.Reject r) {
            unusual(r.code, user, req);
            Http.sendError(resp, r.status, r.code);
        } catch (Exception e) {
            ZimbraLog.extensions.warn("%s: request failed: %s", JtZbrAiExtension.NAME, e.getClass().getSimpleName());
            Http.sendError(resp, 500, "internal");
        }
    }

    /**
     * Refusals that the web client does not cause (or only rarely) are unusual use: logged by {@link Anomalies}.
     * delegated and csrf are recorded where they are checked ({@link Http#authenticate}).
     */
    private static void unusual(String code, String user, HttpServletRequest req) {
        String ip = Anomalies.ip(req);
        switch (code) {
            case "session":
                Anomalies.record("no_session", Anomalies.WARN, "", ip, "", 20);
                break;
            case "not_enabled":
                Anomalies.record("not_enabled", Anomalies.WARN, user, ip, "");
                break;
            case "body": case "too_large": case "action": case "feature": case "message_id": case "instruction":
            case "text": case "criteria":
                Anomalies.record("bad_request", Anomalies.WARN, user, ip, code);
                break;
            case "message_not_found":
                Anomalies.record("item_not_found", Anomalies.WARN, user, ip, "", 3);
                break;
            case "job":
                Anomalies.record("unknown_job", Anomalies.WARN, user, ip, "", 10);
                break;
            case "feature_disabled":
                Anomalies.record("feature_disabled", Anomalies.WARN, user, ip, "", 3);
                break;
            case "daily":
                Anomalies.record("daily_limit", Anomalies.WARN, user, ip, "");
                break;
            case "draft_limit":
                Anomalies.record("draft_limit", Anomalies.WARN, user, ip, "");
                break;
            case "history_limit":
                Anomalies.record("history_limit", Anomalies.WARN, user, ip, "");
                break;
            case "search_limit":
                Anomalies.record("search_limit", Anomalies.WARN, user, ip, "");
                break;
            case "queue":
                Anomalies.record("queue_full", Anomalies.INFO, user, ip, "");
                break;
            default:
                break;
        }
    }

    /** Saved drafts per account and day (in memory): a script cannot fill a mailbox with drafts. */
    private static final java.util.Map<String, int[]> DRAFTS = new java.util.concurrent.ConcurrentHashMap<>();
    static final int DRAFTS_PER_DAY = 100;

    /** Correspondence-history lookups per account and day: each one searches the mailbox. */
    private static final java.util.Map<String, int[]> HISTORY = new java.util.concurrent.ConcurrentHashMap<>();
    static final int HISTORY_PER_DAY = 300;
    private static final java.util.Set<String> HISTORY_RUNNING = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private static final java.util.concurrent.Semaphore HISTORY_SLOTS = new java.util.concurrent.Semaphore(4);

    private static boolean draftAllowed(String accountId) {
        return perDay(DRAFTS, accountId, DRAFTS_PER_DAY);
    }

    private static volatile int prunedDay;

    private static boolean perDay(java.util.Map<String, int[]> map, String accountId, int max) {
        int today = (int) java.time.LocalDate.now().toEpochDay();
        if (prunedDay != today) {   // once per day: only today's counts are kept
            prunedDay = today;
            DRAFTS.values().removeIf(v -> v[0] != today);
            HISTORY.values().removeIf(v -> v[0] != today);
            SEARCHES.values().removeIf(v -> v[0] != today);
        }
        int[] c = map.compute(accountId, (k, v) -> v == null || v[0] != today ? new int[] { today, 0 } : v);
        synchronized (c) {
            if (c[1] >= max) {
                return false;
            }
            c[1]++;
            return true;
        }
    }

    private void info(Account acct, HttpServletResponse resp) throws Exception {
        Settings cfg = Settings.get();
        JSONObject feats = new JSONObject();
        for (String f : Settings.FEATURES) {
            feats.put(f, Feature.allowed(cfg, f, acct));
        }
        feats.put("history", Feature.allowed(cfg, "history", acct));
        Http.sendJson(resp, 200, new JSONObject().put("version", JtZbrAiExtension.version()).put("features", feats)
            .put("remaining", Jobs.remainingToday(acct.getId())));
    }

    /** Mailbox searches of AI search (pages of results) per account and day; one at a time per account. */
    private static final java.util.Map<String, int[]> SEARCHES = new java.util.concurrent.ConcurrentHashMap<>();
    static final int SEARCH_PER_DAY = 2000;
    private static final java.util.Set<String> SEARCH_RUNNING = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private static final java.util.concurrent.Semaphore SEARCH_SLOTS = new java.util.concurrent.Semaphore(4);

    /** 1.2.4: the recipients in the reply window (To, Cc and Bcc), lower case; null when the client sent none. */
    static java.util.Set<String> typedRecipients(org.json.JSONArray in) throws Http.Reject {
        if (in == null || in.length() == 0) {
            return null;
        }
        java.util.Set<String> out = new java.util.LinkedHashSet<>();
        for (int i = 0; i < in.length(); i++) {
            if (i >= Reply.MAX_RECIPIENTS) {
                out.add(Reply.AND_MORE);
                break;
            }
            String a = in.optString(i, "").trim().toLowerCase(Locale.ROOT);
            if (a.isEmpty() || a.length() > 254) {
                throw new Http.Reject(400, "recipients");
            }
            out.add(a);
        }
        return out;
    }

    private void submit(Account acct, JSONObject body, HttpServletResponse resp) throws Exception {
        String feature = body.optString("feature", "");
        Settings cfg = Settings.get();
        if (feature.equals("search")) {
            submitSearch(acct, cfg, body, resp);
            return;
        }
        if (!feature.equals("verdict") && !feature.equals("summary") && !feature.equals("reply") && !feature.equals("translate")) {
            throw new Http.Reject(400, "feature");
        }
        if (!Feature.allowed(cfg, feature, acct)) {
            throw new Http.Reject(403, "feature_disabled");
        }
        String msgId = body.optString("msgId", "");
        if (!MailReader.ITEM_ID.matcher(msgId).matches()) {
            throw new Http.Reject(400, "message_id");
        }
        String lang = body.optString("lang", "");
        if (!lang.equals("zh_TW") && !lang.equals("ja") && !lang.equals("en")) {
            lang = Feature.lang(acct);
        }
        final String l = lang;
        final boolean thread = "thread".equals(body.optString("scope", ""));   // the whole conversation
        final boolean fresh = body.optBoolean("fresh", false);   // "Summarize again": not the kept summary
        // reply options: fixed choices, and the user's own short instruction (control characters removed)
        final String tone = Reply.TONES.contains(body.optString("tone")) ? body.optString("tone") : "formal";
        final String replyLang = Reply.LANGS.contains(body.optString("replyLang")) ? body.optString("replyLang") : "auto";
        String instr = body.optString("instruction", "").replaceAll("[\\p{Cntrl}&&[^\\n]]", " ").trim();
        if (instr.length() > 500) {
            throw new Http.Reject(400, "instruction");
        }
        final String instruction = instr;
        final boolean senderOnly = "sender".equals(body.optString("audience", ""));
        final java.util.Set<String> typed = typedRecipients(body.optJSONArray("recipients"));
        final String target = Translate.TARGETS.containsKey(body.optString("target")) ? body.optString("target") : lang;
        // many requests in a row (each within 10 minutes of the last): scripted use
        Anomalies.record("burst", Anomalies.WARN, acct.getName(), "", "", 60);
        Jobs.Job job;
        try {
            job = Jobs.submit(acct.getId(), acct.getName().toLowerCase(Locale.ROOT), feature,
                j -> feature.equals("summary") ? Summary.run(j, acct, msgId, l, fresh)
                    : feature.equals("reply") ? Reply.run(j, acct, msgId, l, tone, replyLang, instruction, senderOnly, typed)
                    : feature.equals("translate") ? Translate.run(j, acct, msgId, l, target)
                    : Verdict.run(j, acct, msgId, l, thread));
        } catch (Jobs.Busy b) {
            throw new Http.Reject(b.code.equals("daily") ? 429 : b.code.equals("active") ? 409 : 503, b.code);
        }
        Http.sendJson(resp, 202, new JSONObject().put("job", job.id));
    }

    /**
     * AI search, step 1: a background AI job that turns the user's sentence into search criteria. Only the sentence
     * (at most 500 characters), today's date and the time zone go to the AI server; no mail content.
     */
    private void submitSearch(Account acct, Settings cfg, JSONObject body, HttpServletResponse resp) throws Exception {
        if (!Feature.allowed(cfg, "search", acct)) {
            throw new Http.Reject(403, "feature_disabled");
        }
        Object raw = body.opt("text");
        final String text = raw instanceof String ? Search.sentence((String) raw) : null;
        if (text == null) {
            throw new Http.Reject(400, "text");
        }
        String lang = body.optString("lang", "");
        if (!lang.equals("zh_TW") && !lang.equals("ja") && !lang.equals("en")) {
            lang = Feature.lang(acct);
        }
        final String l = lang;
        final java.time.ZoneId zone = Search.zone(body.optString("tz", null), acct);
        final boolean anyway = Boolean.TRUE.equals(body.opt("anyway"));   // 1.2.0: "Search anyway"
        Anomalies.record("burst", Anomalies.WARN, acct.getName(), "", "", 60);
        Jobs.Job job;
        try {
            job = Jobs.submit(acct.getId(), acct.getName().toLowerCase(Locale.ROOT), "search",
                j -> Search.interpret(j, acct, text, zone, l, anyway));
        } catch (Jobs.Busy b) {
            throw new Http.Reject(b.code.equals("daily") ? 429 : b.code.equals("active") ? 409 : 503, b.code);
        }
        Http.sendJson(resp, 202, new JSONObject().put("job", job.id));
    }

    /**
     * AI search, step 2: one page of results for the criteria (from step 1, possibly edited by the user: validated
     * again). A search of the signed-in user's own mailbox, answered directly; no AI server. The audit record says who
     * and how many results, never what was searched.
     */
    private void search(Account acct, AuthToken at, JSONObject body, HttpServletResponse resp) throws Exception {
        if (!Feature.allowed(Settings.get(), "search", acct)) {
            throw new Http.Reject(403, "feature_disabled");
        }
        JSONObject criteria = body.optJSONObject("criteria");
        java.util.List<Integer> ids = null;   // 1.2.3: a page of the mails whose amount matches
        if (body.has("ids")) {
            try {
                ids = Search.ids(body.opt("ids"), Search.MAX_IDS);
            } catch (SearchCriteria.Invalid e) {
                throw new Http.Reject(400, "criteria");
            }
        } else if (criteria == null) {
            throw new Http.Reject(400, "criteria");
        }
        int offset = body.optInt("offset", 0), limit = body.optInt("limit", 50);
        if (offset < 0 || offset > Search.MAX_OFFSET || limit < 1 || limit > Search.MAX_LIMIT) {
            throw new Http.Reject(400, "criteria");
        }
        java.time.ZoneId zone = Search.zone(body.optString("tz", null), acct);
        if (!SEARCH_RUNNING.add(acct.getId())) {
            throw new Http.Reject(409, "active");   // one search at a time per account
        }
        try {
            if (!SEARCH_SLOTS.tryAcquire()) {
                throw new Http.Reject(503, "queue");   // a few at once per mailbox server
            }
            try {
                if (!perDay(SEARCHES, acct.getId(), SEARCH_PER_DAY)) {
                    throw new Http.Reject(429, "search_limit");
                }
                if (ids == null) {   // the amounts and the pages of an amount search belong to one search: not counted as a burst
                    Anomalies.record("burst", Anomalies.WARN, acct.getName(), "", "", 60);
                    java.util.concurrent.atomic.AtomicBoolean older = AMOUNTS_RUNNING.get(acct.getId());
                    if (older != null) {
                        older.set(true);   // a new search: the amounts of the one before are not needed
                    }
                }
                JSONObject r;
                try {
                    r = ids != null ? Search.page(acct, ids, offset, limit, zone, Search.sortBy(body.opt("sort")), body.optString("folder", "")) : Search.run(acct, at, criteria, offset, limit, zone, body.optBoolean("first", false),
                        Search.Relax.parse(body.opt("relax")), Search.sortBy(body.opt("sort")),
                        Search.sentence(body.opt("sentence") instanceof String ? (String) body.opt("sentence") : null),
                        "include".equals(body.opt("signature")), body.optBoolean("companyText", false));
                } catch (SearchCriteria.Invalid e) {
                    throw new Http.Reject(400, "criteria");
                } catch (Feature.UserError e) {
                    throw new Http.Reject(400, e.code);
                }
                org.json.JSONArray relaxed = r.optJSONArray("relaxed");
                String steps = relaxed == null || relaxed.length() == 0 ? "" : relaxed.join("+").replace("\"", "");
                Audit.user(acct.getName(), "search offset=" + offset + " results=" + r.getJSONArray("results").length()
                    + (r.optBoolean("more") ? "+" : "") + (steps.isEmpty() ? "" : " relaxed=" + steps));
                if (!steps.isEmpty() && offset == 0) {
                    Stats.relaxed(relaxed.getString(relaxed.length() - 1));   // the step that found the mails
                }
                Http.sendJson(resp, 200, r);
            } finally {
                SEARCH_SLOTS.release();
            }
        } finally {
            SEARCH_RUNNING.remove(acct.getId());
        }
    }

    /** 1.2.3: reading mails for their amounts takes longer than a search: slots of its own, so searches never wait for it */
    private static final java.util.concurrent.Semaphore AMOUNT_SLOTS = new java.util.concurrent.Semaphore(2);
    /** one check at a time per account, beside its searches (so a click during the check works); true: not needed any more */
    private static final java.util.Map<String, java.util.concurrent.atomic.AtomicBoolean> AMOUNTS_RUNNING = new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * 1.2.3: the amounts of the mails a search found, against the amount condition of its criteria ({@link Search#amounts}).
     * The user's own mailbox only; no AI server. The audit record has counts, never amounts or words.
     */
    private void searchAmounts(Account acct, AuthToken at, JSONObject body, HttpServletResponse resp) throws Exception {
        if (!Feature.allowed(Settings.get(), "search", acct)) {
            throw new Http.Reject(403, "feature_disabled");
        }
        JSONObject criteria = body.optJSONObject("criteria");
        if (criteria == null) {
            throw new Http.Reject(400, "criteria");
        }
        java.time.ZoneId zone = Search.zone(body.optString("tz", null), acct);
        java.util.concurrent.atomic.AtomicBoolean cancelled = new java.util.concurrent.atomic.AtomicBoolean();
        java.util.concurrent.atomic.AtomicBoolean older = AMOUNTS_RUNNING.putIfAbsent(acct.getId(), cancelled);
        if (older != null) {
            older.set(true);
            throw new Http.Reject(409, "active");   // the older check ends at its next mail; the browser asks again
        }
        try {
            if (!AMOUNT_SLOTS.tryAcquire()) {
                throw new Http.Reject(503, "queue");
            }
            try {
                if (!perDay(SEARCHES, acct.getId(), SEARCH_PER_DAY)) {
                    throw new Http.Reject(429, "search_limit");
                }
                JSONObject r;
                try {
                    r = Search.amounts(acct, at, criteria, zone, Search.Relax.parse(body.opt("relax")),
                        Search.sentence(body.opt("sentence") instanceof String ? (String) body.opt("sentence") : null),
                        "include".equals(body.opt("signature")), body.optBoolean("companyText", false), body.optBoolean("signatureOnly", false), body.opt("cursor"), cancelled);
                } catch (SearchCriteria.Invalid e) {
                    throw new Http.Reject(400, "criteria");
                } catch (Feature.UserError e) {
                    throw new Http.Reject(400, e.code);
                }
                Audit.user(acct.getName(), "search amounts checked=" + r.getInt("checked") + " matches=" + r.getJSONArray("matches").length()
                    + " unclear=" + r.getJSONArray("unclear").length() + (r.getBoolean("more") ? " more" : ""));
                Http.sendJson(resp, 200, r);
            } finally {
                AMOUNT_SLOTS.release();
            }
        } finally {
            AMOUNTS_RUNNING.remove(acct.getId(), cancelled);
        }
    }

    /** Saves the (possibly edited) reply text as a draft. Allowed when the reply feature is; never sends. */
    private void draft(Account acct, JSONObject body, HttpServletResponse resp) throws Exception {
        if (!Feature.allowed(Settings.get(), "reply", acct)) {
            throw new Http.Reject(403, "feature_disabled");
        }
        String msgId = body.optString("msgId", "");
        if (!MailReader.ITEM_ID.matcher(msgId).matches()) {
            throw new Http.Reject(400, "message_id");
        }
        String text = body.optString("body", "");
        if (text.trim().isEmpty() || text.length() > Drafts.MAX_BODY) {
            throw new Http.Reject(400, "body");
        }
        if (!draftAllowed(acct.getId())) {
            throw new Http.Reject(429, "draft_limit");
        }
        int id;
        try {
            id = Drafts.save(acct, msgId, text, body.optBoolean("all", false), body.optString("lang", ""));
        } catch (Feature.UserError e) {
            throw new Http.Reject(404, e.code);
        }
        Http.sendJson(resp, 200, new JSONObject().put("ok", true).put("draftId", id));
    }

    /** Earlier mail with the sender outside the conversation. Quick (a mailbox search), so answered directly. */
    private void history(Account acct, JSONObject body, HttpServletResponse resp) throws Exception {
        if (!Feature.allowed(Settings.get(), "history", acct)) {
            throw new Http.Reject(403, "feature_disabled");
        }
        String msgId = body.optString("msgId", "");
        if (!MailReader.ITEM_ID.matcher(msgId).matches()) {
            throw new Http.Reject(400, "message_id");
        }
        if (!HISTORY_RUNNING.add(acct.getId())) {
            throw new Http.Reject(409, "active");   // one lookup at a time per account
        }
        try {
            if (!HISTORY_SLOTS.tryAcquire()) {
                throw new Http.Reject(503, "queue");   // a few at once per mailbox server
            }
            try {
                if (!perDay(HISTORY, acct.getId(), HISTORY_PER_DAY)) {
                    throw new Http.Reject(429, "history_limit");
                }
                Anomalies.record("burst", Anomalies.WARN, acct.getName(), "", "", 60);
                JSONObject r;
                try {
                    r = History.run(acct, msgId);
                } catch (Feature.UserError e) {
                    throw new Http.Reject(404, e.code);
                }
                Audit.user(acct.getName(), "history lookup");
                Http.sendJson(resp, 200, r);
            } finally {
                HISTORY_SLOTS.release();
            }
        } finally {
            HISTORY_RUNNING.remove(acct.getId());
        }
    }
}
