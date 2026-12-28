package io.github.jasoncheng7115.zbr2fa;

import java.nio.charset.StandardCharsets;

/** QR code (ISO/IEC 18004), as much of it as an address for an authenticator app needs: bytes, error correction M, up to version 15. */
final class Qr {

    /** For versions 1 to 15 at level M: error correction bytes of each block, and number of blocks. */
    private static final int[] EC = {10, 16, 26, 18, 24, 16, 18, 22, 22, 26, 30, 22, 22, 24, 24};
    private static final int[] BLOCKS = {1, 1, 1, 2, 2, 4, 4, 4, 5, 5, 5, 8, 9, 9, 10};
    private static final int[] LOG = new int[256];
    private static final int[] EXP = new int[510];

    static {
        for (int i = 0, x = 1; i < 255; i++) {
            EXP[i] = x;
            EXP[i + 255] = x;
            LOG[x] = i;
            x = x << 1 ^ (x > 127 ? 0x11D : 0);
        }
    }

    private final int version;
    private final int size;
    private final boolean[][] dark;    // [row][column]
    private final boolean[][] fixed;   // patterns that carry no data

    private Qr(int version) {
        this.version = version;
        size = 17 + 4 * version;
        dark = new boolean[size][size];
        fixed = new boolean[size][size];
    }

    /** @return one string of 0 and 1 for each row, or null when the text is too long */
    static String[] rows(String text) {
        byte[] data = text.getBytes(StandardCharsets.UTF_8);
        for (int v = 1; v <= EC.length; v++) {
            Qr q = new Qr(v);
            q.patterns();
            int all = q.freeModules() / 8;
            int room = all - EC[v - 1] * BLOCKS[v - 1];
            int head = v < 10 ? 12 : 20;
            if (head + data.length * 8 <= room * 8) {
                q.place(protect(pack(data, room, v), all, v));
                q.mask();
                return q.print();
            }
        }
        return null;
    }

    private static byte[] pack(byte[] data, int room, int v) {
        StringBuilder bits = new StringBuilder("0100");
        add(bits, data.length, v < 10 ? 8 : 16);
        for (byte b : data) {
            add(bits, b & 255, 8);
        }
        while (bits.length() < room * 8 && (bits.length() % 8 != 0 || !bits.substring(bits.length() - 4).equals("0000"))) {
            bits.append('0');   // terminator and the rest of the byte
            if (bits.length() % 8 == 0) {
                break;
            }
        }
        byte[] out = new byte[room];
        int n = bits.length() / 8;
        for (int i = 0; i < room; i++) {
            out[i] = (byte) (i < n ? Integer.parseInt(bits.substring(i * 8, i * 8 + 8), 2) : (i - n) % 2 == 0 ? 0xEC : 0x11);
        }
        return out;
    }

    private static void add(StringBuilder bits, int value, int length) {
        for (int i = length - 1; i >= 0; i--) {
            bits.append((char) ('0' + (value >> i & 1)));
        }
    }

    /** Splits the data into blocks, adds the error correction and interleaves everything. */
    private static byte[] protect(byte[] data, int all, int v) {
        int blocks = BLOCKS[v - 1];
        int ec = EC[v - 1];
        int small = data.length / blocks;
        int longer = data.length % blocks;   // so many blocks at the end have one byte more
        byte[][] parts = new byte[blocks][];
        byte[][] checks = new byte[blocks][];
        for (int b = 0, at = 0; b < blocks; b++) {
            int n = small + (b >= blocks - longer ? 1 : 0);
            parts[b] = java.util.Arrays.copyOfRange(data, at, at + n);
            checks[b] = remainder(parts[b], ec);
            at += n;
        }
        byte[] out = new byte[all];
        int k = 0;
        for (int i = 0; i <= small; i++) {
            for (byte[] p : parts) {
                if (i < p.length) {
                    out[k++] = p[i];
                }
            }
        }
        for (int i = 0; i < ec; i++) {
            for (byte[] c : checks) {
                out[k++] = c[i];
            }
        }
        return out;
    }

    /** Reed-Solomon: remainder of the data divided by (x - 1)(x - 2)(x - 4)... */
    private static byte[] remainder(byte[] data, int ec) {
        int[] g = new int[ec + 1];
        g[0] = 1;
        for (int i = 0; i < ec; i++) {
            for (int j = i + 1; j > 0; j--) {
                g[j] ^= times(g[j - 1], EXP[i]);
            }
        }
        int[] r = new int[ec];
        for (byte b : data) {
            int f = (b & 255) ^ r[0];
            System.arraycopy(r, 1, r, 0, ec - 1);
            r[ec - 1] = 0;
            for (int j = 0; j < ec; j++) {
                r[j] ^= times(g[j + 1], f);
            }
        }
        byte[] out = new byte[ec];
        for (int i = 0; i < ec; i++) {
            out[i] = (byte) r[i];
        }
        return out;
    }

    private static int times(int a, int b) {
        return a == 0 || b == 0 ? 0 : EXP[LOG[a] + LOG[b]];
    }

    private void set(int row, int col, boolean on) {
        dark[row][col] = on;
        fixed[row][col] = true;
    }

