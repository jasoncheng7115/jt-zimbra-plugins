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
 *   import FILE                   replace all settings with a JSON file in the form "show" prints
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
            System.err.println("usage: jt-zbr-ai-config show | set KEY=VALUE ... | unset servers.ID | import FILE");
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
        Settings old = Settings.loadStrict();   // refuses to work on defaults when the stored settings cannot be read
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
                if (args.length != 2 || !args[1].startsWith("servers.")) {
                    throw new Usage("unset takes servers.ID");
                }
                JSONArray s = view.getJSONArray("servers");
                int i = indexOf(s, args[1].substring(8));
                if (i < 0) {
                    throw new Usage("no server " + args[1].substring(8));
                }
                JSONArray rest = new JSONArray();
                for (int k = 0; k < s.length(); k++) {
                    if (k != i) {
                        rest.put(s.get(k));
                    }
                }
                view.put("servers", rest);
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
        if (what.equals("no change")) {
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
