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
 *   set KEY=VALUE [KEY=VALUE ...]     zimbraUrl, viewOnly, maxSizeMB, tokenTtlMin, openIn, zimbraDocs,
 *                                     allowedFormats=a,b  strategy=priority|balance|format|fixed
 *                                     servers.ID.name|kind|url  (kind: oxool, collabora, ncods)  servers.ID.allowIps=CIDR,CIDR
 *                                     servers.ID.enabled|use=true|false  servers.ID.maxDocs=N (0: no limit)
 *                                     servers.ID.formats=a,b (empty: every format the server offers)
 *                                     servers.ID.default=true (moves the server to the top of the list)
 *   unset servers.ID                  remove a doc server
 *   import FILE|-                     replace all settings with JSON in the form "show" prints
 *   regenerate                        new token key generation: every access token becomes invalid
 */
public final class Cli {

    private static final Set<String> TOP = Set.of("zimbraUrl", "viewOnly", "maxSizeMB", "tokenTtlMin", "openIn", "zimbraDocs",
        "allowedFormats", "strategy");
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
            System.err.println("usage: jt-zbr-doc-config show | set KEY=VALUE ... | unset servers.ID | import FILE | regenerate");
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
        Settings old = Settings.loadStrict();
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
        if (what.equals("no change")) {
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

    static void set(JSONObject v, String key, String value) throws Exception {
        String[] p = key.split("\\.", -1);
        if (p.length == 1 && TOP.contains(p[0])) {
            switch (p[0]) {
                case "viewOnly":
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
