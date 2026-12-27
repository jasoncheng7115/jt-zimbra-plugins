package io.github.jasoncheng7115.zbrsso;

import java.io.IOException;

import com.zimbra.common.service.ServiceException;
import com.zimbra.common.util.ZimbraLog;
import com.zimbra.cs.account.auth.ZimbraCustomAuth;
import com.zimbra.cs.extension.ExtensionDispatcherServlet;
import com.zimbra.cs.extension.ZimbraExtension;
import com.zimbra.cs.extension.ZimbraExtensionPostInit;
import com.zimbra.soap.SoapServlet;

/**
 * jt-zbr-sso: login to Zimbra through an identity provider (OpenID Connect). No Zimbra file is changed.
 *
 * Web: this extension sends the browser to the provider and makes the Zimbra session when it comes back.
 * Everything that sends a password (IMAP, POP3, SMTP, DAV): Zimbra asks {@link PasswordGate}, which takes application codes.
 */
public class JtZbrSsoExtension implements ZimbraExtension, ZimbraExtensionPostInit {

    public static final String PRODUCT = "jt-zbr-sso";
    /** Value of zimbraAuthMech for a domain that logs in through the provider. Without this extension Zimbra refuses it. */
    static final String MECH = "custom:" + PRODUCT;

    @Override
    public String getName() {
        return PRODUCT;
    }

    static String version() {
        String v = JtZbrSsoExtension.class.getPackage().getImplementationVersion();
        return v == null ? "dev" : v;
    }

    /** The gate comes first: whatever fails after it, passwords of these domains are checked by us or refused. */
    @Override
    public void init() throws ServiceException {
        ZimbraCustomAuth.register(PRODUCT, new PasswordGate());
        try {
            Settings.load();
        } catch (IOException | RuntimeException e) {
            Health.settingsBroken();
            ZimbraLog.extensions.error("%s: settings not read: nobody can log in through the identity provider", PRODUCT, e);
        }
        ExtensionDispatcherServlet.register(this, new WebHandler());
        ExtensionDispatcherServlet.register(this, new HealthHandler());
        ExtensionDispatcherServlet.register(this, new AdminHandler());
        ZimbraLog.extensions.info("%s %s: loaded, %d domain(s)", PRODUCT, version(), Settings.all().size());
    }

    /** After every other extension: {@link Door} goes around the login request that is there by then (jt-zbr-2fa has its own). */
    @Override
    public void postInit() {
        String syncName = null;
        try {
            syncName = Settings.syncName();
        } catch (IOException e) {
            Health.syncBroken();
            ZimbraLog.extensions.error("%s: no login for Z-Push", PRODUCT, e);
        }
        SoapServlet.addService("SoapServlet", new Door.Service(false, syncName));
        SoapServlet.addService("AdminServlet", new Door.Service(true, null));
        Door.watchOtherDoors();
    }

    @Override
    public void destroy() {
        ExtensionDispatcherServlet.unregister(this);
    }
}
