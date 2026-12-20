package io.github.jasoncheng7115.zbrai;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.TimeUnit;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Settings from the command line, for scripts and servers managed without the Administration Console.
 * Installed as /usr/local/sbin/jt-zbr-ai-config (runs this class as zimbra through zmjava). The same checks as the
 * settings page apply (Settings.merge), API keys are encrypted the same way, and every change is written to the system
 * log (tag jt-zbr-ai). Running mailbox servers pick the change up within a minute.
 *
 *   show                          settings as JSON (API keys only as "hasKey")
 *   set KEY=VALUE [KEY=VALUE ...] change values, all at once (nothing is saved if one is invalid)
 *   unset servers.ID              remove an AI server
 *   unset searchRelax[.max|.steps] back to the default (AI search that finds nothing: 4 relaxed searches, every way)
 *   import FILE                   replace all settings with a JSON file in the form "show" prints
 *   upgrade-signature --from V     (run by the installer) sign settings stored before 1.0.4, see upgradeSignature;
 *                                  --from none only shows stored settings that are not signed, for a review
 *   upgrade-signature --accept FP  sign the settings shown for review (FP: printed with them)
 */
public final class Cli {

    private static final Set<String> BOOL = Set.of("enabled", "external", "allowExternal");
    private static final Set<String> INT = Set.of("maxTokens", "timeoutSec", "perUserDaily", "maxConcurrent",
        "maxInputChars", "threadMessages");
    private static final Set<String> FEATURE_KEYS = Set.of("enabled", "server", "model", "think", "maxTokens",
        "timeoutSec", "external", "cos");
    private static final Set<String> SERVER_KEYS = Set.of("name", "url", "key");
    private static final Set<String> LIMIT_KEYS = Set.of("perUserDaily", "maxConcurrent", "maxInputChars", "threadMessages");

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
            System.err.println("jt-zbr-ai-config: " + u.getMessage());
            System.err.println("usage: jt-zbr-ai-config show | set KEY=VALUE ... | unset servers.ID | unset searchRelax[.max|.steps] | import FILE"
                + " | upgrade-signature --accept FINGERPRINT");
            System.err.println("  searchRelax.max=0..4 (0 = off)  searchRelax.steps=" + String.join(",", Settings.RELAX_STEPS) + " (any of them, empty = none)");
            rc = 2;
        } catch (IllegalArgumentException e) {
            System.err.println("jt-zbr-ai-config: invalid value: " + e.getMessage() + " (nothing was changed)");
            rc = 3;
        } catch (Exception e) {
            System.err.println("jt-zbr-ai-config: failed: " + e);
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
            return upgradeSignature(args);
        }
        Settings old = Settings.loadStrict();   // refuses to work on defaults when the stored settings cannot be read
        if (old.rejected != null) {
            System.err.println("jt-zbr-ai-config: the settings stored in LDAP (rev " + old.storedRev + ") are not used: " + old.rejected
                + ". Shown and changed below: the last good settings of this server; a change replaces the stored ones.");
        }
        JSONObject view = editable(old);
        switch (args[0]) {
            case "show":
            case "export":
                System.out.println(old.adminView().toString(2));
                return 0;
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
                break;
            case "unset":
                if (args.length != 2) {
                    throw new Usage("unset takes servers.ID or searchRelax[.max|.steps]");
                }
                unset(view, args[1]);
                break;
            case "import":
                if (args.length != 2) {
                    throw new Usage("import takes one file");
                }
                view = new JSONObject(readImport(args[1]));
                view.remove("rev");
                JSONArray in = view.optJSONArray("servers");
                for (int k = 0; in != null && k < in.length(); k++) {
                    JSONObject o = in.getJSONObject(k);
                    o.remove("hasKey");
                    o.remove("keyUnreadable");
                    o.remove("keyEnc");   // keys come only as "key" (encrypted here) or stay as stored
                }
                break;
            default:
                throw new Usage("unknown command " + args[0]);
        }
        Settings next = Settings.merge(old, view);
        String what = Settings.describe(old, next);
        if (what.equals("no change") && old.rejected == null) {
            System.out.println("no change");
            return 0;
        }
        try {
            Settings.save(next, old.rev());
        } catch (Settings.Stale e) {
            System.err.println("jt-zbr-ai-config: the settings were changed meanwhile (console or another command); nothing saved, run it again");
            return 4;
        }
        String by = System.getenv("JT_ZBR_AI_BY");
        by = by == null || !by.matches("[A-Za-z0-9._-]{1,32}") ? "root" : by;
        syslog("settings changed from the command line by " + by + ": " + what);
        System.out.println("saved: " + what);
        System.out.println("mailbox servers use the new settings within a minute.");
        return 0;
    }

    /** "-": standard input (the wrapper reads the file as root and passes it on); otherwise a path. At most 1 MB. */
    private static String readImport(String arg) throws Exception {
        byte[] b;
        if (arg.equals("-")) {
            b = System.in.readNBytes(1_048_577);
        } else {
            if (Files.size(Paths.get(arg)) > 1_048_576) {
                throw new Usage("import file larger than 1 MB");
            }
            b = Files.readAllBytes(Paths.get(arg));
        }
        if (b.length > 1_048_576) {
            throw new Usage("import data larger than 1 MB");
        }
        return new String(b, StandardCharsets.UTF_8);
    }

    /** The stored settings in the form the settings page sends back (no key material). */
    private static JSONObject editable(Settings s) throws Exception {
        JSONObject v = s.adminView();
        JSONArray a = v.getJSONArray("servers");
        for (int i = 0; i < a.length(); i++) {
            a.getJSONObject(i).remove("hasKey");
            a.getJSONObject(i).remove("keyUnreadable");
        }
        return v;
    }

    /** unset servers.ID: remove the server; unset searchRelax, searchRelax.max, searchRelax.steps: back to the default. */
    static void unset(JSONObject view, String key) throws Exception {
        if (key.equals("searchRelax")) {
            view.put("searchRelax", Settings.searchRelax(null));
            return;
        }
        if (key.equals("searchRelax.max") || key.equals("searchRelax.steps")) {
            relax(view).remove(key.substring(12));   // a missing part gets its default
            return;
        }
        if (!key.startsWith("servers.")) {
            throw new Usage("unset takes servers.ID or searchRelax[.max|.steps]");
        }
        JSONArray s = view.getJSONArray("servers");
        int i = indexOf(s, key.substring(8));
        if (i < 0) {
            throw new Usage("no server " + key.substring(8));
        }
        JSONArray rest = new JSONArray();
        for (int k = 0; k < s.length(); k++) {
            if (k != i) {
                rest.put(s.get(k));
            }
        }
        view.put("servers", rest);
    }

    /** the view's searchRelax object (the defaults when the view has none) */
    private static JSONObject relax(JSONObject view) throws Exception {
        JSONObject r = view.optJSONObject("searchRelax");
        if (r == null) {
            r = Settings.searchRelax(null);
            view.put("searchRelax", r);
        }
        return r;
    }

    static void set(JSONObject v, String key, String value) throws Exception {
        String[] p = key.split("\\.", -1);
        if (p.length == 1 && p[0].equals("allowExternal")) {
            v.put("allowExternal", bool(value));
        } else if (p.length == 3 && p[0].equals("features") && FEATURE_KEYS.contains(p[2])) {
            JSONObject f = v.getJSONObject("features");
            boolean any = false;
            for (String name : Settings.FEATURES) {
                if (p[1].equals("*") || p[1].equals(name)) {
                    f.getJSONObject(name).put(p[2], value(p[2], value));
                    f.getJSONObject(name).remove("auto");   // AI search: set up by the administrator from now on
                    any = true;
                }
            }
            if (!any) {
                throw new Usage("no feature " + p[1] + " (" + String.join(", ", Settings.FEATURES) + ", *)");
            }
        } else if (p.length == 2 && p[0].equals("history") && (p[1].equals("enabled") || p[1].equals("cos"))) {
            JSONObject h = v.optJSONObject("history");
            if (h == null) {
                h = new JSONObject().put("enabled", true).put("cos", new JSONArray());
                v.put("history", h);
            }
            h.put(p[1], value(p[1], value));
        } else if (p.length == 2 && p[0].equals("searchRelax") && p[1].equals("max")) {
            String m = value.trim();
            if (!m.matches("-?[0-9]{1,9}")) {   // the range is checked with the rest (Settings.merge)
                throw new IllegalArgumentException("searchRelax.max");
            }
            relax(v).put("max", Integer.parseInt(m));
        } else if (p.length == 2 && p[0].equals("searchRelax") && p[1].equals("steps")) {
            JSONArray a = new JSONArray();
            for (String x : value.split(",", -1)) {
                if (!x.trim().isEmpty()) {
                    a.put(x.trim());   // names and duplicates are checked with the rest (Settings.merge)
                }
            }
            relax(v).put("steps", a);
        } else if (p.length == 2 && p[0].equals("limits") && LIMIT_KEYS.contains(p[1])) {
            v.getJSONObject("limits").put(p[1], value(p[1], value));
        } else if (p.length == 3 && p[0].equals("servers") && SERVER_KEYS.contains(p[2])) {
            JSONArray s = v.getJSONArray("servers");
            int i = indexOf(s, p[1]);
            if (i < 0) {
                s.put(new JSONObject().put("id", p[1]).put("name", p[1]).put("url", ""));
                i = s.length() - 1;
            }
            String val = value;
            if (p[2].equals("key") && val.equals("-")) {
                BufferedReader r = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
                val = r.readLine();
                if (val == null) {
                    throw new Usage("no key on standard input");
                }
                val = val.trim();
                if (val.isEmpty()) {
                    throw new Usage("empty key on standard input (to remove a key: servers." + p[1] + ".key=)");
                }
            } else if (p[2].equals("key") && !val.isEmpty()) {
                throw new Usage("give the key on standard input (servers." + p[1] + ".key=-), not on the command line");
            }
            s.getJSONObject(i).put(p[2], val);
        } else {
            throw new Usage("unknown setting " + key);
        }
    }

    private static Object value(String k, String v) throws Usage {
        if (BOOL.contains(k)) {
            return bool(v);
        }
        if (INT.contains(k)) {
            try {
                return Integer.parseInt(v.trim());
            } catch (NumberFormatException e) {
                throw new Usage(k + " needs a number");
            }
        }
        if (k.equals("cos")) {
            JSONArray a = new JSONArray();
            for (String c : v.split(",")) {
                if (!c.trim().isEmpty()) {
                    a.put(c.trim());
                }
            }
            return a;
        }
        return v.trim();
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

    private static int indexOf(JSONArray s, String id) throws Exception {
        for (int i = 0; i < s.length(); i++) {
            if (s.getJSONObject(i).getString("id").equals(id)) {
                return i;
            }
        }
        return -1;
    }

    /** the first version that signs its settings */
    static final int[] FIRST_SIGNING = { 1, 0, 4 };

    /** true when v ("x.y.z" with an optional "-suffix") is a version before 1.0.4; false for anything else ("none") */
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
     * Installer upgrade step and its manual form (root, through the jt-zbr-ai-config wrapper):
     *   upgrade-signature --from VERSION      VERSION: the version installed before this run, or "none" (only show)
     *   upgrade-signature --accept FP -       the wrapper passes the reviewed settings on standard input
     * Settings stored before 1.0.4 carry no signature, and since 1.0.4 the extension uses only signed ones (Zimbra lets
     * any delegated administrator replace them with ConfigureZimletRequest). The installer signs them only when they are
     * the same as this server's local copy (written by the extension itself) and the version installed before was older
     * than 1.0.4: once, on the upgrade to the first signing version. Anything else is not signed automatically: the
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
                    syslog("upgrade-signature: stored settings rev " + stored.optInt("rev", 0) + " signed on the upgrade from " + from
                        + " (same as the local copy)");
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
            + "(the defaults when it has none). Before 1.0.4 a delegated administrator could change them, so they are not signed "
            + "automatically. As jt-zbr-ai reads them:\n" + Settings.reviewText(stored)
            + "\nIf every AI server above is yours: jt-zbr-ai-config upgrade-signature --accept " + SettingsSig.fingerprint(shown)
            + "\nOtherwise save the settings page (it shows this server's last good settings); that replaces them.");
        System.out.println(SNAPSHOT + shown.toString());
        syslog("upgrade-signature: stored settings rev " + stored.optInt("rev", 0) + " not signed (" + u + "); review needed");
        return 0;
    }

    /** --accept: sign the reviewed copy (standard input), only for its fingerprint and only while LDAP holds the same. */
    static int acceptReviewed(String fp) throws Exception {
        String again = "; run jt-zbr-ai-config upgrade-signature --from none to see the stored settings again";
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
        syslog("upgrade-signature: stored settings rev " + shown.optInt("rev", 0) + " signed after review (fingerprint " + want + ") by " + by());
        return 0;
    }

    private static String by() {
        String by = System.getenv("JT_ZBR_AI_BY");
        return by == null || !by.matches("[A-Za-z0-9._-]{1,32}") ? "root" : by;
    }

    private static void syslog(String line) {
        for (String b : new String[] { "/usr/bin/logger", "/bin/logger" }) {
            if (Files.isExecutable(Paths.get(b))) {
                try {
                    Process p = new ProcessBuilder(b, "-t", "jt-zbr-ai", "-p", "user.notice", "--", line.replaceAll("[\\p{Cntrl}\\u2028\\u2029\\u0085]", " "))
                        .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
                    p.waitFor(5, TimeUnit.SECONDS);
                } catch (Exception e) {
                    System.err.println("jt-zbr-ai-config: not written to the system log: " + e.getMessage());
                }
                return;
            }
        }
    }
}
