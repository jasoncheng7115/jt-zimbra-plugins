package io.github.jasoncheng7115.zbrsso;

import java.net.URI;
import java.net.URISyntaxException;
import java.security.GeneralSecurityException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** The settings of one mail domain. Never changed after it was made. */
final class DomainSettings {

    /** off: test logins only. optional: login through the provider works next to passwords. required: nothing else. */
    enum Mode { off, optional, required }

    /** How an account that was never linked is found at its first login: not at all, by a verified address, by user name. */
    enum FirstLink { off, email, upn }

    static final Pattern DOMAIN = Pattern.compile("[a-z0-9]([a-z0-9-]{0,62}\\.){0,126}[a-z0-9-]{1,63}");
    private static final Pattern ADDRESS = Pattern.compile("[^\\s@,;()<>\"\\\\]{1,64}@[a-z0-9.-]{1,190}");
    static final int MAX_LOCAL = 50;

    final String domain;
    /** true: SAML 2.0; false: OpenID Connect. */
    final boolean saml;
    final String issuer;
    final String clientId;
    final String clientSecret;
    /** SAML: the login address of the provider, its certificates (PEM), and the attribute with the mail address. */
    final String samlUrl;
    final String samlCerts;
    final String mailAttribute;
    /** SAML: where the browser goes after a logout here; may be empty. */
    final String logoutUrl;
    /** SAML: our key and its certificate, see {@link OwnKey}. */
    final String samlKey;
    final String samlOwnCert;
    /** SAML: the administrator says that the provider refuses requests without our signature. */
    final boolean samlSigned;
    /** Hosts that were added to zimbraCsrfAllowedRefererHosts of the domain, see {@link Referers}. */
    final List<String> referers;
    /** https://host[:port] of the web client, as the browser sees it. Never taken from a request. */
    final String baseUrl;
    /** Where the lasting id of a person is: "sub", or "oid" for Microsoft Entra ID. SAML: {@link Saml#NAME_ID} or an attribute. */
    final String subjectClaim;
    final FirstLink firstLink;
    /** Application codes stop working this many days after the last login through the provider. 0: never. */
    final int codesDays;
    /** Until then (ms) mail programs may still use the old password; 0: no. */
    final long oldPasswordUntil;
    /** Accounts that keep their Zimbra password for the web client. Administrators always do. */
    final Set<String> local;
    /** Certificate authority of the provider as PEM, when it is not a public one; else empty. */
    final String ca;
    final Mode mode;
    /** {@link #fingerprint} of the settings a test login succeeded with. */
    final String tested;
    /** Zimbra's own domain settings from before "required", to put them back. */
    final Map<String, String> before;
    /** New values for {@link #CONNECTION} and {@link #WITH_IT} that wait for a test login while the domain is switched on; else null. */
    private final JSONObject draft;

    /** What {@link #fingerprint} covers: a mistake in one of these would lock everybody out. */
    static final List<String> CONNECTION =
            Collections.unmodifiableList(Arrays.asList("protocol", "issuer", "client_id", "client_secret", "base_url", "subject_claim", "ca",
                    "saml_url", "saml_certs"));

    /** These fit one provider only, so they wait together with it. */
    static final List<String> WITH_IT = Collections.unmodifiableList(Arrays.asList("first_link", "mail_attribute", "logout_url", "saml_signed"));

    static final class Bad extends Exception {
        private static final long serialVersionUID = 1L;

        Bad(String field) {
            super(field, null, false, false);
        }
    }

    DomainSettings(String domain, JSONObject o) throws JSONException {
        this.domain = domain;
        String protocol = o.optString("protocol", "oidc");
        if (!protocol.equals("oidc") && !protocol.equals("saml")) {
            throw new JSONException("unknown protocol");
        }
        saml = protocol.equals("saml");
        samlUrl = o.optString("saml_url", "");
        samlCerts = o.optString("saml_certs", "");
        mailAttribute = o.optString("mail_attribute", "");
        logoutUrl = o.optString("logout_url", "");
        samlKey = o.optString("saml_key", "");
        samlOwnCert = o.optString("saml_own_cert", "");
        samlSigned = o.optBoolean("saml_signed", false);
        List<String> r = new ArrayList<>();
        JSONArray hosts = o.optJSONArray("referers");
        for (int i = 0; hosts != null && i < hosts.length(); i++) {
            r.add(hosts.getString(i));
        }
        referers = Collections.unmodifiableList(r);
        issuer = o.optString("issuer", "");
        clientId = o.optString("client_id", "");
        clientSecret = o.optString("client_secret", "");
        baseUrl = o.optString("base_url", "");
        subjectClaim = o.optString("subject_claim", "sub");
        firstLink = value(FirstLink.class, o.optString("first_link", "off"));
        codesDays = o.optInt("codes_days", 30);
        oldPasswordUntil = o.optLong("old_password_until", 0);
        Set<String> l = new LinkedHashSet<>();
        JSONArray a = o.optJSONArray("local");
        for (int i = 0; a != null && i < a.length(); i++) {
            l.add(a.getString(i).trim().toLowerCase(Locale.ROOT));
        }
        local = Collections.unmodifiableSet(l);
        ca = o.optString("ca", "");
        mode = value(Mode.class, o.optString("mode", "off"));
        tested = o.optString("tested", "");
        Map<String, String> b = new LinkedHashMap<>();
        JSONObject old = o.optJSONObject("before");
        for (Iterator<?> i = old == null ? Collections.emptyIterator() : old.keys(); i.hasNext();) {
            String k = (String) i.next();
            b.put(k, old.getString(k));
        }
        before = Collections.unmodifiableMap(b);
        draft = o.optJSONObject("draft");
    }

