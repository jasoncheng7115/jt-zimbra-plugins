package io.github.jasoncheng7115.zbrsso;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.Security;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.Deflater;
import java.util.zip.DeflaterOutputStream;

import javax.xml.crypto.MarshalException;
import javax.xml.crypto.dsig.Reference;
import javax.xml.crypto.dsig.Transform;
import javax.xml.crypto.dsig.XMLSignature;
import javax.xml.crypto.dsig.XMLSignatureException;
import javax.xml.crypto.dsig.XMLSignatureFactory;
import javax.xml.crypto.dsig.dom.DOMValidateContext;

import org.json.JSONException;
import org.json.JSONObject;
import org.w3c.dom.Element;
import org.w3c.dom.Node;

import io.github.jasoncheng7115.zbrsso.Provider.Refused;
import io.github.jasoncheng7115.zbrsso.lib.nimbus.jwt.JWTClaimsSet;

/**
 * One identity provider with SAML 2.0: the request goes there with the browser's address, the answer comes back as a form
 * (Web Browser SSO profile, HTTP-Redirect and HTTP-POST). The signature is checked by the JDK. What this class makes sure:
 *
 *   - there is one assertion in the whole answer, in its place directly below the answer;
 *   - each signature stands directly in the element it covers, covers all of it, and is made with a certificate from the
 *     settings; keys in the message are not looked at;
 *   - values are read only from that assertion, step by step from its top.
 *
 * The result has the form of the claims of OpenID Connect, so everything after it is the same.
 */
final class Saml {

    static final String NAME_ID = "nameid";
    private static final String P = "urn:oasis:names:tc:SAML:2.0:protocol";
    private static final String A = "urn:oasis:names:tc:SAML:2.0:assertion";
    private static final String MD = "urn:oasis:names:tc:SAML:2.0:metadata";
    private static final String DS = XMLSignature.XMLNS;
    private static final String BEARER = "urn:oasis:names:tc:SAML:2.0:cm:bearer";
    private static final String SUCCESS = "urn:oasis:names:tc:SAML:2.0:status:Success";
    private static final String POST = "urn:oasis:names:tc:SAML:2.0:bindings:HTTP-POST";
    private static final String REDIRECT = "urn:oasis:names:tc:SAML:2.0:bindings:HTTP-Redirect";
    /** An id that stays with the person. Addresses and user names can be given to somebody else. */
    private static final String PERSISTENT = "urn:oasis:names:tc:SAML:2.0:nameid-format:persistent";
    static final int MAX_ANSWER = 256 * 1024;
    private static final int MAX_CERTIFICATES = 5;
    private static final long SKEW = Provider.CLOCK_SECONDS;

