package io.github.jasoncheng7115.zbrdir;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.Signature;
import java.security.interfaces.ECPublicKey;
import java.security.spec.X509EncodedKeySpec;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;

import javax.servlet.ServletException;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;

import org.json.JSONArray;
import org.json.JSONObject;

import com.zimbra.cs.extension.ExtensionHttpHandler;

/**
 * POST /service/extension/jt-zbr-dir-import   (the AD export tool, SPEC 3.1.1)
 *
 * Every request must come from an address in the settings' import_allow list (no list = closed) over HTTPS, and is
 * signed with ECDSA P-256 over the same signing string as the gateway protocol (PROTOCOL.md 2), path
 * /service/extension/jt-zbr-dir-import.
 *
 *   kind enroll       {"code", "name", "host", "pubkey": base64 SPKI}  one-time code from the admin console (15 min,
 *                     single use); the request is signed with the new key itself (proof of possession). At most 5
 *                     attempts per source address per 10 minutes.
 *   kind ad_snapshot  {"version": 1, "exporter", "generated", "ous": [{id, name, parent}], "people": [{id, ou, mail,
 *                     attrs}]}  signed with an enrolled key; strictly increasing seq, time within 10 minutes;
 *                     a drop of more than drop_pct people against the last import is refused (safety valve).
 */
public class ImportHandler extends ExtensionHttpHandler {

    static final String PATH = "/service/extension/jt-zbr-dir-import";
    static final Path EXPORTERS = Util.DIR.resolve("exporters.json");
    static final Path AD_DIR = Util.DIR.resolve("ad");
    static final int MAX_WIRE = 32 << 20;
    static final int MAX_PLAIN = 64 << 20;
    /** Shortest time between two imports of one exporter (its timer runs every 30 minutes). */
    static final long MIN_IMPORT_GAP_MS = 5 * 60_000L;

    static final int MAX_OUS = 20000;
    static final int MAX_PEOPLE = 100000;
    /** Most JSON values (commas and colons) a valid snapshot can need. */
    static final int MAX_JSON_SEPARATORS = MAX_PEOPLE * 36 + MAX_OUS * 6 + 64;
    static final Pattern HEX32 = Pattern.compile("^[0-9a-f]{32}$");
    static final Pattern KEYID = Pattern.compile("^[0-9a-f]{16}$");
    static final Pattern NAME = Pattern.compile("^[A-Za-z0-9._-]{1,64}$");
    static final Pattern CODE = Pattern.compile("^[A-Za-z0-9-]{16,64}$");
    static final Set<String> AD_ATTRS = new HashSet<>(Directory.SOURCE.keySet());

    private final Map<String, List<Long>> enrollTries = new ConcurrentHashMap<>();

    @Override
    public String getPath() {
        return "/" + JtZbrDirExtension.NAME + "-import";
    }

    @Override
    public void doGet(HttpServletRequest req, HttpServletResponse resp) throws IOException, ServletException {
        Util.send(resp, 405, Util.err("method"));
    }

    private static final java.util.concurrent.atomic.AtomicBoolean BUSY = new java.util.concurrent.atomic.AtomicBoolean();
    private static final Map<String, Long> refusedLogged = new ConcurrentHashMap<>();
    static final int MAX_ENROLL = 8192;

    /** Logs a refusal at most once per source and minute (refusals cost nothing to send). */
    private static void refused(String reason, String sev, String ip, String... kv) {
        refused(DeniedLog.IMPORT, reason, sev, ip, kv);
    }

    private static void refused(int cls, String reason, String sev, String ip, String... kv) {
        Stats.inc("import_refused", 1);
        if (!DeniedLog.due(ip, cls)) {
            if ("crit".equals(sev)) {
                Audit.seen("import_refused", sev); // not logged again this minute, but still on the dashboard
            }
            return; // logged at most once a minute per source network
        }
        String[] all = new String[kv.length + 4];
        all[0] = "reason";
        all[1] = reason;
        all[2] = "ip";
        all[3] = ip;
        System.arraycopy(kv, 0, all, 4, kv.length);
        Audit.local("import_refused", sev, all);
    }

