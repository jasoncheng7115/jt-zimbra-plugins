package io.github.jasoncheng7115.zbrdlp;

import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.regex.Pattern;

/**
 * The text in pictures and scanned pages, read by Tesseract in a process of its own, one page at a time on the whole server. What was read is kept in
 * memory for a while, so the logo below every mail is read only once.
 */
final class Ocr {

    /** CACHED: only what is known already; READ: takes seconds a page; NONE: only what is known, the rest stays unread */
    enum How { CACHED, READ, NONE }

    /**
     * @param text  null when nothing could be read
     * @param later not known yet
     * @param whole all of the picture was read
     */
    record Seen(String text, boolean later, boolean whole) { }

    /** @param pages how many pictures one after the other; odd: there is more in the file than will be read */
    record Size(int width, int height, int pages, boolean odd) { }

    static final Seen LATER = new Seen(null, true, true), FAILED = new Seen(null, false, false);
    static final int PAGE_SECONDS = 120;
    /** a picture of a million points costs as much as a page, smaller ones less; EACH: one mail may take this much time for each page it may have */
    private static final int DPI = 200, LONG = 7000, MAX_SIDE = 32_000, MAX_KNOWN = 1000, MEMORY = 1400, FULL = 100, LEAST = 4;
    private static final long MAX_FILE = 64L << 20, MAX_PAGE = 100L << 20, MAX_CHARS = 4L << 20, MAX_PIXELS = 60_000_000L, EACH = 45_000_000_000L;
    private static final Pattern LANG = Pattern.compile("[A-Za-z0-9_]{2,20}"),
        APART = Pattern.compile("(?<=[\\u3000-\\u30ff\\u3400-\\u9fff\\uf900-\\ufaff\\uff00-\\uffef])[ \\t\\r\\n]{1,20}(?=[\\u3000-\\u30ff\\u3400-\\u9fff\\uf900-\\ufaff\\uff00-\\uffef])");

    private final ReentrantLock one = new ReentrantLock(true);
    private final Map<String, Seen> known = new LinkedHashMap<>(16, .75f, true);
    private long chars;
    private static volatile List<String> langs = List.of();
    private static volatile long asked;
    private static volatile String lacking = "";

    static boolean there() { return Run.there("tesseract", "pdftoppm") && Pdf.there(); }

    static boolean lang(String s) { return LANG.matcher(s).matches(); }

    /** the languages installed on this server; "osd" among them finds out which way up a page is */
    static List<String> langs() {
        if (!Run.there("tesseract")) { return List.of(); }
        long now = System.nanoTime();
        if (asked == 0 || now - asked > 60_000_000_000L) {
            try {
                Run.Result r = Run.start(now + 20_000_000_000L, 10, 400, 100_000, null, "tesseract", "--list-langs");
                if (!r.good()) { return langs; }
                List<String> l = new ArrayList<>();
                for (String s : new String(r.out(), StandardCharsets.UTF_8).split("\\R")) { if (lang(s) && l.size() < 200) { l.add(s); } }
                langs = List.copyOf(l);
                asked = now;
            } catch (IOException e) {
                return langs;
            }
        }
        return langs;
    }

    /** without one of the languages Tesseract reads on with the others and says nothing */
    private static boolean ready(List<String> with) {
        List<String> l = new ArrayList<>(with);
        l.removeAll(langs());
        String s = String.join(", ", l);
        if (!s.isEmpty() && !s.equals(lacking)) { JtZbrDlpExtension.log("text recognition: Tesseract or a language is missing: " + s, null); }
        lacking = s;
        return l.isEmpty();
    }

    /** What is read for one mail: a number of pages and a time at most. */
    final class Look {
        private final Settings.Ocr set;
        private final How how;
        private final long end;
        private int used;
        private long took, all;
        private int missed;

        private Look(Settings.Ocr set, How how, long end) {
            this.set = set;
            this.how = how;
            this.end = end;
        }

        /** nanoseconds spent since the last question: they do not count for the time a mail may take */
        long took() {
            long t = took;
            took = 0;
            return t;
        }

        /** pictures that were not read for want of time, or because the mail has too many, or because this server cannot */
        int missed() { return missed; }

        /** Something with pictures is beyond a limit. */
        Seen miss() {
            if (how == How.CACHED) { return LATER; }   // a person will be asked, not while it is being sent
            missed++;
            return FAILED;
        }

