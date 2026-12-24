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
 *   welcome  {"sender": addr}       → {"ok": true}   add to the user's PMG welcomelist (not *@own domain)
 *   block    {"sender": addr}       → {"ok": true}   add to the user's PMG blocklist
 *   unwelcome / unblock {"sender"}  → {"ok": true}   remove again
 *   status   {"sender": addr}       → {"sender": .., "domain": ..}  where the address / its domain is listed
 *                                     addr = local@domain or *@domain
 *   info     {}                     → {"relays": [ip, ...], "logout": url, "spam"?: {"mark","quarantine","block"}}
 *                                     the addresses PMG delivers mail from (verdict bar: only for mail that really came
 *                                     through PMG), the PMG sign-out URL (Zimbra logout) and PMG's spam score
 *                                     thresholds (one cached PMG call per server every 10 minutes; missing = unknown)
 *
 * Every action is limited per account (RATE_* per minute) → 429; info is also cached (see PmgClient.info).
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
    private static final int MAX_BODY = 4096;
    /** Calls per account per minute: sign-ins, everything else that reaches PMG (count, status, list changes), info
     *  (the web clients ask once per page load, the new-tab page also now and then). */
    private static final int RATE_SSO = 10;
    private static final int RATE_PMG = 60;
    private static final int RATE_INFO = 30;
    static final int MAX_RATE = 20000;

    /** account email + since → [timestamp, count]; keeps tab badges from hammering PMG. */
    private final Map<String, long[]> countCache = new ConcurrentHashMap<>();
    /** "kind|account" → [window start ms, calls in this window] */
    private final Map<String, long[]> rate = new ConcurrentHashMap<>();

    @Override
    public void doGet(HttpServletRequest req, HttpServletResponse resp) throws IOException, ServletException {
        // 1.1.4: the quarantine in a tab of its own (static page, see TabPage); everything else is POST only
        String uri = req.getRequestURI();
        String marker = "/service/extension/" + JtZbrPmgExtension.NAME;
        int i = uri == null ? -1 : uri.indexOf(marker);
        if (i >= 0 && TabPage.serve(uri.substring(i + marker.length()), resp)) {
            return;
        }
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
        String ip = Anomalies.ip(req);
        if (at.isDelegatedAuth()) {
            Anomalies.record("delegated_session", Anomalies.HIGH, accountName(at), ip, "");
            sendJson(resp, 403, "{\"error\":\"delegated\"}");
            return;
        }

        // 2. CSRF: custom header (forces CORS preflight cross-site) + Zimbra CSRF token
        String csrf = req.getHeader(CSRF_HEADER);
        if (!"1".equals(req.getHeader(MARKER_HEADER)) || csrf == null || !CsrfUtil.isValidCsrfToken(csrf, at)) {
            Anomalies.record("csrf", Anomalies.HIGH, accountName(at), ip, csrf == null ? "no token" : "invalid token or header");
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
            Anomalies.record("account_inactive", Anomalies.WARN, accountName(at), ip, "", 3);
            sendJson(resp, 403, "{\"error\":\"account\"}");
            return;
        }
        // the Classic or the Modern zimlet (1.1.4: a class of service may have only the Modern one), see access()
        if (!access(acct.getMultiAttr(Provisioning.A_zimbraZimletAvailableZimlets), cfg.zimletName, SsoHandler::zimletOn)) {
            Anomalies.record("not_enabled", Anomalies.WARN, acct.getName(), ip, "", 3);
            sendJson(resp, 403, "{\"error\":\"not_enabled\"}");
            return;
        }
        String email = acct.getName().toLowerCase(Locale.ROOT);
        if (!EMAIL.matcher(email).matches()) {
            Anomalies.record("bad_address", Anomalies.WARN, email, ip, "");
            sendJson(resp, 400, "{\"error\":\"address\"}");
            return;
        }

        // 5. action (a body larger than MAX_BODY is refused, not cut; any parser failure - also a stack overflow from
        //    deeply nested JSON - is a bad request)
        JSONObject body;
        try {
            if (req.getContentLengthLong() > MAX_BODY) {
                Anomalies.record("bad_request", Anomalies.WARN, email, ip, "body over " + MAX_BODY + " bytes");
                sendJson(resp, 413, "{\"error\":\"body\"}");
                return;
            }
            byte[] bytes = readLimited(req.getInputStream(), MAX_BODY);
            if (bytes == null) {
                Anomalies.record("bad_request", Anomalies.WARN, email, ip, "body over " + MAX_BODY + " bytes");
                sendJson(resp, 413, "{\"error\":\"body\"}");
                return;
            }
            String raw = new String(bytes, StandardCharsets.UTF_8).trim();
            body = raw.isEmpty() ? new JSONObject() : new JSONObject(raw);
        } catch (Exception | StackOverflowError e) {
            Anomalies.record("bad_request", Anomalies.WARN, email, ip, "malformed body");
            sendJson(resp, 400, "{\"error\":\"body\"}");
            return;
        }
        String action = body.optString("action", "sso");
        if (action.length() > 32) {
            Anomalies.record("bad_request", Anomalies.WARN, email, ip, "unknown action");
            sendJson(resp, 400, "{\"error\":\"action\"}");
            return;
        }
        String kind = "sso".equals(action) || "info".equals(action) ? action : "pmg";
        int limit = "sso".equals(kind) ? RATE_SSO : "info".equals(kind) ? RATE_INFO : RATE_PMG;
        if (!rateOk(kind, email, limit)) {
            ZimbraLog.extensions.warn("%s: %s refused for %s: too many requests (limit per minute)", JtZbrPmgExtension.NAME, action, email);
            Anomalies.record("rate_limit", Anomalies.WARN, email, ip, ("sso".equals(kind) ? "sign-in" : kind) + " limit " + limit + "/min");
            sendJson(resp, 429, "{\"error\":\"rate\"}");
            return;
        }
        if ("info".equals(action)) {   // local (cached), plus PMG's spam levels (cached, see PmgClient.spamLevels)
            try {
                sendJson(resp, 200, PmgClient.info(cfg).toString());
            } catch (Exception e) {
                sendJson(resp, 500, "{\"error\":\"info\"}");
            }
            return;
        }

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
                    doList(cfg, email, ip, action, body.optString("sender", ""), resp);
                    return;
                case "status":
                    doStatus(cfg, email, ip, body.optString("sender", ""), resp);
                    return;
                default:
                    Anomalies.record("bad_request", Anomalies.WARN, email, ip, "unknown action");
                    sendJson(resp, 400, "{\"error\":\"action\"}");
            }
        } catch (Exception e) {
            String m = String.valueOf(e.getMessage());
            if (m.contains("domain not bound")) {
                // PMG knows this server, but not this account's domain (added to Zimbra after the installer ran)
                ZimbraLog.extensions.warn("%s: %s refused for %s: the domain %s is not in this server's domain list on PMG - "
                        + "run on this Zimbra server as root: bash jt-zbr-pmg-install.sh --sync-domains", JtZbrPmgExtension.NAME,
                        action, email, email.substring(email.indexOf('@') + 1));
                Anomalies.record("pmg_refused", Anomalies.WARN, email, ip, "domain not bound to this server on PMG", 3);
                sendJson(resp, 403, "{\"error\":\"domain\"}");
                return;
            }
            if (m.contains("HTTP 400") || m.contains("HTTP 403") || m.contains("HTTP 429")) {
                // PMG refused the ticket or sign-in itself (unknown user, domain not allowed, PMG's own rate limit)
                Anomalies.record("pmg_refused", Anomalies.WARN, email, ip, m.contains("HTTP 429") ? "PMG rate limit"
                    : m.contains("unknown user") ? "unknown user" : m.contains("domain not allowed") ? "not a PMG relay domain"
                    : "refused by PMG", 3);
            }
            ZimbraLog.extensions.warn("%s: %s failed for %s: %s", JtZbrPmgExtension.NAME, action, email, clip(m));
            sendJson(resp, 502, "{\"error\":\"pmg\"}");
        }
    }

    int rateSize() {
        return rate.size();
    }

    /** Fixed one-minute window per kind and account. */
    boolean rateOk(String kind, String email, int limit) {
        long now = System.currentTimeMillis();
        if (rate.size() >= MAX_RATE) {
            rate.values().removeIf(w -> now - w[0] >= 60_000);   // windows that are over
            if (rate.size() >= MAX_RATE) {
                rate.clear();
            }
        }
        long[] w = rate.compute(kind + "|" + email, (k, v) -> (v == null || now - v[0] >= 60_000) ? new long[] { now, 0 } : v);
        synchronized (w) {
            if (w[1] >= limit) {
                return false;
            }
            w[1]++;
            return true;
        }
    }

    private void doSso(Config cfg, Account acct, String email, HttpServletResponse resp) throws Exception {
        String lang = acct.getAttr(Provisioning.A_zimbraPrefLocale, "");
        if (lang == null || !LANG.matcher(lang).matches()) {
            lang = "";
        }
        String code = PmgClient.ssoCode(cfg, email, lang);
        ZimbraLog.extensions.info("%s: SSO code issued for %s", JtZbrPmgExtension.NAME, email);
        Activity.record("open", email, "");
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

    private void doList(Config cfg, String email, String ip, String verb, String sender, HttpServletResponse resp) throws Exception {
        sender = sender.trim().toLowerCase(Locale.ROOT);
        if (sender.length() > 255 || !SENDER.matcher(sender).matches()) {
            Anomalies.record("bad_sender", Anomalies.WARN, email, ip, verb, 3);
            sendJson(resp, 400, "{\"error\":\"sender\"}");
            return;
        }
        if (sender.equals(email)) {
            sendJson(resp, 400, "{\"error\":\"self\"}");
            return;
        }
        // Trusting the whole own domain would let any mail with a forged own-domain sender skip PMG's spam checks
        if ("welcome".equals(verb) && sender.equals("*" + email.substring(email.indexOf('@')))) {
            Anomalies.record("trust_own_domain", Anomalies.WARN, email, ip, sender);
            sendJson(resp, 400, "{\"error\":\"own_domain\"}");
            return;
        }
        String list = verb.endsWith("block") ? "blocklist" : "welcomelist";
        if (verb.startsWith("un")) {
            PmgClient.removeFromList(cfg, email, verb, sender);
            ZimbraLog.extensions.info("%s: %s removed %s from PMG %s", JtZbrPmgExtension.NAME, email, sender, list);
            Activity.record(verb, email, sender);
        } else {
            PmgClient.addToList(cfg, email, verb, sender);
            ZimbraLog.extensions.info("%s: %s added %s to PMG %s", JtZbrPmgExtension.NAME, email, sender, list);
            Activity.record(verb, email, sender);
        }
        sendJson(resp, 200, "{\"ok\":true}");
    }

    /** {"sender": "welcome|block|none", "domain": "welcome|block|none"} for one sender address. */
    private void doStatus(Config cfg, String email, String ip, String sender, HttpServletResponse resp) throws Exception {
        sender = sender.trim().toLowerCase(Locale.ROOT);
        if (sender.length() > 255 || !SENDER.matcher(sender).matches() || sender.startsWith("*@")) {
            Anomalies.record("bad_sender", Anomalies.WARN, email, ip, "status", 3);
            sendJson(resp, 400, "{\"error\":\"sender\"}");
            return;
        }
        sendJson(resp, 200, PmgClient.listStatus(cfg, email, sender).toString());
    }

    private static String accountName(AuthToken at) {
        try {
            Account a = Provisioning.getInstance().getAccountById(at.getAccountId());
            return a != null ? a.getName() : String.valueOf(at.getAccountId());
        } catch (Exception e) {
            return String.valueOf(at.getAccountId());
        }
    }

    /**
     * Whether the account may use the plugin, from its effective zimlet list (the account's own list, else its COS's:
     * Zimbra hands over whichever applies). Each name is enabled ("+name" or "!name", "!" = mandatory), disabled
     * ("-name") or absent. Allowed when the Classic zimlet is enabled, or the Modern zimlet is enabled and the Classic
     * one is not disabled on purpose ("-jt_zbr_pmg" revokes both). The zimlet that grants access must also be enabled
     * server-wide (zimbraZimletEnabled). Anything else is refused.
     */
    static boolean access(String[] effective, String classic, java.util.function.Predicate<String> serverOn) {
        char c = state(effective, classic), m = state(effective, classic + "_modern");
        if (c == '+') {
            return serverOn.test(classic);
        }
        return c != '-' && m == '+' && serverOn.test(classic + "_modern");
    }

    /** '+' enabled ("+name" or "!name"), '-' disabled ("-name"), '0' absent; a "-" anywhere wins */
    static char state(String[] vals, String zimlet) {
        char st = '0';
        for (String v : vals == null ? new String[0] : vals) {
            if (v == null) {
                continue;
            }
            if (v.equals("-" + zimlet)) {
                return '-';
            }
            if (v.equals(zimlet) || v.equals("+" + zimlet) || v.equals("!" + zimlet)) {
                st = '+';
            }
        }
        return st;
    }

    /** zimbraZimletEnabled of a deployed zimlet, cached for a minute (two names at most: Classic and Modern) */
    private static final Map<String, long[]> ZIMLET_ON = new ConcurrentHashMap<>();
    private static final long ZIMLET_ON_MS = 60_000;

    private static boolean zimletOn(String name) {
        long now = System.currentTimeMillis();
        long[] e = ZIMLET_ON.get(name);
        if (e != null && now - e[0] < ZIMLET_ON_MS) {
            return e[1] == 1;
        }
        boolean on;
        try {
            com.zimbra.cs.account.Zimlet z = Provisioning.getInstance().getZimlet(name);
            on = z != null && z.isEnabled();
        } catch (Exception ex) {
            on = false;
        }
        if (ZIMLET_ON.size() < 8 || ZIMLET_ON.containsKey(name)) {   // only our two names ever get here: bounded anyway
            ZIMLET_ON.put(name, new long[] { now, on ? 1 : 0 });
        }
        return on;
    }

    private static String clip(String s) {
        return s.substring(0, Math.min(s.length(), 120));
    }

    /** Reads at most {@code max} bytes; null if the body is longer (stops reading there instead of draining it). */
    static byte[] readLimited(InputStream in, int max) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[512];
        int n;
        while ((n = in.read(buf, 0, Math.min(buf.length, max + 1 - bos.size()))) > 0) {
            bos.write(buf, 0, n);
            if (bos.size() > max) {
                return null;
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
