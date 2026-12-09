package io.github.jasoncheng7115.zbrdoc;

import java.nio.charset.StandardCharsets;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import com.zimbra.cs.account.Provisioning;

/**
 * Keys derived from zimbraAuthTokenKey (the version with the lowest number): a server-side secret that every mailbox
 * server has and only global administrators can read. Nothing secret is stored in the settings; every mailbox server
 * derives the same keys. If Zimbra's key is replaced, tokens and sealed secrets become invalid (expected).
 *
 *   token key   = HMAC(authTokenKey, "jt-zbr-doc token v1|" + generation)   WOPI access tokens
 *   forward key = HMAC(authTokenKey, "jt-zbr-doc fwd v1")                    requests between mailbox servers
 *   secret key  = HMAC(authTokenKey, "jt-zbr-doc secrets v1")                {@link SecretBox}
 */
final class Keys {

    private Keys() {
    }

    static byte[] tokenKey(int generation) throws Exception {
        return derive(base(), "jt-zbr-doc token v1|" + generation);
    }

    static byte[] forwardKey() throws Exception {
        return derive(base(), "jt-zbr-doc fwd v1");
    }

    static byte[] secretKey() throws Exception {
        return derive(base(), "jt-zbr-doc secrets v1");
    }

    static byte[] derive(byte[] base, String label) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(base, "HmacSHA256"));
        return mac.doFinal(label.getBytes(StandardCharsets.UTF_8));
    }

    /** zimbraAuthTokenKey values look like "version:hex"; the one with the lowest version is used. */
    static byte[] base() throws Exception {
        return pick(Provisioning.getInstance().getConfig().getMultiAttr(Provisioning.A_zimbraAuthTokenKey));
    }

    static byte[] pick(String[] vals) {
        String best = null;
        long bestVer = Long.MAX_VALUE;
        for (String v : vals == null ? new String[0] : vals) {
            int i = v.indexOf(':');
            long ver;
            try {
                ver = i > 0 ? Long.parseLong(v.substring(0, i)) : 0;
            } catch (NumberFormatException e) {
                ver = 0;
            }
            if (ver < bestVer) {
                bestVer = ver;
                best = i > 0 ? v.substring(i + 1) : v;
            }
        }
        if (best == null || best.length() < 32) {
            throw new IllegalStateException("no server secret");
        }
        return best.getBytes(StandardCharsets.UTF_8);
    }
}
