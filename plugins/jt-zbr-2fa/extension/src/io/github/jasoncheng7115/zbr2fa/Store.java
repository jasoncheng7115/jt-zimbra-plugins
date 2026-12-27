package io.github.jasoncheng7115.zbr2fa;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;

import com.zimbra.common.account.ZAttrProvisioning;
import com.zimbra.common.service.ServiceException;
import com.zimbra.common.util.ZimbraLog;
import com.zimbra.cs.account.Account;
import com.zimbra.cs.account.Provisioning;
import com.zimbra.cs.account.ldap.LdapProvisioning;
import com.zimbra.cs.ephemeral.EphemeralStore;
import com.zimbra.cs.ephemeral.LdapEphemeralStore;

/** Writes to the account's own 2FA attributes (part of Zimbra's schema), and salted hashes of random codes. */
final class Store {

    static final SecureRandom RNG = new SecureRandom();

    private Store() {
    }

    /** The attributes are "immutable" for normal requests: only server code may write them. */
    static void put(Account a, Map<String, Object> attrs) throws ServiceException {
        Provisioning.getInstance().modifyAttrs(a, attrs, false);
    }

    /**
     * Forgets every session of the account. The validity value alone is not enough: some of Zimbra's pages look only at
     * whether a session is registered. With sessions kept outside LDAP their list cannot be read; the value still counts.
     */
    static void forgetSessions(Account a) throws ServiceException {
        Provisioning prov = Provisioning.getInstance();
        if (prov instanceof LdapProvisioning && EphemeralStore.getFactory().getStore() instanceof LdapEphemeralStore) {
            try {
                forgetInLdap((LdapProvisioning) prov, a);
            } catch (ServiceException e) {   // one of them has just run out: LDAP takes the change as a whole or not at all
                ZimbraLog.account.debug("sessions changed meanwhile", e);
                forgetInLdap((LdapProvisioning) prov, a);
            }
        }
    }

    private static void forgetInLdap(LdapProvisioning prov, Account a) throws ServiceException {
        prov.reload(a);
        String[] all = a.getMultiAttr(ZAttrProvisioning.A_zimbraAuthTokens, false, true);   // the values as they are in LDAP
        if (all.length > 0) {
            Map<String, Object> m = new HashMap<>();
            m.put("-" + ZAttrProvisioning.A_zimbraAuthTokens, all);
            prov.modifyEphemeralAttrsInLdap(a, m);
        }
    }

    /** Reads the account again: another server or request may have changed it. When LDAP is down, the known state counts. */
    static void refresh(Account a) {
        try {
            Provisioning.getInstance().reload(a);
        } catch (ServiceException e) {
            ZimbraLog.account.warn("%s: account not read again", JtZbr2faExtension.PRODUCT, e);
        }
    }

    static String random(String alphabet, int length) {
        StringBuilder sb = new StringBuilder(length);
        for (int i = 0; i < length; i++) {
            sb.append(alphabet.charAt(RNG.nextInt(alphabet.length())));
        }
        return sb.toString();
    }

    /** One SHA-256 is enough here: the input is random (over 64 bits), not a password chosen by a person. */
    static String hash(String value) {
        byte[] salt = new byte[16];
        RNG.nextBytes(salt);
        return b64(salt) + "." + b64(digest(salt, value));
    }

    static boolean matches(String stored, String value) {
        int dot = stored == null ? -1 : stored.indexOf('.');
        if (dot < 0) {
            return false;
        }
        try {
            byte[] salt = Base64.getUrlDecoder().decode(stored.substring(0, dot));
            return MessageDigest.isEqual(Base64.getUrlDecoder().decode(stored.substring(dot + 1)), digest(salt, value));
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    private static byte[] digest(byte[] salt, String value) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            md.update(salt);
            return md.digest(value.getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    /** For looking up a long random token without keeping it. */
    static String digest(String token) {
        return b64(digest(new byte[0], token));
    }

    static String b64(byte[] b) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(b);
    }

    static String b64(String s) {
        return b64(s.getBytes(StandardCharsets.UTF_8));
    }

    static String unb64(String s) {
        return new String(Base64.getUrlDecoder().decode(s), StandardCharsets.UTF_8);
    }
}
