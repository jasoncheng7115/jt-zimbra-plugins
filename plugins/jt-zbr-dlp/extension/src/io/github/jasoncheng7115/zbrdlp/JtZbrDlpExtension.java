package io.github.jasoncheng7115.zbrdlp;

import com.zimbra.common.localconfig.LC;
import com.zimbra.common.service.ServiceException;
import com.zimbra.common.util.ZimbraLog;
import com.zimbra.cs.extension.ExtensionDispatcherServlet;
import com.zimbra.cs.extension.ZimbraExtension;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

/** jt-zbr-dlp: outgoing mail that fits a rule waits for the approval of another person. Changes no file of Zimbra. */
public class JtZbrDlpExtension implements ZimbraExtension {

    public static final String PRODUCT = "jt-zbr-dlp";
    private Service service;

    @Override
    public String getName() { return PRODUCT; }

    static String version() {
        String v = JtZbrDlpExtension.class.getPackage().getImplementationVersion();
        return v == null ? "dev" : v;
    }

    static void log(String what, Exception e) {
        if (e == null) { ZimbraLog.extensions.warn("%s: %s", PRODUCT, what); } else { ZimbraLog.extensions.warn("%s: %s", PRODUCT, what, e); }
    }

    @Override
    public void init() throws ServiceException {
        Path home = Paths.get(LC.zimbra_home.value());
        try {
            service = new Service(home.resolve("data").resolve(PRODUCT));
            ExtensionDispatcherServlet.register(this, new UserHandler(service));
            ExtensionDispatcherServlet.register(this, new AdminHandler(service));
            ExtensionDispatcherServlet.register(this, new PeerHandler(service));
            service.start();
            Files.deleteIfExists(home.resolve("conf").resolve(PRODUCT).resolve(".restart-pending"));   // the installer's mark: done
        } catch (IOException e) {
            throw ServiceException.FAILURE(PRODUCT + " cannot start", e);
        }
        ZimbraLog.extensions.info("%s %s: loaded", PRODUCT, version());
    }

    @Override
    public void destroy() {
        ExtensionDispatcherServlet.unregister(this);
        if (service != null) { service.stop(); }
    }
}
