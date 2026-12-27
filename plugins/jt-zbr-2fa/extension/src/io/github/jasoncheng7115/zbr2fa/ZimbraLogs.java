package io.github.jasoncheng7115.zbr2fa;

import com.zimbra.common.util.ZimbraLog;
import com.zimbra.cs.account.Account;

/** One line in audit.log for everything that changes or attacks the second step. Never a code, password or key. */
final class ZimbraLogs {

    private ZimbraLogs() {
    }

    static void event(String what, Account a) {
        ZimbraLog.security.info("%s: %s, account=%s", JtZbr2faExtension.PRODUCT, what, a.getName());
    }

    static void warn(String what, Account a) {
        ZimbraLog.security.warn("%s: %s, account=%s", JtZbr2faExtension.PRODUCT, what, a.getName());
    }
}
