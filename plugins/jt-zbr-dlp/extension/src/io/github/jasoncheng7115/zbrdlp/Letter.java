package io.github.jasoncheng7115.zbrdlp;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import javax.mail.MessagingException;
import javax.mail.Multipart;
import javax.mail.Part;
import javax.mail.Session;
import javax.mail.internet.MimeBodyPart;
import javax.mail.internet.MimeMessage;
import javax.mail.internet.MimeMultipart;
import javax.mail.internet.MimeUtility;
import javax.mail.util.ByteArrayDataSource;
import javax.mail.util.SharedFileInputStream;

/**
 * The parts of a message: names, types, sizes and the text of what can be read safely (mail text, text files, the newer Office
 * formats, ZIP one level deep). No XML parser and no office program; everything has a limit. What was not read is said so.
 */
final class Letter {

    /** Takes the texts of a mail one after the other. */
    interface Sink {
        void text(String s);
        /** recognised in a picture, so characters may be wrong */
        default void seen(String s) { text(s); }
    }

    /**
     * @param read  the text in it was looked at
     * @param later pictures in it were not read yet, the rest was looked at
     * @param seen  how many letters were recognised in pictures; -1: none was read
     */
    record Item(String name, String type, long size, boolean read, boolean later, int seen) { }

    private static final int MAX_ITEMS = 500, MAX_DEPTH = 20, MAX_ENTRIES = 2000, PREVIEW = 20_000;
    private static final long MAX_TEXT = 10L << 20, MAX_SKIP = 2L << 30, MAX_NANOS = 20_000_000_000L;
    /** each message being read takes several times its text in memory: only a few at a time */
    private static final Semaphore TURN = new Semaphore(4);

    /** reading takes too long: the rest was not looked at */
    private static final class TooLong extends RuntimeException {
        private static final long serialVersionUID = 1L;
        TooLong() { super("too long", null, false, false); }
    }

    String subject = "", preview = "";
    final List<Item> items = new ArrayList<>();
    /** names inside archives, for the rules about file types */
    final List<String> inside = new ArrayList<>();
    /** not everything could be taken apart: a mail program may show more than was looked at */
    boolean damaged;
    /** parts called text that are something else */
    int strange;
    private long budget = MAX_TEXT, skipped;
    private long end = System.nanoTime() + MAX_NANOS;
    private int parts;
    /** pictures and pages that were not read yet; how many letters were recognised in the attachment at hand */
    int later;
    private int seen = -1;
    private final Sink text;
    private final boolean pdf;
    private final Ocr.Look look;

    private Letter(Sink text, boolean pdf, Ocr.Look look) {
        this.text = text;
        this.pdf = pdf;
        this.look = look;
    }

    static Letter read(Path file, Sink text) throws IOException { return read(file, text, false); }

    /** @param pdf read the text of PDF files as well */
    static Letter read(Path file, Sink text, boolean pdf) throws IOException { return read(file, text, pdf, null); }

    /** With text recognition, which takes minutes: not in the way of mail that is being sent. */
    static Letter slowly(Path file, Sink text, boolean pdf, Ocr.Look look) throws IOException { return take(file, text, pdf, look); }

    /** @param look null, or what reads the text in pictures */
    static Letter read(Path file, Sink text, boolean pdf, Ocr.Look look) throws IOException {
        try {
            if (!TURN.tryAcquire(60, TimeUnit.SECONDS)) { throw new IOException("too many messages at the same time"); }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException(e);
        }
        try { return take(file, text, pdf, look); } finally { TURN.release(); }
    }

    private static Letter take(Path file, Sink text, boolean pdf, Ocr.Look look) throws IOException {
        Letter l = new Letter(text, pdf, look);
        try (SharedFileInputStream in = new SharedFileInputStream(file.toFile())) {
            MimeMessage m = new MimeMessage(Session.getInstance(new Properties()), in);
            l.subject = decode(m.getHeader("Subject", null), 500);
            text.text(l.subject);
            l.part(m, 0);
        } catch (MessagingException | RuntimeException e) {
            l.damaged = true;
        }
        return l;
    }

