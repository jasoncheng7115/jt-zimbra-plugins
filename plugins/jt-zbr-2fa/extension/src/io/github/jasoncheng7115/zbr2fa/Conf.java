package io.github.jasoncheng7115.zbr2fa;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.regex.Pattern;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

import com.zimbra.common.localconfig.LC;
import com.zimbra.common.service.ServiceException;

/**
 * Two small files in /opt/zimbra/conf/jt-zbr-2fa (owner zimbra, mode 600), kept through upgrades of Zimbra:
 *
 *   key        256-bit key that seals the secrets of the authenticator apps in LDAP. All mailbox servers need the same.
 *   sync-name  the name of the login request made for Z-Push (its random part works like a password); optional.
 *
 * The key is in a file, not in LDAP, so that an LDAP dump or backup alone is not enough to make codes.
 */
final class Conf {

    static final Path DIR = Paths.get(LC.zimbra_home.value(), "conf", JtZbr2faExtension.PRODUCT);
    static final Path KEY = DIR.resolve("key");
    static final Path SYNC = DIR.resolve("sync-name");
    private static final Pattern SYNC_NAME = Pattern.compile("JtZbr2fa[A-Za-z]{32}Request");
    private static final int IV = 12;

    private static final SecretKeySpec SPARE = spare();
    private static byte[] key;

    private Conf() {
    }

    interface Question {
        boolean ask() throws ServiceException;
    }

    /** Reads the key; when there is none, makes one, but not if accounts have a sealed secret already. */
    static synchronized void loadKey(Question inUse) throws IOException, ServiceException {
        key = null;
        String text;
        try {
            text = read(KEY);
        } catch (NoSuchFileException e) {
            if (inUse.ask()) {
                throw new IOException("the key file is missing, but accounts were set up with a key", e);
            }
            byte[] fresh = new byte[32];
            Store.RNG.nextBytes(fresh);
            text = Base64.getEncoder().encodeToString(fresh);
            Files.createDirectories(DIR, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
            Files.createFile(KEY, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
            Files.write(KEY, (text + "\n").getBytes(StandardCharsets.US_ASCII), StandardOpenOption.WRITE);
        }
        byte[] k;
        try {
            k = Base64.getDecoder().decode(text);
        } catch (IllegalArgumentException e) {
            throw new IOException("the key file is damaged", e);
        }
        if (k.length != 32) {
            throw new IOException("the key file is damaged");
        }
        key = k;
    }

    private static String read(Path p) throws IOException {
        if (Files.isSymbolicLink(p) || (Files.exists(p, LinkOption.NOFOLLOW_LINKS) && Files.size(p) > 200)) {
            throw new IOException(p.getFileName() + " is not a small plain file");
        }
        return new String(Files.readAllBytes(p), StandardCharsets.US_ASCII).trim();
    }

    /** @return the request name for Z-Push, or null when it is not set up. */
    static String syncName() throws IOException {
        String s;
        try {
            s = read(SYNC);
        } catch (NoSuchFileException e) {
            return null;
        }
        if (!SYNC_NAME.matcher(s).matches()) {
            throw new IOException("sync-name is not valid");
        }
        return s;
    }

    static synchronized boolean hasKey() {
        return key != null;
    }

    /** Tells two keys apart without giving anything away: compare it between mailbox servers. */
    static synchronized String fingerprint() {
        if (key == null) {
            return "";
        }
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            md.update("jt-zbr-2fa key".getBytes(StandardCharsets.US_ASCII));
            byte[] d = md.digest(key);
            return String.format("%02x%02x%02x%02x", d[0], d[1], d[2], d[3]);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    private static synchronized SecretKeySpec aes() throws GeneralSecurityException {
        if (key == null) {
            throw new GeneralSecurityException("no key");
        }
        return new SecretKeySpec(key, "AES");
    }

    /** For something that lives a few minutes: without the key file a login with a one-time code must still work. */
    static String sealShort(String purpose, String plain) throws GeneralSecurityException {
        return seal(hasKey() ? aes() : SPARE, purpose, plain);
    }

    static String openShort(String purpose, String sealed) throws GeneralSecurityException {
        return open(hasKey() ? aes() : SPARE, purpose, sealed);
    }

    static String seal(String accountId, String plain) throws GeneralSecurityException {
        return seal(aes(), accountId, plain);
    }

    static String open(String accountId, String sealed) throws GeneralSecurityException {
        return open(aes(), accountId, sealed);
    }

    private static SecretKeySpec spare() {
        byte[] k = new byte[32];
        Store.RNG.nextBytes(k);
        return new SecretKeySpec(k, "AES");
    }

    /** AES-256-GCM, bound to the account: a sealed secret copied to another account does not open there. */
    private static String seal(SecretKeySpec k, String accountId, String plain) throws GeneralSecurityException {
        byte[] iv = new byte[IV];
        Store.RNG.nextBytes(iv);
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.ENCRYPT_MODE, k, new GCMParameterSpec(128, iv));
        c.updateAAD(accountId.getBytes(StandardCharsets.UTF_8));
        byte[] body = c.doFinal(plain.getBytes(StandardCharsets.UTF_8));
        byte[] out = java.util.Arrays.copyOf(iv, IV + body.length);
        System.arraycopy(body, 0, out, IV, body.length);
        return Store.b64(out);
    }

    private static String open(SecretKeySpec k, String accountId, String sealed) throws GeneralSecurityException {
        byte[] in = Base64.getUrlDecoder().decode(sealed);
        if (in.length <= IV) {
            throw new GeneralSecurityException("too short");
        }
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.DECRYPT_MODE, k, new GCMParameterSpec(128, in, 0, IV));
        c.updateAAD(accountId.getBytes(StandardCharsets.UTF_8));
        return new String(c.doFinal(in, IV, in.length - IV), StandardCharsets.UTF_8);
    }
}
