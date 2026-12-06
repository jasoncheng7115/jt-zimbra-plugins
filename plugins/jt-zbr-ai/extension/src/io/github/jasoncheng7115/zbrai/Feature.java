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
        return s;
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