    /** the raw content of the attachment with this number, as in {@link #items} */
    static boolean copy(Path file, int number, OutputStream out) throws IOException {
        int[] at = {0};
        try (SharedFileInputStream in = new SharedFileInputStream(file.toFile())) {
            return copy(new MimeMessage(Session.getInstance(new Properties()), in), number, at, 0, out);
        } catch (MessagingException | IOException | RuntimeException e) {
            return false;
        }
    }

    /** The parts, or null. An encoding of the whole is not allowed; mail programs ignore it, the library would decode and find nothing. */
    private static Multipart parts(Part p) throws MessagingException, IOException {
        if (plainEncoding(p)) { return p.getContent() instanceof Multipart m ? m : null; }
        InputStream raw = p instanceof MimeMessage m ? m.getRawInputStream() : p instanceof MimeBodyPart b ? b.getRawInputStream() : null;
        return raw == null ? null : new MimeMultipart(new ByteArrayDataSource(raw, p.getContentType()));
    }

    private static boolean plainEncoding(Part p) throws MessagingException {
        String[] h = p.getHeader("Content-Transfer-Encoding");
        return h == null || h.length == 0 || h.length == 1 && PLAIN_ENCODING.matcher(h[0].trim()).matches();
    }

    /** the content; with an encoding nobody knows or a broken one as it is */
    private InputStream content(Part p) throws MessagingException, IOException {
        try {
            return p.getInputStream();
        } catch (IOException | MessagingException e) {
            damaged = true;
            InputStream raw = p instanceof MimeMessage m ? m.getRawInputStream() : p instanceof MimeBodyPart b ? b.getRawInputStream() : null;
            if (raw == null) { throw e; }
            return raw;
        }
    }

    private void time() { if (System.nanoTime() - end > 0) { throw new TooLong(); } }

    private static boolean copy(Part p, int number, int[] at, int depth, OutputStream out) throws IOException, MessagingException {
        if (depth > MAX_DEPTH) { return false; }
        if (p.isMimeType("multipart/*")) {
            Multipart m = parts(p);
            if (m == null) { return false; }
            for (int i = 0; i < m.getCount(); i++) { if (copy(m.getBodyPart(i), number, at, depth + 1, out)) { return true; } }
            return false;
        }
        if (!attached(p)) { return false; }
        if (at[0]++ != number) { return false; }
        try (InputStream in = p.getInputStream()) { in.transferTo(out); }
        return true;
    }

    private static final Pattern OFFICE = Pattern.compile("docx|docm|xlsx|xlsm|pptx|pptm|dotx|xltx|potx|odt|ods|odp"), TEXTS = Pattern.compile("(word|xl|ppt)/.*\\.xml|content\\.xml"),
        MEDIA = Pattern.compile("(?i)((word|xl|ppt)/media|Pictures|media)/[^/]+"), THUMBNAIL = Pattern.compile("docProps/thumbnail\\.(jpe?g|png)|Thumbnails/thumbnail\\.png"), EMBEDDED = Pattern.compile("(?i)^(word|xl|ppt)/embeddings/[^/]+$"), NO_TEXTS = Pattern.compile("theme|styles|settings|fontTable|slideLayouts|slideMasters|numbering"), PLAIN = Pattern.compile("txt|csv|tsv|log|md|json|xml|ics|vcf|sql|ini|conf|yaml|yml|rtf|eml"),
        BREAKS = Pattern.compile("(?s)/(w:p|a:p|text:p|text:h|si|c|row|v|p|div|td|th|tr|li|h\\d|title)\\b.*|(br|w:br|w:tab|text:tab|text:line-break|hr)\\b.*"), PLAIN_ENCODING = Pattern.compile("(?i)7bit|8bit|binary"), HIDDEN = Pattern.compile("[\\p{Cntrl}\\p{Cf}\\u2028\\u2029]+");

    private static boolean attached(Part p) throws MessagingException {
        return Part.ATTACHMENT.equalsIgnoreCase(disposition(p)) || !name(p).isEmpty() || !p.isMimeType("text/*");
    }

