package com.devicelens.eir;

import com.devicelens.proto.v1.ObservationSource;
import com.devicelens.proto.v1.Rat;
import com.devicelens.signalling.diameter.Diameter;
import com.devicelens.signalling.diameter.DiameterExtractor;
import com.devicelens.signalling.diameter.DiameterMessages;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.Socket;

/**
 * Inline S13 EIR (TS 29.272): answers ME-Identity-Check (ECR) with Equipment-Status from the local
 * policy, plus the base protocol (CER/DWR/DPR). Answers are written synchronously per connection,
 * so each answer leaves before the next request on that peer is read (MME peers pipeline anyway).
 */
@Component
public class S13Server implements SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(S13Server.class);

    private final Decider decider;
    private final EirStats stats;
    private final EirProperties.Diameter cfg;
    private final TcpServer server = new TcpServer();

    public S13Server(Decider decider, EirStats stats, EirProperties props) {
        this.decider = decider;
        this.stats = stats;
        this.cfg = props.diameter();
    }

    @org.springframework.beans.factory.annotation.Value("${devicelens.eir.allowed-peers:}")
    private java.util.List<String> allowedPeers;

    @Override
    public void start() {
        server.guard(new com.devicelens.core.PeerGuard(allowedPeers, 64));
        if (cfg.enabled()) {
            server.start("S13", cfg.port(), this::serve);
        }
    }

    void serve(Socket s) {
        String link = "s13:" + s.getRemoteSocketAddress();
        try (s; DataInputStream in = new DataInputStream(new BufferedInputStream(s.getInputStream(), 65536)); OutputStream out = s.getOutputStream()) {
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
                byte[] answer;
                try {
                    answer = handle(msg, link);
                } catch (RuntimeException e) {
                    stats.error();
                    continue;
                }
                if (answer != null) {
                    out.write(answer);
                    out.flush();
                }
            }
        } catch (IOException e) {
            log.debug("S13 peer {} closed: {}", link, e.getMessage());
        }
    }

    byte[] handle(byte[] raw, String link) {
        Diameter.Message m;
        try {
            m = Diameter.decode(raw);
        } catch (RuntimeException e) {
            stats.error();
            return null;
        }
        if (!m.isRequest()) {
            return null;
        }
        if (m.commandCode() == Diameter.CMD_CER) {
            return DiameterMessages.answerWith(m, cfg.originHost(), cfg.originRealm(),
                    Diameter.u32(Diameter.VENDOR_ID, 0, Diameter.VENDOR_3GPP), Diameter.utf8(Diameter.PRODUCT_NAME, 0, "DeviceLens EIR"),
                    Diameter.ipv4(Diameter.HOST_IP, "127.0.0.1"),
                    Diameter.grouped(260, 0, Diameter.u32(266, 0, Diameter.VENDOR_3GPP), Diameter.u32(258, 0, Diameter.APP_S13)));
        }
        if (m.commandCode() == Diameter.CMD_DWR || m.commandCode() == Diameter.CMD_DPR) {
            return DiameterMessages.answerWith(m, cfg.originHost(), cfg.originRealm());
        }
        if (m.commandCode() != Diameter.CMD_ECR) {
            stats.error();
            return null;
        }
        long t0 = System.nanoTime();
        DiameterExtractor.Extract e;
        try {
            e = DiameterExtractor.extract(m);
        } catch (RuntimeException ex) {
            e = null;
        }
        String imei = e == null ? null : e.imei();
        Decider.Decision d = decider.decide(imei, e == null ? null : e.imsi());
        byte[] answer = DiameterMessages.eca(m, cfg.originHost(), cfg.originRealm(), d.status());
        stats.answered(d, System.nanoTime() - t0, "S13");
        if (e != null) {
            stats.observe(ObservationSource.S13_ECR, e.imsi(), imei, e.checkDigit(), e.originHost(), e.originHost(), Rat.EUTRAN, link);
        }
        return answer;
    }

    @Override
    public void stop() {
        server.stop();
    }

    @Override
    public boolean isRunning() {
        return server.running();
    }
}
