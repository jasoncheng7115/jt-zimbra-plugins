package io.github.jasoncheng7115.zbrwho;

import java.io.IOException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.function.Predicate;

import com.zimbra.common.localconfig.LC;
import com.zimbra.common.service.ServiceException;
import com.zimbra.common.util.ZimbraLog;
import com.zimbra.cs.account.Provisioning;
import com.zimbra.cs.extension.ExtensionDispatcherServlet;
import com.zimbra.cs.extension.ZimbraExtension;
import com.zimbra.cs.servlet.ZimbraServlet;

/** jt-zbr-who: who signed in to an account, from where and with what. Reads Zimbra's own logs; changes nothing in Zimbra. */
public class JtZbrWhoExtension implements ZimbraExtension {

    public static final String PRODUCT = "jt-zbr-who";
    private Collector collector;
    private Lookup lookup;
    private Service service;

    @Override
    public String getName() { return PRODUCT; }

    static String version() {
        String v = JtZbrWhoExtension.class.getPackage().getImplementationVersion();
        return v == null ? "dev" : v;
    }

    @Override
    public void init() throws ServiceException {
        Path home = Paths.get(LC.zimbra_home.value()), conf = home.resolve("conf").resolve(PRODUCT).resolve("settings.json"), dir = home.resolve("data").resolve(PRODUCT);
        Settings s;
        try {
            s = Settings.load(conf);
        } catch (IOException e) {
            ZimbraLog.extensions.error("%s: settings not readable, using the defaults", PRODUCT, e);
            s = new Settings();
        }
        try {
            Store store = new Store(dir, 20_000, 8L << 20);
            Predicate<String> trusted = ip -> ZimbraServlet.getTrustedIPs().isIpTrusted(ip);
            String domain = Provisioning.getInstance().getConfig().getDefaultDomainName();
            lookup = new Lookup(dir.resolve("GeoLite2-City.mmdb"), s);
            ZimbraLink link = new ZimbraLink();
            Servers servers = new Servers(link, System::currentTimeMillis);
            service = new Service(conf, dir, s, store, lookup, servers, new Peers(link, 8000, 30_000, m -> ZimbraLog.extensions.info("%s: %s", PRODUCT, m)));
            collector = new Collector(Paths.get(LC.zimbra_log_directory.value(), "audit.log"), Paths.get("/var/log/zimbra.log"), dir.resolve("state.json"), store, trusted,
                domain == null ? "" : domain, () -> service.settings().keepDays, servers::onlyHere, servers::elsewhere);
            service.collector = collector;
            ExtensionDispatcherServlet.register(this, new UserHandler(service));
            ExtensionDispatcherServlet.register(this, new AdminHandler(service));
            ExtensionDispatcherServlet.register(this, new PeerHandler(service));
            collector.start();
            service.startUpdates();
        } catch (IOException e) {
            throw ServiceException.FAILURE(PRODUCT + ": no place for the records", e);
        }
        try {
            java.nio.file.Files.deleteIfExists(conf.resolveSibling(".restart-pending"));   // the installer's mark: done
        } catch (IOException e) {
            ZimbraLog.extensions.warn("%s: the installer's mark could not be removed", PRODUCT, e);
        }
        ZimbraLog.extensions.info("%s %s: loaded", PRODUCT, version());
    }

    @Override
    public void destroy() {
        ExtensionDispatcherServlet.unregister(this);
        if (collector != null) { collector.stop(); }
        if (lookup != null) { lookup.stop(); }
        if (service != null) { service.stop(); }
    }
}
