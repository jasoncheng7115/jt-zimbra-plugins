package io.github.jasoncheng7115.zbrdir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.bouncycastle.crypto.generators.Argon2BytesGenerator;
import org.bouncycastle.crypto.params.Argon2Parameters;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Address-book passwords (SPEC 7, 8.1.1): /opt/zimbra/conf/jt-zbr-dir/credentials.json (0600). Only salted hashes are
 * stored; a generated password exists in clear only in the one API response that shows it.
 *
 * Generated passwords (24 random characters, about 140 bits) use SHA-256 with a salt: their entropy makes a slow hash
 * unnecessary. Passwords chosen by the user use Argon2id (m = 64 MiB, t = 3, p = 1).
 */
final class Creds {

    static final Path PATH = Util.DIR.resolve("credentials.json");
    static final String ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789";
    static final int GEN_LEN = 24;
    static final int ARGON_M = 64 * 1024;
    static final int ARGON_T = 3;
    static final int ARGON_P = 1;
    static final int MAX_DEVICE = 40;
    static final int KEEP_REVOKED = 2000;

    private static JSONObject db;

    private Creds() {
    }

    /** Since when credentials.json cannot be read (0 = fine). */
    static volatile long unreadableSince;
    /** When a damaged credentials.json was moved aside and the list started empty (0 = never since start). */
    static volatile long resetAt;

