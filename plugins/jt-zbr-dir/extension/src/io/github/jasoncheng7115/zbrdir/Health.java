package io.github.jasoncheng7115.zbrdir;

import java.util.Iterator;

import org.json.JSONArray;
import org.json.JSONObject;

/** Reduces the gateway's health report to known fields with checked values (the gateway may be hostile). */
final class Health {

    private Health() {
    }

    /**
     * True when the certificate request from the gateway asks only for an ordinary LDAPS server certificate for the
     * configured host: subject only CN=host, extensions only subjectAltName (dNSName host), keyUsage (digitalSignature
     * or keyEncipherment), extendedKeyUsage serverAuth, basicConstraints CA:false; no other attribute; and its own
     * signature verifies. A compromised gateway must not get the administrator to have anything else signed (another
     * name, a CA, a client or code-signing certificate, a template request).
     */
    /**
     * The DER structure, walked without recursion: definite lengths only, inside their parents, and at most maxDepth
     * levels of constructed values (a real request is about 6 deep). The ASN.1 parser recurses per level.
     */
    static boolean derShapeOk(byte[] d, int maxDepth) {
        int[] ends = new int[maxDepth + 1];
        int depth = 0;
        ends[0] = d.length;
        int i = 0;
        while (i < d.length) {
            while (depth > 0 && i == ends[depth]) {
                depth--;
            }
            if (i >= ends[depth]) {
                return false;
            }
            int tag = d[i++] & 0xff;
            if ((tag & 0x1f) == 0x1f) {
                return false; // high tag numbers never appear in a certificate request (and parsers read them differently)
            }
            if (i >= d.length) {
                return false;
            }
            int len = d[i++] & 0xff;
            if (len == 0x80) {
                return false; // indefinite length
            }
            if (len > 0x80) {
                int nb = len & 0x7f;
                if (nb > 3 || i + nb > d.length) {
                    return false;
                }
                len = 0;
                for (int k = 0; k < nb; k++) {
                    len = (len << 8) | (d[i++] & 0xff);
                }
            }
            if (len < 0 || i + len > ends[depth]) {
                return false;
            }
            if ((tag & 0x20) != 0) {
                if (++depth > maxDepth) {
                    return false;
                }
                ends[depth] = i + len;
            } else {
                i += len;
            }
        }
        return depth == 0 || i == ends[depth];
    }

