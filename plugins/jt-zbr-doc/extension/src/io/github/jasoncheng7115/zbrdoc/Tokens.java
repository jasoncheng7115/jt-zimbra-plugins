package io.github.jasoncheng7115.zbrdoc;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.regex.Pattern;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import org.json.JSONObject;

/**
 * WOPI access tokens: {@code v1.<base64url(JSON)>.<base64url(HMAC-SHA256)>}.
 * JSON fields: u (opener zimbraId), f (fileId), p (view|edit|convert), e (expiry, ms), j (token id), s (doc server id),
 * x (convert tokens only: the target format, docx|xlsx|pptx; see {@link Convert}).
 * The key is {@link Keys#tokenKey(int)}: derived from zimbraAuthTokenKey and the settings generation, so a
 * "regenerate" in the settings invalidates every token at once on every mailbox server.
 * Tokens are never logged.
 */
final class Tokens {

    static final Pattern FILE_ID = Pattern.compile("^[A-Za-z0-9.-]{1,200}$");
    static final Pattern ACCOUNT_ID = Pattern.compile("^[0-9a-fA-F-]{36}$");
    private static final Pattern SERVER_ID = Pattern.compile("^[a-z0-9][a-z0-9-]{0,19}$");
    /** Target formats of a convert token (an editable Office Open XML copy). */
    static final Pattern CONVERT_TARGET = Pattern.compile("^(docx|xlsx|pptx)$");
    private static final Pattern B64URL = Pattern.compile("^[A-Za-z0-9_-]+$");
    private static final int MAX_LEN = 2048;
    /** Longest lifetime a token may claim (the settings allow at most 24 hours). */
    static final long MAX_TTL_MS = 24L * 3600_000L + 60_000L;
    private static final SecureRandom RNG = new SecureRandom();

    private Tokens() {
    }

    static final class Claims {
        final String user, file, perm, jti, server;
        /** convert tokens: the target format; "" otherwise */
        final String target;
        final long exp;

        Claims(String user, String file, String perm, long exp, String jti, String server) {
            this(user, file, perm, exp, jti, server, "");
        }

        Claims(String user, String file, String perm, long exp, String jti, String server, String target) {
            this.user = user;
            this.file = file;
            this.perm = perm;
            this.exp = exp;
            this.jti = jti;
            this.server = server;
            this.target = target == null ? "" : target;
        }

        boolean edit() {
            return "edit".equals(perm);
        }

        /**
         * A convert token (PLAN 14): may read the file (CheckFileInfo, GetFile) and send ONE PutRelativeFile with its
         * target format; never saves, locks or binds the file.
         */
        boolean convert() {
            return "convert".equals(perm);
        }
    }

    static String newId() {
        byte[] b = new byte[16];
        RNG.nextBytes(b);
        return b64(b);
    }

    static String mint(byte[] key, Claims c) throws Exception {
        JSONObject o = new JSONObject().put("u", c.user).put("f", c.file).put("p", c.perm).put("e", c.exp)
            .put("j", c.jti).put("s", c.server);
        if (c.convert()) {
            o.put("x", c.target);
        }
        String body = b64(o.toString().getBytes(StandardCharsets.UTF_8));
        String signed = "v1." + body;
        return signed + "." + b64(hmac(key, signed));
    }

    /** The claims of a valid, unexpired token, or null (bad format, bad signature, expired, implausible). */
    static Claims verify(byte[] key, String token, long now) {
        try {
            if (key == null || token == null || token.length() > MAX_LEN || !token.startsWith("v1.")) {
                return null;
            }
            int last = token.lastIndexOf('.');
            if (last <= 3) {
                return null;
            }
            String signed = token.substring(0, last);
            String body = signed.substring(3);
            String mac = token.substring(last + 1);
            if (!B64URL.matcher(body).matches() || !B64URL.matcher(mac).matches()) {
                return null;
            }
            if (!MessageDigest.isEqual(Base64.getUrlDecoder().decode(mac), hmac(key, signed))) {
                return null;
            }
            JSONObject o = new JSONObject(new String(Base64.getUrlDecoder().decode(body), StandardCharsets.UTF_8));
            String u = o.optString("u", ""), f = o.optString("f", ""), p = o.optString("p", "");
            String j = o.optString("j", ""), s = o.optString("s", ""), x = o.optString("x", "");
            Object e = o.opt("e");
            if (!(e instanceof Number)) {
                return null;
            }
            long exp = ((Number) e).longValue();
            if (!ACCOUNT_ID.matcher(u).matches() || !FILE_ID.matcher(f).matches() || !SERVER_ID.matcher(s).matches()
                || !(p.equals("view") || p.equals("edit") || p.equals("convert")) || j.isEmpty() || j.length() > 64) {
                return null;
            }
            if (p.equals("convert") ? !CONVERT_TARGET.matcher(x).matches() : o.has("x")) {
                return null;   // the target belongs to convert tokens only, and must be one of the three
            }
            if (exp <= now || exp - now > MAX_TTL_MS) {
                return null;
            }
            return new Claims(u, f, p, exp, j, s, x);
        } catch (Exception ex) {
            return null;
        }
    }

    static byte[] hmac(byte[] key, String data) throws Exception {
        Mac m = Mac.getInstance("HmacSHA256");
        m.init(new SecretKeySpec(key, "HmacSHA256"));
        return m.doFinal(data.getBytes(StandardCharsets.UTF_8));
    }

    static String b64(byte[] b) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(b);
    }
}
