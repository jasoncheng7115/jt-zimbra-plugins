package io.github.jasoncheng7115.zbrwho;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/** IP addresses as text; never asks DNS. */
final class Address {
    private static final Pattern V4 = Pattern.compile("(?:(?:25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)(?:\\.(?!$)|$)){4}");
    private static final Pattern V6 = Pattern.compile("[0-9a-f:]{2,39}|[0-9a-f:]{2,30}(?:\\.?\\d{1,3}){4}", Pattern.CASE_INSENSITIVE);

    private Address() { }

    /** the usual way of writing it, or "" when it is no address */
    static String clean(String s) {
        if (s == null) { return ""; }
        s = s.trim();
        if (s.startsWith("[") && s.endsWith("]")) { s = s.substring(1, s.length() - 1); }
        if (V4.matcher(s).matches()) { return s; }
        InetAddress a = parse(s);
        if (a == null) { return ""; }
        if (a instanceof Inet4Address) { return a.getHostAddress(); }   // ::ffff:192.0.2.1
        byte[] b = a.getAddress();
        int[] g = new int[8];
        for (int i = 0; i < 8; i++) { g[i] = (b[2 * i] & 255) << 8 | b[2 * i + 1] & 255; }
        int at = -1, len = 1;   // RFC 5952: the first longest run of zeros
        for (int i = 0; i < 8; i++) {
            int n = 0;
            while (i + n < 8 && g[i + n] == 0) { n++; }
            if (n > len) { at = i; len = n; }
            i += n;
        }
        StringBuilder o = new StringBuilder();
        for (int i = 0; i < 8; i++) {
            if (i == at) { o.append("::"); i += len - 1; continue; }
            if (o.length() > 0 && o.charAt(o.length() - 1) != ':') { o.append(':'); }
            o.append(Integer.toHexString(g[i]));
        }
        return o.toString();
    }

    /**
     * Every proxy writes the address it was asked from behind the ones it was given: "client, first proxy, second proxy".
     * Only the last one is seen by Zimbra's own proxy, the others are told. So from the right: a proxy inside the own
     * network (or one Zimbra trusts) is believed, the first address from outside is the client, what stands before it is not read.
     */
    static String client(String list, Predicate<String> trusted) {
        if (list == null) { return ""; }
        String best = "";
        int end = list.length();
        for (int hops = 0; hops < 16 && end >= 0; hops++) {
            int comma = list.lastIndexOf(',', end - 1);
            String a = end == 0 ? "" : clean(list.substring(comma + 1, end));
            if (a.isEmpty()) { break; }
            best = a;
            if (!internal(a) && !trusted.test(a)) { break; }
            end = comma;
        }
        return best;
    }

    private static InetAddress parse(String s) {
        if (s.indexOf(':') < 0 || !V6.matcher(s).matches()) { return null; }   // with a colon Java never takes it for a name
        try {
            return InetAddress.getByName(s);
        } catch (UnknownHostException e) {
            return null;
        }
    }

    /** private, loopback, link-local, carrier-grade NAT: no place on a map */
    static boolean internal(String ip) {
        if (V4.matcher(ip).matches()) {
            String[] p = ip.split("\\.");
            int a = Integer.parseInt(p[0]), b = Integer.parseInt(p[1]);
            return a == 10 || a == 127 || a == 0 || a == 169 && b == 254 || a == 172 && b >= 16 && b < 32 || a == 192 && b == 168 || a == 100 && b >= 64 && b < 128;
        }
        InetAddress a = parse(ip);
        return a != null && (a.isLoopbackAddress() || a.isLinkLocalAddress() || a.isAnyLocalAddress() || (a.getAddress()[0] & 0xfe) == 0xfc);
    }
}
