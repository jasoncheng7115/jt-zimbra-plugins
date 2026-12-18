package io.github.jasoncheng7115.zbrdir;

import java.net.InetAddress;

import com.google.common.net.InetAddresses;

/**
 * An address or address range ("192.0.2.10", "192.0.2.0/24", "2001:db8::/48"). Literals only: parsing never does a
 * DNS lookup (InetAddress.getByName would, for names such as "dead.beef" or malformed numbers).
 */
final class Cidr {

    final byte[] addr;
    final int bits;

    private Cidr(byte[] addr, int bits) {
        this.addr = addr;
        this.bits = bits;
    }

    /** The bytes of an IP literal: dotted quad for IPv4 (four parts), or IPv6 with ':'; else null. */
    static byte[] literal(String s) {
        if (s == null || s.isEmpty() || s.length() > 45) {
            return null;
        }
        if (s.indexOf(':') < 0 && !s.matches("^([0-9]{1,3}\\.){3}[0-9]{1,3}$")) {
            return null;
        }
        if (!InetAddresses.isInetAddress(s)) {
            return null;
        }
        InetAddress a = InetAddresses.forString(s);
        return a.getAddress();
    }

    static Cidr parse(String s) {
        String a = s;
        int bits = -1;
        int i = s.indexOf('/');
        if (i >= 0) {
            a = s.substring(0, i);
            try {
                bits = Integer.parseInt(s.substring(i + 1));
            } catch (NumberFormatException e) {
                return null;
            }
        }
        byte[] b = literal(a);
        if (b == null) {
            return null;
        }
        if (bits < 0) {
            bits = b.length * 8;
        }
        if (bits < (b.length == 4 ? 8 : 16) || bits > b.length * 8) {
            return null;
        }
        return new Cidr(b, bits);
    }

    boolean contains(String ip) {
        byte[] b = literal(ip == null ? "" : ip.toLowerCase(java.util.Locale.ROOT));
        if (b == null) {
            return false;
        }
        if (b.length == 16 && addr.length == 4) { // IPv4-mapped IPv6
            boolean mapped = true;
            for (int k = 0; k < 10; k++) {
                mapped &= b[k] == 0;
            }
            mapped &= b[10] == (byte) 0xff && b[11] == (byte) 0xff;
            if (!mapped) {
                return false;
            }
            b = java.util.Arrays.copyOfRange(b, 12, 16);
        }
        if (b.length != addr.length) {
            return false;
        }
        int full = bits / 8;
        for (int k = 0; k < full; k++) {
            if (b[k] != addr[k]) {
                return false;
            }
        }
        int rest = bits % 8;
        if (rest == 0) {
            return true;
        }
        int mask = (0xff << (8 - rest)) & 0xff;
        return (b[full] & mask) == (addr[full] & mask);
    }

    static boolean anyContains(java.util.List<String> list, String ip) {
        for (String s : list) {
            Cidr c = parse(s);
            if (c != null && c.contains(ip)) {
                return true;
            }
        }
        return false;
    }
}
