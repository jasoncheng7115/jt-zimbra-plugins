package io.github.jasoncheng7115.zbr2fa;

import java.util.Locale;
import java.util.Map;
import java.util.Set;

import javax.servlet.http.HttpServletRequest;

import com.unboundid.ldap.sdk.LDAPException;
import com.zimbra.common.account.Key;
import com.zimbra.common.account.ZAttrProvisioning;
import com.zimbra.common.service.ServiceException;
import com.zimbra.common.util.RemoteIP;
import com.zimbra.common.util.ZimbraLog;
import com.zimbra.cs.account.Account;
import com.zimbra.cs.account.AccountServiceException.AuthFailedServiceException;
import com.zimbra.cs.account.Domain;
import com.zimbra.cs.account.Provisioning;
import com.zimbra.cs.listeners.AuthListener;
import com.zimbra.cs.listeners.ListenerUtil.Priority;
import com.zimbra.cs.servlet.ZimbraInvalidLoginFilter;
import com.zimbra.cs.servlet.ZimbraServlet;
import com.zimbra.soap.SoapEngine;

/**
 * Domains whose passwords an external directory checks (zimbraAuthMech "ldap" and "ad", for example Active Directory).
 *
 * When the directory does not answer, Zimbra refuses the login as it does for a wrong password. On the pages a person
 * sees, that is the wrong message: here it becomes "not available". Nobody gets in either way.
 */
final class Directory extends AuthListener {

    /** A login that a person makes. */
    interface Login<T> {
        T run() throws ServiceException;
    }

    private static final int NOT_ASKED = 0;
    private static final int ANSWERED = 1;
    private static final int SILENCE = 2;
    private static final int MAX_PASSWORD = 1024;
    /** LDAP results: busy, unavailable, server down, timeout, connect error */
    private static final Set<Integer> NO_ANSWER = Set.of(51, 52, 81, 85, 91);
    static final long REMEMBER_MS = 5 * 60_000L;
    private static final String FAILED = "account.AUTH_FAILED";
    /** Set while such a login runs: [0] is what the directory did. */
    private static final ThreadLocal<int[]> RUNNING = new ThreadLocal<>();
    /** domain: when its directory did not answer. Names it is not asked about get the same answer then. */
    private static final Map<String, Long> SILENT = new Bounded<>(1000);

    private Directory() {
    }

    /** Zimbra tells its listeners about each failed check, also when it goes on with the password it has itself. */
    static void listen() {
        try {
            AuthListener.registerListener(JtZbr2faExtension.PRODUCT, Priority.FIVE, new Directory());
        } catch (ServiceException | RuntimeException | LinkageError e) {   // only the better message is missing then
            ZimbraLog.extensions.warn("%s: an external directory that does not answer looks like a wrong password", JtZbr2faExtension.PRODUCT, e);
        }
    }

    static void stopListening() {
        AuthListener.deregisterListener(JtZbr2faExtension.PRODUCT);
    }

    @Override
    public void onSuccess(Account a) {
        int[] did = RUNNING.get();
        if (did != null) {
            did[0] = Math.max(did[0], ANSWERED);
        }
    }

    @Override
    public void onException(ServiceException e) {
        int[] did = RUNNING.get();
        if (did != null) {
            did[0] = Math.max(did[0], result(e));
        }
    }

    static int result(Throwable e) {
        try {
            Throwable t = e;
            for (int i = 0; t != null && i < 10; i++) {
                if (t instanceof LDAPException) {
                    return NO_ANSWER.contains(((LDAPException) t).getResultCode().intValue()) ? SILENCE : ANSWERED;
                }
                t = t.getCause();
            }
        } catch (LinkageError x) {
            ZimbraLog.extensions.debug("no LDAP classes", x);
        }
        return NOT_ASKED;
    }

    static boolean noAnswer(Throwable e) {
        return result(e) == SILENCE;
    }

