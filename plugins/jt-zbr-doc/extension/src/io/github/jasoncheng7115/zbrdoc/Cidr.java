package io.github.jasoncheng7115.zbrdoc;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.util.List;
import java.util.regex.Pattern;

/**
 * One IPv4 or IPv6 network (address/prefix), for the per-server source-address allow list.
 * Only IP literals are accepted (never a host name, so parsing never does a DNS lookup).
 * An IPv4-mapped IPv6 address (::ffff:192.0.2.1) is matched as the IPv4 address.
 */
final class Cidr {

    private static final Pattern V4 = Pattern.compile("^[0-9]{1,3}(\\.[0-9]{1,3}){3}$");
    private static final Pattern V6 = Pattern.compile("^[0-9A-Fa-f:.]{2,45}$");
    /** MASK[k]: a byte with its k leading bits set (k = 0..8). */
    private static final int[] MASK = { 0x00, 0x80, 0xC0, 0xE0, 0xF0, 0xF8, 0xFC, 0xFE, 0xFF };

    private final byte[] net;
    private final int bits;

    private Cidr(byte[] net, int bits) {
        this.net = net;
        this.bits = bits;
    }

    /** "192.0.2.10", "192.0.2.0/24", "2001:db8::/32". Host bits are cleared. */
    static Cidr parse(String s) {
        if (s == null) {
            throw new IllegalArgumentException("cidr");
        }
        String t = s.trim();
        if (t.matches(".*\\s.*")) {
            throw new IllegalArgumentException("cidr");
        }
        int slash = t.indexOf('/');
        String addr = slash < 0 ? t : t.substring(0, slash);
        InetAddress a = literal(addr);
        if (a == null) {
            throw new IllegalArgumentException("cidr");
        }
        byte[] b = a.getAddress();
        int max = b.length * 8;
        int bits = max;
        if (slash >= 0) {
            String p = t.substring(slash + 1);
            if (!p.matches("^[0-9]{1,3}$")) {
                throw new IllegalArgumentException("cidr");
            }
            bits = Integer.parseInt(p);
            if (bits < 0 || bits > max) {
                throw new IllegalArgumentException("cidr");
            }
        }
        for (int i = 0; i < b.length; i++) {
            b[i] &= (byte) byteMask(bits, i);
        }
        return new Cidr(b, bits);
    }

    /**
     * The mask (0x00..0xFF) of byte i (0..15) of a /bits prefix (0..128): 0xFF when the prefix covers the whole byte,
     * 0x00 when it ends before the byte, else the prefix's leading bits within the byte. No arithmetic on bits itself:
     * the byte starts at a multiple of 8, so the number of bits kept in a partly covered byte is bits & 7.
     */
    static int byteMask(int bits, int i) {
        int start = i * 8;   // i is a byte index, never input
        if (bits >= start + 8) {
            return MASK[8];
        }
        if (bits <= start) {
            return MASK[0];
        }
        return MASK[bits & 7];
    }

    /** An IP literal (no zone id, no host name), or null. */
    static InetAddress literal(String s) {
        if (s == null) {
            return null;
        }
        String t = s.trim();
        if (t.startsWith("[") && t.endsWith("]")) {
            t = t.substring(1, t.length() - 1);
        }
        try {
            if (V4.matcher(t).matches()) {
                for (String o : t.split("\\.")) {
                    if (Integer.parseInt(o) > 255 || (o.length() > 1 && o.startsWith("0"))) {
                        return null;
                    }
                }
                return InetAddress.getByName(t);
            }
            if (t.indexOf(':') >= 0 && V6.matcher(t).matches()) {
                return InetAddress.getByName(t);   // a literal: no lookup
            }
        } catch (Exception e) {
            return null;
        }
        return null;
    }

    boolean matches(InetAddress a) {
        if (a == null) {
            return false;
        }
        byte[] b = a.getAddress();
        if (b.length != net.length) {
            return false;
        }
        for (int i = 0; i < b.length; i++) {
            int mask = byteMask(bits, i);
            if ((b[i] & mask) != (net[i] & 0xff)) {
                return false;
            }
        }
        return true;
    }

    /** Does this network contain all of o (same family, o's prefix at least as long and inside this one)? */
    boolean contains(Cidr o) {
        if (o == null || o.net.length != net.length || o.bits < bits) {
            return false;
        }
        for (int i = 0; i < net.length; i++) {
            int mask = byteMask(bits, i);
            if ((o.net[i] & mask) != (net[i] & 0xff)) {
                return false;
            }
        }
        return true;
    }

    /**
     * The addresses in both lists, as networks: two networks overlap only when one contains the other, and then the
     * smaller one is the overlap.
     */
    static List<String> intersect(List<Cidr> a, List<Cidr> b) {
        java.util.Set<String> out = new java.util.LinkedHashSet<>();
        for (Cidr x : a) {
            for (Cidr y : b) {
                if (x.contains(y)) {
                    out.add(y.toString());
                } else if (y.contains(x)) {
                    out.add(x.toString());
                }
            }
        }
        return new java.util.ArrayList<>(out);
    }

    /** Does any network in the list contain this address? An empty list matches nothing. */
    static boolean anyMatch(List<Cidr> list, String ip) {
        if (list == null || list.isEmpty() || ip == null) {
            return false;
        }
        String t = ip.trim();
        int pct = t.indexOf('%');   // fe80::1%eth0 as Jetty may report it
        if (pct > 0) {
            t = t.substring(0, pct);
        }
        InetAddress a = literal(t);
        if (a == null) {
            return false;
        }
        for (Cidr c : list) {
            if (c.matches(a)) {
                return true;
            }
        }
        return false;
    }

    @Override
    public String toString() {
        try {
            InetAddress a = InetAddress.getByAddress(net);
            String h = a.getHostAddress();
            return h + "/" + bits;
        } catch (Exception e) {
            return "?";
        }
    }

    boolean isV4() {
        return net.length == 4;
    }

    static boolean isV4(InetAddress a) {
        return a instanceof Inet4Address;
    }
}
