package io.github.jasoncheng7115.zbr2fa;

import java.util.Date;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;

import com.zimbra.common.account.ZAttrProvisioning;
import com.zimbra.common.service.ServiceException;
import com.zimbra.common.util.ZimbraLog;
import com.zimbra.cs.account.Account;
import com.zimbra.cs.account.AccountServiceException.AuthFailedServiceException;
import com.zimbra.cs.account.AppSpecificPassword;
import com.zimbra.cs.account.Provisioning;
import com.zimbra.cs.account.auth.twofactor.AppSpecificPasswordData;
import com.zimbra.cs.account.auth.twofactor.AppSpecificPasswords;

/** The passwords of mail programs (IMAP, POP3, SMTP, DAV), one per program. Stored as name, hash and two dates. */
final class AppPasswords implements AppSpecificPasswords {

    /** Upper limit for zimbraMaxAppSpecificPasswords (0 there means "no limit"). */
    static final int MOST = 50;
    static final int MAX_NAME = 60;
    static final int LENGTH = 16;
    static final String ALPHABET = "abcdefghijkmnpqrstuvwxyz";
    private static final long NOTE_USE_EVERY_MS = 60 * 60_000L;

    private static final long AFTER_FAILURE_MS = 5 * 60_000L;
    /** For reading and writing the list. A login never waits for it: LDAP may be slow, and mail programs come in numbers. */
    private static final ReentrantLock LOCK = new ReentrantLock();
    private static final AtomicLong NO_NOTES_UNTIL = new AtomicLong();

    private final Account account;
    private final String nameGiven;

    AppPasswords(Account a, String nameGiven) {
        account = a;
        this.nameGiven = nameGiven;
    }

    static int max(Account a) {
        int m = a.getMaxAppSpecificPasswords();
        return m <= 0 || m > MOST ? MOST : m;
    }

    @Override
    public boolean isEnabled() {
        return account.isFeatureAppSpecificPasswordsEnabled() && new SecondStep(account, nameGiven).isSetUp();
    }

    @Override
    public void authenticate(String given) throws ServiceException {
        refuseInactive();
        Entry e = isEnabled() ? find(given) : null;
        if (e == null || e.isExpired()) {
            throw AuthFailedServiceException.AUTH_FAILED(account.getName(), nameGiven,
                    e == null ? "invalid app password" : "app password has run out");
        }
        long now = System.currentTimeMillis();
        if (e.used == null || now - e.used > NOTE_USE_EVERY_MS) {
            noteUse(e.hash, now);
        }
    }

    /** At every door the same: no code opens an account that is locked or closed. "lockout" is Zimbra's own, it ends by itself. */
    private void refuseInactive() throws ServiceException {
        Provisioning prov = Provisioning.getInstance();
        if (!Provisioning.onLocalServer(account)) {   // the copy here can be old, as in Zimbra's own check
            prov.reload(account, false);
        }
        String state = account.getAccountStatus(prov);
        if (!Provisioning.ACCOUNT_STATUS_ACTIVE.equals(state) && !Provisioning.ACCOUNT_STATUS_LOCKOUT.equals(state)) {
            throw AuthFailedServiceException.AUTH_FAILED(account.getName(), nameGiven, "account is not active");
        }
    }

    /** Programs open several connections at once, and the code may be revoked meanwhile: only a line that is still there. */
    private void noteUse(String hash, long now) {
        if (now < NO_NOTES_UNTIL.get() || !LOCK.tryLock()) {
            return;   // the next login stores it
        }
        try {
            Store.refresh(account);
            for (Entry e : all()) {
                if (e.hash.equals(hash) && (e.used == null || now - e.used > NOTE_USE_EVERY_MS)) {
                    e.setDateLastUsed(now);
                    e.update();
                }
            }
        } catch (ServiceException x) {   // main LDAP server down: only the date is lost
            NO_NOTES_UNTIL.set(System.currentTimeMillis() + AFTER_FAILURE_MS);
            ZimbraLog.account.warn("%s: last use not stored", JtZbr2faExtension.PRODUCT, x);
        } finally {
            LOCK.unlock();
        }
    }

    private Entry find(String given) {
        String g = given == null ? "" : given.replace(" ", "");
        Entry found = null;
        for (Entry e : all()) {
            if (Store.matches(e.hash, g)) {
                found = e;
            }
        }
        return found;
    }

    private Set<Entry> all() {
        Set<Entry> out = new LinkedHashSet<>();
        for (String line : account.getAppSpecificPassword()) {
            Entry e = Entry.parse(this, line);
            if (e != null) {
                out.add(e);
            }
        }
        return out;
    }

