package io.github.jasoncheng7115.zbrdoc;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;

import org.json.JSONObject;

import com.zimbra.common.service.ServiceException;
import com.zimbra.cs.account.Account;
import com.zimbra.cs.mailbox.Document;

/**
 * WOPI host: /service/extension/jt-zbr-doc/wopi/files/&lt;fileId&gt;[/contents].
 *
 * Every request, in this order: access token (signature, expiry, generation) → token is for this fileId →
 * source address on the doc server's allow list (the real TCP peer, or the client behind Zimbra's trusted proxies
 * from X-Forwarded-For; refused when the peer cannot be read) → proof key (X-WOPI-Proof / ProofOld against discovery's current and
 * old key, timestamp within 20 minutes, URL built from the configured public Zimbra URL) → opener still active and
 * the zimlet still enabled → owner mailbox on this server (otherwise forwarded) → permissions checked again as the
 * opener on the owner's mailbox. Requests forwarded from another mailbox server ({@link Forward}) skip the address
 * and proof checks (done there) but not the token and permission checks.
 *
 * Never req.getParameter(): on a POST Jetty would parse the file body as a form. Never logs tokens or query strings.
 */
final class Wopi {

    private Wopi() {
    }

    private static final String[] TIMESTAMP_HEADERS = { "X-OXOOL-WOPI-Timestamp", "X-LOOL-WOPI-Timestamp", "X-COOL-WOPI-Timestamp" };
    /** Appended to the file id in NCODS WOPISrc URLs so no document key is a prefix of another (see WopiConnector). */
    static final String TERMINATOR = ".z";
    private static final String CONFLICT = "{\"OXOOLStatusCode\":1010,\"LOOLStatusCode\":1010,\"COOLStatusCode\":1010}";

    /**
     * The doc server's allow list against the source address from the real TCP peer ({@link Anomalies#ipStrict});
     * null (the peer cannot be read) is refused.
     */
    static boolean sourceAllowed(java.util.List<Cidr> allow, String strictIp) {
        return strictIp != null && Cidr.anyMatch(allow, strictIp);
    }

