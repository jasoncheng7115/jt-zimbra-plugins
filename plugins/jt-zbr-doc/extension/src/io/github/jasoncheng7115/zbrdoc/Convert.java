package io.github.jasoncheng7115.zbrdoc;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;

import org.json.JSONObject;

import com.zimbra.common.service.ServiceException;
import com.zimbra.common.util.ZimbraLog;
import com.zimbra.cs.account.Account;
import com.zimbra.cs.mailbox.Document;
import com.zimbra.cs.mailbox.MailServiceException;

/**
 * "Convert, then edit" (PLAN 14, 0.9.1): a Briefcase file in a format that no enabled doc server can edit, but that an
 * NCODS (Euro-Office) server can convert (discovery action "convert", e.g. doc → docx), becomes a NEW document in
 * the same folder that is then opened for editing the normal way. The original is not changed.
 *
 * Flow (all server to server; the user's browser only asks "convert" and then "convertStatus"):
 *   1. user API "convert" (the user's mailbox server H): checks as the user, a convert token (one file, one user,
 *      one target format, 10 minutes) and a job;
 *   2. the job posts the token to the server's convert urlsrc (NCODS converts under a random docId of its own, reading
 *      the file with GetFile), reads ONLY the query of the page's statusHandler and polls the handler on the
 *      server's own origin;
 *   3. NCODS sends the result as WOPI PutRelativeFile ({@link #putRelative}, on the owner's mailbox server O): accepted
 *      only for a convert token, only with the token's target format, at most once per token; the copy is written
 *      as the user (Zimbra checks the right to add items to the folder), never over an existing file;
 *   4. the handler reports our HostEditUrl, which names the new file; the job checks it and reports it to the user,
 *      whose zimlet opens it with the normal "open" (every check again).
 * The access token never reaches the browser. Tokens, docIds, NCODS tokens and URLs are never logged.
 */
final class Convert {

    private Convert() {
    }

    /** Target formats a copy may have (an editable Office Open XML document). */
    static final Set<String> TARGETS = Set.of("docx", "xlsx", "pptx");
    /** Never offered: a drawing would become a presentation (Collabora and OxOOL edit it natively). */
    static final Set<String> EXCLUDED = Set.of("odg");
    static final long TOKEN_TTL_MS = 10 * 60_000L;
    static final long JOB_KEEP_MS = 10 * 60_000L;
    static final long POLL_MS = 1_000L;
    static final long MAX_WAIT_MS = 150_000L;
    static final int PER_ACCOUNT = 2;
    private static final int MAX_JOBS = 2_000;
    private static final int PAGE_MAX = 262_144;
    private static final int TIMEOUT_MS = 30_000;
    private static final int HANDLER_TIMEOUT_MS = 90_000;   // a handler call may include the PutRelativeFile

    /** per account: "convert" 6 per minute */
    static final RateLimit RATE = new RateLimit(6, 60_000L, 50_000);

    private static final ThreadPoolExecutor POOL = new ThreadPoolExecutor(4, 4, 60L, TimeUnit.SECONDS, new LinkedBlockingQueue<>(20),
        r -> {
            Thread t = new Thread(r, "jt-zbr-doc-convert");
            t.setDaemon(true);
            return t;
        });

    static {
        POOL.allowCoreThreadTimeOut(true);
    }

    // ---------------------------------------------------------------- offer

    /** A conversion that may be offered: the server that converts and the target format. */
    static final class Offer {
        final Settings.Server server;
        final String target;

        Offer(Settings.Server server, String target) {
            this.server = server;
            this.target = target;
        }
    }

    /**
     * The conversion offered for ext, or null. Offered only when: the format is allowed, not view-only, not excluded;
     * no enabled server can edit ext natively under the current strategy, and every enabled server's formats are known
     * (an unreachable server that might edit it: no offer); an enabled NCODS server (kind ncods, discovery family eo)
     * that the strategy may use to view ext, not known to be down, has a convert action ext → docx|xlsx|pptx; and the
     * target format is allowed and editable on some enabled server.
     */
    static final String CONVERT_PATH = "/hosting/wopi/convert-and-edit/";

    /** A convert urlsrc we post a token to: the server's own origin and NCODS's convert-and-edit path. */
    static boolean urlsrcOk(String urlsrc, Settings.Server s) {
        try {
            java.net.URI u = java.net.URI.create(urlsrc);
            String raw = u.getRawPath(), path = u.getPath();
            // no percent escapes at all (an encoded "..", "/" or "%" could step out of the path), no ".." either way
            return raw != null && path != null && raw.indexOf('%') < 0 && raw.startsWith(CONVERT_PATH) && !raw.contains("..")
                && !path.contains("..") && Discovery.origin(urlsrc).equals(Discovery.origin(s.url));
        } catch (Exception e) {
            return false;
        }
    }

