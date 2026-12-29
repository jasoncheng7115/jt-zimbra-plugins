package io.github.jasoncheng7115.zbrwho;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.function.Consumer;
import java.util.zip.GZIPInputStream;

/** Reads what was added to a log since the last time, also over its daily change to a new file. Memory is bounded. */
final class Tail {
    private static final int BLOCK = 1 << 16;
    private final Path file;
    private final long perCall;
    String inode = "";
    long at;

    Tail(Path file, long perCall) { this.file = file; this.perCall = perCall; }

    /** from the beginning again */
    void start() {
        inode = "";
        at = 0;
    }

    /** from what is written from now on */
    void end() throws IOException {
        inode = inode(file);
        at = Files.size(file);
    }

    /** the day in the first line, "2026-12-29", or "" */
    String day() throws IOException {
        try (InputStream in = Files.newInputStream(file)) {
            String s = new String(in.readNBytes(10), StandardCharsets.UTF_8);
            return s.matches("\\d{4}-\\d\\d-\\d\\d") ? s : "";
        }
    }

    static String name(Path p) { return p.toFile().getName(); }

    private static String inode(Path p) throws IOException {
        return String.valueOf(Files.readAttributes(p, BasicFileAttributes.class).fileKey());
    }

    /** @return whether there is more to read at once */
    boolean read(Consumer<String> line) throws IOException {
        String now = inode(file);
        if (!inode.isEmpty() && !now.equals(inode)) {   // the day changed: first the rest of the old file, if it is not packed yet
            Path old = renamed();
            if (old != null) {
                long before = at;
                part(old, line);
                if (at > before && at < Files.size(old)) { return true; }   // until nothing more comes
            }
            at = 0;
        } else if (Files.size(file) < at) {
            at = 0;   // emptied in place
        }
        inode = now;
        return part(file, line);
    }

    private Path renamed() throws IOException {
        try (DirectoryStream<Path> d = Files.newDirectoryStream(file.resolveSibling(""), name(file) + ".*")) {
            for (Path p : d) { if (!p.toString().endsWith(".gz") && inode(p).equals(inode)) { return p; } }
        }
        return null;
    }

    private boolean part(Path p, Consumer<String> line) throws IOException {
        long before = at;
        try (RandomAccessFile f = new RandomAccessFile(p.toFile(), "r")) {
            long end = Math.min(f.length(), at + perCall);
            f.seek(at);
            byte[] b = new byte[BLOCK];
            Lines l = new Lines(line);
            for (long pos = at; pos < end;) {
                int n = f.read(b, 0, (int) Math.min(b.length, end - pos));
                if (n < 0) { break; }
                l.take(b, n);
                pos += n;
                at = pos - l.open;   // a line still being written is read next time
            }
            if (l.open >= perCall) { at += l.open; }   // no end in sight: no log line
            return at > before && f.length() - at > perCall / 2;   // a piece without the end of a line is no reason to hurry
        }
    }

    /** a file of an earlier day, packed or not, from a place on (EOFException when it is shorter) */
    static void whole(Path p, long from, Consumer<String> line) throws IOException {
        try (InputStream raw = new BufferedInputStream(Files.newInputStream(p)); InputStream in = p.toString().endsWith(".gz") ? new GZIPInputStream(raw) : raw) {
            in.skipNBytes(from);
            byte[] b = new byte[BLOCK];
            Lines l = new Lines(line);
            for (int n; (n = in.read(b)) >= 0;) { l.take(b, n); }
        }
    }

    /** cuts bytes into lines; of a line longer than the limit the beginning and the end are kept (see AuditLine.CUT) */
    private static final class Lines {
        private final Consumer<String> to;
        private final byte[] head = new byte[AuditLine.HEAD], tail = new byte[AuditLine.TAIL];
        private long open;

        Lines(Consumer<String> to) { this.to = to; }

        void take(byte[] b, int n) {
            for (int i = 0; i < n; i++) {
                if (b[i] == '\n') {
                    to.accept(line());
                    open = 0;
                } else {
                    if (open < head.length) { head[(int) open] = b[i]; } else { tail[(int) ((open - head.length) % tail.length)] = b[i]; }
                    open++;
                }
            }
        }

        private String line() {
            String front = new String(head, 0, (int) Math.min(open, head.length), StandardCharsets.UTF_8);
            long more = open - head.length;
            if (more <= 0) { return front; }
            byte[] end = new byte[(int) Math.min(more, tail.length)];
            for (int i = 0; i < end.length; i++) { end[i] = tail[(int) ((more - end.length + i) % tail.length)]; }
            String back = new String(end, StandardCharsets.UTF_8);
            if (more <= tail.length) { return front + back; }
            int a = front.length(), z = 0;   // a row of ';' cut in two says nothing any more
            while (a > 0 && front.charAt(a - 1) == ';') { a--; }
            while (z < back.length() && back.charAt(z) == ';') { z++; }
            return front.substring(0, a) + AuditLine.CUT + back.substring(z);
        }
    }
}