    static void handle(HttpServletRequest req, HttpServletResponse resp, String method, String rest, boolean forwarded)
        throws IOException {
        long now = System.currentTimeMillis();
        // the source address: from the real TCP peer (never getRemoteAddr(), which a client can set with Zimbra's
        // "bogus" forwarding header), through Zimbra's trusted proxies; null when the peer cannot be read. A forwarded
        // request carries the address the first server checked, inside the signed header.
        String strictIp = forwarded ? null : Anomalies.ipStrict(req);
        String ip = forwarded ? Anomalies.clean(req.getHeader(Forward.IP_HEADER), 64) : strictIp != null ? strictIp : Anomalies.ip(req);
        boolean contents = rest.endsWith("/contents");
        String fileId = contents ? rest.substring(0, rest.length() - "/contents".length()) : rest;
        if (fileId.endsWith(TERMINATOR)) {   // NCODS form (see WopiConnector.launch): the same file, prefix-free key
            fileId = fileId.substring(0, fileId.length() - TERMINATOR.length());
        }
        Store.Ref ref = Tokens.FILE_ID.matcher(fileId).matches() ? Store.parseFileId(fileId) : null;
        if (ref == null) {
            Events.logUnauth("token_bad", "file_id", ip);
            Anomalies.record("wopi_bad_request", Anomalies.WARN, "", ip, "file id", 5);
            Http.sendStatus(resp, 404);
            return;
        }

        // ---- token (the query must have exactly the documented shape, see Http.wopiQueryOk)
        if (!Http.wopiQueryOk(req.getQueryString())) {
            Events.logUnauth("token_bad", "query_shape", ip);
            Anomalies.record("wopi_bad_request", Anomalies.WARN, "", ip, "unexpected query", 5);
            Http.sendStatus(resp, 401);
            return;
        }
        String token = Http.queryParam(req.getQueryString(), "access_token");
        Settings cfg = Settings.get();
        Tokens.Claims c;
        try {
            c = Tokens.verify(Keys.tokenKey(cfg.generation()), token, now);
        } catch (Exception e) {
            c = null;
        }
        if (c == null || !c.file.equals(fileId)) {
            if (c == null) {
                Events.logUnauth("token_bad", token == null ? "missing" : "invalid", ip);
                Anomalies.record("token_bad", Anomalies.WARN, "", ip, "invalid or expired token", 10);
            } else {   // a valid token of a known user, used for another file: keep the user
                String who = Anomalies.clean(c.user, 120);
                Events.log("token_bad", "reason", "other_file", "user", who, "ip", ip);
                Anomalies.record("token_bad", Anomalies.WARN, who, ip, "token for another file", 10);
            }
            Http.sendStatus(resp, 401);
            return;
        }
        Settings.Server s = cfg.server(c.server);
        if (!usable(s)) {
            // removed or disabled: its sessions stop (a disabled server takes no part in anything)
            Events.log("deny", "reason", s == null ? "server" : "server_disabled", "ip", ip);
            Http.sendStatus(resp, 401);
            return;
        }
        Account opener;
        try {
            opener = Http.activeAccount(c.user);
        } catch (Http.Reject r) {
            Events.log("deny", "reason", "account", "ip", ip);
            Http.sendStatus(resp, 401);
            return;
        }
        String user = opener.getName();

        // ---- source address and proof key (on the server the doc server called)
        String base;
        try {
            base = Core.publicBase(opener, cfg);
        } catch (Exception e) {
            Events.log("deny", "reason", "public_url", "user", user);
            Http.sendStatus(resp, 500);
            return;
        }
        if (!forwarded) {
            if (!sourceAllowed(s.allow, strictIp)) {
                if (strictIp == null) {   // fail closed; the address logged here is getRemoteAddr() and may be forged
                    Events.log("ip_deny", "reason", "peer_unknown", "user", user, "server", s.id, "ip", ip);
                } else {
                    Events.log("ip_deny", "user", user, "server", s.id, "ip", ip);
                }
                Anomalies.record("ip_deny", Anomalies.HIGH, user, ip,
                    "doc server " + s.id + (strictIp == null ? ", source address unknown" : ""), 3);
                Http.sendStatus(resp, 403);
                return;
            }
            String why = proof(req, s, token, base, now);
            if (why != null) {
                Events.log("proof_fail", "reason", why, "user", user, "server", s.id, "ip", ip);
                Anomalies.record("proof_fail", Anomalies.HIGH, user, ip, why, 3);
                Http.sendStatus(resp, 401);
                return;
            }
        }
        if (!Http.zimletEnabled(opener)) {
            Events.log("deny", "reason", "not_enabled", "user", user, "ip", ip);
            Http.sendStatus(resp, 401);
            return;
        }
        Account owner;
        boolean local;
        try {
            owner = Store.owner(ref);
            local = Store.local(owner);
        } catch (Http.Reject r) {
            Events.log("deny", "reason", "owner", "user", user, "file", fileId);
            Http.sendStatus(resp, r.status);
            return;
        }
        if (!local) {
            if (forwarded) {
                Http.sendStatus(resp, 400);   // never forward twice
                return;
            }
            Forward.wopi(req, resp, method, rest, owner, user, ip, cfg.maxBytes());
            return;
        }

        // ---- local: permissions again, as the opener on the owner's mailbox
        Store.Meta m;
        try {
            m = Store.meta(opener, owner, ref, cfg.maxBytes());
        } catch (Http.Reject r) {
            Events.log("deny", "reason", "no_access", "user", user, "file", fileId, "ip", ip);
            Anomalies.record("no_access", Anomalies.WARN, user, ip, "", 3);
            Http.sendStatus(resp, r.status == 404 ? 404 : r.status);
            return;
        }
        if (!cfg.formatAllowed(m.ext)) {
            Events.log("deny", "reason", "format", "user", user, "file", m.name);
            Http.sendStatus(resp, 403);
            return;
        }
        // the doc server named in the token is using this file: keep the file's binding to it, or take one up when the
        // current strategy would still send this format there and it is not busy (an old token of a server that is
        // filtered out, drained or full must not pin the file to it). Cached discovery only: no fetch of another server
        // inside a WOPI request (unknown means not adoptable, the file stays unbound)
        // A convert token (Convert, 0.9.1) is not an open document: it neither binds the file nor counts for maxDocs.
        if (c.convert() && (!"ncods".equals(s.kind) || ref.ro())) {
            Events.log("deny", "reason", "convert_token", "user", user, "server", s.id, "ip", ip);
            Http.sendStatus(resp, 401);   // issued only for current documents and NCODS servers
            return;
        }
        if (!c.convert()) {
            boolean mayBind = Bindings.bound(ref.fileId(), now, cfg.routingKey()) == null && Router.mayAdopt(cfg, m.ext, s, Routing.LIVE);
            Bindings.touch(ref.fileId(), s.id, opener.getId(), now, mayBind, cfg.routingKey());
        }
        Connector.Formats f = Connectors.get(s.type).formats(s);
        boolean canWrite = c.edit() && !ref.ro() && !cfg.viewOnly() && m.canWrite && f.canEdit(m.ext);
        String override = req.getHeader("X-WOPI-Override");
        try {
            if ("GET".equals(method) && !contents) {
                checkFileInfo(resp, opener, ref, m, canWrite, base, ncods(s), s != null && "oxool".equals(s.kind), c.convert());
            } else if ("GET".equals(method)) {
                getFile(resp, opener, owner, ref, m, cfg);
            } else if ("POST".equals(method) && contents) {
                if (!"PUT".equals(override)) {
                    Http.sendStatus(resp, 501);
                    return;
                }
                putFile(req, resp, opener, owner, ref, m, canWrite, c, cfg, s, ip, now);
            } else if ("POST".equals(method) && "PUT_RELATIVE".equals(override)) {
                Convert.putRelative(req, resp, opener, owner, ref, c, cfg, s, ip, base);   // 501 unless a convert token
            } else if ("POST".equals(method) && c.convert()) {
                Http.sendStatus(resp, 401);   // a convert token never locks or unlocks
            } else if ("POST".equals(method)) {
                lockOp(req, resp, override == null ? "" : override, ref, m, canWrite, user, ip, now, s.id);
            } else {
                Http.sendStatus(resp, 405);
            }
        } catch (Http.Reject r) {
            Http.sendStatus(resp, r.status);
        }
    }

