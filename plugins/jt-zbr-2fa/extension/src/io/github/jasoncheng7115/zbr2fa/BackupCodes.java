package io.github.jasoncheng7115.zbr2fa;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;

import com.zimbra.common.account.ZAttrProvisioning;
import com.zimbra.common.service.ServiceException;
import com.zimbra.cs.account.Account;
import com.zimbra.cs.account.AccountServiceException.AuthFailedServiceException;
import com.zimbra.cs.account.auth.twofactor.ScratchCodes;
import com.zimbra.cs.account.auth.twofactor.TwoFactorAuth;

/** One-time codes for a lost phone. Only hashes are stored, so they can be shown once only. */
final class BackupCodes implements ScratchCodes {

    static final int COUNT = 10;
    static final int LENGTH = 14;
    /** 32 characters without the ones people mix up (0 O 1 I): 5 bits each, 70 bits a code. */
    static final String ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";

    private final Account account;

    BackupCodes(Account a) {
        account = a;
    }

    /** Uses the code up. */
    boolean use(String code) throws ServiceException {
        String c = code.toUpperCase(Locale.ROOT);
        String stored = account.getTwoFactorAuthScratchCodes();
        if (stored == null || c.length() != LENGTH) {
            return false;
        }
        synchronized (BackupCodes.class) {
            Store.refresh(account);
            stored = account.getTwoFactorAuthScratchCodes();
            if (stored == null) {
                return false;
            }
            List<String> left = new ArrayList<>(Arrays.asList(stored.split(",")));
            if (!left.removeIf(h -> Store.matches(h, c))) {
                return false;
            }
            save(String.join(",", left));
            return true;
        }
    }

    @Override
    public void authenticate(String code) throws ServiceException {
        if (!use(code == null ? "" : code)) {
            throw AuthFailedServiceException.TWO_FACTOR_AUTH_FAILED(account.getName(), account.getName(), "wrong backup code");
        }
    }

    /**
     * The codes themselves are not stored, so only stars come back, one row for every unused code: Zimbra's page then
     * shows how many are left, and its button for new codes.
     */
    @Override
    public List<String> getCodes() {
        String stored = account.getTwoFactorAuthScratchCodes();
        int left = stored == null || stored.isEmpty() ? 0 : stored.split(",").length;
        return new ArrayList<>(Collections.nCopies(left, "*".repeat(LENGTH)));
    }

    @Override
    public List<String> generateCodes(TwoFactorAuth.CredentialConfig config) throws ServiceException {
        List<String> plain = fresh();
        storeCodes(plain);
        return plain;
    }

    static List<String> fresh() {
        List<String> plain = new ArrayList<>();
        for (int i = 0; i < COUNT; i++) {
            plain.add(Store.random(ALPHABET, LENGTH));
        }
        return plain;
    }

    /** As they are stored. */
    static String hashed(List<String> plain) {
        return plain.stream().map(Store::hash).collect(Collectors.joining(","));
    }

    @Override
    public void storeCodes(List<String> plain) throws ServiceException {
        synchronized (BackupCodes.class) {
            save(hashed(plain));
        }
    }

    private void save(String hashes) throws ServiceException {
        Map<String, Object> m = new HashMap<>();
        m.put(ZAttrProvisioning.A_zimbraTwoFactorAuthScratchCodes, hashes);
        Store.put(account, m);
    }
}
