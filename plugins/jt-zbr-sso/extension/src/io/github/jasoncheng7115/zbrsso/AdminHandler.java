package io.github.jasoncheng7115.zbrsso;

import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import com.zimbra.common.account.Key;
import com.zimbra.common.account.ZAttrProvisioning;
import com.zimbra.common.service.ServiceException;
import com.zimbra.common.util.ZimbraLog;
import com.zimbra.cs.account.Account;
import com.zimbra.cs.account.AccountServiceException;
import com.zimbra.cs.account.AuthToken;
import com.zimbra.cs.account.Domain;
import com.zimbra.cs.account.NamedEntry;
import com.zimbra.cs.account.Provisioning;
import com.zimbra.cs.account.SearchAccountsOptions;
import com.zimbra.cs.extension.ExtensionHttpHandler;
import com.zimbra.cs.ldap.LdapUtil;
import com.zimbra.cs.ldap.ZLdapFilterFactory.FilterId;

/**
 * POST /service/extension/jt-zbr-sso-admin   body: {"action": ..., ...}   (admin port, global administrators only: the
 * address of a provider makes this server send requests, and it decides who gets into which mailbox)
 *
 *   status                           this server and all mail domains with their settings; never the client secret
 *   save {"domain", "settings"}      an empty client_secret keeps the stored one
 *   test {"domain"}                  a one-time address for a test login
 *   mode {"domain", "mode"}          off, optional, required; "required" only after a test login
 *   remove {"domain"}
 *   users {"domain", "q"}            accounts of a domain and their link
 *   link {"id", "subject"}           links an account to a person at the provider
 *   unlink {"id"}                    removes the link and all application codes, and ends the sessions
 *   block {"id"}                     the same, and a login cannot link the account again
 */
public final class AdminHandler extends ExtensionHttpHandler {

    static final int MAX_USERS = 200;
    private static final long TICKET_MS = 10 * 60_000L;
    private static final String MECH = ZAttrProvisioning.A_zimbraAuthMech;
    private static final String MECH_ADMIN = ZAttrProvisioning.A_zimbraAuthMechAdmin;
    private static final String FALLBACK = ZAttrProvisioning.A_zimbraAuthFallbackToLocal;
    private static final String LOGIN_URL = ZAttrProvisioning.A_zimbraWebClientLoginURL;
    private static final String LOGOUT_URL = ZAttrProvisioning.A_zimbraWebClientLogoutURL;
    /** Fields of the form. mode, tested and before are not among them. */
    private static final String[] FIELDS = {"issuer", "client_id", "client_secret", "base_url", "subject_claim", "first_link",
        "codes_days", "old_password_until", "local", "ca", "protocol", "saml_url", "saml_certs", "mail_attribute", "logout_url", "saml_signed"};
    private static final Object CHANGE = new Object();

    @Override
    public String getPath() {
        return "/" + JtZbrSsoExtension.PRODUCT + "-admin";
    }

    @Override
    public void doPost(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        try {
            Provisioning prov = Provisioning.getInstance();
            if (req.getLocalPort() != prov.getLocalServer().getAdminPort()) {
                throw new Http.Reject(404, "not_found");
            }
            AuthToken at = Http.session(req, true);
            Account admin = at.getAccount();
            if (!at.isAdmin() || !admin.isIsAdminAccount()) {
                throw new Http.Reject(403, "global_admin_only");
            }
            JSONObject in = Http.readJson(req, 128 * 1024);
            JSONObject out = act(prov, in, admin);
            if ("mode".equals(in.optString("action")) || "save".equals(in.optString("action"))) {
                out.put("page_fresh", LoginPageCache.forget(req.getServletContext()));
            }
            Http.send(resp, 200, out);
        } catch (Http.Reject r) {
            Http.error(resp, r.status, r.code);
        } catch (DomainSettings.Bad e) {
            Http.error(resp, 400, "field_" + e.getMessage());
        } catch (Exception e) {
            ZimbraLog.extensions.warn("%s: admin request failed", JtZbrSsoExtension.PRODUCT, e);
            Http.error(resp, 500, "internal");
        }
    }

