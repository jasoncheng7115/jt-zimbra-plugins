package io.github.jasoncheng7115.zbrsso;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.text.ParseException;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.Arrays;
import java.util.Base64;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import io.github.jasoncheng7115.zbrsso.lib.nimbus.jose.JOSEException;
import io.github.jasoncheng7115.zbrsso.lib.nimbus.jose.JOSEObjectType;
import io.github.jasoncheng7115.zbrsso.lib.nimbus.jose.JWSAlgorithm;
import io.github.jasoncheng7115.zbrsso.lib.nimbus.jose.jwk.JWKSet;
import io.github.jasoncheng7115.zbrsso.lib.nimbus.jose.jwk.source.ImmutableJWKSet;
import io.github.jasoncheng7115.zbrsso.lib.nimbus.jose.proc.BadJOSEException;
import io.github.jasoncheng7115.zbrsso.lib.nimbus.jose.proc.DefaultJOSEObjectTypeVerifier;
import io.github.jasoncheng7115.zbrsso.lib.nimbus.jose.proc.JWSVerificationKeySelector;
import io.github.jasoncheng7115.zbrsso.lib.nimbus.jose.proc.SecurityContext;
import io.github.jasoncheng7115.zbrsso.lib.nimbus.jwt.JWTClaimsSet;
import io.github.jasoncheng7115.zbrsso.lib.nimbus.jwt.proc.BadJWTException;
import io.github.jasoncheng7115.zbrsso.lib.nimbus.jwt.proc.DefaultJWTClaimsVerifier;
import io.github.jasoncheng7115.zbrsso.lib.nimbus.jwt.proc.DefaultJWTProcessor;

/**
 * One identity provider (OpenID Connect, authorization code with PKCE). Signatures are checked by Nimbus JOSE+JWT with a
 * fixed list of algorithms; this class adds what belongs to OpenID Connect: issuer, client, nonce, times.
 */
final class Provider {

    /** Signatures with a public key only: "none" and shared-secret algorithms are never accepted. */
    static final Set<JWSAlgorithm> ALGORITHMS =
            new HashSet<>(Arrays.asList(JWSAlgorithm.RS256, JWSAlgorithm.PS256, JWSAlgorithm.ES256));
    static final int CLOCK_SECONDS = 60;
    /** The provider's answers come to this page, with the mail domain after it. */
    static final String CALLBACK = "callback/";
    /** What has to be in an ID token, and in a logout message. */
    private static final Set<String> LOGIN = new HashSet<>(Arrays.asList("sub", "exp", "iat", "nonce"));
    private static final Set<String> LOGOUT = new HashSet<>(Arrays.asList("iat", "jti", "events"));
    private static final String LOGOUT_EVENT = "http://schemas.openid.net/event/backchannel-logout";
    private static final long LOGOUT_MS = 10 * 60_000L;
    private static final long KEEP_MS = 60 * 60_000L;
    private static final long KEYS_AGAIN_MS = 60_000L;
    private static final long DOWN_MS = 15_000L;
    private static final int MAX_TOKEN = 100_000;
    private static final int MAX_PROVIDERS = 100;
    /** Logins that wait for the provider at the same moment: a slow one must not use up the threads of mailboxd. */
    private static final int MAX_EXCHANGES = 30;
    private static final int WAIT_SECONDS = 12;

    /** The settings are part of the name: changed settings get a new provider. */
    private static final Map<String, Provider> KNOWN = new Bounded<>(MAX_PROVIDERS);

    private final DomainSettings s;
    private final Fetch fetch;
    private final ReentrantLock asking = new ReentrantLock();
    private final Semaphore exchanges = new Semaphore(MAX_EXCHANGES);
    private volatile JSONObject metadata;
    private volatile long metadataAt;
    private volatile JWKSet keys;
    private volatile long keysAt;
    /** Not asked again before this time: while the provider is down, requests must not queue up here. */
    private volatile long downUntil;
    /** Difference of the clocks in seconds at the last answer (theirs minus ours). */
    private volatile long clock;

    /** A login that must not go on. The code says why; it is shown and logged, the token never is. */
    static final class Refused extends Exception {
        private static final long serialVersionUID = 1L;
        final String code;

