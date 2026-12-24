package io.github.jasoncheng7115.zbrpmg;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Properties;

/**
 * /opt/zimbra/conf/jt-zbr-pmg/config.properties, re-read automatically when the file changes
 * (no mailboxd restart for config edits; the client key is reloaded when its files change).
 */
final class Config {

    static final String PATH = "/opt/zimbra/conf/jt-zbr-pmg/config.properties";
    /** The fixed paths of this extension (all in one place). */
    static final java.nio.file.Path DIR = java.nio.file.Paths.get("/opt/zimbra/conf/jt-zbr-pmg");
    static final java.nio.file.Path FILE = java.nio.file.Paths.get(PATH);
    static final java.nio.file.Path INSTALLED_VERSION = java.nio.file.Paths.get("/opt/zimbra/conf/jt-zbr-pmg/installed-version");
    /** logger(1) for the system log: fixed paths only */
    static final java.nio.file.Path[] LOGGER = { java.nio.file.Paths.get("/usr/bin/logger"), java.nio.file.Paths.get("/bin/logger") };

    /** jt-zbr-pmg API on the PMG host (mutual TLS, pinned client key), e.g. https://pmg.example.com:8008/api/v1 */
    final String apiUrl;
    /** PMG's own REST API, used with the user's quser ticket, e.g. https://pmg.example.com:8006/api2/json */
    final String restUrl;
    /** Browser SSO endpoint on the PMG host, e.g. https://pmg.example.com:8007/sso */
    final String ssoBaseUrl;
    /** PKCS#12 with this server's client key + self-signed cert, generated on this host (never copied). */
    final String clientKeystore;
    /** File with the PKCS#12 password (generated alongside the keystore). */
    final String clientPasswordFile;
    /** CN for newly generated client certificates (informational; PMG trusts the pinned fingerprint). */
    final String clientName;
    final int clientValidityDays;
    /** Rotate the client key automatically this many days before it expires. */
    final int rotateDaysBefore;
    final int timeoutMs;
    final String zimletName;
    /** Extra trust anchor for the PMG certificate (self-signed or company CA), saved by the installer after
     *  checking the fingerprint the PMG installer printed. Used only if the JVM truststore does not trust PMG. */
    final String pmgTlsAnchor;
    /** Hosts / addresses PMG delivers mail to Zimbra from (verdict bar check); empty = the host of pmg.api.url.
     *  Set it for a PMG cluster or a PMG that sends from another address: pmg.relays=192.0.2.10,192.0.2.11 */
    final String relays;
    /** Extra Zimbra host names that write Received headers (verdict bar check), e.g. an MTA behind another name. */
    final String zimbraHosts;
    /** Trusted upstream Zimbra MTAs that hand PMG's mail to this server (host names as they write them in Received
     *  headers, e.g. a Zimbra server in front of another one): their names count as Zimbra hosts, their addresses as trusted relays. */
    final String zimbraRelays;
    /** Zimbra's amavis ports in Received headers; the first is the inbound one (mail from outside). */
    final String amavisPorts;

    /** Different for every Config object: a changed config.properties gives a new one (see {@link #get}). */
    final long id = SEQ.incrementAndGet();
    private static final java.util.concurrent.atomic.AtomicLong SEQ = new java.util.concurrent.atomic.AtomicLong();

    private static volatile Config cached;
    private static volatile long cachedMtime = -1;

    private Config(Properties p) {
        apiUrl = strip(p.getProperty("pmg.api.url", "https://pmg.example.com:8008/api/v1"));
        restUrl = strip(p.getProperty("pmg.rest.url", "https://pmg.example.com:8006/api2/json"));
        ssoBaseUrl = p.getProperty("sso.baseUrl", "https://pmg.example.com:8007/sso").trim();
        clientKeystore = p.getProperty("client.keystore", "/opt/zimbra/conf/jt-zbr-pmg/client.p12").trim();
        clientPasswordFile = p.getProperty("client.passwordFile", "/opt/zimbra/conf/jt-zbr-pmg/client.p12.pass").trim();
        clientName = p.getProperty("client.name", "zimbra-mailbox").trim();
        clientValidityDays = Integer.parseInt(p.getProperty("client.validityDays", "365").trim());
        rotateDaysBefore = Integer.parseInt(p.getProperty("client.rotateDaysBefore", "30").trim());
        timeoutMs = Integer.parseInt(p.getProperty("pmg.timeoutMs", "10000").trim());
        zimletName = p.getProperty("zimlet.name", "jt_zbr_pmg").trim();
        pmgTlsAnchor = p.getProperty("pmg.tls.anchor", "/opt/zimbra/conf/jt-zbr-pmg/pmg-ca.pem").trim();
        relays = p.getProperty("pmg.relays", "").trim();
        zimbraHosts = p.getProperty("zimbra.hosts", "").trim();
        zimbraRelays = p.getProperty("zimbra.relays", "").trim();
        amavisPorts = p.getProperty("zimbra.amavisPorts", "10026,10032").trim();
    }

    private static String strip(String s) {
        s = s.trim();
        return s.endsWith("/") ? s.substring(0, s.length() - 1) : s;
    }

    /** For tests only. */
    static Config fromProperties(Properties p) {
        return new Config(p);
    }

    static Config get() throws IOException {
        File f = new File(PATH);
        long mtime = f.lastModified();   // 0 if missing
        Config c = cached;
        if (c != null && mtime == cachedMtime) {
            return c;
        }
        Properties p = new Properties();
        if (f.isFile()) {
            try (InputStream in = new FileInputStream(f)) {
                p.load(in);
            }
        }
        c = new Config(p);
        for (String u : new String[] { c.apiUrl, c.restUrl, c.ssoBaseUrl }) {
            if (!u.startsWith("https://")) {
                throw new IOException("all PMG URLs must be https://");
            }
        }
        cached = c;
        cachedMtime = mtime;
        return c;
    }
}
