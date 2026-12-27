package io.github.jasoncheng7115.zbrsso;

import java.lang.reflect.Field;
import java.net.URI;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import javax.servlet.ServletContext;

import org.json.JSONException;

import com.google.common.cache.Cache;
import com.zimbra.common.account.ZAttrProvisioning;
import com.zimbra.common.service.ServiceException;
import com.zimbra.common.util.ZimbraLog;
import com.zimbra.cs.account.Domain;
import com.zimbra.cs.account.Provisioning;

/**
 * Zimbra refuses forms that come from another web server, except from the hosts in zimbraCsrfAllowedRefererHosts. The
 * answer of a SAML provider is such a form, so its host goes into this list of the mail domain, and out of it again when it
 * is no longer needed. Only what was added here is taken out.
 */
final class Referers {

    private static final String ATTR = ZAttrProvisioning.A_zimbraCsrfAllowedRefererHosts;

    private Referers() {
    }

    private static String host(DomainSettings s) {
        return URI.create(s.samlUrl).getHost().toLowerCase(Locale.ROOT);
    }

    /** As Zimbra's filter looks: in the global list, and in the one of the domain it finds by the host of the web client. */
    static boolean allowed(Provisioning prov, Domain d, DomainSettings s) throws ServiceException {
        return prov.getConfig().getMultiAttrSet(ATTR).contains(host(s)) || d.getMultiAttrSet(ATTR).contains(host(s)) && found(prov, d, s);
    }

    /** Does Zimbra take the host of the web client for this mail domain, or is the provider in the global list? */
    static boolean usable(Provisioning prov, Domain d, DomainSettings s) throws ServiceException {
        return found(prov, d, s) || prov.getConfig().getMultiAttrSet(ATTR).contains(host(s));
    }

    private static boolean found(Provisioning prov, Domain d, DomainSettings s) throws ServiceException {
        Domain x = prov.getDomainByVirtualHostname(s.host());
        return x == null ? d.getName().equals(s.host()) : Objects.equals(x.getId(), d.getId());
    }

    /** The entry as it stands in the list: Zimbra compares the hosts letter by letter, but LDAP does not take both. */
    private static String entry(Set<String> list, String host) {
        for (String x : list) {
            if (x.equalsIgnoreCase(host)) {
                return x;
            }
        }
        return null;
    }

    /**
     * Makes the list in LDAP fit.
     *
     * @param s the new settings, or null when they are removed
     * @param added what was added here before
     * @return what is added here from now on
     */
    static List<String> fit(Domain d, DomainSettings s, List<String> added) throws ServiceException, JSONException {
        Set<String> needed = new LinkedHashSet<>();
        for (DomainSettings x : new DomainSettings[] {s, s == null ? null : s.next()}) {
            if (x != null && x.saml) {
                needed.add(host(x));
            }
        }
        Set<String> there = d.getMultiAttrSet(ATTR);
        List<String> now = new ArrayList<>();
        List<String> plus = new ArrayList<>();
        List<String> minus = new ArrayList<>();
        for (String h : needed) {
            String x = entry(there, h);
            if (!h.equals(x)) {
                plus.add(h);
            }
            if (x != null && !h.equals(x)) {   // somebody else's, in capitals: put right, and it stays theirs
                minus.add(x);
            }
            if (x == null || added.contains(h)) {
                now.add(h);
            }
        }
        for (String h : added) {
            if (!needed.contains(h) && there.contains(h)) {
                minus.add(h);
            }
        }
        change(d, "-", minus);
        change(d, "+", plus);
        return now;
    }

    private static void change(Domain d, String sign, List<String> hosts) throws ServiceException {
        if (!hosts.isEmpty()) {
            Map<String, Object> m = new HashMap<>();
            m.put(sign + ATTR, hosts.toArray(new String[0]));
            Provisioning.getInstance().modifyAttrs(d, m, true);
        }
    }

    /**
     * Zimbra's filter remembers the list for an hour. Called when a login starts, so that the answer finds the new list, on
     * every server. When a newer Zimbra keeps it elsewhere, the first logins after a change are refused (403) for an hour.
     */
    static void forget(ServletContext own, String host) {
        try {
            Object handler = own.getClass().getMethod("getContextHandler").invoke(own);
            Object servlets = handler.getClass().getMethod("getServletHandler").invoke(handler);
            for (Object holder : (Object[]) servlets.getClass().getMethod("getFilters").invoke(servlets)) {
                Object filter = holder.getClass().getMethod("getFilter").invoke(holder);
                if (filter instanceof com.zimbra.cs.servlet.CsrfFilter) {
                    Field f = com.zimbra.cs.servlet.CsrfFilter.class.getDeclaredField("domainAllowedRefHosts");
                    f.setAccessible(true);
                    ((Cache<?, ?>) f.get(filter)).invalidate(host);
                }
            }
        } catch (ReflectiveOperationException | RuntimeException e) {
            ZimbraLog.extensions.warn("%s: Zimbra keeps the old list of allowed hosts for up to an hour", JtZbrSsoExtension.PRODUCT, e);
        }
    }
}