    private static String disposition(Part p) {
        try { return p.getDisposition(); } catch (MessagingException e) { return null; }
    }

    private static String name(Part p) {
        try {
            for (String[] w : new String[][] {{"Content-Disposition", "filename"}, {"Content-Type", "name"}}) {
                String[] h = p.getHeader(w[0]);
                String v = h == null || h.length == 0 ? "" : parameter(h[0], w[1]);
                if (!v.isEmpty()) { return v; }
            }
            return "";
        } catch (MessagingException e) {
            return "?";
        }
    }

    private void part(Part p, int depth) throws IOException, MessagingException {
        time();
        if (++parts > MAX_ITEMS * 4 || depth > MAX_DEPTH || items.size() >= MAX_ITEMS) {
            damaged = true;
            return;
        }
        if (p.isMimeType("multipart/*")) {
            damaged |= !plainEncoding(p);
            Multipart m = parts(p);
            if (m == null || m.getCount() == 0) {
                damaged = true;
                return;
            }
            for (int i = 0; i < m.getCount(); i++) { part(m.getBodyPart(i), depth + 1); }
            return;
        }
        String type = clean(p.getContentType(), 200).toLowerCase(Locale.ROOT).replaceFirst(";.*", "").trim();
        if (!attached(p)) {
            byte[] b;
            try (InputStream in = content(p)) { b = bytes(in); } catch (IOException e) {   // broken half way
                damaged = true;
                return;
            }
            if (budget <= 0) { strange++; }
            String t = decodeText(b, charset(p));
            if (odd(t)) { strange++; }
            if (type.equals("text/html")) { t = strip(t, true); }
            if (!nested) { show(t); }
            text.text(t);
            return;
        }
        String name = name(p);
        long size;
        boolean read = false;
        int before = later;
        if (!nested) { seen = -1; }
        try (Counter in = new Counter(content(p))) {
            try {
                read = type.equals("message/rfc822") || type.equals("message/global") || ext(name).equals("eml") ? message(in, depth) : file(name, type, in, charset(p), 0);
            } catch (TooLong e) {
                throw e;
            } catch (IOException | MessagingException | RuntimeException e) {
                read = false;   // damaged or with a password
            }
            try { in.skipAll(); } catch (IOException e) { read = false; }
            size = in.count;
        }
        text.text(name);
        if (nested) {   // the page shows the attached mail as one file
            inside.add(name);
            if (!read) { strange++; }
            return;
        }
        items.add(new Item(name.isEmpty() ? "(" + type + ")" : name, type, size, read, later > before, seen));
    }

    private boolean nested;

    /** a mail attached to this one: looked at like the mail itself. @return whether everything in it was looked at */
    private boolean message(InputStream in, int depth) throws IOException, MessagingException {
        byte[] b = bytes(in);
        if (budget <= 0) { return false; }
        boolean outer = nested, broken = damaged;
        int before = strange;
        nested = true;
        damaged = false;
        try {
            MimeMessage m = new MimeMessage(Session.getInstance(new Properties()), new java.io.ByteArrayInputStream(b));
            text.text(decode(m.getHeader("Subject", null), 500));
            part(m, depth + 1);
            return !damaged && strange == before;
        } finally {
            strange = before;   // counts as one file that was not read
            nested = outer;
            damaged |= broken;
        }
    }

    /** what those who decide read: every text of the mail, but the same text in two forms only once */
    private void show(String t) {
        String s = t.length() > PREVIEW ? t.substring(0, PREVIEW) : t, a = letters(preview), b = letters(s);
        if (b.isEmpty() || a.contains(b)) { return; }
        preview = a.isEmpty() || b.contains(a) && preview.length() < PREVIEW ? s : preview.length() > 5 * PREVIEW ? preview : preview + "\n\n----------\n\n" + s;
    }

    static String letters(String s) {
        StringBuilder b = new StringBuilder(s.length());
        s.codePoints().filter(Character::isLetterOrDigit).forEach(b::appendCodePoint);
        return b.toString();
    }