    static Offer offer(Settings cfg, String ext, Router.Env env) {
        if (ext == null || ext.isEmpty() || cfg.viewOnly() || EXCLUDED.contains(ext) || TARGETS.contains(ext) || !cfg.formatAllowed(ext)) {
            return null;
        }
        for (Settings.Server s : cfg.servers()) {
            if (s.enabled) {
                Connector.Formats f = env.formats(s);
                if (f == null || !f.ok()) {
                    return null;
                }
            }
        }
        if (!Router.candidates(cfg, ext, true, env).isEmpty()) {
            return null;   // a server edits it natively: route there, no copy
        }
        for (Settings.Server s : Router.candidates(cfg, ext, false, env)) {
            if (!"ncods".equals(s.kind) || !Wopi.usable(s) || Boolean.FALSE.equals(env.up(s))) {
                continue;
            }
            Discovery.Info d = Discovery.peek(s);
            if (d == null || !d.ok() || !"eo".equals(d.family)) {
                continue;
            }
            String to = d.convTarget.get(ext);
            if (to == null || !TARGETS.contains(to) || d.convUrl.get(ext) == null || !urlsrcOk(d.convUrl.get(ext), s) || !cfg.formatAllowed(to)
                || Router.candidates(cfg, to, true, env).isEmpty()) {
                continue;
            }
            return new Offer(s, to);
        }
        return null;
    }

    // ---------------------------------------------------------------- jobs (on the user's mailbox server)

    static final class Job {
        final String id, accountId, user, ownerId, sourceFileId, sourceName, target, serverId;
        final long created;
        volatile String state = "running";   // running, done, failed
        volatile String error, resultId, resultName;
        volatile long ended;
        String token;   // cleared when the job ends
        String jti = "";
        long tokenExp;

        Job(String id, String accountId, String user, String ownerId, String sourceFileId, String sourceName, String target,
            String serverId, long created) {
            this.id = id;
            this.accountId = accountId;
            this.user = user;
            this.ownerId = ownerId;
            this.sourceFileId = sourceFileId;
            this.sourceName = sourceName;
            this.target = target;
            this.serverId = serverId;
            this.created = created;
        }
    }

    private static final Map<String, Job> JOBS = new HashMap<>();

    private static synchronized void sweep(long now) {
        JOBS.values().removeIf(j -> !"running".equals(j.state) && now - j.ended > JOB_KEEP_MS
            || now - j.created > MAX_WAIT_MS + JOB_KEEP_MS + 120_000L);
    }

    /** Registers a job; null when the account already runs too many or the table is full. */
    private static synchronized Job register(Job j, long now) {
        sweep(now);
        if (JOBS.size() >= MAX_JOBS) {
            return null;
        }
        int mine = 0;
        for (Job x : JOBS.values()) {
            if (x.accountId.equalsIgnoreCase(j.accountId) && "running".equals(x.state) && ++mine >= PER_ACCOUNT) {
                return null;
            }
        }
        JOBS.put(j.id, j);
        return j;
    }

    private static synchronized Job job(String id, String accountId) {
        Job j = id == null ? null : JOBS.get(id);
        return j != null && j.accountId.equalsIgnoreCase(accountId) ? j : null;
    }

    private static synchronized void drop(String id) {
        JOBS.remove(id);
    }

