package io.github.jasoncheng7115.zbrsso;

import java.text.ParseException;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import com.zimbra.common.account.Key;
import com.zimbra.common.account.ZAttrProvisioning;
import com.zimbra.common.service.ServiceException;
import com.zimbra.common.util.ZimbraLog;
import com.zimbra.cs.account.Account;
import com.zimbra.cs.account.Domain;
import com.zimbra.cs.account.NamedEntry;
import com.zimbra.cs.account.Provisioning;
import com.zimbra.cs.account.SearchAccountsOptions;
import com.zimbra.cs.account.ldap.LdapProvisioning;
import com.zimbra.cs.ephemeral.EphemeralStore;
import com.zimbra.cs.ephemeral.LdapEphemeralStore;
import com.zimbra.cs.ldap.ZLdapFilterFactory.FilterId;

import io.github.jasoncheng7115.zbrsso.Provider.Refused;
import io.github.jasoncheng7115.zbrsso.lib.nimbus.jwt.JWTClaimsSet;

/**
 * Which account belongs to a person at the identity provider. Stored on the account in zimbraForeignPrincipal, which
 * users cannot change. A mail address at the provider can change hands, so it never decides, except once for the first link
 * when the administrator allows that.
 */
final class Link {

    private static final String ATTR = ZAttrProvisioning.A_zimbraForeignPrincipal;
    private static final String PERSON = "jtsso1:";
    private static final String LAST = "jtsso-login:";
    /** In place of a person: nobody, until an administrator links or releases the account. */
    private static final String BLOCKED = PERSON + "-";

    private Link() {
    }

    /**
     * One value for mail domain, provider and person. A digest: fixed length, and nothing personal in the directory. With the
     * domain in it, the provider of one domain cannot take a person's place in another.
     */
    static String person(DomainSettings s, String subject) {
        return PERSON + Rand.sha256(s.domain + "\n" + s.issuer + "\n" + s.subjectKey() + "\n" + subject);
    }

    static String subject(DomainSettings s, JWTClaimsSet c) throws Refused {
        try {
            String v = c.getStringClaim(s.subjectKey());
            if (v == null || v.isEmpty() || v.length() > 255) {
                throw new Refused("no_subject");
            }
            return v;
        } catch (ParseException e) {
            throw new Refused("no_subject", e);
        }
    }

    static boolean isLinked(Account a) {
        return value(a, PERSON) != null && !isBlocked(a);
    }

    static boolean isBlocked(Account a) {
        return isLinkedTo(a, BLOCKED);
    }

    static boolean isLinkedTo(Account a, String person) {
        return Arrays.asList(a.getMultiAttr(ATTR)).contains(person);
    }

    private static String value(Account a, String prefix) {
        for (String v : a.getMultiAttr(ATTR)) {
            if (v.startsWith(prefix)) {
                return v;
            }
        }
        return null;
    }

    /** @return the account this person may open. {@code store}: false for a test, which must not link anything. */
    static Account find(DomainSettings s, JWTClaimsSet c, boolean store) throws Refused, ServiceException {
        String person = person(s, subject(s, c));
        Account a = holder(person);
        if (a == null) {
            a = first(s, c, person, store);
        }
        check(s, a);
        return a;
    }

    /** @return the account linked to this person, or null. */
    static Account holder(String person) throws ServiceException {
        Provisioning prov = Provisioning.getInstance();
        Account a = prov.getAccountByForeignPrincipal(person);
        if (a == null) {
            return null;
        }
        prov.reload(a);
        if (isLinkedTo(a, person)) {
            return a;
        }
        // the core remembers an account by this value even after it was taken away: ask the directory itself
        SearchAccountsOptions o = new SearchAccountsOptions();
        o.setIncludeType(SearchAccountsOptions.IncludeType.ACCOUNTS_ONLY);
        o.setFilterString(FilterId.ADMIN_SEARCH, "(" + ATTR + "=" + person + ")");
        for (NamedEntry e : prov.searchDirectory(o)) {
            if (e instanceof Account && isLinkedTo((Account) e, person)) {
                return (Account) e;
            }
        }
        return null;
    }

    /** The account must be one of this domain, of a person, and not an administrator's. */
    private static void check(DomainSettings s, Account a) throws Refused, ServiceException {
        if (!s.domain.equalsIgnoreCase(a.getDomainName())) {
            throw new Refused("other_domain");
        }
        if (isAdmin(a)) {
            throw new Refused("administrator");
        }
        if (a.isIsSystemAccount() || a.isIsSystemResource() || a.isIsExternalVirtualAccount() || a.isCalendarResource()) {
            throw new Refused("not_a_person");
        }
        if (isBlocked(a)) {
            throw new Refused("blocked");
        }
        if (Arrays.stream(a.getMultiAttr(ATTR)).filter(v -> v.startsWith(PERSON)).count() > 1) {
            throw new Refused("linked_to_other");   // two at the same moment on two servers: an administrator has to look
        }
    }

    static boolean isAdmin(Account a) {
        return a.isIsAdminAccount() || a.isIsDelegatedAdminAccount()
                || a.getBooleanAttr(ZAttrProvisioning.A_zimbraIsDomainAdminAccount, false);
    }