    private static JSONObject act(Provisioning prov, JSONObject in, Account admin) throws Exception {
        String action = in.optString("action", "");
        switch (action) {
            case "status":
                return status(prov);
            case "users":
                return users(prov, settings(in), in.optString("q", ""));
            case "link": {
                Account a = account(prov, in);
                link(prov, a, in.optString("subject", "").trim());
                log(admin, "account " + a.getName() + " linked");
                return user(a);
            }
            case "block":
            case "unlink": {
                Account a = account(prov, in);
                Link.remove(a, action.equals("block"));
                log(admin, "account " + a.getName() + ": " + action + ", application codes and sessions removed");
                return user(a);
            }
            case "test": {
                DomainSettings s = settings(in);
                synchronized (CHANGE) {
                    s = settings(in);
                    s = allow(prov, s, s.next() == null ? s : s.next());
                }
                s = s.next() == null ? s : s.next();
                String t = Settings.seal("test", new JSONObject().put("d", s.domain).put("f", s.fingerprint())
                        .put("exp", System.currentTimeMillis() + TICKET_MS));
                return new JSONObject().put("address", s.address("login?d=" + s.domain + "&t=" + t));
            }
            default:
        }
        synchronized (CHANGE) {
            switch (action) {
                case "save":
                    save(prov, in);
                    log(admin, "settings saved, domain=" + in.optString("domain"));
                    break;
                case "mode": {
                    DomainSettings s = settings(in);
                    if (!"off".equals(in.optString("mode"))) {   // switching off works whatever else is wrong
                        s = allow(prov, s, s);
                    }
                    mode(prov, s, in.optString("mode", ""));
                    log(admin, "domain " + s.domain + " set to " + in.optString("mode", ""));
                    break;
                }
                case "discard": {
                    DomainSettings s = settings(in);
                    keep(domain(prov, s.domain), s.with(new JSONObject().put("draft", JSONObject.NULL)));
                    log(admin, "waiting changes dropped, domain=" + s.domain);
                    break;
                }
                case "release": {
                    DomainSettings s = settings(in);
                    int n = Link.releaseAll(domain(prov, s.domain));
                    log(admin, n + " links released, domain=" + s.domain);
                    return status(prov).put("released", n);
                }
                case "remove": {
                    DomainSettings s = settings(in);
                    Domain d = prov.get(Key.DomainBy.name, s.domain);
                    if (d != null) {   // else the domain was deleted or has a new name, and only the settings are left
                        if (s.mode == DomainSettings.Mode.required || isOurs(d)) {
                            throw new Http.Reject(409, "still_required");
                        }
                        Referers.fit(d, null, s.referers);
                    }
                    try {
                        Settings.put(s.domain, null);
                    } catch (IOException | RuntimeException e) {
                        if (d != null) {
                            Referers.fit(d, s, s.referers);
                        }
                        throw e;
                    }
                    log(admin, "settings removed, domain=" + s.domain);
                    break;
                }
                default:
                    throw new Http.Reject(400, "action");
            }
        }
        return status(prov);
    }

    private static void log(Account admin, String what) {
        ZimbraLog.security.info("%s: %s, admin=%s", JtZbrSsoExtension.PRODUCT, what, admin.getName());
    }

    private static DomainSettings settings(JSONObject in) throws Http.Reject {
        DomainSettings s = Settings.of(in.optString("domain", ""));
        if (s == null) {
            throw new Http.Reject(404, "domain");
        }
        return s;
    }

    private static Domain domain(Provisioning prov, String name) throws ServiceException, Http.Reject {
        Domain d = prov.get(Key.DomainBy.name, name);
        if (d == null || !d.isLocal()) {
            throw new Http.Reject(404, "domain");
        }
        return d;
    }

