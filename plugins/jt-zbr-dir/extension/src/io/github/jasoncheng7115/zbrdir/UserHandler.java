package io.github.jasoncheng7115.zbrdir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import javax.servlet.ServletException;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;

import org.json.JSONArray;
import org.json.JSONObject;

import com.zimbra.cs.account.Account;
import com.zimbra.cs.account.AuthToken;
import com.zimbra.cs.account.Provisioning;
import com.zimbra.cs.account.auth.AuthContext;
import com.zimbra.cs.extension.ExtensionHttpHandler;
import com.zimbra.cs.service.AuthProvider;
import com.zimbra.cs.servlet.util.CsrfUtil;

/**
 * POST /service/extension/jt-zbr-dir   body {"action": ...}   (the zimlets, SPEC 8.2)
 *
 *   info                                           → own passwords, policy, client setup values
 *   check   {"password"}                           → complexity rules that fail (no mailbox-password comparison here)
 *   create  {"zimbra_password", "device", "mode": "generated"|"custom", "password"?}
 *                                                  → {"id", "password"?}  the generated password, shown once
 *   revoke  {"id"}                                 → {"ok"}
 *   usage                                          → own gateway sign-ins of the last 30 days
 *
 * Every action needs: a valid, non-delegated session; CSRF token and marker header; an active account; the zimlet
 * available to the account. Creating a password also needs the Zimbra password again (SPEC 7.3), at most 5 wrong
 * tries per 15 minutes; that limit locks only this feature, never the Zimbra account. Passwords travel only in the
 * POST body (SPEC 8.1) and are never logged.
 */
public class UserHandler extends ExtensionHttpHandler {

    static final String CSRF_HEADER = "X-Zimbra-Csrf-Token";
    static final String MARKER_HEADER = "X-JtZbrDir";
    static final List<String> ZIMLETS = Arrays.asList("jt_zbr_dir", "jt_zbr_dir_modern");
    private static final int MAX_BODY = 4096;
    private static final int REAUTH_MAX = 5;
    /** With external authentication every wrong try also counts at the directory (for example AD lockout): fewer. */
    private static final int REAUTH_MAX_EXTERNAL = 3;
    private final Map<String, Object[]> usageCache = new ConcurrentHashMap<>();
    private final Map<String, List<Long>> creates = new ConcurrentHashMap<>();

    /** At most 10 create attempts per account and hour (each one can cost a slow hash and a full push). */
    private boolean createRateOk(String id) {
        long now = System.currentTimeMillis();
        if (creates.size() > 20000) {
            creates.clear();
        }
        List<Long> l = creates.computeIfAbsent(id, k -> new ArrayList<>());
        synchronized (l) {
            l.removeIf(t -> now - t > 3_600_000L);
            if (l.size() >= 10) {
                return false;
            }
            l.add(now);
            return true;
        }
    }
    private static final java.util.concurrent.locks.ReentrantLock USAGE_SCAN = new java.util.concurrent.locks.ReentrantLock();

    /** Own sign-ins of the last 30 days from the small usage files, cached a minute per account. */
    private JSONObject usage(String id) throws Exception {
        Object[] c = usageCache.get(id);
        long now = System.currentTimeMillis();
        if (c != null && now - (Long) c[0] < 60_000L) {
            return (JSONObject) c[1];
        }
        if (!USAGE_SCAN.tryLock()) {
            return null; // another scan is running: the caller answers "busy" instead of queueing threads
        }
        try {
            c = usageCache.get(id); // re-check: it may have been filled while we waited
            if (c != null && System.currentTimeMillis() - (Long) c[0] < 60_000L) {
                return (JSONObject) c[1];
            }
            if (usageCache.size() > 5000) {
                usageCache.clear();
            }
            JSONObject r = new JSONObject().put("events", strip(Audit.usage(id, 30, 200)));
            usageCache.put(id, new Object[] { System.currentTimeMillis(), r });
            return r;
        } finally {
            USAGE_SCAN.unlock();
        }
    }

