package io.github.jasoncheng7115.zbr2fa;

import java.security.GeneralSecurityException;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import com.zimbra.common.account.ZAttrProvisioning;
import com.zimbra.common.auth.twofactor.AuthenticatorConfig;
import com.zimbra.common.auth.twofactor.TwoFactorOptions;
import com.zimbra.common.localconfig.LC;
import com.zimbra.common.service.ServiceException;
import com.zimbra.common.util.ZimbraLog;
import com.zimbra.cs.account.Account;
import com.zimbra.cs.account.AccountServiceException.AuthFailedServiceException;
import com.zimbra.cs.account.Provisioning;
import com.zimbra.cs.account.auth.twofactor.TwoFactorAuth;
import com.zimbra.cs.servlet.util.AuthUtil;

/** The second step of one account: is it needed, is it set up, is this code right. */
final class SecondStep extends TwoFactorAuth {

    private static final String DAV = "com.zimbra.cs.dav.service.DavServlet";
    private static final String BASIC = "basicAuthRequest";   // in AuthUtil
    private static final Object SET_UP = new Object();
    private static final String LOGIN_SERVICE = "com.zimbra.cs.servlet.ZimbraLoginService";

    SecondStep(Account a, String nameGiven) {
        super(a, nameGiven);
    }

    /** Set up by the user, and still allowed by the administrator. */
    boolean isSetUp() {
        return account != null && account.isFeatureTwoFactorAuthAvailable() && account.isTwoFactorAuthEnabled();
    }

    /**
     * Asked by the core during a login. A program (SMTP helper, Z-Push) cannot answer with a code: when the core would
     * not check an app password there, refuse. Otherwise the helper would take the half-finished login as success.
     */
    @Override
    public boolean twoFactorAuthEnabled() throws ServiceException {
        boolean setUp = isSetUp();
        int port = LoginDoor.programPort();
        if (setUp && port != 0 && (!account.isFeatureAppSpecificPasswordsEnabled() || !LoginDoor.works()
                || account.getServer() == null || account.getServer().getMtaAuthPort() != port)) {
            throw AuthFailedServiceException.AUTH_FAILED(account.getName(), acctNamePassedIn, "an app password is needed");
        }
        return setUp;
    }

    /** Must be passed at login: set up by the user, or demanded by the administrator. */
    @Override
    public boolean twoFactorAuthRequired() throws ServiceException {
        boolean needed = needed();
        if (needed && basicAuth()) {
            throw AuthFailedServiceException.AUTH_FAILED(account.getName(), acctNamePassedIn, "no place for a code in basic authentication");
        }
        return needed;
    }

    /**
     * Basic authentication outside CalDAV and CardDAV: Zimbra checks the password alone there and leaves the second step
     * to each servlet. It does not tell us the protocol, only the callers do.
     */
    static boolean namesExist() {
        try {
            Class.forName(DAV);
            Class.forName(LOGIN_SERVICE);
            return Arrays.stream(AuthUtil.class.getDeclaredMethods()).anyMatch(m -> BASIC.equals(m.getName()));
        } catch (ClassNotFoundException | LinkageError e) {
            ZimbraLog.extensions.error("%s: this Zimbra version is not supported", JtZbr2faExtension.PRODUCT, e);
            return false;
        }
    }

    private static boolean basicAuth() {
        return StackWalker.getInstance().walk(frames -> {
            boolean basic = false;
            for (java.util.Iterator<StackWalker.StackFrame> i = frames.iterator(); i.hasNext();) {
                StackWalker.StackFrame f = i.next();
                basic |= BASIC.equals(f.getMethodName()) || LOGIN_SERVICE.equals(f.getClassName());
                if (basic && DAV.equals(f.getClassName())) {
                    return false;   // an application code is asked for
                }
            }
            return basic;
        });
    }

    boolean needed() {
        return account != null && account.isFeatureTwoFactorAuthAvailable()
                && (account.isTwoFactorAuthEnabled() || (account.isFeatureTwoFactorAuthRequired() && canSetUp()));
    }

    /**
     * "Required" often comes from the class of service. It must not lock out Zimbra's own accounts (its tools log in
     * with them) and guests who only open a share: neither can go through the setup.
     */
    private boolean canSetUp() {
        return !account.isIsSystemAccount() && !account.isIsSystemResource() && !account.isIsExternalVirtualAccount()
                && !(LC.zimbra_ldap_user.value().equals(account.getUid()) && account.getDomainName() == null) && !account.isCalendarResource();
    }

    /** A code of the authenticator app, or a backup code. */
    @Override
    public void authenticate(String code) throws ServiceException {
        check(code, true);
    }