        Refused(String code, Throwable cause) {
            super(code, cause);
            this.code = code;
        }

        Refused(String code) {
            this(code, null);
        }
    }

    private Provider(DomainSettings s) throws Refused {
        this.s = s;
        try {
            fetch = new Fetch(s.ca);
        } catch (GeneralSecurityException | IOException e) {
            throw new Refused("provider_ca", e);
        }
    }

    static Provider of(DomainSettings s) throws Refused {
        synchronized (KNOWN) {
            String id = s.domain + " " + s.fingerprint();
            Provider p = KNOWN.get(id);
            if (p == null) {
                p = new Provider(s);
                KNOWN.put(id, p);
            }
            return p;
        }
    }

    long clockDifference() {
        return clock;
    }

    /** The provider describes itself at a fixed address below the issuer. */
    JSONObject metadata() throws Refused {
        JSONObject old = metadata;
        if (old != null && System.currentTimeMillis() - metadataAt < KEEP_MS) {
            return old;
        }
        if (!lock(old == null)) {
            return old;   // somebody is asking already; its addresses hardly ever change
        }
        try {
            if (metadata == null || System.currentTimeMillis() - metadataAt >= KEEP_MS) {
                readMetadata();
            }
            return metadata;
        } catch (IOException e) {
            if (metadata != null) {
                return metadata;
            }
            throw new Refused("provider_down", e);
        } finally {
            asking.unlock();
        }
    }

