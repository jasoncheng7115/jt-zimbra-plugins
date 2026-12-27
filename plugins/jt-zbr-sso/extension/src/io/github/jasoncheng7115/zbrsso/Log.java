package io.github.jasoncheng7115.zbrsso;

import com.zimbra.common.util.ZimbraLog;
import com.zimbra.cs.account.Account;

/** One line in audit.log for everything that opens or changes access. Never a code, password, token or secret. */
final class Log {

    private Log() {
    }

    static void event(String what, Account a) {
        ZimbraLog.security.info("%s: %s, account=%s", JtZbrSsoExtension.PRODUCT, what, a.getName());
    }

    static void warn(String what, Account a) {
        ZimbraLog.security.warn("%s: %s, account=%s", JtZbrSsoExtension.PRODUCT, what, a.getName());
    }
}
