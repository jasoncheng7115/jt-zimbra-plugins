package io.github.jasoncheng7115.zbrpmg;

import java.io.InputStream;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFileAttributes;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.regex.Pattern;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;

import org.json.JSONObject;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;

import com.zimbra.common.util.ZimbraLog;
import com.zimbra.cs.account.Provisioning;
import com.zimbra.cs.account.Zimlet;

/**
 * Zimbra-side settings edited in the Administration Console (keys of config.properties).
 *
 * Where they live: config.properties on each mailbox server stays the only file the extension runs from (the
 * installer, the command line and the README keep working as before). The console distributes the SHARED keys
 * through LDAP, like jt-zbr-ai and jt-zbr-doc: the config of the admin zimlet jt_zbr_pmg_admin holds
 * {"id", "rev", "by", "at", "shared": {key: value}, "sig"}. Every mailbox server with the extension checks it once a
 * minute ({@link #sync}) and, when id:rev differs from what it applied last (file {@link #MARKER}), checks the
 * signature ({@link SettingsSig}: Zimbra lets any delegated administrator replace this LDAP attribute through
 * ConfigureZimletRequest, so only settings this extension signed are applied, never an older revision) and the
 * values again, and writes them into its own config.properties. The LOCAL keys describe how mail reaches this one server
 * (upstream Zimbra MTAs, amavis ports) and are written into this server's file only.
 *
 * Writing: as the zimbra user (mailboxd), into a new file in the same directory with the permissions of the old one,
 * then renamed over it (atomic); never through a symbolic link. Comments, other keys and their order are kept.
 * A value edited in the file by hand stays until the next save in the console.
 */
final class Console {

    static final String ADMIN_ZIMLET = "jt_zbr_pmg_admin";
    static final Path DIR = Config.DIR;
    static final Path MARKER = DIR.resolve("console-applied");

    /** the same on every mailbox server (distributed through LDAP) */
    static final List<String> SHARED = Collections.unmodifiableList(Arrays.asList("pmg.api.url", "pmg.rest.url",
        "sso.baseUrl", "pmg.timeoutMs", "pmg.relays", "zimbra.hosts", "client.validityDays", "client.rotateDaysBefore"));
    /** this mailbox server only (its own file) */
    static final List<String> LOCAL = Collections.unmodifiableList(Arrays.asList("zimbra.relays", "zimbra.amavisPorts"));
    static final List<String> KEYS;
    static {
        List<String> k = new ArrayList<>(SHARED);
        k.addAll(LOCAL);
        KEYS = Collections.unmodifiableList(k);
    }
    static final Map<String, String> DEFAULTS = new HashMap<>();
    static {
        DEFAULTS.put("pmg.timeoutMs", "10000");
        DEFAULTS.put("client.validityDays", "365");
        DEFAULTS.put("client.rotateDaysBefore", "30");
        DEFAULTS.put("zimbra.amavisPorts", "10026,10032");
    }

    static final int MAX_LIST = 20;
    private static final Pattern LABEL = Pattern.compile("[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?");
    private static final Pattern IPV4 = Pattern.compile("(25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)(\\.(25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)){3}");
    private static final Pattern IPV6 = Pattern.compile("[0-9a-f:.]{2,45}");
    private static final Pattern URL = Pattern.compile("https://([a-z0-9.-]{1,253})(?::(\\d{1,5}))?(/[a-z0-9/]*)");
    private static final Pattern ID = Pattern.compile("[0-9a-f]{16}");

    private Console() {
    }

    /** A value the console refuses; the message is the key (the page names the field). */
    static final class Invalid extends IllegalArgumentException {
        private static final long serialVersionUID = 1L;

        Invalid(String key) {
            super(key, null);
        }
    }

    /** Somebody saved since the page was loaded. */
    static final class Stale extends Exception {
        private static final long serialVersionUID = 1L;

        Stale() {
            super("stale", null, false, false);
        }
    }

    // ---------------------------------------------------------------- validation

