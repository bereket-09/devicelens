package com.devicelens.collector.adapters;

import com.devicelens.core.PeerGuard;
import com.sun.nio.sctp.MessageInfo;
import com.sun.nio.sctp.SctpChannel;
import com.sun.nio.sctp.SctpServerChannel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.nio.ByteBuffer;

/**
 * Kernel SCTP (RFC 4960) listener for the mirror sinks: what an STP (M3UA, PPID 3) or a DRA (Diameter, PPID 46)
 * uses in production. Each SCTP message is handed over whole; replies go back on the stream the request came
 * in on. Needs Linux with lksctp (the container image installs {@code lksctp-tools}); on other systems
 * {@link #open} fails with a clear message and the listener stays on TCP.
 *
 * <p>Runs on platform threads: the JDK SCTP channels are not virtual-thread aware (a blocked receive pins the
 * carrier and closing a channel blocked on a virtual thread fails). Associations are few (one per STP/DRA link).
 */
final class SctpListener implements AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(SctpListener.class);

    /** Sends one message back to the peer. */
    interface Reply {
        void send(byte[] msg) throws IOException;
    }

    /** Called for each complete SCTP message. */
    interface Handler {
        void onMessage(byte[] msg, Reply reply, String link) throws IOException;
    }

    private final SctpServerChannel server;
    private final String kind;
    private final int ppid;
    private final int maxMessage;

    private SctpListener(SctpServerChannel server, String kind, int ppid, int maxMessage) {
        this.server = server;
        this.kind = kind;
        this.ppid = ppid;
        this.maxMessage = maxMessage;
    }

    static SctpListener open(int port, String kind, int ppid, int maxMessage) {
        try {
            SctpServerChannel ch = SctpServerChannel.open();
            ch.bind(new InetSocketAddress(port));
            return new SctpListener(ch, kind, ppid, maxMessage);
        } catch (UnsupportedOperationException | UnsatisfiedLinkError e) {
            throw new IllegalStateException(kind + " transport sctp needs Linux with lksctp (libsctp.so.1); use transport tcp here", e);
        } catch (IOException e) {
            throw new IllegalStateException("cannot listen on " + kind + " SCTP port " + port, e);
        }
    }

    /** Accepts associations until closed, each served on its own platform thread. */
    void run(PeerGuard guard, Handler handler) {
        Thread.ofPlatform().daemon().name("sctp-" + kind + "-accept").start(() -> {
            while (server.isOpen()) {
                SctpChannel c;
                try {
                    c = server.accept();
                } catch (IOException e) {
                    if (server.isOpen()) {
                        log.warn("{} SCTP accept failed", kind, e);
                    }
                    continue;
                }
                InetAddress peer = peer(c);
                if (peer == null || !guard.admit(peer)) {
                    log.warn("refused {} SCTP peer {}", kind, peer == null ? "?" : peer.getHostAddress());
                    closeQuietly(c);
                    continue;
                }
                Thread.ofPlatform().daemon().name("sctp-" + kind + "-" + peer.getHostAddress()).start(() -> {
                    try {
                        serve(c, kind + ":" + peer.getHostAddress(), handler);
                    } finally {
                        guard.release();
                    }
                });
            }
        });
    }

    private void serve(SctpChannel c, String link, Handler handler) {
        ByteBuffer buf = ByteBuffer.allocateDirect(Math.min(maxMessage, 1 << 16));
        ByteArrayOutputStream partial = new ByteArrayOutputStream();
        try (c) {
            while (true) {
                buf.clear();
                MessageInfo mi = c.receive(buf, null, null);
                if (mi == null || mi.bytes() < 0) {
                    break;   // association shut down
                }
                buf.flip();
                byte[] chunk = new byte[buf.remaining()];
                buf.get(chunk);
                partial.writeBytes(chunk);
                if (partial.size() > maxMessage) {
                    throw new IOException("SCTP message over " + maxMessage + " octets");
                }
                if (!mi.isComplete()) {
                    continue;   // larger than the buffer: the rest follows
                }
                byte[] msg = partial.toByteArray();
                partial.reset();
                int stream = mi.streamNumber();
                handler.onMessage(msg, out -> c.send(ByteBuffer.wrap(out), MessageInfo.createOutgoing(null, stream).payloadProtocolID(ppid)), link);
            }
        } catch (IOException e) {
            log.debug("{} SCTP peer {} closed: {}", kind, link, e.getMessage());
        }
    }

    private static InetAddress peer(SctpChannel c) {
        try {
            for (SocketAddress a : c.getRemoteAddresses()) {
                if (a instanceof InetSocketAddress i) {
                    return i.getAddress();
                }
            }
        } catch (IOException e) {
            return null;
        }
        return null;
    }

    private static void closeQuietly(SctpChannel c) {
        try {
            c.close();
        } catch (IOException ignored) {
            // refused peer
        }
    }

    boolean isOpen() {
        return server.isOpen();
    }

    @Override
    public void close() {
        try {
            server.close();
        } catch (IOException | RuntimeException ignored) {
            // closing
        }
    }
}
