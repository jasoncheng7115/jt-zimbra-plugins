package io.github.jasoncheng7115.zbrai;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;

import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

import com.zimbra.cs.account.Provisioning;

/**
 * Encrypts AI server API keys before they are stored in LDAP (AES-256-GCM).
 *
 * The settings live in the admin zimlet's config, which every admin-console user (including
 * delegated domain admins) receives. The encryption key is derived from zimbraAuthTokenKey: a
 * server-side secret shared by all mailbox servers, readable only by global admins (who can read
 * everything anyway). If that key is ever replaced, stored API keys can no longer be decrypted and
 * the settings page asks the administrator to enter them again.
 * The associated data binds a ciphertext to its server id and URL, so it cannot be moved to
 * another server entry.
 */
final class SecretBox {

    private static final SecureRandom RNG = new SecureRandom();

    private SecretBox() {
    }

    static String seal(String plain, String aad) throws Exception {
        byte[] iv = new byte[12];
        RNG.nextBytes(iv);
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.ENCRYPT_MODE, key(), new GCMParameterSpec(128, iv));
        c.updateAAD(aad.getBytes(StandardCharsets.UTF_8));
        byte[] ct = c.doFinal(plain.getBytes(StandardCharsets.UTF_8));
        byte[] out = new byte[iv.length + ct.length];
        System.arraycopy(iv, 0, out, 0, iv.length);
        System.arraycopy(ct, 0, out, iv.length, ct.length);
        return "v1:" + Base64.getEncoder().encodeToString(out);
    }

    /** @return the plain text, or null when it cannot be decrypted (key replaced, tampered). */
    static String open(String sealed, String aad) {
        try {
            if (sealed == null || !sealed.startsWith("v1:")) {
                return null;
            }
            byte[] in = Base64.getDecoder().decode(sealed.substring(3));
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.DECRYPT_MODE, key(), new GCMParameterSpec(128, Arrays.copyOfRange(in, 0, 12)));
            c.updateAAD(aad.getBytes(StandardCharsets.UTF_8));
            return new String(c.doFinal(Arrays.copyOfRange(in, 12, in.length)), StandardCharsets.UTF_8);
        } catch (Exception e) {
            return null;
        }
    }

    /** HMAC-SHA256(zimbraAuthTokenKey with the lowest version, "jt-zbr-ai secrets v1"). */
    private static SecretKeySpec key() throws Exception {
        String[] vals = Provisioning.getInstance().getConfig().getMultiAttr(Provisioning.A_zimbraAuthTokenKey);
        String best = null;
        long bestVer = Long.MAX_VALUE;
        for (String v : vals) {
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
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(best.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        return new SecretKeySpec(mac.doFinal("jt-zbr-ai secrets v1".getBytes(StandardCharsets.UTF_8)), "AES");
    }
}
