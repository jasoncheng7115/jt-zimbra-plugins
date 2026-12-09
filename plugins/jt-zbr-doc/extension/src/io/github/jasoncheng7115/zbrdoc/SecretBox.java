package io.github.jasoncheng7115.zbrdoc;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Encrypts per-server secrets (for later connectors, e.g. an ONLYOFFICE JWT secret) before they are stored in LDAP
 * (AES-256-GCM). The admin zimlet's config reaches every admin-console user, so nothing is stored in plain text.
 * Key: {@link Keys#secretKey()}. The associated data binds a ciphertext to "jt-zbr-doc|server id|URL".
 */
final class SecretBox {

    private static final SecureRandom RNG = new SecureRandom();

    private SecretBox() {
    }

    static String seal(String plain, String aad) throws Exception {
        return seal(Keys.secretKey(), plain, aad);
    }

    static String open(String sealed, String aad) {
        try {
            return open(Keys.secretKey(), sealed, aad);
        } catch (Exception e) {
            return null;
        }
    }

    static String seal(byte[] key, String plain, String aad) throws Exception {
        byte[] iv = new byte[12];
        RNG.nextBytes(iv);
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, iv));
        c.updateAAD(aad.getBytes(StandardCharsets.UTF_8));
        byte[] ct = c.doFinal(plain.getBytes(StandardCharsets.UTF_8));
        byte[] out = new byte[iv.length + ct.length];
        System.arraycopy(iv, 0, out, 0, iv.length);
        System.arraycopy(ct, 0, out, iv.length, ct.length);
        return "v1:" + Base64.getEncoder().encodeToString(out);
    }

    /** @return the plain text, or null when it cannot be decrypted (key replaced, tampered, moved). */
    static String open(byte[] key, String sealed, String aad) {
        try {
            if (sealed == null || !sealed.startsWith("v1:")) {
                return null;
            }
            byte[] in = Base64.getDecoder().decode(sealed.substring(3));
            if (in.length < 12 + 16) {
                return null;
            }
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, Arrays.copyOfRange(in, 0, 12)));
            c.updateAAD(aad.getBytes(StandardCharsets.UTF_8));
            return new String(c.doFinal(Arrays.copyOfRange(in, 12, in.length)), StandardCharsets.UTF_8);
        } catch (Exception e) {
            return null;
        }
    }
}
