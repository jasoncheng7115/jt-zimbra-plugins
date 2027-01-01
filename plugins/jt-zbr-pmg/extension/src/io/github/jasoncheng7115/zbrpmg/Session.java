package io.github.jasoncheng7115.zbrpmg;

import com.zimbra.common.service.ServiceException;
import com.zimbra.cs.account.Account;
import com.zimbra.cs.account.AuthToken;
import com.zimbra.cs.account.Provisioning;

/** What counts as a session. The same file is in several plugins; tools/shared/half_token_test.py tests all of them. */
final class Session {

    private Session() {
    }

    /**
     * A finished login that is still good. Zimbra also gives out tokens for the next request only (the password was right and
     * the code is still missing, the second step is being set up, a new password is being chosen): those are no session.
     * Sessions from before the last change of the password have ended too. An account that is gone or not active is left to
     * the caller, who answers and records it.
     */
    static boolean good(AuthToken at) {
        try {
            if (at == null || at.getUsage() != AuthToken.Usage.AUTH || at.isExpired() || !at.isRegistered()) {
                return false;
            }
            Account a = Provisioning.getInstance().getAccountById(at.getAccountId());
            return a == null || a.checkAuthTokenValidityValue(at);
        } catch (ServiceException | RuntimeException e) {
            return false;
        }
    }
}
