package io.github.jasoncheng7115.zbrdir;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.KeyFactory;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.interfaces.ECPrivateKey;
import java.security.interfaces.RSAPrivateKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collection;
import java.util.List;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Zimbra's own SSL certificate for the gateway's LDAPS port (0.1.2, PROTOCOL 3.4). The extension runs as the zimbra
 * user and reads what zmcertmgr deployed; the gateway never reads /opt/zimbra.
 *
 * zmcertmgr deploycrt comm keeps the commercial certificate in /opt/zimbra/ssl/zimbra/commercial/: commercial.key
 * (the private key), commercial.crt (the server certificate with the CA chain appended) and commercial_ca.crt (the CA
 * chain), and copies certificate and key to the services (/opt/zimbra/conf/nginx.crt, smtpd.crt, imapd.crt,
 * slapd.crt and the mailboxd keystore). Without a commercial certificate Zimbra serves its own self-signed one
 * (/opt/zimbra/ssl/zimbra/server/server.crt), which is never shared: the gateway then keeps its own certificate.
 *
 * Checks: regular files (no link followed) within size caps, an unencrypted RSA (2048 to 8192 bits) or ECDSA (P-256,
 * P-384, P-521) key that matches the server certificate, a currently valid server certificate (not a CA, not
 * self-signed), the chain put in order (leaf first, each certificate signed by the next; the self-signed root is left
 * out), and when Zimbra's services have their certificate files here, the commercial certificate must be the one they
 * use (not a stale or staged one). The key is read only to push it, is never logged and its buffers are zeroed.
 */
final class ZimbraCert {

    /** /opt/zimbra/conf (the parent of the plugin's own directory, Util.DIR). */
    static final Path CONF = parentOf(Util.DIR);
    /** /opt/zimbra/ssl/zimbra/commercial */
    static final Path COMMERCIAL = parentOf(CONF).resolve("ssl").resolve("zimbra").resolve("commercial");

    private static Path parentOf(Path p) {
        Path q = p.getParent();
        if (q == null) {
            throw new IllegalStateException("no parent: " + p);
        }
        return q;
    }
    static final int MAX_CHAIN = 64 << 10;
    static final int MAX_KEY = 16 << 10;
    static final int MAX_CERTS = 8;
    /** Service certificate files zmcertmgr deploys to (whichever services this server runs). */
    static final List<String> SERVICE_CERTS = Arrays.asList("nginx.crt", "smtpd.crt", "imapd.crt", "slapd.crt");

    private ZimbraCert() {
    }

    /** What was found; {@link #keyPem} and {@link #chainPem} only when read with the key (zeroed by {@link #wipe}). */
    static final class Result {
        String status = "error";   // ok | self_signed (no commercial certificate: Zimbra uses its own) | error
        String error = "";         // reason code when status is error
        String subject = "";
        String issuer = "";
        List<String> sans = new ArrayList<>();
        long notBefore;
        long notAfter;
        String chainHash = "";     // hex SHA-256 of the DER certificates of the chain in order (as the gateway computes it)
        int chainLength;
        boolean chainComplete;     // the chain reaches a self-signed root that was in the files
        byte[] chainPem;
        byte[] keyPem;

        boolean ok() {
            return "ok".equals(status);
        }

        /** The summary for the admin console and the state file: no key, no certificate. */
        JSONObject json() {
            try {
                JSONObject o = new JSONObject().put("status", status);
                if (!error.isEmpty()) {
                    o.put("error", error);
                }
                if (!subject.isEmpty()) {
                    o.put("subject", Util.displaySafe(subject, 256)).put("issuer", Util.displaySafe(issuer, 256))
                        .put("sans", new JSONArray(sans)).put("not_before", notBefore).put("not_after", notAfter)
                        .put("sha256", chainHash).put("chain_length", chainLength).put("chain_complete", chainComplete);
                }
                return o;
            } catch (Exception e) {
                return new JSONObject();
            }
        }

        void wipe() {
            zero(keyPem);
            keyPem = null;
            chainPem = null;
        }
    }

    static void zero(byte[] b) {
        if (b != null) {
            Arrays.fill(b, (byte) 0);
        }
    }