    @Override
    public void doPost(HttpServletRequest req, HttpServletResponse resp) throws IOException, ServletException {
        // The real TCP peer: getRemoteAddr() can be set by the client in Zimbra's Jetty ("bogus" header).
        String strict = Util.peerIpStrict(req);
        String ip = Util.logSafe(strict == null ? String.valueOf(req.getRemoteAddr()) : strict);
        Settings st = Settings.get();
        boolean proxied = strict == null; // cannot tell the real peer: closed
        for (String h : new String[] { "bogus", "X-Forwarded-For", "X-Real-IP", "Forwarded", "X-Originating-IP", "X-Forwarded-Proto",
            "X-Forwarded-Host", "X-Forwarded-Port", "X-Forwarded-Server", "X-Proxied-Https", "Proxy-auth-cert", "Proxy-ssl-id" }) {
            proxied |= req.getHeader(h) != null; // Jetty's ForwardedRequestCustomizer would act on these
        }
        // TLS decided by the connection (the mailbox SSL port), not by isSecure(), which headers can change.
        boolean tls = false;
        try {
            tls = req.getLocalPort() == com.zimbra.cs.account.Provisioning.getInstance().getLocalServer()
                .getIntAttr(com.zimbra.cs.account.Provisioning.A_zimbraMailSSLPort, 8443);
        } catch (Exception e) {
            tls = false;
        }
        boolean viaProxy = false;
        try {
            com.zimbra.common.util.RemoteIP.TrustedIPs t = com.zimbra.cs.servlet.ZimbraServlet.getTrustedIPs();
            viaProxy = t != null && Util.trusted(t, ip);
        } catch (Throwable e) {
            viaProxy = false;
        }
        // Direct connections from the listed addresses only: never through a proxy, never from this host itself.
        if (!tls || proxied || viaProxy || ip.startsWith("127.") || "::1".equals(ip) || "0:0:0:0:0:0:0:1".equals(ip)
            || !Cidr.anyContains(st.importAllow(), ip)) {
            refused(DeniedLog.ANON, !tls ? "not_https" : proxied || viaProxy ? "proxied" : "source_not_allowed", "warning", ip);
            Util.send(resp, 403, Util.err("forbidden"));
            return;
        }
        if (!Sync.isPushServer()) {
            Util.send(resp, 503, Util.err("not_push_server"));
            return;
        }
        if ("ad_snapshot".equals(req.getHeader("X-JtDir-Kind"))) {
            String kid = String.valueOf(req.getHeader("X-JtDir-Key"));
            JSONObject ex = KEYID.matcher(kid).matches() ? exporters().optJSONObject("exporters").optJSONObject(kid) : null;
            if (ex == null || ex.optBoolean("revoked")) { // before the slot is taken and the body read
                refused("unknown_exporter", "crit", ip);
                Util.send(resp, 403, Util.err("unknown_exporter"));
                return;
            }
        }
        if (!BUSY.compareAndSet(false, true)) { // one import or enrolment at a time
            Util.send(resp, 429, Util.err("busy"));
            return;
        }
        try {
            handle(req, resp, ip, st);
        } finally {
            BUSY.set(false);
        }
    }