    /** A server whose tokens are honoured: configured, WOPI, enabled (a disabled server takes no part in anything). */
    static boolean usable(Settings.Server s) {
        return s != null && "wopi".equals(s.type) && s.enabled;
    }

    /** null when the proof is good, otherwise a short reason. */
    private static String proof(HttpServletRequest req, Settings.Server s, String token, String base, long now) {
        String proof = req.getHeader("X-WOPI-Proof");
        String proofOld = req.getHeader("X-WOPI-ProofOld");
        String tsh = req.getHeader("X-WOPI-TimeStamp");
        if (proof == null || tsh == null) {
            return "missing";
        }
        long ts;
        try {
            ts = Long.parseLong(tsh.trim());
        } catch (NumberFormatException e) {
            return "timestamp";
        }
        if (!Proof.fresh(ts, now)) {
            return "timestamp";
        }
        String q = req.getQueryString();
        String url = base + req.getRequestURI() + (q == null ? "" : "?" + q);
        byte[] in = Proof.input(token, url, ts);
        Discovery.Info d = Discovery.get(s);
        if (Proof.check(d.key, d.oldKey, proof, proofOld, in)) {
            return null;
        }
        d = Discovery.refreshForProof(s);   // the server may have rotated its keys
        if (d.key == null) {
            return "no_key";
        }
        return Proof.check(d.key, d.oldKey, proof, proofOld, in) ? null : "signature";
    }