    private static final String EC = "http://www.w3.org/2001/04/xmldsig-more#ecdsa-";
    private static final String RSA = "http://www.w3.org/2001/04/xmldsig-more#rsa-";
    private static final Set<String> SIGNATURES = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            RSA + "sha256", RSA + "sha384", RSA + "sha512", EC + "sha256", EC + "sha384", EC + "sha512")));
    private static final Set<String> DIGESTS = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            "http://www.w3.org/2001/04/xmlenc#sha256", "http://www.w3.org/2001/04/xmldsig-more#sha384",
            "http://www.w3.org/2001/04/xmlenc#sha512")));
    private static final String EXCLUSIVE = "http://www.w3.org/2001/10/xml-exc-c14n#";
    private static final Set<String> TRANSFORMS =
            Collections.unmodifiableSet(new HashSet<>(Arrays.asList(Transform.ENVELOPED, EXCLUSIVE)));

    private Saml() {
    }

    // ------------------------------------------------------------------------------------------------ the request

    /** Where the browser goes. {@code id} comes back in the answer. */
    static String loginAddress(DomainSettings s, String id, String state, boolean fresh) throws Refused {
        String xml = "<samlp:AuthnRequest xmlns:samlp=\"" + P + "\" xmlns:saml=\"" + A + "\" ID=\"" + Xml.escape(id)
                + "\" Version=\"2.0\" IssueInstant=\"" + Instant.now().truncatedTo(ChronoUnit.SECONDS) + "\" Destination=\""
                + Xml.escape(s.samlUrl) + "\" ProtocolBinding=\"" + POST + "\" AssertionConsumerServiceURL=\""
                + Xml.escape(answerAddress(s)) + "\"" + (fresh ? " ForceAuthn=\"true\"" : "") + "><saml:Issuer>"
                + Xml.escape(ownName(s)) + "</saml:Issuer>"
                + (NAME_ID.equals(s.subjectClaim) ? "<samlp:NameIDPolicy Format=\"" + PERSISTENT + "\" AllowCreate=\"true\"/>" : "")
                + "</samlp:AuthnRequest>";
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        Deflater raw = new Deflater(Deflater.DEFAULT_COMPRESSION, true);
        try (DeflaterOutputStream d = new DeflaterOutputStream(out, raw)) {
            d.write(xml.getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new Refused("internal", e);
        } finally {
            raw.end();
        }
        // signed as it stands in the address: without it anybody at the browser could take ForceAuthn out
        String q = "SAMLRequest=" + Provider.enc(Base64.getEncoder().encodeToString(out.toByteArray())) + "&RelayState="
                + Provider.enc(state) + "&SigAlg=" + Provider.enc(RSA + "sha256");
        try {
            q += "&Signature=" + Provider.enc(Base64.getEncoder().encodeToString(OwnKey.sign(s.samlKey, q.getBytes(StandardCharsets.US_ASCII))));
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            throw new Refused("internal", e);
        }
        return s.samlUrl + (s.samlUrl.indexOf('?') < 0 ? "?" : "&") + q;
    }

    /** Our name at the provider (entity id). */
    static String ownName(DomainSettings s) {
        return s.address("metadata") + "?d=" + s.domain;
    }

    static String answerAddress(DomainSettings s) {
        return s.address("saml");
    }

    /** What the provider needs to know about us, for its import. */
    static String metadata(DomainSettings s) {
        return "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<md:EntityDescriptor xmlns:md=\"" + MD + "\" entityID=\"" + Xml.escape(ownName(s))
                + "\">\n  <md:SPSSODescriptor AuthnRequestsSigned=\"true\" WantAssertionsSigned=\"true\" protocolSupportEnumeration=\"" + P
                + "\">\n    <md:KeyDescriptor use=\"signing\"><ds:KeyInfo xmlns:ds=\"" + DS + "\"><ds:X509Data><ds:X509Certificate>"
                + Xml.escape(s.samlOwnCert) + "</ds:X509Certificate></ds:X509Data></ds:KeyInfo></md:KeyDescriptor>\n" + (NAME_ID.equals(s.subjectClaim) ? "    <md:NameIDFormat>" + PERSISTENT + "</md:NameIDFormat>\n" : "")
                + "    <md:AssertionConsumerService Binding=\"" + POST + "\" Location=\"" + Xml.escape(answerAddress(s))
                + "\" index=\"0\" isDefault=\"true\"/>\n  </md:SPSSODescriptor>\n</md:EntityDescriptor>\n";
    }

    // -------------------------------------------------------------------------------------------------- the settings

    /** Certificates as PEM, or only the Base64 lines, as they stand in metadata. */
    static List<X509Certificate> certificates(String pem) throws GeneralSecurityException {
        List<X509Certificate> out = new ArrayList<>();
        String text = pem.contains("-----BEGIN") ? pem : "-----BEGIN CERTIFICATE-----\n" + pem.trim() + "\n-----END CERTIFICATE-----\n";
        for (Certificate c : CertificateFactory.getInstance("X.509")
                .generateCertificates(new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8)))) {
            out.add((X509Certificate) c);
        }
        if (out.isEmpty() || out.size() > MAX_CERTIFICATES) {
            throw new GeneralSecurityException("no certificate, or too many");
        }
        return out;
    }

    /** Reads the metadata of a provider: its name, its login address and its certificates. */
    static JSONObject fromMetadata(String xml) throws DomainSettings.Bad {
        try {
            Element e = Xml.parse(xml.trim().getBytes(StandardCharsets.UTF_8)).getDocumentElement();
            if (Xml.is(e, MD, "EntitiesDescriptor")) {
                e = Xml.child(e, MD, "EntityDescriptor");
            }
            Element idp = Xml.is(e, MD, "EntityDescriptor") ? Xml.child(e, MD, "IDPSSODescriptor") : null;
            String url = "";
            for (Element x : Xml.children(idp, MD, "SingleSignOnService")) {
                if (url.isEmpty() && REDIRECT.equals(x.getAttribute("Binding"))) {
                    url = x.getAttribute("Location");
                }
            }
            StringBuilder pem = new StringBuilder();
            for (Element k : Xml.children(idp, MD, "KeyDescriptor")) {
                if ("encryption".equals(k.getAttribute("use"))) {
                    continue;
                }
                for (Element d : Xml.children(Xml.child(k, DS, "KeyInfo"), DS, "X509Data")) {
                    for (Element c : Xml.children(d, DS, "X509Certificate")) {
                        String b64 = Xml.text(c).replaceAll("\\s", "");
                        if (pem.indexOf(b64.replaceAll("(.{64})", "$1\n").trim()) < 0) {
                            pem.append("-----BEGIN CERTIFICATE-----\n").append(b64.replaceAll("(.{64})", "$1\n").trim())
                                    .append("\n-----END CERTIFICATE-----\n");
                        }
                    }
                }
            }
            if (idp == null || url.isEmpty() || pem.length() == 0) {
                throw new DomainSettings.Bad("metadata");
            }
            return new JSONObject().put("issuer", e.getAttribute("entityID")).put("saml_url", url).put("saml_certs", pem.toString());
        } catch (IOException | JSONException x) {
            throw new DomainSettings.Bad("metadata");
        }
    }

    // -------------------------------------------------------------------------------------------------- the answer

    /** @return what the provider says about the person, when the answer is genuine, for us, for this login, and still valid. */
    static JWTClaimsSet verify(DomainSettings s, String answer, String id) throws Refused {
        Element response;
        try {
            byte[] xml = Base64.getMimeDecoder().decode(answer);
            if (xml.length == 0 || xml.length > MAX_ANSWER) {
                throw new Refused("token_content");
            }
            response = Xml.parse(xml).getDocumentElement();
        } catch (IOException | IllegalArgumentException e) {
            throw new Refused("token_content", e);
        }
        if (!Xml.is(response, P, "Response") || !"2.0".equals(response.getAttribute("Version"))) {
            throw new Refused("token_content");
        }
        if (response.getElementsByTagNameNS(A, "EncryptedAssertion").getLength() > 0) {
            throw new Refused("saml_encrypted");
        }
        status(response);
        Element assertion = Xml.child(response, A, "Assertion");
        if (assertion == null || response.getElementsByTagNameNS("*", "Assertion").getLength() != 1
                || !"2.0".equals(assertion.getAttribute("Version"))) {
            throw new Refused("token_content");
        }
        signed(s, response, assertion);

        // the envelope may be unsigned, but it must not say something else than the assertion
        String to = response.getAttribute("Destination");
        if (!to.isEmpty() && !to.equals(answerAddress(s))) {
            throw new Refused("token_client");
        }
        if (!Xml.children(response, A, "Issuer").isEmpty() && !s.issuer.equals(Xml.text(Xml.child(response, A, "Issuer")))) {
            throw new Refused("provider_issuer");
        }
        if (!Rand.same(id, response.getAttribute("InResponseTo"))) {
            throw new Refused("token_nonce");
        }
        return claims(s, assertion, id);
    }

    private static void status(Element response) throws Refused {
        Element code = Xml.child(Xml.child(response, P, "Status"), P, "StatusCode");
        if (code == null) {
            throw new Refused("token_content");
        }
        if (!SUCCESS.equals(code.getAttribute("Value"))) {
            Element more = Xml.child(code, P, "StatusCode");
            throw new Refused("provider_refused", new IOException((code.getAttribute("Value") + " "
                    + (more == null ? "" : more.getAttribute("Value"))).replace("urn:oasis:names:tc:SAML:2.0:status:", "")));
        }
    }

    /** The answer, the assertion, or both are signed. Every signature must be right, and there must be no other ones. */
    private static void signed(DomainSettings s, Element response, Element assertion) throws Refused {
        List<Element> found = new ArrayList<>(Xml.children(response, DS, "Signature"));
        found.addAll(Xml.children(assertion, DS, "Signature"));
        if (found.isEmpty() || found.size() != response.getElementsByTagNameNS("*", "Signature").getLength()
                || found.size() == 2 && found.get(0).getParentNode() == found.get(1).getParentNode() || found.size() > 2) {
            throw new Refused("token_signature");
        }
        List<X509Certificate> trusted;
        try {
            trusted = certificates(s.samlCerts);
        } catch (GeneralSecurityException e) {
            throw new Refused("token_signature", e);
        }
        for (Element signature : found) {
            boolean ok = false;
            Exception why = null;
            for (X509Certificate c : trusted) {
                try {
                    ok = ok || valid(signature, c);
                } catch (MarshalException | XMLSignatureException | RuntimeException e) {
                    why = e;
                }
            }
            if (!ok) {
                throw new Refused("token_signature", why == null ? new IOException("no certificate of the settings fits") : why);
            }
        }
    }

    private static boolean valid(Element signature, X509Certificate c) throws MarshalException, XMLSignatureException {
        Element covered = (Element) signature.getParentNode();
        String id = covered.getAttribute("ID");
        DOMValidateContext ctx = new DOMValidateContext(c.getPublicKey(), signature);
        ctx.setProperty("org.jcp.xml.dsig.secureValidation", Boolean.TRUE);
        ctx.setIdAttributeNS(covered, null, "ID");
        XMLSignature x = XMLSignatureFactory.getInstance("DOM", Security.getProvider("XMLDSig")).unmarshalXMLSignature(ctx);
        List<?> refs = x.getSignedInfo().getReferences();
        if (id.isEmpty() || refs.size() != 1 || !x.getObjects().isEmpty()
                || !SIGNATURES.contains(x.getSignedInfo().getSignatureMethod().getAlgorithm())
                || !EXCLUSIVE.equals(x.getSignedInfo().getCanonicalizationMethod().getAlgorithm())) {
            return false;
        }
        Reference r = (Reference) refs.get(0);
        if (!("#" + id).equals(r.getURI()) || !DIGESTS.contains(r.getDigestMethod().getAlgorithm()) || r.getTransforms().size() > 2) {
            return false;
        }
        for (Object t : r.getTransforms()) {
            if (!TRANSFORMS.contains(((Transform) t).getAlgorithm())) {
                return false;
            }
        }
        return x.validate(ctx);
    }

    private static JWTClaimsSet claims(DomainSettings s, Element assertion, String id) throws Refused {
        if (!s.issuer.equals(Xml.text(Xml.child(assertion, A, "Issuer")))) {
            throw new Refused("provider_issuer");
        }
        Instant now = Instant.now();
        Element subject = Xml.child(assertion, A, "Subject");
        boolean confirmed = false;
        for (Element c : Xml.children(subject, A, "SubjectConfirmation")) {
            Element d = Xml.child(c, A, "SubjectConfirmationData");
            confirmed |= BEARER.equals(c.getAttribute("Method")) && d != null && answerAddress(s).equals(d.getAttribute("Recipient"))
                    && Rand.same(id, d.getAttribute("InResponseTo")) && !d.getAttribute("NotOnOrAfter").isEmpty()
                    && during(now, d.getAttribute("NotBefore"), d.getAttribute("NotOnOrAfter"));
        }
        if (!confirmed) {
            throw new Refused("token_nonce");
        }
        conditions(s, Xml.child(assertion, A, "Conditions"), now);

        List<Element> logins = Xml.children(assertion, A, "AuthnStatement");
        Element login = logins.isEmpty() ? null : logins.get(0);
        if (login == null || !during(now, "", login.getAttribute("SessionNotOnOrAfter"))) {
            throw new Refused("token_time");
        }
        Instant at = time(login.getAttribute("AuthnInstant"));
        if (at.isAfter(now.plusSeconds(SKEW))) {
            throw new Refused("token_time");
        }
        Map<String, List<String>> values = attributes(assertion);
        JWTClaimsSet.Builder b = new JWTClaimsSet.Builder();
        b.issuer(s.issuer).claim(s.subjectKey(), subjectOf(s, subject, values)).claim("auth_time", Date.from(at));
        List<String> mail = values.get(s.mailAttribute);
        if (mail != null && mail.size() == 1) {
            // SAML has no mark for a verified address: the administrator decides with the setting for the first login
            b.claim("email", mail.get(0)).claim("email_verified", Boolean.TRUE);
        }
        return b.build();
    }

    private static void conditions(DomainSettings s, Element c, Instant now) throws Refused {
        if (c == null || !during(now, c.getAttribute("NotBefore"), c.getAttribute("NotOnOrAfter"))) {
            throw new Refused("token_time");
        }
        boolean forUs = false;
        for (Node n = c.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (n.getNodeType() != Node.ELEMENT_NODE) {
                continue;
            }
            if (Xml.is(n, A, "AudienceRestriction")) {
                forUs = false;
                for (Element a : Xml.children((Element) n, A, "Audience")) {
                    forUs |= ownName(s).equals(Xml.text(a));
                }
                if (!forUs) {   // each restriction counts
                    break;
                }
            } else if (!Xml.is(n, A, "OneTimeUse") && !Xml.is(n, A, "ProxyRestriction")) {
                throw new Refused("token_content");   // a condition we do not know is one we cannot keep
            }
        }
        if (!forUs) {
            throw new Refused("token_client");
        }
    }

    private static Map<String, List<String>> attributes(Element assertion) {
        Map<String, List<String>> out = new HashMap<>();
        for (Element st : Xml.children(assertion, A, "AttributeStatement")) {
            for (Element a : Xml.children(st, A, "Attribute")) {
                List<String> l = out.computeIfAbsent(a.getAttribute("Name"), k -> new ArrayList<>());
                for (Element v : Xml.children(a, A, "AttributeValue")) {
                    l.add(Xml.text(v));
                }
            }
        }
        return out;
    }

    private static String subjectOf(DomainSettings s, Element subject, Map<String, List<String>> values) throws Refused {
        if (NAME_ID.equals(s.subjectClaim)) {
            Element n = Xml.child(subject, A, "NameID");
            if (n == null || !PERSISTENT.equals(n.getAttribute("Format"))) {
                throw new Refused("saml_nameid");
            }
            return Xml.text(n);
        }
        List<String> l = values.get(s.subjectClaim);
        if (l == null || l.size() != 1) {
            throw new Refused("no_subject");
        }
        return l.get(0);
    }

    /** An end that is not there is no limit. */
    private static boolean during(Instant now, String from, String to) throws Refused {
        return (from.isEmpty() || !now.plusSeconds(SKEW).isBefore(time(from))) && (to.isEmpty() || now.minusSeconds(SKEW).isBefore(time(to)));
    }

    private static Instant time(String v) throws Refused {
        try {
            return java.time.OffsetDateTime.parse(v).toInstant();
        } catch (DateTimeParseException e) {
            throw new Refused("token_content", e);
        }
    }
}