    private void handle(HttpServletRequest req, HttpServletResponse resp, String ip, Settings st) throws IOException {
        String kind = String.valueOf(req.getHeader("X-JtDir-Kind"));
        long seq;
        long ts;
        byte[] sig;
        String keyId = String.valueOf(req.getHeader("X-JtDir-Key"));
        try {
            if (!"1".equals(req.getHeader("X-JtDir-Proto"))) {
                throw new IllegalArgumentException("proto");
            }
            seq = Long.parseLong(String.valueOf(req.getHeader("X-JtDir-Seq")));
            ts = Long.parseLong(String.valueOf(req.getHeader("X-JtDir-Time")));
            String s = String.valueOf(req.getHeader("X-JtDir-Sig"));
            if (s.length() > 200 || seq <= 0 || seq > System.currentTimeMillis() + 86_400_000L || !KEYID.matcher(keyId).matches()) {
                throw new IllegalArgumentException("header");
            }
            sig = Base64.getDecoder().decode(s);
        } catch (RuntimeException e) { // NumberFormat, IllegalArgument (Base64), and the checks above
            refused("bad_header", "warning", ip);
            Util.send(resp, 400, Util.err("bad_header"));
            return;
        }
        boolean enroll = "enroll".equals(kind);
        if (!enroll && !"ad_snapshot".equals(kind)) {
            Util.send(resp, 400, Util.err("bad_kind"));
            return;
        }
        if (enroll && !enrollRateOk(ip)) {
            refused("enroll_rate", "warning", ip);
            Util.send(resp, 429, Util.err("rate"));
            return;
        }
        int maxWire = enroll ? MAX_ENROLL : MAX_WIRE;
        if (req.getContentLengthLong() > maxWire) {
            Util.send(resp, 413, Util.err("too_large"));
            return;
        }
        byte[] wire = readWithDeadline(req.getInputStream(), maxWire, 60_000L);
        if (wire == null) {
            Util.send(resp, 413, Util.err("too_large"));
            return;
        }
        long now = System.currentTimeMillis() / 1000;
        if (Math.abs(now - ts) > 600) {
            refused("bad_time", "crit", ip);
            Util.send(resp, 403, Util.err("bad_time"));
            return;
        }
        byte[] signed = Gateway.signingString(PATH, kind, seq, ts, wire).getBytes(StandardCharsets.UTF_8);
        try {
            synchronized (ImportHandler.class) {
                if (enroll) {
                    JSONObject body = parse(req, wire, MAX_ENROLL);
                    if (body == null) {
                        Util.send(resp, 400, Util.err("bad_payload"));
                        return;
                    }
                    enroll(ip, keyId, seq, signed, sig, body, resp);
                    return;
                }
                // Snapshot: the signature is checked on the raw bytes before anything is decompressed or parsed.
                JSONObject all = exporters();
                JSONObject ex = all.getJSONObject("exporters").optJSONObject(keyId);
                if (ex == null || ex.optBoolean("revoked")) {
                    refused("unknown_exporter", "crit", ip, "key", keyId);
                    Util.send(resp, 403, Util.err("unknown_exporter"));
                    return;
                }
                if (!verify(ecKey(ex.getString("pubkey")), signed, sig)) {
                    refused("bad_signature", "crit", ip, "exporter", ex.optString("name"));
                    Util.send(resp, 403, Util.err("bad_signature"));
                    return;
                }
                // The gap counts from the last signed attempt, successful or not.
                if (System.currentTimeMillis() - Math.max(ex.optLong("last_import"), ex.optLong("last_attempt")) < MIN_IMPORT_GAP_MS) {
                    Util.send(resp, 429, Util.err("too_soon"));
                    return;
                }
                if (seq <= ex.optLong("last_seq")) {
                    refused("bad_seq", "crit", ip, "exporter", ex.optString("name"));
                    Util.send(resp, 409, Util.err("bad_seq"));
                    return;
                }
                ex.put("last_seq", seq); // consumed once the signature is valid
                ex.put("last_attempt", System.currentTimeMillis());
                Util.writeJson(EXPORTERS, all);
            }
            // Decompressed and parsed outside the lock (one import at a time already: the BUSY slot), so a large
            // import never holds up the readers of the exporter list (alerts, the directory build, revocations).
            JSONObject body = parse(req, wire, MAX_PLAIN);
            if (body == null) {
                Util.send(resp, 400, Util.err("bad_payload"));
                return;
            }
            synchronized (ImportHandler.class) {
                JSONObject all = exporters();
                JSONObject ex = all.getJSONObject("exporters").optJSONObject(keyId);
                if (ex == null || ex.optBoolean("revoked") || ex.optLong("last_seq") != seq) {
                    Util.send(resp, 409, Util.err("superseded")); // revoked or used again meanwhile
                    return;
                }
                snapshot(st, ip, keyId, all, ex, body, resp);
            }
        } catch (Exception e) {
            com.zimbra.common.util.ZimbraLog.extensions.warn("%s: import failed: %s", JtZbrDirExtension.NAME, e.toString());
            Util.send(resp, 500, Util.err("internal"));
        }
    }

    /** Most JSON objects and arrays a valid snapshot can hold (people, OUs, attribute lists): checked before parsing. */
    static final int MAX_JSON_CONTAINERS = MAX_PEOPLE * 13 + MAX_OUS + 16;