    /**
     * eo: the server is NCODS (Euro-Office). It shows a modal "opened in view mode, the file is locked or your access
     * rights do not allow editing" whenever UserCanWrite is false, even when the document was opened with the view
     * action on purpose (reading pane, View online). For NCODS a read-only session therefore says UserCanWrite true with
     * ReadOnly true: the editor stays read only (its edit permission is UserCanWrite and not ReadOnly) and the view
     * action takes no lock. Display only: every write (PutFile, Lock) is still checked against the access token here.
     */
    private static void checkFileInfo(HttpServletResponse resp, Account opener, Store.Ref ref, Store.Meta m, boolean canWrite,
        String base, boolean eo, boolean oxool, boolean convert) throws IOException {
        try {
            String friendly = opener.getDisplayName();
            JSONObject o = new JSONObject()
                .put("BaseFileName", m.name)
                .put("Size", Math.max(0, m.size))
                .put("Version", String.valueOf(m.version))
                .put("OwnerId", ref.ownerId)
                .put("UserId", opener.getId())
                .put("UserFriendlyName", friendly == null || friendly.trim().isEmpty() ? opener.getName() : friendly)
                .put("UserCanWrite", canWrite || eo)
                .put("ReadOnly", !canWrite)
                // a convert token may send one PutRelativeFile (its converted copy); nobody else writes relative files
                .put("UserCanNotWriteRelative", !convert)
                .put("SupportsLocks", !ref.ro() && !convert)
                .put("SupportsGetLock", !ref.ro() && !convert)
                .put("SupportsUpdate", !ref.ro())
                .put("SupportsRename", false)
                .put("SupportsDeleteFile", false)
                .put("LastModifiedTime", Core.lastModified(m.date, m.version))
                .put("PostMessageOrigin", base);
            if (oxool) {   // OxOOL's watermark module needs it (loading fails without); nobody else
                o.put("UserExtraInfo", new JSONObject().put("mail", opener.getName()));   // gets the e-mail address
            }
            Http.sendJson(resp, 200, o);
        } catch (org.json.JSONException e) {
            Http.sendStatus(resp, 500);
        }
    }

    private static void getFile(HttpServletResponse resp, Account opener, Account owner, Store.Ref ref, Store.Meta m, Settings cfg)
        throws IOException, Http.Reject {
        if (m.size < 0 || m.size > cfg.maxBytes()) {
            Http.sendStatus(resp, 413);
            return;
        }
        resp.setStatus(200);
        resp.setContentType("application/octet-stream");
        Http.noStore(resp);
        resp.setHeader("X-WOPI-ItemVersion", String.valueOf(m.version));
        resp.setContentLengthLong(m.size);
        try (InputStream in = Store.content(opener, owner, ref)) {
            OutputStream out = resp.getOutputStream();
            in.transferTo(out);
        }
    }

    /**
     * NCODS behaviour (read-only CheckFileInfo, conflict copy) only when the administrator chose kind ncods AND the
     * server's cached discovery is of the Euro-Office family (no fetch here). Unknown or other family: the strict
     * behaviour of 0.8.1.
     */
    static boolean ncods(Settings.Server s) {
        if (!"ncods".equals(s.kind)) {
            return false;
        }
        Discovery.Info d = Discovery.peek(s);
        return d != null && "eo".equals(d.family);
    }

    private static String clientTimestamp(HttpServletRequest req) {
        for (String h : TIMESTAMP_HEADERS) {
            String v = req.getHeader(h);
            if (v != null && !v.trim().isEmpty()) {
                return v;
            }
        }
        return null;
    }

