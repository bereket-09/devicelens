package com.devicelens.core;

import java.net.InetAddress;
import java.net.URI;

/**
 * Outbound webhook targets set by users must not reach inside the platform (SSRF): only http(s), and
 * no loopback, private, link-local (incl. cloud metadata) or wildcard addresses, unless a lab allows it.
 */
public final class UrlGuard {

    private UrlGuard() {
    }

    /** Ranges the JDK does not classify: carrier-grade NAT 100.64/10, benchmarking 198.18/15, IPv6 ULA fc00::/7, NAT64 64:ff9b::/96. */
    static boolean internal(InetAddress a) {
        byte[] b = a.getAddress();
        if (b.length == 4) {
            int x = b[0] & 0xFF, y = b[1] & 0xFF;
            return x == 100 && y >= 64 && y <= 127 || x == 198 && (y == 18 || y == 19) || x == 0;
        }
        return (b[0] & 0xFE) == 0xFC || (b[0] == 0x00 && b[1] == 0x64 && (b[2] & 0xFF) == 0xFF && (b[3] & 0xFF) == 0x9B);
    }

    public static String check(String url, boolean allowPrivate) {
        URI u;
        try {
            u = URI.create(url);
        } catch (Exception e) {
            throw new IllegalArgumentException("not a valid URL: " + url);
        }
        if (u.getScheme() == null || !(u.getScheme().equals("https") || u.getScheme().equals("http")) || u.getHost() == null) {
            throw new IllegalArgumentException("webhook URL must be http(s)://host/...");
        }
        if (u.getUserInfo() != null) {
            throw new IllegalArgumentException("credentials in the URL are not allowed");
        }
        if (allowPrivate) {
            return url;
        }
        try {
            for (InetAddress a : InetAddress.getAllByName(u.getHost())) {
                if (a.isLoopbackAddress() || a.isSiteLocalAddress() || a.isLinkLocalAddress() || a.isAnyLocalAddress() || a.isMulticastAddress() || internal(a)) {
                    throw new IllegalArgumentException("webhook URL resolves to an internal address (" + a.getHostAddress() + ")");
                }
            }
        } catch (java.net.UnknownHostException e) {
            throw new IllegalArgumentException("webhook host does not resolve: " + u.getHost());
        }
        return url;
    }
}