    /** not a text, whatever it is called: a PDF, a picture, an archive */
    private static boolean odd(String t) {
        int n = Math.min(t.length(), 100_000), bad = 0;
        for (int i = 0; i < n; i++) {
            char c = t.charAt(i);
            if (c == 0) { return true; }
            if (c < 32 && "\t\n\r\f\u001b".indexOf(c) < 0 || c == '\ufffd') { bad++; }
        }
        return bad > 5 + n / 50 || t.startsWith("%PDF") || t.startsWith("%!PS");
    }

    private ZipEntry next(ZipInputStream z) throws IOException {
        byte[] b = new byte[65536];
        for (int n; (n = z.read(b)) > 0;) {   // what is left of the entry before: small on the disk can be endless when unpacked
            skipped += n;
            if (skipped > MAX_SKIP) { throw new IOException("too large when unpacked"); }
            time();
        }
        time();
        return z.getNextEntry();
    }

    /** @return whether everything in it was looked at */
    private boolean file(String name, String type, InputStream from, Charset cs, int depth) throws IOException {
        java.io.PushbackInputStream in = new java.io.PushbackInputStream(from, 12);
        byte[] m = in.readNBytes(12);
        in.unread(m);
        if (look != null && Ocr.picture(m)) { return picture(name, type, in, cs, depth); }
        return file(name, type, in, m, cs, depth);
    }

    private boolean file(String name, String type, InputStream in, byte[] m, Charset cs, int depth) throws IOException {
        boolean zip = m.length > 3 && m[0] == 'P' && m[1] == 'K' && m[2] == 3 && m[3] == 4;   // whatever it is called
        String x = zip ? ext(name) : ext(name).replaceFirst("^(zip|jar)$", "");
        if (zip && !OFFICE.matcher(x).matches()) { x = "zip"; }
        if (!zip && (x.equals("pdf") || m.length > 3 && m[0] == '%' && m[1] == 'P' && m[2] == 'D' && m[3] == 'F')) {
            long left = (end - System.nanoTime()) / 1_000_000;
            if (!pdf || left < 2000) { return false; }
            Pdf.Text t;
            try { t = Pdf.read(in, Math.min(left - 1000, 10_000), budget, look); } finally { end += look == null ? 0 : look.took(); }
            budget -= t.text().length();
            text.text(t.text());
            for (String s : t.seen()) { recognised(s); }
            later += t.later();
            return t.all();
        }
        if (OFFICE.matcher(x).matches()) {
            try (ZipInputStream z = new ZipInputStream(keep(in))) {
                int n = 0;
                boolean any = false, all = true;
                for (ZipEntry e = z.getNextEntry(); e != null; e = next(z)) {
                    if (++n > MAX_ENTRIES) { return false; }
                    String f = e.getName();
                    if (TEXTS.matcher(f).matches() && !NO_TEXTS.matcher(f).find()) {
                        any = true;
                        String t = decodeText(bytes(z), StandardCharsets.UTF_8);
                        text.text(strip(t, false));
                    } else if (EMBEDDED.matcher(f).find()) {   // another file in this one
                        all &= depth < 3 && file(f, "", z, StandardCharsets.UTF_8, depth + 1);
                    } else if (look != null && !e.isDirectory()) {   // a picture can have any name here
                        java.io.PushbackInputStream b = new java.io.PushbackInputStream(z, 12);
                        byte[] k = b.readNBytes(12);
                        b.unread(k);
                        if (Ocr.picture(k)) {
                            all &= picture(THUMBNAIL.matcher(f).matches() ? f : "", "", b, null, depth);
                        } else if (MEDIA.matcher(f).matches() && !ext(f).equals("wdp")) {   // drawings, sound: only those made of text can be read; WDP comes with the same picture as PNG or JPEG
                            if (ext(f).equals("svg")) { text.text(strip(decodeText(bytes(b), StandardCharsets.UTF_8), false)); } else { all = false; }
                        }
                    }
                    if (budget <= 0) { return false; }
                }
                return any && all;
            }
        }
        if (x.equals("zip") && depth == 0) {
            boolean all = true;
            int n = 0;
            try (ZipInputStream z = new ZipInputStream(keep(in), StandardCharsets.ISO_8859_1)) {   // names marked as UTF-8 are read as such, others are Big5 on many computers
                for (ZipEntry e = z.getNextEntry(); e != null; e = next(z)) {
                    if (++n > MAX_ENTRIES || budget <= 0) { return false; }
                    if (e.isDirectory()) { continue; }
                    String f = e.getName();
                    f = clean(f.chars().allMatch(c -> c < 256) ? decodeText(f.getBytes(StandardCharsets.ISO_8859_1), null) : f, 255);
                    inside.add(f);
                    text.text(f);
                    if (TEXTS.matcher(f).matches()) { text.text(strip(decodeText(bytes(z), StandardCharsets.UTF_8), false)); } else { all &= file(f, "", z, StandardCharsets.UTF_8, 1); }
                }
            }
            return all && n > 0;
        }
        if (x.equals("html") || x.equals("htm") || type.equals("text/html")) {
            String t = decodeText(bytes(in), cs);
            text.text(strip(t, true));
            return budget > 0 && !odd(t);
        }
        if (type.startsWith("text/") || PLAIN.matcher(x).matches()) {
            String t = decodeText(bytes(in), cs);
            text.text(t);
            return budget > 0 && !odd(t) && !x.matches("rtf|eml");   // coded text in these is not decoded
        }
        return false;
    }

