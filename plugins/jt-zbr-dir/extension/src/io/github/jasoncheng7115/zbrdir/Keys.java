package io.github.jasoncheng7115.zbrdir;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyFactory;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.Signature;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.Arrays;
import java.util.Base64;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * The extension's keys, all in /opt/zimbra/conf/jt-zbr-dir/keys (0700, files 0600), created by the installer:
 *
 *   sign.key     Ed25519 private key (PKCS#8 PEM) that signs every request to the gateway (PROTOCOL 2)
 *   sign.pub     its public key (X.509 PEM)
 *   client.key   ECDSA P-256 private key (PKCS#8 PEM) of the push client certificate
 *   client.crt   the push client certificate (self-signed; the gateway pins its SHA-256)
 *   id.key       32 random bytes: HMAC key that turns internal ids into published ids (SPEC 3.2)
 */
final class Keys {

    static final Path SIGN = Util.KEYS.resolve("sign.key");
    static final Path CLIENT_KEY = Util.KEYS.resolve("client.key");
    static final Path CLIENT_CRT = Util.KEYS.resolve("client.crt");
    static final Path ID_KEY = Util.KEYS.resolve("id.key");

    private static volatile Keys cached;

    final PrivateKey sign;
    final byte[] signPub;      // raw 32-byte Ed25519 public key
    final String keyId;        // first 16 hex digits of SHA-256(raw public key)
    final PrivateKey clientKey;
    final X509Certificate clientCert;
    final String clientPin;    // hex SHA-256 of the client certificate DER
    private final byte[] idKey;

    private Keys(PrivateKey sign, byte[] signPub, PrivateKey clientKey, X509Certificate clientCert, byte[] idKey) throws Exception {
        this.sign = sign;
        this.signPub = signPub;
        this.keyId = Util.hex(Util.sha256(signPub)).substring(0, 16);
        this.clientKey = clientKey;
        this.clientCert = clientCert;
        this.clientPin = Util.hex(Util.sha256(clientCert.getEncoded()));
        this.idKey = idKey;
    }

    static Keys get() throws Exception {
        Keys k = cached;
        if (k == null) {
            synchronized (Keys.class) {
                if (cached == null) {
                    cached = load();
                }
                k = cached;
            }
        }
        return k;
    }

    static void reset() {
        cached = null;
    }

    private static byte[] pem(Path p, String type) throws Exception {
        String s = new String(Files.readAllBytes(p), StandardCharsets.US_ASCII);
        String begin = "-----BEGIN " + type + "-----";
        String end = "-----END " + type + "-----";
        int a = s.indexOf(begin);
        int b = s.indexOf(end);
        if (a < 0 || b < a) {
            throw new IllegalStateException("bad PEM in " + p.getFileName());
        }
        return Base64.getMimeDecoder().decode(s.substring(a + begin.length(), b));
    }

    private static Keys load() throws Exception {
        PrivateKey sign = KeyFactory.getInstance("Ed25519").generatePrivate(new PKCS8EncodedKeySpec(pem(SIGN, "PRIVATE KEY")));
        // The installer writes the public key next to the private key (sign.pub).
        byte[] pubDer = pem(Util.KEYS.resolve("sign.pub"), "PUBLIC KEY");
        PublicKey pub = KeyFactory.getInstance("Ed25519").generatePublic(new java.security.spec.X509EncodedKeySpec(pubDer));
        byte[] enc = pub.getEncoded();
        byte[] raw = Arrays.copyOfRange(enc, enc.length - 32, enc.length);
        // Make sure the pair matches before trusting it.
        Signature s = Signature.getInstance("Ed25519");
        s.initSign(sign);
        s.update(new byte[] { 1, 2, 3 });
        byte[] sig = s.sign();
        Signature v = Signature.getInstance("Ed25519");
        v.initVerify(pub);
        v.update(new byte[] { 1, 2, 3 });
        if (!v.verify(sig)) {
            throw new IllegalStateException("sign.key and sign.pub do not match");
        }
        PrivateKey ck = KeyFactory.getInstance("EC").generatePrivate(new PKCS8EncodedKeySpec(pem(CLIENT_KEY, "PRIVATE KEY")));
        X509Certificate cert = (X509Certificate) CertificateFactory.getInstance("X.509")
            .generateCertificate(new ByteArrayInputStream(Files.readAllBytes(CLIENT_CRT)));
        byte[] id = Files.readAllBytes(ID_KEY);
        if (id.length < 32) {
            throw new IllegalStateException("id.key too short");
        }
        return new Keys(sign, raw, ck, cert, id);
    }

    byte[] signBytes(byte[] msg) throws Exception {
        Signature s = Signature.getInstance("Ed25519");
        s.initSign(sign);
        s.update(msg);
        return s.sign();
    }

    String signPubB64() {
        return Base64.getEncoder().encodeToString(signPub);
    }

    /** Published id of an internal id: 32 hex digits of HMAC-SHA256(id.key, kind + ":" + id). */
    String publicId(String kind, String internal) {
        try {
            Mac m = Mac.getInstance("HmacSHA256");
            m.init(new SecretKeySpec(idKey, "HmacSHA256"));
            return Util.hex(m.doFinal((kind + ":" + internal).getBytes(StandardCharsets.UTF_8))).substring(0, 32);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    KeyStore keyStore(char[] pw) throws Exception {
        KeyStore ks = KeyStore.getInstance("PKCS12");
        ks.load(null, null);
        ks.setKeyEntry("client", clientKey, pw, new java.security.cert.Certificate[] { clientCert });
        return ks;
    }
}
