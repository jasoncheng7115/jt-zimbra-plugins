package io.github.jasoncheng7115.zbrdoc;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.mail.internet.MimeMessage;
import javax.mail.internet.MimePart;

import org.json.JSONObject;

import com.zimbra.common.service.ServiceException;
import com.zimbra.cs.account.Account;
import com.zimbra.cs.account.Provisioning;
import com.zimbra.cs.mailbox.ACL;
import com.zimbra.cs.mailbox.Document;
import com.zimbra.cs.mailbox.Folder;
import com.zimbra.cs.mailbox.MailItem;
import com.zimbra.cs.mailbox.MailServiceException;
import com.zimbra.cs.mailbox.Mailbox;
import com.zimbra.cs.mailbox.MailboxManager;
import com.zimbra.cs.mailbox.Message;
import com.zimbra.cs.mailbox.Mountpoint;
import com.zimbra.cs.mailbox.OperationContext;
import com.zimbra.cs.mime.Mime;

/**
 * Briefcase documents and mail attachments, always read and written as the OPENER on the OWNER's mailbox
 * (new OperationContext(opener)): Zimbra itself applies the share permissions (read-only share → no write,
 * revoked share → no access), so nothing is decided from client input. The owner's mailbox must be on this
 * mailbox server; callers forward to the owner's server otherwise ({@link Forward}).
 *
 * File ids (the same for everybody who opens the same document, so they share one editing session):
 *   d.&lt;owner zimbraId&gt;.&lt;item id&gt;            Briefcase document
 *   a.&lt;owner zimbraId&gt;.&lt;message id&gt;.&lt;part&gt;  mail attachment (read only)
 *   r.&lt;owner zimbraId&gt;.&lt;item id&gt;.&lt;version&gt;  an older version of a Briefcase document (read only)
 */
final class Store {

    /** "123" or "&lt;owner zimbraId&gt;:123" as the Zimbra clients send them. */
    static final Pattern CLIENT_ID = Pattern.compile("^(?:([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}):)?([1-9][0-9]{0,9})$");
    static final Pattern PART = Pattern.compile("^[1-9][0-9]{0,2}(\\.[1-9][0-9]{0,2}){0,9}$");
    private static final Pattern FILE_ID = Pattern.compile(
        "^([da])\\.([0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12})\\.([1-9][0-9]{0,9})(?:\\.([1-9][0-9]{0,2}(?:\\.[1-9][0-9]{0,2}){0,9}))?$");

    private static final Pattern REV_ID = Pattern.compile(
        "^r\\.([0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12})\\.([1-9][0-9]{0,9})\\.([1-9][0-9]{0,6})$");
    static final int MAX_VERSION = 9_999_999;

    private Store() {
    }

    /** A parsed file id. */
    static final class Ref {
        final boolean att;
        final String ownerId;
        final int id;
        final String part;
        final int ver;   // > 0: that older version of a document (read only); 0: the current document or an attachment

        Ref(boolean att, String ownerId, int id, String part) {
            this(att, ownerId, id, part, 0);
        }

        Ref(boolean att, String ownerId, int id, String part, int ver) {
            this.att = att;
            this.ownerId = ownerId.toLowerCase(Locale.ROOT);
            this.id = id;
            this.part = part;
            this.ver = att ? 0 : Math.max(0, ver);
        }

        /** read only whatever the permissions: attachments and older versions */
        boolean ro() {
            return att || ver > 0;
        }

        String fileId() {
            if (ver > 0) {
                return "r." + ownerId + "." + id + "." + ver;
            }
            return (att ? "a." : "d.") + ownerId + "." + id + (att ? "." + part : "");
        }
    }

