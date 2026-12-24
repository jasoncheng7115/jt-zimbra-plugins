package io.github.jasoncheng7115.zbrai;

import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.URI;
import java.util.Locale;

/**
 * Decides whether an AI server URL is internal (private / loopback addresses only) or external.
 * External servers are refused unless the administrator allowed external AI. Link-local and
 * unspecified addresses (cloud metadata endpoints, 0.0.0.0) are always refused.
 */
final class UrlGuard {

    private UrlGuard() {
    }

    enum Kind { INTERNAL, EXTERNAL }

    /** Syntax check: http(s), host, no user info, no query/fragment, path ends in /v1. */
    static URI parse(String url) throws IllegalArgumentException {
        URI u = URI.create(url.trim());
        String scheme = u.getScheme() == null ? "" : u.getScheme().toLowerCase(Locale.ROOT);
        if (!scheme.equals("http") && !scheme.equals("https")) {
            throw new IllegalArgumentException("scheme");
        }
        if (u.getHost() == null || u.getHost().isEmpty() || u.getRawUserInfo() != null) {
            throw new IllegalArgumentException("host");
        }
        if (u.getRawQuery() != null || u.getRawFragment() != null) {
            throw new IllegalArgumentException("query");
        }
        String path = u.getPath() == null ? "" : u.getPath();
        if (!path.endsWith("/v1")) {
            throw new IllegalArgumentException("path");
        }
        return u;
    }

    /** Resolves the host now: every address must be private/loopback for INTERNAL. */
    static Kind classify(URI u) throws IllegalArgumentException {
        InetAddress[] addrs;
        try {
            addrs = InetAddress.getAllByName(u.getHost());
        } catch (Exception e) {
            throw new IllegalArgumentException("dns");
        }
        return classify(addrs);
    }

    /** The same for addresses already resolved ({@link Wire} asks about the ones it connects to). */
    static Kind classify(InetAddress[] addrs) throws IllegalArgumentException {
        if (addrs.length == 0) {
            throw new IllegalArgumentException("dns");
        }
        boolean external = false;
        for (InetAddress a : addrs) {
            if (a.isLinkLocalAddress() || a.isAnyLocalAddress() || a.isMulticastAddress()) {
                throw new IllegalArgumentException("address");
            }
            if (!(a.isLoopbackAddress() || a.isSiteLocalAddress() || isUniqueLocal6(a) || isCgnat(a))) {
                external = true;
            }
        }
        return external ? Kind.EXTERNAL : Kind.INTERNAL;
    }

    private static boolean isUniqueLocal6(InetAddress a) {
        return a instanceof Inet6Address && (a.getAddress()[0] & 0xfe) == 0xfc;   // fc00::/7
    }

    private static boolean isCgnat(InetAddress a) {
        byte[] b = a.getAddress();
        return b.length == 4 && (b[0] & 0xff) == 100 && (b[1] & 0xc0) == 64;     // CGNAT 100.64/10 (RFC 6598)
    }
}