    /**
     * Runs a login of a person.
     *
     * @param a whose password is checked, null when there is no such account
     * @param name with the domain, as far as it is known
     * @param typed the name as it was given: the answer repeats it
     * @param password null when this request brings none, only a code
     * @param codes look whether it is an application code
     */
    static <T> T login(Account a, String name, String typed, String password, boolean codes, HttpServletRequest req, Login<T> login) throws ServiceException {
        Domain d = password == null || password.isEmpty() ? null : domainOf(a, name);
        if (d == null || !asked(d)) {
            return login.run();
        }
        if (password.length() > MAX_PASSWORD) {   // a directory can hang up on these, which is not "no answer"
            count(req);
            throw AuthFailedServiceException.AUTH_FAILED(typed, typed, "password too long");
        }
        String state = a == null || !codes ? "" : a.getAccountStatus(Provisioning.getInstance());
        if ((Provisioning.ACCOUNT_STATUS_ACTIVE.equals(state) || Provisioning.ACCOUNT_STATUS_LOCKOUT.equals(state))
                && new AppPasswords(a, name).getAppNameByPassword(password) != null) {
            // the directory would count it as a wrong password, and could lock the account after a few
            ZimbraLogs.warn("an application code was given in place of the password", a);
            count(req);
            ServiceException e = AuthFailedServiceException.AUTH_FAILED(a.getName(), typed, "an application code, not the password");
            AuthListener.invokeOnException(e);
            throw e;
        }
        int[] did = new int[1];
        RUNNING.set(did);
        try {
            return login.run();
        } catch (AuthFailedServiceException e) {
            if (!FAILED.equals(e.getCode()) || !(did[0] == SILENCE || did[0] == NOT_ASKED && wasSilent(d))) {
                throw e;
            }
            if (did[0] == NOT_ASKED || d.isAuthFallbackToLocal()) {   // a password in Zimbra may have been compared, so this can be a guess
                count(req);
            }
            throw ServiceException.TEMPORARILY_UNAVAILABLE();
        } finally {
            RUNNING.remove();
            if (did[0] != NOT_ASKED) {
                remember(d, did[0] == SILENCE);
            }
        }
    }

    private static Domain domainOf(Account a, String name) throws ServiceException {
        Provisioning prov = Provisioning.getInstance();
        if (a != null) {
            return prov.getDomain(a);
        }
        int at = name == null ? -1 : name.lastIndexOf('@');   // the same domain Zimbra would find an account in
        String domain = at < 0 ? prov.getConfig().getDefaultDomainName() : name.substring(at + 1).toLowerCase(Locale.ROOT);
        Domain d = domain == null ? null : prov.get(Key.DomainBy.name, domain);
        String target = d == null ? null : d.getDomainAliasTargetId();
        return target == null ? d : prov.get(Key.DomainBy.id, target);
    }

    /** true: the passwords of this domain are checked by a directory outside */
    private static boolean asked(Domain d) {
        return outside(d.getAttr(ZAttrProvisioning.A_zimbraAuthMech, "")) || outside(d.getAttr(ZAttrProvisioning.A_zimbraAuthMechAdmin, ""));
    }

    private static boolean outside(String mech) {
        return "ldap".equals(mech) || "ad".equals(mech);
    }

    private static void remember(Domain d, boolean silent) {
        synchronized (SILENT) {
            if (silent) {
                SILENT.put(d.getId(), System.currentTimeMillis());
            } else {
                SILENT.remove(d.getId());
            }
        }
    }

    private static boolean wasSilent(Domain d) {
        synchronized (SILENT) {
            Long t = SILENT.get(d.getId());
            return t != null && System.currentTimeMillis() - t < REMEMBER_MS;
        }
    }

    /** Zimbra counts failed logins for each address and shuts it out for a while. */
    static void count(HttpServletRequest req) {
        if (req != null) {
            req.setAttribute(ZimbraInvalidLoginFilter.AUTH_FAILED, Boolean.TRUE);
            req.setAttribute(SoapEngine.REQUEST_IP, new RemoteIP(req, ZimbraServlet.getTrustedIPs()).getRequestIP());
        }
    }
}
