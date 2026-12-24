package io.github.jasoncheng7115.zbrai;

import java.util.Locale;

import com.zimbra.cs.account.Account;
import com.zimbra.cs.account.Cos;
import com.zimbra.cs.account.Provisioning;

/** Shared checks for the AI features: enabled, allowed for the user's COS, server allowed. */
final class Feature {

    private Feature() {
    }

    /** An error shown to the user as a code (translated by the zimlet). */
    static final class UserError extends Exception {
        private static final long serialVersionUID = 1L;
        final String code;

        UserError(String code) {
            super(code, null, false, false);
            this.code = code;
        }
    }

    /** Is this feature enabled and allowed for the account's COS? */
    static boolean allowed(Settings cfg, String name, Account acct) {
        if ("history".equals(name)) {
            return cfg.historyEnabled() && cosAllowed(cfg.historyCos(), acct);
        }
        Settings.Feature f;
        try {
            f = cfg.feature(name);
        } catch (Exception e) {
            return false;
        }
        return f.enabled && cosAllowed(f.cos, acct);
    }

    /**
     * 1.2.4: the checks of a request, for a job that already runs: null when the account may still use the feature, else
     * the error code. Reads the account again (Zimbra's account cache: on another mailbox server a change is seen when
     * the cache entry expires or is flushed). Anything that cannot be checked is refused.
     */
    static String refusedNow(String accountId, String feature, Settings.Server inUse) {
        try {
            Provisioning prov = Provisioning.getInstance();
            Account acct = prov.getAccountById(accountId);
            if (acct == null || !Provisioning.ACCOUNT_STATUS_ACTIVE.equals(acct.getAccountStatus(prov))) {
                return "account";
            }
            if (!zimletEnabled(acct)) {
                return "not_enabled";
            }
            Settings cfg = Settings.get();
            prov.getCOS(acct);   // LDAP trouble is an error here (below), not "not in the COS"
            if (!allowed(cfg, feature, acct)) {
                return "feature_disabled";
            }
            if (inUse != null) {   // still the server the administrator chose, and external AI still allowed
                Settings.Server now = server(cfg, cfg.feature(feature));
                if (!now.url.equals(inUse.url) || now.kind != inUse.kind || !java.util.Objects.equals(now.key, inUse.key)) {
                    return "not_configured";
                }
            }
            return null;
        } catch (UserError e) {
            return e.code;
        } catch (Exception e) {
            return "internal";   // LDAP did not answer: nothing is sent, but it is not a right taken away
        }
    }

    static boolean zimletEnabled(Account acct) {
        for (String v : acct.getMultiAttr(Provisioning.A_zimbraZimletAvailableZimlets)) {
            if (v.equals(Settings.USER_ZIMLET) || v.equals("+" + Settings.USER_ZIMLET) || v.equals("!" + Settings.USER_ZIMLET)) {
                return true;
            }
        }
        return false;
    }

    private static boolean cosAllowed(java.util.List<String> list, Account acct) {
        if (list.isEmpty()) {
            return true;
        }
        try {
            Cos cos = Provisioning.getInstance().getCOS(acct);
            return cos != null && list.contains(cos.getName());
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * The server for a feature, checked again right before use: an external (non-private) address
     * is refused unless the administrator allowed external AI for this feature.
     */
    static Settings.Server server(Settings cfg, Settings.Feature f) throws UserError {
        Settings.Server s;
        try {
            s = cfg.server(f.server);
        } catch (Exception e) {
            s = null;
        }
        if (s == null) {
            throw new UserError("not_configured");
        }
        UrlGuard.Kind kind;
        try {
            kind = UrlGuard.classify(UrlGuard.parse(s.url));
        } catch (IllegalArgumentException e) {
            throw new UserError("server_address");
        }
        if (kind == UrlGuard.Kind.EXTERNAL && !(cfg.allowExternal() && f.external)) {
            throw new UserError("external_not_allowed");
        }
        if (kind == UrlGuard.Kind.EXTERNAL && !s.url.toLowerCase(Locale.ROOT).startsWith("https://")) {
            throw new UserError("external_needs_https");   // mail and API key never cross the Internet unencrypted
        }
        return s.checked(kind);
    }

    /** zh_TW / ja / en from the user's Zimbra locale. */
    static String lang(Account acct) {
        String l = acct.getAttr(Provisioning.A_zimbraPrefLocale, "");
        l = l == null ? "" : l.toLowerCase(Locale.ROOT);
        if (l.startsWith("zh")) {
            return "zh_TW";
        }
        if (l.startsWith("ja")) {
            return "ja";
        }
        return "en";
    }
}
