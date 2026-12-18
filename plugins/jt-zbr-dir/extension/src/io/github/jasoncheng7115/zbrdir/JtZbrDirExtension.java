package io.github.jasoncheng7115.zbrdir;

import com.zimbra.common.service.ServiceException;
import com.zimbra.common.util.ZimbraLog;
import com.zimbra.cs.extension.ExtensionDispatcherServlet;
import com.zimbra.cs.extension.ExtensionException;
import com.zimbra.cs.extension.ZimbraExtension;

/**
 * jt-zbr-dir: LDAPS address book for Outlook and Thunderbird through a separate gateway (jt-zbr-dir-gw).
 *
 *   /service/extension/jt-zbr-dir         the zimlets: own address-book passwords ({@link UserHandler})
 *   /service/extension/jt-zbr-dir-admin   Administration Console page, global admins on the admin port ({@link AdminHandler})
 *
 * The push server (one designated mailbox server) also runs {@link Sync}: pushes to and pulls from the gateway.
 */
public class JtZbrDirExtension implements ZimbraExtension {

    public static final String NAME = "jt-zbr-dir";

    @Override
    public String getName() {
        return NAME;
    }

    @Override
    public void init() throws ExtensionException, ServiceException {
        ExtensionDispatcherServlet.register(this, new UserHandler());
        ExtensionDispatcherServlet.register(this, new AdminHandler());
        ExtensionDispatcherServlet.register(this, new ImportHandler());
        Sync.start();
        ZimbraLog.extensions.info("%s %s: loaded", NAME, version());
    }

    static String version() {
        return InstalledVersion.get("unknown");
    }

    @Override
    public void destroy() {
        Sync.stop();
        Notifier.shutdown();
        Gateway.shutdown();
        Forward.shutdown();
        ExtensionDispatcherServlet.unregister(this);
    }
}