    private static int reauthMax(Account acct) {
        return isLocalAuth(acct) ? REAUTH_MAX : REAUTH_MAX_EXTERNAL;
    }

    /** Window of the re-auth limit: 15 minutes, one hour with external authentication (below common lockout policies). */
    private static long reauthWindow(Account acct) {
        return isLocalAuth(acct) ? REAUTH_WINDOW : 60 * 60_000L;
    }
    private static final long REAUTH_WINDOW = 15 * 60_000L;

    private final Map<String, List<Long>> reauthFails = new ConcurrentHashMap<>();
    private final Map<String, long[]> rate = new ConcurrentHashMap<>();
    private final Map<String, Boolean> inFlight = new ConcurrentHashMap<>();

    /**
     * Checks the Zimbra password. When Zimbra holds the password itself (salted SHA), it is compared directly, which
     * neither counts toward zimbraPasswordLockout nor writes a SOAP login failure. With external authentication (for
     * example AD) the normal authentication runs; a wrong password then counts as one failed login there, like any
     * other (documented; our own limit of 5 per 15 minutes keeps it far below usual lockout thresholds).
     */
    static boolean reauth(Account acct, String pw, String ip) {
        Complexity.Match local = Complexity.sameAsMailbox(acct, pw);
        if (local != Complexity.Match.UNKNOWN && isLocalAuth(acct)) {
            return local == Complexity.Match.SAME;
        }
        try {
            Map<String, Object> ctx = new java.util.HashMap<>();
            ctx.put(AuthContext.AC_ORIGINATING_CLIENT_IP, ip);
            ctx.put(AuthContext.AC_ACCOUNT_NAME_PASSEDIN, acct.getName());
            Provisioning.getInstance().authAccount(acct, pw, AuthContext.Protocol.soap, ctx);
            return true;
        } catch (com.zimbra.common.service.ServiceException e) {
            // Thrown after the password was verified: the user must change it, but it is the right password.
            return "account.CHANGE_PASSWORD".equals(e.getCode());
        } catch (Exception e) {
            return false;
        }
    }

    private static Account accountOf(String id) {
        try {
            return Provisioning.getInstance().getAccountById(id);
        } catch (Exception e) {
            return null;
        }
    }

    private static boolean isLocalAuth(Account acct) {
        if (acct == null) {
            return false;
        }
        try {
            com.zimbra.cs.account.Domain d = Provisioning.getInstance().getDomain(acct);
            String mech = d == null ? null : d.getAttr("zimbraAuthMech", null);
            return mech == null || mech.isEmpty() || "zimbra".equalsIgnoreCase(mech);
        } catch (Exception e) {
            return false;
        }
    }

    @Override
    public void doGet(HttpServletRequest req, HttpServletResponse resp) throws IOException, ServletException {
        resp.setHeader("Allow", "POST");
        Util.send(resp, 405, Util.err("method"));
    }

    /** Client address; for a call forwarded by another mailbox server of this installation, the one it passed on. */
    static String ip(HttpServletRequest req) {
        String f = Forward.forwardedIp(req);
        return f != null ? f : Util.clientIp(req);
    }