    private static JSONObject status(Provisioning prov) throws ServiceException, JSONException {
        JSONArray list = new JSONArray();
        Set<String> gone = new TreeSet<>();
        for (DomainSettings s : Settings.all()) {
            gone.add(s.domain);
        }
        for (Domain d : prov.getAllDomains()) {
            gone.remove(d.getName());
            if (!d.isLocal()) {
                continue;   // an alias domain: its people belong to the real one
            }
            DomainSettings s = Settings.of(d.getName());
            JSONObject o = new JSONObject().put("name", d.getName()).put("mech", d.getAuthMech())
                    .put("host", d.getAttr(ZAttrProvisioning.A_zimbraPublicServiceHostname, ""));
            if (s != null) {
                DomainSettings form = s.next() == null ? s : s.next();
                JSONObject v = form.toJson();
                v.remove("client_secret");
                v.remove("saml_key");
                v.remove("before");
                v.remove("tested");
                v.remove("draft");
                v.remove("referers");
                o.put("settings", v).put("mode", s.mode.name()).put("tested", s.isTested()).put("draft", s.next() != null)
                        .put("callback", Provider.callback(form)).put("bye", form.address("bye"))
                        .put("entity", Saml.ownName(form)).put("answer", Saml.answerAddress(form)).put("backchannel", form.address("backchannel") + "?d=" + d.getName());
            }
            list.put(o);
        }
        for (String name : gone) {
            list.put(new JSONObject().put("name", name).put("gone", true));
        }
        return new JSONObject().put("version", JtZbrSsoExtension.version()).put("server", prov.getLocalServer().getName())
                .put("servers", prov.getAllServers(Provisioning.SERVICE_MAILBOX).size())
                .put("problems", new JSONArray(Health.problems())).put("domains", list);
    }

    private static void save(Provisioning prov, JSONObject in) throws Exception {
        String name = in.optString("domain", "").toLowerCase(Locale.ROOT);
        Domain d = domain(prov, name);
        JSONObject form = in.getJSONObject("settings");
        JSONObject changes = new JSONObject();
        for (String f : FIELDS) {
            if (form.has(f) && !(f.equals("client_secret") && form.optString(f).isEmpty())) {
                Object v = form.get(f);
                changes.put(f, v instanceof String ? ((String) v).trim() : v);
            }
        }
        String metadata = form.optString("metadata", "").trim();
        if (!metadata.isEmpty()) {
            JSONObject read = Saml.fromMetadata(metadata);
            for (String k : new String[] {"issuer", "saml_url", "saml_certs"}) {
                changes.put(k, read.getString(k));
            }
        }
        DomainSettings old = Settings.of(name);
        DomainSettings s;
        try {
            DomainSettings from = old == null ? new DomainSettings(name, new JSONObject()) : old.next() == null ? old : old.next();
            s = from.with(changes);
        } catch (JSONException e) {
            throw new Http.Reject(400, "body");
        }
        s.check();
        if (s.saml && s.samlKey.isEmpty()) {
            JSONObject key = OwnKey.make();
            for (String k : new String[] {"saml_key", "saml_own_cert"}) {
                changes.put(k, key.getString(k));
            }
            s = s.with(key);
        }
        if (old != null && old.mode != DomainSettings.Mode.off && !s.fingerprint().equals(old.fingerprint())) {
            for (String k : DomainSettings.CONNECTION) {   // people are logging in with the old ones: the new ones wait
                changes.remove(k);
            }
            for (String k : DomainSettings.WITH_IT) {
                changes.remove(k);
            }
            s = old.with(changes).waiting(s);
        }
        keep(d, s);
    }

    /** jt-zbr-sso-undo, or an administrator, may have taken the host away. */
    private static DomainSettings allow(Provisioning prov, DomainSettings s, DomainSettings wanted) throws Exception {
        if (!wanted.saml) {
            return s;
        }
        Domain d = domain(prov, s.domain);
        if (!Referers.usable(prov, d, wanted)) {
            throw new Http.Reject(409, "saml_virtual_host");
        }
        return keep(d, s);
    }