    /** @return whether it was read, or will be */
    private boolean picture(String name, String type, InputStream in, Charset cs, int depth) throws IOException {
        Path f = Run.file(".img");
        try {
            String key = Ocr.save(in, f);
            if (key == null) {
                if (look.miss().later()) { later++; }
                return false;
            }
            if (THUMBNAIL.matcher(name).matches()) {   // the small preview of a document shows its first page, which is read as text
                Ocr.Size z = Ocr.size(f);
                if (z != null && !z.odd() && z.width() <= 256 && z.height() <= 256) { return true; }
            }
            Ocr.Seen s;
            try { s = look.picture(f, key); } finally { end += look.took(); }
            if (s.later()) { later++; }
            if (s.text() != null) { recognised(s.text()); }
            String x = ext(name);
            if (!x.matches("pdf|zip|jar|html?") && !OFFICE.matcher(x).matches() && !PLAIN.matcher(x).matches() && !type.startsWith("text/")) { return s.whole(); }
            try (InputStream again = new java.io.BufferedInputStream(Files.newInputStream(f))) {   // begins like a picture, but is opened as something else
                return file(name, type, again, new byte[0], cs, depth) && s.whole();
            }
        } finally {
            Files.deleteIfExists(f);
        }
    }

    private void recognised(String s) {
        seen = Math.max(0, seen) + (int) s.codePoints().filter(Character::isLetterOrDigit).count();
        budget -= s.length();
        text.seen(s);
    }

    /** an archive in an archive must not close the outer one */
    private static InputStream keep(InputStream in) {
        return new java.io.FilterInputStream(in) {
            @Override public void close() { /* the caller does */ }
            @Override public int read(byte[] b, int o, int n) throws IOException { return in.read(b, o, n); }
        };
    }