    static boolean csrNamesOk(String pem, String host) {
        if (host == null || host.isEmpty()) {
            return false;
        }
        try {
            String b64 = pem.replace("-----BEGIN CERTIFICATE REQUEST-----", "").replace("-----END CERTIFICATE REQUEST-----", "");
            byte[] der = java.util.Base64.getMimeDecoder().decode(b64.trim());
            if (!derShapeOk(der, 8)) {
                return false; // nested too deeply, indefinite lengths or broken lengths: never handed to the parser
            }
            org.bouncycastle.asn1.pkcs.CertificationRequest cr = org.bouncycastle.asn1.pkcs.CertificationRequest
                .getInstance(der);
            org.bouncycastle.asn1.pkcs.CertificationRequestInfo info = cr.getCertificationRequestInfo();
            if (!verifySelf(cr)) {
                return false;
            }
            int named = 0;
            for (org.bouncycastle.asn1.x500.RDN rdn : info.getSubject().getRDNs()) {
                for (org.bouncycastle.asn1.x500.AttributeTypeAndValue tv : rdn.getTypesAndValues()) {
                    if (!tv.getType().equals(org.bouncycastle.asn1.x500.style.BCStyle.CN)
                        || !host.equalsIgnoreCase(org.bouncycastle.asn1.x500.style.IETFUtils.valueToString(tv.getValue()))) {
                        return false;
                    }
                    named++;
                }
            }
            org.bouncycastle.asn1.ASN1Set attrs = info.getAttributes();
            for (int i = 0; attrs != null && i < attrs.size(); i++) {
                org.bouncycastle.asn1.pkcs.Attribute a = org.bouncycastle.asn1.pkcs.Attribute.getInstance(attrs.getObjectAt(i));
                if (!a.getAttrType().equals(org.bouncycastle.asn1.pkcs.PKCSObjectIdentifiers.pkcs_9_at_extensionRequest)
                    || a.getAttrValues().size() != 1) {
                    return false; // template names, challenge passwords and anything else
                }
                org.bouncycastle.asn1.x509.Extensions ex = org.bouncycastle.asn1.x509.Extensions.getInstance(a.getAttrValues().getObjectAt(0));
                for (org.bouncycastle.asn1.ASN1ObjectIdentifier oid : ex.getExtensionOIDs()) {
                    org.bouncycastle.asn1.x509.Extension e = ex.getExtension(oid);
                    if (!derShapeOk(e.getExtnValue().getOctets(), 4)) {
                        return false; // the value inside the extension is parsed again: same shape check first
                    }
                    if (oid.equals(org.bouncycastle.asn1.x509.Extension.subjectAlternativeName)) {
                        for (org.bouncycastle.asn1.x509.GeneralName n : org.bouncycastle.asn1.x509.GeneralNames
                            .getInstance(e.getParsedValue()).getNames()) {
                            if (n.getTagNo() != org.bouncycastle.asn1.x509.GeneralName.dNSName
                                || !host.equalsIgnoreCase(org.bouncycastle.asn1.DERIA5String.getInstance(n.getName()).getString())) {
                                return false;
                            }
                            named++;
                        }
                    } else if (oid.equals(org.bouncycastle.asn1.x509.Extension.keyUsage)) {
                        int bits = org.bouncycastle.asn1.x509.KeyUsage.getInstance(e.getParsedValue()).getBytes()[0] & 0xff;
                        int ok = org.bouncycastle.asn1.x509.KeyUsage.digitalSignature | org.bouncycastle.asn1.x509.KeyUsage.keyEncipherment;
                        if ((bits & ~ok) != 0 || org.bouncycastle.asn1.x509.KeyUsage.getInstance(e.getParsedValue()).getBytes().length > 1) {
                            return false;
                        }
                    } else if (oid.equals(org.bouncycastle.asn1.x509.Extension.extendedKeyUsage)) {
                        org.bouncycastle.asn1.x509.KeyPurposeId[] u = org.bouncycastle.asn1.x509.ExtendedKeyUsage
                            .getInstance(e.getParsedValue()).getUsages();
                        for (org.bouncycastle.asn1.x509.KeyPurposeId k : u) {
                            if (!k.equals(org.bouncycastle.asn1.x509.KeyPurposeId.id_kp_serverAuth)) {
                                return false;
                            }
                        }
                    } else if (oid.equals(org.bouncycastle.asn1.x509.Extension.basicConstraints)) {
                        if (org.bouncycastle.asn1.x509.BasicConstraints.getInstance(e.getParsedValue()).isCA()) {
                            return false;
                        }
                    } else {
                        return false;
                    }
                }
            }
            return named > 0; // a request that names nothing is not shown either
        } catch (Exception | StackOverflowError e) {
            return false;
        }
    }

    /** Verifies the request's signature with its own public key (ECDSA or RSA with SHA-256/384/512). */
    private static boolean verifySelf(org.bouncycastle.asn1.pkcs.CertificationRequest cr) throws Exception {
        String oid = cr.getSignatureAlgorithm().getAlgorithm().getId();
        String alg;
        switch (oid) {
            case "1.2.840.10045.4.3.2": alg = "SHA256withECDSA"; break;
            case "1.2.840.10045.4.3.3": alg = "SHA384withECDSA"; break;
            case "1.2.840.10045.4.3.4": alg = "SHA512withECDSA"; break;
            case "1.2.840.113549.1.1.11": alg = "SHA256withRSA"; break;
            case "1.2.840.113549.1.1.12": alg = "SHA384withRSA"; break;
            case "1.2.840.113549.1.1.13": alg = "SHA512withRSA"; break;
            default: return false;
        }
        org.bouncycastle.asn1.x509.SubjectPublicKeyInfo spki = cr.getCertificationRequestInfo().getSubjectPublicKeyInfo();
        java.security.spec.X509EncodedKeySpec ks = new java.security.spec.X509EncodedKeySpec(spki.getEncoded());
        java.security.PublicKey pk = java.security.KeyFactory.getInstance(alg.endsWith("RSA") ? "RSA" : "EC").generatePublic(ks);
        java.security.Signature v = java.security.Signature.getInstance(alg);
        v.initVerify(pk);
        v.update(cr.getCertificationRequestInfo().getEncoded("DER"));
        return v.verify(cr.getSignature().getOctets());
    }