    @Override
    public void authenticateTOTP(String code) throws ServiceException {
        check(code, false);
    }

    private void check(String code, boolean backupToo) throws ServiceException {
        String c = code == null ? "" : code.replaceAll("[\\s-]", "");
        long now = System.currentTimeMillis();
        long pause = Guard.attempt(account.getId(), now);
        if (pause < 0) {
            throw refused("too many wrong codes, paused");
        }
        Store.refresh(account);
        boolean app = c.length() == Totp.DIGITS;
        boolean ok = app ? totpOk(c, now) : backupToo && new BackupCodes(account).use(c);
        if (!ok) {
            if (pause > 0) {   // the password was right each time, so somebody else may know it
                ZimbraLogs.warn("repeated wrong codes, paused for " + pause / 60_000L + " minutes", account);
            }
            throw refused("wrong two-factor code");
        }
        Guard.passed(account.getId());
        if (!app) {
            ZimbraLogs.event("backup code used", account);
        }
    }

    /** Stored as k1.(key fingerprint).(sealed secret).(time step of the last used code) */
    private boolean totpOk(String code, long now) throws ServiceException {
        String stored = account.getTwoFactorAuthSecret();
        String[] p = stored == null ? new String[0] : stored.split("\\.", -1);
        if (p.length != 4 || !"k1".equals(p[0])) {
            return false;
        }
        long step;
        try {
            step = Totp.match(Conf.open(account.getId(), p[2]), code, now);
            if (step < 0 || !Guard.useStep(account.getId(), step, Long.parseLong(p[3]))) {
                return false;
            }
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            // Unreadable secret: refuse. The password alone must never be enough. Backup codes still work.
            ZimbraLogs.warn("the secret cannot be opened (key " + Conf.fingerprint() + ", made with " + p[1] + ")", account);
            return false;
        }
        try {
            Map<String, Object> m = new HashMap<>();
            m.put(ZAttrProvisioning.A_zimbraTwoFactorAuthSecret, p[0] + "." + p[1] + "." + p[2] + "." + step);
            Store.put(account, m);
        } catch (ServiceException e) {   // main LDAP server down: the login goes on, memory still refuses the same code
            ZimbraLog.account.warn("%s: last used code not stored", JtZbr2faExtension.PRODUCT, e);
        }
        return true;
    }

    private ServiceException refused(String why) {
        return AuthFailedServiceException.TWO_FACTOR_AUTH_FAILED(account.getName(), acctNamePassedIn, why);
    }

    /**
     * Second half of the setup. The secret comes from the sealed setup token and is stored only here, together with
     * everything else: the first half, which needs only the password, changes nothing on the account. Ends all sessions.
     *
     * @return the one-time codes
     */
    List<String> turnOn(String secret, String code) throws ServiceException {
        synchronized (SET_UP) {
            Provisioning.getInstance().reload(account);   // another server may have it on already; when LDAP is down: no setup
            refuseWhenSetUp();
            long now = System.currentTimeMillis();
            long pause = Guard.attempt(account.getId(), now);
            if (pause < 0) {
                throw refused("too many wrong codes, paused");
            }
            String sealed = sealedWhenRight(secret, code, now);
            List<String> codes = BackupCodes.fresh();
            Map<String, Object> m = new HashMap<>();
            m.put(ZAttrProvisioning.A_zimbraTwoFactorAuthSecret, sealed);
            m.put(ZAttrProvisioning.A_zimbraTwoFactorAuthScratchCodes, BackupCodes.hashed(codes));
            Store.put(account, m);
            m = new HashMap<>();   // a second write: Zimbra refuses to switch it on before the secret is stored
            m.put(ZAttrProvisioning.A_zimbraTwoFactorAuthEnabled, "TRUE");
            m.put(ZAttrProvisioning.A_zimbraTwoFactorAuthMethodEnabled, "app");
            m.put(ZAttrProvisioning.A_zimbraPrefPrimaryTwoFactorAuthMethod, "app");
            m.put(ZAttrProvisioning.A_zimbraAuthTokenValidityValue, nextValidity());   // together: no session from before stays valid
            Store.put(account, m);
            Provisioning.getInstance().reload(account);
            if (!sealed.equals(account.getTwoFactorAuthSecret())) {   // somebody else at the same moment on another server
                clearData();
                ZimbraLogs.warn("two setups at the same moment, both dropped", account);
                throw ServiceException.FAILURE("the setup was disturbed, please start again", null);
            }
            try {
                Store.forgetSessions(account);
            } catch (ServiceException e) {   // it is on, and the user has to see the one-time codes
                ZimbraLog.account.warn("%s: list of old sessions not cleared", JtZbr2faExtension.PRODUCT, e);
            }
            return codes;
        }
    }