    private byte[] bytes(InputStream in) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        for (int n; budget > 0 && (n = in.read(buf)) > 0;) {
            b.write(buf, 0, n);
            budget -= n;
            time();
        }
        return b.toByteArray();
    }

    private static Charset charset(Part p) {
        try {
            String c = new javax.mail.internet.ContentType(p.getContentType()).getParameter("charset");
            return c == null ? null : Charset.forName(MimeUtility.javaCharset(c));
        } catch (MessagingException | IllegalArgumentException e) {
            return null;
        }
    }

    private static String decodeText(byte[] b, Charset cs) {
        if (b.length > 1 && (b[0] == (byte) 0xff && b[1] == (byte) 0xfe || b[0] == (byte) 0xfe && b[1] == (byte) 0xff)) { return new String(b, StandardCharsets.UTF_16); }
        if (cs != null && !cs.equals(StandardCharsets.UTF_8) && !cs.equals(StandardCharsets.US_ASCII)) { return new String(b, cs); }
        try {
            return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(b)).toString();
        } catch (CharacterCodingException e) {
            return new String(b, Charset.forName("Big5"));
        }
    }

    /** text without its tags; ends of paragraphs, cells and lines keep words apart */
    static String strip(String s, boolean html) {
        StringBuilder b = new StringBuilder(Math.min(s.length(), 1 << 16));
        int n = s.length(), last = s.lastIndexOf('>');
        for (int i = 0; i < n; i++) {
            char c = s.charAt(i);
            if (c == '<' && i < last && (Character.isLetter(s.charAt(i + 1)) || "/!?".indexOf(s.charAt(i + 1)) >= 0)) {   // else it is a character of the text
                int e = s.indexOf('>', i);
                String t = s.substring(i + 1, Math.min(e, i + 20)).toLowerCase(Locale.ROOT);
                if (html && (t.startsWith("style") || t.startsWith("script"))) {
                    int z = find(s, t.startsWith("style") ? "</style" : "</script", e);
                    e = z < 0 ? n : s.indexOf('>', z);
                    if (e < 0) { break; }
                } else if (BREAKS.matcher(t).matches()) {
                    b.append('\n');
                }
                i = e;
            } else if (c == '&') {
                int e = i + 1;
                while (e < n && e - i <= 9 && s.charAt(e) != ';') { e++; }
                String v = e >= n || e - i > 9 ? null : entity(s.substring(i + 1, e));
                if (v == null) { b.append(c); } else { b.append(v); i = e; }
            } else {
                b.append(c);
            }
        }
        return html ? tidy(b) : b.toString();
    }

    /** one blank between words, one empty line between paragraphs; by hand, since a pattern for this takes very long on hostile text */
    private static String tidy(CharSequence s) {
        StringBuilder b = new StringBuilder(s.length());
        int blank = 0, lines = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\n') { lines++; } else if (Character.isWhitespace(c)) { blank++; } else {
                if (b.length() > 0) { b.append(lines > 1 ? "\n\n" : lines == 1 ? "\n" : blank > 0 ? " " : ""); }
                blank = lines = 0;
                b.append(c);
            }
        }
        return b.toString();
    }

    private static int find(String s, String what, int from) {
        for (int i = s.indexOf('<', from); i >= 0; i = s.indexOf('<', i + 1)) { if (s.regionMatches(true, i, what, 0, what.length())) { return i; } }
        return -1;
    }

    private static String entity(String e) {
        switch (e) {
            case "amp": return "&";
            case "lt": return "<";
            case "gt": return ">";
            case "quot": return "\"";
            case "apos": return "'";
            case "nbsp": return " ";
            default:
                if (!e.matches("#(x[0-9a-fA-F]{1,6}|\\d{1,7})")) { return null; }
                int v = e.charAt(1) == 'x' ? Integer.parseInt(e.substring(2), 16) : Integer.parseInt(e.substring(1));
                return Character.isValidCodePoint(v) && v > 0 ? new String(Character.toChars(v)) : null;
        }
    }

    static String ext(String name) {
        int i = name.lastIndexOf('.');
        return i < 0 ? "" : name.substring(i + 1).trim().toLowerCase(Locale.ROOT);
    }

    /**
     * One parameter of a header in every way programs write it: plain, =?...?=, name*=charset''%XX, name*0*=...; name*1=..., 8-bit characters.
     * Zimbra switches the decoding of these off in the library, and a name that is not understood would pass every rule about file types.
     */
    static String parameter(String header, String name) {
        java.util.Map<String, String> all = new java.util.HashMap<>();
        int i = header.indexOf(';'), n = header.length();
        while (i >= 0 && i < n) {
            int eq = ++i;
            while (eq < n && header.charAt(eq) != '=' && header.charAt(eq) != ';') { eq++; }
            if (eq >= n) { break; }
            if (header.charAt(eq) == ';') { i = eq; continue; }
            String k = header.substring(i, eq).trim().toLowerCase(Locale.ROOT);
            StringBuilder v = new StringBuilder();
            for (i = eq + 1; i < n && Character.isWhitespace(header.charAt(i)); i++) { continue; }
            if (i < n && header.charAt(i) == '"') {
                for (i++; i < n && header.charAt(i) != '"'; i++) {
                    char c = header.charAt(i);
                    if (c == '\\' && i + 1 < n) { c = header.charAt(++i); }
                    if (c != '\r' && c != '\n') { v.append(c); }
                }
                i = header.indexOf(';', i);
            } else {
                int e = header.indexOf(';', i);
                v.append(header, i, e < 0 ? n : e);
                i = e;
            }
            all.putIfAbsent(k, v.toString().trim());
        }
        String one = all.get(name + "*");
        if (one != null) { return clean(percent(one, true, null), 255); }
        if (all.containsKey(name + "*0") || all.containsKey(name + "*0*")) {
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            Charset cs = null;
            for (int x = 0; x < 100; x++) {
                String c = all.get(name + "*" + x + "*"), plain = all.get(name + "*" + x);
                if (c == null && plain == null) { break; }
                if (c == null) { b.writeBytes(plain.getBytes(StandardCharsets.ISO_8859_1)); continue; }
                int q = x == 0 ? c.indexOf('\'') : -1, r = q < 0 ? -1 : c.indexOf('\'', q + 1);
                if (r > 0) { cs = named(c.substring(0, q)); }
                b.writeBytes(bytes(r > 0 ? c.substring(r + 1) : c));
            }
            return clean(decodeText(b.toByteArray(), cs), 255);
        }
        String v = all.getOrDefault(name, "");
        if (v.chars().anyMatch(c -> c > 127) && v.chars().allMatch(c -> c < 256)) { v = decodeText(v.getBytes(StandardCharsets.ISO_8859_1), null); }
        return decode(v, 255);
    }

    private static String percent(String v, boolean first, Charset cs) {
        int q = first ? v.indexOf('\'') : -1, r = q < 0 ? -1 : v.indexOf('\'', q + 1);
        return decodeText(bytes(r > 0 ? v.substring(r + 1) : v), r > 0 ? named(v.substring(0, q)) : cs);
    }

    private static byte[] bytes(String v) {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        for (int i = 0; i < v.length(); i++) {
            int hi = i + 2 < v.length() && v.charAt(i) == '%' ? Character.digit(v.charAt(i + 1), 16) : -1, lo = hi < 0 ? -1 : Character.digit(v.charAt(i + 2), 16);
            if (lo < 0) { b.write(v.charAt(i)); } else { b.write(hi << 4 | lo); i += 2; }
        }
        return b.toByteArray();
    }

    private static Charset named(String c) {
        try { return Charset.forName(MimeUtility.javaCharset(c.trim())); } catch (IllegalArgumentException e) { return null; }
    }

    private static String decode(String v, int max) {
        if (v == null) { return ""; }
        try {
            return clean(MimeUtility.decodeText(MimeUtility.unfold(v)), max);
        } catch (java.io.UnsupportedEncodingException e) {
            return clean(v, max);
        }
    }

    /** one line, without characters that could turn or hide what is shown */
    static String clean(String v, int max) {
        String s = v == null ? "" : HIDDEN.matcher(v).replaceAll(" ").trim();
        return s.length() > max ? s.substring(0, max) : s;
    }

    private static final class Counter extends java.io.FilterInputStream {
        long count;
        Counter(InputStream in) { super(in); }
        @Override public int read() throws IOException { int c = in.read(); count += c < 0 ? 0 : 1; return c; }
        @Override public int read(byte[] b, int o, int n) throws IOException { int r = in.read(b, o, n); count += Math.max(0, r); return r; }
        @Override public boolean markSupported() { return false; }
        void skipAll() throws IOException { byte[] b = new byte[16384]; while (read(b, 0, b.length) > 0) { continue; } }
    }
}
