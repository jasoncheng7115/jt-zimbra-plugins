package io.github.jasoncheng7115.zbrpmg;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

import javax.servlet.ServletException;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;

import org.json.JSONObject;

import com.zimbra.common.util.ZimbraLog;
import com.zimbra.cs.account.Account;
import com.zimbra.cs.account.AuthToken;
import com.zimbra.cs.account.Provisioning;
import com.zimbra.cs.extension.ExtensionHttpHandler;
import com.zimbra.cs.service.AuthProvider;
import com.zimbra.cs.servlet.util.CsrfUtil;

/**
 * POST /service/extension/jt-zbr-pmg   body: {"action": ..., ...}
 *
 *   sso      (default, empty body)  → {"url": "<sso.baseUrl>?c=<one-time code>"}
 *   count    {"since": epochSec}    → {"count": n}   spam-quarantine items since then
 *   welcome  {"sender": addr}       → {"ok": true}   add to the user's PMG welcomelist
 *   block    {"sender": addr}       → {"ok": true}   add to the user's PMG blocklist
 *                                     addr = local@domain or *@domain
 *
 * Who the user is comes ONLY from the Zimbra auth cookie. Every action requires: valid
 * session, not a delegated (admin view-mail) session, CSRF token + marker header, active
 * account, and the zimlet enabled for the account. The PMG host re-validates everything
 * and only issues quser tickets / SSO codes; lists and counts go through PMG's own REST API with
 * the user's quser ticket — see {@link PmgClient}.
 */
public class SsoHandler extends ExtensionHttpHandler {

    private static final Pattern EMAIL = Pattern.compile("^[a-z0-9._%+\\-]{1,64}@[a-z0-9.\\-]{1,190}$");
    private static final Pattern SENDER = Pattern.compile("^(\\*|[a-z0-9._%+\\-]{1,64})@[a-z0-9\\-]{1,63}(\\.[a-z0-9\\-]{1,63}){1,20}+$");
    private static final Pattern LANG = Pattern.compile("^[a-z]{2,3}(_[A-Z]{2,3})?$");
    private static final String CSRF_HEADER = "X-Zimbra-Csrf-Token";
    private static final String MARKER_HEADER = "X-JtZbrPmg";
    private static final long COUNT_CACHE_MS = 60_000;

    /** account email + since → [timestamp, count]; keeps tab badges from hammering PMG. */
    private final Map<String, long[]> countCache = new ConcurrentHashMap<>();

    @Override
    public void doGet(HttpServletRequest req, HttpServletResponse resp) throws IOException, ServletException {
        resp.setHeader("Allow", "POST");
        sendJson(resp, 405, "{\"error\":\"method\"}");
    }

    @Override
    public void doPost(HttpServletRequest req, HttpServletResponse resp) throws IOException, ServletException {
        // 1. Zimbra session
        AuthToken at;
        try {
            at = AuthProvider.getAuthToken(req, false);
        } catch (Exception e) {
            at = null;
        }
        if (at == null || at.isExpired() || !at.isRegistered()) {
            sendJson(resp, 401, "{\"error\":\"session\"}");
            return;
        }
        if (at.isDelegatedAuth()) {
            sendJson(resp, 403, "{\"error\":\"delegated\"}");
            return;
        }

        // 2. CSRF: custom header (forces CORS preflight cross-site) + Zimbra CSRF token
        String csrf = req.getHeader(CSRF_HEADER);
        if (!"1".equals(req.getHeader(MARKER_HEADER)) || csrf == null || !CsrfUtil.isValidCsrfToken(csrf, at)) {
            sendJson(resp, 403, "{\"error\":\"csrf\"}");
            return;
        }

        Config cfg = Config.get();

        // 3. account + 4. zimlet enabled for this account (via COS or account)
        Account acct;
        try {
            acct = Provisioning.getInstance().getAccountById(at.getAccountId());
        } catch (Exception e) {
            acct = null;
        }
        if (acct == null || !Provisioning.ACCOUNT_STATUS_ACTIVE.equals(acct.getAccountStatus(Provisioning.getInstance()))) {
            sendJson(resp, 403, "{\"error\":\"account\"}");
            return;
        }
        if (!zimletEnabled(acct, cfg.zimletName)) {
            sendJson(resp, 403, "{\"error\":\"not_enabled\"}");
            return;
        }
        String email = acct.getName().toLowerCase(Locale.ROOT);
        if (!EMAIL.matcher(email).matches()) {
            sendJson(resp, 400, "{\"error\":\"address\"}");
            return;
        }

        // 5. action
        JSONObject body;
        try {
            String raw = new String(readLimited(req.getInputStream(), 4096), StandardCharsets.UTF_8).trim();
            body = raw.isEmpty() ? new JSONObject() : new JSONObject(raw);
        } catch (Exception e) {
            sendJson(resp, 400, "{\"error\":\"body\"}");
            return;
        }
        String action = body.optString("action", "sso");

        try {
            switch (action) {
                case "sso":
                    doSso(cfg, acct, email, resp);
                    return;
                case "count":
                    doCount(cfg, email, body.optLong("since", 0), resp);
                    return;
                case "welcome":
                case "block":
                case "unwelcome":
                case "unblock":
                    doList(cfg, email, action, body.optString("sender", ""), resp);
                    return;
                case "status":
                    doStatus(cfg, email, body.optString("sender", ""), resp);
                    return;
                default:
                    sendJson(resp, 400, "{\"error\":\"action\"}");
            }
        } catch (Exception e) {
            ZimbraLog.extensions.warn("%s: %s failed for %s: %s", JtZbrPmgExtension.NAME, action, email, e.getMessage());
            sendJson(resp, 502, "{\"error\":\"pmg\"}");
        }
    }

