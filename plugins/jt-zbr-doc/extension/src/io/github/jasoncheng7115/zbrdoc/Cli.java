package io.github.jasoncheng7115.zbrdoc;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.Locale;
import java.util.Set;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Settings from the command line (run as zimbra through zmjava with EXT_JAR_PATH, like jt-zbr-ai-config). The same
 * checks as the settings page apply ({@link Settings#merge}); every change goes to the system log. Running mailbox
 * servers pick the change up within a minute.
 *
 *   show                              settings as JSON (secrets only as "hasSecret")
 *   set KEY=VALUE [KEY=VALUE ...]     zimbraUrl, viewOnly, maxSizeMB, tokenTtlMin, openIn, zimbraDocs, hideZimbraDocs,
 *                                     allowedFormats=a,b  strategy=priority|balance|format|fixed
 *                                     servers.ID.name|kind|url  (kind: oxool, collabora, ncods)  servers.ID.allowIps=CIDR,CIDR
 *                                     servers.ID.enabled|use=true|false  servers.ID.maxDocs=N (0: no limit)
 *                                     servers.ID.formats=a,b (empty: every format the server offers)
 *                                     servers.ID.default=true (moves the server to the top of the list)
 *   unset servers.ID                  remove a doc server
 *   import FILE|-                     replace all settings with JSON in the form "show" prints
 *   regenerate                        new token key generation: every access token becomes invalid
 *   upgrade-signature --from V        (run by the installer) sign settings stored before 0.9.2, see upgradeSignature;
 *                                     --from none only shows stored settings that are not signed, for a review
 *   upgrade-signature --accept FP     sign the settings shown for review (FP: printed with them)
 */
public final class Cli {

    private static final Set<String> TOP = Set.of("zimbraUrl", "viewOnly", "maxSizeMB", "tokenTtlMin", "openIn", "zimbraDocs",
        "hideZimbraDocs", "allowedFormats", "strategy");
    private static final Set<String> SERVER_KEYS = Set.of("name", "kind", "type", "url", "default", "allowIps", "enabled", "use",
        "maxDocs", "formats");

    private Cli() {
    }

    static final class Usage extends Exception {
        private static final long serialVersionUID = 1L;

        Usage(String m) {
            super(m, null, false, false);
        }
    }

    public static void main(String[] args) {
        int rc;
        try {
            rc = run(args);
        } catch (Usage u) {
            System.err.println("jt-zbr-doc-config: " + u.getMessage());
            System.err.println("usage: jt-zbr-doc-config show | set KEY=VALUE ... | unset servers.ID | import FILE | regenerate | upgrade-signature --accept FINGERPRINT");
            rc = 2;
        } catch (IllegalArgumentException e) {
            String m = e.getMessage();
            String hint = "servers.url_https".equals(m) ? " - the document server address must start with https://"
                : "servers.url_zimbra".equals(m) ? " - the document server must not use the address of the Zimbra web client" : "";
            System.err.println("jt-zbr-doc-config: invalid value: " + m + hint + " (nothing was changed)");
            rc = 3;
        } catch (Exception e) {
            System.err.println("jt-zbr-doc-config: failed: " + e);
            rc = 1;
        }
        System.exit(rc);
    }

    static int run(String[] args) throws Exception {
        if (args.length == 0) {
            throw new Usage("no command");
        }
        com.zimbra.common.util.CliUtil.toolSetup("WARN");
        if ("upgrade-signature".equals(args[0])) {
            int rc = upgradeSignature(args);
            Thread.sleep(500);   // let the log line go out before exit
            return rc;
        }
        Settings old = Settings.loadStrict();
        if (old.rejected != null) {
            System.err.println("jt-zbr-doc-config: the settings stored in LDAP (rev " + old.storedRev + ") are not used: " + old.rejected
                + ". Shown and changed here: the last good settings of this server; a change replaces the stored ones.");
        }
        JSONObject view = old.adminView();
        JSONArray vs = view.getJSONArray("servers");
        for (int i = 0; i < vs.length(); i++) {
            vs.getJSONObject(i).remove("hasSecret");
        }
        Settings next;
        switch (args[0]) {
            case "show":
                System.out.println(old.adminView().toString(2));
                return 0;
            case "regenerate":
                next = old.regenerated();
                break;
            case "set":
                if (args.length < 2) {
                    throw new Usage("set needs KEY=VALUE");
                }
                for (int i = 1; i < args.length; i++) {
                    int eq = args[i].indexOf('=');
                    if (eq <= 0) {
                        throw new Usage("not KEY=VALUE: " + args[i]);
                    }
                    set(view, args[i].substring(0, eq), args[i].substring(eq + 1));
                }
                next = Settings.merge(old, view);
                break;
            case "unset": {
                if (args.length != 2 || !args[1].startsWith("servers.")) {
                    throw new Usage("unset takes servers.ID");
                }
                String id = args[1].substring(8);
                JSONArray rest = new JSONArray();
                for (int k = 0; k < vs.length(); k++) {
                    if (!vs.getJSONObject(k).getString("id").equals(id)) {
                        rest.put(vs.get(k));
                    }
                }
                if (rest.length() == vs.length()) {
                    throw new Usage("no server " + id);
                }
                view.put("servers", rest);
                next = Settings.merge(old, view);
                break;
            }
            case "import": {
                if (args.length != 2) {
                    throw new Usage("import takes one file");
                }
                byte[] b = args[1].equals("-") ? System.in.readNBytes(1_048_577) : Files.readAllBytes(Paths.get(args[1]));
                if (b.length > 1_048_576) {
                    throw new Usage("import data larger than 1 MB");
                }
                JSONObject in = new JSONObject(new String(b, StandardCharsets.UTF_8));
                JSONArray a = in.optJSONArray("servers");
                for (int k = 0; a != null && k < a.length(); k++) {
                    a.getJSONObject(k).remove("hasSecret");
                    a.getJSONObject(k).remove("secretEnc");
                }
                next = Settings.merge(old, in);
                break;
            }
            default:
                throw new Usage("unknown command " + args[0]);
        }
        String what = Settings.describe(old, next);
        if (what.equals("no change") && old.rejected == null) {
            System.out.println("no change");
            return 0;
        }
        try {
            Settings.save(next, old.rev());
        } catch (Settings.Stale e) {
            System.err.println("jt-zbr-doc-config: the settings were changed meanwhile; nothing saved, run it again");
            return 4;
        }
        String by = System.getenv("JT_ZBR_DOC_BY");
        by = by == null || !by.matches("[A-Za-z0-9._-]{1,32}") ? "root" : by;
        Syslog.send("notice", "event=admin admin=" + by + " via=cli what=\"" + Anomalies.clean(what, 300) + "\"");
        Thread.sleep(500);   // let the log line go out before exit
        System.out.println("saved: " + what);
        System.out.println("mailbox servers use the new settings within a minute.");
        return 0;
    }

    /** the first version that signs its settings */
    static final int[] FIRST_SIGNING = { 0, 9, 2 };

    /** true when v ("x.y.z" with an optional "-suffix") is a version before 0.9.2; false for anything else ("none") */
    static boolean beforeSigning(String v) {
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("^(\\d{1,4})\\.(\\d{1,4})\\.(\\d{1,4})(-[a-z0-9]{1,20})?$").matcher(v == null ? "" : v);
        if (!m.matches()) {
            return false;
        }
        for (int i = 0; i < 3; i++) {
            int x = Integer.parseInt(m.group(i + 1));
            if (x != FIRST_SIGNING[i]) {
                return x < FIRST_SIGNING[i];
            }
        }
        return false;
    }

    /** the line that carries the reviewed settings to the root wrapper, which keeps them root only for --accept */
    static final String SNAPSHOT = "#SNAPSHOT ";

    /**
     * Installer upgrade step and its manual form (root, through the jt-zbr-doc-config wrapper):
     *   upgrade-signature --from VERSION      VERSION: the version installed before this run, or "none" (only show)
     *   upgrade-signature --accept FP -       the wrapper passes the reviewed settings on standard input
     * Settings stored before 0.9.2 carry no signature, and since 0.9.2 the extension uses only signed ones (Zimbra lets
     * any delegated administrator replace them with ConfigureZimletRequest). The installer signs them only when they are
     * the same as this server's local copy (written by the extension itself) and the version installed before was older
     * than 0.9.2: once, on the upgrade to the first signing version. Anything else is not signed automatically: the
     * settings are printed as the extension reads them (normalized: unknown keys dropped) with their full SHA-256
     * fingerprint, and the wrapper keeps exactly that normalized copy root only. --accept signs that kept copy, and only
     * when the fingerprint is the one of the copy and LDAP still holds the same settings: what is signed is what was
     * shown, nothing else.
     */
    static int upgradeSignature(String[] args) throws Exception {
        if (args.length == 4 && "--accept".equals(args[1]) && "-".equals(args[3])) {
            return acceptReviewed(args[2]);
        }
        if (args.length != 3 || !"--from".equals(args[1])) {
            throw new Usage("upgrade-signature --from VERSION (or --from none to see the stored settings) | --accept FINGERPRINT");
        }
        String from = args[2];
        JSONObject stored = Settings.storedRaw();
        Settings.Upgrade u = Settings.upgradeDecision(stored, Settings.readBackup());
        switch (u) {
            case NONE:
            case SIGNED:
                return 0;
            case INVALID:
                System.out.println("WARNING: the stored settings are not valid and are not used: open the settings page and save");
                return 0;
            case SIGN_MATCHES_LOCAL:
                if (beforeSigning(from)) {
                    Settings.signStored(stored);
                    System.out.println("signed the stored settings (rev " + stored.optInt("rev", 0) + ": the same as this server's local copy, "
                        + "upgrade from " + from + ")");
                    Syslog.send("notice", "event=settings_upgrade what=\"" + Anomalies.clean("upgrade-signature: stored settings rev " + stored.optInt("rev", 0) + " signed on the upgrade from " + from
                        + " (same as the local copy)", 600) + "\"");
                    return 0;
                }
                break;
            default:
                break;
        }
        JSONObject shown = Settings.normalizedStored(stored);
        System.out.println("WARNING: the stored settings (rev " + stored.optInt("rev", 0) + ") are " + (u == Settings.Upgrade.BAD_SIGNATURE
            ? "signed with a signature that does not match" : "not signed") + (u == Settings.Upgrade.SIGN_MATCHES_LOCAL
            ? "" : " and differ from this server's local copy") + ". They are not used: this server keeps its last good settings "
            + "(the defaults when it has none). Before 0.9.2 a delegated administrator could change them, so they are not signed "
            + "automatically. As jt-zbr-doc reads them:\n" + Settings.reviewText(stored)
            + "\nIf every document server above (with its allowed addresses) is yours: jt-zbr-doc-config upgrade-signature --accept " + SettingsSig.fingerprint(shown)
            + "\nOtherwise save the settings page (it shows this server's last good settings); that replaces them.");
        System.out.println(SNAPSHOT + shown.toString());
        Syslog.send("notice", "event=settings_upgrade what=\"" + Anomalies.clean("upgrade-signature: stored settings rev " + stored.optInt("rev", 0) + " not signed (" + u + "); review needed", 600) + "\"");
        return 0;
    }

    /** --accept: sign the reviewed copy (standard input), only for its fingerprint and only while LDAP holds the same. */
    static int acceptReviewed(String fp) throws Exception {
        String again = "; run jt-zbr-doc-config upgrade-signature --from none to see the stored settings again";
        byte[] in = System.in.readNBytes(1_048_577);
        JSONObject shown;
        try {
            shown = Settings.normalizedStored(new JSONObject(new String(in, StandardCharsets.UTF_8).trim()));
        } catch (Exception e) {
            System.out.println("not signed: no reviewed settings" + again);
            return 1;
        }
        String want = SettingsSig.fingerprint(shown);
        if (!want.equals(fp.trim().toLowerCase(Locale.ROOT))) {
            System.out.println("not signed: that is not the fingerprint of the settings shown last (or it was mistyped)" + again);
            return 1;
        }
        JSONObject stored = Settings.storedRaw();
        JSONObject now = null;
        try {
            now = stored == null ? null : Settings.normalizedStored(stored);
        } catch (IllegalArgumentException e) {
            // not valid any more: not the reviewed settings
        }
        if (now == null || !SettingsSig.canonical(now).equals(SettingsSig.canonical(shown))) {
            System.out.println("not signed: the stored settings are no longer the ones shown" + again);
            return 1;
        }
        if (SettingsSig.check(stored) == SettingsSig.State.OK) {
            System.out.println("nothing to sign: the stored settings are signed already");
            return 0;
        }
        Settings.signStored(shown);
        System.out.println("signed the stored settings (rev " + shown.optInt("rev", 0) + ") after review");
        Syslog.send("notice", "event=settings_upgrade what=\"" + Anomalies.clean("upgrade-signature: stored settings rev " + shown.optInt("rev", 0) + " signed after review (fingerprint " + want + ") by " + by(), 600) + "\"");
        return 0;
    }

    private static String by() {
        String by = System.getenv("JT_ZBR_DOC_BY");
        return by == null || !by.matches("[A-Za-z0-9._-]{1,32}") ? "root" : by;
    }

    static void set(JSONObject v, String key, String value) throws Exception {
        String[] p = key.split("\\.", -1);
        if (p.length == 1 && TOP.contains(p[0])) {
            switch (p[0]) {
                case "viewOnly":
                case "hideZimbraDocs":
                    v.put(p[0], bool(value));
                    break;
                case "maxSizeMB":
                case "tokenTtlMin":
                    v.put(p[0], num(p[0], value));
                    break;
                case "allowedFormats":
                    v.put(p[0], list(value));
                    break;
                default:
                    v.put(p[0], value.trim());
            }
        } else if (p.length == 2 && p[0].equals("formatMap")) {
            throw new Usage("formatMap was replaced in 0.2: use strategy=format and servers.ID.formats=" + p[1]);
        } else if (p.length == 3 && p[0].equals("servers") && SERVER_KEYS.contains(p[2])) {
            JSONArray s = v.getJSONArray("servers");
            JSONObject srv = null;
            for (int i = 0; i < s.length(); i++) {
                if (s.getJSONObject(i).getString("id").equals(p[1])) {
                    srv = s.getJSONObject(i);
                }
            }
            if (srv == null) {
                srv = new JSONObject().put("id", p[1]).put("name", p[1]).put("kind", "oxool").put("type", "wopi").put("url", "")
                    .put("allowIps", new JSONArray());
                s.put(srv);
            }
            switch (p[2]) {
                case "default":
                    if (bool(value)) {   // the list order is the priority: put it first
                        JSONArray re = new JSONArray().put(srv);
                        for (int i = 0; i < s.length(); i++) {
                            if (s.getJSONObject(i) != srv) {
                                re.put(s.getJSONObject(i));
                            }
                        }
                        v.put("servers", re);
                    }
                    break;
                case "allowIps":
                    srv.put("allowIps", list(value));
                    break;
                case "enabled":
                case "use":
                    srv.put(p[2], bool(value));
                    break;
                case "maxDocs":
                    srv.put(p[2], num(key, value));
                    break;
                case "formats":
                    if (value.trim().isEmpty()) {
                        srv.remove("formats");
                    } else {
                        srv.put("formats", list(value));
                    }
                    break;
                default:
                    srv.put(p[2], value.trim());
            }
        } else {
            throw new Usage("unknown setting " + key);
        }
    }

    private static JSONArray list(String v) {
        JSONArray a = new JSONArray();
        for (String c : v.split(",")) {
            if (!c.trim().isEmpty()) {
                a.put(c.trim());
            }
        }
        return a;
    }

    private static int num(String k, String v) throws Usage {
        try {
            return Integer.parseInt(v.trim());
        } catch (NumberFormatException e) {
            throw new Usage(k + " needs a number");
        }
    }

    private static boolean bool(String v) throws Usage {
        switch (v.trim().toLowerCase(Locale.ROOT)) {
            case "true": case "yes": case "on": case "1":
                return true;
            case "false": case "no": case "off": case "0":
                return false;
            default:
                throw new Usage("true or false expected, not " + v);
        }
    }
}