    /** @return the new password; the caller shows it once, it cannot be read again. */
    @Override
    public AppSpecificPassword generatePassword(String name) throws ServiceException {
        String n = name == null ? "" : name.trim();
        if (n.isEmpty() || n.length() > MAX_NAME) {
            throw ServiceException.INVALID_REQUEST("bad app name", null);
        }
        LOCK.lock();
        try {
            Store.refresh(account);
            Set<Entry> now = all();
            for (Entry e : new LinkedHashSet<>(now)) {
                if (e.isExpired()) {
                    e.revoke();
                    now.remove(e);
                }
            }
            if (now.size() >= max(account)) {
                throw ServiceException.INVALID_REQUEST("too many app passwords", null);
            }
            for (Entry e : now) {
                if (e.name.equals(n)) {
                    throw ServiceException.INVALID_REQUEST("app name already used", null);
                }
            }
            String plain = Store.random(ALPHABET, LENGTH);
            Entry e = new Entry(this, n, Store.hash(plain), System.currentTimeMillis(), null);
            e.plain = plain;
            e.store();
            return e;
        } finally {
            LOCK.unlock();
        }
    }

    @Override
    public Set<AppSpecificPasswordData> getPasswords() {
        return new LinkedHashSet<>(all());
    }

    @Override
    public void revoke(String name) throws ServiceException {
        LOCK.lock();
        try {
            Store.refresh(account);
            for (Entry e : all()) {
                if (e.name.equals(name)) {
                    e.revoke();
                }
            }
        } finally {
            LOCK.unlock();
        }
    }

    @Override
    public void revokeAll() throws ServiceException {
        change(ZAttrProvisioning.A_zimbraAppSpecificPassword, "");
    }

    @Override
    public String getAppNameByPassword(String given) {
        Entry e = find(given);
        return e == null ? null : e.name;
    }

    private void change(String key, String value) throws ServiceException {
        Map<String, Object> m = new HashMap<>();
        m.put(key, value);
        Store.put(account, m);
    }

    static final class Entry implements AppSpecificPassword, AppSpecificPasswordData {
        private final AppPasswords owner;
        private final String name;
        private final String hash;
        private Long created;
        private Long used;
        private String plain;
        private String line;

        Entry(AppPasswords owner, String name, String hash, Long created, Long used) {
            this.owner = owner;
            this.name = name;
            this.hash = hash;
            this.created = created;
            this.used = used;
        }

        static Entry parse(AppPasswords owner, String line) {
            try {
                String[] p = line.split(":", -1);
                if (p.length != 5 || !"j1".equals(p[0])) {
                    return null;
                }
                Entry e = new Entry(owner, Store.unb64(p[1]), p[2], Long.valueOf(p[3]), p[4].isEmpty() ? null : Long.valueOf(p[4]));
                e.line = line;
                return e;
            } catch (IllegalArgumentException e) {
                return null;
            }
        }

        private String text() {
            return "j1:" + Store.b64(name) + ":" + hash + ":" + created + ":" + (used == null ? "" : used);
        }

        @Override
        public void store() throws ServiceException {
            line = text();
            owner.change("+" + ZAttrProvisioning.A_zimbraAppSpecificPassword, line);
        }

        @Override
        public void update() throws ServiceException {
            String old = line;
            line = text();
            Map<String, Object> m = new HashMap<>();
            m.put("-" + ZAttrProvisioning.A_zimbraAppSpecificPassword, old);
            m.put("+" + ZAttrProvisioning.A_zimbraAppSpecificPassword, line);
            Store.put(owner.account, m);
        }

        @Override
        public void revoke() throws ServiceException {
            owner.change("-" + ZAttrProvisioning.A_zimbraAppSpecificPassword, line);
        }

        @Override
        public String getName() {
            return name;
        }

        /** Only right after it was made. */
        @Override
        public String getPassword() {
            return plain;
        }

        @Override
        public void setDateLastUsed(Long t) {
            used = t;
        }

        @Override
        public void setDateCreated(Long t) {
            created = t;
        }

        @Override
        public Long getDateLastUsed() {
            return used;
        }

        @Override
        public Long getDateCreated() {
            return created;
        }

        @Override
        public boolean validate(String given) {
            return Store.matches(hash, given);
        }

        @Override
        public AppSpecificPasswordData getPasswordData() {
            return this;
        }

        /** After its lifetime, or when the account's password was changed later (both are settings of Zimbra). */
        @Override
        public boolean isExpired() {
            Account a = owner.account;
            long life = a.getAppSpecificPasswordDuration();
            Date pw = a.isRevokeAppSpecificPasswordsOnPasswordChange() ? a.getPasswordModifiedTime() : null;
            return (life > 0 && created + life <= System.currentTimeMillis()) || (pw != null && pw.getTime() > created);
        }
    }
}