    private void doSso(Config cfg, Account acct, String email, HttpServletResponse resp) throws Exception {
        String lang = acct.getAttr(Provisioning.A_zimbraPrefLocale, "");
        if (lang == null || !LANG.matcher(lang).matches()) {
            lang = "";
        }
        String code = PmgClient.ssoCode(cfg, email, lang);
        ZimbraLog.extensions.info("%s: SSO code issued for %s", JtZbrPmgExtension.NAME, email);
        sendJson(resp, 200, "{\"url\":\"" + jsonEscape(cfg.ssoBaseUrl + "?c=" + code) + "\"}");
    }

    private void doCount(Config cfg, String email, long since, HttpServletResponse resp) throws Exception {
        long now = System.currentTimeMillis() / 1000;
        if (since <= 0 || since > now) {
            since = now - 7 * 86400;
        }
        since = since - (since % 60);   // minute granularity → cache-friendly
        String key = email + "|" + since;
        long[] hit = countCache.get(key);
        if (hit != null && System.currentTimeMillis() - hit[0] < COUNT_CACHE_MS) {
            sendJson(resp, 200, "{\"count\":" + hit[1] + "}");
            return;
        }
        long n = PmgClient.quarantineCount(cfg, email, since);
        if (countCache.size() > 5000) {
            countCache.clear();
        }
        countCache.put(key, new long[] { System.currentTimeMillis(), n });
        sendJson(resp, 200, "{\"count\":" + n + "}");
    }

    private void doList(Config cfg, String email, String verb, String sender, HttpServletResponse resp) throws Exception {
        sender = sender.trim().toLowerCase(Locale.ROOT);
        if (sender.length() > 255 || !SENDER.matcher(sender).matches()) {
            sendJson(resp, 400, "{\"error\":\"sender\"}");
            return;
        }
        if (sender.equals(email)) {
            sendJson(resp, 400, "{\"error\":\"self\"}");
            return;
        }
        String list = verb.endsWith("block") ? "blocklist" : "welcomelist";
        if (verb.startsWith("un")) {
            PmgClient.removeFromList(cfg, email, verb, sender);
            ZimbraLog.extensions.info("%s: %s removed %s from PMG %s", JtZbrPmgExtension.NAME, email, sender, list);
        } else {
            PmgClient.addToList(cfg, email, verb, sender);
            ZimbraLog.extensions.info("%s: %s added %s to PMG %s", JtZbrPmgExtension.NAME, email, sender, list);
        }
        sendJson(resp, 200, "{\"ok\":true}");
    }

    /** {"sender": "welcome|block|none", "domain": "welcome|block|none"} for one sender address. */
    private void doStatus(Config cfg, String email, String sender, HttpServletResponse resp) throws Exception {
        sender = sender.trim().toLowerCase(Locale.ROOT);
        if (sender.length() > 255 || !SENDER.matcher(sender).matches() || sender.startsWith("*@")) {
            sendJson(resp, 400, "{\"error\":\"sender\"}");
            return;
        }
        sendJson(resp, 200, PmgClient.listStatus(cfg, email, sender).toString());
    }

    private static boolean zimletEnabled(Account acct, String zimlet) {
        String[] vals = acct.getMultiAttr(Provisioning.A_zimbraZimletAvailableZimlets);
        for (String v : vals) {
            if (v.equals(zimlet) || v.equals("+" + zimlet) || v.equals("!" + zimlet)) {
                return true;
            }
        }
        return false;
    }

    private static String clip(String s) {
        return s.substring(0, Math.min(s.length(), 120));
    }

    private static byte[] readLimited(InputStream in, int max) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[256];
        int n;
        while ((n = in.read(buf)) != -1) {
            if (bos.size() < max) {
                bos.write(buf, 0, Math.min(n, max - bos.size()));
            }
        }
        return bos.toByteArray();
    }

    private static String jsonEscape(String s) {
        return s.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    private static void sendJson(HttpServletResponse resp, int status, String body) throws IOException {
        resp.setStatus(status);
        resp.setContentType("application/json; charset=utf-8");
        resp.setHeader("Cache-Control", "no-store");
        resp.setHeader("X-Content-Type-Options", "nosniff");
        resp.getOutputStream().write(body.getBytes(StandardCharsets.UTF_8));
    }
}
