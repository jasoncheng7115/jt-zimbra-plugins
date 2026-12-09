package io.github.jasoncheng7115.zbrdoc;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

import com.zimbra.cs.account.Account;
import com.zimbra.cs.account.Domain;
import com.zimbra.cs.account.Provisioning;
import com.zimbra.cs.httpclient.URLUtil;

/** Shared decisions of the core: public URL, language, format list, modification time. */
final class Core {

    private static final DateTimeFormatter ISO_MS = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.ROOT)
        .withZone(ZoneOffset.UTC);

    private Core() {
    }

    /**
     * Zimbra's public URL (origin) for WOPISrc and the proof-key check: the configured zimbraUrl, otherwise the
     * public URL of the opener's domain (zimbraPublicServiceHostname etc.). Must be the same for the launch and every
     * later request, so it depends only on the settings and the opener.
     */
    static String publicBase(Account opener, Settings cfg) throws Exception {
        if (!cfg.zimbraUrl().isEmpty()) {
            return cfg.zimbraUrl();
        }
        Provisioning prov = Provisioning.getInstance();
        Domain d = prov.getDomain(opener);
        return Settings.zimbraUrl(URLUtil.getPublicURLForDomain(prov.getLocalServer(), d, "", true));
    }

    /** Editor language: zh-TW, ja or en, from the user's Zimbra locale. */
    static String lang(Account acct) {
        String l = acct.getAttr(Provisioning.A_zimbraPrefLocale, "");
        l = l == null ? "" : l.toLowerCase(Locale.ROOT);
        if (l.startsWith("zh")) {
            return "zh-TW";
        }
        if (l.startsWith("ja")) {
            return "ja";
        }
        return "en";
    }

    /**
     * LastModifiedTime for WOPI (ISO 8601 with milliseconds). Zimbra keeps item dates in whole seconds, so the
     * millisecond part carries version % 1000: two revisions saved within the same second still get different values,
     * and the save-conflict check (X-*-WOPI-Timestamp) notices the newer one.
     */
    static String lastModified(long dateMs, int version) {
        long base = (dateMs / 1000L) * 1000L;
        return ISO_MS.format(Instant.ofEpochMilli(base + Math.floorMod(version, 1000)));
    }

    /** Same moment? (ISO strings compared as instants; unparseable values compared as text.) */
    static boolean sameTime(String a, String b) {
        try {
            return Instant.parse(a.trim()).toEpochMilli() == Instant.parse(b.trim()).toEpochMilli();
        } catch (Exception e) {
            return a.trim().equals(b.trim());
        }
    }

    /**
     * Formats the user may open: ext → {view, edit}. A format belongs to the server the settings route it to
     * (format table, else the default server), must be supported by that server, and allowed by the administrator.
     * viewOnly: edit is false everywhere.
     */
    static Map<String, boolean[]> formats(Settings cfg) {
        Map<String, boolean[]> out = new TreeMap<>();
        for (Settings.Server s : cfg.servers()) {
            Connector c = Connectors.get(s.type);
            if (c == null) {
                continue;
            }
            Connector.Formats f = c.formats(s);
            if (!f.ok()) {
                continue;
            }
            for (String ext : f.all()) {
                Settings.Server route = cfg.serverFor(ext);
                if (route == null || !route.id.equals(s.id) || !cfg.formatAllowed(ext)) {
                    continue;
                }
                boolean view = f.canView(ext);
                boolean edit = f.canEdit(ext) && !cfg.viewOnly();
                if (view || edit) {
                    out.put(ext, new boolean[] { view || edit, edit });
                }
            }
        }
        return out;
    }
}
