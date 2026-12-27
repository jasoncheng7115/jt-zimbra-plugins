package io.github.jasoncheng7115.zbrsso;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.GeneralSecurityException;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collection;
import java.util.Collections;
import java.util.Iterator;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Pattern;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

import org.json.JSONException;
import org.json.JSONObject;

import com.zimbra.common.localconfig.LC;

/**
 * Two files in /opt/zimbra/conf/jt-zbr-sso (owner zimbra, mode 600), kept through upgrades of Zimbra. With several mailbox
 * servers all need the same files.
 *
 *   settings.json   one entry per mail domain, with the client secret of the identity provider
 *   sync-name       name of the login request made for Z-Push (its random part works like a password); optional
 *   key             256-bit key that seals the short-lived cookies of a login
 */
final class Settings {

    static final Path DIR = Paths.get(LC.zimbra_home.value(), "conf", JtZbrSsoExtension.PRODUCT);
    static final Path FILE = DIR.resolve("settings.json");
    static final Path KEY = DIR.resolve("key");
    private static final Path SYNC = DIR.resolve("sync-name");
    private static final Pattern SYNC_NAME = Pattern.compile("JtZbrSso[A-Za-z]{32}Request");
    static final int MAX_DOMAINS = 500;
    private static final int MAX_BYTES = 4 * 1024 * 1024;
    private static final int IV = 12;

    private static volatile Map<String, DomainSettings> domains = Collections.emptyMap();
    private static volatile SecretKeySpec key;

    private Settings() {
    }

    static synchronized void load() throws IOException {
        key = readKey();
        String text;
        try {
            text = read(FILE, MAX_BYTES);
        } catch (NoSuchFileException e) {
            domains = Collections.emptyMap();
            return;
        }
        Map<String, DomainSettings> m = new TreeMap<>();
        try {
            JSONObject all = new JSONObject(text).getJSONObject("domains");
            for (Iterator<?> i = all.keys(); i.hasNext();) {
                String name = (String) i.next();
                m.put(name, new DomainSettings(name, all.getJSONObject(name)));
            }
        } catch (JSONException e) {
            throw new IOException("settings.json is damaged", e);
        }
        domains = Collections.unmodifiableMap(m);
    }

    /** @return the request name for Z-Push, or null when it is not set up. */
    static String syncName() throws IOException {
        String s;
        try {
            s = read(SYNC, 200).trim();
        } catch (NoSuchFileException e) {
            return null;
        }
        if (!SYNC_NAME.matcher(s).matches()) {
            throw new IOException("sync-name is not valid");
        }
        return s;
    }

    private static SecretKeySpec readKey() throws IOException {
        String text;
        try {
            text = read(KEY, 200).trim();
        } catch (NoSuchFileException e) {
            text = Base64.getEncoder().encodeToString(Rand.bytes(32));
            write(KEY, text + "\n");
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
        return new SecretKeySpec(k, "AES");
    }

    private static String read(Path p, int max) throws IOException {
        if (Files.isSymbolicLink(p) || (Files.exists(p, LinkOption.NOFOLLOW_LINKS) && Files.size(p) > max)) {
            throw new IOException(p.getFileName() + " is not a plain file of the usual size");
        }
        return new String(Files.readAllBytes(p), StandardCharsets.UTF_8);
    }

    /** A new file with the right mode from the start, then renamed: never a half-written one. */
    private static void write(Path p, String text) throws IOException {
        Files.createDirectories(DIR, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
        Path tmp = Files.createTempFile(DIR, "." + p.getFileName(), "",
                PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
        try {
            Files.write(tmp, text.getBytes(StandardCharsets.UTF_8), StandardOpenOption.WRITE);
            Files.move(tmp, p, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    static Collection<DomainSettings> all() {
        return domains.values();
    }

    static DomainSettings of(String domain) {
        return domain == null ? null : domains.get(domain.toLowerCase(Locale.ROOT));
    }

    /** @return the settings with this fingerprint: the ones in use, or the ones that wait for a test. Else null. */
    static DomainSettings of(String domain, String fingerprint) throws JSONException {
        DomainSettings s = of(domain);
        if (s == null || Rand.same(s.fingerprint(), fingerprint)) {
            return s;
        }
        DomainSettings next = s.next();
        return next != null && Rand.same(next.fingerprint(), fingerprint) ? next : null;
    }

    /** Stores one domain; null removes it. */
    static synchronized void put(String domain, DomainSettings d) throws IOException {
        if (Health.settingsProblem) {
            throw new IOException("settings.json could not be read, so it is not written either");
        }
        Map<String, DomainSettings> m = new TreeMap<>(domains);
        if (d == null) {
            m.remove(domain);
        } else {
            m.put(domain, d);
        }
        if (m.size() > MAX_DOMAINS) {
            throw new IOException("too many domains");
        }
        try {
            JSONObject all = new JSONObject();
            for (DomainSettings x : m.values()) {
                all.put(x.domain, x.toJson());
            }
            write(FILE, new JSONObject().put("domains", all).toString(1) + "\n");
        } catch (JSONException e) {
            throw new IOException(e);
        }
        domains = Collections.unmodifiableMap(m);
    }

    /** AES-256-GCM. The purpose is part of the seal: a value made for one thing does not open for another. */
    static String seal(String purpose, JSONObject value) throws GeneralSecurityException {
        byte[] iv = Rand.bytes(IV);
        Cipher c = cipher(Cipher.ENCRYPT_MODE, iv, 0, purpose);
        byte[] body = c.doFinal(value.toString().getBytes(StandardCharsets.UTF_8));
        byte[] out = Arrays.copyOf(iv, IV + body.length);
        System.arraycopy(body, 0, out, IV, body.length);
        return Rand.b64(out);
    }

    /** @return what was sealed, or null when it is not ours, changed, for something else or too old ("exp"). */
    static JSONObject open(String purpose, String sealed) {
        try {
            byte[] in = Rand.unb64(sealed);
            if (in.length <= IV) {
                return null;
            }
            byte[] plain = cipher(Cipher.DECRYPT_MODE, in, 0, purpose).doFinal(in, IV, in.length - IV);
            JSONObject o = new JSONObject(new String(plain, StandardCharsets.UTF_8));
            return o.getLong("exp") > System.currentTimeMillis() ? o : null;
        } catch (GeneralSecurityException | IllegalArgumentException | JSONException e) {
            return null;
        }
    }

    private static Cipher cipher(int mode, byte[] iv, int from, String purpose) throws GeneralSecurityException {
        SecretKeySpec k = key;
        if (k == null) {
            throw new GeneralSecurityException("no key");
        }
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(mode, k, new GCMParameterSpec(128, iv, from, IV));
        c.updateAAD(purpose.getBytes(StandardCharsets.UTF_8));
        return c;
    }
}