    @Override
    public void doPost(HttpServletRequest req, HttpServletResponse resp) throws IOException, ServletException {
        String ip = ip(req);
        AuthToken at;
        try {
            at = AuthProvider.getAuthToken(req, false);
        } catch (Exception e) {
            at = null;
        }
        if (!Session.good(at)) {
            Util.send(resp, 401, Util.err("session"));
            return;
        }
        if (at.isDelegatedAuth()) {
            if (DeniedLog.due(ip, DeniedLog.AUTH)) {
                Audit.local("user_denied", "warning", "reason", "delegated", "ip", ip);
            }
            Util.send(resp, 403, Util.err("delegated"));
            return;
        }
        String csrf = req.getHeader(CSRF_HEADER);
        if (!"1".equals(req.getHeader(MARKER_HEADER)) || csrf == null || !CsrfUtil.isValidCsrfToken(csrf, at)) {
            if (DeniedLog.due(ip, DeniedLog.AUTH)) {
                Audit.local("user_denied", "warning", "reason", "csrf", "ip", ip);
            }
            Util.send(resp, 403, Util.err("csrf"));
            return;
        }
        Provisioning prov = Provisioning.getInstance();
        Account acct;
        try {
            acct = prov.getAccountById(at.getAccountId());
        } catch (Exception e) {
            acct = null;
        }
        if (acct == null || !Provisioning.ACCOUNT_STATUS_ACTIVE.equals(acct.getAccountStatus(prov))) {
            if (DeniedLog.due(ip, DeniedLog.AUTH)) {
                Audit.local("user_denied", "warning", "reason", "account", "account", acct == null ? at.getAccountId() : acct.getName(), "ip", ip);
            }
            Util.send(resp, 403, Util.err("account"));
            return;
        }
        if (!zimletEnabled(acct)) {
            Util.send(resp, 403, Util.err("not_enabled"));
            return;
        }
        boolean push = Sync.isPushServer();
        String mail = acct.getName().toLowerCase(Locale.ROOT);
        JSONObject body;
        byte[] b;
        try {
            if (req.getContentLengthLong() > MAX_BODY) {
                Util.send(resp, 413, Util.err("body"));
                return;
            }
            b = Util.readLimited(req.getInputStream(), MAX_BODY);
            if (b == null) {
                Util.send(resp, 413, Util.err("body"));
                return;
            }
            String raw = new String(b, StandardCharsets.UTF_8).trim();
            if (!Util.depthOk(raw, Util.MAX_JSON_DEPTH)) {
                throw new IllegalArgumentException("nested too deeply");
            }
            body = raw.isEmpty() ? new JSONObject() : new JSONObject(raw);
        } catch (Exception | StackOverflowError e) {
            Util.send(resp, 400, Util.err("body"));
            return;
        }
        String action = body.optString("action", "info");
        if (!rateOk(acct.getId(), 60)) {
            Util.send(resp, 429, Util.err("rate"));
            return;
        }
        if (!push) {
            // Another mailbox server: the push server holds the passwords and checks the whole call again (SPEC 3.1).
            Forward.relay(req, resp, at, b, ip);
            return;
        }
        try {
            switch (action) {
                case "info":
                    Util.send(resp, 200, info(acct));
                    return;
                case "check":
                    check(acct, body, resp);
                    return;
                case "create":
                    if (!createRateOk(acct.getId())) {
                        Util.send(resp, 429, Util.err("rate"));
                        return;
                    }
                    create(acct, mail, ip, body, resp);
                    return;
                case "revoke":
                    revoke(acct, mail, ip, body, resp);
                    return;
                case "usage":
                    JSONObject u = usage(acct.getId());
                    Util.send(resp, u == null ? 429 : 200, u == null ? Util.err("busy") : u);
                    return;
                default:
                    Util.send(resp, 400, Util.err("action"));
            }
        } catch (Exception e) {
            com.zimbra.common.util.ZimbraLog.extensions.warn("%s: %s failed for %s: %s", JtZbrDirExtension.NAME,
                Util.logSafe(action), mail, e.toString());
            Util.send(resp, 500, Util.err("internal"));
        }
    }

    /** Only the fields a user may see about their own sign-ins. */
    private static JSONArray strip(JSONArray ev) throws Exception {
        JSONArray out = new JSONArray();
        for (int i = 0; i < ev.length(); i++) {
            JSONObject e = ev.getJSONObject(i);
            JSONObject o = new JSONObject().put("ts", e.optLong("ts")).put("event", e.optString("event"))
                .put("ip", e.optString("ip")).put("device", e.optString("device"));
            String ev1 = e.optString("event");
            if ("auth_fail".equals(ev1) || "directory_download_refused".equals(ev1) || "directory_downloaded".equals(ev1)) {
                String r = e.optString("reason");
                if (!r.isEmpty()) {
                    o.put("reason", r);
                }
            }
            if ("directory_downloaded".equals(ev1) && e.has("count")) {
                o.put("count", e.optLong("count"));
            }
            out.put(o);
        }
        return out;
    }