    /** User API "convert" {id}: answers {job, target} or an error. */
    static void start(Account acct, JSONObject body, HttpServletRequest req, HttpServletResponse resp) throws Exception {
        long now = System.currentTimeMillis();
        String ip = Anomalies.ip(req);
        if (!RATE.allow(acct.getId().toLowerCase(Locale.ROOT), now)) {
            throw new Http.Reject(429, "rate");
        }
        if (body.has("ver") && Store.clientVersion(body.opt("ver")) != 0) {
            throw new Http.Reject(403, "revision");   // only the current version is converted
        }
        Store.Ref ref = Store.fromClient(body.optString("id", null), acct.getId(), false, null);
        if (ref == null) {
            throw new Http.Reject(400, "id");
        }
        Settings cfg = Settings.get();
        if (cfg.viewOnly()) {
            throw new Http.Reject(403, "view_only");
        }
        Account owner = Store.owner(ref);
        Store.Meta m;
        boolean insert;
        if (Store.local(owner)) {
            m = Store.meta(acct, owner, ref, cfg.maxBytes());
            insert = Store.canInsert(acct, owner, ref.id);
        } else {
            JSONObject j = Forward.metaJson(owner, acct.getId(), ref.fileId(), cfg.maxBytes(), true);
            m = Store.Meta.fromJson(j);
            insert = j.optBoolean("insert", false);   // an older owner server does not answer it: refused
            if (!j.has("insert")) {
                throw new Http.Reject(503, "busy");
            }
        }
        if (!cfg.formatAllowed(m.ext)) {
            throw new Http.Reject(415, "format");
        }
        if (m.size <= 0 || m.size > cfg.maxBytes()) {
            throw new Http.Reject(413, "size");
        }
        Routing.warm(cfg);
        Offer o = offer(cfg, m.ext, Routing.FETCHING);
        if (o == null) {
            Events.log("deny", "reason", "format", "op", "convert", "user", acct.getName(), "file", m.name);
            throw new Http.Reject(415, "format");
        }
        if (!insert) {
            Events.log("deny", "reason", "convert_perm", "op", "convert", "user", acct.getName(), "file", m.name, "ip", ip);
            Anomalies.record("convert_denied", Anomalies.WARN, acct.getName(), ip, "no right to add files to the folder", 3);
            throw new Http.Reject(403, "convert_perm");
        }
        Job j = new Job(Tokens.b64(random(32)), acct.getId(), acct.getName(), owner.getId().toLowerCase(Locale.ROOT), ref.fileId(),
            m.name, o.target, o.server.id, now);
        Tokens.Claims c = new Tokens.Claims(acct.getId(), ref.fileId(), "convert", now + TOKEN_TTL_MS, Tokens.newId(), o.server.id,
            o.target);
        j.token = Tokens.mint(Keys.tokenKey(cfg.generation()), c);
        j.tokenExp = c.exp;
        j.jti = c.jti;
        if (register(j, now) == null) {
            throw new Http.Reject(429, "rate");
        }
        final String base = Core.publicBase(acct, cfg);
        final String lang = Core.lang(acct);
        try {
            POOL.execute(() -> run(j, o.server, base, lang, m.ext));
        } catch (RejectedExecutionException e) {
            drop(j.id);
            throw new Http.Reject(503, "convert_busy");
        }
        Anomalies.record("convert_burst", Anomalies.WARN, acct.getName(), ip, "many files converted", 30);
        Events.log("convert", "op", "start", "user", acct.getName(), "file", m.name, "target", o.target, "server", o.server.id, "ip", ip);
        Http.sendJson(resp, 200, new JSONObject().put("job", j.id).put("target", o.target));
    }

    /** User API "convertStatus" {job}: only the job's own account; others and unknown ids get the same 404. */
    static void status(Account acct, JSONObject body, HttpServletResponse resp) throws Exception {
        sweep(System.currentTimeMillis());
        Job j = job(body.optString("job", null), acct.getId());
        if (j == null) {
            throw new Http.Reject(404, "not_found");
        }
        JSONObject o = new JSONObject().put("state", j.state).put("target", j.target);
        if ("done".equals(j.state)) {
            o.put("id", j.resultId).put("name", j.resultName);
        } else if ("failed".equals(j.state)) {
            o.put("error", j.error);
        }
        Http.sendJson(resp, 200, o);
    }

    private static void finish(Job j, String error, String resultId, String resultName) {
        synchronized (Convert.class) {
            j.token = null;
            j.resultId = resultId;
            j.resultName = resultName;
            j.error = error;
            j.ended = System.currentTimeMillis();
            j.state = error == null ? "done" : "failed";
        }
        if (error == null) {
            Events.log("convert", "op", "done", "user", j.user, "file", j.sourceName, "copy", resultName, "server", j.serverId,
                "ms", String.valueOf(j.ended - j.created));
        } else {
            Events.log("convert", "op", "fail", "user", j.user, "file", j.sourceName, "server", j.serverId, "reason", error,
                "ms", String.valueOf(j.ended - j.created));
        }
    }