    /** null when the file id is not well-formed. */
    static Ref parseFileId(String fileId) {
        if (fileId == null) {
            return null;
        }
        Matcher rv = REV_ID.matcher(fileId);
        if (rv.matches()) {
            try {
                return new Ref(false, rv.group(1), Integer.parseInt(rv.group(2)), null, Integer.parseInt(rv.group(3)));
            } catch (NumberFormatException e) {
                return null;
            }
        }
        Matcher m = FILE_ID.matcher(fileId);
        if (!m.matches()) {
            return null;
        }
        boolean att = m.group(1).equals("a");
        if (att != (m.group(4) != null)) {
            return null;
        }
        try {
            return new Ref(att, m.group(2), Integer.parseInt(m.group(3)), m.group(4));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** A document version from the client: 1..MAX_VERSION, or 0 for "the current one". -1 when malformed. */
    static int clientVersion(Object v) {
        if (v == null || v == org.json.JSONObject.NULL) {
            return 0;
        }
        if (!(v instanceof Integer) && !(v instanceof Long) && !(v instanceof String)) {
            return -1;
        }
        String t = String.valueOf(v).trim();
        if (!t.matches("[1-9][0-9]{0,6}")) {
            return -1;
        }
        int n = Integer.parseInt(t);
        return n <= MAX_VERSION ? n : -1;
    }

    /** Client id ("123" / "owner:123") → Ref; the owner defaults to the user. null when malformed. */
    static Ref fromClient(String clientId, String userId, boolean att, String part) {
        if (clientId == null) {
            return null;
        }
        Matcher m = CLIENT_ID.matcher(clientId.trim());
        if (!m.matches() || (att && (part == null || !PART.matcher(part).matches()))) {
            return null;
        }
        try {
            return new Ref(att, m.group(1) != null ? m.group(1) : userId, Integer.parseInt(m.group(2)), att ? part : null);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** What the opener may know about the file. */
    static final class Meta {
        String name = "", ext = "";
        long size;           // -1: larger than the limit
        int version = 1;
        long date;
        boolean canWrite;

        JSONObject toJson() throws org.json.JSONException {
            return new JSONObject().put("name", name).put("size", size).put("version", version).put("date", date)
                .put("canWrite", canWrite);
        }

        static Meta fromJson(JSONObject o) {
            Meta m = new Meta();
            m.name = o.optString("name", "");
            m.ext = Names.ext(m.name);
            m.size = o.optLong("size", -1);
            m.version = o.optInt("version", 1);
            m.date = o.optLong("date", 0);
            m.canWrite = o.optBoolean("canWrite", false);
            return m;
        }
    }

    /** Owner account (must exist and be active), or a Reject 404. */
    static Account owner(Ref r) throws Http.Reject {
        try {
            Provisioning prov = Provisioning.getInstance();
            Account a = prov.getAccountById(r.ownerId);
            if (a != null && Provisioning.ACCOUNT_STATUS_ACTIVE.equals(a.getAccountStatus(prov))) {
                return a;
            }
        } catch (Exception e) {
            // fall through
        }
        throw new Http.Reject(404, "not_found");
    }

    static boolean local(Account owner) throws Http.Reject {
        try {
            return Provisioning.onLocalServer(owner);
        } catch (ServiceException e) {
            throw new Http.Reject(503, "server");
        }
    }

    private static Mailbox mailbox(Account owner) throws ServiceException {
        return MailboxManager.getInstance().getMailboxByAccount(owner);
    }

    /** Access as the opener; NO_SUCH_* and PERM_DENIED both become 404 (no existence oracle). */
    static Document doc(Account opener, Account owner, int id) throws Http.Reject {
        try {
            return mailbox(owner).getDocumentById(new OperationContext(opener), id);
        } catch (ServiceException e) {
            throw new Http.Reject(404, "not_found");
        }
    }

    /** One older (or the current) version of a document, as the opener; missing or no access: 404. */
    static Document revision(Account opener, Account owner, int id, int ver) throws Http.Reject {
        try {
            MailItem it = mailbox(owner).getItemRevision(new OperationContext(opener), id, MailItem.Type.DOCUMENT, ver);
            if (it instanceof Document) {
                return (Document) it;
            }
        } catch (ServiceException e) {
            // fall through
        }
        throw new Http.Reject(404, "not_found");
    }

    static boolean canWrite(Account opener, Account owner, int id) {
        try {
            short p = mailbox(owner).getEffectivePermissions(new OperationContext(opener), id, MailItem.Type.DOCUMENT);
            return (p & ACL.RIGHT_WRITE) != 0;
        } catch (ServiceException e) {
            return false;
        }
    }

    static Message message(Account opener, Account owner, int id) throws Http.Reject {
        try {
            return mailbox(owner).getMessageById(new OperationContext(opener), id);
        } catch (ServiceException e) {
            throw new Http.Reject(404, "not_found");
        }
    }

    static MimePart part(Message m, String part) throws Http.Reject {
        try {
            MimeMessage mm = m.getMimeMessage();
            MimePart p = Mime.getMimePart(mm, part);
            if (p == null) {
                throw new Http.Reject(404, "not_found");
            }
            return p;
        } catch (Http.Reject r) {
            throw r;
        } catch (Exception e) {
            throw new Http.Reject(404, "not_found");
        }
    }

    /** Meta of a document or an attachment, as the opener. Owner mailbox local. */
    static Meta meta(Account opener, Account owner, Ref r, long maxBytes) throws Http.Reject {
        Meta m = new Meta();
        if (r.ver > 0) {
            Document cur = doc(opener, owner, r.id);   // the opener must be able to read the document itself
            Document d = revision(opener, owner, r.id, r.ver);
            m.name = Names.withVersion(cur.getName(), r.ver);
            m.ext = Names.ext(cur.getName());
            m.size = d.getSize();
            m.version = r.ver;
            m.date = d.getDate();
            m.canWrite = false;   // older versions are read only, always
            return m;
        } else if (!r.att) {
            Document d = doc(opener, owner, r.id);
            m.name = d.getName();
            m.size = d.getSize();
            m.version = d.getVersion();
            m.date = d.getDate();
            m.canWrite = canWrite(opener, owner, r.id);
        } else {
            Message msg = message(opener, owner, r.id);
            MimePart p = part(msg, r.part);
            String fn = Mime.getFilename(p);
            m.name = fn == null ? "" : Names.sanitize(fn);
            m.size = countBytes(p, maxBytes);
            m.version = 1;
            m.date = msg.getDate();
            m.canWrite = false;   // attachments are read only, always
        }
        m.ext = Names.ext(m.name);
        return m;
    }

    /** Decoded size of a part, -1 when larger than max. */
    static long countBytes(MimePart p, long max) throws Http.Reject {
        try (InputStream in = p.getInputStream()) {
            byte[] buf = new byte[65536];
            long n = 0;
            int r;
            while ((r = in.read(buf)) != -1) {
                n += r;
                if (n > max) {
                    return -1;
                }
            }
            return n;
        } catch (Exception e) {
            throw new Http.Reject(404, "not_found");
        }
    }

    static InputStream content(Account opener, Account owner, Ref r) throws Http.Reject {
        try {
            if (r.ver > 0) {
                doc(opener, owner, r.id);
                return revision(opener, owner, r.id, r.ver).getContentStream();
            }
            if (!r.att) {
                return doc(opener, owner, r.id).getContentStream();
            }
            return part(message(opener, owner, r.id), r.part).getInputStream();
        } catch (Http.Reject x) {
            throw x;
        } catch (Exception e) {
            throw new Http.Reject(404, "not_found");
        }
    }

    /** One writer at a time per document on this server (check + new revision are atomic here). */
    static Object writeLock(Ref r) {
        return ("jt-zbr-doc-write|" + r.fileId()).intern();
    }

    /** New revision as the opener; Zimbra refuses it when the opener has no write permission. */
    static Document addRevision(Account opener, Account owner, Document d, InputStream in) throws ServiceException {
        return mailbox(owner).addDocumentRevision(new OperationContext(opener), d.getId(), opener.getName(), d.getName(),
            "jt-zbr-doc", in);
    }

    /**
     * A new document next to d (same folder, as the opener) that keeps content which could not become a revision of d
     * because d changed meanwhile: "name (conflicting edit).ext", numbered when taken. Zimbra checks the opener's right
     * to create items in that folder. Returns the new document; throws ServiceException (no permission, name race).
     */
    static Document conflictCopy(Account opener, Account owner, Document d, String label, InputStream in) throws ServiceException {
        Mailbox mb = mailbox(owner);
        OperationContext oc = new OperationContext(opener);
        Set<String> taken = new HashSet<>();
        for (Document x : mb.getDocumentList(oc, d.getFolderId())) {
            taken.add(x.getName().toLowerCase(Locale.ROOT));
        }
        String name = Names.conflictCopy(d.getName(), label, 1);
        for (int n = 2; taken.contains(name.toLowerCase(Locale.ROOT)) && n < 200; n++) {
            name = Names.conflictCopy(d.getName(), label, n);
        }
        return mb.createDocument(oc, d.getFolderId(), name, d.getContentType(), opener.getName(), "jt-zbr-doc: conflicting edit", in);
    }

    // ---------------------------------------------------------------- converted copies (PLAN 14)

    /**
     * May the opener add items to the folder of document id (in the owner's mailbox)? Zimbra's effective permissions
     * as the opener (the owner has every right); false when the document cannot be read.
     */
    static boolean canInsert(Account opener, Account owner, int id) {
        try {
            Document d = doc(opener, owner, id);
            short p = mailbox(owner).getEffectivePermissions(new OperationContext(opener), d.getFolderId(), MailItem.Type.FOLDER);
            return (p & ACL.RIGHT_INSERT) != 0;
        } catch (Http.Reject | ServiceException e) {
            return false;
        }
    }

    /** Does document id's note end with "[marker]" (the copy made with that convert token)? Read as the opener. */
    static boolean hasMarker(Account opener, Account owner, int id, String marker) {
        try {
            return noteHasMarker(doc(opener, owner, id).getDescription(), marker);
        } catch (Http.Reject e) {
            return false;
        }
    }

    /** A document note ending with "[marker]", for a well-formed marker only. */
    static boolean noteHasMarker(String note, String marker) {
        return note != null && Convert.validMarker(marker) && note.endsWith("[" + marker + "]");
    }

    /** A converted copy: its item id and name; existed true when an earlier call with the same marker made it. */
    static final class Copy {
        final int id;
        final String name;
        final boolean existed;

        Copy(int id, String name, boolean existed) {
            this.id = id;
            this.name = name;
            this.existed = existed;
        }
    }

    /** The note on a converted copy; the marker ties it to one convert token (restart-safe "once"). */
    static String convertNote(String sourceName, String marker) {
        String n = Anomalies.clean(sourceName, 200);
        return "jt-zbr-doc: converted from " + n + " [" + marker + "]";
    }

    /**
     * The document converted from d into the target format: a NEW document in d's folder (the owner's mailbox), created
     * as the opener (Zimbra checks the right to add items there), named by {@link Names#converted}, numbered when the
     * name is taken; nothing is ever overwritten. A document in that folder whose note carries the marker already is
     * the copy of an earlier call with the same token: returned (existed) without writing anything.
     * content: opens the (already spooled) content again for each attempt.
     */
    static Copy convertCopy(Account opener, Account owner, Document d, String target, String marker,
        java.util.concurrent.Callable<InputStream> content) throws ServiceException, IOException {
        Mailbox mb = mailbox(owner);
        OperationContext oc = new OperationContext(opener);
        Set<String> taken = new HashSet<>();
        String tag = "[" + marker + "]";
        for (Document x : mb.getDocumentList(oc, d.getFolderId())) {
            String desc = x.getDescription();
            if (desc != null && desc.endsWith(tag)) {
                return new Copy(x.getId(), x.getName(), true);
            }
            taken.add(x.getName().toLowerCase(Locale.ROOT));
        }
        String base = Names.converted(d.getName(), target);
        String name = base;
        int n = 1;
        String ct = contentType(target, null);
        String note = convertNote(d.getName(), marker);
        for (int attempt = 0; attempt < 200; attempt++) {
            if (taken.contains(name.toLowerCase(Locale.ROOT))) {
                name = Names.numbered(base, ++n);
                continue;
            }
            try (InputStream in = content.call()) {
                Document c = mb.createDocument(oc, d.getFolderId(), name, ct, opener.getName(), note, in);
                return new Copy(c.getId(), c.getName(), false);
            } catch (ServiceException e) {
                if (MailServiceException.ALREADY_EXISTS.equals(e.getCode())) {
                    taken.add(name.toLowerCase(Locale.ROOT));
                    name = Names.numbered(base, ++n);
                    continue;
                }
                throw e;
            } catch (IOException e) {
                throw e;
            } catch (Exception e) {
                throw new IOException("content");
            }
        }
        throw ServiceException.FAILURE("no free name", null);
    }

    // ---------------------------------------------------------------- save attachment to Briefcase

    static final class Saved {
        final String clientId, name;
        final int version;

        Saved(String clientId, String name, int version) {
            this.clientId = clientId;
            this.name = name;
            this.version = version;
        }
    }

    private static final Map<String, String> TYPES = Map.ofEntries(
        Map.entry("docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document"),
        Map.entry("xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"),
        Map.entry("pptx", "application/vnd.openxmlformats-officedocument.presentationml.presentation"),
        Map.entry("odt", "application/vnd.oasis.opendocument.text"),
        Map.entry("ods", "application/vnd.oasis.opendocument.spreadsheet"),
        Map.entry("odp", "application/vnd.oasis.opendocument.presentation"),
        Map.entry("odg", "application/vnd.oasis.opendocument.graphics"),
        Map.entry("doc", "application/msword"),
        Map.entry("xls", "application/vnd.ms-excel"),
        Map.entry("ppt", "application/vnd.ms-powerpoint"),
        Map.entry("rtf", "application/rtf"),
        Map.entry("csv", "text/csv"),
        Map.entry("txt", "text/plain"),
        Map.entry("pdf", "application/pdf"),
        Map.entry("dotx", "application/vnd.openxmlformats-officedocument.wordprocessingml.template"),
        Map.entry("docm", "application/vnd.ms-word.document.macroEnabled.12"),
        Map.entry("dotm", "application/vnd.ms-word.template.macroEnabled.12"),
        Map.entry("dot", "application/msword"),
        Map.entry("xltx", "application/vnd.openxmlformats-officedocument.spreadsheetml.template"),
        Map.entry("xlsm", "application/vnd.ms-excel.sheet.macroEnabled.12"),
        Map.entry("xlsb", "application/vnd.ms-excel.sheet.binary.macroEnabled.12"),
        Map.entry("xltm", "application/vnd.ms-excel.template.macroEnabled.12"),
        Map.entry("xlt", "application/vnd.ms-excel"),
        Map.entry("potx", "application/vnd.openxmlformats-officedocument.presentationml.template"),
        Map.entry("ppsx", "application/vnd.openxmlformats-officedocument.presentationml.slideshow"),
        Map.entry("pptm", "application/vnd.ms-powerpoint.presentation.macroEnabled.12"),
        Map.entry("potm", "application/vnd.ms-powerpoint.template.macroEnabled.12"),
        Map.entry("pps", "application/vnd.ms-powerpoint"),
        Map.entry("pot", "application/vnd.ms-powerpoint"),
        Map.entry("ott", "application/vnd.oasis.opendocument.text-template"),
        Map.entry("ots", "application/vnd.oasis.opendocument.spreadsheet-template"),
        Map.entry("otp", "application/vnd.oasis.opendocument.presentation-template"),
        Map.entry("otg", "application/vnd.oasis.opendocument.graphics-template"),
        Map.entry("fodt", "application/vnd.oasis.opendocument.text-flat-xml"),
        Map.entry("fods", "application/vnd.oasis.opendocument.spreadsheet-flat-xml"),
        Map.entry("fodp", "application/vnd.oasis.opendocument.presentation-flat-xml"),
        Map.entry("vsdx", "application/vnd.ms-visio.drawing"),
        Map.entry("vsd", "application/vnd.visio"));

    /**
     * Content type of a file saved to the Briefcase: only from the fixed extension table, never the type the sender
     * of the mail chose (that could be a type a browser runs, such as SVG or XHTML); unknown extensions get
     * application/octet-stream.
     */
    static String contentType(String ext, String partType) {
        String t = ext == null ? null : TYPES.get(ext.toLowerCase(Locale.ROOT));
        return t != null ? t : "application/octet-stream";
    }

    /**
     * Copies an attachment into a Briefcase folder, as the user (Zimbra checks the insert right on shared folders).
     * folderClientId: null → Briefcase (16); "123" or "owner:123"; a mountpoint is followed to its owner.
     * A name already in the folder gets " (2)", " (3)", ... .
     */
    static Saved saveAttachment(Account user, Ref att, Account msgOwner, String folderClientId, String wantedName, long maxBytes)
        throws Http.Reject {
        Message msg = message(user, msgOwner, att.id);
        MimePart p = part(msg, att.part);
        String fn = Mime.getFilename(p);
        String orig = Names.sanitize(fn == null ? "" : fn);
        String ext = Names.ext(orig);
        String name = orig;
        if (wantedName != null && !wantedName.trim().isEmpty()) {
            name = Names.sanitize(wantedName);
            if (!Names.ext(name).equals(ext)) {   // the format is the attachment's, whatever name is asked for
                name = Names.sanitize(name + (ext.isEmpty() ? "" : "." + ext));
            }
        }
        long size = countBytes(p, maxBytes);
        if (size < 0) {
            throw new Http.Reject(413, "size");
        }
        String partType;
        try {
            partType = p.getContentType();
        } catch (Exception e) {
            partType = null;
        }
        // target folder
        Ref f = fromClient(folderClientId == null || folderClientId.isEmpty() ? String.valueOf(Mailbox.ID_FOLDER_BRIEFCASE)
            : folderClientId, user.getId(), false, null);
        if (f == null) {
            throw new Http.Reject(400, "folder");
        }
        Account fOwner = owner(f);
        int folderId = f.id;
        try {
            if (fOwner.getId().equalsIgnoreCase(user.getId())) {
                MailItem it = mailbox(user).getItemById(new OperationContext(user), folderId, MailItem.Type.UNKNOWN);
                if (it instanceof Mountpoint) {
                    Mountpoint mp = (Mountpoint) it;
                    fOwner = owner(new Ref(false, mp.getOwnerId(), mp.getRemoteId(), null));
                    folderId = mp.getRemoteId();
                }
            }
        } catch (ServiceException e) {
            throw new Http.Reject(404, "folder");
        }
        if (!local(fOwner)) {
            throw new Http.Reject(400, "remote");   // v1: the target folder's owner must be on this mailbox server
        }
        Mailbox mb;
        OperationContext oc = new OperationContext(user);
        Set<String> taken = new HashSet<>();
        try {
            mb = mailbox(fOwner);
            Folder folder = mb.getFolderById(oc, folderId);
            if (folder.getDefaultView() != MailItem.Type.DOCUMENT) {
                throw new Http.Reject(400, "folder");
            }
            for (Document d : mb.getDocumentList(oc, folderId)) {
                taken.add(d.getName().toLowerCase(Locale.ROOT));
            }
        } catch (ServiceException e) {
            throw new Http.Reject(404, "folder");
        }
        String ct = contentType(ext, partType);
        String candidate = name;
        int n = 1;
        for (int attempt = 0; attempt < 200; attempt++) {
            if (taken.contains(candidate.toLowerCase(Locale.ROOT))) {
                candidate = Names.numbered(name, ++n);
                continue;
            }
            try (InputStream in = new Limited(p.getInputStream(), maxBytes)) {
                Document d = mb.createDocument(oc, folderId, candidate, ct, user.getName(), "jt-zbr-doc: saved from mail", in);
                String cid = fOwner.getId().equalsIgnoreCase(user.getId()) ? String.valueOf(d.getId()) : fOwner.getId() + ":" + d.getId();
                return new Saved(cid, d.getName(), d.getVersion());
            } catch (ServiceException e) {
                if (MailServiceException.ALREADY_EXISTS.equals(e.getCode())) {
                    taken.add(candidate.toLowerCase(Locale.ROOT));
                    candidate = Names.numbered(name, ++n);
                    continue;
                }
                if (ServiceException.PERM_DENIED.equals(e.getCode())) {
                    throw new Http.Reject(403, "perm");
                }
                throw new Http.Reject(500, "save");
            } catch (Exception e) {
                throw new Http.Reject(500, "save");
            }
        }
        throw new Http.Reject(409, "name");
    }

    /** An InputStream that fails once more than max bytes were read. */
    static final class Limited extends FilterInputStream {
        private final long max;
        private long n;

        Limited(InputStream in, long max) {
            super(in);
            this.max = max;
        }

        @Override
        public int read() throws IOException {
            int b = super.read();
            if (b >= 0 && ++n > max) {
                throw new IOException("too large");
            }
            return b;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            int r = super.read(b, off, len);
            if (r > 0 && (n += r) > max) {
                throw new IOException("too large");
            }
            return r;
        }

        long count() {
            return n;
        }
    }
}