    /** Reads at most max bytes within deadlineMs (a slow sender cannot hold the import slot); null when too long. */
    static byte[] readWithDeadline(java.io.InputStream in, int max, long deadlineMs) throws IOException {
        long end = System.currentTimeMillis() + deadlineMs;
        java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        int n;
        while ((n = in.read(buf, 0, Math.min(buf.length, max + 1 - bos.size()))) > 0) {
            bos.write(buf, 0, n);
            if (bos.size() > max) {
                return null;
            }
            if (System.currentTimeMillis() > end) {
                throw new IOException("request body too slow");
            }
        }
        return bos.toByteArray();
    }

    private static JSONObject parse(HttpServletRequest req, byte[] wire, int maxPlain) {
        try {
            byte[] plain = "gzip".equals(req.getHeader("Content-Encoding")) ? gunzip(wire, maxPlain) : wire;
            if (plain.length > maxPlain) {
                return null;
            }
            int containers = 0;
            int separators = 0;
            for (byte x : plain) { // counts inside strings too: only ever too strict, never too loose
                if (x == '{' || x == '[') {
                    if (++containers > MAX_JSON_CONTAINERS) {
                        return null; // e.g. a gzip of "[],[],..." that would take a gigabyte of objects
                    }
                } else if (x == ',' || x == ':') {
                    if (++separators > MAX_JSON_SEPARATORS) {
                        return null; // e.g. millions of tiny values in one array
                    }
                }
            }
            String txt = new String(plain, StandardCharsets.UTF_8);
            if (!Util.depthOk(txt, Util.MAX_JSON_DEPTH)) {
                return null; // nested too deeply: refused like any other malformed import
            }
            return new JSONObject(txt);
        } catch (Exception | StackOverflowError e) {
            return null;
        }
    }

    private boolean enrollRateOk(String ip) {
        long now = System.currentTimeMillis();
        if (enrollTries.size() > 10000) {
            enrollTries.clear();
        }
        List<Long> l = enrollTries.computeIfAbsent(ip, k -> new ArrayList<>());
        synchronized (l) {
            l.removeIf(t -> now - t > 600_000L);
            if (l.size() >= 5) {
                return false;
            }
            l.add(now);
            return true;
        }
    }

    static byte[] gunzip(byte[] b, int max) throws IOException {
        try (GZIPInputStream in = new GZIPInputStream(new ByteArrayInputStream(b))) {
            byte[] out = Util.readLimited(in, max);
            if (out == null) {
                throw new IOException("too large");
            }
            return out;
        }
    }

    private static final java.math.BigInteger P256_P = new java.math.BigInteger("ffffffff00000001000000000000000000000000ffffffffffffffffffffffff", 16);
    private static final java.math.BigInteger P256_N = new java.math.BigInteger("ffffffff00000000ffffffffffffffffbce6faada7179e84f3b9cac2fc632551", 16);

    /** An exporter public key: exactly NIST P-256 (secp256r1), not just any 256-bit curve. */
    static PublicKey ecKey(String b64) throws Exception {
        byte[] der = Base64.getDecoder().decode(b64);
        if (der.length > 200) {
            throw new IllegalArgumentException("key");
        }
        PublicKey k = KeyFactory.getInstance("EC").generatePublic(new X509EncodedKeySpec(der));
        if (!(k instanceof ECPublicKey)) {
            throw new IllegalArgumentException("not EC");
        }
        java.security.spec.ECParameterSpec p = ((ECPublicKey) k).getParams();
        if (!(p.getCurve().getField() instanceof java.security.spec.ECFieldFp)
            || !((java.security.spec.ECFieldFp) p.getCurve().getField()).getP().equals(P256_P) || !p.getOrder().equals(P256_N)) {
            throw new IllegalArgumentException("not P-256");
        }
        return k;
    }

    /** ECDSA P-256 over SHA-256: DER (Go, Java) or the raw r||s form .NET's CNG produces (PowerShell version). */
    static boolean verify(PublicKey k, byte[] msg, byte[] sig) {
        String alg = sig.length == 64 ? "SHA256withECDSAinP1363Format" : "SHA256withECDSA";
        try {
            Signature v = Signature.getInstance(alg);
            v.initVerify(k);
            v.update(msg);
            return v.verify(sig);
        } catch (Exception e) {
            return false;
        }
    }

