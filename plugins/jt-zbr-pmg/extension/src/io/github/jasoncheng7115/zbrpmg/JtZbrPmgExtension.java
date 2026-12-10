package io.github.jasoncheng7115.zbrpmg;

import com.zimbra.common.service.ServiceException;
import com.zimbra.common.util.ZimbraLog;
import com.zimbra.cs.extension.ExtensionDispatcherServlet;
import com.zimbra.cs.extension.ExtensionException;
import com.zimbra.cs.extension.ZimbraExtension;

/**
 * jt-zbr-pmg — Zimbra ↔ Proxmox Mail Gateway integration.
 *
 *   /service/extension/jt-zbr-pmg         the web client (one-time SSO URL, count, trust / block): {@link SsoHandler}
 *   /service/extension/jt-zbr-pmg-admin   Administration Console page, global admins on the admin port only:
 *                                         {@link AdminHandler}
 */
public class JtZbrPmgExtension implements ZimbraExtension {

    public static final String NAME = "jt-zbr-pmg";

    @Override
    public String getName() {
        return NAME;
    }

    @Override
    public void init() throws ExtensionException, ServiceException {
        ExtensionDispatcherServlet.register(this, new SsoHandler());
        ExtensionDispatcherServlet.register(this, new AdminHandler());
        Activity.start();
        ZimbraLog.extensions.info("%s %s: loaded (config %s)", NAME, version(), Config.PATH);
    }

    /**
     * The installed plugin version, shown everywhere (info action, log): the installer's {@link InstalledVersion#PATH},
     * re-read when it changes. Not the jar's Implementation-Version: that is the extension's own build number
     * (extension/VERSION), which only decides whether an upgrade replaces the jar and restarts mailboxd.
     */
    static String version() {
        return InstalledVersion.get("unknown");
    }

    @Override
    public void destroy() {
        Anomalies.flush();
        Activity.shutdown();
        Syslog.shutdown();
        ExtensionDispatcherServlet.unregister(this);
    }
}