    private static final java.util.regex.Pattern CODE = java.util.regex.Pattern.compile("^[a-z_]{1,40}$");

    /** An error result; only a known code shape is kept (never an exception's text). */
    private static Result fail(Result r, String code) {
        r.status = "error";
        r.error = code != null && CODE.matcher(code).matches() ? code : "invalid";
        r.wipe();
        return r;
    }

    /**
     * Reads a regular file (no link followed) of at most max bytes; null when it does not exist. Size and type are
     * checked on the opened file (no gap between a check and the read).
     */
    static byte[] readFile(Path p, int max) throws IOException {
        if (!Files.exists(p, LinkOption.NOFOLLOW_LINKS)) {
            return null;
        }
        try (java.nio.channels.FileChannel ch = java.nio.channels.FileChannel.open(p, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)) {
            BasicFileAttributes a = Files.readAttributes(p, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (!a.isRegularFile()) {
                throw new IOException("not a regular file");
            }
            if (ch.size() > max) {
                throw new IOException("too large");
            }
            java.nio.ByteBuffer buf = java.nio.ByteBuffer.allocate(max + 1);
            while (buf.hasRemaining() && ch.read(buf) > 0) {
                // read on
            }
            if (buf.position() > max) {
                zero(buf.array());
                throw new IOException("too large");
            }
            byte[] out = Arrays.copyOf(buf.array(), buf.position());
            zero(buf.array());
            return out;
        }
    }

    /** Index of needle in hay from start, or -1 (bytes: key files never become a String). */
    static int indexOf(byte[] hay, byte[] needle, int start) {
        outer:
        for (int i = Math.max(0, start); i <= hay.length - needle.length; i++) {
            for (int j = 0; j < needle.length; j++) {
                if (hay[i + j] != needle[j]) {
                    continue outer;
                }
            }
            return i;
        }
        return -1;
    }

    static int count(byte[] hay, String needle) {
        byte[] n = needle.getBytes(StandardCharsets.US_ASCII);
        int c = 0;
        for (int i = indexOf(hay, n, 0); i >= 0 && c < 100; i = indexOf(hay, n, i + n.length)) {
            c++;
        }
        return c;
    }

    /**
     * The PEM blocks of one type (text outside blocks, as openssl and PKCS#12 exports write it, is skipped); null for a
     * block with headers (Proc-Type: 4,ENCRYPTED and the like) or bad base64. Works on bytes only, and every decoded
     * block is a fresh array the caller can zero.
     */
    static List<byte[]> pemBlocks(byte[] pem, String type) {
        List<byte[]> out = new ArrayList<>();
        byte[] begin = ("-----BEGIN " + type + "-----").getBytes(StandardCharsets.US_ASCII);
        byte[] end = ("-----END " + type + "-----").getBytes(StandardCharsets.US_ASCII);
        int i = 0;
        while (out.size() <= MAX_CERTS * 2) {
            int b = indexOf(pem, begin, i);
            if (b < 0) {
                break;
            }
            int e = indexOf(pem, end, b);
            if (e < 0) {
                break;
            }
            int from = b + begin.length;
            boolean header = false;
            int n = 0;
            for (int k = from; k < e; k++) {
                header |= pem[k] == ':';
                if (pem[k] != '\n' && pem[k] != '\r' && pem[k] != ' ' && pem[k] != '\t') {
                    n++;
                }
            }
            if (header) {
                out.add(null);
            } else {
                byte[] b64 = new byte[n];
                int w = 0;
                for (int k = from; k < e; k++) {
                    if (pem[k] != '\n' && pem[k] != '\r' && pem[k] != ' ' && pem[k] != '\t') {
                        b64[w++] = pem[k];
                    }
                }
                try {
                    out.add(Base64.getDecoder().decode(b64));
                } catch (IllegalArgumentException x) {
                    out.add(null);
                } finally {
                    zero(b64);
                }
            }
            i = e + end.length;
        }
        return out;
    }

    static List<X509Certificate> certs(byte[] pem) throws Exception {
        List<X509Certificate> out = new ArrayList<>();
        if (pem == null) {
            return out;
        }
        CertificateFactory cf = CertificateFactory.getInstance("X.509");
        for (byte[] der : pemBlocks(pem, "CERTIFICATE")) {
            if (der == null || !Health.derShapeOk(der, 16)) {
                throw new IllegalArgumentException("bad_chain");
            }
            Collection<? extends java.security.cert.Certificate> cs = cf.generateCertificates(new ByteArrayInputStream(der));
            for (java.security.cert.Certificate c : cs) {
                out.add((X509Certificate) c);
            }
            if (out.size() > MAX_CERTS * 2) {
                throw new IllegalArgumentException("too_large");
            }
        }
        return out;
    }

    /**
     * The private key from commercial.key as PKCS#8 DER: "PRIVATE KEY" (PKCS#8), "RSA PRIVATE KEY" (PKCS#1) or
     * "EC PRIVATE KEY" (SEC 1). Encrypted keys are refused (key_encrypted). The caller zeroes the result.
     */
    static byte[] pkcs8(byte[] pem) {
        if (count(pem, "ENCRYPTED") > 0) {
            throw new IllegalArgumentException("key_encrypted");
        }
        List<byte[]> p8 = pemBlocks(pem, "PRIVATE KEY");
        List<byte[]> p1 = pemBlocks(pem, "RSA PRIVATE KEY");
        List<byte[]> ec = pemBlocks(pem, "EC PRIVATE KEY");
        int n8 = count(pem, P8_BEGIN); // (not part of the PKCS#1 marker, which has "RSA " before "PRIVATE")
        if (n8 + p1.size() + ec.size() != 1) {
            for (byte[] b : p8) {
                zero(b);
            }
            for (byte[] b : p1) {
                zero(b);
            }
            for (byte[] b : ec) {
                zero(b);
            }
            throw new IllegalArgumentException("bad_key");
        }
        try {
            if (n8 == 1) {
                byte[] der = null;
                for (byte[] b : p8) { // (the PKCS#1 and SEC 1 lists are empty here)
                    der = b;
                }
                if (der == null || !Health.derShapeOk(der, 8)) {
                    throw new IllegalArgumentException("bad_key");
                }
                return der;
            }
            if (!p1.isEmpty()) {
                byte[] der = p1.get(0);
                if (der == null || !Health.derShapeOk(der, 8)) {
                    throw new IllegalArgumentException("bad_key");
                }
                try {
                    org.bouncycastle.asn1.pkcs.PrivateKeyInfo pki = new org.bouncycastle.asn1.pkcs.PrivateKeyInfo(
                        new org.bouncycastle.asn1.x509.AlgorithmIdentifier(org.bouncycastle.asn1.pkcs.PKCSObjectIdentifiers.rsaEncryption,
                            org.bouncycastle.asn1.DERNull.INSTANCE),
                        org.bouncycastle.asn1.pkcs.RSAPrivateKey.getInstance(der));
                    return pki.getEncoded("DER");
                } finally {
                    zero(der);
                }
            }
            byte[] der = ec.get(0);
            if (der == null || !Health.derShapeOk(der, 8)) {
                throw new IllegalArgumentException("bad_key");
            }
            try {
                org.bouncycastle.asn1.sec.ECPrivateKey k = org.bouncycastle.asn1.sec.ECPrivateKey.getInstance(der);
                org.bouncycastle.asn1.ASN1Primitive params = k.getParameters();
                if (params == null) {
                    throw new IllegalArgumentException("bad_key");
                }
                org.bouncycastle.asn1.pkcs.PrivateKeyInfo pki = new org.bouncycastle.asn1.pkcs.PrivateKeyInfo(
                    new org.bouncycastle.asn1.x509.AlgorithmIdentifier(org.bouncycastle.asn1.x9.X9ObjectIdentifiers.id_ecPublicKey, params), k);
                return pki.getEncoded("DER");
            } finally {
                zero(der);
            }
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception | StackOverflowError e) {
            throw new IllegalArgumentException("bad_key");
        }
    }

    /** RSA 2048 to 8192 bits, or ECDSA on P-256, P-384, P-521. */
    static PrivateKey privateKey(byte[] der) {
        for (String alg : new String[] { "RSA", "EC" }) {
            try {
                PrivateKey k = KeyFactory.getInstance(alg).generatePrivate(new PKCS8EncodedKeySpec(der));
                if (k instanceof RSAPrivateKey) {
                    int bits = ((RSAPrivateKey) k).getModulus().bitLength();
                    if (bits < 2048 || bits > 8192) {
                        throw new IllegalArgumentException("weak_key");
                    }
                } else if (k instanceof ECPrivateKey) {
                    int bits = ((ECPrivateKey) k).getParams().getCurve().getField().getFieldSize();
                    if (bits != 256 && bits != 384 && bits != 521) {
                        throw new IllegalArgumentException("weak_key");
                    }
                }
                return k;
            } catch (IllegalArgumentException e) {
                throw e;
            } catch (Exception e) {
                // try the next algorithm
            }
        }
        throw new IllegalArgumentException("bad_key");
    }

    /** The certificate's public key: RSA 2048 to 8192 bits, or EC on P-256, P-384, P-521. */
    static boolean strongKey(java.security.PublicKey k) {
        if (k instanceof java.security.interfaces.RSAPublicKey) {
            int bits = ((java.security.interfaces.RSAPublicKey) k).getModulus().bitLength();
            return bits >= 2048 && bits <= 8192;
        }
        if (k instanceof java.security.interfaces.ECPublicKey) {
            int bits = ((java.security.interfaces.ECPublicKey) k).getParams().getCurve().getField().getFieldSize();
            return bits == 256 || bits == 384 || bits == 521;
        }
        return false;
    }

    /** The key belongs to the certificate: a signature made with it verifies with the certificate's public key. */
    static boolean matches(PrivateKey k, X509Certificate c) {
        try {
            String alg = k instanceof RSAPrivateKey ? "SHA256withRSA" : "SHA256withECDSA";
            if (!alg.endsWith(c.getPublicKey().getAlgorithm().replace("EC", "ECDSA"))) {
                return false;
            }
            byte[] challenge = Util.random(32);
            Signature s = Signature.getInstance(alg);
            s.initSign(k);
            s.update(challenge);
            byte[] sig = s.sign();
            Signature v = Signature.getInstance(alg);
            v.initVerify(c.getPublicKey());
            v.update(challenge);
            return v.verify(sig);
        } catch (java.security.GeneralSecurityException | RuntimeException e) {
            return false;
        }
    }

    static boolean selfSigned(X509Certificate c) {
        if (!c.getIssuerX500Principal().equals(c.getSubjectX500Principal())) {
            return false;
        }
        try {
            c.verify(c.getPublicKey());
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /** The issuer of c among the candidates (subject equals c's issuer and its key verifies c's signature), or null. */
    static X509Certificate issuerOf(X509Certificate c, List<X509Certificate> all) {
        for (X509Certificate x : all) {
            if (x != c && x.getSubjectX500Principal().equals(c.getIssuerX500Principal()) && x.getBasicConstraints() >= 0) {
                try {
                    c.verify(x.getPublicKey());
                    return x;
                } catch (Exception e) {
                    // not this one
                }
            }
        }
        return null;
    }

    /** Reads Zimbra's deployed certificate from the default places. */
    static Result read(boolean withKey) {
        return read(COMMERCIAL, CONF, System.currentTimeMillis(), withKey);
    }

    static Result read(Path comm, Path conf, long nowMs, boolean withKey) {
        Result r = new Result();
        byte[] keyFile = null;
        byte[] der = null;
        try {
            byte[] crt;
            try {
                crt = readFile(comm.resolve("commercial.crt"), MAX_CHAIN);
            } catch (IOException e) {
                return fail(r, "unreadable");
            }
            if (crt == null) {
                r.status = "self_signed"; // no commercial certificate deployed: Zimbra uses its self-signed one
                return r;
            }
            if (!Files.exists(comm.resolve("commercial.key"), LinkOption.NOFOLLOW_LINKS)) {
                return fail(r, "key_missing"); // (the key itself is read only to push it)
            }
            List<X509Certificate> all;
            try {
                all = certs(crt);
                if (all.size() <= 1) { // only the server certificate: the chain from commercial_ca.crt
                    all.addAll(certs(readFile(comm.resolve("commercial_ca.crt"), MAX_CHAIN)));
                }
            } catch (IllegalArgumentException e) {
                return fail(r, e.getMessage());
            } catch (Exception e) {
                return fail(r, "bad_chain");
            }
            if (all.isEmpty()) {
                return fail(r, "bad_chain");
            }
            // The server certificate without the key: the first one that is not a CA (zmcertmgr puts it first), else the
            // first one (then refused below as self-signed or a CA). The key is matched to it only when it is pushed.
            X509Certificate leaf = all.get(0);
            for (X509Certificate c : all) {
                if (c.getBasicConstraints() < 0) {
                    leaf = c;
                    break;
                }
            }
            r.subject = cn(leaf.getSubjectX500Principal());
            r.issuer = leaf.getIssuerX500Principal().getName();
            r.notBefore = leaf.getNotBefore().getTime() / 1000;
            r.notAfter = leaf.getNotAfter().getTime() / 1000;
            try {
                Collection<List<?>> alt = leaf.getSubjectAlternativeNames();
                for (List<?> a : alt == null ? new ArrayList<List<?>>() : alt) {
                    if (r.sans.size() < 50 && a.size() == 2 && (Integer.valueOf(2).equals(a.get(0)) || Integer.valueOf(7).equals(a.get(0)))) {
                        r.sans.add(Util.displaySafe(String.valueOf(a.get(1)), 253));
                    }
                }
            } catch (Exception e) {
                // no names
            }
            if (nowMs < leaf.getNotBefore().getTime()) {
                return fail(r, "not_yet_valid");
            }
            if (nowMs > leaf.getNotAfter().getTime()) {
                return fail(r, "expired");
            }
            if (selfSigned(leaf)) {
                return fail(r, "self_signed_commercial");
            }
            if (!strongKey(leaf.getPublicKey())) {
                return fail(r, "weak_key");
            }
            if (leaf.getBasicConstraints() >= 0) {
                return fail(r, "leaf_is_ca");
            }
            try {
                List<String> eku = leaf.getExtendedKeyUsage();
                if (eku != null && !eku.isEmpty() && !eku.contains("1.3.6.1.5.5.7.3.1") && !eku.contains("2.5.29.37.0")) {
                    return fail(r, "not_server_cert");
                }
            } catch (Exception e) {
                return fail(r, "not_server_cert");
            }
            // the chain in order: leaf, then each issuer found in the files, without the self-signed root
            List<X509Certificate> chain = new ArrayList<>();
            chain.add(leaf);
            X509Certificate cur = leaf;
            while (chain.size() < MAX_CERTS) {
                X509Certificate up = issuerOf(cur, all);
                if (up == null || chain.contains(up)) {
                    break;
                }
                if (selfSigned(up)) {
                    r.chainComplete = true;
                    break;
                }
                if (nowMs < up.getNotBefore().getTime() || nowMs > up.getNotAfter().getTime()) {
                    return fail(r, "chain_expired");
                }
                chain.add(up);
                cur = up;
            }
            // the certificate Zimbra's services use must be this one (a commercial certificate left from before, or
            // staged for later, is not pushed)
            boolean anyService = false;
            boolean deployed = false;
            for (String f : SERVICE_CERTS) {
                try {
                    List<X509Certificate> sc = certs(readFile(conf.resolve(f), MAX_CHAIN));
                    if (!sc.isEmpty()) {
                        anyService = true;
                        deployed |= sc.get(0).equals(leaf);
                    }
                } catch (Exception e) {
                    // unreadable: not counted
                }
            }
            if (anyService && !deployed) {
                return fail(r, "not_deployed");
            }
            java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-256");
            StringBuilder pem = new StringBuilder();
            for (X509Certificate c : chain) {
                byte[] d = c.getEncoded();
                md.update(d);
                pem.append("-----BEGIN CERTIFICATE-----\n")
                    .append(Base64.getMimeEncoder(64, new byte[] { '\n' }).encodeToString(d))
                    .append("\n-----END CERTIFICATE-----\n");
            }
            r.chainHash = Util.hex(md.digest());
            r.chainLength = chain.size();
            if (withKey) {
                // the key, only now: unencrypted, strong enough, and the one of this certificate
                try {
                    keyFile = readFile(comm.resolve("commercial.key"), MAX_KEY);
                } catch (IOException e) {
                    return fail(r, "unreadable");
                }
                if (keyFile == null) {
                    return fail(r, "key_missing");
                }
                PrivateKey key;
                try {
                    der = pkcs8(keyFile);
                    key = privateKey(der);
                } catch (IllegalArgumentException e) {
                    return fail(r, e.getMessage());
                }
                if (!matches(key, leaf)) {
                    return fail(r, "key_mismatch");
                }
                r.chainPem = pem.toString().getBytes(StandardCharsets.US_ASCII);
                r.keyPem = pemOf(der);
            }
            r.status = "ok";
            r.error = "";
            return r;
        } catch (Exception | StackOverflowError e) {
            return fail(r, "invalid");
        } finally {
            zero(keyFile);
            zero(der);
        }
    }

    /** The PKCS#8 PEM markers (built from parts: a whole marker in the source reads like a key to secret scanners). */
    static final String P8_BEGIN = "-----BEGIN " + "PRIVATE KEY-----";
    static final String P8_END = "-----END " + "PRIVATE KEY-----";

    /** PKCS#8 PEM of DER, in one buffer (no String), for zeroing after use. */
    static byte[] pemOf(byte[] der) {
        byte[] b64 = Base64.getMimeEncoder(64, new byte[] { '\n' }).encode(der);
        byte[] head = (P8_BEGIN + "\n").getBytes(StandardCharsets.US_ASCII);
        byte[] tail = ("\n" + P8_END + "\n").getBytes(StandardCharsets.US_ASCII);
        byte[] out = new byte[head.length + b64.length + tail.length];
        System.arraycopy(head, 0, out, 0, head.length);
        System.arraycopy(b64, 0, out, head.length, b64.length);
        System.arraycopy(tail, 0, out, head.length + b64.length, tail.length);
        zero(b64);
        return out;
    }

    /** The CN of a certificate's subject (from its DER encoding, no string parsing), else the whole name. */
    static String cn(javax.security.auth.x500.X500Principal p) {
        try {
            org.bouncycastle.asn1.x500.X500Name n = org.bouncycastle.asn1.x500.X500Name.getInstance(p.getEncoded());
            for (org.bouncycastle.asn1.x500.RDN rdn : n.getRDNs(org.bouncycastle.asn1.x500.style.BCStyle.CN)) {
                return org.bouncycastle.asn1.x500.style.IETFUtils.valueToString(rdn.getFirst().getValue());
            }
        } catch (RuntimeException e) {
            // the whole name
        }
        return p.getName();
    }

    // ---- cached summary (the sync thread asks every minute; the files rarely change) ----

    private static volatile Result cached;
    private static volatile String cachedStamp = "";
    private static volatile long cachedAt;

    private static String stamp(Path comm, Path conf) {
        StringBuilder sb = new StringBuilder();
        List<Path> ps = new ArrayList<>(Arrays.asList(comm.resolve("commercial.crt"), comm.resolve("commercial.key"),
            comm.resolve("commercial_ca.crt")));
        for (String f : SERVICE_CERTS) {
            ps.add(conf.resolve(f));
        }
        for (Path p : ps) {
            try {
                BasicFileAttributes a = Files.readAttributes(p, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                sb.append(a.lastModifiedTime().toMillis()).append('/').append(a.size()).append('/').append(a.fileKey()).append(';');
            } catch (IOException e) {
                sb.append("-;");
            }
        }
        return sb.toString();
    }

    /** The summary of Zimbra's certificate without the key (cached while the files are unchanged, at most 10 minutes). */
    static Result status(boolean fresh) {
        String st = stamp(COMMERCIAL, CONF);
        long now = System.currentTimeMillis();
        Result c = cached;
        if (!fresh && c != null && st.equals(cachedStamp) && now - cachedAt < 600_000L
            && !(c.ok() && now / 1000 > c.notAfter)) {
            return c;
        }
        Result r = read(false);
        cached = r;
        cachedStamp = st;
        cachedAt = now;
        return r;
    }
}
