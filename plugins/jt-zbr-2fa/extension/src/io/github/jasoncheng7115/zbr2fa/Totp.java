package io.github.jasoncheng7115.zbr2fa;

import java.nio.ByteBuffer;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** RFC 6238 with the values every authenticator app supports: SHA-1, 6 digits, 30 seconds. */
final class Totp {

    static final long STEP_MS = 30_000L;
    static final int DIGITS = 6;
    /** One step before and after now: clocks of phone and server may differ by up to 30 seconds. */
    static final int SKEW = 1;

    private static final String B32 = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567";
    private static final SecureRandom RNG = new SecureRandom();

    private Totp() {
    }

    /** 160 bits, as RFC 4226 recommends: 32 base32 characters. */
    static String newSecret() {
        byte[] b = new byte[20];
        RNG.nextBytes(b);
        return base32(b);
    }

    static String base32(byte[] in) {
        StringBuilder sb = new StringBuilder(in.length * 8 / 5 + 1);
        int buf = 0;
        int bits = 0;
        for (byte x : in) {
            buf = (buf << 8) | (x & 0xff);
            bits += 8;
            while (bits >= 5) {
                sb.append(B32.charAt((buf >> (bits - 5)) & 31));
                bits -= 5;
            }
            buf &= (1 << bits) - 1;
        }
        if (bits > 0) {
            sb.append(B32.charAt((buf << (5 - bits)) & 31));
        }
        return sb.toString();
    }

    static byte[] unbase32(String s) {
        ByteBuffer out = ByteBuffer.allocate(s.length() * 5 / 8);
        int buf = 0;
        int bits = 0;
        for (int i = 0; i < s.length(); i++) {
            int v = B32.indexOf(s.charAt(i));
            if (v < 0) {
                throw new IllegalArgumentException("not base32");
            }
            buf = (buf << 5) | v;
            bits += 5;
            if (bits >= 8) {
                out.put((byte) (buf >> (bits - 8)));
                bits -= 8;
                buf &= (1 << bits) - 1;
            }
        }
        return java.util.Arrays.copyOf(out.array(), out.position());
    }

    static String codeAt(byte[] key, long step) throws GeneralSecurityException {
        Mac mac = Mac.getInstance("HmacSHA1");
        mac.init(new SecretKeySpec(key, "HmacSHA1"));
        byte[] h = mac.doFinal(ByteBuffer.allocate(8).putLong(step).array());
        int o = h[h.length - 1] & 0x0f;
        int n = ByteBuffer.wrap(h, o, 4).getInt() & 0x7fffffff;
        StringBuilder sb = new StringBuilder(Integer.toString(n % 1_000_000));
        while (sb.length() < DIGITS) {
            sb.insert(0, '0');
        }
        return sb.toString();
    }

    /** @return the time step the code belongs to, or -1. Always checks every step (same time for right and wrong). */
    static long match(String secret, String code, long nowMs) throws GeneralSecurityException {
        byte[] key = unbase32(secret);
        byte[] given = code.getBytes(StandardCharsets.UTF_8);
        long now = nowMs / STEP_MS;
        long found = -1;
        for (long s = now - SKEW; s <= now + SKEW; s++) {
            if (MessageDigest.isEqual(codeAt(key, s).getBytes(StandardCharsets.UTF_8), given)) {
                found = s;
            }
        }
        return found;
    }
}
