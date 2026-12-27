package io.github.jasoncheng7115.zbrsso;

import java.lang.reflect.Field;
import java.util.Map;

import javax.servlet.ServletContext;

import com.zimbra.common.util.ZimbraLog;

/**
 * Zimbra's login page keeps the settings of a domain for an hour, so after a change it would go on showing the form for a
 * password that is no longer accepted (or go on sending people to a provider that is switched off). This makes the page
 * forget them. Only a cache in memory; when a newer Zimbra keeps it elsewhere, the page is right after an hour or a restart.
 */
final class LoginPageCache {

    private static final String TAG = "com.zimbra.cs.taglib.tag.GetDomainInfoTag";

    private LoginPageCache() {
    }

    /** @return false when it could not be done: the administrator is told to restart mailboxd. */
    static boolean forget(ServletContext own) {
        try {
            for (String path : new String[] {"/zimbra", "/"}) {
                ServletContext web = own.getContext(path);
                if (web == null || web == own) {
                    continue;
                }
                Class<?> tag;
                try {
                    tag = Class.forName(TAG, true, web.getClassLoader());
                } catch (ClassNotFoundException e) {
                    continue;
                }
                Field f = tag.getDeclaredField("mCache");
                f.setAccessible(true);
                ((Map<?, ?>) f.get(null)).clear();
                return true;
            }
        } catch (ReflectiveOperationException | RuntimeException e) {
            ZimbraLog.extensions.warn("%s: the login page keeps the old settings for up to an hour", JtZbrSsoExtension.PRODUCT, e);
        }
        return false;
    }
}
