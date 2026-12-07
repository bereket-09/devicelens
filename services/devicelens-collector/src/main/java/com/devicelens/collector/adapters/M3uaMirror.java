package com.devicelens.collector.adapters;

import com.devicelens.collector.core.CollectorProperties;
import com.devicelens.collector.core.Mapping;
import com.devicelens.collector.core.Publisher;
import com.devicelens.proto.v1.CollectionMode;
import com.devicelens.proto.v1.Observation;
import com.devicelens.signalling.m3ua.M3ua;
import com.devicelens.signalling.map.DialogCorrelator;
import com.devicelens.signalling.map.MapOps;
import com.devicelens.signalling.map.Tcap;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * M3UA mirror sink: the STP sends copies of MAP traffic to DeviceLens as to an ASP. ASP management is
 * acknowledged so the association stays active; DATA messages are unwrapped (M3UA → SCCP → TCAP) and
 * joined by dialog (UpdateLocation ↔ InsertSubscriberData, SRI-SM ↔ result) before publishing.
 *
 * <p>Transport is {@code devicelens.collector.m3ua.transport}: {@code tcp} (lab, same framing as the lab
 * STP) or {@code sctp} (production, kernel SCTP on Linux, PPID 3). Both feed the same frame handler.
 */
@Component
public class M3uaMirror implements SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(M3uaMirror.class);

    private final Publisher pub;
    private final CollectorProperties.M3ua cfg;
    private final DialogCorrelator correlator = new DialogCorrelator(500_000, 30_000);
    /** Long MAP messages (ISD with many services, SRI with CAMEL data) arrive as XUDT segments. */
    private final com.devicelens.signalling.m3ua.SccpReassembler reassembler = new com.devicelens.signalling.m3ua.SccpReassembler(50_000, 20_000);
    private final ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor();
    private volatile ServerSocket server;
    @org.springframework.beans.factory.annotation.Value("${devicelens.collector.allowed-peers:}")
    private java.util.List<String> allowedPeers;
    @org.springframework.beans.factory.annotation.Value("${devicelens.collector.max-connections:64}")
    private int maxConnections;
    private com.devicelens.core.PeerGuard guard;
    @org.springframework.beans.factory.annotation.Value("${devicelens.collector.m3ua.transport:tcp}")
    private String transport = "tcp";
    private volatile SctpListener sctp;

    public M3uaMirror(Publisher pub, CollectorProperties props, MeterRegistry registry) {
        this.pub = pub;
        this.cfg = props.m3ua();
        registry.gauge("devicelens_collector_tcap_open_dialogs", correlator, DialogCorrelator::size);
        registry.gauge("devicelens_collector_sccp_reassembly_pending", reassembler, r -> r.pending());
        registry.gauge("devicelens_collector_sccp_reassembly_dropped", reassembler, r -> r.expired());
    }

    @Override
    public void start() {
        if (!cfg.enabled()) {
            return;
        }
        guard = new com.devicelens.core.PeerGuard(allowedPeers, maxConnections);
        if (guard.openToAll()) {
            log.warn("{} listener accepts any peer: set devicelens.collector.allowed-peers in production", "m3ua");
        }
        if ("sctp".equalsIgnoreCase(transport)) {
            sctp = SctpListener.open(cfg.port(), "m3ua", 3, 1 << 16);
            sctp.run(guard, (msg, reply, link) -> {
                int p = 0;
                while (p + 8 <= msg.length) {   // normally one M3UA message per SCTP message; tolerate several
                    int len = M3ua.frameLength(msg, p, msg.length - p);
                    if (len < 8 || p + len > msg.length) {
                        pub.error("map", link);
                        return;
                    }
                    onFrame(java.util.Arrays.copyOfRange(msg, p, p + len), reply::send, link);
                    p += len;
                }
            });
            log.info("M3UA mirror listening on SCTP {}", cfg.port());
            return;
        }
        try {
            server = new ServerSocket(cfg.port());
        } catch (IOException e) {
            throw new IllegalStateException("cannot listen on M3UA port " + cfg.port(), e);
        }
        pool.submit(() -> {
            while (!server.isClosed()) {
                try {
                    Socket s = server.accept();
                    if (!guard.admit(s.getInetAddress())) {
                        log.warn("refused {} peer {}", "m3ua", s.getInetAddress().getHostAddress());
                        s.close();
                        continue;
                    }
                    s.setSoTimeout(120_000);   // copies flow continuously; a silent peer is gone
                    pool.submit(() -> {
                        try {
                            serve(s);
                        } finally {
                            guard.release();
                        }
                    });
                } catch (IOException e) {
                    if (!server.isClosed()) {
                        log.warn("accept failed", e);
                    }
                }
            }
        });
        log.info("M3UA mirror listening on {}", cfg.port());
    }

    void serve(Socket s) {
        String link = "m3ua:" + s.getInetAddress().getHostAddress();
        try (s; DataInputStream in = new DataInputStream(new java.io.BufferedInputStream(s.getInputStream(), 65536));
             OutputStream out = s.getOutputStream()) {
            byte[] hdr = new byte[8];
            while (true) {
                in.readFully(hdr);
                int len = M3ua.frameLength(hdr, 0, 8);
                if (len < 8 || len > 1 << 16) {
                    throw new IOException("bad M3UA length " + len);
                }
                byte[] msg = new byte[len];
                System.arraycopy(hdr, 0, msg, 0, 8);
                in.readFully(msg, 8, len - 8);
                onFrame(msg, b -> {
                    out.write(b);
                    out.flush();
                }, link);
            }
        } catch (IOException e) {
            log.debug("M3UA peer {} closed: {}", link, e.getMessage());
        }
    }

    public interface Reply {
        void send(byte[] b) throws IOException;
    }

    /** One complete M3UA message: acknowledge ASP management, reassemble and decode DATA. */
    void onFrame(byte[] msg, Reply reply, String link) throws IOException {
        M3ua.Msg m = M3ua.decode(msg, 0, msg.length);
        byte[] ack = M3ua.ackFor(m);
        if (ack != null) {
            reply.send(ack);
            return;
        }
        M3ua.Data d;
        try {
            d = M3ua.data(m);
            if (d != null) {
                d = reassembler.offer(d, System.currentTimeMillis());
            }
        } catch (RuntimeException e) {
            pub.error("map", link);
            return;
        }
        if (d == null || d.tcap().length == 0) {
            return;
        }
        handle(d, link);
    }

    void handle(M3ua.Data d, String link) {
        try {
            for (MapOps.Facts f : correlator.onMessage(node(d.callingGt(), d.opc(), d.callingSsn()), node(d.calledGt(), d.dpc(), d.calledSsn()),
                    Tcap.decode(d.tcap()), System.currentTimeMillis())) {
                Observation.Builder o = Mapping.fromMap(f, d.callingGt());
                String node = f.node() != null ? f.node() : d.callingGt();
                o.setAttribution(pub.attribution("map", CollectionMode.MIRROR, link, d.callingGt(), node, o.getSourceKind().name()));
                pub.publish(o);
            }
        } catch (RuntimeException e) {
            pub.error("map", link);
        }
    }

    @Override
    public void stop() {
        if (sctp != null) {
            sctp.close();
        }
        try {
            if (server != null) {
                server.close();
            }
        } catch (IOException ignored) {
            // closing
        }
        pool.shutdownNow();
    }

    @Override
    public boolean isRunning() {
        return server != null && !server.isClosed() || sctp != null && sctp.isOpen();
    }

    /** The node a transaction id belongs to: its GT, or point code + SSN when routed on PC/SSN without a GT. */
    static String node(String gt, int pc, int ssn) {
        return gt != null && !gt.isEmpty() ? gt : "pc:" + pc + "/" + ssn;
    }
}
