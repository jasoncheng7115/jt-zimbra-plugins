package io.github.jasoncheng7115.zbrdir;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.text.Normalizer;
import java.util.EnumSet;
import java.util.Set;

import javax.servlet.http.HttpServletResponse;

import org.json.JSONObject;

/** Small helpers shared by the extension: files, hashing, text cleaning, HTTP replies. */
final class Util {

    private Util() {
    }

    /** All plugin data lives here (SPEC 8.1.1). Directory 0700, files 0600, owner zimbra. */
    static final Path DIR = Paths.get("/opt/zimbra/conf/jt-zbr-dir");
    static final Path KEYS = DIR.resolve("keys");

    static final SecureRandom RNG = new SecureRandom();

    private static final Set<PosixFilePermission> FILE_600 = PosixFilePermissions.fromString("rw-------");
    private static final Set<PosixFilePermission> DIR_700 = PosixFilePermissions.fromString("rwx------");

    /** Longest file name safeChild accepts. */
    static final int MAX_NAME = 128;

    /**
     * A file directly inside base for a name that is not a constant (an exporter key id, a day, a hash). The name may
     * hold only a-z A-Z 0-9 . _ - (no separator, not "." or "..", no leading dot, at most MAX_NAME characters); the
     * result is resolved, normalised and checked to be a direct child of the normalised base. Throws otherwise, so no
     * value from a request can point a read, write or delete elsewhere.
     */
    static Path safeChild(Path base, String name) throws IOException {
        if (name == null || name.isEmpty() || name.length() > MAX_NAME || name.charAt(0) == '.') {
            throw new IOException("bad file name");
        }
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (!((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '.' || c == '_' || c == '-')) {
                throw new IOException("bad file name");
            }
        }
        Path b = base.toAbsolutePath().normalize();
        Path p = b.resolve(name).normalize();
        if (!p.startsWith(b) || !b.equals(p.getParent())) {
            throw new IOException("bad file name");
        }
        return p;
    }

    /**
     * p made absolute and normalised, checked to stay under root (the plugin's data directory DIR for every write):
     * throws otherwise. Package private with a root parameter only so the unit test can check it.
     */
    static Path under(Path root, Path p) throws IOException {
        Path r = root.toAbsolutePath().normalize();
        Path n = p.toAbsolutePath().normalize();
        if (!n.startsWith(r)) {
            throw new IOException("path outside " + r + ": " + logSafe(String.valueOf(p), 200));
        }
        return n;
    }

    /** Creates (if needed) a directory under DIR and sets it to 0700; any other place throws. */
    static void ensureDir(Path d) throws IOException {
        Path n = under(DIR, d);
        if (!Files.isDirectory(n)) {
            Files.createDirectories(n);
        }
        Files.setPosixFilePermissions(n, DIR_700);
    }

