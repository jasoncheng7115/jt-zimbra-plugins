package io.github.jasoncheng7115.zbr2fa;

import java.util.ArrayList;
import java.util.List;

import com.zimbra.common.account.ZAttrProvisioning;
import com.zimbra.common.service.ServiceException;
import com.zimbra.cs.account.Domain;
import com.zimbra.cs.account.Provisioning;
import com.zimbra.cs.account.Server;
import com.zimbra.cs.account.auth.twofactor.TwoFactorAuth;

/** What is wrong on this mailbox server, as short codes. Empty: everything is in place. */
final class Health {

    /** Set by the extension while it loads. */
    static volatile String keyProblem;
    static volatile boolean syncProblem;

    private Health() {
    }

    /** a login method that does not ask Zimbra for the second step */
    static boolean skipsHook(Domain d, String attr) {
        String mech = d.getAttr(attr, "");
        if ("custom:jt-zbr-sso".equals(mech)) {
            return false;   // jt-zbr-sso asks us for every account that still has a Zimbra password
        }
        return mech.startsWith("custom:") || mech.startsWith("kerberos5");
    }

    static List<String> problems() {
        List<String> out = new ArrayList<>();
        try {
            if (!(TwoFactorAuth.getFactory() instanceof Hook.Factory)) {
                out.add("not_active");   // something else took the hook: logins are without a second step
            }
            if (!LoginDoor.works() || !HalfLogin.isWatching()) {
                out.add("zimbra_version");
            }
            if (!FolderDoor.works()) {
                out.add("folder_door");   // such addresses are refused, with a code too
            }
            if (!Conf.hasKey()) {
                out.add(keyProblem == null ? "key" : keyProblem);
            }
            if (syncProblem) {
                out.add("sync_name");
            }
            for (Domain d : Provisioning.getInstance().getAllDomains()) {
                if (skipsHook(d, ZAttrProvisioning.A_zimbraAuthMech) || skipsHook(d, ZAttrProvisioning.A_zimbraAuthMechAdmin)) {
                    out.add("auth_mech");   // Zimbra does not ask us there, except in a login over the web pages
                    break;
                }
            }
            for (Server x : Provisioning.getInstance().getAllServers()) {
                // the switches alone say nothing: upgraded servers have them on without the service
                boolean switchedOn = x.getBooleanAttr(ZAttrProvisioning.A_zimbraRemoteImapServerEnabled, false)
                        || x.getBooleanAttr(ZAttrProvisioning.A_zimbraRemoteImapSSLServerEnabled, false);
                if (switchedOn && x.getMultiAttrSet(ZAttrProvisioning.A_zimbraServiceInstalled).contains("imapd")
                        || x.getMultiAttrSet(ZAttrProvisioning.A_zimbraServiceEnabled).contains("imapd")
                        || !x.getMultiAttrSet(ZAttrProvisioning.A_zimbraReverseProxyUpstreamImapServers).isEmpty()) {
                    out.add("imapd");   // a process of its own that loads no extensions: the password alone is enough
                    break;
                }
            }
            if (!Provisioning.getInstance().getConfig().isAuthTokenValidityValueEnabled()) {
                out.add("sessions");   // setup and reset would not end the sessions opened before
            }
            Server s = Provisioning.getInstance().getLocalServer();
            for (String url : s.getMtaAuthURL()) {
                if (!url.contains(":" + s.getMtaAuthPort() + "/")) {
                    out.add("mta_port");   // SMTP logins with app passwords would fail
                    break;
                }
            }
        } catch (ServiceException e) {
            out.add("ldap");
        }
        return out;
    }
}