    /** A right code of the new secret: the form it is stored in. */
    private String sealedWhenRight(String secret, String code, long now) throws ServiceException {
        String c = code == null ? "" : code.replaceAll("[\\s-]", "");
        String sealed;
        try {
            long step = c.length() == Totp.DIGITS ? Totp.match(secret, c, now) : -1;
            if (step < 0 || !Guard.useStep(account.getId(), step, 0)) {
                throw refused("wrong two-factor code");
            }
            sealed = "k1." + Conf.fingerprint() + "." + Conf.seal(account.getId(), secret) + "." + step;
        } catch (GeneralSecurityException e) {
            throw ServiceException.FAILURE("no key to store the secret with", e);
        }
        Guard.passed(account.getId());
        return sealed;
    }

    /**
     * Another phone: only the secret changes, everything else stays. The caller has made sure that the user has just
     * given a code of the old one. Codes of the old phone do not work any more.
     */
    void replaceSecret(String secret, String code) throws ServiceException {
        synchronized (SET_UP) {
            Provisioning.getInstance().reload(account);
            Confirmed.needSetUp(account);
            long now = System.currentTimeMillis();
            Guard.forgetStep(account.getId());   // the step of the old secret says nothing about the new one
            if (Guard.attempt(account.getId(), now) < 0) {
                throw refused("too many wrong codes, paused");
            }
            Map<String, Object> m = new HashMap<>();
            m.put(ZAttrProvisioning.A_zimbraTwoFactorAuthSecret, sealedWhenRight(secret, code, now));
            Store.put(account, m);
        }
    }

    /** The password alone must not replace the second step. */
    void refuseWhenSetUp() throws ServiceException {
        if (isSetUp()) {
            throw ServiceException.PERM_DENIED("two-factor authentication is already set up");
        }
    }

    @Override
    public void enableTwoFactorAuth() throws ServiceException {
        throw ServiceException.PERM_DENIED("only the user can set it up");
    }

    /** Ends every running session of the account: one opened with the password alone must not live on. */
    void endSessions() throws ServiceException {
        Map<String, Object> m = new HashMap<>();
        m.put(ZAttrProvisioning.A_zimbraAuthTokenValidityValue, nextValidity());
        Store.put(account, m);
        Store.forgetSessions(account);
    }

    private String nextValidity() {
        return Integer.toString((account.getAuthTokenValidityValue() % 1_000_000) + 1);
    }

    @Override
    public void disableTwoFactorAuth(boolean deleteCredentials) throws ServiceException {
        if (account.isFeatureTwoFactorAuthRequired()) {
            throw ServiceException.PERM_DENIED("two-factor authentication is required for this account");
        }
        clearData();
    }

    /** Also used when an administrator resets the account: everything goes, app passwords too. */
    @Override
    public void clearData() throws ServiceException {
        Map<String, Object> m = new HashMap<>();
        m.put(ZAttrProvisioning.A_zimbraTwoFactorAuthEnabled, "FALSE");
        for (String attr : new String[] {ZAttrProvisioning.A_zimbraTwoFactorAuthMethodEnabled,
            ZAttrProvisioning.A_zimbraPrefPrimaryTwoFactorAuthMethod, ZAttrProvisioning.A_zimbraTwoFactorAuthSecret,
            ZAttrProvisioning.A_zimbraTwoFactorAuthScratchCodes, ZAttrProvisioning.A_zimbraAppSpecificPassword,
            ZAttrProvisioning.A_zimbraTwoFactorAuthTrustedDevices}) {
            m.put(attr, "");
        }
        Store.put(account, m);
        Guard.forget(account.getId());
    }

    @Override
    public CredentialConfig getCredentialConfig() {
        return new CredentialConfig().setSecretLength(32).setEncoding(TwoFactorOptions.Encoding.BASE32)
                .setScratchCodeLength(BackupCodes.LENGTH).setScratchCodeEncoding(TwoFactorOptions.Encoding.BASE32)
                .setNumScratchCodes(BackupCodes.COUNT);
    }

    @Override
    public AuthenticatorConfig getAuthenticatorConfig() {
        return new AuthenticatorConfig(TwoFactorOptions.HashAlgorithm.SHA1, (int) (Totp.STEP_MS / 1000), Totp.SKEW,
                TwoFactorOptions.CodeLength.SIX);
    }

    @Override
    public Credentials generateCredentials() throws ServiceException {
        throw ServiceException.PERM_DENIED("only the user can set it up");
    }
}
