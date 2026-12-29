package io.github.jasoncheng7115.zbrdlp;

import com.zimbra.common.service.ServiceException;
import com.zimbra.cs.account.Provisioning;
import com.zimbra.cs.account.Zimlet;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import org.json.JSONObject;

/**
 * The settings in LDAP (configuration of the administrator's zimlet), signed; see {@link SettingsSig} for the reason. Every server
 * reads them again after 20 seconds. What cannot be read or is not signed is not used: the last good settings stay.
 */
final class Shared {

    static final String ZIMLET = "jt_zbr_dlp_admin";
    private static final long FRESH = 20_000;
    private static final int PIECE = 10_000, MAX_PIECES = 100, MAX_BYTES = 8 << 20;
    private final java.nio.file.Path copy;
    private Settings now = Settings.initial();
    private boolean good;
    private int revision;
    private long at;
    private String problem = "";

    /** @param copy the last good settings on the own disk: deploying the zimlet again empties its configuration in LDAP */
    Shared(java.nio.file.Path copy) { this.copy = copy; }

    /** true once settings were read; before that nothing is known about what must be held */
    synchronized boolean known() { get(); return good; }

    synchronized String problem() { return problem; }

    synchronized Settings get() {
        long t = System.currentTimeMillis();
        if (at != 0 && t - at < FRESH && t >= at) { return now; }
        at = t;
        try {
            JSONObject o = null, local = null;
            try {
                o = stored();
            } catch (ServiceException | org.json.JSONException e) {
                if (good) { throw e; }
                o = local = own();   // the server has just started: rather the last good settings than none
                if (o == null) { throw e; }
                note("the settings in LDAP cannot be read: " + e.getMessage());
            }
            if (o == null) {
                JSONObject b = own();
                if (b != null) {
                    b.remove(SettingsSig.FIELD);
                    b = SettingsSig.sign(b);   // the key of this Zimbra may be a new one
                    write(b);
                    JtZbrDlpExtension.log("the settings in LDAP were empty and have been written again from the copy of this server", null);
                    o = b;
                }
            }
            if (o == null) {
                good = true;
                problem = "";
                return now;
            }
            if (o != local && SettingsSig.check(o) != SettingsSig.State.OK) {
                note("the stored settings are not signed by this plugin, or the key of this Zimbra (zimbraAuthTokenKey) is a new one");
                if (good) { return now; }
                o = local = own();   // after a start with a new key: the last good ones, until somebody saves the settings again
                if (o == null) { return now; }
            }
            int rev = o.optInt("rev");
            if (good && rev < revision) {
                note("the stored settings are older than those in use");
                return now;
            }
            now = new Settings(o.getJSONObject("settings"));
            if (o != local && (rev != revision || !good)) { keep(o); }
            revision = rev;
            good = true;
            if (o != local) { problem = ""; }
        } catch (Exception e) {
            note("the stored settings cannot be read: " + e.getMessage());
        }
        return now;
    }

    synchronized int revision() { get(); return revision; }

    private void note(String p) {
        if (!p.equals(problem)) { JtZbrDlpExtension.log(p + "; the last good ones stay in use", null); }
        problem = p;
    }

    private static JSONObject stored() throws ServiceException, org.json.JSONException {
        Provisioning prov = Provisioning.getInstance();
        Zimlet z = prov.getZimlet(ZIMLET);
        if (z == null) { throw new org.json.JSONException("the administrator's zimlet is missing"); }
        prov.reload(z);
        return join(z.getMultiAttr(Provisioning.A_zimbraZimletHandlerConfig));
    }

    /** One value of the attribute holds 10,240 characters: the settings are packed and cut into numbered pieces. */
    static String[] cut(JSONObject o) throws java.io.IOException {
        java.io.ByteArrayOutputStream b = new java.io.ByteArrayOutputStream();
        try (java.util.zip.GZIPOutputStream g = new java.util.zip.GZIPOutputStream(b)) { g.write(o.toString().getBytes(StandardCharsets.UTF_8)); }
        String s = Base64.getEncoder().encodeToString(b.toByteArray());
        int n = (s.length() + PIECE - 1) / PIECE;
        String[] v = new String[n];
        for (int i = 0; i < n; i++) { v[i] = "dlp1." + (i + 1) + "." + n + "." + s.substring(i * PIECE, Math.min(s.length(), (i + 1) * PIECE)); }
        return v;
    }

    static JSONObject join(String[] values) throws org.json.JSONException {
        java.util.TreeMap<Integer, String> m = new java.util.TreeMap<>();
        int n = 0;
        for (String v : values) {
            String[] p = v.trim().split("\\.", 4);
            if (p.length != 4 || !p[0].equals("dlp1") || !p[1].matches("\\d{1,3}") || !p[2].matches("\\d{1,3}")) { continue; }
            m.put(Integer.parseInt(p[1]), p[3]);
            n = Integer.parseInt(p[2]);
        }
        if (n == 0) { return null; }
        if (n > MAX_PIECES || m.size() != n || m.lastKey() != n) { throw new org.json.JSONException("pieces missing"); }
        try (java.util.zip.GZIPInputStream g = new java.util.zip.GZIPInputStream(new java.io.ByteArrayInputStream(Base64.getDecoder().decode(String.join("", m.values()))))) {
            byte[] b = g.readNBytes(MAX_BYTES + 1);
            if (b.length > MAX_BYTES) { throw new org.json.JSONException("too large"); }
            return new JSONObject(new String(b, StandardCharsets.UTF_8));
        } catch (java.io.IOException | IllegalArgumentException e) {
            throw new org.json.JSONException("damaged");
        }
    }

    /** @param seen the revision the page showed: somebody else's change in between must not be lost */
    synchronized void save(Settings s, int seen) throws Exception {
        at = 0;
        get();
        if (!good) { throw new Http.Reject(409, "settings_unreadable"); }   // saving would replace rules that nobody has seen
        if (seen != revision) { throw new Http.Reject(409, "changed_meanwhile"); }
        JSONObject o = SettingsSig.sign(new JSONObject().put("rev", revision + 1).put("settings", s.json()));
        write(o);
        keep(o);
        now = s;
        revision++;
        good = true;
        problem = "";
        at = System.currentTimeMillis();
    }

    private static void write(JSONObject o) throws Exception {
        Provisioning prov = Provisioning.getInstance();
        Zimlet z = prov.getZimlet(ZIMLET);
        if (z == null) { throw new Http.Reject(503, "zimlet_missing"); }
        String[] v = cut(o);
        if (v.length > MAX_PIECES) { throw new Http.Reject(413, "too_large"); }
        Map<String, Object> m = new HashMap<>();
        m.put(Provisioning.A_zimbraZimletHandlerConfig, v);
        prov.modifyAttrs(z, m);
    }

    /** The copy lies in a directory only Zimbra's own user can write to: it needs no signature, unlike what is in LDAP. */
    private JSONObject own() {
        try {
            return java.nio.file.Files.size(copy) > MAX_BYTES ? null : new JSONObject(java.nio.file.Files.readString(copy));
        } catch (java.io.IOException | org.json.JSONException e) {
            return null;
        }
    }

    private void keep(JSONObject o) {
        try {
            Cases.save(copy, out -> out.write(o.toString().getBytes(StandardCharsets.UTF_8)));
        } catch (java.io.IOException e) {
            JtZbrDlpExtension.log("copy of the settings not written", e);
        }
    }
}
