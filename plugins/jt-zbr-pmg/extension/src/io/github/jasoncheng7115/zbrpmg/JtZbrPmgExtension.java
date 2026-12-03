package io.github.jasoncheng7115.zbrpmg;

import com.zimbra.common.service.ServiceException;
import com.zimbra.common.util.ZimbraLog;
import com.zimbra.cs.extension.ExtensionDispatcherServlet;
import com.zimbra.cs.extension.ExtensionException;
import com.zimbra.cs.extension.ZimbraExtension;

/**
 * jt-zbr-pmg — Zimbra ↔ Proxmox Mail Gateway integration.
 *
 * Registers POST /service/extension/jt-zbr-pmg, which returns a one-time SSO URL
 * that logs the current Zimbra user into their own PMG quarantine GUI.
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
        ZimbraLog.extensions.info("%s: loaded (config %s)", NAME, Config.PATH);
    }

    @Override
    public void destroy() {
        ExtensionDispatcherServlet.unregister(this);
    }
}