    /**
     * Checks and normalises every key of {@code in} that the console may set (unknown keys are refused). Values that
     * reach the file contain only [a-z0-9.:/,-]: nothing a properties file or a shell would read differently.
     */
    static Map<String, String> validate(JSONObject in) {
        Map<String, String> out = new LinkedHashMap<>();
        for (String k : JSONObject.getNames(in) == null ? new String[0] : JSONObject.getNames(in)) {
            if (!KEYS.contains(k)) {
                throw new Invalid(k.length() > 40 ? "unknown" : k.replaceAll("[^A-Za-z0-9.]", "_"));
            }
            Object v = in.opt(k);
            if (!(v instanceof String) || ((String) v).length() > 1000) {
                throw new Invalid(k);
            }
            out.put(k, value(k, (String) v));
        }
        if (out.containsKey("client.validityDays") || out.containsKey("client.rotateDaysBefore")) {
            int val = Integer.parseInt(out.getOrDefault("client.validityDays", "365"));
            int rot = Integer.parseInt(out.getOrDefault("client.rotateDaysBefore", "30"));
            if (rot * 2 > val) {
                throw new Invalid("client.rotateDaysBefore");   // at most half the lifetime: no rotation loop
            }
        }
        return out;
    }

    /** One value, normalised; throws {@link Invalid} with the key. */
    static String value(String k, String raw) {
        String v = raw.trim();
        switch (k) {
            case "pmg.api.url":
                return url(k, v, "/api/v1");
            case "pmg.rest.url":
                return url(k, v, "/api2/json");
            case "sso.baseUrl":
                return url(k, v, "/sso");
            case "pmg.timeoutMs":
                return number(k, v, 1000, 60000);
            case "client.validityDays":
                return number(k, v, 30, 825);
            case "client.rotateDaysBefore":
                return number(k, v, 7, 180);
            case "pmg.relays":
            case "zimbra.relays":
                return list(k, v, true, false);
            case "zimbra.hosts":
                return list(k, v, false, false);
            case "zimbra.amavisPorts": {
                String ports = list(k, v, false, true);
                if (ports.isEmpty() || ports.split(",").length > 4) {
                    throw new Invalid(k);
                }
                return ports;
            }
            default:
                throw new Invalid(k);
        }
    }

    /** https://host[:port]/path with exactly the path the PMG side serves; host: a DNS name or an IPv4 address. */
    static String url(String k, String v, String path) {
        String s = v.toLowerCase(Locale.ROOT);
        while (s.endsWith("/") && s.length() > 8) {
            s = s.substring(0, s.length() - 1);
        }
        java.util.regex.Matcher m = URL.matcher(s);
        if (s.length() > 300 || !m.matches() || !host(m.group(1), true) || !m.group(3).equals(path)) {
            throw new Invalid(k);
        }
        if (m.group(2) != null) {
            int p = Integer.parseInt(m.group(2));
            if (p < 1 || p > 65535 || m.group(2).startsWith("0")) {
                throw new Invalid(k);
            }
        }
        return s;
    }

    static String number(String k, String v, int min, int max) {
        if (!v.matches("[1-9][0-9]{0,5}")) {
            throw new Invalid(k);
        }
        int n = Integer.parseInt(v);
        if (n < min || n > max) {
            throw new Invalid(k);
        }
        return String.valueOf(n);
    }

    /** Comma / space separated list: host names (and IP addresses when ips), or port numbers; normalised "a,b". */
    static String list(String k, String v, boolean ips, boolean ports) {
        Set<String> out = new LinkedHashSet<>();
        for (String e : v.toLowerCase(Locale.ROOT).split("[\\s,;]+")) {
            if (e.isEmpty()) {
                continue;
            }
            if (ports) {
                out.add(number(k, e, 1, 65535));
            } else if (host(e, ips) || (ips && ipv6(e))) {
                out.add(e);
            } else {
                throw new Invalid(k);
            }
        }
        if (out.size() > MAX_LIST) {
            throw new Invalid(k);
        }
        return String.join(",", out);
    }