    private static synchronized JSONObject load() { // callers hold the lock already
        if (db == null) {
            JSONObject j = null;
            boolean corrupt = false;
            byte[] raw = null;
            try {
                raw = java.nio.file.Files.readAllBytes(PATH);
            } catch (java.nio.file.NoSuchFileException e) {
                raw = null; // really no file yet: start empty
            } catch (java.io.IOException e) {
                if (unreadableSince == 0) {
                    unreadableSince = System.currentTimeMillis(); // a critical alert while it lasts (Alerts)
                }
                throw new IllegalStateException("credentials.json cannot be read now", e); // retried later, never wiped
            }
            unreadableSince = 0;
            if (raw != null) {
                try {
                    j = new JSONObject(new String(raw, StandardCharsets.UTF_8));
                } catch (Exception | StackOverflowError e) {
                    corrupt = true;
                }
            }
            if (corrupt) {
                // Unreadable: keep it aside for the administrator instead of overwriting it with an empty list.
                try {
                    java.nio.file.Files.move(PATH, PATH.resolveSibling("credentials.json.corrupt-" + System.currentTimeMillis()));
                    resetAt = System.currentTimeMillis(); // every address-book password is gone: a critical alert for a day
                    com.zimbra.common.util.ZimbraLog.extensions.error("%s: credentials.json could not be read; moved aside, "
                        + "starting with no address-book passwords", JtZbrDirExtension.NAME);
                } catch (Exception e) {
                    throw new IllegalStateException("credentials.json unreadable and cannot be moved aside", e);
                }
            }
            try {
                db = j != null ? j : new JSONObject().put("creds", new JSONArray()).put("revoked", new JSONArray());
                index();
                if (db.optJSONArray("creds") == null) {
                    db.put("creds", new JSONArray());
                }
                if (db.optJSONArray("revoked") == null) {
                    db.put("revoked", new JSONArray());
                }
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }
        return db;
    }

    private static void save() throws Exception {
        Util.writeJson(PATH, db);
        unsaved = false;
        index();
    }

    /** True when a revocation could not be written yet (it is in effect in memory and at the gateway). */
    private static boolean unsaved;
    private static long usedSavedAt;

    /** Retries an unwritten revocation; false while the disk still refuses it. */
    static synchronized boolean retrySave() {
        if (!unsaved) {
            return true;
        }
        try {
            save();
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /** Owner account id by credential id and by mail, published for readers that must not take the Creds lock. */
    private static volatile Map<String, String> owners = java.util.Collections.emptyMap();

    private static void index() {
        Map<String, String> m = new java.util.HashMap<>();
        JSONArray a = db.optJSONArray("creds");
        for (int i = 0; a != null && i < a.length(); i++) {
            JSONObject c = a.optJSONObject(i);
            if (c != null && !c.optString("account_id").isEmpty()) {
                m.put("c:" + c.optString("id"), c.optString("account_id"));
                m.put("d:" + c.optString("id"), c.optString("device"));
                m.put("m:" + c.optString("mail").toLowerCase(java.util.Locale.ROOT), c.optString("account_id"));
            }
        }
        owners = m;
    }

    /** The account that owns a credential (by id, else by mail), or null: never takes the lock. */
    static String ownerOf(String credId, String mail) {
        Map<String, String> m = owners;
        if (m.isEmpty() && db == null) {
            synchronized (Creds.class) {
                load();
            }
            m = owners;
        }
        String id = credId == null || credId.isEmpty() ? null : m.get("c:" + credId);
        return id != null ? id : mail == null ? null : m.get("m:" + mail.toLowerCase(java.util.Locale.ROOT));
    }

    /** At most two Argon2 hashes at a time (64 MiB each). */
    private static final java.util.concurrent.Semaphore HASHING = new java.util.concurrent.Semaphore(2);

    static String generate() {
        StringBuilder sb = new StringBuilder(GEN_LEN);
        for (int i = 0; i < GEN_LEN; i++) {
            sb.append(ALPHABET.charAt(Util.RNG.nextInt(ALPHABET.length())));
        }
        return sb.toString();
    }

    static byte[] argon2(byte[] pw, byte[] salt, int m, int t, int p) {
        Argon2Parameters params = new Argon2Parameters.Builder(Argon2Parameters.ARGON2_id)
            .withVersion(Argon2Parameters.ARGON2_VERSION_13).withSalt(salt).withMemoryAsKB(m).withIterations(t).withParallelism(p)
            .build();
        Argon2BytesGenerator g = new Argon2BytesGenerator();
        g.init(params);
        byte[] out = new byte[32];
        g.generateBytes(pw, out);
        return out;
    }

    /** Active, unexpired credentials of an account (no hashes). */
    static synchronized List<JSONObject> list(String accountId) throws Exception {
        List<JSONObject> out = new ArrayList<>();
        JSONArray a = load().getJSONArray("creds");
        long now = System.currentTimeMillis() / 1000;
        for (int i = 0; i < a.length(); i++) {
            JSONObject c = a.optJSONObject(i);
            if (c == null || c.optString("id").isEmpty()) {
                continue; // a damaged record never breaks the other paths (revocations included)
            }
            if (!accountId.equals(c.optString("account_id"))) {
                continue;
            }
            JSONObject v = new JSONObject();
            v.put("id", c.optString("id"));
            v.put("device", c.optString("device"));
            v.put("method", "sha256".equals(c.optString("algo")) ? "generated" : "custom");
            v.put("created", c.optLong("created"));
            v.put("expires", c.optLong("expires"));
            v.put("expired", c.optLong("expires") != 0 && now >= c.optLong("expires"));
            v.put("last_used", c.optLong("last_used"));
            v.put("last_ip", c.optString("last_ip", ""));
            out.add(v);
        }
        return out;
    }

    static synchronized int count(String accountId) throws Exception {
        return list(accountId).size();
    }

    /**
     * Creates a credential and returns its id, or null when the account already has maxPerUser (checked under the same
     * lock, so parallel requests cannot exceed it). pw is the clear password (generated or checked by the caller).
     */
    static String create(String accountId, String mail, String device, String pw, boolean custom, int expiryDays,
        String ip, int maxPerUser) throws Exception {
        // The costly hash is made outside the lock (other users' requests and revocations do not wait for it).
        byte[] salt = Util.random(16);
        byte[] p = pw.getBytes(StandardCharsets.UTF_8);
        String hash;
        if (custom) {
            if (!HASHING.tryAcquire(30, java.util.concurrent.TimeUnit.SECONDS)) {
                java.util.Arrays.fill(p, (byte) 0);
                throw new IllegalStateException("busy");
            }
            try {
                hash = Base64.getEncoder().encodeToString(argon2(p, salt, ARGON_M, ARGON_T, ARGON_P));
            } finally {
                HASHING.release();
            }
        } else {
            hash = Base64.getEncoder().encodeToString(Util.sha256(salt, p));
        }
        java.util.Arrays.fill(p, (byte) 0);
        return store(accountId, mail, device, custom, salt, hash, expiryDays, ip, maxPerUser);
    }

    private static synchronized String store(String accountId, String mail, String device, boolean custom, byte[] salt, String hash,
        int expiryDays, String ip, int maxPerUser) throws Exception {
        if (count(accountId) >= Math.min(maxPerUser, 3)) {
            return null;
        }
        JSONObject c = new JSONObject();
        String id = Util.hex(Util.random(16));
        c.put("id", id);
        c.put("account_id", accountId);
        c.put("mail", mail);
        c.put("device", device);
        if (custom) {
            c.put("algo", "argon2id");
            c.put("m", ARGON_M);
            c.put("t", ARGON_T);
            c.put("p", ARGON_P);
        } else {
            c.put("algo", "sha256");
        }
        c.put("hash", hash);
        c.put("salt", Base64.getEncoder().encodeToString(salt));
        long now = System.currentTimeMillis() / 1000;
        c.put("created", now);
        c.put("created_ip", ip);
        c.put("expires", expiryDays > 0 ? now + expiryDays * 86400L : 0);
        c.put("rev", 1);
        JSONArray all = load().getJSONArray("creds");
        all.put(c);
        try {
            save();
        } catch (Exception e) {
            JSONArray back = new JSONArray(); // not written: not created (never pushed, never counted)
            for (int i = 0; i < all.length() - 1; i++) {
                back.put(all.get(i));
            }
            db.put("creds", back);
            index();
            throw e;
        }
        return id;
    }

    /** Removes a credential. accountId null = any account (administrator). Returns the removed record or null. */
    static synchronized JSONObject revoke(String id, String accountId, String by, String reason) throws Exception {
        List<JSONObject> gone = revokeWhere(c -> id.equals(c.optString("id")) && (accountId == null || accountId.equals(c.optString("account_id"))),
            by, reason);
        return gone.isEmpty() ? null : gone.get(0);
    }

    /** Removes every matching credential in one pass and one save (revoke-all stays fast with many passwords). */
    private static List<JSONObject> revokeWhere(java.util.function.Predicate<JSONObject> match, String by, String reason) throws Exception {
        JSONArray a = load().getJSONArray("creds");
        JSONArray keep = new JSONArray();
        List<JSONObject> gone = new ArrayList<>();
        for (int i = 0; i < a.length(); i++) {
            JSONObject c = a.optJSONObject(i);
            if (c == null || c.optString("id").isEmpty()) {
                keep.put(a.get(i)); // a damaged record is kept for the administrator, never silently erased
                continue;
            }
            if (match.test(c)) {
                gone.add(c);
            } else {
                keep.put(c);
            }
        }
        if (gone.isEmpty()) {
            return gone;
        }
        // Taken into use at once, then written: a failed write is retried every cycle with an alert (Sync.tick), and
        // until it is written a restart could bring the revoked passwords back.
        JSONArray rv = new JSONArray();
        JSONArray old = db.optJSONArray("revoked");
        long now = System.currentTimeMillis() / 1000;
        int add = gone.size();
        for (int i = old == null ? 0 : Math.max(0, old.length() + add - KEEP_REVOKED); old != null && i < old.length(); i++) {
            rv.put(old.get(i));
        }
        for (JSONObject g : gone.subList(Math.max(0, add - KEEP_REVOKED), add)) {
            rv.put(new JSONObject().put("id", g.optString("id")).put("account_id", g.optString("account_id")).put("mail", g.optString("mail"))
                .put("device", g.optString("device")).put("revoked", now).put("by", by).put("reason", reason));
        }
        JSONObject next = new JSONObject();
        for (java.util.Iterator<?> it = db.keys(); it.hasNext();) {
            String k = String.valueOf(it.next());
            next.put(k, db.get(k));
        }
        next.put("creds", keep).put("revoked", rv);
        db = next; // a revocation always takes effect (the gateway stops accepting the password at the next push)
        index();
        try {
            Util.writeJson(PATH, next);
            unsaved = false;
        } catch (Exception e) {
            unsaved = true; // the disk refused it: retried every cycle, with an alert (Sync), until it is written
        }
        return gone;
    }

    /** Revokes every credential of an account; returns how many. */
    static synchronized int revokeAll(String accountId, String by, String reason) throws Exception {
        return revokeWhere(c -> accountId.equals(c.optString("account_id")), by, reason).size();
    }

    /** Revokes everything (SPEC 11: suspected compromise of the gateway). */
    static synchronized int revokeEverything(String by) throws Exception {
        return revokeWhere(c -> true, by, "revoke_all").size();
    }

    /** Records gateway use from one pull (cred id -> {ts, ip}); one write for the whole batch. */
    static synchronized void markUsed(Map<String, Object[]> used) {
        if (used.isEmpty()) {
            return;
        }
        try {
            boolean changed = false;
            JSONArray a = load().getJSONArray("creds");
            for (int i = 0; i < a.length(); i++) {
                JSONObject c = a.optJSONObject(i);
                if (c == null || c.optString("id").isEmpty()) {
                    continue; // a damaged record never breaks the other paths (revocations included)
                }
                Object[] u = used.get(c.optString("id"));
                if (u != null && (Long) u[0] > c.optLong("last_used")) {
                    c.put("last_used", (Long) u[0]);
                    c.put("last_ip", (String) u[1]);
                    changed = true;
                }
            }
            // Last use is kept in memory and written at most every 5 minutes (it is shown to people, not needed for safety).
            if (changed && System.currentTimeMillis() - usedSavedAt > 300_000L) {
                usedSavedAt = System.currentTimeMillis();
                save();
            }
        } catch (Exception e) {
            // best effort
        }
    }

    /**
     * One record in the gateway's form, or null when it would be refused there (the same checks as the gateway's
     * validateCreds): a damaged record is left out instead of stopping the whole push.
     */
    static JSONObject gatewayRecord(JSONObject c, String owner) {
        try {
            String id = c.optString("id");
            String dev = c.optString("device");
            if (!id.matches("^[0-9a-f]{32}$") || Util.hasBadChar(dev) || dev.codePointCount(0, dev.length()) > MAX_DEVICE) {
                return null;
            }
            byte[] salt = Base64.getDecoder().decode(c.optString("salt"));
            byte[] hash = Base64.getDecoder().decode(c.optString("hash"));
            if (hash.length != 32 || c.optLong("expires") < 0 || c.optLong("rev", 1) < 0) {
                return null;
            }
            String algo = c.optString("algo");
            if (owner == null || !owner.matches("^[a-f0-9]{16,64}$")) {
                return null;
            }
            // Re-encoded in standard padded base64 (what the gateway accepts), whatever the file holds.
            JSONObject g = new JSONObject().put("id", id).put("owner", owner).put("device", dev).put("algo", algo)
                .put("salt", Base64.getEncoder().encodeToString(salt)).put("hash", Base64.getEncoder().encodeToString(hash))
                .put("expires", c.optLong("expires"))
                .put("rev", c.optLong("rev", 1));
            if ("argon2id".equals(algo)) {
                int m = c.optInt("m", -1);
                int t = c.optInt("t", -1);
                int p = c.optInt("p", -1);
                // Exactly the one parameter set the gateway accepts (dir.ArgonM/T/P/Salt): anything else would make it
                // refuse the whole push, revocations included.
                if (m != ARGON_M || t != ARGON_T || p != ARGON_P || salt.length != 16) {
                    return null;
                }
                g.put("m", m).put("t", t).put("p", p);
            } else if (!"sha256".equals(algo) || salt.length < 16 || salt.length > 64) {
                return null;
            }
            return g;
        } catch (Exception e) {
            return null;
        }
    }

    /** The device name of a credential as stored here (never the gateway's copy), or "": never takes the lock. */
    static String deviceOf(String credId) {
        String d = credId == null ? null : owners.get("d:" + credId);
        return d == null ? "" : d;
    }

    /** The account (zimbraId) of a credential, or null: never takes the lock. */
    static String accountOf(String credId) {
        if (credId == null || !credId.matches("[0-9a-f]{32}")) {
            return null;
        }
        return owners.get("c:" + credId);
    }

    /** Credentials (id, account_id, device, expires) that expire before limit (unix seconds) and have not yet. */
    static synchronized List<JSONObject> expiringBefore(long limit) throws Exception {
        List<JSONObject> out = new ArrayList<>();
        JSONArray a = load().getJSONArray("creds");
        long now = System.currentTimeMillis() / 1000;
        for (int i = 0; i < a.length(); i++) {
            JSONObject c = a.optJSONObject(i);
            if (c == null || c.optString("id").isEmpty()) {
                continue;
            }
            long ex = c.optLong("expires", 0);
            if (ex > now && ex < limit) {
                out.add(new JSONObject().put("id", c.optString("id")).put("account_id", c.optString("account_id"))
                    .put("device", c.optString("device")).put("expires", ex));
            }
        }
        return out;
    }

    /** Account ids that hold at least one credential. */
    static synchronized java.util.Set<String> accounts() throws Exception {
        java.util.Set<String> out = new java.util.HashSet<>();
        JSONArray a = load().getJSONArray("creds");
        for (int i = 0; i < a.length(); i++) {
            JSONObject c = a.optJSONObject(i);
            if (c != null && !c.optString("account_id").isEmpty()) {
                out.add(c.optString("account_id"));
            }
        }
        return out;
    }

    /**
     * The credentials message for the gateway (PROTOCOL 3.3). owners maps zimbraId to the entry id the gateway has
     * (last accepted snapshot); eligible lists the accounts that may hold a password right now (latest build, null =
     * no build yet). A credential goes out only when both agree, so an account that was closed or hidden stops working
     * at the next push even while a new snapshot is held. Records that the gateway would refuse (and so make it
     * refuse the whole set) are left out and reported in skipped.
     */
    static synchronized JSONObject forGateway(Map<String, String> owners, java.util.Set<String> eligible, List<String> skipped)
        throws Exception {
        JSONArray out = new JSONArray();
        JSONArray a = load().getJSONArray("creds");
        Map<String, Integer> per = new java.util.HashMap<>();
        java.util.Set<String> ids = new java.util.HashSet<>();
        for (int i = 0; i < a.length(); i++) {
            JSONObject c = a.optJSONObject(i);
            if (c == null || c.optString("id").isEmpty()) {
                continue; // a damaged record never breaks the other paths (revocations included)
            }
            String acct = c.optString("account_id");
            String owner = owners.get(acct);
            if (owner == null || (eligible != null && !eligible.contains(acct))) {
                continue; // account not published (hidden, closed, excluded): the password cannot work
            }
            JSONObject g = gatewayRecord(c, owner);
            if (g == null || per.merge(owner, 1, Integer::sum) > 3 || !ids.add(c.optString("id"))) {
                if (skipped != null) {
                    skipped.add(c.optString("id"));
                }
                continue;
            }
            out.put(g);
        }
        return new JSONObject().put("creds", out);
    }

    /** All credentials for the admin console (no hashes), optionally for one account. */
    static synchronized JSONArray adminList(String accountFilter) throws Exception {
        JSONArray out = new JSONArray();
        JSONArray a = load().getJSONArray("creds");
        for (int i = 0; i < a.length(); i++) {
            JSONObject c = a.optJSONObject(i);
            if (c == null || c.optString("id").isEmpty()) {
                continue; // a damaged record never breaks the other paths (revocations included)
            }
            if (accountFilter != null && !c.optString("mail").contains(accountFilter)) {
                continue;
            }
            JSONObject v = new JSONObject();
            for (Iterator<?> it = c.keys(); it.hasNext();) {
                String k = (String) it.next();
                if (!"hash".equals(k) && !"salt".equals(k)) {
                    v.put(k, c.get(k));
                }
            }
            out.put(v);
        }
        return out;
    }

    /** Recently revoked credentials (admin console history). */
    static synchronized JSONArray revoked() throws Exception {
        return new JSONArray(load().getJSONArray("revoked").toString());
    }

    /** Counts for the dashboard: active, expiring within 14 days, expired. */
    static synchronized JSONObject counts() throws Exception {
        JSONArray a = load().getJSONArray("creds");
        long now = System.currentTimeMillis() / 1000;
        int active = 0;
        int soon = 0;
        int expired = 0;
        java.util.Set<String> users = new java.util.HashSet<>();
        for (int i = 0; i < a.length(); i++) {
            JSONObject c = a.optJSONObject(i);
            if (c == null || c.optString("id").isEmpty()) {
                continue; // a damaged record never breaks the other paths (revocations included)
            }
            long ex = c.optLong("expires");
            if (ex != 0 && now >= ex) {
                expired++;
                continue;
            }
            active++;
            users.add(c.optString("account_id"));
            if (ex != 0 && ex - now < 14 * 86400) {
                soon++;
            }
        }
        return new JSONObject().put("active", active).put("users", users.size()).put("expiring", soon).put("expired", expired)
            .put("revoked_recent", load().getJSONArray("revoked").length());
    }

    /** Lower-cased account local part, used by the complexity check. */
    static String local(String mail) {
        int at = mail.indexOf('@');
        return (at > 0 ? mail.substring(0, at) : mail).toLowerCase(Locale.ROOT);
    }
}