        /** @param key see {@link #save} */
        Seen picture(Path f, String key) throws IOException {
            Size s = size(f);
            if (s != null && ((long) s.width * s.height > MAX_PIXELS || Math.max(s.width, s.height) > MAX_SIDE)) { return miss(); }
            boolean odd = s != null && s.odd;
            if (s != null && (s.width < 8 || s.height < 6)) { return new Seen("", false, !odd && Files.size(f) < 65_536); }   // a line, a point: no room for a word
            int n = s == null ? 1 : s.pages;
            Seen x = read(key, s == null || n > 1 ? FULL * n : (int) Math.max(LEAST, Math.min(FULL, (long) s.width * s.height / 10_000)), f, 0, n);
            return odd && !x.later ? new Seen(x.text, false, false) : x;
        }

        /** @param key of the whole PDF */
        Seen page(Path pdf, String key, int page) throws IOException { return read(key + "#" + page, FULL, pdf, page, 1); }

        private Seen read(String key, int cost, Path f, int page, int pages) throws IOException {
            String k = key + "|" + String.join("+", set.langs());
            Seen x;
            synchronized (known) { x = known.get(k); }
            if (x != null) { return x; }
            if (how == How.CACHED) { return LATER; }
            long start = System.nanoTime(), stop = Math.min(end, start + EACH * set.pages() - all);
            if (how == How.NONE || used + cost > FULL * set.pages() || stop - start < 1_000_000_000L || !ready(set.langs())) { return miss(); }
            used += cost;
            Run.Result r;
            try {
                r = page == 0 ? text(f, set.langs(), 0, pages, stop) : draw(f, page, stop);
            } finally {
                took += System.nanoTime() - start;
                all += System.nanoTime() - start;
            }
            if (r.late()) { return miss(); }
            String raw = new String(r.out(), StandardCharsets.UTF_8);
            boolean whole = r.good() && (page > 0 || !tiff(f) || all(raw, pages, after()));
            x = r.good() ? new Seen(tidy(raw), false, whole) : FAILED;
            keep(k, x);
            return x;
        }

        private Run.Result draw(Path pdf, int page, long stop) throws IOException {
            Path f = Run.file(".img");
            try {
                String p = String.valueOf(page);
                Run.Result r = null;
                for (String[] size : new String[][] {{"-r", String.valueOf(DPI)}, {"-scale-to", String.valueOf(LONG)}}) {   // a very large page smaller than it is
                    r = Run.start(stop, 60, 800, MAX_PAGE, f, "pdftoppm", "-q", size[0], size[1], "-gray", "-f", p, "-l", p, pdf.toString());
                    if (r.good() && !r.said().toLowerCase(Locale.ROOT).contains("memory") && drawn(f)) { return text(f, set.langs(), DPI, 1, stop); }
                    if (r.good()) { r = new Run.Result(r.out(), false, true); }   // without enough memory it draws one white point and says that all is well
                    if (!r.late()) { return r; }
                }
                return r;
            } finally {
                Files.deleteIfExists(f);
            }
        }
    }

    /** @param end nanoTime at which reading stops */
    Look look(Settings.Ocr set, How how, long end) { return new Look(set, how, end); }

    /** the page that comes with the plugin, to see how long one takes on this server; null: another one is being read or it did not work */
    String sample(List<String> with, long end) throws IOException {
        Path f = Run.file(".img");
        try (InputStream in = Ocr.class.getResourceAsStream("sample.png")) {
            if (in == null || save(in, f) == null) { return null; }
            Run.Result r = text(f, with, DPI, 1, end);
            return r.good() ? tidy(new String(r.out(), StandardCharsets.UTF_8)) : null;
        } finally {
            Files.deleteIfExists(f);
        }
    }

    private Run.Result text(Path f, List<String> with, int dpi, int pages, long end) throws IOException {
        try {
            if (!one.tryLock(Math.max(0, end - System.nanoTime()), TimeUnit.NANOSECONDS)) { return new Run.Result(new byte[0], false, true); }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException(e);
        }
        try {
            List<String> c = new ArrayList<>(List.of("tesseract", f.toString(), "stdout", "-l", String.join("+", with), "--psm", "1"));   // 1: finds out which way up it is
            if (dpi > 0) { c.addAll(List.of("--dpi", String.valueOf(dpi))); }
            return Run.start(end, Math.min(1800, PAGE_SECONDS * pages), MEMORY, 4 << 20, null, c.toArray(new String[0]));
        } finally {
            one.unlock();
        }
    }

    /** Between Chinese and Japanese characters Tesseract writes blanks, and a word goes on in the next line. */
    static String tidy(String s) { return APART.matcher(s).replaceAll(""); }

    private static int length(Seen s) { return s == null || s.text == null ? 0 : s.text.length(); }