    /** Stores the settings. For SAML the host of the provider has to be allowed to send us a form: both or none. */
    private static DomainSettings keep(Domain d, DomainSettings s) throws IOException, ServiceException, JSONException {
        List<String> added = Referers.fit(d, s, s.referers);
        DomainSettings now = s.with(new JSONObject().put("referers", new JSONArray(added)));
        try {
            Settings.put(s.domain, now);
        } catch (IOException | RuntimeException e) {
            Referers.fit(d, Settings.of(s.domain), added);
            throw e;
        }
        return now;
    }

    /**
     * After a test login: these settings may be switched on. Ones that were waiting are in use from now on.
     *
     * @return false when they are not the stored ones any more
     */
    static boolean tested(DomainSettings with) throws IOException, ServiceException, JSONException {
        synchronized (CHANGE) {
            DomainSettings now = Settings.of(with.domain);
            DomainSettings s = Settings.of(with.domain, with.fingerprint());
            if (now == null || s == null) {
                return false;
            }
            Map<String, Object> m = new HashMap<>();
            if (s.mode == DomainSettings.Mode.required && !s.baseUrl.equals(now.baseUrl)) {
                addresses(s, m);
            }
            DomainSettings good = s.with(new JSONObject().put("tested", s.fingerprint()));
            store(now, good, m);
            Domain d = Provisioning.getInstance().get(Key.DomainBy.name, s.domain);
            if (!good.referers.isEmpty() && d != null) {
                keep(d, good);   // the host of the provider before is not needed any more
            }
            return true;
        }
    }

    /** Settings and the domain in LDAP: both or none. */
    private static void store(DomainSettings old, DomainSettings s, Map<String, Object> m) throws IOException, ServiceException {
        Settings.put(s.domain, s);   // first: the gate refuses a domain without settings
        if (m.isEmpty()) {
            return;
        }
        Provisioning prov = Provisioning.getInstance();
        try {
            prov.modifyAttrs(prov.get(Key.DomainBy.name, s.domain), m, true);
        } catch (ServiceException | RuntimeException e) {
            Settings.put(old.domain, old);
            throw e;
        }
    }

    private static boolean isOurs(Domain d) {
        return JtZbrSsoExtension.MECH.equals(d.getAuthMech());
    }

    private static void addresses(DomainSettings s, Map<String, Object> m) {
        m.put(LOGIN_URL, s.address("login?d=" + s.domain));
        m.put(LOGOUT_URL, s.address("logout?d=" + s.domain));
    }

    private static void mode(Provisioning prov, DomainSettings s, String to) throws Exception {
        DomainSettings.Mode mode;
        try {
            mode = DomainSettings.Mode.valueOf(to);
        } catch (IllegalArgumentException e) {
            throw new Http.Reject(400, "mode");
        }
        Domain d = domain(prov, s.domain);
        if (mode == s.mode && (mode == DomainSettings.Mode.required) == isOurs(d)) {
            return;
        }
        if (mode != DomainSettings.Mode.off && !s.isTested()) {
            throw new Http.Reject(409, "not_tested");
        }
        JSONObject changes = new JSONObject().put("mode", to);
        Map<String, Object> m = new HashMap<>();
        if (mode == DomainSettings.Mode.required) {
            if (!isOurs(d)) {
                String mech = d.getAuthMech() == null ? "zimbra" : d.getAuthMech();
                if (!mech.equals("zimbra") && !mech.equals("ldap") && !mech.equals("ad")) {
                    throw new Http.Reject(409, "other_mech");
                }
                JSONObject before = new JSONObject();
                for (String k : new String[] {MECH, MECH_ADMIN, FALLBACK, LOGIN_URL, LOGOUT_URL}) {
                    String v = d.getAttr(k, false);
                    before.put(k, v == null ? "" : v);
                }
                changes.put("before", before);
                if (d.getAuthMechAdmin() == null) {   // administrators keep the check the domain has now
                    m.put(MECH_ADMIN, mech);
                }
            }
            m.put(MECH, JtZbrSsoExtension.MECH);
            m.put(FALLBACK, "FALSE");
            addresses(s, m);
            store(s, s.with(changes), m);
            return;
        }
        if (s.mode == DomainSettings.Mode.required || isOurs(d)) {
            if (s.before.isEmpty()) {   // lost: the check of the administrators is the one the domain had
                String admins = d.getAuthMechAdmin();
                m.put(MECH, "ldap".equals(admins) || "ad".equals(admins) ? admins : "zimbra");
                m.put(LOGIN_URL, "");
                m.put(LOGOUT_URL, "");
            } else {
                m.putAll(s.before);
                if ("".equals(m.get(MECH))) {
                    m.put(MECH, "zimbra");
                }
            }
            prov.modifyAttrs(d, m, true);
            changes.put("before", new JSONObject());
        }
        Settings.put(s.domain, s.with(changes));
    }