    private static void putFile(HttpServletRequest req, HttpServletResponse resp, Account opener, Account owner, Store.Ref ref,
        Store.Meta m, boolean canWrite, Tokens.Claims c, Settings cfg, Settings.Server s, String ip, long now)
        throws IOException, Http.Reject {
        String user = opener.getName();
        if (!canWrite) {
            String reason = ref.att ? "attachment" : ref.ver > 0 ? "revision" : !c.edit() ? "view_token" : cfg.viewOnly() ? "view_only" : "perm";
            Events.log("deny", "reason", reason, "op", "save", "user", user, "file", m.name, "ip", ip);
            Anomalies.record("save_denied", Anomalies.WARN, user, ip, reason, 3);
            Http.sendStatus(resp, 401);
            return;
        }
        long len = req.getContentLengthLong();
        if (len > cfg.maxBytes()) {
            Events.log("deny", "reason", "size", "op", "save", "user", user, "file", m.name);
            Http.sendStatus(resp, 413);
            return;
        }
        String lock = req.getHeader("X-WOPI-Lock");
        synchronized (Store.writeLock(ref)) {
            String cur = Locks.current(ref.fileId(), now);
            if (cur != null && !cur.equals(lock)) {
                Events.log("conflict", "reason", "lock", "user", user, "file", m.name);
                resp.setHeader("X-WOPI-Lock", cur);
                resp.setHeader("X-WOPI-LockFailureReason", "locked by another session");
                Http.sendStatus(resp, 409);
                return;
            }
            String ts0 = clientTimestamp(req);
            Document d = Store.doc(opener, owner, ref.id);   // read inside the write lock: current size and version
            if (cur == null && d.getSize() > 0 && ts0 == null) {
                // a non-empty file that is not locked is written only when the editor says which version it edited
                // (time stamp compared below); without lock and time stamp a session could overwrite newer saves.
                // (OxOOL does not lock when the document was first opened read-only, e.g. in the reading pane, and
                // an editor joins later: that save carries the time stamp and goes through.)
                Events.log("conflict", "reason", "not_locked", "user", user, "file", m.name);
                resp.setHeader("X-WOPI-Lock", "");
                resp.setHeader("X-WOPI-LockFailureReason", "not locked");
                Http.sendStatus(resp, 409);
                return;
            }
            String current = Core.lastModified(d.getDate(), d.getVersion());
            String ts = clientTimestamp(req);
            if (ts == null) {
                Events.log("save_unchecked", "reason", "no_timestamp", "user", user, "file", d.getName(), "version",
                    String.valueOf(d.getVersion()));
            }
            if (ts != null && !Core.sameTime(ts, current)) {
                if (ncods(s) && "true".equalsIgnoreCase(req.getHeader("X-LOOL-WOPI-IsExitSave"))) {
                    // NCODS saves only when the last editor has left and shows no conflict to anybody: after a 409
                    // it keeps the edit as a "backup copy" on the server that the next editor gets instead of the
                    // newer Briefcase version. Keep the edit as a separate document next to it instead.
                    conflictCopy(req, resp, opener, owner, d, cfg, s, user, ip);
                    return;
                }
                Events.log("conflict", "reason", "newer_version", "user", user, "file", d.getName(), "version",
                    String.valueOf(d.getVersion()));
                Http.sendJson(resp, 409, CONFLICT);
                return;
            }
            Document nd;
            try (InputStream in = new Store.Limited(req.getInputStream(), cfg.maxBytes())) {
                nd = Store.addRevision(opener, owner, d, in);
            } catch (ServiceException e) {
                if (ServiceException.PERM_DENIED.equals(e.getCode())) {
                    Events.log("deny", "reason", "perm", "op", "save", "user", user, "file", m.name, "ip", ip);
                    Http.sendStatus(resp, 401);
                    return;
                }
                if (e.getCause() instanceof IOException || String.valueOf(e.getMessage()).contains("too large")) {
                    Http.sendStatus(resp, 413);
                    return;
                }
                Events.log("deny", "reason", "store_error", "op", "save", "user", user, "file", m.name);
                Http.sendStatus(resp, 500);
                return;
            }
            int ver = nd.getVersion();
            String autosave = null;
            for (String h : new String[] { "X-OXOOL-WOPI-IsAutosave", "X-COOL-WOPI-IsAutosave", "X-LOOL-WOPI-IsAutosave" }) {
                if (autosave == null) {
                    autosave = req.getHeader(h);   // OxOOL, Collabora Online, older LibreOffice Online
                }
            }
            Events.log("save", "user", user, "file", nd.getName(), "version", String.valueOf(ver), "server", s.id, "autosave",
                String.valueOf("true".equals(autosave)));
            Events.session("save", user, nd.getName(), "edit", s.id);
            resp.setHeader("X-WOPI-ItemVersion", String.valueOf(ver));
            try {
                Http.sendJson(resp, 200, new JSONObject().put("LastModifiedTime", Core.lastModified(nd.getDate(), ver)));
            } catch (org.json.JSONException e) {
                Http.sendStatus(resp, 200);
            }
        }
    }