    private void patterns() {
        for (int i = 0; i < size; i++) {
            set(6, i, i % 2 == 0);
            set(i, 6, i % 2 == 0);
        }
        eye(3, 3);
        eye(3, size - 4);
        eye(size - 4, 3);
        if (version > 1) {
            int n = version / 7 + 2;
            int step = (version * 4 + n * 2 + 1) / (n * 2 - 2) * 2;
            int[] at = new int[n];
            at[0] = 6;
            for (int i = n - 1, p = size - 7; i > 0; i--, p -= step) {
                at[i] = p;
            }
            for (int i = 0; i < n; i++) {
                for (int j = 0; j < n; j++) {
                    if (!(i == 0 && j == 0 || i == 0 && j == n - 1 || i == n - 1 && j == 0)) {
                        for (int r = -2; r <= 2; r++) {
                            for (int c = -2; c <= 2; c++) {
                                set(at[i] + r, at[j] + c, Math.max(Math.abs(r), Math.abs(c)) != 1);
                            }
                        }
                    }
                }
            }
        }
        format(0);
        if (version > 6) {
            int rem = version;
            for (int i = 0; i < 12; i++) {
                rem = rem << 1 ^ (rem >> 11) * 0x1F25;
            }
            int bits = version << 12 | rem;
            for (int i = 0; i < 18; i++) {
                set(size - 11 + i % 3, i / 3, (bits >> i & 1) == 1);
                set(i / 3, size - 11 + i % 3, (bits >> i & 1) == 1);
            }
        }
    }

    private void eye(int row, int col) {
        for (int r = -4; r <= 4; r++) {
            for (int c = -4; c <= 4; c++) {
                int d = Math.max(Math.abs(r), Math.abs(c));
                if (row + r >= 0 && row + r < size && col + c >= 0 && col + c < size) {
                    set(row + r, col + c, d != 2 && d != 4);
                }
            }
        }
    }

    /** Level M has the number 0, so only the mask counts. */
    private void format(int mask) {
        int rem = mask;
        for (int i = 0; i < 10; i++) {
            rem = rem << 1 ^ (rem >> 9) * 0x537;
        }
        int bits = (mask << 10 | rem) ^ 0x5412;
        for (int i = 0; i < 15; i++) {
            boolean on = (bits >> i & 1) == 1;
            if (i < 8) {
                set(i < 6 ? i : i + 1, 8, on);
                set(8, size - 1 - i, on);
            } else {
                set(8, i == 8 ? 7 : 14 - i, on);
                set(size - 15 + i, 8, on);
            }
        }
        set(size - 8, 8, true);
    }

    private int freeModules() {
        int n = 0;
        for (boolean[] row : fixed) {
            for (boolean f : row) {
                n += f ? 0 : 1;
            }
        }
        return n;
    }

    /** From the lower right corner, two columns at a time, up and down. */
    private void place(byte[] all) {
        int i = 0;
        for (int right = size - 1; right > 0; right -= 2) {
            if (right == 6) {
                right = 5;
            }
            boolean up = (right + 1 & 2) == 0;
            for (int k = 0; k < size; k++) {
                for (int col = right; col > right - 2; col--) {
                    int row = up ? size - 1 - k : k;
                    if (!fixed[row][col] && i < all.length * 8) {
                        dark[row][col] = (all[i / 8] >> 7 - i % 8 & 1) == 1;
                        i++;
                    }
                }
            }
        }
    }

    private void mask() {
        int best = 0;
        int least = Integer.MAX_VALUE;
        for (int m = 0; m < 8; m++) {
            flip(m);
            format(m);
            int p = penalty();
            if (p < least) {
                least = p;
                best = m;
            }
            flip(m);
        }
        flip(best);
        format(best);
    }

    private void flip(int m) {
        for (int y = 0; y < size; y++) {
            for (int x = 0; x < size; x++) {
                dark[y][x] ^= !fixed[y][x] && hit(m, x, y);
            }
        }
    }

    private static boolean hit(int m, int x, int y) {
        switch (m) {
            case 0:
                return (x + y) % 2 == 0;
            case 1:
                return y % 2 == 0;
            case 2:
                return x % 3 == 0;
            case 3:
                return (x + y) % 3 == 0;
            case 4:
                return (x / 3 + y / 2) % 2 == 0;
            case 5:
                return x * y % 2 + x * y % 3 == 0;
            case 6:
                return (x * y % 2 + x * y % 3) % 2 == 0;
            default:
                return ((x + y) % 2 + x * y % 3) % 2 == 0;
        }
    }

    /** The lower, the easier to read for a camera. */
    private int penalty() {
        int sum = 0;
        int on = 0;
        for (int a = 0; a < size; a++) {
            StringBuilder row = new StringBuilder();
            StringBuilder col = new StringBuilder();
            for (int b = 0; b < size; b++) {
                row.append(dark[a][b] ? '1' : '0');
                col.append(dark[b][a] ? '1' : '0');
                on += dark[a][b] ? 1 : 0;
                if (a > 0 && b > 0 && dark[a][b] == dark[a - 1][b] && dark[a][b] == dark[a][b - 1] && dark[a][b] == dark[a - 1][b - 1]) {
                    sum += 3;
                }
            }
            sum += line(row.toString()) + line(col.toString());
        }
        return sum + Math.abs(on * 20 - size * size * 10) / (size * size) * 10;
    }

    private static int line(String s) {
        int sum = 0;
        for (int i = 0, run = 0; i < s.length(); i++) {
            run = i > 0 && s.charAt(i) == s.charAt(i - 1) ? run + 1 : 1;
            sum += run == 5 ? 3 : run > 5 ? 1 : 0;
        }
        for (String like : new String[] {"10111010000", "00001011101"}) {
            for (int i = s.indexOf(like); i >= 0; i = s.indexOf(like, i + 1)) {
                sum += 40;
            }
        }
        return sum;
    }

    private String[] print() {
        String[] out = new String[size];
        for (int y = 0; y < size; y++) {
            StringBuilder b = new StringBuilder(size);
            for (int x = 0; x < size; x++) {
                b.append(dark[y][x] ? '1' : '0');
            }
            out[y] = b.toString();
        }
        return out;
    }
}
