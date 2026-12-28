package io.github.jasoncheng7115.zbr2fa;

import java.lang.reflect.Field;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

import javax.servlet.ServletContext;

import com.zimbra.common.account.ZAttrProvisioning;
import com.zimbra.common.service.ServiceException;
import com.zimbra.common.util.ZimbraLog;
import com.zimbra.cs.account.Domain;
import com.zimbra.cs.account.Provisioning;

/**
 * Whether users see our login page or Zimbra's: a setting of Zimbra, zimbraWebClientLoginURL, for all domains that have
 * none of their own (a domain with jt-zbr-sso has one). Zimbra's page stays at /?ignoreLoginURL=1.
 */
final class LoginPage {

    static final String ADDRESS = WebHandler.PATH + "/login";
    private static final String SETTING = ZAttrProvisioning.A_zimbraWebClientLoginURL;
    private static final String TAG = "com.zimbra.cs.taglib.tag.GetDomainInfoTag";

    private LoginPage() {
    }

    /** @return on, off, or other: somebody else's login page is set */
    static String state(Provisioning prov) throws ServiceException {
        String now = prov.getConfig().getAttr(SETTING, "");
        return now.isEmpty() ? "off" : now.equals(ADDRESS) ? "on" : "other";
    }

    /** Domains with an address of their own, which the switch does not change. */
    static int others(Provisioning prov) throws ServiceException {
        int n = 0;
        for (Domain d : prov.getAllDomains()) {
            String own = d.getAttr(SETTING, false);
            n += own == null || own.isEmpty() || own.equals(ADDRESS) ? 0 : 1;
        }
        return n;
    }

    static void set(Provisioning prov, boolean on, ServletContext web) throws ServiceException, Http.Reject {
        String now = state(prov);
        if (on && !"/".equals(prov.getLocalServer().getAttr(ZAttrProvisioning.A_zimbraMailURL, "/"))) {
            throw new Http.Reject(409, "mail_url");   // Zimbra would put that path in front of our address
        }
        if ("other".equals(now)) {
            throw new Http.Reject(409, "login_other");
        }
        if (on != "on".equals(now)) {
            Map<String, Object> m = new HashMap<>();
            m.put(SETTING, on ? ADDRESS : "");
            prov.modifyAttrs(prov.getConfig(), m, true);
        }
        for (Domain d : on ? Collections.<Domain>emptyList() : prov.getAllDomains()) {
            if (ADDRESS.equals(d.getAttr(SETTING, false))) {   // set by hand for one domain
                Map<String, Object> m = new HashMap<>();
                m.put(SETTING, "");
                prov.modifyAttrs(d, m, true);
            }
        }
        forget(web);
    }

    /**
     * Zimbra's login page keeps the settings of a domain for an hour. This makes it forget them. Only a cache in memory; when
     * a newer Zimbra keeps it elsewhere, the page is right after an hour or a restart.
     */
    private static void forget(ServletContext own) {
        try {
            for (String path : new String[] {"/zimbra", "/"}) {
                ServletContext web = own.getContext(path);
                if (web != null && web != own) {
                    Field f;
                    try {
                        f = Class.forName(TAG, true, web.getClassLoader()).getDeclaredField("mCache");
                    } catch (ClassNotFoundException e) {
                        continue;
                    }
                    f.setAccessible(true);
                    ((Map<?, ?>) f.get(null)).clear();
                    return;
                }
            }
        } catch (ReflectiveOperationException | RuntimeException e) {
            ZimbraLog.extensions.warn("%s: the login page keeps the old settings for up to an hour", JtZbr2faExtension.PRODUCT, e);
        }
    }
}