    private static Account account(Provisioning prov, JSONObject in) throws ServiceException, Http.Reject {
        Account a = prov.get(Key.AccountBy.id, in.optString("id", ""));
        if (a == null) {
            throw new Http.Reject(404, "account");
        }
        return a;
    }

    private static void link(Provisioning prov, Account a, String subject) throws ServiceException, Http.Reject {
        DomainSettings s = Settings.of(a.getDomainName());
        if (s == null) {
            throw new Http.Reject(404, "domain");
        }
        if (subject.isEmpty() || subject.length() > 255) {
            throw new Http.Reject(400, "subject");
        }
        if (Link.isAdmin(a)) {
            throw new Http.Reject(409, "administrator");
        }
        String person = Link.person(s, subject);
        Account has = Link.holder(person);
        if (has != null && !has.getId().equals(a.getId())) {
            throw new Http.Reject(409, "subject_used");
        }
        prov.reload(a);
        if (Link.isLinked(a) && !Link.isLinkedTo(a, person)) {
            Link.remove(a, false);   // another person from now on: nothing of the old one stays
        }
        Link.set(a, person);
    }

    private static JSONObject users(Provisioning prov, DomainSettings s, String text) throws ServiceException, JSONException, Http.Reject {
        String q = text.trim().toLowerCase(Locale.ROOT);
        q = q.length() > 100 ? q.substring(0, 100) : q;
        StringBuilder f = new StringBuilder("(&(!(zimbraIsSystemAccount=TRUE))(!(zimbraIsSystemResource=TRUE))");
        if (!q.isEmpty()) {
            String e = LdapUtil.escapeSearchFilterArg(q);
            f.append("(|(mail=*").append(e).append("*)(uid=*").append(e).append("*)(displayName=*").append(e).append("*))");
        }
        SearchAccountsOptions o = new SearchAccountsOptions(domain(prov, s.domain));
        o.setIncludeType(SearchAccountsOptions.IncludeType.ACCOUNTS_ONLY);
        o.setFilterString(FilterId.ADMIN_SEARCH, f.append(')').toString());
        o.setMaxResults(MAX_USERS);
        JSONArray list = new JSONArray();
        boolean more = false;
        try {
            List<NamedEntry> found = prov.searchDirectory(o);
            for (NamedEntry e : found) {
                if (e instanceof Account) {
                    list.put(user((Account) e));
                }
            }
        } catch (AccountServiceException e) {
            if (!AccountServiceException.TOO_MANY_SEARCH_RESULTS.equals(e.getCode())) {
                throw e;
            }
            more = true;
        }
        return new JSONObject().put("users", list).put("tooMany", more);
    }

    private static JSONObject user(Account a) throws JSONException {
        DomainSettings s = Settings.of(a.getDomainName());
        return new JSONObject().put("id", a.getId()).put("name", a.getName()).put("display", a.getAttr("displayName", ""))
                .put("linked", Link.isLinked(a)).put("blocked", Link.isBlocked(a)).put("days", Link.daysSinceLogin(a)).put("codes", AppCodes.all(a).size())
                .put("admin", Link.isAdmin(a)).put("local", s != null && PasswordGate.keepsPassword(s, a));
    }
}