    private boolean rateOk(String key, int perMinute) {
        long now = System.currentTimeMillis();
        if (rate.size() > 20000) {
            rate.clear();
        }
        long[] w = rate.compute(key, (k, v) -> (v == null || now - v[0] >= 60_000) ? new long[] { now, 0 } : v);
        synchronized (w) {
            if (w[1] >= perMinute) {
                return false;
            }
            w[1]++;
            return true;
        }
    }

    static boolean zimletEnabled(Account acct) {
        for (String v : acct.getMultiAttr(Provisioning.A_zimbraZimletAvailableZimlets)) {
            for (String z : ZIMLETS) {
                if (v.equals(z) || v.equals("+" + z) || v.equals("!" + z)) {
                    return true;
                }
            }
        }
        return false;
    }

    /** In the last pushed owners (published, or sign-in only), and a hidden account only while that is still allowed (the
     *  setting may have been turned off since: the next push drops it, this answers at once). */
    private static boolean mayOwn(Account acct, Settings st) {
        return Sync.owners().containsKey(acct.getId()) && Sync.liveOwner(acct.getBooleanAttr("zimbraHideInGal", false), st.allowHidden());
    }

    private static volatile long trustedAt;
    private static volatile boolean trustedVal;

    /** {@link #trustedFresh}, worked out at most every 30 s (every zimlet start asks; the health copy is not small). */
    static boolean trustedCert(Settings st) {
        long now = System.currentTimeMillis();
        if (now - trustedAt > 30_000L) {
            trustedVal = trustedFresh(st);
            trustedAt = now;
        }
        return trustedVal;
    }

    /** The gateway's LDAPS certificate verifies against public roots, is valid now and covers the LDAPS host name. */
    static boolean trustedFresh(Settings st) {
        JSONObject h = State.getObject("health");
        if (h == null || !h.optBoolean("ldaps_trusted", false) || h.optBoolean("ldaps_self_signed", false)) {
            return false;
        }
        long na = h.optLong("ldaps_not_after", 0);
        if (na <= System.currentTimeMillis() / 1000) {
            return false;
        }
        String host = st.ldapsHost();
        JSONArray sans = h.optJSONArray("ldaps_sans");
        for (int i = 0; sans != null && i < sans.length(); i++) {
            if (nameMatches(sans.optString(i, ""), host)) {
                return true;
            }
        }
        return false;
    }

    /** RFC 6125 matching as mail programs do it: exact, or a wildcard for exactly one leftmost label. */
    static boolean nameMatches(String san, String host) {
        san = san.toLowerCase(Locale.ROOT);
        host = host.toLowerCase(Locale.ROOT);
        if (host.isEmpty() || san.isEmpty()) {
            return false;
        }
        if (san.startsWith("*.")) {
            int dot = host.indexOf('.');
            return dot > 0 && host.substring(dot + 1).equals(san.substring(2)) && san.substring(2).indexOf('.') > 0;
        }
        return san.equals(host);
    }

