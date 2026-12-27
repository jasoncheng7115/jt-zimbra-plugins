package io.github.jasoncheng7115.zbrsso;

import java.util.List;
import java.util.Locale;
import java.util.Map;

import com.zimbra.common.account.ZAttrProvisioning;
import com.zimbra.common.service.ServiceException;
import com.zimbra.cs.account.Account;
import com.zimbra.cs.account.AccountServiceException.AuthFailedServiceException;
import com.zimbra.cs.account.Domain;
import com.zimbra.cs.account.Provisioning;
import com.zimbra.cs.account.auth.AuthContext;
import com.zimbra.cs.account.auth.AuthMechanism;
import com.zimbra.cs.account.auth.ZimbraCustomAuth;
import com.zimbra.cs.account.ldap.LdapProv;

/**
 * Zimbra asks this for every password of a domain whose zimbraAuthMech is "custom:jt-zbr-sso": what is not clearly allowed
 * is refused.
 *
 *   mail programs (IMAP, POP3, SMTP, DAV, ActiveSync)   an application code; never one in the web client
 *   web client and everything else                      only accounts that keep their Zimbra password (administrators, "local")
 */
final class PasswordGate extends ZimbraCustomAuth {

    @Override
    public void authenticate(Account a, String password, Map<String, Object> context, List<String> args) throws Exception {
        Domain domain = Provisioning.getInstance().getDomain(a);
        DomainSettings s = domain == null ? null : Settings.of(domain.getName());
        String why = "this domain has no settings";
        if (Link.isBlocked(a) && !Link.isAdmin(a)) {
            why = "an administrator has blocked this account";
        } else if (s != null && password != null && !password.isEmpty()) {
            if (isProgram(context)) {
                why = program(s, a, password);
                if (why == null) {
                    return;
                }
                if (s.oldPasswordUntil > System.currentTimeMillis() && !AppCodes.check(a, password)) {
                    own(s, domain, a, password, context);
                    return;
                }
            } else {
                why = "login through the identity provider is needed";
                if (keepsPassword(s, a)) {
                    own(s, domain, a, password, context);
                    return;
                }
            }
        }
        throw AuthFailedServiceException.AUTH_FAILED(a.getName(), context == null ? a.getName() : String.valueOf(context.get(AuthContext.AC_ACCOUNT_NAME_PASSEDIN)), why);
    }

    /** SMTP comes as a web request; {@link Door} knows it by the port of the real connection. "soapport" can be forged. */
    private static boolean isProgram(Map<String, Object> context) {
        Object p = context == null ? null : context.get(AuthContext.AC_PROTOCOL);   // null: a change of the password
        return p == AuthContext.Protocol.imap || p == AuthContext.Protocol.pop3 || p == AuthContext.Protocol.http_dav
                || p == AuthContext.Protocol.zsync || p == AuthContext.Protocol.soap && Door.isMailProgram();
    }

    /** @return null when the application code is right, else the reason for the log. */
    private static String program(DomainSettings s, Account a, String password) {
        if (!AppCodes.allowed(a)) {
            return "application codes are switched off for this account";
        }
        if (!AppCodes.check(a, password)) {
            return "not an application code";
        }
        if (keepsPassword(s, a) || s.codesDays == 0 && Link.isLinked(a)) {
            return null;
        }
        long days = Link.isLinked(a) ? Link.daysSinceLogin(a) : -1;
        if (days < 0) {
            return "application code, but no login through the identity provider yet";
        }
        return days > s.codesDays ? "application code, but no login through the identity provider for " + days + " days" : null;
    }

    /** The way in when the identity provider is down or set up wrongly. */
    static boolean keepsPassword(DomainSettings s, Account a) {
        return Link.isAdmin(a) || s.local.contains(a.getName().toLowerCase(Locale.ROOT))
                || a.isIsSystemAccount() || a.isIsSystemResource();
    }

    /** The check the domain had before (Zimbra's own or a directory), with the second step of jt-zbr-2fa if it is there. */
    private static void own(DomainSettings s, Domain d, Account a, String password, Map<String, Object> context)
            throws ServiceException, Exception {
        LdapProv prov = (LdapProv) Provisioning.getInstance();
        String mech = s.before.get(ZAttrProvisioning.A_zimbraAuthMech);
        if (AuthMechanism.AuthMech.ldap.name().equals(mech) || AuthMechanism.AuthMech.ad.name().equals(mech)) {
            if (!AuthMechanism.doTwoFactorAuth(a, password, context)) {
                prov.externalLdapAuth(d, AuthMechanism.AuthMech.valueOf(mech), a, password, context);
            }
            return;
        }
        AuthMechanism.doZimbraAuth(prov, d, a, password, context);
    }
}