    /** A DNS host name (labels of letters, digits and '-'; a single label as in /etc/hosts too, but not all digits),
     *  or with ipv4 also an IPv4 address. */
    static boolean host(String h, boolean ipv4) {
        if (h.length() > 253) {
            return false;
        }
        if (IPV4.matcher(h).matches()) {
            return ipv4;
        }
        if (h.matches("[0-9.]+")) {
            return false;   // looks like an address but is not one
        }
        String[] labels = h.split("\\.", -1);
        for (String l : labels) {
            if (!LABEL.matcher(l).matches()) {
                return false;
            }
        }
        return !labels[labels.length - 1].matches("[0-9]+");
    }

    static boolean ipv6(String h) {
        if (!IPV6.matcher(h).matches() || h.indexOf(':') < 0) {
            return false;
        }
        try {
            return java.net.InetAddress.getByName(h) instanceof java.net.Inet6Address;   // a literal: no name lookup
        } catch (Exception e) {
            return false;
        }
    }

    // ---------------------------------------------------------------- this server's file

    /** The console keys as they are in this server's config.properties now (defaults where a key is missing). */
    static Map<String, String> current() throws Exception {
        Properties p = readFile();
        Map<String, String> out = new LinkedHashMap<>();
        for (String k : KEYS) {
            String v = p.getProperty(k);
            out.put(k, v == null ? DEFAULTS.getOrDefault(k, "") : v.trim());
        }
        return out;
    }

    static Properties readFile() throws Exception {
        Properties p = new Properties();
        Path f = Config.FILE;
        if (Files.isRegularFile(f, LinkOption.NOFOLLOW_LINKS)) {
            try (InputStream in = Files.newInputStream(f, LinkOption.NOFOLLOW_LINKS)) {
                p.load(in);
            }
        }
        return p;
    }

    /** The settings this server would run with after {@code changes}: for the connection test before saving. */
    static Config candidate(Map<String, String> changes) throws Exception {
        Properties p = readFile();
        for (Map.Entry<String, String> e : changes.entrySet()) {
            p.setProperty(e.getKey(), e.getValue());
        }
        return Config.fromProperties(p);
    }

    /**
     * Writes changes into config.properties (only keys whose value differs). Returns the keys changed.
     * Same directory, same permissions, atomic rename, no symbolic links.
     */
    static synchronized List<String> apply(Map<String, String> changes) throws Exception {
        return apply(Config.FILE, changes);
    }