    /** The job: post the token to NCODS, poll its status handler, check the new file. Never throws. */
    static void run(Job j, Settings.Server s, String base, String lang, String ext) {
        String token;
        synchronized (Convert.class) {
            token = j.token;
        }
        try {
            Discovery.Info d = Discovery.get(s);
            String urlsrc = d.convUrl.get(ext);
            if (urlsrc == null || !urlsrcOk(urlsrc, s)) {
                fail(j, "convert_failed", "no convert action");
                return;
            }
            String wopiSrc = base + "/service/extension/" + JtZbrDocExtension.NAME + WopiConnector.CALLBACK + j.sourceFileId
                + Wopi.TERMINATOR;
            String sep = urlsrc.endsWith("?") || urlsrc.endsWith("&") ? "" : (urlsrc.indexOf('?') >= 0 ? "&" : "?");
            String url = urlsrc + sep + "WOPISrc=" + enc(wopiSrc) + "&lang=" + enc(lang);
            byte[] form = ("access_token=" + enc(token) + "&access_token_ttl=" + j.tokenExp).getBytes(StandardCharsets.UTF_8);
            long deadline = j.created + MAX_WAIT_MS;
            byte[] page = Discovery.http(url, form, PAGE_MAX, cap(TIMEOUT_MS, deadline), left(deadline));
            String query = statusQuery(new String(page, StandardCharsets.UTF_8), wopiSrc, token, j.target);
            if (query == null) {
                fail(j, "convert_failed", "doc server did not start the conversion");
                return;
            }
            String handler = Discovery.origin(s.url) + "/hosting/wopi/convert-and-edit-handler?" + query;
            while (System.currentTimeMillis() < deadline) {
                JSONObject st;
                try {
                    st = Bounded.json(new String(Discovery.http(handler, null, 65536, cap(HANDLER_TIMEOUT_MS, deadline), left(deadline)),
                        StandardCharsets.UTF_8), 65536);
                } catch (org.json.JSONException e) {
                    fail(j, "convert_failed", "unreadable status");
                    return;
                }
                if (st.has("error")) {
                    String why = RELATIVE_FAIL.remove(j.jti);
                    fail(j, why != null ? why : "convert_failed", why != null ? "copy not saved: " + why : "doc server error");
                    return;
                }
                if (st.optBoolean("endConvert", false)) {
                    Store.Ref r = resultRef(st.optString("fileUrl", ""), base, j.ownerId);
                    if (r == null) {
                        Anomalies.record("convert_mismatch", Anomalies.HIGH, j.user, "", "doc server " + j.serverId
                            + " reported a converted file that is not the copy", 1);
                        fail(j, "convert_failed", null);
                        return;
                    }
                    Account acct = Http.activeAccount(j.accountId);
                    Account owner = Store.owner(r);
                    String mk = marker(j.jti);
                    Store.Meta m;
                    boolean markerOk;
                    String[] done = null;
                    if (Store.local(owner)) {
                        // the copy this token made: its note carries the token's marker, and when the PutRelativeFile
                        // ran here, the same new file id was answered
                        m = Store.meta(acct, owner, r, Settings.get().maxBytes());
                        done = relative(j.jti);
                        markerOk = Store.hasMarker(acct, owner, r.id, mk);
                    } else {
                        JSONObject jm = Forward.metaJson(owner, acct.getId(), r.fileId(), Settings.get().maxBytes(), false, mk);
                        m = Store.Meta.fromJson(jm);
                        markerOk = remoteMarkerOk(jm);
                    }
                    if (!resultOurs(j.user, j.serverId, r.fileId(), done, markerOk)) {
                        fail(j, "convert_failed", null);
                        return;
                    }
                    String cid = owner.getId().equalsIgnoreCase(acct.getId()) ? String.valueOf(r.id) : owner.getId() + ":" + r.id;
                    finish(j, null, cid, m.name);
                    return;
                }
                Thread.sleep(POLL_MS);
            }
            fail(j, "convert_timeout", "timeout");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            fail(j, "convert_failed", "interrupted");
        } catch (IOException e) {
            fail(j, "convert_failed", "doc server: " + Anomalies.clean(e.getMessage(), 40));
        } catch (Http.Reject r) {
            fail(j, "convert_failed", "copy not readable");
        } catch (Exception e) {
            ZimbraLog.extensions.warn("%s: convert failed: %s", JtZbrDocExtension.NAME, e.getClass().getSimpleName());
            fail(j, "convert_failed", "internal");
        }
    }

    /** Time left until the job's deadline (at least 1 ms; Discovery.http fails at once then). */
    private static int left(long deadline) {
        return (int) Math.max(1, Math.min(Integer.MAX_VALUE, deadline - System.currentTimeMillis()));
    }

    /** A per-call timeout, never beyond the job's deadline. */
    private static int cap(int timeoutMs, long deadline) {
        return Math.min(timeoutMs, left(deadline));
    }

