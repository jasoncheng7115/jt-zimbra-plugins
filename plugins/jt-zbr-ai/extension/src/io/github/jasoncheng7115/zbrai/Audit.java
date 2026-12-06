package io.github.jasoncheng7115.zbrai;

import com.zimbra.common.util.ZimbraLog;

/**
 * Audit records in mailbox.log: who, when, which feature, which server and model, how long, how
 * many tokens, outcome. Never the mail content, the prompt or the AI answer.
 */
final class Audit {

    private Audit() {
    }

    static void job(Jobs.Job j) {
        ZimbraLog.extensions.info("%s audit: user=%s feature=%s state=%s error=%s server=%s model=%s secs=%.1f in=%d out=%d%s",
            JtZbrAiExtension.NAME, j.user, j.feature, j.state, j.error == null ? "-" : j.error,
            j.server.isEmpty() ? "-" : j.server, j.model.isEmpty() ? "-" : j.model,
            (j.finished - j.created) / 1000.0, j.inTokens, j.outTokens,
            j.killedBy == null ? "" : " stopped_by_admin=" + j.killedBy);
    }

    static void user(String user, String what) {
        ZimbraLog.extensions.info("%s audit: user=%s %s", JtZbrAiExtension.NAME, user, what);
    }

    static void admin(String admin, String what) {
        ZimbraLog.extensions.info("%s audit: admin=%s %s", JtZbrAiExtension.NAME, admin, what);
    }
}
