package io.github.jasoncheng7115.zbrwho;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/**
 * What one mailbox server answers to another: lines of fields with tabs between them, a head and an end. An answer without its end, from
 * another server or to another question is no answer. docs/SPEC.md, "Several servers".
 */
final class Wire {
    static final int PROTOCOL = 1, MAX = 8 << 20, MAX_QUESTION = 1 << 20;
    private static final int MAX_FIELDS = 1100, ROOM = 64;
    private static final String NAME = "jt-zbr-who";

    private Wire() { }

    static final class Bad extends IOException {
        private static final long serialVersionUID = 1L;
        Bad(String what) { super(what); }
    }

    static String hash(byte[] question) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(question));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    static final class Out {
        private final ByteArrayOutputStream b = new ByteArrayOutputStream(4096);
        private final int max;
        private int lines;
        private boolean cut;

        Out(String server, long now, String version, int keepDays, String hash) { this(MAX, server, now, version, keepDays, hash); }

        Out(int max, String server, long now, String version, int keepDays, String hash) {
            this.max = max;
            line(NAME, PROTOCOL, server, now, version, keepDays, hash);
        }

        /** @return false: no room any more */
        boolean line(Object... fields) {
            StringBuilder s = new StringBuilder();
            for (Object f : fields) { s.append(s.length() == 0 ? "" : "\t").append(f); }
            byte[] l = s.append('\n').toString().getBytes(StandardCharsets.UTF_8);
            if (b.size() + l.length > max - ROOM) { cut = true; return false; }
            b.write(l, 0, l.length);
            lines++;
            return true;
        }

        void cut() { cut = true; }

        byte[] end() {
            byte[] l = ("END\t" + lines + "\t" + (cut ? 1 : 0) + "\n").getBytes(StandardCharsets.UTF_8);
            b.write(l, 0, l.length);
            return b.toByteArray();
        }
    }

    static final class In {
        final long now;
        final String version;
        final int keepDays;
        final boolean cut;
        private final byte[] b;
        private final int end;
        private int at, lines;
        private final int all;

        In(byte[] b, String server, String hash) throws Bad {
            this.b = b;
            int e = b.length - 1;
            if (b.length > MAX || e < 1 || b[e] != '\n') { throw new Bad("no end"); }
            int from = e;
            while (from > 0 && b[from - 1] != '\n') { from--; }
            String[] last = text(from, e).split("\t", -1);
            if (last.length != 3 || !last[0].equals("END")) { throw new Bad("no end"); }
            end = from;
            all = (int) number(last[1], MAX);
            cut = last[2].equals("1");
            String[] h = next();
            if (h == null || h.length != 7 || !h[0].equals(NAME)) { throw new Bad("head"); }
            if (number(h[1], 1000) != PROTOCOL) { throw new Bad("protocol"); }
            if (!h[2].equals(server)) { throw new Bad("another server answered"); }
            if (!h[6].equals(hash)) { throw new Bad("answer to another question"); }
            now = number(h[3], Long.MAX_VALUE);
            version = word(h[4], 40);
            keepDays = (int) number(h[5], 100_000);
        }

        /** the next line, or null; then the number of lines was right */
        String[] next() throws Bad {
            if (at >= end) {
                if (lines != all) { throw new Bad("lines"); }
                return null;
            }
            int to = at;
            while (b[to] != '\n') { to++; }
            String[] f = text(at, to).split("\t", MAX_FIELDS);
            at = to + 1;
            lines++;
            return f;
        }

        private String text(int from, int to) throws Bad {
            try {
                return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(b, from, to - from)).toString();
            } catch (java.nio.charset.CharacterCodingException e) {
                throw new Bad("text");
            }
        }
    }

    static long number(String s, long max) throws Bad {
        try {
            long n = Long.parseLong(s);
            if (n >= 0 && n <= max) { return n; }
        } catch (NumberFormatException e) {
            throw new Bad("number");
        }
        throw new Bad("number");
    }

    /** a text as this plugin stores it */
    static String word(String s, int max) throws Bad {
        if (s.length() > max || !Text.clean(s, max).equals(s)) { throw new Bad("text"); }
        return s;
    }

    static String address(String s) throws Bad {
        if (!s.isEmpty() && !Address.clean(s).equals(s)) { throw new Bad("address"); }
        return s;
    }
}
