package io.github.jasoncheng7115.zbrdoc;

import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.RSAPublicKeySpec;
import java.util.Base64;
import java.util.Locale;

/**
 * WOPI proof keys (Microsoft algorithm, also used by OxOOL / Collabora): the doc server signs
 * len(token) + token + len(URL) + upper-case URL + 8 + timestamp (.NET ticks, big endian) with SHA256withRSA
 * and sends X-WOPI-Proof (current key) and X-WOPI-ProofOld (previous key). The public keys come from discovery.
 *
 * A request is accepted when (proof, current key), (proofOld, current key) or (proof, old key) verifies, and the
 * timestamp is within 20 minutes.
 */
final class Proof {

    static final long TICKS_AT_EPOCH = 621355968000000000L;
    static final long MAX_AGE_MS = 20 * 60_000L;

    private Proof() {
    }

    static byte[] input(String token, String url, long ticks) {
        byte[] t = token.getBytes(StandardCharsets.UTF_8);
        byte[] u = url.toUpperCase(Locale.ROOT).getBytes(StandardCharsets.UTF_8);
        ByteBuffer bb = ByteBuffer.allocate(4 + t.length + 4 + u.length + 4 + 8);
        bb.putInt(t.length).put(t).putInt(u.length).put(u).putInt(8).putLong(ticks);
        return bb.array();
    }

    static long ticksToMillis(long ticks) {
        return (ticks - TICKS_AT_EPOCH) / 10_000L;
    }

    static long millisToTicks(long ms) {
        return ms * 10_000L + TICKS_AT_EPOCH;
    }

    /** Timestamp within 20 minutes of now (either direction: clocks may differ a little). */
    static boolean fresh(long ticks, long nowMs) {
        if (ticks < TICKS_AT_EPOCH) {
            return false;
        }
        return Math.abs(nowMs - ticksToMillis(ticks)) <= MAX_AGE_MS;
    }

    /** RSA public key from discovery's base64 modulus and exponent, or null. */
    static PublicKey key(String modulusB64, String exponentB64) {
        try {
            if (modulusB64 == null || exponentB64 == null || modulusB64.isEmpty() || exponentB64.isEmpty()) {
                return null;
            }
            BigInteger mod = new BigInteger(1, Base64.getMimeDecoder().decode(modulusB64));
            BigInteger exp = new BigInteger(1, Base64.getMimeDecoder().decode(exponentB64));
            if (mod.bitLength() < 2048) {
                return null;   // weak key: refuse
            }
            return KeyFactory.getInstance("RSA").generatePublic(new RSAPublicKeySpec(mod, exp));
        } catch (Exception e) {
            return null;
        }
    }

    static boolean verify(PublicKey k, String sigB64, byte[] input) {
        if (k == null || sigB64 == null || sigB64.isEmpty() || sigB64.length() > 4096) {
            return false;
        }
        try {
            Signature s = Signature.getInstance("SHA256withRSA");
            s.initVerify(k);
            s.update(input);
            return s.verify(Base64.getMimeDecoder().decode(sigB64.trim()));
        } catch (Exception e) {
            return false;
        }
    }

    /** The three combinations allowed by the WOPI specification. */
    static boolean check(PublicKey current, PublicKey old, String proof, String proofOld, byte[] input) {
        if (current == null) {
            return false;
        }
        if (verify(current, proof, input)) {
            return true;
        }
        if (proofOld != null && verify(current, proofOld, input)) {
            return true;
        }
        return old != null && verify(old, proof, input);
    }
}