    private JSONObject info(Account acct) throws Exception {
        Settings st = Settings.get();
        JSONObject p = st.password();
        String domain = acct.getName().substring(acct.getName().indexOf('@') + 1).toLowerCase(Locale.ROOT);
        boolean published = mayOwn(acct, st);
        JSONObject setup = new JSONObject().put("host", st.ldapsHost()).put("port", st.ldapsPort()).put("base_dn", st.baseDn())
            .put("ssl", true).put("login", acct.getName())
            .put("min_alnum", st.minAlnum()).put("min_cjk", st.minCjk()); // shortest search term (setup tab tip, 0.8.0)
        // Whole address book downloads (Thunderbird: Offline > Download Now): on when the setting allows them and the
        // gateway took the setting (an older gateway without downloads keeps refusing them, Sync.pushConfig).
        if (st.allowDownload() && !Sync.downloadUnsupported()) {
            setup.put("download", true).put("download_per_day", st.downloadPerAccount())
                .put("download_interval_min", st.downloadIntervalMin());
        } else {
            setup.put("download", false);
        }
        // A certificate mail programs trust without a question (0.1.2): then the setup steps leave out the "security
        // exception" hints. Publicly trusted at the gateway, valid now, and naming the host the users are given.
        setup.put("trusted", trustedCert(st));
        long locked = lockedUntil(acct.getId());
        return new JSONObject()
            .put("account", acct.getName())
            .put("domain_published", st.domains().contains(domain))
            .put("published", published)
            // Hidden in the GAL but allowed to sign in: the zimlet says that nobody (the user included) finds the account.
            .put("signin_only", published && acct.getBooleanAttr("zimbraHideInGal", false))
            .put("creds", new JSONArray(Creds.list(acct.getId())))
            .put("policy", new JSONObject().put("min_length", p.getInt("min_length")).put("allow_custom", p.getBoolean("allow_custom"))
                .put("max_per_user", p.getInt("max_per_user")).put("expiry_days", p.getInt("expiry_days"))
                .put("mailbox_check", Complexity.sameAsMailbox(acct, "") != Complexity.Match.UNKNOWN))
            .put("setup", setup)
            .put("locked_until", locked)
            .put("version", JtZbrDirExtension.version());
    }

    private long lockedUntil(String id) {
        List<Long> f = reauthFails.get(id);
        if (f == null) {
            return 0;
        }
        synchronized (f) {
            long now = System.currentTimeMillis();
            Account a = accountOf(id);
            long w = reauthWindow(a);
            f.removeIf(t -> now - t > w);
            return f.size() >= reauthMax(a) ? f.get(0) + w : 0;
        }
    }

    private void check(Account acct, JSONObject body, HttpServletResponse resp) throws Exception {
        String pw = body.optString("password", "");
        // No mailbox-password comparison here: only at create, after the Zimbra password was confirmed.
        List<String> bad = Complexity.check(acct, pw, Settings.get().password().getInt("min_length"), false);
        Util.send(resp, 200, new JSONObject().put("failed", new JSONArray(bad)));
    }

