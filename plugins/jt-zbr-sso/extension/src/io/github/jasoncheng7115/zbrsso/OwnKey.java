package io.github.jasoncheng7115.zbrsso;

import java.io.ByteArrayOutputStream;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.spec.PKCS8EncodedKeySpec;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Base64;

import org.json.JSONException;
import org.json.JSONObject;

/**
 * Our key for SAML requests, with the certificate that providers want to see around it. The JDK has no public way to make a
 * certificate, so its few fields are written here (RFC 5280, DER). Providers use the key in it and nothing else.
 */
final class OwnKey {

    private static final String ALGORITHM = "SHA256withRSA";
    private static final int YEARS = 20;
    private static final int SEQUENCE = 0x30;
    private static final int SET = 0x31;
    private static final byte[] SHA256_RSA = {0x06, 0x09, 0x2a, (byte) 0x86, 0x48, (byte) 0x86, (byte) 0xf7, 0x0d, 0x01, 0x01, 0x0b, 0x05, 0x00};
    private static final byte[] COMMON_NAME = {0x06, 0x03, 0x55, 0x04, 0x03};

    private OwnKey() {
    }

    /** @return saml_key (PKCS #8) and saml_own_cert, both Base64 */
    static JSONObject make() throws GeneralSecurityException, JSONException {
        KeyPairGenerator g = KeyPairGenerator.getInstance("RSA");
        g.initialize(2048, Rand.RNG);
        KeyPair k = g.generateKeyPair();
        byte[] name = der(SEQUENCE, der(SET, der(SEQUENCE, COMMON_NAME, der(0x0c, JtZbrSsoExtension.PRODUCT.getBytes(StandardCharsets.UTF_8)))));
        ZonedDateTime now = ZonedDateTime.now(ZoneOffset.UTC);
        byte[] algorithm = der(SEQUENCE, SHA256_RSA);
        byte[] body = der(SEQUENCE, der(0xa0, der(0x02, new byte[] {2})), der(0x02, new BigInteger(120, Rand.RNG).setBit(120).toByteArray()),
                algorithm, name, der(SEQUENCE, time(now.minusDays(1)), time(now.plusYears(YEARS))), name, k.getPublic().getEncoded());
        byte[] signature = sign(k.getPrivate(), body);
        byte[] bits = new byte[signature.length + 1];   // the first byte: no unused bits
        System.arraycopy(signature, 0, bits, 1, signature.length);
        Base64.Encoder b64 = Base64.getEncoder();
        return new JSONObject().put("saml_key", b64.encodeToString(k.getPrivate().getEncoded()))
                .put("saml_own_cert", b64.encodeToString(der(SEQUENCE, body, algorithm, der(0x03, bits))));
    }

    static byte[] sign(String key, byte[] data) throws GeneralSecurityException {
        return sign(KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(Base64.getDecoder().decode(key))), data);
    }

    private static byte[] sign(PrivateKey key, byte[] data) throws GeneralSecurityException {
        Signature s = Signature.getInstance(ALGORITHM);
        s.initSign(key);
        s.update(data);
        return s.sign();
    }

    /** UTCTime, good until 2049. */
    private static byte[] time(ZonedDateTime t) {
        return der(0x17, t.format(DateTimeFormatter.ofPattern("yyMMddHHmmss'Z'")).getBytes(StandardCharsets.US_ASCII));
    }

    private static byte[] der(int tag, byte[]... parts) {
        ByteArrayOutputStream in = new ByteArrayOutputStream();
        for (byte[] p : parts) {
            in.write(p, 0, p.length);
        }
        int n = in.size();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(tag);
        if (n < 0x80) {
            out.write(n);
        } else if (n < 0x100) {
            out.write(0x81);
            out.write(n);
        } else {
            out.write(0x82);
            out.write(n >> 8);
            out.write(n);
        }
        out.write(in.toByteArray(), 0, n);
        return out.toByteArray();
    }
}