    /**
     * One request at a time goes out for metadata and keys. Others use what is there, or wait as long as one answer may take.
     *
     * @return false: somebody else is asking, and {@code wait} was false
     */
    private boolean lock(boolean wait) throws Refused {
        try {
            if (wait ? asking.tryLock(WAIT_SECONDS, TimeUnit.SECONDS) : asking.tryLock()) {
                return true;
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new Refused("provider_down", e);
        }
        if (wait) {
            throw new Refused("provider_down");
        }
        return false;
    }

    /** Only with the lock. */
    private void readMetadata() throws IOException, Refused {
        try {
            JSONObject m = new JSONObject(ask(s.issuer.replaceAll("/+$", "") + "/.well-known/openid-configuration"));
            if (!s.issuer.equals(m.optString("issuer"))) {
                throw new Refused("provider_issuer");
            }
            for (String k : new String[] {"authorization_endpoint", "token_endpoint", "jwks_uri"}) {
                if (!DomainSettings.httpsAddress(m.optString(k))) {
                    throw new Refused("provider_answer");
                }
            }
            metadataAt = System.currentTimeMillis();
            metadata = m;
        } catch (JSONException e) {
            throw new Refused("provider_answer", e);
        }
    }

    /** For the health check: asks again when the last answer is older than five minutes, and tells when there is none. */
    void check() throws Refused {
        if (metadata != null && System.currentTimeMillis() - metadataAt <= 5 * 60_000L) {
            return;
        }
        lock(true);
        try {
            readMetadata();
        } catch (IOException e) {
            throw new Refused("provider_down", e);
        } finally {
            asking.unlock();
        }
    }

    private String ask(String address) throws IOException, Refused {
        Fetch.Answer a = guarded(() -> fetch.get(address));
        if (a.status != 200) {
            throw new Refused("provider_answer", new IOException("status " + a.status));
        }
        readClock(a.date);
        return a.body;
    }

    private interface Request {
        Fetch.Answer send() throws IOException;
    }

    /** After a failure the provider is left alone for a moment, and requests fail at once. */
    private Fetch.Answer guarded(Request r) throws IOException {
        if (System.currentTimeMillis() < downUntil) {
            throw new IOException("no answer a moment ago");
        }
        try {
            return r.send();
        } catch (IOException e) {
            downUntil = System.currentTimeMillis() + DOWN_MS;
            throw e;
        }
    }

    private void readClock(String date) {
        try {
            if (date != null) {
                clock = Instant.from(DateTimeFormatter.RFC_1123_DATE_TIME.parse(date)).getEpochSecond()
                        - System.currentTimeMillis() / 1000;
            }
        } catch (DateTimeParseException e) {
            clock = 0;
        }
    }

    /** @param again true after an unknown key: the provider may have new ones. At most once a minute. */
    private JWKSet keys(boolean again) throws Refused {
        JWKSet old = keys;
        if (old != null && !keysAreOld(again)) {
            return old;
        }
        if (!lock(old == null || again)) {
            return old;
        }
        try {
            if (keys == null || keysAreOld(again)) {
                keys = JWKSet.parse(ask(metadata().getString("jwks_uri")));
                keysAt = System.currentTimeMillis();
            }
            return keys;
        } catch (ParseException | JSONException e) {
            throw new Refused("provider_answer", e);
        } catch (IOException e) {
            throw new Refused("provider_down", e);
        } finally {
            asking.unlock();
        }
    }

    private boolean keysAreOld(boolean again) {
        return System.currentTimeMillis() - keysAt > (again ? KEYS_AGAIN_MS : KEEP_MS);
    }

    static String callback(DomainSettings s) {
        return s.address(CALLBACK + s.domain);
    }

    /** true when it says that all its answers carry its name (RFC 9207): one without must not be accepted. */
    boolean namesItself() throws Refused {
        return metadata().optBoolean("authorization_response_iss_parameter_supported");
    }

    /** Where the browser goes. */
    String loginAddress(String state, String nonce, String verifier, boolean fresh) throws Refused {
        String to = metadata().optString("authorization_endpoint");
        String q = "response_type=code&client_id=" + enc(s.clientId) + "&redirect_uri=" + enc(callback(s))
                + "&scope=" + enc("openid email profile") + "&state=" + enc(state) + "&nonce=" + enc(nonce)
                + "&code_challenge=" + Rand.sha256(verifier) + "&code_challenge_method=S256"
                + (fresh ? "&prompt=login&max_age=0" : "");
        return to + (to.indexOf('?') < 0 ? "?" : "&") + q;
    }

    /** @return where the browser goes to end the session at the provider, or null when it has no such address. */
    String logoutAddress(String idToken) throws Refused {
        String to = metadata().optString("end_session_endpoint");
        if (!DomainSettings.httpsAddress(to)) {
            return null;
        }
        return to + (to.indexOf('?') < 0 ? "?" : "&") + "client_id=" + enc(s.clientId) + "&post_logout_redirect_uri="
                + enc(s.address("bye")) + (idToken == null ? "" : "&id_token_hint=" + enc(idToken));
    }

    static String enc(String v) {
        return URLEncoder.encode(v, StandardCharsets.UTF_8);
    }

    /** Exchanges the code for a token, server to server. */
    String token(String code, String verifier) throws Refused {
        JSONObject m = metadata();
        String form = "grant_type=authorization_code&code=" + enc(code) + "&redirect_uri=" + enc(callback(s))
                + "&code_verifier=" + enc(verifier);
        String basic = null;
        if (basicAccepted(m.optJSONArray("token_endpoint_auth_methods_supported"))) {
            basic = "Basic " + Base64.getEncoder().encodeToString(
                    (enc(s.clientId) + ":" + enc(s.clientSecret)).getBytes(StandardCharsets.US_ASCII));
        } else {
            form += "&client_id=" + enc(s.clientId) + "&client_secret=" + enc(s.clientSecret);
        }
        if (!exchanges.tryAcquire()) {
            throw new Refused("provider_down", new IOException("too many logins are waiting for the provider"));
        }
        String body = form;
        String authorization = basic;
        try {
            Fetch.Answer a = guarded(() -> fetch.post(m.optString("token_endpoint"), body, authorization));
            readClock(a.date);
            JSONObject o = new JSONObject(a.body);
            if (a.status != 200) {
                String error = o.optString("error").replaceAll("[^a-z_]", "");
                throw new Refused("invalid_client".equals(error) || "unauthorized_client".equals(error) ? "provider_client"
                        : "provider_code", new IOException("token endpoint: " + a.status + " " + error));
            }
            String t = o.optString("id_token");
            if (t.isEmpty() || t.length() > MAX_TOKEN) {
                throw new Refused("provider_answer");
            }
            return t;
        } catch (JSONException e) {
            throw new Refused("provider_answer", e);
        } catch (IOException e) {
            throw new Refused("provider_down", e);
        } finally {
            exchanges.release();
        }
    }

    /** Not listed means "client_secret_basic" (OpenID Connect Discovery). */
    private static boolean basicAccepted(JSONArray methods) {
        if (methods == null) {
            return true;
        }
        for (int i = 0; i < methods.length(); i++) {
            if ("client_secret_basic".equals(methods.optString(i))) {
                return true;
            }
        }
        return false;
    }

    /** @return the claims of a token that is genuine, for us, for this login, and still valid. */
    JWTClaimsSet verify(String idToken, String nonce) throws Refused {
        JWTClaimsSet c;
        try {
            c = verify(idToken, keys(false), LOGIN);
        } catch (UnknownKey e) {
            try {
                c = verify(idToken, keys(true), LOGIN);
            } catch (UnknownKey again) {
                throw new Refused("token_signature", again);
            }
        }
        try {
            List<String> aud = c.getAudience();
            String azp = c.getStringClaim("azp");
            if (azp != null && !azp.equals(s.clientId) || aud.size() > 1 && azp == null) {
                throw new Refused("token_client");
            }
            if (!Rand.same(nonce, c.getStringClaim("nonce"))) {
                throw new Refused("token_nonce");
            }
            Date iat = c.getIssueTime();
            if (iat == null || iat.getTime() > System.currentTimeMillis() + CLOCK_SECONDS * 1000L) {
                throw new Refused("token_time");
            }
        } catch (ParseException e) {
            throw new Refused("token_content", e);
        }
        return c;
    }

    /** @return the claims of a genuine logout message for us (OpenID Connect Back-Channel Logout 1.0, 2.6). */
    JWTClaimsSet verifyLogout(String token) throws Refused {
        JWTClaimsSet c;
        try {
            c = verify(token, keys(false), LOGOUT);
        } catch (UnknownKey e) {
            try {
                c = verify(token, keys(true), LOGOUT);
            } catch (UnknownKey again) {
                throw new Refused("token_signature", again);
            }
        }
        long now = System.currentTimeMillis();
        long at = c.getIssueTime().getTime();
        Object events = c.getClaim("events");
        if (at > now + CLOCK_SECONDS * 1000L || at < now - LOGOUT_MS) {
            throw new Refused("token_time");
        }
        if (!(events instanceof Map) || !(((Map<?, ?>) events).get(LOGOUT_EVENT) instanceof Map) || c.getClaim("nonce") != null
                || c.getSubject() == null && c.getClaim("sid") == null || c.getJWTID().isEmpty()) {
            throw new Refused("token_content");
        }
        return c;
    }

    private static final class UnknownKey extends Exception {
        private static final long serialVersionUID = 1L;

        UnknownKey(Throwable cause) {
            super(cause);
        }
    }

    private JWTClaimsSet verify(String token, JWKSet with, Set<String> required) throws Refused, UnknownKey {
        DefaultJWTProcessor<SecurityContext> p = new DefaultJWTProcessor<>();
        p.setJWSKeySelector(new JWSVerificationKeySelector<>(ALGORITHMS, new ImmutableJWKSet<>(with)));
        p.setJWEKeySelector(null);
        DefaultJWTClaimsVerifier<SecurityContext> v = new DefaultJWTClaimsVerifier<>(s.clientId,
                new JWTClaimsSet.Builder().issuer(s.issuer).build(), required);
        if (required == LOGOUT) {
            p.setJWSTypeVerifier(new DefaultJOSEObjectTypeVerifier<>(new JOSEObjectType("logout+jwt"), JOSEObjectType.JWT, null));
        }
        v.setMaxClockSkew(CLOCK_SECONDS);
        p.setJWTClaimsSetVerifier(v);
        try {
            return p.process(token, null);
        } catch (BadJWTException e) {
            throw new Refused(String.valueOf(e.getMessage()).contains("xpired") ? "token_time" : "token_content", e);
        } catch (BadJOSEException e) {   // no key fits, or the signature is wrong
            throw new UnknownKey(e);
        } catch (ParseException | JOSEException e) {
            throw new Refused("token_content", e);
        }
    }
}
