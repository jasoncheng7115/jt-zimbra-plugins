package io.github.jasoncheng7115.zbrdoc;

import com.zimbra.common.service.ServiceException;
import com.zimbra.common.util.ZimbraLog;
import com.zimbra.cs.extension.ExtensionDispatcherServlet;
import com.zimbra.cs.extension.ExtensionException;
import com.zimbra.cs.extension.ZimbraExtension;

/**
 * jt-zbr-doc: view and edit Office files from Zimbra through a doc server (version 1: WOPI / OxOOL).
 *
 *   /service/extension/jt-zbr-doc         user API, host page, WOPI host, forwarding ({@link UserHandler})
 *   /service/extension/jt-zbr-doc-admin   settings, global admins on the admin port only ({@link AdminHandler})
 */
public class JtZbrDocExtension implements ZimbraExtension {

    public static final String NAME = "jt-zbr-doc";

    @Override
    public String getName() {
        return NAME;
    }

    @Override
    public void init() throws ExtensionException, ServiceException {
        ExtensionDispatcherServlet.register(this, new UserHandler());
        ExtensionDispatcherServlet.register(this, new AdminHandler());
        ZimbraLog.extensions.info("%s %s: loaded", NAME, version());
    }

    /** Implementation-Version from the jar manifest. */
    static String version() {
        String v = JtZbrDocExtension.class.getPackage().getImplementationVersion();
        return v == null ? "dev" : v;
    }

    @Override
    public void destroy() {
        Anomalies.flush();
        Events.shutdown();
        Syslog.shutdown();
        ExtensionDispatcherServlet.unregister(this);
    }
}