    static synchronized List<String> apply(Path file, Map<String, String> changes) throws Exception {
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
            throw new IllegalStateException("not a regular file: " + file);
        }
        List<String> lines = new ArrayList<>(Arrays.asList(
            new String(Files.readAllBytes(file), StandardCharsets.ISO_8859_1).split("\r?\n", -1)));
        if (!lines.isEmpty() && lines.get(lines.size() - 1).isEmpty()) {
            lines.remove(lines.size() - 1);
        }
        Properties now = new Properties();
        try (InputStream in = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
            now.load(in);
        }
        List<String> changed = new ArrayList<>();
        for (Map.Entry<String, String> e : changes.entrySet()) {
            String k = e.getKey(), v = e.getValue();
            if (!KEYS.contains(k) || !v.matches("[a-z0-9.:/,\\-]*")) {
                throw new Invalid(k);   // never write anything else (checked by validate() already)
            }
            String old = now.getProperty(k);
            if (old != null && old.trim().equals(v)) {
                continue;
            }
            if (old == null && v.equals(DEFAULTS.getOrDefault(k, ""))) {
                continue;   // not in the file and the value is the built-in default: nothing to write
            }
            changed.add(k);
            boolean done = false;
            Pattern kp = Pattern.compile("^\\s*" + Pattern.quote(k) + "\\s*[=:].*$");
            boolean[] cont = continuations(lines);
            for (int i = 0; i < lines.size(); i++) {
                if (!cont[i] && kp.matcher(lines.get(i)).matches()) {
                    int end = i + 1;   // the lines a trailing backslash continues belong to this entry
                    while (end < lines.size() && cont[end]) {
                        end++;
                    }
                    lines.subList(i + 1, end).clear();
                    if (!done) {
                        lines.set(i, k + "=" + v);
                        done = true;
                    } else {
                        lines.remove(i--);   // a later duplicate would win in Properties: drop it
                    }
                    cont = continuations(lines);
                }
            }
            if (!done) {
                if (endsContinued(lines)) {
                    lines.add("");   // the last entry ends with a backslash: an empty line ends it, its value stays
                }
                lines.add(k + "=" + v);
            }
        }
        if (changed.isEmpty()) {
            return changed;
        }
        PosixFileAttributes a = Files.readAttributes(file, PosixFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        Set<PosixFilePermission> perms = a.permissions();
        Path dir = file.toAbsolutePath().getParent();
        if (dir == null) {
            throw new IllegalStateException("no directory: " + file);
        }
        Path tmp = Files.createTempFile(dir, ".config", ".tmp",
            PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
        try {
            Files.write(tmp, (String.join("\n", lines) + "\n").getBytes(StandardCharsets.ISO_8859_1));
            try {
                Files.getFileAttributeView(tmp, PosixFileAttributeView.class).setGroup(a.group());
            } catch (Exception e) {
                // same owner as before: mailboxd runs as the file's owner (zimbra); the group stays its primary group
            }
            Files.setPosixFilePermissions(tmp, perms);
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } finally {
            Files.deleteIfExists(tmp);
        }
        return changed;
    }

    /**
     * For each line of a properties file: true when it continues the previous entry (that one ends with an odd number
     * of backslashes, as java.util.Properties reads it). Comment and blank lines never continue onto the next line.
     */
    static boolean[] continuations(List<String> lines) {
        boolean[] c = new boolean[lines.size()];
        boolean open = false;
        for (int i = 0; i < lines.size(); i++) {
            String l = lines.get(i);
            c[i] = open;
            if (!open) {
                String t = l.replaceAll("^[ \\t\\f]+", "");
                if (t.isEmpty() || t.charAt(0) == '#' || t.charAt(0) == '!') {
                    continue;
                }
            }
            open = oddBackslashes(l);
        }
        return c;
    }

    /** true when a line added after the last one would be read as part of the last entry. */
    static boolean endsContinued(List<String> lines) {
        if (lines.isEmpty()) {
            return false;
        }
        boolean[] c = continuations(lines);
        String last = lines.get(lines.size() - 1);
        if (!c[c.length - 1]) {
            String t = last.replaceAll("^[ \\t\\f]+", "");
            if (t.isEmpty() || t.charAt(0) == '#' || t.charAt(0) == '!') {
                return false;
            }
        }
        return oddBackslashes(last);
    }

    private static boolean oddBackslashes(String l) {
        int n = 0;
        for (int i = l.length() - 1; i >= 0 && l.charAt(i) == '\\'; i--) {
            n++;
        }
        return (n & 1) != 0;
    }

    // ---------------------------------------------------------------- LDAP (shared keys)

    /** The stored config cannot be parsed (not JSON, broken XML, too large or too deep): rejected like unsigned settings. */
    static final class Malformed extends Exception {
        private static final long serialVersionUID = 1L;
        final int hash;

        Malformed(int hash) {
            super(MALFORMED, null, false, false);
            this.hash = hash;
        }
    }

    static final String MALFORMED = "the stored settings cannot be read (malformed)";
    static final String OLDER = "older revision than the one applied here";
    static final String SAME_REV = "same revision as the one applied here but other settings";

    /**
     * The stored console settings, or null when none were saved (or the admin zimlet is not deployed). Throws
     * {@link Malformed} when the stored config cannot be parsed, another exception when LDAP cannot be read.
     */
    static JSONObject stored() throws Exception {
        Provisioning prov = Provisioning.getInstance();
        Zimlet z = prov.getZimlet(ADMIN_ZIMLET);
        if (z == null) {
            return null;
        }
        prov.reload(z);   // another mailbox server may have saved meanwhile
        String raw = z.getAttr(Provisioning.A_zimbraZimletHandlerConfig, null);
        try {
            return parseConfig(raw);
        } catch (Exception | StackOverflowError e) {
            throw new Malformed(String.valueOf(raw).hashCode());
        }
    }

    /** For the console page: "sig" (not signed, wrong signature), "old" (older or replaced revision), "malformed". */
    static String rejectedCode(String why) {
        if (why == null) {
            return null;
        }
        if (why.startsWith(OLDER) || why.startsWith(SAME_REV)) {
            return "old";
        }
        return why.startsWith(MALFORMED) ? "malformed" : "sig";
    }

    static int rev(JSONObject st) {
        return st == null ? 0 : st.optInt("rev", 0);
    }

    /** writeMarker accepts at most 9 digits */
    static final long MAX_REV = 999_999_998L;
    /** how far untrusted stored settings may raise the next revision above the one applied here */
    static final long UNTRUSTED_REV_STEP = 1000;

    /**
     * The revision of the next save: above the revision applied here and above what LDAP holds now, so that no server,
     * also one that lags behind, takes the new settings for an older revision. A revision from settings that are not
     * trusted counts only up to UNTRUSTED_REV_STEP above the applied one: a revision near MAX_REV written by someone
     * else must not use up the range.
     */
    static long nextRev(boolean trusted, int storedRev, String appliedMarker) {
        String[] applied = appliedMarker == null ? new String[0] : appliedMarker.split(":");
        long ar = applied.length == 2 && applied[1].matches("[0-9]{1,9}") ? Long.parseLong(applied[1]) : 0;
        long sr = storedRev > 0 && storedRev < MAX_REV ? storedRev : 0;
        if (!trusted) {
            sr = Math.min(sr, ar + UNTRUSTED_REV_STEP);
        }
        return Math.max(ar, sr) + 1;
    }

    /**
     * Why stored settings must not be applied, or null when they may: they must carry a valid signature (only this
     * extension signs, see {@link SettingsSig}), must not have a lower revision than the settings applied here, whatever
     * their id (a signed copy written back later), and at the same revision must be the same settings (same id).
     * Throws when the key cannot be read. A server that has applied nothing yet takes any signed settings.
     */
    static String rejection(JSONObject st) throws Exception {
        return rejection(st, appliedMarker());
    }

    /** {@link #rejection(JSONObject)} against the given applied marker "id:rev" ("" when none). */
    static String rejection(JSONObject st, String appliedMarker) throws Exception {
        SettingsSig.State s = SettingsSig.check(st);
        if (s != SettingsSig.State.OK) {
            return SettingsSig.reason(s);
        }
        String[] applied = appliedMarker.split(":");
        if (applied.length == 2) {
            long ar = Long.parseLong(applied[1]);
            if (rev(st) < ar) {
                return OLDER + " (" + ar + ")";
            }
            if (rev(st) == ar && !applied[0].equals(st.optString("id", ""))) {
                return SAME_REV + " (" + ar + ")";
            }
        }
        return null;
    }

    private static volatile String lastRejected = "";

    /** Logs rejected stored settings once (activity log, HIGH anomaly); nothing of them is applied. */
    static void rejected(JSONObject st, String why) {
        rejected(marker(st) + "|" + SettingsSig.canonical(st).hashCode() + "|" + why, String.valueOf(rev(st)),
            Anomalies.clean(st.optString("by", ""), 100), why);
    }

    static void rejected(String key, String rev, String by, String why) {
        if (key.equals(lastRejected)) {
            return;
        }
        lastRejected = key;
        Activity.log("settings_rejected", "rev", rev, "by", by, "reason", why);
        Anomalies.record("settings_rejected", Anomalies.HIGH, "", "", "stored console settings rev " + rev + " (by " + by
            + ") not applied: " + why + ". They were not saved through the console (for example written with "
            + "ConfigureZimletRequest by a delegated administrator); the settings applied last stay in use. "
            + "Check them and save the settings page again.", 1);
    }

    /**
     * Stores the shared values in LDAP (rev + 1), signed ({@link SettingsSig}), after checking that nobody saved since
     * expectedRev was read. Stored settings that are not trusted ({@link #rejection}) give nothing to this save: keys
     * not sent keep the value this server applied last (its own file), the id stays the one applied here.
     */
    static synchronized JSONObject store(Map<String, String> shared, int expectedRev, String admin) throws Exception {
        JSONObject cur;
        try {
            cur = stored();
        } catch (Malformed e) {
            cur = null;   // unreadable: saved over (nothing taken from it)
        }
        if (expectedRev >= 0 && rev(cur) != expectedRev) {
            throw new Stale();
        }
        Provisioning prov = Provisioning.getInstance();
        Zimlet z = prov.getZimlet(ADMIN_ZIMLET);
        if (z == null) {
            throw new IllegalStateException("the settings page (zimlet " + ADMIN_ZIMLET + ") is not deployed");
        }
        boolean trusted = cur != null && ID.matcher(cur.optString("id", "")).matches() && rejection(cur) == null;
        JSONObject sh = new JSONObject();
        JSONObject prev = trusted ? cur.optJSONObject("shared") : null;
        Map<String, String> file = trusted ? null : current();
        for (String k : SHARED) {   // keys not sent keep their stored value
            String v = shared.containsKey(k) ? shared.get(k) : prev != null ? prev.optString(k, null) : file.get(k);
            if (v != null) {
                sh.put(k, v);
            }
        }
        String am = appliedMarker();
        String[] applied = am.split(":");
        String id = trusted ? cur.getString("id") : applied.length == 2 ? applied[0] : newId();
        long base = nextRev(trusted, rev(cur), am) - 1;
        if (base >= MAX_REV) {
            throw new IllegalStateException("settings revision out of range");
        }
        JSONObject next = new JSONObject().put("id", id).put("rev", (int) base + 1).put("by", Anomalies.clean(admin, 254))
            .put("at", System.currentTimeMillis()).put("shared", sh);
        SettingsSig.sign(next);
        Map<String, Object> attrs = new HashMap<>();
        attrs.put(Provisioning.A_zimbraZimletHandlerConfig, configXml(next.toString()));
        prov.modifyAttrs(z, attrs);
        return next;
    }

    private static final SecureRandom RANDOM = new SecureRandom();

    private static String newId() {
        byte[] b = new byte[8];
        RANDOM.nextBytes(b);
        StringBuilder sb = new StringBuilder();
        for (byte x : b) {
            sb.append(String.format("%02x", x));
        }
        return sb.toString();
    }

    static String marker(JSONObject st) {
        return st == null ? "" : st.optString("id", "") + ":" + rev(st);
    }

    static String appliedMarker() {
        try {
            if (!Files.isRegularFile(MARKER, LinkOption.NOFOLLOW_LINKS) || Files.size(MARKER) > 64) {
                return "";
            }
            return new String(Files.readAllBytes(MARKER), StandardCharsets.US_ASCII).trim();
        } catch (Exception e) {
            return "";
        }
    }

    static void writeMarker(String m) throws Exception {
        if (!m.matches("[0-9a-f]{16}:[0-9]{1,9}")) {
            return;
        }
        Path tmp = Files.createTempFile(DIR, ".console", ".tmp",
            PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
        try {
            Files.write(tmp, (m + "\n").getBytes(StandardCharsets.US_ASCII));
            Files.move(tmp, MARKER, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    /**
     * Applies settings saved in the console on another mailbox server (timer, once a minute): when the stored id:rev
     * differs from the one applied here, the shared values are checked again and written into this server's file.
     */
    static synchronized void sync() throws Exception {
        if (!Files.isDirectory(DIR, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        JSONObject st;
        try {
            st = stored();
        } catch (Malformed e) {
            rejected("malformed|" + e.hash, "-", "-", MALFORMED);
            return;
        }
        if (st == null) {
            return;
        }
        String why = rejection(st);
        if (why != null) {
            rejected(st, why);
            return;
        }
        if (rev(st) <= 0 || !ID.matcher(st.optString("id", "")).matches()) {
            return;   // signed by the console: does not happen
        }
        String m = marker(st);
        if (m.equals(appliedMarker())) {
            return;
        }
        JSONObject sh = st.optJSONObject("shared");
        Map<String, String> vals;
        JSONObject in = new JSONObject();
        for (String k : SHARED) {
            if (sh != null && sh.opt(k) instanceof String) {
                in.put(k, sh.getString(k));
            }
        }
        try {
            vals = validate(in);
        } catch (Invalid e) {
            Activity.log("settings_not_applied", "rev", String.valueOf(rev(st)), "by", st.optString("by", ""),
                "reason", "invalid value of " + e.getMessage());
            Anomalies.record("settings_invalid", Anomalies.HIGH, "", "", "stored console settings rev " + rev(st)
                + ": invalid " + e.getMessage(), 1);
            writeMarker(m);   // do not retry the same bad revision every minute (it is signed: a console save)
            return;
        }
        List<String> changed = apply(vals);
        writeMarker(m);
        Activity.log("settings_applied", "rev", String.valueOf(rev(st)), "by", st.optString("by", ""),
            "changed", changed.isEmpty() ? "nothing" : String.join(",", changed));
    }

    // ---------------------------------------------------------------- zimlet config XML

    private static String configXml(String json) {
        return "<zimletConfig name=\"" + ADMIN_ZIMLET + "\" version=\"1\"><global><property name=\"settings\">"
            + xmlEscape(json) + "</property></global></zimletConfig>";
    }

    private static String xmlEscape(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }

    /** What the console stores is a few KB: 4 elements, one JSON object with one more in it. */
    static final int MAX_XML = 65_536;
    static final int MAX_TAGS = 100;
    static final int MAX_BRACKETS = 50;

    /**
     * The settings in a zimlet config, or null when there are none. Anybody who may write the LDAP attribute decides what
     * it holds, and the signature is inside, so the size and the nesting are limited before anything is parsed: every
     * "<" (XML) and every "{" or "[" (JSON) counts, wherever it stands, which also limits the depth of both.
     */
    static JSONObject parseConfig(String xml) throws Exception {
        if (xml == null || xml.isEmpty()) {
            return null;
        }
        if (xml.length() > MAX_XML || count(xml, '<', '<') > MAX_TAGS) {
            throw new IllegalArgumentException("stored settings too large");
        }
        DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
        f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        f.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
        f.setExpandEntityReferences(false);
        f.setXIncludeAware(false);
        javax.xml.parsers.DocumentBuilder b = f.newDocumentBuilder();
        b.setErrorHandler(new org.xml.sax.helpers.DefaultHandler() {   // fail with an exception, print nothing
            @Override
            public void fatalError(org.xml.sax.SAXParseException e) throws org.xml.sax.SAXException {
                throw e;
            }
        });
        Document d = b.parse(new InputSource(new StringReader(xml)));
        NodeList props = d.getElementsByTagName("property");
        for (int i = 0; i < props.getLength(); i++) {
            Element p = (Element) props.item(i);
            if ("settings".equals(p.getAttribute("name"))) {
                String t = p.getTextContent();
                if (t == null || t.trim().isEmpty()) {
                    return null;
                }
                if (count(t, '{', '[') > MAX_BRACKETS) {
                    throw new IllegalArgumentException("stored settings nested too deeply");
                }
                return new JSONObject(t);
            }
        }
        return null;
    }

    private static int count(String s, char a, char b) {
        int n = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == a || c == b) {
                n++;
            }
        }
        return n;
    }

    /** "key: old -> new" for the audit log (values are plain settings, no secrets). */
    static String describe(Map<String, String> before, Map<String, String> after, List<String> keys) {
        StringBuilder sb = new StringBuilder();
        for (String k : keys) {
            if (sb.length() > 0) {
                sb.append("; ");
            }
            sb.append(k).append(": ").append(before.getOrDefault(k, "")).append(" -> ").append(after.getOrDefault(k, ""));
        }
        return sb.length() == 0 ? "no change" : sb.toString();
    }

    static void log(String what) {
        ZimbraLog.extensions.info("%s: %s", JtZbrPmgExtension.NAME, what);
    }
}
