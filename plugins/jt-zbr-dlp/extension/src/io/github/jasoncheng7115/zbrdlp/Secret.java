package io.github.jasoncheng7115.zbrdlp;

import com.zimbra.common.service.ServiceException;
import com.zimbra.cs.account.Provisioning;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Encrypts the key of the AI server (AES-256-GCM): the settings are in the configuration of a zimlet, which administrators of a single domain can
 * read as well. The encryption key comes from zimbraAuthTokenKey, the same on every server. The address of the AI server is bound to it, so the
 * stored value is of no use with another address.
 */
final class Secret {

    private static final SecureRandom RANDOM = new SecureRandom();

    private Secret() { }

    static String seal(String plain, String address) throws GeneralSecurityException, ServiceException { return seal(plain, address, base()); }

    /** @return the plain text, or null when it cannot be decrypted (new key of this Zimbra, another address, changed) */
    static String open(String sealed, String address) {
        try { return open(sealed, address, base()); } catch (ServiceException e) { return null; }
    }

    private static byte[] base() throws ServiceException { return SettingsSig.base(Provisioning.getInstance().getConfig().getMultiAttr(Provisioning.A_zimbraAuthTokenKey)); }

    static String seal(String plain, String address, byte[] base) throws GeneralSecurityException {
        byte[] iv = new byte[12];
        RANDOM.nextBytes(iv);
        byte[] c = cipher(Cipher.ENCRYPT_MODE, iv, address, base).doFinal(plain.getBytes(StandardCharsets.UTF_8)), out = Arrays.copyOf(iv, 12 + c.length);
        System.arraycopy(c, 0, out, 12, c.length);
        return "v1:" + Base64.getEncoder().encodeToString(out);
    }

    static String open(String sealed, String address, byte[] base) {
        try {
            byte[] b = Base64.getDecoder().decode(sealed.substring(3));
            return new String(cipher(Cipher.DECRYPT_MODE, Arrays.copyOf(b, 12), address, base).doFinal(b, 12, b.length - 12), StandardCharsets.UTF_8);
        } catch (GeneralSecurityException | IllegalArgumentException | IndexOutOfBoundsException e) {
            return null;
        }
    }

    private static Cipher cipher(int mode, byte[] iv, String address, byte[] base) throws GeneralSecurityException {
        Mac m = Mac.getInstance("HmacSHA256");
        m.init(new SecretKeySpec(base, "HmacSHA256"));
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(mode, new SecretKeySpec(m.doFinal("jt-zbr-dlp secrets v1".getBytes(StandardCharsets.US_ASCII)), "AES"), new GCMParameterSpec(128, iv));
        c.updateAAD(address.getBytes(StandardCharsets.UTF_8));
        return c;
    }
}
