package io.github.jasoncheng7115.zbrwho;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Locale;

import org.json.JSONException;
import org.json.JSONObject;

/** What the administrator sets; a file with mode 600, because it holds the jt-ipam token and the MaxMind key. Immutable. */
final class Settings {
    static final int MAX_KEEP = 400;
    int keepDays = 90, userDays = 30;
    boolean dns = true, ipamNames;
    String places = "none";          // none, ipam, maxmind
    String ipamUrl = "", ipamToken = "", ipamUntil = "", account = "", key = "";
    String home = "";                // country of the server; empty: from its time zone

    static final class Bad extends Exception {
        private static final long serialVersionUID = 1L;
        Bad(String field) { super(field, null, false, false); }
    }

    static Settings load(Path p) throws IOException {
        try {
            if (Files.size(p) > 65536) { throw new IOException("settings file too large"); }
            return new Settings().with(new JSONObject(Files.readString(p)));
        } catch (NoSuchFileException e) {
            return new Settings();
        } catch (JSONException | Bad e) {
            throw new IOException("settings file damaged: " + e.getMessage());
        }
    }

    /** a copy with the values given; an empty secret means "as before", null removes it */
    Settings with(JSONObject o) throws Bad {
        Settings s = new Settings();
        s.keepDays = range(o, "keepDays", keepDays, 1, MAX_KEEP);
        s.userDays = range(o, "userDays", userDays, 1, MAX_KEEP);
        if (s.userDays > s.keepDays) { throw new Bad("userDays"); }
        s.dns = o.optBoolean("dns", dns);
        s.ipamNames = o.optBoolean("ipamNames", ipamNames);
        s.places = o.optString("places", places);
        if (!s.places.matches("none|ipam|maxmind")) { throw new Bad("places"); }
        s.ipamUrl = url(o.optString("ipamUrl", ipamUrl));
        s.ipamUntil = match(o.optString("ipamUntil", ipamUntil), "|\\d{4}-\\d\\d-\\d\\d", "ipamUntil");
        s.ipamToken = secret(o, "ipamToken", ipamToken);
        if (!s.ipamUrl.equals(ipamUrl) && !ipamUrl.isEmpty() && o.optString("ipamToken", "").trim().isEmpty()) { s.ipamToken = ""; }   // a token never goes to another server
        s.account = match(o.optString("account", account).trim(), "\\d{0,12}", "account");
        s.key = secret(o, "key", key);
        s.home = match(o.optString("home", home).trim().toUpperCase(Locale.ROOT), "|[A-Z]{2}", "home");
        if ((s.ipamNames || s.places.equals("ipam")) && s.ipamUrl.isEmpty()) { throw new Bad("ipamUrl"); }
        return s;
    }

    private static int range(JSONObject o, String k, int d, int min, int max) throws Bad {
        int v = o.optInt(k, d);
        if (v < min || v > max) { throw new Bad(k); }
        return v;
    }

    private static String match(String v, String re, String k) throws Bad {
        if (!v.matches(re)) { throw new Bad(k); }
        return v;
    }

    private static String secret(JSONObject o, String k, String before) throws Bad {
        if (o.has(k) && o.isNull(k)) { return ""; }
        String v = o.optString(k, "").trim();
        if (v.isEmpty()) { return before; }
        return match(v, "[\\x21-\\x7e]{1,300}", k);
    }

    private static String url(String v) throws Bad {
        v = v.trim();
        while (v.endsWith("/")) { v = v.substring(0, v.length() - 1); }
        if (v.isEmpty()) { return v; }
        try {
            URI u = new URI(v);
            if (!"https".equals(u.getScheme()) || u.getHost() == null || u.getRawUserInfo() != null || u.getRawQuery() != null || u.getRawFragment() != null || v.length() > 300) { throw new Bad("ipamUrl"); }
            return v;
        } catch (java.net.URISyntaxException e) {
            throw new Bad("ipamUrl");
        }
    }

    private JSONObject common() throws JSONException {
        return new JSONObject().put("keepDays", keepDays).put("userDays", userDays).put("dns", dns).put("ipamNames", ipamNames).put("places", places)
            .put("ipamUrl", ipamUrl).put("ipamUntil", ipamUntil).put("account", account).put("home", home);
    }

    /** for the administrator's page: secrets only as "is there one" */
    JSONObject shown() throws JSONException {
        return common().put("ipamTokenSet", !ipamToken.isEmpty()).put("keySet", !key.isEmpty());
    }

    void save(Path p) throws IOException {
        try {
            Files.createDirectories(p.resolveSibling(""), PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
            Path t = p.resolveSibling(Tail.name(p) + ".new");
            Files.deleteIfExists(t);
            Files.createFile(t, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
            Files.write(t, common().put("ipamToken", ipamToken).put("key", key).toString(1).getBytes(StandardCharsets.UTF_8));
            Files.move(t, p, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (JSONException e) {
            throw new IOException(e);
        }
    }
}
