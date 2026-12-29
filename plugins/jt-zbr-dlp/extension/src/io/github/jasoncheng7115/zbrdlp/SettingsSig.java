package io.github.jasoncheng7115.zbrdlp;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Base64;
import java.util.TreeSet;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import org.json.JSONArray;
import org.json.JSONObject;

import com.zimbra.cs.account.Provisioning;

/**
 * Signature of the administrator settings stored in LDAP (zimbraZimletHandlerConfig of the admin zimlet).
 *
 * Why: Zimbra's ConfigureZimletRequest writes that attribute for any delegated administrator (ConfigureZimlet makes
 * no rights check; verified on Zimbra 10.1 with a delegated admin that has no grants at all), and LDAP records every
 * write as uid=zimbra. The attribute alone therefore does not show that a global administrator saved it through the
 * console. Every save by this extension adds "sig"; a mailbox server applies stored settings only with a valid one.
 *
 *   sig = "v1." + base64url(HMAC-SHA256(key, LABEL + "\n" + canonical(settings without "sig")))
 *   key = HMAC-SHA256(zimbraAuthTokenKey with the lowest version, LABEL + " key")
 *
 * zimbraAuthTokenKey is in the LDAP global config, so every mailbox server reads the same value; Zimbra returns it
 * empty to delegated administrators (GetConfig and GetAllConfig, checked), and whoever has it can already sign
 * Zimbra admin auth tokens, so it adds no new trust. Replacing it makes the stored signature invalid: the servers
 * keep the settings they applied last, and the next save in the console signs with the new key.
 *
 * canonical: JSON with object keys sorted, no white space, strings escaped only where JSON requires it, numbers as
 * plain decimals: the same bytes on every server whatever order the JSON library keeps the keys in.
 */
final class SettingsSig {

    static final String FIELD = "sig";
    static final String LABEL = "jt-zbr-dlp settings v1";

    enum State { OK, UNSIGNED, BAD }

    /** For tests only: used instead of the key derived from zimbraAuthTokenKey when set. */
    private static volatile byte[] testKey;

    /** For tests only (null: the real key again). */
    static void useTestKey(byte[] k) {
        testKey = k == null ? null : k.clone();
    }

    private SettingsSig() {
    }

    /** Adds (or replaces) the signature of j; returns j. */
    static JSONObject sign(JSONObject j) throws Exception {
        j.remove(FIELD);
        j.put(FIELD, mac(key(), j));
        return j;
    }

    /** OK, UNSIGNED (no "sig") or BAD (wrong, malformed). Throws only when the key cannot be read. */
    static State check(JSONObject j) throws Exception {
        Object s = j == null ? null : j.opt(FIELD);
        if (s == null) {
            return State.UNSIGNED;
        }
        if (!(s instanceof String) || !((String) s).startsWith("v1.") || ((String) s).length() > 100) {
            return State.BAD;
        }
        byte[] want = mac(key(), j).getBytes(StandardCharsets.US_ASCII);
        return MessageDigest.isEqual(want, ((String) s).getBytes(StandardCharsets.US_ASCII)) ? State.OK : State.BAD;
    }

    /**
     * Fingerprint of settings for "upgrade-signature --accept": the full SHA-256 (64 hex digits) over the label and the
     * canonical form without the signature. Callers pass the normalized settings, so nothing the extension would drop
     * (unknown keys, a nonce) is in what an administrator reviews, accepts and signs.
     */
    static String fingerprint(JSONObject j) throws Exception {
        StringBuilder c = new StringBuilder(LABEL).append('\n');
        canonical(c, j, true);
        byte[] h = MessageDigest.getInstance("SHA-256").digest(c.toString().getBytes(StandardCharsets.UTF_8));
        StringBuilder sb = new StringBuilder();
        for (byte x : h) {
            sb.append(String.format("%02x", x));
        }
        return sb.toString();
    }

    static String reason(State s) {
        return s == State.UNSIGNED ? "not signed" : "signature does not match";
    }