    private static void fail(Job j, String code, String detail) {
        if (detail != null && !"convert_perm".equals(code) && !"convert_save".equals(code)) {
            Anomalies.record("convert_failed", Anomalies.WARN, j.user, "", detail, 5);
        }
        finish(j, code, null, null);
    }

    // ---------------------------------------------------------------- parsing what NCODS answers

    private static final String STATUS_ID = "id=\"statusHandler\"";
    /** longest &lt;input&gt; tag accepted around the status handler (NCODS: about 1-2 KB) */
    private static final int TAG_MAX = 8192;
    private static final Pattern DOC_ID = Pattern.compile("^conv_[A-Za-z0-9_-]{1,64}$");
    private static final Pattern JWT = Pattern.compile("^[A-Za-z0-9_-]{1,4096}\\.[A-Za-z0-9_-]{1,8192}\\.[A-Za-z0-9_-]{0,1024}$");
    private static final Set<String> HANDLER_KEYS = Set.of("WOPISrc", "access_token", "targetext", "docId", "token");

    /**
     * The query for our own poll of the status handler, rebuilt from the page's statusHandler value: exactly the
     * parameters WOPISrc (= ours), access_token (= ours), targetext (= the token's target), docId (conv_…) and token
     * (NCODS's JWT), each once. Only the query is used; the URL's host is never followed. null when anything differs
     * or the page has no value (NCODS refused to start). Package-private for the unit tests.
     */
    static String statusQuery(String html, String wopiSrc, String accessToken, String target) {
        if (html == null) {
            return null;
        }
        String raw = statusValue(html);
        if (raw == null) {
            return null;
        }
        String url = unescape(raw);
        int q = url.indexOf('?');
        if (url.isEmpty() || q < 0 || url.indexOf('#') >= 0) {
            return null;
        }
        Map<String, String> p = new LinkedHashMap<>();
        for (String kv : url.substring(q + 1).split("&", -1)) {
            int eq = kv.indexOf('=');
            if (eq <= 0) {
                return null;
            }
            String k = kv.substring(0, eq);
            String val;
            try {
                val = URLDecoder.decode(kv.substring(eq + 1), StandardCharsets.UTF_8);
            } catch (IllegalArgumentException e) {
                return null;
            }
            if (!HANDLER_KEYS.contains(k) || p.put(k, val) != null) {
                return null;
            }
        }
        if (p.size() != HANDLER_KEYS.size() || !wopiSrc.equals(p.get("WOPISrc")) || !accessToken.equals(p.get("access_token"))
            || !target.equals(p.get("targetext")) || !DOC_ID.matcher(p.get("docId")).matches() || !JWT.matcher(p.get("token")).matches()) {
            return null;
        }
        return "WOPISrc=" + enc(wopiSrc) + "&access_token=" + enc(accessToken) + "&targetext=" + enc(target) + "&docId="
            + enc(p.get("docId")) + "&token=" + enc(p.get("token"));
    }

    /**
     * The raw value attribute of the one &lt;input ... id="statusHandler" ... value="..."&gt; tag, found in linear time
     * (indexOf only, no regular expression over the page: a hostile page must not cost more than a scan); null when
     * there is none, more than one, or the tag is not a plain &lt;input&gt; of at most TAG_MAX characters.
     * Package-private for the unit tests.
     */
    static String statusValue(String html) {
        int at = html.indexOf(STATUS_ID);
        if (at < 0 || html.indexOf(STATUS_ID, at + 1) >= 0) {
            return null;
        }
        int lt = html.lastIndexOf('<', at);
        int gt = html.indexOf('>', at);
        if (lt < 0 || gt < 0 || gt - lt > TAG_MAX) {
            return null;
        }
        int close = html.indexOf('>', lt);
        if (close != gt) {
            return null;   // a '>' between the '<' and the id: the id is not inside this tag
        }
        String tag = html.substring(lt, gt + 1);
        if (!tag.regionMatches(true, 0, "<input", 0, 6) || tag.length() < 7 || !Character.isWhitespace(tag.charAt(6))) {
            return null;
        }
        int v = -1;
        for (int from = 0; ; ) {
            int i = tag.indexOf("value=\"", from);
            if (i < 0) {
                break;
            }
            if (Character.isWhitespace(tag.charAt(i - 1))) {
                if (v >= 0) {
                    return null;   // two value attributes
                }
                v = i;
            }
            from = i + 1;
        }
        if (v < 0) {
            return null;
        }
        int start = v + "value=\"".length();
        int end = tag.indexOf('"', start);
        return end < 0 ? null : tag.substring(start, end);
    }

