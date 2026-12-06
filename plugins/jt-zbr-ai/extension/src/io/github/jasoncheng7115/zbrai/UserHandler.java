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
 *   draft {"msgId", "body", "all"}        → {"draftId"}           saves a reply as a draft (never sent)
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
        try {
            AuthToken at = Http.authenticate(req, false);
            Provisioning prov = Provisioning.getInstance();
            Account acct;
            try {
                acct = prov.getAccountById(at.getAccountId());
            } catch (Exception e) {
                acct = null;
            }
            if (acct == null || !Provisioning.ACCOUNT_STATUS_ACTIVE.equals(acct.getAccountStatus(prov))) {
                throw new Http.Reject(403, "account");
            }
            if (!zimletEnabled(acct)) {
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
            Http.sendError(resp, r.status, r.code);
        } catch (Exception e) {
            ZimbraLog.extensions.warn("%s: request failed: %s", JtZbrAiExtension.NAME, e.getClass().getSimpleName());
            Http.sendError(resp, 500, "internal");
        }
    }

    private void info(Account acct, HttpServletResponse resp) throws Exception {
        Settings cfg = Settings.get();
        JSONObject feats = new JSONObject();
        for (String f : Settings.FEATURES) {
            feats.put(f, Feature.allowed(cfg, f, acct));
        }
        Http.sendJson(resp, 200, new JSONObject().put("version", JtZbrAiExtension.version()).put("features", feats)
            .put("remaining", Jobs.remainingToday(acct.getId())));
    }

    private void submit(Account acct, JSONObject body, HttpServletResponse resp) throws Exception {
        String feature = body.optString("feature", "");
        Settings cfg = Settings.get();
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
        // reply options: fixed choices, and the user's own short instruction (control characters removed)
        final String tone = Reply.TONES.contains(body.optString("tone")) ? body.optString("tone") : "formal";
        final String replyLang = Reply.LANGS.contains(body.optString("replyLang")) ? body.optString("replyLang") : "auto";
        String instr = body.optString("instruction", "").replaceAll("[\\p{Cntrl}&&[^\\n]]", " ").trim();
        if (instr.length() > 500) {
            throw new Http.Reject(400, "instruction");
        }
        final String instruction = instr;
        final String target = Translate.TARGETS.containsKey(body.optString("target")) ? body.optString("target") : lang;
        Jobs.Job job;
        try {
            job = Jobs.submit(acct.getId(), acct.getName().toLowerCase(Locale.ROOT), feature,
                j -> feature.equals("summary") ? Summary.run(j, acct, msgId, l)
                    : feature.equals("reply") ? Reply.run(j, acct, msgId, l, tone, replyLang, instruction)
                    : feature.equals("translate") ? Translate.run(j, acct, msgId, l, target)
                    : Verdict.run(j, acct, msgId, l, thread));
        } catch (Jobs.Busy b) {
            throw new Http.Reject(b.code.equals("daily") ? 429 : b.code.equals("active") ? 409 : 503, b.code);
        }
        Http.sendJson(resp, 202, new JSONObject().put("job", job.id));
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
        int id;
        try {
            id = Drafts.save(acct, msgId, text, body.optBoolean("all", false));
        } catch (Feature.UserError e) {
            throw new Http.Reject(404, e.code);
        }
        Http.sendJson(resp, 200, new JSONObject().put("ok", true).put("draftId", id));
    }

    private static boolean zimletEnabled(Account acct) {
        for (String v : acct.getMultiAttr(Provisioning.A_zimbraZimletAvailableZimlets)) {
            if (v.equals(Settings.USER_ZIMLET) || v.equals("+" + Settings.USER_ZIMLET) || v.equals("!" + Settings.USER_ZIMLET)) {
                return true;
            }
        }
        return false;
    }
}
