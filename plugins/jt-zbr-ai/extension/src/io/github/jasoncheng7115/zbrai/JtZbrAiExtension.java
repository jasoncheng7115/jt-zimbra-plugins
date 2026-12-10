package io.github.jasoncheng7115.zbrai;

import com.zimbra.common.service.ServiceException;
import com.zimbra.common.util.ZimbraLog;
import com.zimbra.cs.extension.ExtensionDispatcherServlet;
import com.zimbra.cs.extension.ExtensionException;
import com.zimbra.cs.extension.ZimbraExtension;

/**
 * jt-zbr-ai — AI mail assistant for Zimbra (phishing verdict, thread summary, reply draft).
 *
 *   POST /service/extension/jt-zbr-ai         user actions (own mailbox only), see {@link UserHandler}
 *   POST /service/extension/jt-zbr-ai-admin   settings, global admins on the admin port only, see {@link AdminHandler}
 *
 * The browser never talks to an AI server: every AI call goes out from here, with the settings
 * the administrator stored in LDAP ({@link Settings}).
 */
public class JtZbrAiExtension implements ZimbraExtension {

    public static final String NAME = "jt-zbr-ai";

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

    /**
     * The installed package version, shown everywhere (settings page, info action, log, User-Agent): the installer's
     * {@link InstalledVersion#PATH}, re-read when it changes. A release without Java changes keeps the old jar, so the
     * jar's manifest version is only the fallback (file missing or unusable).
     */
    static String version() {
        return InstalledVersion.get(buildVersion());
    }

    /** Implementation-Version from the jar manifest (set by the release script): the release that built this jar. */
    static String buildVersion() {
        String v = JtZbrAiExtension.class.getPackage().getImplementationVersion();
        return v == null ? "dev" : v;
    }

    @Override
    public void destroy() {
        Jobs.shutdown();
        LlmClient.shutdown();
        Stats.flush();
        Anomalies.flush();
        ExtensionDispatcherServlet.unregister(this);
    }
}
