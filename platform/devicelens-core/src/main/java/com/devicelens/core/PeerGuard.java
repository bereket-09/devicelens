package com.devicelens.core;

import java.net.InetAddress;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Who may connect to a signalling listener: an allow-list of addresses or IPv4 prefixes ("10.20.0.0/16")
 * and a cap on concurrent associations. An empty list allows everyone (lab), and the service logs it.
 */
public final class PeerGuard {

    private final List<String> allowed;
    private final int maxConnections;
    private final AtomicInteger open = new AtomicInteger();

    public PeerGuard(List<String> allowed, int maxConnections) {
        this.allowed = allowed == null ? List.of() : allowed.stream().map(String::trim).filter(x -> !x.isEmpty()).toList();
        this.maxConnections = maxConnections <= 0 ? 64 : maxConnections;
    }

    public boolean openToAll() {
        return allowed.isEmpty();
    }

    /** True if the peer may connect; the caller must call {@link #release()} when the connection ends. */
    public boolean admit(InetAddress peer) {
        if (!allowed.isEmpty() && allowed.stream().noneMatch(a -> matches(a, peer))) {
            return false;
        }
        if (open.incrementAndGet() > maxConnections) {
            open.decrementAndGet();
            return false;
        }
        return true;
    }

    public void release() {
        open.decrementAndGet();
    }

    static boolean matches(String rule, InetAddress peer) {
        try {
            if (!rule.contains("/")) {
                return InetAddress.getByName(rule).equals(peer);
            }
            String[] p = rule.split("/");
            byte[] net = InetAddress.getByName(p[0]).getAddress(), addr = peer.getAddress();
            int bits = Integer.parseInt(p[1]);
            if (net.length != addr.length) {
                return false;
            }
            for (int i = 0; i < bits; i++) {
                int mask = 0x80 >> (i % 8);
                if ((net[i / 8] & mask) != (addr[i / 8] & mask)) {
                    return false;
                }
            }
            return true;
        } catch (Exception e) {
            return false;
        }
    }
}