    static JSONObject clean(JSONObject h) throws Exception {
        JSONObject o = new JSONObject();
        if (h == null) {
            return o;
        }
        String v = h.optString("version", "");
        if (v.matches("^[0-9A-Za-z.-]{1,20}$")) {
            o.put("version", v);
        }
        for (String k : new String[] { "proto", "time", "uptime_sec", "conns", "entries", "signin", "ous", "creds", "mem_bytes", "ldaps_not_after",
            "push_not_after" }) {
            if (h.has(k)) {
                long n = h.optLong(k, -1);
                if (n >= 0 && n < 1L << 50) {
                    o.put(k, n);
                }
            }
        }
        double d = h.optDouble("disk_free_pct", -1);
        if (d >= 0 && d <= 100) {
            o.put("disk_free_pct", d);
        }
        o.put("emergency", h.optBoolean("emergency", false));
        JSONArray blocks = h.optJSONArray("blocks");
        JSONArray b = new JSONArray();
        for (int i = 0; blocks != null && i < blocks.length() && b.length() < 500; i++) {
            JSONObject x = blocks.optJSONObject(i);
            if (x == null || Cidr.parse(x.optString("net").toLowerCase(java.util.Locale.ROOT)) == null) {
                continue;
            }
            b.put(new JSONObject().put("net", x.optString("net").toLowerCase(java.util.Locale.ROOT))
                .put("until", Math.max(0, x.optLong("until"))).put("level", Math.max(0, Math.min(64, x.optInt("level")))));
        }
        o.put("blocks", b);
        o.put("blocks_total", Math.max(b.length(), Math.min(10_000_000L, Math.max(0, h.optLong("blocks_total", b.length())))));
        JSONArray sus = h.optJSONArray("suspended");
        JSONArray s = new JSONArray();
        for (int i = 0; sus != null && i < sus.length() && s.length() < 1000; i++) {
            String id = sus.optString(i, "");
            if (id.matches("^[0-9a-f]{16,64}$")) {
                s.put(id);
            }
        }
        o.put("suspended", s);
        JSONObject lp = h.optJSONObject("last_push");
        JSONObject l = new JSONObject();
        if (lp != null) {
            for (Iterator<?> it = lp.keys(); it.hasNext();) {
                String k = String.valueOf(it.next());
                if (k.matches("^(config|snapshot|credentials|cert|pair|unblock|suspend)$")) {
                    l.put(k, Math.max(0, lp.optLong(k)));
                }
            }
        }
        o.put("last_push", l);
        // The LDAPS certificate in use (0.1.2): only known values, short printable strings (a hostile gateway can lie
        // about these, which changes only what the console shows and whether the zimlet mentions a security exception).
        String src = h.optString("ldaps_source", "");
        if ("gateway".equals(src) || "zimbra".equals(src)) {
            o.put("ldaps_source", src);
            o.put("ldaps_subject", Util.displaySafe(h.optString("ldaps_subject", ""), 256));
            o.put("ldaps_issuer", Util.displaySafe(h.optString("ldaps_issuer", ""), 256));
            JSONArray sans = h.optJSONArray("ldaps_sans");
            JSONArray sn = new JSONArray();
            for (int i = 0; sans != null && i < sans.length() && sn.length() < 50; i++) {
                String n = sans.optString(i, "").toLowerCase(java.util.Locale.ROOT);
                if (n.matches("^[a-z0-9*.:_-]{1,253}$")) {
                    sn.put(n);
                }
            }
            o.put("ldaps_sans", sn);
            for (String k : new String[] { "ldaps_sha256", "ldaps_chain_sha256" }) {
                String x = h.optString(k, "");
                if (x.matches("^[0-9a-f]{64}$")) {
                    o.put(k, x);
                }
            }
            o.put("ldaps_trusted", h.optBoolean("ldaps_trusted", false));
            o.put("ldaps_self_signed", h.optBoolean("ldaps_self_signed", false));
            String ze = h.optString("ldaps_zimbra_error", "");
            if (ze.matches("^[a-z_]{1,40}$")) {
                o.put("ldaps_zimbra_error", ze);
            }
        }
        String csr = h.optString("csr", "");
        if (csr.length() < 16384 && csr.matches("(?s)^-----BEGIN CERTIFICATE REQUEST-----[A-Za-z0-9+/=\\r\\n]+-----END CERTIFICATE REQUEST-----\\s*$")
            && csrNamesOk(csr, Settings.get().ldapsHost())) {
            o.put("csr", csr);
        }
        return o;
    }
}
