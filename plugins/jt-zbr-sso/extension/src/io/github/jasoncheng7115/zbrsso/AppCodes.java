package io.github.jasoncheng7115.zbrsso;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;

import com.zimbra.common.account.ZAttrProvisioning;
import com.zimbra.common.service.ServiceException;
import com.zimbra.common.util.ZimbraLog;
import com.zimbra.cs.account.Account;
import com.zimbra.cs.account.Provisioning;

/**
 * Application codes: passwords for mail programs (IMAP, POP3, SMTP, DAV), one per program, made by the server. They never
 * open the web client. Stored in zimbraAppSpecificPassword as name, hash and two dates; jt-zbr-2fa uses the same form.
 */
final class AppCodes {

    static final int MOST = 50;
    static final int MAX_NAME = 60;
    static final int LENGTH = 16;
    static final String ALPHABET = "abcdefghijkmnpqrstuvwxyz";
    private static final String ATTR = ZAttrProvisioning.A_zimbraAppSpecificPassword;
    private static final long NOTE_USE_EVERY_MS = 60 * 60_000L;
    private static final long AFTER_FAILURE_MS = 5 * 60_000L;
    /** For changes of the list. A login never waits for it: LDAP may be slow, and mail programs come in numbers. */
    private static final ReentrantLock LOCK = new ReentrantLock();
    private static final AtomicLong NO_NOTES_UNTIL = new AtomicLong();

    private AppCodes() {
    }

    static final class Code {
        final String line;
        final String name;
        private final String hash;
        final long created;
        /** 0: never used. */
        final long used;

        Code(String name, String hash, long created, long used) {
            this.name = name;
            this.hash = hash;
            this.created = created;
            this.used = used;
            line = "j1:" + Rand.b64(name) + ":" + hash + ":" + created + ":" + (used == 0 ? "" : used);
        }

        static Code parse(String line) {
            String[] p = line.split(":", -1);
            if (p.length != 5 || !"j1".equals(p[0])) {
                return null;
            }
            try {
                return new Code(new String(Rand.unb64(p[1]), StandardCharsets.UTF_8), p[2], Long.parseLong(p[3]),
                        p[4].isEmpty() ? 0 : Long.parseLong(p[4]));
            } catch (IllegalArgumentException e) {
                return null;
            }
        }

        /** One SHA-256 is enough: the code is random (over 70 bits), not chosen by a person. */
        boolean matches(String given) {
            int dot = hash.indexOf('.');
            try {
                return dot > 0 && MessageDigest.isEqual(Rand.unb64(hash.substring(dot + 1)),
                        Rand.sha256(Rand.unb64(hash.substring(0, dot)), given));
            } catch (IllegalArgumentException e) {
                return false;
            }
        }

        boolean isExpired(Account a) {
            long life = a.getAppSpecificPasswordDuration();
            return life > 0 && created + life <= System.currentTimeMillis();
        }
    }

    static List<Code> all(Account a) {
        List<Code> out = new ArrayList<>();
        for (String line : a.getAppSpecificPassword()) {
            Code c = Code.parse(line);
            if (c != null) {
                out.add(c);
            }
        }
        return out;
    }

    static int max(Account a) {
        int m = a.getMaxAppSpecificPasswords();
        return m <= 0 || m > MOST ? MOST : m;
    }

    static boolean allowed(Account a) {
        return a.isFeatureAppSpecificPasswordsEnabled();
    }

    /** @return true when this is one of the account's codes. Whether the account may use codes is for the caller. */
    static boolean check(Account a, String given) {
        String g = given == null ? "" : given.replace(" ", "");
        Code found = null;
        for (Code c : all(a)) {
            if (c.matches(g)) {
                found = c;
            }
        }
        if (found == null || found.isExpired(a)) {
            return false;
        }
        long now = System.currentTimeMillis();
        if (now - found.used > NOTE_USE_EVERY_MS) {
            noteUse(a, found.hash, now);
        }
        return true;
    }

    /** Programs open several connections at once, and the code may be revoked meanwhile: only a line that is still there. */
    private static void noteUse(Account a, String hash, long now) {
        if (now < NO_NOTES_UNTIL.get() || !LOCK.tryLock()) {
            return;   // the next login stores it
        }
        try {
            Provisioning.getInstance().reload(a);
            for (Code c : all(a)) {
                if (c.hash.equals(hash) && now - c.used > NOTE_USE_EVERY_MS) {
                    change(a, c.line, new Code(c.name, c.hash, c.created, now).line);
                }
            }
        } catch (ServiceException e) {   // main LDAP server down: only the date is lost
            NO_NOTES_UNTIL.set(System.currentTimeMillis() + AFTER_FAILURE_MS);
            ZimbraLog.account.warn("%s: last use not stored", JtZbrSsoExtension.PRODUCT, e);
        } finally {
            LOCK.unlock();
        }
    }

    private static void change(Account a, String remove, String add) throws ServiceException {
        Map<String, Object> m = new HashMap<>();
        if (remove != null) {
            m.put("-" + ATTR, remove);
        }
        if (add != null) {
            m.put("+" + ATTR, add);
        }
        Provisioning.getInstance().modifyAttrs(a, m, false);   // "immutable" for normal requests
    }

    /** @return the new code; it is shown once and cannot be read again. */
    static String create(Account a, String name) throws ServiceException, Http.Reject {
        String n = name == null ? "" : name.trim();
        if (n.isEmpty() || n.length() > MAX_NAME || n.chars().anyMatch(Character::isISOControl)) {
            throw new Http.Reject(400, "name");
        }
        LOCK.lock();
        try {
            Provisioning.getInstance().reload(a);
            int count = 0;
            for (Code c : all(a)) {
                if (c.isExpired(a)) {
                    change(a, c.line, null);
                } else if (c.name.equals(n)) {
                    throw new Http.Reject(409, "name_used");
                } else {
                    count++;
                }
            }
            if (count >= max(a)) {
                throw new Http.Reject(409, "too_many");
            }
            String plain = Rand.letters(ALPHABET, LENGTH);
            byte[] salt = Rand.bytes(16);
            change(a, null, new Code(n, Rand.b64(salt) + "." + Rand.b64(Rand.sha256(salt, plain)),
                    System.currentTimeMillis(), 0).line);
            return plain;
        } finally {
            LOCK.unlock();
        }
    }

    static boolean remove(Account a, String name) throws ServiceException {
        boolean done = false;
        LOCK.lock();
        try {
            Provisioning.getInstance().reload(a);
            for (Code c : all(a)) {
                if (c.name.equals(name)) {
                    change(a, c.line, null);
                    done = true;
                }
            }
        } finally {
            LOCK.unlock();
        }
        return done;
    }

    static void removeAll(Account a) throws ServiceException {
        Map<String, Object> m = new HashMap<>();
        m.put(ATTR, "");
        Provisioning.getInstance().modifyAttrs(a, m, false);
    }
}
