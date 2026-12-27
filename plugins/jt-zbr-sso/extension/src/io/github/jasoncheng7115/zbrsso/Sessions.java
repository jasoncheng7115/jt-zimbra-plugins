package io.github.jasoncheng7115.zbrsso;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.zimbra.common.service.ServiceException;
import com.zimbra.common.util.ZimbraLog;
import com.zimbra.cs.account.Account;
import com.zimbra.cs.account.AuthToken;
import com.zimbra.cs.account.AuthTokenException;
import com.zimbra.cs.service.AuthProvider;

import io.github.jasoncheng7115.zbrsso.Provider.Refused;
import io.github.jasoncheng7115.zbrsso.lib.nimbus.jwt.JWTClaimsSet;

/**
 * Logout by the provider (OpenID Connect Back-Channel Logout): which web client session was opened by which session there.
 * Only in memory and only on the server of the login. When the session is not known here, all web sessions of the person
 * end: one logout too many does less harm than one too few.
 */
final class Sessions {

    private static final int MAX = 20_000;
    /** One session at the provider can open several here, for example in two windows. */
    private static final int MAX_EACH = 10;
    private static final Map<String, List<String>> OPEN = new Bounded<>(MAX);
    /** Logout messages that were carried out: each counts once. */
    private static final Set<String> DONE = Collections.newSetFromMap(new Bounded<>(MAX));

    private Sessions() {
    }

    private static String key(DomainSettings s, Object sid) {
        return sid instanceof String && !((String) sid).isEmpty() ? Rand.sha256(s.domain + "\n" + s.issuer + "\n" + sid) : null;
    }

    /** After a login. The entry stays after a logout here: the provider tells us about that logout too. */
    static void note(DomainSettings s, JWTClaimsSet idToken, AuthToken session) {
        String k = key(s, idToken.getClaim("sid"));
        if (k == null) {
            return;
        }
        try {
            String t = session.getEncoded();
            synchronized (OPEN) {
                List<String> l = OPEN.computeIfAbsent(k, x -> new ArrayList<>());
                if (l.size() >= MAX_EACH) {
                    l.remove(0);
                }
                l.add(t);
            }
        } catch (AuthTokenException e) {
            ZimbraLog.account.warn("%s: a logout by the provider will end all sessions", JtZbrSsoExtension.PRODUCT, e);
        }
    }

    /** @param c a logout token that {@link Provider#verifyLogout} has accepted. */
    static void end(DomainSettings s, JWTClaimsSet c) throws Refused, ServiceException {
        String once = Rand.sha256(s.domain + "\n" + s.issuer + "\n" + c.getJWTID());
        synchronized (DONE) {
            if (DONE.contains(once)) {
                throw new Refused("token_used");
            }
        }
        String k = key(s, c.getClaim("sid"));
        List<String> known;
        synchronized (OPEN) {
            known = k == null ? null : OPEN.get(k);
            known = known == null ? null : new ArrayList<>(known);
        }
        if (known != null) {
            for (String t : known) {
                endOne(t);
            }
        } else {
            all(s, c);
        }
        synchronized (DONE) {   // only now: after an error the provider may send it again
            DONE.add(once);
        }
    }

    private static void endOne(String encoded) throws ServiceException {
        try {
            AuthToken at = AuthProvider.getAuthToken(encoded);
            if (at != null && !at.isExpired() && at.isRegistered()) {
                at.deRegister();
                Log.event("web session ended by the identity provider", at.getAccount());
            }
        } catch (AuthTokenException e) {
            throw ServiceException.FAILURE("session not ended", e);
        }
    }

    private static void all(DomainSettings s, JWTClaimsSet c) throws Refused, ServiceException {
        if (c.getSubject() == null || !"sub".equals(s.subjectClaim)) {
            ZimbraLog.account.info("%s: logout by the provider for a session not known here, domain=%s", JtZbrSsoExtension.PRODUCT, s.domain);
            return;
        }
        Account a = Link.holder(Link.person(s, Link.subject(s, c)));
        if (a != null && s.domain.equalsIgnoreCase(a.getDomainName())) {
            Link.endSessions(a);
            Log.event("all web sessions ended by the identity provider", a);
        }
    }
}