    private void keep(String k, Seen s) {
        if (length(s) > MAX_CHARS / 8) { return; }
        synchronized (known) {
            chars += length(s) - length(known.put(k, s));
            for (Iterator<Seen> i = known.values().iterator(); i.hasNext() && (known.size() > MAX_KNOWN || chars > MAX_CHARS);) {
                chars -= length(i.next());
                i.remove();
            }
        }
    }

    /** @return the fingerprint of what was saved, or null: too large */
    static String save(InputStream in, Path to) throws IOException {
        try (OutputStream out = Files.newOutputStream(to)) {
            DigestInputStream d = new DigestInputStream(in, MessageDigest.getInstance("SHA-256"));
            byte[] b = new byte[65536];
            long n = 0;
            for (int k; (k = d.read(b)) > 0;) {
                n += k;
                if (n > MAX_FILE) { return null; }
                out.write(b, 0, k);
            }
            return String.format(Locale.ROOT, "%064x", new java.math.BigInteger(1, d.getMessageDigest().digest()));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    // ---------------------------------------------------------------- what kind of picture, how large: nothing is decoded here

    /** @param m the first 12 bytes */
    static boolean picture(byte[] m) {
        return starts(m, 0x89, 'P', 'N', 'G') || starts(m, 0xff, 0xd8, 0xff) || starts(m, 'G', 'I', 'F', '8', '7', 'a') || starts(m, 'G', 'I', 'F', '8', '9', 'a') || starts(m, 'I', 'I', 42, 0) || starts(m, 'M', 'M', 0, 42)
            || starts(m, 'B', 'M') && m.length == 12 && m[6] == 0 && m[7] == 0 && m[8] == 0 && m[9] == 0 || starts(m, 'R', 'I', 'F', 'F') && m.length == 12 && new String(m, 8, 4, StandardCharsets.ISO_8859_1).equals("WEBP");
    }

    private static boolean starts(byte[] m, int... with) {
        for (int i = 0; i < with.length; i++) { if (i >= m.length || (m[i] & 255) != with[i]) { return false; } }
        return true;
    }

    /** whether pdftoppm has drawn a page: its files begin with P5 and the size */
    private static boolean drawn(Path f) throws IOException {
        try (InputStream in = Files.newInputStream(f)) {
            String[] s = new String(in.readNBytes(40), StandardCharsets.ISO_8859_1).split("\\s+", 4);
            return s.length == 4 && s[0].equals("P5") && s[1].matches("\\d{2,6}") && s[2].matches("\\d{2,6}");
        }
    }

    private static volatile Boolean after;

    /** Whether the installed version writes a mark after every page (4), or only between them (5): an empty page shows it. Null: not known. */
    private Boolean after() throws IOException {
        if (after != null) { return after; }
        Path f = Run.file(".img");
        try (OutputStream out = Files.newOutputStream(f)) {
            byte[] white = new byte[40_000];
            java.util.Arrays.fill(white, (byte) 255);
            out.write("P5\n200 200\n255\n".getBytes(StandardCharsets.US_ASCII));
            out.write(white);
            out.flush();
            Run.Result r = text(f, set(), DPI, 1, System.nanoTime() + 20_000_000_000L);
            if (r.good()) { after = new String(r.out(), StandardCharsets.UTF_8).contains("\f"); }
            return after;
        } finally {
            Files.deleteIfExists(f);
        }
    }

    private static List<String> set() { return langs().contains("eng") ? List.of("eng") : langs().subList(0, Math.min(1, langs().size())); }

    /** In a TIFF Tesseract leaves out pages it cannot read, without an error. Where that is not clear a page is missing. @param after see {@link #after()} */
    static boolean all(String raw, int pages, Boolean after) {
        long marks = raw.chars().filter(c -> c == '\f').count();
        return marks >= pages || !Boolean.TRUE.equals(after) && marks == pages - 1 && !raw.isEmpty() && (after != null || !raw.endsWith("\f"));
    }

    private static boolean tiff(Path f) throws IOException {
        try (InputStream in = Files.newInputStream(f)) {
            byte[] m = in.readNBytes(4);
            return starts(m, 'I', 'I') || starts(m, 'M', 'M');
        }
    }

    /** a file being read, with the place in it */
    private static final class In extends DataInputStream {
        private final Place place;
        private In(Place p) {
            super(p);
            place = p;
        }
        static In of(Path f) throws IOException { return new In(new Place(new java.io.BufferedInputStream(Files.newInputStream(f), 65536))); }
        long at() { return place.n; }
        int little() throws IOException { return Integer.reverseBytes(readInt()); }
        int small() throws IOException { return Short.toUnsignedInt(Short.reverseBytes(readShort())); }
    }

    private static final class Place extends java.io.FilterInputStream {
        long n;
        Place(InputStream in) { super(in); }
        @Override public int read() throws IOException { int c = in.read(); n += c < 0 ? 0 : 1; return c; }
        @Override public int read(byte[] b, int o, int l) throws IOException { int k = in.read(b, o, l); n += Math.max(0, k); return k; }
        @Override public long skip(long l) throws IOException { long k = in.skip(l); n += k; return k; }
        @Override public boolean markSupported() { return false; }
    }

    /** @return null: not known; then the limits of the process that reads it have to do */
    static Size size(Path f) throws IOException {
        long all = Files.size(f);
        byte[] m;
        try (InputStream in = Files.newInputStream(f)) { m = in.readNBytes(12); }
        Size s = null;
        try (In in = In.of(f)) {
            if (starts(m, 0x89, 'P', 'N', 'G')) { s = png(in, all); }
            else if (starts(m, 0xff, 0xd8)) { s = jpeg(in); }
            else if (starts(m, 'G', 'I', 'F')) { s = gif(in, all); }
            else if (starts(m, 'I', 'I') || starts(m, 'M', 'M')) { s = tiff(f, all); }
            else if (starts(m, 'R', 'I', 'F', 'F')) { s = webp(in, all); }
            else if (starts(m, 'B', 'M')) { s = bmp(in, all); }
        } catch (EOFException e) {
            s = null;
        }
        boolean more = other(f, all);
        return more ? new Size(s == null ? 1000 : s.width, s == null ? 1000 : s.height, s == null ? 1 : s.pages, true) : s;
    }

    /** whether programs would open the file as something else: a PDF may begin somewhat later, a ZIP file is read from its end */
    private static boolean other(Path f, long all) throws IOException {
        try (java.io.RandomAccessFile r = new java.io.RandomAccessFile(f.toFile(), "r")) {
            byte[] b = new byte[(int) Math.min(all, 1100)];
            r.readFully(b);
            if (new String(b, StandardCharsets.ISO_8859_1).contains("%PDF-")) { return true; }
            b = new byte[(int) Math.min(all, 66_000)];
            r.seek(all - b.length);
            r.readFully(b);
            return new String(b, StandardCharsets.ISO_8859_1).contains("PK\5\6");
        }
    }

    private static Size png(In in, long all) throws IOException {
        in.skipNBytes(16);   // with the name of the first block, IHDR
        int w = in.readInt(), h = in.readInt();
        in.skipNBytes(9);
        boolean moves = false;
        for (;;) {   // each round goes on in the file
            int n = in.readInt();
            String k = new String(in.readNBytes(4), StandardCharsets.ISO_8859_1);
            moves |= k.equals("acTL");
            if (n < 0) { return null; }
            in.skipNBytes(n + 4L);
            if (k.equals("IEND")) { break; }
        }
        return w <= 0 || h <= 0 ? null : new Size(w, h, 1, moves || in.at() < all);
    }

    private static Size jpeg(In in) throws IOException {
        in.skipNBytes(2);
        int w = 0, h = 0, k = -1;
        try {
            for (;;) {
                if (k < 0 && in.readUnsignedByte() != 0xff) { return null; }
                if (k < 0) { k = in.readUnsignedByte(); }
                while (k == 0xff) { k = in.readUnsignedByte(); }
                if (k == 0xd9) { break; }
                int n = in.readUnsignedShort();
                if (n < 2) { return null; }
                if (k >= 0xc0 && k <= 0xcf && k != 0xc4 && k != 0xc8 && k != 0xcc && n > 6) {
                    in.readUnsignedByte();
                    h = in.readUnsignedShort();
                    w = in.readUnsignedShort();
                    n -= 5;
                }
                in.skipNBytes(n - 2L);
                if (k != 0xda) {
                    k = -1;
                    continue;
                }
                for (;;) {   // the picture itself, up to the next mark
                    int c = in.readUnsignedByte();
                    if (c != 0xff) { continue; }
                    while (c == 0xff) { c = in.readUnsignedByte(); }
                    if (c != 0 && (c < 0xd0 || c > 0xd7)) {
                        k = c;
                        break;
                    }
                }
            }
        } catch (EOFException e) {
            return w == 0 || h == 0 ? null : new Size(w, h, 1, false);   // cut off: what there is of it
        }
        // cameras add data of their own after the end; an archive there is something else
        byte[] b = new byte[65536 + 8];
        boolean odd = false;
        for (int have = 0, n; !odd && (n = in.read(b, have, b.length - have)) > 0;) {
            have += n;
            String s = new String(b, 0, have, StandardCharsets.ISO_8859_1);
            odd = s.contains("%PDF-") || s.contains("PK\3\4") || s.contains("Rar!\u001a\u0007") || s.contains("7z\u00bc\u00af\u0027\u001c");
            int keep = Math.min(8, have);
            System.arraycopy(b, have - keep, b, 0, keep);
            have = keep;
        }
        return w == 0 || h == 0 ? null : new Size(w, h, 1, odd);
    }

    private static Size gif(In in, long all) throws IOException {
        in.skipNBytes(6);
        int w = in.small(), h = in.small(), flags = in.readUnsignedByte(), frames = 0;
        in.skipNBytes(2 + ((flags & 128) != 0 ? 3L << (flags & 7) + 1 : 0));
        try {
            for (;;) {
                int k = in.readUnsignedByte();
                if (k == ',') {
                    frames++;
                    int x = in.small(), y = in.small();   // programs show the frame, even when it is larger than the whole says
                    w = Math.max(w, x + in.small());
                    h = Math.max(h, y + in.small());
                    int f = in.readUnsignedByte();
                    in.skipNBytes(1 + ((f & 128) != 0 ? 3L << (f & 7) + 1 : 0));
                } else if (k == '!') {
                    in.skipNBytes(1);
                } else {
                    return new Size(w, h, 1, frames > 1 || k != ';' || in.at() < all);
                }
                for (int n; (n = in.readUnsignedByte()) > 0;) { in.skipNBytes(n); }
            }
        } catch (EOFException e) {
            return new Size(w, h, 1, true);
        }
    }

    private static Size webp(In in, long all) throws IOException {
        in.skipNBytes(4);
        long n = Integer.toUnsignedLong(in.little()) + 8;
        boolean moves = false;
        for (in.skipNBytes(4); in.at() + 8 <= Math.min(n, all);) {
            String k = new String(in.readNBytes(4), StandardCharsets.ISO_8859_1);
            long l = Integer.toUnsignedLong(in.little());
            moves |= k.equals("ANIM") || k.equals("ANMF");
            in.skipNBytes(Math.min(l + (l & 1), all - in.at()));
        }
        return moves || n + 1 < all ? new Size(1000, 1000, 1, true) : null;
    }

    private static Size bmp(In in, long all) throws IOException {
        in.skipNBytes(2);
        long n = Integer.toUnsignedLong(in.little());
        in.skipNBytes(12);
        int w = in.little(), h = in.little();
        return w <= 0 || h == 0 || h == Integer.MIN_VALUE ? null : new Size(w, Math.abs(h), 1, n > 0 && n + 4 < all);
    }

    /** the chain of pages; a page that is not in it would not be read either */
    private static Size tiff(Path f, long all) throws IOException {
        try (java.io.RandomAccessFile r = new java.io.RandomAccessFile(f.toFile(), "r")) {
            java.nio.ByteBuffer b = java.nio.ByteBuffer.allocate(8);
            r.readFully(b.array());
            java.nio.ByteOrder o = b.get(0) == 'I' ? java.nio.ByteOrder.LITTLE_ENDIAN : java.nio.ByteOrder.BIG_ENDIAN;
            long at = Integer.toUnsignedLong(b.order(o).getInt(4)), w = 0, h = 0;
            int pages = 0;
            while (at != 0) {
                if (++pages > 1000 || at < 8 || at + 2 > all) { return new Size(1000, 1000, Math.min(pages, 1000), true); }
                r.seek(at);
                byte[] two = new byte[2];
                r.readFully(two);
                int n = Short.toUnsignedInt(java.nio.ByteBuffer.wrap(two).order(o).getShort());
                byte[] e = new byte[n * 12 + 4];
                r.readFully(e);
                java.nio.ByteBuffer x = java.nio.ByteBuffer.wrap(e).order(o);
                for (int i = 0; i < n; i++) {
                    int tag = Short.toUnsignedInt(x.getShort(i * 12)), kind = x.getShort(i * 12 + 2);
                    long v = kind == 3 ? Short.toUnsignedLong(x.getShort(i * 12 + 8)) : Integer.toUnsignedLong(x.getInt(i * 12 + 8));
                    if (tag == 256) { w = Math.max(w, v); }
                    if (tag == 257) { h = Math.max(h, v); }
                }
                at = Integer.toUnsignedLong(x.getInt(n * 12));
            }
            return w < 1 || h < 1 || w > 1_000_000 || h > 1_000_000 ? new Size(1000, 1000, Math.max(1, pages), true) : new Size((int) w, (int) h, pages, false);
        }
    }

    /** for the tests: what is known, without the pictures */
    int known() { synchronized (known) { return known.size(); } }
}
