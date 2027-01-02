package io.github.jasoncheng7115.zbr2fa;

import java.io.IOException;

import com.zimbra.common.account.ZAttrProvisioning;
import com.zimbra.common.service.ServiceException;
import com.zimbra.common.util.ZimbraLog;
import com.zimbra.cs.account.Provisioning;
import com.zimbra.cs.account.SearchAccountsOptions;
import com.zimbra.cs.account.auth.twofactor.TwoFactorAuth;
import com.zimbra.cs.extension.ExtensionDispatcherServlet;
import com.zimbra.cs.extension.ZimbraExtension;
import com.zimbra.cs.ldap.ZLdapFilterFactory.FilterId;
import com.zimbra.soap.SoapServlet;

/**
 * jt-zbr-2fa: two-factor login for Zimbra Open Source Edition.
 *
 * Zimbra's core already asks a {@link TwoFactorAuth.Factory} at every login (web, IMAP, POP3, DAV, SMTP); the open
 * source edition only has an empty one. This extension puts its own in that place. No Zimbra file is changed.
 */
public class JtZbr2faExtension implements ZimbraExtension {

    public static final String PRODUCT = "jt-zbr-2fa";

    /**
     * Fixed by Zimbra: its callback for zimbraFeatureTwoFactorAuthAvailable refuses the value TRUE unless an extension
     * with exactly this name is loaded.
     */
    static final String CORE_NAME = "twofactorauth";
    private static final String USER_SERVLET = "SoapServlet";
    private static final String ADMIN_SERVLET = "AdminServlet";

    private static volatile boolean sync;

    @Override
    public String getName() {
        return CORE_NAME;
    }

    static String version() {
        String v = JtZbr2faExtension.class.getPackage().getImplementationVersion();
        return v == null ? "dev" : v;
    }

    static boolean syncOn() {
        return sync;
    }

    /** The hook comes first: whatever fails after it, passwords alone are not accepted from users with a second step. */
    @Override
    public void init() throws ServiceException {
        TwoFactorAuth.setFactory(Hook.Factory.class.getName());
        HalfLogin.watchOtherDoors();
        FolderDoor.open();
        String syncName = readFiles();
        SoapServlet.addService(USER_SERVLET, AccountService.forUsers(syncName));
        SoapServlet.addService(ADMIN_SERVLET, AccountService.forAdminServlet());
        SoapServlet.addService(ADMIN_SERVLET, new AdminService());
        ExtensionDispatcherServlet.register(this, new HealthHandler());
        ExtensionDispatcherServlet.register(this, new AdminHandler());
        ExtensionDispatcherServlet.register(this, new WebHandler());
        Directory.listen();
        try {
            java.nio.file.Files.deleteIfExists(Conf.DIR.resolve(".restart-pending"));   // the installer's mark: done
        } catch (java.io.IOException e) {
            ZimbraLog.extensions.warn("%s: the installer's mark could not be removed", PRODUCT, e);
        }
        ZimbraLog.extensions.info("%s %s: loaded, key %s", PRODUCT, version(), Conf.fingerprint());
    }

    /** A problem with a file is reported, but never stops the rest. */
    private static String readFiles() {
        String syncName = null;
        try {
            Conf.loadKey(JtZbr2faExtension::keyInUse);
        } catch (IOException | ServiceException | RuntimeException e) {
            Health.keyProblem = "key";
            ZimbraLog.extensions.error("%s: no key: codes of authenticator apps are refused", PRODUCT, e);
        }
        try {
            syncName = Conf.syncName();
        } catch (IOException | RuntimeException e) {
            Health.syncProblem = true;
            ZimbraLog.extensions.error("%s: login for Z-Push is off", PRODUCT, e);
        }
        sync = syncName != null;
        return syncName;
    }

    /** true when a new key would make existing secrets useless. When LDAP cannot tell, the caller makes no key. */
    private static boolean keyInUse() throws ServiceException {
        SearchAccountsOptions o = new SearchAccountsOptions(new String[] {ZAttrProvisioning.A_zimbraId,
            ZAttrProvisioning.A_zimbraTwoFactorAuthSecret});
        // LDAP cannot compare the beginning of this attribute (no substring rule): "=k1.*" finds nothing, without an error
        o.setFilterString(FilterId.ADMIN_SEARCH, "(&(" + ZAttrProvisioning.A_zimbraTwoFactorAuthEnabled + "=TRUE)("
                + ZAttrProvisioning.A_zimbraTwoFactorAuthSecret + "=*))");
        boolean[] found = new boolean[1];
        Provisioning.getInstance().searchDirectory(o, entry -> found[0] |=
                entry.getAttr(ZAttrProvisioning.A_zimbraTwoFactorAuthSecret, "").startsWith("k1."));
        return found[0];
    }

    /** Only when mailboxd stops: extensions are never unloaded in a running server. */
    @Override
    public void destroy() {
        Directory.stopListening();
        ExtensionDispatcherServlet.unregister(this);
    }
}
