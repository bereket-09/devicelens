package com.devicelens.collector.adapters;

import com.devicelens.collector.core.CollectorProperties;
import com.devicelens.collector.core.Mapping;
import com.devicelens.collector.core.Publisher;
import com.devicelens.proto.v1.CollectionMode;
import com.devicelens.proto.v1.Observation;
import com.devicelens.signalling.diameter.Diameter;
import com.devicelens.signalling.diameter.DiameterExtractor;
import com.devicelens.signalling.diameter.DiameterMessages;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.ExecutorService;

/**
 * Diameter mirror listener: a passive peer that a DRA copy hook (or a probe) connects to and streams
 * copies of S6a, S13, Gx and Gy messages into. It answers only base-protocol requests (CER, DWR, DPR)
 * so the peer stays up; copied application messages are decoded, never answered.
 *
 * <p>ULA carries the MSISDN without the IMSI, so the IMSI from the ULR with the same Session-Id is
 * kept for 60 s. TCP in the lab; production uses TCP or SCTP per the DRA's configuration.
 */
@Component
public class DiameterMirror implements SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(DiameterMirror.class);

    private final Publisher pub;
    private final CollectorProperties.Diameter cfg;
    private final String homePlmn;
    private final Cache<String, String> ulrImsiBySession = Caffeine.newBuilder().maximumSize(500_000).expireAfterWrite(Duration.ofSeconds(60)).build();
    private final ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor();
    private volatile ServerSocket server;
    @org.springframework.beans.factory.annotation.Value("${devicelens.collector.allowed-peers:}")
    private java.util.List<String> allowedPeers;
    @org.springframework.beans.factory.annotation.Value("${devicelens.collector.max-connections:64}")
    private int maxConnections;
    private com.devicelens.core.PeerGuard guard;
    @Value("${devicelens.collector.diameter.transport:tcp}")
    private String transport = "tcp";
    private volatile SctpListener sctp;
    /** Answers whose request this collector never saw: the DRA must mirror both directions of a link here. */
    private final java.util.concurrent.atomic.AtomicLong unjoined = new java.util.concurrent.atomic.AtomicLong();

    public DiameterMirror(Publisher pub, CollectorProperties props, @Value("${devicelens.home-plmn:00101}") String homePlmn,
                          io.micrometer.core.instrument.MeterRegistry registry) {
        registry.gauge("devicelens_collector_diameter_unjoined_answers", unjoined, java.util.concurrent.atomic.AtomicLong::get);
        this.pub = pub;
        this.cfg = props.diameter();
        this.homePlmn = homePlmn;
    }

    @Override
    public void start() {
        if (!cfg.enabled()) {
            return;
        }
        guard = new com.devicelens.core.PeerGuard(allowedPeers, maxConnections);
        if (guard.openToAll()) {
            log.warn("{} listener accepts any peer: set devicelens.collector.allowed-peers in production", "diameter");
        }
        if ("sctp".equalsIgnoreCase(transport)) {
            sctp = SctpListener.open(cfg.port(), "diameter", 46, 1 << 20);
            sctp.run(guard, (msg, reply, link) -> handle(msg, reply::send, link));
            log.info("Diameter mirror listening on SCTP {}", cfg.port());
            return;
        }
        try {
            server = new ServerSocket(cfg.port());
        } catch (IOException e) {
            throw new IllegalStateException("cannot listen on Diameter port " + cfg.port(), e);
        }
        pool.submit(() -> {
            while (!server.isClosed()) {
                try {
                    Socket s = server.accept();
                    if (!guard.admit(s.getInetAddress())) {
                        log.warn("refused {} peer {}", "diameter", s.getInetAddress().getHostAddress());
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
        log.info("Diameter mirror listening on {}", cfg.port());
    }

    void serve(Socket s) {
        String link = "diameter:" + s.getInetAddress().getHostAddress();
        try (s; DataInputStream in = new DataInputStream(new java.io.BufferedInputStream(s.getInputStream(), 65536));
             OutputStream out = s.getOutputStream()) {
            byte[] hdr = new byte[4];
            while (true) {
                in.readFully(hdr);
                int len = Diameter.frameLength(hdr, 0, 4);
                if (len < 20 || len > 1 << 20) {
                    throw new IOException("bad Diameter length " + len);
                }
                byte[] msg = new byte[len];
                System.arraycopy(hdr, 0, msg, 0, 4);
                in.readFully(msg, 4, len - 4);
                handle(msg, b -> {
                    out.write(b);
                    out.flush();
                }, link);
            }
        } catch (IOException e) {
            log.debug("Diameter peer {} closed: {}", link, e.getMessage());
        }
    }

    public interface Reply {
        void send(byte[] b) throws IOException;
    }

    /** Answers seen without their request (ULA whose ULR went to another collector or expired). */
    public long unjoinedAnswers() {
        return unjoined.get();
    }

    void handle(byte[] raw, Reply out, String link) throws IOException {
        Diameter.Message m;
        try {
            m = Diameter.decode(raw);
        } catch (RuntimeException e) {
            pub.error("diameter", link);
            return;
        }
        if (m.applicationId() == Diameter.APP_BASE && m.isRequest()) {
            if (m.commandCode() == Diameter.CMD_CER) {
                out.send(DiameterMessages.answerWith(m, cfg.originHost(), cfg.originRealm(),
                        Diameter.u32(Diameter.VENDOR_ID, 0, Diameter.VENDOR_3GPP), Diameter.utf8(Diameter.PRODUCT_NAME, 0, "DeviceLens"),
                        Diameter.ipv4(Diameter.HOST_IP, "127.0.0.1")));
            } else if (m.commandCode() == Diameter.CMD_DWR || m.commandCode() == Diameter.CMD_DPR) {
                out.send(DiameterMessages.answerWith(m, cfg.originHost(), cfg.originRealm()));
            }
            return;
        }
        DiameterExtractor.Extract e;
        try {
            e = DiameterExtractor.extract(m);
        } catch (RuntimeException ex) {
            pub.error("diameter", link);
            return;
        }
        if (e == null) {
            return;
        }
        if (e.kind() == DiameterExtractor.Kind.S6A_ULR && e.sessionId() != null && e.imsi() != null) {
            ulrImsiBySession.put(e.sessionId(), e.imsi());
        }
        Observation.Builder o = Mapping.fromDiameter(e, null, homePlmn);
        if (o.getImsi().isEmpty() && e.sessionId() != null) {
            String imsi = ulrImsiBySession.getIfPresent(e.sessionId());
            if (imsi != null) {
                o.setImsi(imsi);
            } else {
                unjoined.incrementAndGet();
            }
        }
        o.setAttribution(pub.attribution("diameter", CollectionMode.MIRROR, link, e.originHost(), e.originHost(), e.kind().name()));
        pub.publish(o);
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
}