    /** Writes via a temp file in the same directory and an atomic rename; the file is 0600 from the start. Only files
     *  under DIR can be written (anything else throws). */
    static void writeAtomic(Path target, byte[] data) throws IOException {
        Path p = under(DIR, target);
        Path dir = p.getParent();
        if (dir == null || dir.equals(p)) {
            throw new IOException("no parent directory: " + p);
        }
        ensureDir(dir);
        Path tmp = Files.createTempFile(dir, ".tmp-", ".part",
            PosixFilePermissions.asFileAttribute(FILE_600));
        try {
            try (java.nio.channels.FileChannel ch = java.nio.channels.FileChannel.open(tmp,
                java.nio.file.StandardOpenOption.WRITE, java.nio.file.StandardOpenOption.TRUNCATE_EXISTING)) {
                java.nio.ByteBuffer buf = java.nio.ByteBuffer.wrap(data);
                while (buf.hasRemaining()) { // a nearly full disk writes part of it without an error
                    if (ch.write(buf) <= 0 && buf.hasRemaining()) {
                        throw new IOException("short write (disk full?)");
                    }
                }
                ch.force(true);
            }
            if (Files.size(tmp) != data.length) {
                throw new IOException("short write (disk full?)"); // never rename a cut-off file over a good one
            }
            try {
                Files.move(tmp, p, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, p, StandardCopyOption.REPLACE_EXISTING);
            }
            Files.setPosixFilePermissions(p, FILE_600);
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    static JSONObject readJson(Path p) {
        try {
            if (!Files.isRegularFile(p)) {
                return null;
            }
            return new JSONObject(new String(Files.readAllBytes(p), StandardCharsets.UTF_8));
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * Reads one of our own JSON files. null only when the file really does not exist; any other problem (I/O error,
     * file descriptors used up, broken content) throws, so a caller never takes a read failure for "no data" and
     * writes defaults over the real file.
     */
    static JSONObject readJsonStrict(Path p) throws IOException {
        byte[] b;
        try {
            b = Files.readAllBytes(p);
        } catch (java.nio.file.NoSuchFileException e) {
            return null;
        }
        try {
            return new JSONObject(new String(b, StandardCharsets.UTF_8));
        } catch (Exception | StackOverflowError e) {
            throw new CorruptJson("unreadable " + p.getFileName() + ": " + e.getClass().getSimpleName());
        }
    }

    /** The file exists and was read, but its content is not valid JSON (damaged: never a temporary problem). */
    static final class CorruptJson extends IOException {
        private static final long serialVersionUID = 1L;

        CorruptJson(String m) {
            super(m);
        }
    }

    /** Moves a damaged file aside (name.bad, the previous one replaced) so it is kept for the administrator. */
    static void setAside(Path p) {
        try {
            Files.move(p, p.resolveSibling(p.getFileName() + ".bad"), StandardCopyOption.REPLACE_EXISTING);
            com.zimbra.common.util.ZimbraLog.extensions.error("%s: %s was damaged and is kept as %s.bad", JtZbrDirExtension.NAME,
                p.getFileName(), p.getFileName());
        } catch (IOException e) {
            com.zimbra.common.util.ZimbraLog.extensions.error("%s: cannot move the damaged %s aside: %s", JtZbrDirExtension.NAME,
                p.getFileName(), e.toString());
        }
    }

    /**
     * For files that only hold history (statistics, alert times): null when missing or damaged (moved aside); an I/O
     * problem throws, so the caller does not save an empty table over the real one.
     */
    static JSONObject readJsonHistory(Path p) throws IOException {
        try {
            return readJsonStrict(p);
        } catch (CorruptJson e) {
            setAside(p);
            return null;
        }
    }

    static void writeJson(Path p, JSONObject o) throws IOException {
        writeAtomic(p, o.toString().getBytes(StandardCharsets.UTF_8));
    }

    static byte[] sha256(byte[]... parts) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            for (byte[] b : parts) {
                md.update(b);
            }
            return md.digest();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    static String hex(byte[] b) {
        StringBuilder sb = new StringBuilder(b.length * 2);
        for (byte x : b) {
            sb.append(Character.forDigit((x >> 4) & 15, 16)).append(Character.forDigit(x & 15, 16));
        }
        return sb.toString();
    }

    /** Deepest JSON nesting allowed from outside (gateway replies, imports, request bodies). */
    static final int MAX_JSON_DEPTH = 32;

    /**
     * True when the text has strict JSON shape and nests at most max levels of objects and arrays. Checked
     * before parsing: org.json recurses while parsing and again when values are printed, so deep input from outside
     * could overflow the stack.
     */
    static boolean depthOk(CharSequence s, int max) {
        // Strict JSON shape, not only depth: Zimbra's old org.json also takes ( ) as array brackets, ; as a
        // separator, = and => between key and value, single quotes and unquoted words. Any of those outside a
        // string is refused here, so every size count done before parsing (containers, separators) is exact.
        int depth = 0;
        int n = s.length();
        for (int i = 0; i < n; i++) {
            char c = s.charAt(i);
            if (c == ' ' || c == '\t' || c == '\n' || c == '\r' || c == ',' || c == ':') {
                continue;
            }
            if (c == '{' || c == '[') {
                if (++depth > max) {
                    return false;
                }
            } else if (c == '}' || c == ']') {
                if (--depth < 0) {
                    return false;
                }
            } else if (c == '"') {
                for (i++; i < n && s.charAt(i) != '"'; i++) {
                    if (s.charAt(i) == '\\') {
                        i++;
                    }
                }
                if (i >= n) {
                    return false; // unterminated string
                }
            } else if (c == '-' || (c >= '0' && c <= '9')) {
                while (i + 1 < n && "+-.eE0123456789".indexOf(s.charAt(i + 1)) >= 0) {
                    i++;
                }
            } else if (c >= 'a' && c <= 'z') {
                int b = i;
                while (i + 1 < n && s.charAt(i + 1) >= 'a' && s.charAt(i + 1) <= 'z') {
                    i++;
                }
                String w = s.subSequence(b, i + 1).toString();
                if (!w.equals("true") && !w.equals("false") && !w.equals("null")) {
                    return false;
                }
            } else {
                return false; // ( ) ; = ' # / \ or any other character outside a string
            }
        }
        return true;
    }

    static byte[] random(int n) {
        byte[] b = new byte[n];
        RNG.nextBytes(b);
        return b;
    }

    /** True for control and format characters (bidi overrides, zero-width characters, BOM): never published (SPEC 3.2). */
    static boolean badChar(int cp) {
        int t = Character.getType(cp);
        // A superset of the gateway's rule (filter.BadRune): anything the gateway refuses must never be sent, or it
        // would refuse the whole push.
        return t == Character.CONTROL || t == Character.FORMAT || t == Character.SURROGATE || t == Character.UNASSIGNED
            || t == Character.PRIVATE_USE || t == Character.LINE_SEPARATOR || t == Character.PARAGRAPH_SEPARATOR
            || (cp & 0xFFFE) == 0xFFFE || (cp >= 0xFDD0 && cp <= 0xFDEF)
            || cp == 0xFFFD; // the replacement character (what broken UTF-8 decodes to): refused by the gateway too
    }

    /** True when s contains a character {@link #badChar} refuses. */
    static boolean hasBadChar(String s) {
        for (int i = 0; i < s.length();) {
            int cp = s.codePointAt(i);
            if (badChar(cp)) {
                return true;
            }
            i += Character.charCount(cp);
        }
        return false;
    }

    /**
     * The real TCP peer of the request. Zimbra's Jetty runs a ForwardedRequestCustomizer whose header name is "bogus":
     * a client that sends "bogus: 192.0.2.4" changes getRemoteAddr(). The socket address is read from Jetty's endpoint
     * (by reflection, the Jetty classes are not on the compile path); getRemoteAddr() is the fallback.
     */
    private static volatile boolean peerFallbackLogged;

    /** The real TCP peer, or null when it cannot be read from the connection (callers that decide on it fail closed). */
    static String peerIpStrict(javax.servlet.ServletRequest req) {
        try {
            Object r = req;
            for (int i = 0; i < 8 && r instanceof javax.servlet.ServletRequestWrapper; i++) {
                r = ((javax.servlet.ServletRequestWrapper) r).getRequest();
            }
            Object ch = r.getClass().getMethod("getHttpChannel").invoke(r);
            Object ep = ch.getClass().getMethod("getEndPoint").invoke(ch);
            Object sa = ep.getClass().getMethod("getRemoteAddress").invoke(ep);
            if (sa instanceof java.net.InetSocketAddress && ((java.net.InetSocketAddress) sa).getAddress() != null) {
                return ((java.net.InetSocketAddress) sa).getAddress().getHostAddress();
            }
        } catch (VirtualMachineError e) {
            throw e; // out of memory and the like are never swallowed
        } catch (Throwable e) {
            // handled below
        }
        if (!peerFallbackLogged) {
            peerFallbackLogged = true;
            com.zimbra.common.util.ZimbraLog.extensions.warn("%s: cannot read the connection's peer address from Jetty; "
                + "client addresses in logs may be forged and the AD import endpoint stays closed", JtZbrDirExtension.NAME);
        }
        return null;
    }

    static String peerIp(javax.servlet.ServletRequest req) {
        String strict = peerIpStrict(req);
        if (strict != null) {
            return strict;
        }
        String a = req.getRemoteAddr();
        return a == null ? "" : a;
    }

    /** Zimbra compares trusted IPs as exact strings in Jetty's form (IPv6 in brackets): both forms are tried. */
    static boolean trusted(com.zimbra.common.util.RemoteIP.TrustedIPs t, String ip) {
        return t.isIpTrusted(ip) || ip.indexOf(':') >= 0 && t.isIpTrusted("[" + ip + "]");
    }

    /** Client address: X-Forwarded-For read right to left through Zimbra's trusted proxies (zimbraMailTrustedIP). */
    static String clientIp(javax.servlet.http.HttpServletRequest req) {
        String peer = peerIp(req); // never null
        String ip = peer;
        try {
            com.zimbra.common.util.RemoteIP.TrustedIPs t = com.zimbra.cs.servlet.ZimbraServlet.getTrustedIPs();
            String xff = req.getHeader(com.zimbra.common.util.RemoteIP.X_ORIGINATING_IP_HEADER);
            if (t != null && xff != null && !xff.isEmpty() && trusted(t, ip)) {
                String[] parts = xff.split(",");
                for (int i = parts.length - 1; i >= Math.max(0, parts.length - 32); i--) { // at most 32 hops, from the right
                    String p = parts[i].trim();
                    if (Cidr.parse(p.toLowerCase(java.util.Locale.ROOT)) == null) {
                        break; // malformed: keep the last address a trusted hop vouched for
                    }
                    ip = p;
                    if (!trusted(t, p)) {
                        break;
                    }
                }
            }
        } catch (VirtualMachineError e) {
            throw e; // out of memory and the like are never swallowed
        } catch (Throwable e) {
            ip = peer;
        }
        return logSafe(ip);
    }

    /** Publishing form of a value: NFC, control and format characters removed, trimmed, at most max code points. */
    static String clean(String s, int max) {
        if (s == null) {
            return "";
        }
        s = Normalizer.normalize(s, Normalizer.Form.NFC);
        StringBuilder sb = new StringBuilder(Math.min(s.length(), max * 2));
        int n = 0;
        for (int i = 0; i < s.length() && n < max;) {
            int cp = s.codePointAt(i);
            i += Character.charCount(cp);
            if (badChar(cp)) {
                continue;
            }
            sb.appendCodePoint(cp);
            n++;
        }
        return sb.toString().trim();
    }

    /**
     * Log form of an untrusted value (SPEC 3.5, 9.1): control and format characters, ';' and '=' replaced so a value
     * can never forge a key=value pair or a new line, then capped.
     */
    static String logSafe(String s) {
        return logSafe(s, 128);
    }

    /** As {@link #logSafe(String)} with another cap; a cut value ends with "...". */
    static String logSafe(String s, int max) {
        if (s == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        int n = 0;
        if (s.codePointCount(0, s.length()) > max) {
            return logSafe(s.substring(0, s.offsetByCodePoints(0, max)), max) + "...";
        }
        for (int i = 0; i < s.length() && n < max;) {
            int cp = s.codePointAt(i);
            i += Character.charCount(cp);
            if (badChar(cp) || cp == ';' || cp == '=') {
                sb.append('?');
            } else {
                sb.appendCodePoint(cp);
            }
            n++;
        }
        return sb.toString();
    }

    /** Display form of an untrusted value (certificate names): control and format characters dropped, capped; '=' and
     *  ';' kept (never for log lines: use {@link #logSafe}). */
    static String displaySafe(String s, int max) {
        if (s == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        int n = 0;
        for (int i = 0; i < s.length() && n < max;) {
            int cp = s.codePointAt(i);
            i += Character.charCount(cp);
            if (!badChar(cp)) {
                sb.appendCodePoint(cp);
                n++;
            }
        }
        return sb.toString();
    }

    /** Reads at most max bytes; null if the body is longer. */
    static byte[] readLimited(InputStream in, int max) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while ((n = in.read(buf, 0, Math.min(buf.length, max + 1 - bos.size()))) > 0) {
            bos.write(buf, 0, n);
            if (bos.size() > max) {
                return null;
            }
        }
        return bos.toByteArray();
    }

    static void send(HttpServletResponse resp, int status, JSONObject body) throws IOException {
        resp.setStatus(status);
        resp.setContentType("application/json; charset=utf-8");
        resp.setHeader("Cache-Control", "no-store");
        resp.setHeader("X-Content-Type-Options", "nosniff");
        resp.getOutputStream().write(body.toString().getBytes(StandardCharsets.UTF_8));
    }

    static JSONObject err(String code) {
        try {
            return new JSONObject().put("error", code);
        } catch (Exception e) {
            return new JSONObject();
        }
    }

    static boolean constantEq(byte[] a, byte[] b) {
        return MessageDigest.isEqual(a, b);
    }

    static Set<PosixFilePermission> perm600() {
        return EnumSet.copyOf(FILE_600);
    }
}
