package io.github.jasoncheng7115.zbr2fa;

import com.zimbra.cs.account.Account;
import com.zimbra.cs.account.auth.twofactor.AppSpecificPasswords;
import com.zimbra.cs.account.auth.twofactor.ScratchCodes;
import com.zimbra.cs.account.auth.twofactor.TrustedDevices;
import com.zimbra.cs.account.auth.twofactor.TwoFactorAuth;

/**
 * The hook into Zimbra's core. The factory has to be a nested class: {@link TwoFactorAuth#setFactory} logs the name of
 * the class around it, and fails when there is none.
 */
public final class Hook {

    private Hook() {
    }

    /** What Zimbra's core asks at every login. Made by name (no arguments), so it must stay public. */
    public static class Factory implements TwoFactorAuth.Factory {

        @Override
        public TwoFactorAuth getTwoFactorAuth(Account a) {
            return new SecondStep(a, a == null ? null : a.getName());
        }

        @Override
        public TwoFactorAuth getTwoFactorAuth(Account a, String nameGiven) {
            return new SecondStep(a, nameGiven);
        }

        @Override
        public AppSpecificPasswords getAppSpecificPasswords(Account a) {
            return new AppPasswords(a, a.getName());
        }

        @Override
        public AppSpecificPasswords getAppSpecificPasswords(Account a, String nameGiven) {
            return new AppPasswords(a, nameGiven);
        }

        @Override
        public ScratchCodes getScratchCodes(Account a) {
            return new BackupCodes(a);
        }

        @Override
        public ScratchCodes getScratchCodes(Account a, String nameGiven) {
            return new BackupCodes(a);
        }

        @Override
        public TrustedDevices getTrustedDevices(Account a) {
            return new TrustedBrowsers(a);
        }

        @Override
        public TrustedDevices getTrustedDevices(Account a, String nameGiven) {
            return new TrustedBrowsers(a);
        }
    }
}