    private static synchronized Account first(DomainSettings s, JWTClaimsSet c, String person, boolean store)
            throws Refused, ServiceException {
        String address = firstAddress(s, c);
        if (address == null) {
            throw new Refused("not_linked");
        }
        int at = address.lastIndexOf('@');
        if (!address.substring(at + 1).equals(s.domain)) {
            throw new Refused("other_domain");
        }
        Provisioning prov = Provisioning.getInstance();
        Account a = prov.get(Key.AccountBy.name, address);
        if (a == null) {
            throw new Refused("no_account");
        }
        prov.reload(a);
        check(s, a);
        if (isLinkedTo(a, person)) {
            return a;
        }
        if (isLinked(a)) {   // to somebody else at the provider: only an administrator may change that
            throw new Refused("linked_to_other");
        }
        if (store) {
            set(a, person);
            Log.event("account linked at the first login (" + s.firstLink + ")", a);
        }
        return a;
    }

    /** @return the address that finds the account the first time, or null when the settings do not allow it. */
    static String firstAddress(DomainSettings s, JWTClaimsSet c) throws Refused {
        try {
            String v = null;
            if (s.firstLink == DomainSettings.FirstLink.email) {
                if (!Boolean.TRUE.equals(c.getClaim("email_verified"))) {
                    throw new Refused("email_not_verified");
                }
                v = c.getStringClaim("email");
            } else if (s.firstLink == DomainSettings.FirstLink.upn) {
                v = c.getStringClaim("preferred_username");
            }
            v = v == null ? null : v.trim().toLowerCase(Locale.ROOT);
            return v == null || v.indexOf('@') < 1 || v.length() > 255 ? null : v;
        } catch (ParseException e) {
            throw new Refused("token_content", e);
        }
    }

    /** Links the account to this person only. */
    static void set(Account a, String person) throws ServiceException {
        change(a, PERSON, person);
    }

    /** @param value null takes the old one away. */
    private static void change(Account a, String prefix, String value) throws ServiceException {
        Map<String, Object> m = new HashMap<>();
        String[] old = Arrays.stream(a.getMultiAttr(ATTR)).filter(v -> v.startsWith(prefix) && !v.equals(value)).toArray(String[]::new);
        if (old.length > 0) {
            m.put("-" + ATTR, old);
        }
        if (value != null && !isLinkedTo(a, value)) {
            m.put("+" + ATTR, value);
        }
        if (!m.isEmpty()) {
            Provisioning.getInstance().modifyAttrs(a, m, false);
        }
    }

    /** The day counts for the application codes; one write a day at most. */
    static void noteLogin(Account a) throws ServiceException {
        change(a, LAST, LAST + TimeUnit.MILLISECONDS.toDays(System.currentTimeMillis()));
    }

    /** @return full days since the last login through the provider, or -1 when there was none. */
    static long daysSinceLogin(Account a) {
        String v = value(a, LAST);
        try {
            return v == null ? -1
                    : Math.max(0, TimeUnit.MILLISECONDS.toDays(System.currentTimeMillis()) - Long.parseLong(v.substring(LAST.length())));
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    /**
     * No link, no application codes, no sessions.
     *
     * @param block true: this account cannot be linked by a login either; false: as if it had never been linked.
     */
    static void remove(Account a, boolean block) throws ServiceException {
        Provisioning.getInstance().reload(a);
        change(a, PERSON, block ? BLOCKED : null);
        change(a, LAST, null);
        AppCodes.removeAll(a);
        endSessions(a);
    }

    /**
     * For a provider that gives people new ids: every account of the domain can be linked again by its next login.
     * Blocked accounts stay blocked. Application codes stay and work again after that login.
     *
     * @return how many
     */
    static int releaseAll(Domain d) throws ServiceException {
        SearchAccountsOptions o = new SearchAccountsOptions(d);
        o.setIncludeType(SearchAccountsOptions.IncludeType.ACCOUNTS_ONLY);
        o.setFilterString(FilterId.ADMIN_SEARCH, "(" + ATTR + "=" + PERSON + "*)");
        int n = 0;
        for (NamedEntry e : Provisioning.getInstance().searchDirectory(o)) {
            if (e instanceof Account && isLinked((Account) e)) {
                change((Account) e, PERSON, null);
                n++;
            }
        }
        return n;
    }

    static void endSessions(Account a) throws ServiceException {
        Map<String, Object> m = new HashMap<>();
        m.put(ZAttrProvisioning.A_zimbraAuthTokenValidityValue,
                Integer.toString((a.getAuthTokenValidityValue() % 1_000_000) + 1));
        Provisioning.getInstance().modifyAttrs(a, m, false);
        forgetSessions(a);
    }

    /**
     * Forgets every session of the account. The validity value alone is not enough: some of Zimbra's pages look only at
     * whether a session is registered. With sessions kept outside LDAP their list cannot be read; the value still counts.
     */
    private static void forgetSessions(Account a) throws ServiceException {
        Provisioning prov = Provisioning.getInstance();
        if (prov instanceof LdapProvisioning && EphemeralStore.getFactory().getStore() instanceof LdapEphemeralStore) {
            try {
                forgetInLdap((LdapProvisioning) prov, a);
            } catch (ServiceException e) {   // one of them has just run out: LDAP takes the change as a whole or not at all
                ZimbraLog.account.debug("sessions changed meanwhile", e);
                forgetInLdap((LdapProvisioning) prov, a);
            }
        }
    }

    private static void forgetInLdap(LdapProvisioning prov, Account a) throws ServiceException {
        prov.reload(a);
        String[] all = a.getMultiAttr(ZAttrProvisioning.A_zimbraAuthTokens, false, true);   // the values as they are in LDAP
        if (all.length > 0) {
            Map<String, Object> m = new HashMap<>();
            m.put("-" + ZAttrProvisioning.A_zimbraAuthTokens, all);
            prov.modifyEphemeralAttrsInLdap(a, m);
        }
    }
}