    /** Undoes the HTML escaping of an EJS attribute value (&amp; &lt; &gt; &#34; &#39; &quot; &#x27;). */
    static String unescape(String s) {
        return s.replace("&lt;", "<").replace("&gt;", ">").replace("&#34;", "\"").replace("&quot;", "\"").replace("&#39;", "'")
            .replace("&#x27;", "'").replace("&amp;", "&");
    }

    static final String CONVERTED_PATH = "/converted";

    /**
     * The new file named by our HostEditUrl as the doc server reported it: base + /service/extension/jt-zbr-doc/converted?f=
     * d.&lt;owner&gt;.&lt;item&gt;, a current document of the source's owner (the copy is in the source's folder); else null.
     */
    static Store.Ref resultRef(String fileUrl, String base, String ownerId) {
        String prefix = base + "/service/extension/" + JtZbrDocExtension.NAME + CONVERTED_PATH + "?f=";
        if (fileUrl == null || !fileUrl.startsWith(prefix)) {
            return null;
        }
        String id = fileUrl.substring(prefix.length());
        if (!Tokens.FILE_ID.matcher(id).matches()) {
            return null;
        }
        Store.Ref r = Store.parseFileId(id);
        if (r == null || r.att || r.ver > 0 || !r.ownerId.equalsIgnoreCase(ownerId)) {
            return null;
        }
        return r;
    }

    // ---------------------------------------------------------------- PutRelativeFile (on the owner's mailbox server)