    /** NCODS exit save of an outdated version: the content becomes a new document next to d (see putFile). */
    private static void conflictCopy(HttpServletRequest req, HttpServletResponse resp, Account opener, Account owner, Document d,
        Settings cfg, Settings.Server s, String user, String ip) throws IOException {
        Document copy;
        try (InputStream in = new Store.Limited(req.getInputStream(), cfg.maxBytes())) {
            copy = Store.conflictCopy(opener, owner, d, Names.conflictLabel(Core.lang(opener)), in);
        } catch (ServiceException | IOException e) {
            // no right to create items in the folder, quota, too many copies, too large: the edit stays on NCODS only
            // (its backup copy); the administrator should know
            String why = e instanceof ServiceException ? ((ServiceException) e).getCode() : "io";
            Events.log("conflict", "reason", "newer_version", "user", user, "file", d.getName(), "version",
                String.valueOf(d.getVersion()), "copy", "failed", "why", why);
            String reason = ServiceException.PERM_DENIED.equals(why) ? "no permission to add files to the folder"
                : String.valueOf(why).contains("QUOTA") ? "mailbox quota" : "io".equals(why) ? "too large or not readable" : "store error";
            Anomalies.record("conflict_copy_failed", Anomalies.WARN, user, ip, d.getName() + ": " + reason);
            Http.sendJson(resp, 409, CONFLICT);
            return;
        }
        Events.log("conflict", "reason", "newer_version", "user", user, "file", d.getName(), "version",
            String.valueOf(d.getVersion()), "copy", copy.getName(), "server", s.id);
        Events.session("save", user, copy.getName(), "edit", s.id);
        try {
            Http.sendJson(resp, 200, new JSONObject().put("LastModifiedTime", Core.lastModified(d.getDate(), d.getVersion())));
        } catch (org.json.JSONException e) {
            Http.sendStatus(resp, 200);
        }
    }

    private static void lockOp(HttpServletRequest req, HttpServletResponse resp, String op, Store.Ref ref, Store.Meta m,
        boolean canWrite, String user, String ip, long now, String serverId) throws IOException {
        if (ref.ro()) {   // attachments and older versions: read only, no locks
            Http.sendStatus(resp, op.equals("GET_LOCK") || op.equals("LOCK") || op.equals("UNLOCK") || op.equals("REFRESH_LOCK")
                ? 401 : 501);
            return;
        }
        String fid = ref.fileId();
        String lock = req.getHeader("X-WOPI-Lock");
        Locks.Result r;
        switch (op) {
            case "GET_LOCK": {
                String cur = Locks.current(fid, now);
                resp.setHeader("X-WOPI-Lock", cur == null ? "" : cur);
                Http.sendStatus(resp, 200);
                return;
            }
            case "LOCK": {
                // canWrite must stay the first check: NCODS read-only sessions get UserCanWrite true in CheckFileInfo
                // (see checkFileInfo), so this is what refuses their locks
                if (!canWrite) {
                    Http.sendStatus(resp, 401);
                    return;
                }
                if (!Locks.validId(lock)) {
                    Http.sendStatus(resp, 400);
                    return;
                }
                String old = req.getHeader("X-WOPI-OldLock");
                if (old != null) {   // UnlockAndRelock
                    r = Locks.replaceWopiLock(fid, old, lock, now, serverId);
                } else {
                    r = Locks.acquireWopiLock(fid, lock, now, serverId);
                }
                break;
            }
            case "REFRESH_LOCK":
                // canWrite first, as for LOCK (NCODS read-only sessions)
                if (!canWrite) {
                    Http.sendStatus(resp, 401);
                    return;
                }
                if (!Locks.validId(lock)) {
                    Http.sendStatus(resp, 400);
                    return;
                }
                r = Locks.refreshWopiLock(fid, lock, now);
                break;
            case "UNLOCK":
                // releasing one's own lock is always allowed (also after the share was revoked)
                if (!Locks.validId(lock)) {
                    Http.sendStatus(resp, 400);
                    return;
                }
                r = Locks.releaseWopiLock(fid, lock, now);
                break;
            case "PUT_RELATIVE":
            case "RENAME_FILE":
            case "DELETE":
            case "PUT_USER_INFO":
            default:
                Http.sendStatus(resp, 501);
                return;
        }
        if (r.ok) {
            resp.setHeader("X-WOPI-ItemVersion", String.valueOf(m.version));
            Http.sendStatus(resp, 200);
        } else {
            resp.setHeader("X-WOPI-Lock", r.current);
            resp.setHeader("X-WOPI-LockFailureReason", r.current.isEmpty() ? "not locked" : "locked by another session");
            Http.sendStatus(resp, 409);
        }
    }
}
