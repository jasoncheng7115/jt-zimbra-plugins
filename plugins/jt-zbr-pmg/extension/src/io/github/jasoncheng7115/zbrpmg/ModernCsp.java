package io.github.jasoncheng7115.zbrpmg;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import org.json.JSONObject;

import com.zimbra.cs.account.Config;
import com.zimbra.cs.account.Domain;
import com.zimbra.cs.account.Entry;
import com.zimbra.cs.account.Provisioning;

/**
 * Zimbra 10.1.23 and later send a Content Security Policy with the Modern web client. Without the PMG addresses in it the
 * quarantine does not show inside the tab (frame-src) and leaving Zimbra does not sign out of PMG (connect-src), and nobody
 * sees why. This check reads the policy only; the administrator changes it.
 */
final class ModernCsp {

    static final String MODE = "zimbraReverseProxyModernCSP", POLICY = "zimbraReverseProxyModernCSPPolicy";
    private static final String ZIMLET = "jt_zbr_pmg_modern";
    private static final int MAX_DOMAINS = 5000, MAX_NAMES = 12;

    private ModernCsp() {
    }

    /** The checklist item, or null when there is nothing to say (no Modern zimlet, a Zimbra without this policy, switched off). */
    static JSONObject check(io.github.jasoncheng7115.zbrpmg.Config cfg, String redirectUrl) throws Exception {
        Provisioning prov = Provisioning.getInstance();
        String sso = TabPage.origin(cfg.ssoBaseUrl);
        if (sso == null || prov.getZimlet(ZIMLET) == null) {
            return null;
        }
        String gui = TabPage.origin(redirectUrl);
        if (gui == null) {
            gui = sso.replaceFirst(":\\d+$", "") + ":8006";
        }
        Config all = prov.getConfig();
        boolean any = false;
        Set<String> lacks = new LinkedHashSet<>();
        List<String> where = new ArrayList<>();
        if (enforced(all)) {
            any = true;
            String m = missing(all.getAttr(POLICY), sso, gui);
            if (!m.isEmpty()) {
                lacks.add(m);
                where.add("*");
            }
        }
        int n = 0;
        for (Domain d : prov.getAllDomains()) {
            if (++n > MAX_DOMAINS) {
                break;
            }
            // only a domain with a policy or a mode of its own; the others follow the global one
            if (d.getAttr(POLICY, false) == null && d.getAttr(MODE, false) == null || !enforced(d)) {
                continue;
            }
            any = true;
            String m = missing(d.getAttr(POLICY), sso, gui);
            if (!m.isEmpty()) {
                lacks.add(m);
                where.add(d.getName());
            }
        }
        if (!any) {
            return null;
        }
        if (where.isEmpty()) {
            return Status.item("csp", "ok");
        }
        int more = where.size() - MAX_NAMES;
        String names = String.join(", ", more > 0 ? where.subList(0, MAX_NAMES) : where) + (more > 0 ? ", ... (" + where.size() + ")" : "");
        return Status.item("csp", "warn", lacks.iterator().next(), names);
    }

    private static boolean enforced(Entry e) {
        return "enforce".equals(e.getAttr(MODE)) && e.getAttr(POLICY) != null;
    }

    /** What has to be added, such as "frame-src https://pmg:8006; connect-src https://pmg:8007"; "" when nothing is missing. */
    static String missing(String policy, String sso, String gui) {
        List<String> frame = new ArrayList<>();
        for (String o : new LinkedHashSet<>(List.of(sso, gui))) {
            if (!allows(policy, o, "frame-src", "child-src", "default-src")) {
                frame.add(o);
            }
        }
        List<String> out = new ArrayList<>();
        if (!frame.isEmpty()) {
            out.add("frame-src " + String.join(" ", frame));
        }
        if (!allows(policy, sso, "connect-src", "default-src")) {
            out.add("connect-src " + sso);
        }
        return String.join("; ", out);
    }

    /** The first of these directives that the policy has decides, as in a browser; none of them: everything is allowed. */
    static boolean allows(String policy, String origin, String... names) {
        for (String name : names) {
            for (String part : (policy == null ? "" : policy).split(";")) {
                String[] w = part.trim().split("\\s+");
                if (!w[0].equalsIgnoreCase(name)) {
                    continue;
                }
                for (int i = 1; i < w.length; i++) {
                    if (matches(w[i].toLowerCase(Locale.ROOT), origin)) {
                        return true;
                    }
                }
                return false;   // a browser reads only the first one of the same name
            }
        }
        return true;
    }

    /** A source such as "*", "https:", "https://*.example.com:8007", "pmg.example.com:*" against https://host[:port]. */
    private static boolean matches(String src, String origin) {
        if (src.equals("*") || src.equals("https:")) {
            return true;
        }
        if (src.startsWith("'") || src.contains("://") && !src.startsWith("https://") && !src.startsWith("http://")) {
            return false;
        }
        String s = src.replaceFirst("^https?://", "");
        int slash = s.indexOf('/');
        if (slash >= 0) {
            if (slash < s.length() - 1) {
                return false;   // only one path, not the whole address
            }
            s = s.substring(0, slash);
        }
        String o = origin.substring("https://".length());
        String host = o.replaceFirst(":\\d+$", ""), port = o.length() > host.length() ? o.substring(host.length() + 1) : "443";
        int c = s.lastIndexOf(':');
        String sh = c >= 0 ? s.substring(0, c) : s, sp = c >= 0 ? s.substring(c + 1) : "443";
        boolean hostOk = sh.equals("*") || (sh.startsWith("*.") ? host.endsWith(sh.substring(1)) : sh.equals(host));
        return hostOk && (sp.equals("*") || sp.equals(port));
    }
}