    static synchronized JSONObject exporters() {
        JSONObject j;
        try {
            j = Util.readJsonStrict(EXPORTERS); // a read failure throws: never an empty list written back over it
        } catch (java.io.IOException e) {
            throw new IllegalStateException("exporters.json cannot be read now", e);
        }
        try {
            if (j == null) {
                j = new JSONObject();
            }
            if (j.optJSONObject("exporters") == null) {
                j.put("exporters", new JSONObject());
            }
            return j;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * One-time enrolment code (admin console): returns the code, stores only its hash and the domains the new exporter
     * may publish (an exporter can never publish addresses of other domains, SPEC 6.2 tenant isolation).
     */
    static String newCode(String admin, String ip, JSONArray domains) throws Exception {
        Settings st = Settings.get();
        Set<String> ok = new HashSet<>(st.domains());
        ok.addAll(st.extraMailDomains());
        JSONArray d = new JSONArray();
        for (int i = 0; domains != null && i < domains.length(); i++) {
            String x = domains.optString(i).toLowerCase(Locale.ROOT);
            if (!ok.contains(x)) {
                throw new IllegalArgumentException("domains");
            }
            d.put(x);
        }
        if (d.length() == 0) {
            throw new IllegalArgumentException("domains");
        }
        StringBuilder sb = new StringBuilder();
        String abc = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
        for (int i = 0; i < 20; i++) {
            if (i > 0 && i % 5 == 0) {
                sb.append('-');
            }
            sb.append(abc.charAt(Util.RNG.nextInt(abc.length())));
        }
        String code = sb.toString();
        State.put("enroll_code", new JSONObject().put("hash", Util.hex(Util.sha256(code.getBytes(StandardCharsets.US_ASCII))))
            .put("expires", System.currentTimeMillis() + 15 * 60_000L).put("by", admin).put("domains", d));
        Audit.local("exporter_code_created", "notice", "admin", admin, "ip", ip, "domains", Util.logSafe(d.join(","), 2000));
        return code;
    }

    private void enroll(String ip, String keyId, long seq, byte[] signed, byte[] sig, JSONObject b, HttpServletResponse resp)
        throws Exception {
        String code = b.optString("code", "");
        String name = b.optString("name", "");
        String host = Util.clean(b.optString("host", ""), 64);
        if (!NAME.matcher(name).matches()) {
            Util.send(resp, 400, Util.err("bad_name")); // checked before the code is used
            return;
        }
        PublicKey k;
        try {
            k = ecKey(b.optString("pubkey", ""));
        } catch (Exception e) {
            Util.send(resp, 400, Util.err("bad_key"));
            return;
        }
        String kid = Util.hex(Util.sha256(k.getEncoded())).substring(0, 16);
        if (!kid.equals(keyId) || !verify(k, signed, sig)) {
            refused("enroll_bad_signature", "crit", ip);
            Util.send(resp, 403, Util.err("bad_signature"));
            return;
        }
        JSONObject ec = State.getObject("enroll_code");
        boolean codeOk = ec != null && CODE.matcher(code).matches() && System.currentTimeMillis() < ec.optLong("expires")
            && Util.constantEq(Util.hex(Util.sha256(code.getBytes(StandardCharsets.US_ASCII))).getBytes(StandardCharsets.US_ASCII),
                ec.optString("hash").getBytes(StandardCharsets.US_ASCII));
        if (!codeOk) {
            if (DeniedLog.due(ip, DeniedLog.IMPORT)) {
                Audit.local("exporter_enroll_failed", "crit", "reason", "bad_code", "ip", ip, "name", name);
            } else {
                Audit.seen("exporter_enroll_failed", "crit");
            }
            Util.send(resp, 403, Util.err("bad_code"));
            return;
        }
        JSONObject all = exporters();
        JSONObject ex = all.getJSONObject("exporters");
        JSONObject cur = ex.optJSONObject(kid);
        if (cur != null) { // enrolled, or revoked: a revoked key never comes back (a new key must be made)
            Util.send(resp, 409, Util.err(cur.optBoolean("revoked") ? "key_revoked" : "already_enrolled"));
            return;
        }
        State.remove("enroll_code"); // single use
        ex.put(kid, new JSONObject().put("name", name).put("host", host).put("pubkey", Base64.getEncoder().encodeToString(k.getEncoded()))
            .put("enrolled", System.currentTimeMillis()).put("ip", ip).put("last_seq", seq).put("revoked", false)
            .put("domains", ec.optJSONArray("domains") == null ? new JSONArray() : ec.getJSONArray("domains")));
        Util.writeJson(EXPORTERS, all);
        Audit.local("exporter_enrolled", "notice", "name", name, "host", host, "ip", ip, "key", kid);
        Util.send(resp, 200, new JSONObject().put("ok", true).put("key", kid));
    }

    private void snapshot(Settings st, String ip, String keyId, JSONObject all, JSONObject ex, JSONObject b, HttpServletResponse resp)
        throws Exception {
        JSONObject out = new JSONObject();
        List<String> problems = new ArrayList<>();
        Set<String> domains = new HashSet<>(Settings.strings(ex.optJSONArray("domains")));
        int rejected = validate(st, domains, b, out, problems);
        if (out.length() == 0) {
            if (DeniedLog.due("ad|" + keyId, DeniedLog.IMPORT)) {
                Audit.local("ad_import_refused", "warning", "exporter", ex.optString("name"), "reason", String.join(",", problems));
            }
            Util.send(resp, 422, new JSONObject().put("error", "bad_payload").put("detail", problems.isEmpty() ? "" : problems.get(0)));
            return;
        }
        int n = out.getJSONArray("people").length();
        long prev = ex.optLong("last_people", 0);
        int drop = st.safety().getInt("drop_pct");
        JSONObject hold = State.getObject("ad_hold");
        // An accepted hold lets through one import of that exporter that is not smaller than what was reviewed.
        boolean accept = hold != null && keyId.equals(hold.optString("key")) && hold.optBoolean("accepted") && n >= hold.optLong("to");
        if (prev > 0 && n * 100L < prev * (100 - drop) && !accept) {
            if (DeniedLog.due("advalve|" + keyId, DeniedLog.IMPORT)) {
                Audit.local("ad_safety_valve", "crit", "exporter", ex.optString("name"), "from", String.valueOf(prev), "to", String.valueOf(n));
            } else {
                Audit.seen("ad_safety_valve", "crit");
            }
            // One hold at a time: another exporter's hold is kept (it is the one the administrator may be looking at),
            // and the same exporter's unchanged hold keeps its time (an accept in progress stays valid).
            // Another exporter's hold is replaced only when that exporter is revoked or gone, or the hold was left
            // unanswered for a day (an exporter cannot keep everyone else's large changes blocked).
            JSONObject other = hold == null ? null : exporters().optJSONObject("exporters").optJSONObject(hold.optString("key"));
            boolean stale = hold != null && !keyId.equals(hold.optString("key")) && (other == null || other.optBoolean("revoked")
                || System.currentTimeMillis() - Math.max(hold.optLong("first_at", hold.optLong("at")), hold.optLong("accepted_at"))
                    > 86_400_000L);
            if (hold == null || stale || keyId.equals(hold.optString("key")) && (hold.optLong("from") != prev || hold.optLong("to") != n)) {
                // first_at stays while the same exporter's numbers change, so it cannot keep its hold young for ever.
                long first = hold != null && keyId.equals(hold.optString("key")) ? hold.optLong("first_at", hold.optLong("at"))
                    : System.currentTimeMillis();
                State.put("ad_hold", new JSONObject().put("key", keyId).put("exporter", ex.optString("name")).put("from", prev).put("to", n)
                    .put("at", System.currentTimeMillis()).put("first_at", first));
            }
            Util.send(resp, 409, Util.err("safety_valve"));
            return;
        }
        if (hold != null && keyId.equals(hold.optString("key"))) {
            State.remove("ad_hold"); // only this exporter's hold
        }
        Util.ensureDir(AD_DIR);
        Util.writeJson(adFile(keyId), out.put("exporter", ex.optString("name")).put("received", System.currentTimeMillis()));
        ex.put("last_import", System.currentTimeMillis());
        ex.put("last_people", n);
        ex.put("last_ous", out.getJSONArray("ous").length());
        ex.put("last_ip", ip);
        Util.writeJson(EXPORTERS, all);
        Stats.inc("ad_import", 1);
        Audit.local("ad_import", "info", "exporter", ex.optString("name"), "people", String.valueOf(n), "ous",
            String.valueOf(out.getJSONArray("ous").length()), "rejected", String.valueOf(rejected), "ip", ip);
        if (rejected > 0) {
            Audit.local("data_rejected", "warning", "source", "ad", "count", String.valueOf(rejected), "first",
                problems.isEmpty() ? "" : problems.get(0));
        }
        Sync.kick();
        Util.send(resp, 200, new JSONObject().put("ok", true).put("people", n).put("ous", out.getJSONArray("ous").length())
            .put("rejected", rejected));
    }

    /** Lets the next import of the exporter whose import is held through (admin, after checking the drop). */
    static synchronized boolean acceptHold(String admin, String ip, String key, long at) throws Exception {
        JSONObject hold = State.getObject("ad_hold");
        // Only the hold the administrator looked at (same exporter and time).
        if (hold == null || !hold.optString("key").equals(key) || hold.optLong("at") != at) {
            return false;
        }
        State.put("ad_hold", hold.put("accepted", true).put("accepted_at", System.currentTimeMillis()));
        Audit.local("admin_ad_accept_once", "notice", "admin", admin, "ip", ip, "exporter", hold.optString("exporter"),
            "from", String.valueOf(hold.optLong("from")), "to", String.valueOf(hold.optLong("to")));
        return true;
    }

    /**
     * Checks an AD snapshot and copies the accepted parts into out. Only a structure that cannot be read refuses the
     * import (out left empty); single bad OUs and people are dropped and counted, so one odd record in AD never stops
     * the updates. People outside the exporter's domains are dropped.
     */
    static int validate(Settings st, Set<String> exporterDomains, JSONObject b, JSONObject out, List<String> problems) throws Exception {
        if (b.optInt("version") != 1) {
            problems.add("version");
            return 0;
        }
        JSONArray ous = b.optJSONArray("ous");
        JSONArray people = b.optJSONArray("people");
        if (ous == null || people == null || ous.length() > MAX_OUS || people.length() > MAX_PEOPLE) {
            problems.add("size");
            return 0;
        }
        int rejected = 0;
        Map<String, String> parent = new HashMap<>();
        Map<String, String> names = new HashMap<>();
        for (int i = 0; i < ous.length(); i++) {
            JSONObject o = ous.optJSONObject(i);
            String id = o == null ? "" : o.optString("id");
            String par = o == null ? "" : o.optString("parent", "");
            if (!HEX32.matcher(id).matches() || parent.containsKey(id) || !(par.isEmpty() || HEX32.matcher(par).matches())) {
                rejected++;
                continue;
            }
            String name = Util.clean(o.optString("name"), 64);
            parent.put(id, par);
            names.put(id, name.isEmpty() ? "-" : name);
        }
        // Parents must exist and form no cycle within 16 levels; otherwise the OU hangs at the top.
        for (String id : new ArrayList<>(parent.keySet())) {
            String cur = id;
            int depth = 0;
            boolean bad = false;
            while (!parent.get(cur).isEmpty()) {
                cur = parent.get(cur);
                if (!parent.containsKey(cur) || ++depth > 16) {
                    bad = true;
                    break;
                }
            }
            if (bad) {
                parent.put(id, "");
                problems.add("ou tree " + id.substring(0, 8));
            }
        }
        JSONArray outOus = new JSONArray();
        for (Map.Entry<String, String> e : parent.entrySet()) {
            outOus.put(new JSONObject().put("id", e.getKey()).put("name", names.get(e.getKey())).put("parent", e.getValue()));
        }
        Set<String> okDomains = new HashSet<>(st.domains());
        okDomains.addAll(st.extraMailDomains());
        JSONArray outPeople = new JSONArray();
        Set<String> ids = new HashSet<>();
        Set<String> mails = new HashSet<>();
        for (int i = 0; i < people.length(); i++) {
            JSONObject p = people.optJSONObject(i);
            String id = p == null ? "" : p.optString("id");
            String ou = p == null ? "" : p.optString("ou");
            String mail = p == null ? "" : p.optString("mail").toLowerCase(Locale.ROOT);
            String dom = mail.indexOf('@') > 0 ? mail.substring(mail.indexOf('@') + 1) : "";
            String why = !HEX32.matcher(id).matches() || !ids.add(id) ? "bad_id"
                : !parent.containsKey(ou) ? "bad_ou"
                : !Directory.validMail(mail) ? "bad_mail"
                : !okDomains.contains(dom) ? "foreign_mail"
                : !exporterDomains.contains(dom) ? "not_exporter_domain"
                : !mails.add(mail) ? "duplicate_mail" : null;
            if (why != null) {
                rejected++;
                if (problems.size() < 20) {
                    problems.add(Util.logSafe(mail.isEmpty() ? id : mail) + ": " + why);
                }
                continue;
            }
            JSONObject attrs = new JSONObject();
            JSONObject in = p.optJSONObject("attrs");
            if (in != null) {
                for (Iterator<?> it = in.keys(); it.hasNext();) {
                    String k = String.valueOf(it.next());
                    JSONArray vs = in.optJSONArray(k);
                    if (!AD_ATTRS.contains(k) || vs == null) {
                        continue;
                    }
                    JSONArray clean = new JSONArray();
                    for (int j = 0; j < vs.length() && clean.length() < 8; j++) {
                        String v = Util.clean(vs.optString(j), Directory.MAX_VALUE);
                        if (!v.isEmpty()) {
                            clean.put(v);
                        }
                    }
                    if (clean.length() > 0) {
                        attrs.put(k, clean);
                    }
                }
            }
            outPeople.put(new JSONObject().put("id", id).put("ou", ou).put("mail", mail).put("attrs", attrs));
        }
        out.put("ous", outOus).put("people", outPeople);
        return rejected;
    }

    /** The stored export of one exporter: AD_DIR/<key id>.json, the key id checked (16 hex digits) and the path kept
     *  inside AD_DIR (Util.safeChild). Throws for any other value. */
    static Path adFile(String keyId) throws java.io.IOException {
        if (keyId == null || !KEYID.matcher(keyId).matches()) {
            throw new java.io.IOException("bad exporter key id");
        }
        return Util.safeChild(AD_DIR, keyId + ".json");
    }

    /** Accepted AD data of all enrolled, non-revoked exporters. */
    static List<JSONObject> adData() {
        List<JSONObject> out = new ArrayList<>();
        JSONObject ex = exporters().optJSONObject("exporters");
        if (ex == null) {
            return out;
        }
        java.util.TreeSet<String> keys = new java.util.TreeSet<>(); // a fixed order
        for (Iterator<?> it = ex.keys(); it.hasNext();) {
            keys.add(String.valueOf(it.next()));
        }
        for (String k : keys) {
            JSONObject e = ex.optJSONObject(k);
            if (e == null || e.optBoolean("revoked") || !KEYID.matcher(k).matches()) {
                continue;
            }
            JSONObject d;
            try {
                d = Util.readJsonStrict(adFile(k)); // a read failure is not "no people"
            } catch (java.io.IOException re) {
                throw new IllegalStateException("AD data of " + k + " cannot be read: " + re.getMessage(), re);
            }
            if (d != null) {
                try {
                    out.add(d.put("_exporter", k)); // (in memory only) ids are kept apart per exporter
                } catch (Exception je) {
                    // cannot happen for a string key
                }
            }
        }
        return out;
    }

    /** Revokes an exporter: its key stops working and its data leaves the directory at the next push. */
    static boolean revoke(String keyId, String admin, String ip) throws Exception {
        synchronized (ImportHandler.class) {
            JSONObject all = exporters();
            JSONObject e = all.getJSONObject("exporters").optJSONObject(keyId);
            if (e == null || e.optBoolean("revoked")) {
                return false;
            }
            e.put("revoked", true).put("revoked_at", System.currentTimeMillis()).put("revoked_by", admin);
            Util.writeJson(EXPORTERS, all);
            Files.deleteIfExists(adFile(keyId));
            try {
                JSONObject hold = State.getObject("ad_hold");
                if (hold != null && keyId.equals(hold.optString("key"))) {
                    State.remove("ad_hold"); // a revoked exporter's hold blocks nobody
                }
            } catch (RuntimeException se) {
                // state unreadable now: the revocation itself is written; the hold is dropped on a later revoke or confirm
            }
            Audit.local("exporter_revoked", "notice", "admin", admin, "ip", ip, "name", e.optString("name"), "key", keyId);
            Sync.kick();
            return true;
        }
    }
}