    private static <E extends Enum<E>> E value(Class<E> c, String s) throws JSONException {
        try {
            return Enum.valueOf(c, s);
        } catch (IllegalArgumentException e) {
            throw new JSONException("unknown value for " + c.getSimpleName());
        }
    }

    JSONObject toJson() throws JSONException {
        JSONObject old = new JSONObject();
        for (Map.Entry<String, String> e : before.entrySet()) {
            old.put(e.getKey(), e.getValue());
        }
        return new JSONObject().put("protocol", saml ? "saml" : "oidc").put("saml_url", samlUrl).put("saml_certs", samlCerts)
                .put("mail_attribute", mailAttribute).put("logout_url", logoutUrl).put("referers", new JSONArray(referers))
                .put("saml_key", samlKey).put("saml_own_cert", samlOwnCert).put("saml_signed", samlSigned)
                .put("issuer", issuer).put("client_id", clientId).put("client_secret", clientSecret)
                .put("base_url", baseUrl).put("subject_claim", subjectClaim).put("first_link", firstLink.name())
                .put("codes_days", codesDays).put("old_password_until", oldPasswordUntil).put("local", new JSONArray(local))
                .put("ca", ca).put("mode", mode.name()).put("tested", tested).put("before", old)
                .put("draft", draft == null ? JSONObject.NULL : draft);
    }

    /** @return the settings with the waiting changes, or null when none wait. */
    DomainSettings next() throws JSONException {
        return draft == null ? null : with(draft).with(new JSONObject().put("draft", JSONObject.NULL));
    }

    /** These settings, with the connection of the other ones waiting for a test. */
    DomainSettings waiting(DomainSettings other) throws JSONException {
        JSONObject from = other.toJson();
        JSONObject d = new JSONObject();
        for (String k : CONNECTION) {
            d.put(k, from.get(k));
        }
        for (String k : WITH_IT) {
            d.put(k, from.get(k));
        }
        return with(new JSONObject().put("draft", d));
    }

    /** The same settings with some values changed. */
    DomainSettings with(JSONObject changes) throws JSONException {
        JSONObject o = toJson();
        for (Iterator<?> i = changes.keys(); i.hasNext();) {
            String k = (String) i.next();
            o.put(k, changes.get(k));
        }
        return new DomainSettings(domain, o);
    }

    /** What an administrator typed. The names in the exceptions are the fields of the form. */
    void check() throws Bad {
        require(DOMAIN.matcher(domain).matches(), "domain");
        if (saml) {
            checkSaml();
        } else {
            require(httpsAddress(issuer) && !issuer.contains("?"), "issuer");
            require(!clientId.isEmpty() && clientId.length() <= 300, "client_id");
            require(!clientSecret.isEmpty() && clientSecret.length() <= 1000, "client_secret");
            require(subjectClaim.equals("sub") || subjectClaim.equals("oid"), "subject_claim");
        }
        require(httpsAddress(baseUrl) && baseUrl.matches("https://[A-Za-z0-9.\\[\\]:-]+"), "base_url");
        require(codesDays >= 0 && codesDays <= 3650, "codes_days");
        require(oldPasswordUntil >= 0, "old_password_until");
        require(local.size() <= MAX_LOCAL, "local");
        for (String l : local) {
            require(ADDRESS.matcher(l).matches(), "local");
        }
        require(ca.length() <= 65_536, "ca");
        if (!ca.isEmpty()) {
            try {
                Fetch.trust(ca);
            } catch (Exception e) {
                throw new Bad("ca");
            }
        }
    }

    private void checkSaml() throws Bad {
        require(!issuer.isEmpty() && issuer.length() <= 1024 && issuer.chars().noneMatch(Character::isWhitespace), "issuer");
        require(httpsAddress(samlUrl), "saml_url");
        require(samlCerts.length() <= 32_768, "saml_certs");
        try {
            Saml.certificates(samlCerts);
        } catch (GeneralSecurityException e) {
            throw new Bad("saml_certs");
        }
        require(!subjectClaim.isEmpty() && subjectClaim.length() <= 300, "subject_claim");
        require(mailAttribute.length() <= 300 && (firstLink != FirstLink.email || !mailAttribute.isEmpty()), "mail_attribute");
        require(firstLink != FirstLink.upn, "first_link");
        require(logoutUrl.isEmpty() || httpsAddress(logoutUrl), "logout_url");
    }

    private static void require(boolean ok, String field) throws Bad {
        if (!ok) {
            throw new Bad(field);
        }
    }

    static boolean httpsAddress(String s) {
        try {
            URI u = new URI(s);
            return s.length() <= 500 && "https".equals(u.getScheme()) && u.getHost() != null && u.getUserInfo() == null
                    && u.getFragment() == null;
        } catch (URISyntaxException e) {
            return false;
        }
    }

    /** Under this name the lasting id is in the claims. Its own name for SAML: an attribute can be called like a claim. */
    String subjectKey() {
        return saml ? "saml:" + subjectClaim : subjectClaim;
    }

    String address(String page) {
        return baseUrl + "/service/extension/" + JtZbrSsoExtension.PRODUCT + "/" + page;
    }

    /** The host name of the web client, without a port. */
    String host() {
        return URI.create(baseUrl).getHost().toLowerCase(Locale.ROOT);
    }

    /** Changes when something changes that a test login has proved. */
    String fingerprint() {
        return Rand.sha256(String.join("\n", saml ? "saml" : "oidc", issuer, clientId, clientSecret, baseUrl, subjectClaim, ca, samlUrl, samlCerts));
    }

    boolean isTested() {
        return Rand.same(tested, fingerprint());
    }
}