    /** token id → the PutRelativeFile answer already given (once per token; a repeat gets the same answer) */
    private static final Map<String, String[]> RELATIVE = new LinkedHashMap<>();
    /** token id → why the copy could not be saved (read by a job on this server for its message) */
    static final Map<String, String> RELATIVE_FAIL = java.util.Collections.synchronizedMap(new LinkedHashMap<String, String>() {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, String> e) {
            return size() > 2000;
        }
    });
    private static final long RELATIVE_KEEP_MS = 30 * 60_000L;

    /**
     * Is the file the doc server reported the copy this job's token made? markerOk: its note carries the token's
     * marker; relativeEntry: the PutRelativeFile answer given on this server for the token ({json, time, new file id}),
     * or null when it ran on another mailbox server. Records convert_mismatch (HIGH) when not. Package-private for the
     * unit tests.
     */
    static boolean resultOurs(String user, String serverId, String reportedFileId, String[] relativeEntry, boolean markerOk) {
        boolean ok = markerOk && reportedFileId != null
            && (relativeEntry == null || relativeEntry.length > 2 && reportedFileId.equals(relativeEntry[2]));
        if (!ok) {
            Anomalies.record("convert_mismatch", Anomalies.HIGH, user, "", "doc server " + serverId
                + " reported a file that this conversion did not make", 1);
        }
        return ok;
    }

    /** /fwd/meta's answer to a marker check: only an explicit markerOk true counts (an older server leaves it out). */
    static boolean remoteMarkerOk(JSONObject answer) {
        return answer != null && Boolean.TRUE.equals(answer.opt("markerOk"));
    }

    private static final Pattern MARKER_RE = Pattern.compile("^c:[0-9a-f]{16}$");

    /** A marker as {@link #marker} makes it. */
    static boolean validMarker(String m) {
        return m != null && MARKER_RE.matcher(m).matches();
    }

    /** The PutRelativeFile answer given on this server for a token id: {json, time, new file id}, or null. */
    private static String[] relative(String jti) {
        synchronized (RELATIVE) {
            return RELATIVE.get(jti);
        }
    }

    /** The marker in the copy's note: "c:" + 16 hex of SHA-256(token id). */
    static String marker(String jti) {
        try {
            byte[] h = MessageDigest.getInstance("SHA-256").digest(("jt-zbr-doc-convert|" + jti).getBytes(StandardCharsets.UTF_8));
            return "c:" + HexFormat.of().formatHex(h).substring(0, 16);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** X-WOPI-SuggestedTarget as NCODS sends it (UTF-7 of ".docx"; '.' may also come as "+AC4-"). */
    static boolean suggestedOk(String header, String target) {
        if (header == null) {
            return false;
        }
        String h = header.trim();
        return h.equalsIgnoreCase("." + target) || h.equalsIgnoreCase("+AC4-" + target);
    }

    /**
     * X-WOPI-Override PUT_RELATIVE with a valid token for this file (checked by Wopi.handle, as are address, proof,
     * the opener's access to the file and the server). Only a convert token, only "." + its target as the suggested
     * target, no RelativeTarget, FileConversion true, an OOXML (zip) body within the size limit, at most once.
     */
    static void putRelative(HttpServletRequest req, HttpServletResponse resp, Account opener, Account owner, Store.Ref ref,
        Tokens.Claims c, Settings cfg, Settings.Server s, String ip, String base) throws IOException {
        String user = opener.getName();
        if (!c.convert()) {
            Http.sendStatus(resp, 501);   // as before 0.9.1 for every other token
            return;
        }
        String why = null;
        if (ref.ro()) {
            why = "not a current document";
        } else if (req.getHeader("X-WOPI-RelativeTarget") != null) {
            why = "RelativeTarget";
        } else if (!suggestedOk(req.getHeader("X-WOPI-SuggestedTarget"), c.target)) {
            why = "SuggestedTarget";
        } else if (!"true".equalsIgnoreCase(String.valueOf(req.getHeader("X-WOPI-FileConversion")).trim())) {
            why = "FileConversion";
        }
        if (why != null) {
            Events.log("deny", "reason", "convert_request", "op", "put_relative", "user", user, "server", s.id, "ip", ip, "why", why);
            Anomalies.record("convert_denied", Anomalies.HIGH, user, ip, "doc server " + s.id + ": unexpected PutRelativeFile (" + why + ")", 1);
            Http.sendStatus(resp, 400);
            return;
        }
        if (cfg.viewOnly() || !cfg.formatAllowed(c.target)) {
            // the settings changed since the conversion started: nothing is written
            RELATIVE_FAIL.put(c.jti, "convert_failed");
            Events.log("deny", "reason", cfg.viewOnly() ? "view_only" : "format", "op", "put_relative", "user", user, "server", s.id);
            Http.sendStatus(resp, 403);
            return;
        }
        long len = req.getContentLengthLong();
        if (len > cfg.maxBytes()) {
            RELATIVE_FAIL.put(c.jti, "convert_save");
            Events.log("deny", "reason", "size", "op", "put_relative", "user", user);
            Http.sendStatus(resp, 413);
            return;
        }
        long now = System.currentTimeMillis();
        synchronized (("jt-zbr-doc-convert|" + c.jti).intern()) {
            String[] done;
            synchronized (RELATIVE) {
                RELATIVE.values().removeIf(v -> now - Long.parseLong(v[1]) > RELATIVE_KEEP_MS);
                done = RELATIVE.get(c.jti);
            }
            if (done != null) {
                replay(resp, user, ip, done[0]);
                return;
            }
            Path tmp = null;
            try {
                tmp = Files.createTempFile("jt-zbr-doc-conv", ".tmp", PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
                long n;
                try (InputStream in = new Store.Limited(req.getInputStream(), cfg.maxBytes());
                     OutputStream out = Files.newOutputStream(tmp)) {
                    n = in.transferTo(out);
                } catch (IOException e) {
                    RELATIVE_FAIL.put(c.jti, "convert_save");
                    Http.sendStatus(resp, 413);
                    return;
                }
                byte[] head = new byte[4];
                try (InputStream in = Files.newInputStream(tmp)) {
                    if (n < 4 || in.readNBytes(head, 0, 4) != 4 || head[0] != 'P' || head[1] != 'K' || head[2] != 3 || head[3] != 4) {
                        Events.log("deny", "reason", "convert_content", "op", "put_relative", "user", user, "server", s.id);
                        Anomalies.record("convert_denied", Anomalies.HIGH, user, ip, "doc server " + s.id + ": converted file is not "
                            + c.target, 1);
                        Http.sendStatus(resp, 415);
                        return;
                    }
                }
                Document d = Store.doc(opener, owner, ref.id);
                final Path body = tmp;
                Store.Copy copy;
                try {
                    copy = Store.convertCopy(opener, owner, d, c.target, marker(c.jti), () -> Files.newInputStream(body));
                } catch (ServiceException e) {
                    String code = e.getCode();
                    String reason = ServiceException.PERM_DENIED.equals(code) ? "no permission to add files to the folder"
                        : String.valueOf(code).contains("QUOTA") ? "mailbox quota" : "store error";
                    RELATIVE_FAIL.put(c.jti, ServiceException.PERM_DENIED.equals(code) ? "convert_perm" : "convert_save");
                    Events.log("deny", "reason", ServiceException.PERM_DENIED.equals(code) ? "convert_perm" : "convert_save",
                        "op", "put_relative", "user", user, "file", d.getName());
                    Anomalies.record("convert_save_failed", Anomalies.WARN, user, ip, d.getName() + ": " + reason);
                    Http.sendStatus(resp, ServiceException.PERM_DENIED.equals(code) ? 401
                        : MailServiceException.QUOTA_EXCEEDED.equals(code) ? 413 : 500);
                    return;
                }
                String newId = "d." + owner.getId().toLowerCase(Locale.ROOT) + "." + copy.id;
                String host = base + "/service/extension/" + JtZbrDocExtension.NAME + CONVERTED_PATH + "?f=" + newId;
                String json = new JSONObject().put("Name", copy.name)
                    .put("Url", base + "/service/extension/" + JtZbrDocExtension.NAME + WopiConnector.CALLBACK + newId + Wopi.TERMINATOR)
                    .put("HostViewUrl", host).put("HostEditUrl", host).toString();
                synchronized (RELATIVE) {
                    while (RELATIVE.size() >= 5000) {
                        RELATIVE.remove(RELATIVE.keySet().iterator().next());
                    }
                    RELATIVE.put(c.jti, new String[] { json, String.valueOf(now), newId });
                }
                if (copy.existed) {
                    replay(resp, user, ip, json);
                    return;
                }
                Events.log("convert", "op", "copy", "user", user, "file", d.getName(), "copy", copy.name, "server", s.id);
                Events.session("save", user, copy.name, "edit", s.id);
                Http.noStore(resp);
                Http.sendJson(resp, 200, json);
            } catch (Http.Reject r) {
                Http.sendStatus(resp, r.status);
            } catch (Exception e) {
                ZimbraLog.extensions.warn("%s: PutRelativeFile failed: %s", JtZbrDocExtension.NAME, e.getClass().getSimpleName());
                RELATIVE_FAIL.put(c.jti, "convert_save");
                if (!resp.isCommitted()) {
                    Http.sendStatus(resp, 500);
                }
            } finally {
                if (tmp != null) {
                    Files.deleteIfExists(tmp);
                }
            }
        }
    }

    /** The same token again (NCODS repeats PutRelativeFile on every status poll): the same answer, nothing written. */
    private static void replay(HttpServletResponse resp, String user, String ip, String json) throws IOException {
        Events.log("convert", "op", "replay", "user", user, "ip", ip);
        Anomalies.record("convert_replay", Anomalies.WARN, user, ip, "converted file sent again with the same token", 3);
        Http.noStore(resp);
        Http.sendJson(resp, 200, json);
    }

    // ---------------------------------------------------------------- GET /converted

    /** Where our HostEditUrl points: a short note only (no data, no session needed). */
    static void convertedPage(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        String lang = "en";
        try {
            com.zimbra.cs.account.AuthToken at = Http.sessionQuiet(req);   // delegated or none: English, no data either way
            if (at != null) {
                lang = Core.lang(Http.activeAccount(at.getAccountId()));
            }
        } catch (Exception e) {
            // no session: English
        }
        String text = "zh-TW".equals(lang) ? "已建立轉換後的副本，請從公事包開啟。"
            : "ja".equals(lang) ? "変換したコピーを作成しました。ブリーフケースから開いてください。"
            : "The converted copy was created. Open it from Briefcase.";
        byte[] n = random(16);
        String nonce = Tokens.b64(n);
        resp.setStatus(200);
        resp.setContentType("text/html; charset=utf-8");
        Http.noStore(resp);
        resp.setHeader("Content-Security-Policy", "default-src 'none'; style-src 'nonce-" + nonce
            + "'; frame-ancestors 'self'; base-uri 'none'; form-action 'none'");
        resp.setHeader("X-Content-Type-Options", "nosniff");
        resp.setHeader("Referrer-Policy", "no-referrer");
        String html = "<!DOCTYPE html><html lang=\"" + lang + "\"><head><meta charset=\"utf-8\"><title>jt-zbr-doc</title>"
            + "<style nonce=\"" + nonce + "\">body{font:14px sans-serif;margin:3em;color:#333;background:#fff}"
            + "@media (prefers-color-scheme:dark){body{color:#ddd;background:#1e1e1e}}</style></head><body><p>" + text
            + "</p></body></html>";
        resp.getOutputStream().write(html.getBytes(StandardCharsets.UTF_8));
    }

    // ----------------------------------------------------------------

    private static final java.security.SecureRandom RNG = new java.security.SecureRandom();

    private static byte[] random(int n) {
        byte[] b = new byte[n];
        RNG.nextBytes(b);
        return b;
    }

    private static String enc(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }
}