    private static String mac(byte[] key, JSONObject j) throws Exception {
        Mac m = Mac.getInstance("HmacSHA256");
        m.init(new SecretKeySpec(key, "HmacSHA256"));
        StringBuilder sb = new StringBuilder(LABEL).append('\n');
        canonical(sb, j, true);
        return "v1." + Base64.getUrlEncoder().withoutPadding().encodeToString(m.doFinal(sb.toString().getBytes(StandardCharsets.UTF_8)));
    }

    static String canonical(Object v) {
        StringBuilder sb = new StringBuilder();
        canonical(sb, v, false);
        return sb.toString();
    }

    private static void canonical(StringBuilder sb, Object v, boolean top) {
        if (v == null || v == JSONObject.NULL) {
            sb.append("null");
        } else if (v instanceof Boolean) {
            sb.append(((Boolean) v).booleanValue() ? "true" : "false");
        } else if (v instanceof Number) {
            sb.append(number((Number) v));
        } else if (v instanceof JSONObject) {
            JSONObject o = (JSONObject) v;
            TreeSet<String> keys = new TreeSet<>();
            String[] names = JSONObject.getNames(o);
            if (names != null) {
                keys.addAll(Arrays.asList(names));
            }
            sb.append('{');
            boolean first = true;
            for (String k : keys) {
                if (top && FIELD.equals(k)) {
                    continue;
                }
                if (!first) {
                    sb.append(',');
                }
                first = false;
                quote(sb, k);
                sb.append(':');
                canonical(sb, o.opt(k), false);
            }
            sb.append('}');
        } else if (v instanceof JSONArray) {
            JSONArray a = (JSONArray) v;
            sb.append('[');
            for (int i = 0; i < a.length(); i++) {
                if (i > 0) {
                    sb.append(',');
                }
                canonical(sb, a.opt(i), false);
            }
            sb.append(']');
        } else {
            quote(sb, String.valueOf(v));
        }
    }

    private static String number(Number n) {
        if (n instanceof Integer || n instanceof Long || n instanceof Short || n instanceof Byte || n instanceof BigInteger) {
            return n.toString();
        }
        BigDecimal d;
        try {
            d = new BigDecimal(n.toString());
        } catch (NumberFormatException e) {
            return "null";   // NaN, infinity: not valid JSON, never written by the extension
        }
        d = d.stripTrailingZeros();
        return d.scale() <= 0 ? d.toBigInteger().toString() : d.toPlainString();
    }

    private static void quote(StringBuilder sb, String s) {
        sb.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '"' || c == '\\') {
                sb.append('\\').append(c);
            } else if (c < 0x20) {
                sb.append(String.format("\\u%04x", (int) c));
            } else {
                sb.append(c);
            }
        }
        sb.append('"');
    }

    private static byte[] key() throws Exception {
        byte[] t = testKey;
        if (t != null) {
            return t;
        }
        Mac m = Mac.getInstance("HmacSHA256");
        m.init(new SecretKeySpec(base(Provisioning.getInstance().getConfig().getMultiAttr(Provisioning.A_zimbraAuthTokenKey)), "HmacSHA256"));
        return m.doFinal((LABEL + " key").getBytes(StandardCharsets.UTF_8));
    }

    /** zimbraAuthTokenKey values look like "version:hex"; the one with the lowest version is used. */
    static byte[] base(String[] vals) {
        String best = null;
        long bestVer = Long.MAX_VALUE;
        for (String v : vals == null ? new String[0] : vals) {
            int i = v.indexOf(':');
            long ver;
            try {
                ver = i > 0 ? Long.parseLong(v.substring(0, i)) : 0;
            } catch (NumberFormatException e) {
                ver = 0;
            }
            if (ver < bestVer) {
                bestVer = ver;
                best = i > 0 ? v.substring(i + 1) : v;
            }
        }
        if (best == null || best.length() < 32) {
            throw new IllegalStateException("no server secret");
        }
        return best.getBytes(StandardCharsets.UTF_8);
    }
}
