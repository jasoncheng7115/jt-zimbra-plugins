package io.github.jasoncheng7115.zbr2fa;

import java.util.Map;

import com.zimbra.common.service.ServiceException;
import com.zimbra.cs.account.Account;
import com.zimbra.cs.account.AccountServiceException;
import com.zimbra.cs.account.AuthToken;
import com.zimbra.cs.account.AuthTokenException;

/**
 * Changes that weaken the protection (turn it off, make an app password, make backup codes) need a code, even in a
 * running session: a stolen session alone must not be enough. One code is good for ten minutes in that session.
 */
final class Confirmed {

    static final int MAX = 20_000;
    static final long GOOD_FOR_MS = 10 * 60_000L;
    private static final Map<String, Long> UNTIL = new Bounded<>(MAX);

    private Confirmed() {
    }

    /** @param code of the authenticator app, or a backup code; null when the request has none */
    static void need(Account a, AuthToken session, String code) throws ServiceException {
        String k = keyOf(session);
        synchronized (UNTIL) {
            Long until = UNTIL.get(k);
            if (until != null && until > System.currentTimeMillis()) {
                return;
            }
        }
        if (code == null || code.isEmpty()) {
            throw AccountServiceException.TWO_FACTOR_AUTH_REQUIRED();
        }
        new SecondStep(a, a.getName()).authenticate(code);
        note(session);
    }

    /** For everything that weakens the protection: only the user, not an administrator viewing the mailbox; with a code. */
    static void needOwn(Account a, AuthToken session, String code) throws ServiceException {
        if (session == null || session.isDelegatedAuth() || !a.getId().equals(session.getAccountId())) {
            throw ServiceException.PERM_DENIED("only the user can do this; administrators reset the account instead");
        }
        needSetUp(a);
        need(a, session, code);
    }

    static void needSetUp(Account a) throws ServiceException {
        if (!new SecondStep(a, a.getName()).isSetUp()) {
            throw ServiceException.PERM_DENIED("two-factor authentication is not set up");
        }
    }

    static void note(AuthToken session) throws ServiceException {
        String k = keyOf(session);
        synchronized (UNTIL) {
            UNTIL.put(k, System.currentTimeMillis() + GOOD_FOR_MS);
        }
    }

    private static String keyOf(AuthToken session) throws ServiceException {
        try {
            return Store.digest(session.getEncoded());
        } catch (AuthTokenException e) {
            throw ServiceException.FAILURE("session token", e);
        }
    }
}