    private void create(Account acct, String mail, String ip, JSONObject body, HttpServletResponse resp) throws Exception {
        Settings st = Settings.get();
        JSONObject pol = st.password();
        long locked = lockedUntil(acct.getId());
        if (locked > 0) {
            Util.send(resp, 429, new JSONObject().put("error", "locked").put("until", locked));
            return;
        }
        String rawDevice = body.optString("device", "");
        String device = Util.clean(rawDevice, Creds.MAX_DEVICE);
        // Refused, not silently changed: the user should see exactly the name that is stored.
        if (device.isEmpty() || Util.hasBadChar(rawDevice) || rawDevice.trim().codePointCount(0, rawDevice.trim().length()) > Creds.MAX_DEVICE) {
            Util.send(resp, 400, Util.err("device"));
            return;
        }
        String mode = body.optString("mode", "generated");
        if (!"generated".equals(mode) && !"custom".equals(mode)) {
            Util.send(resp, 400, Util.err("mode"));
            return;
        }
        if ("custom".equals(mode) && !pol.getBoolean("allow_custom")) {
            Util.send(resp, 403, Util.err("custom_not_allowed"));
            return;
        }
        if (!mayOwn(acct, st)) {
            Util.send(resp, 409, Util.err("not_published"));
            return;
        }
        if (Creds.count(acct.getId()) >= pol.getInt("max_per_user")) {
            Util.send(resp, 409, Util.err("too_many"));
            return;
        }
        // Re-authentication (SPEC 7.3). The attempt is counted before the check and only one check per account runs
        // at a time, so parallel requests cannot get more than REAUTH_MAX guesses in.
        String zpw = body.optString("zimbra_password", "");
        List<Long> f = reauthFails.computeIfAbsent(acct.getId(), k -> new ArrayList<>());
        long attempt = System.currentTimeMillis();
        synchronized (f) {
            long now = System.currentTimeMillis();
            long w = reauthWindow(acct);
            f.removeIf(t -> now - t > w);
            if (f.size() >= reauthMax(acct)) {
                Util.send(resp, 429, new JSONObject().put("error", "locked").put("until", f.get(0) + w));
                return;
            }
            if (inFlight.putIfAbsent(acct.getId(), Boolean.TRUE) != null) {
                Util.send(resp, 429, Util.err("busy"));
                return;
            }
            f.add(attempt);
        }
        boolean ok;
        try {
            ok = !zpw.isEmpty() && zpw.length() <= 256 && reauth(acct, zpw, ip);
        } finally {
            inFlight.remove(acct.getId());
        }
        if (!ok) {
            int n;
            synchronized (f) {
                n = f.size();
            }
            Audit.local("reauth_failed", "warning", "account", mail, "ip", ip, "count", String.valueOf(n));
            if (n >= reauthMax(acct)) {
                Audit.local("reauth_locked", "warning", "account", mail, "ip", ip);
            }
            Util.send(resp, 403, Util.err("reauth"));
            return;
        }
        synchronized (f) {
            f.remove(Long.valueOf(attempt));
        }
        String pw;
        boolean custom = "custom".equals(mode);
        if (custom) {
            pw = body.optString("password", "");
            List<String> bad = Complexity.check(acct, pw, pol.getInt("min_length"));
            if (pw.equals(zpw) && !bad.contains("same_as_mailbox")) {
                bad.add("same_as_mailbox");
            }
            if (!bad.isEmpty()) {
                Audit.local("cred_complexity_failed", "info", "account", mail, "rules", String.join(",", bad));
                Util.send(resp, 400, new JSONObject().put("error", "complexity").put("failed", new JSONArray(bad)));
                return;
            }
        } else {
            pw = Creds.generate();
        }
        String id = Creds.create(acct.getId(), mail, device, pw, custom, pol.getInt("expiry_days"), ip, pol.getInt("max_per_user"));
        if (id == null) {
            Util.send(resp, 409, Util.err("too_many"));
            return;
        }
        Stats.inc("cred_created", 1);
        Audit.local("cred_created", "info", "account", mail, "method", mode, "device", device, "cred", id, "ip", ip,
            "expiry_days", String.valueOf(pol.getInt("expiry_days")));
        Notifier.credCreated(acct.getId(), device, ip);
        String pushErr = Sync.pushCredsQuick();
        JSONObject out = new JSONObject().put("id", id).put("pushed", pushErr == null);
        if (!custom) {
            out.put("password", pw);
        }
        Util.send(resp, 200, out);
    }

    private void revoke(Account acct, String mail, String ip, JSONObject body, HttpServletResponse resp) throws Exception {
        String id = body.optString("id", "");
        if (!id.matches("^[0-9a-f]{32}$")) {
            Util.send(resp, 400, Util.err("id"));
            return;
        }
        JSONObject gone = Creds.revoke(id, acct.getId(), "user", "user");
        if (gone == null) {
            Util.send(resp, 404, Util.err("not_found"));
            return;
        }
        Stats.inc("cred_revoked", 1);
        Audit.local("cred_revoked", "info", "account", mail, "device", gone.optString("device"), "cred", id, "by", "user", "ip", ip);
        String pushErr = Sync.pushCredsQuick();
        Util.send(resp, 200, new JSONObject().put("ok", true).put("pushed", pushErr == null));
    }
}
