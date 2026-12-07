package com.devicelens.eir;

import com.devicelens.proto.v1.ObservationSource;
import com.devicelens.proto.v1.Rat;
import com.devicelens.signalling.m3ua.M3ua;
import com.devicelens.signalling.map.MapOps;
import com.devicelens.signalling.map.Tcap;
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
 * Inline MAP EIR: an M3UA ASP that answers CheckIMEI (opcode 43) in a TCAP End with the equipment
 * status. Lab-grade TCAP (no dialogue portion in the answer); production MAP inline runs on a
 * full jSS7 stack with full dialogue handling (BACKLOG B7).
 */
@Component
public class MapEirServer implements SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(MapEirServer.class);

    private final Decider decider;
    private final EirStats stats;
    private final EirProperties.Map cfg;
    private final TcpServer server = new TcpServer();

    public MapEirServer(Decider decider, EirStats stats, EirProperties props) {
        this.decider = decider;
        this.stats = stats;
        this.cfg = props.map();
    }

    @org.springframework.beans.factory.annotation.Value("${devicelens.eir.allowed-peers:}")
    private java.util.List<String> allowedPeers;

    @Override
    public void start() {
        server.guard(new com.devicelens.core.PeerGuard(allowedPeers, 64));
        if (cfg.enabled()) {
            server.start("MAP EIR", cfg.port(), this::serve);
        }
    }

    void serve(Socket s) {
        String link = "m3ua:" + s.getRemoteSocketAddress();
        try (s; DataInputStream in = new DataInputStream(new BufferedInputStream(s.getInputStream(), 65536)); OutputStream out = s.getOutputStream()) {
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
                byte[] answer;
                try {
                    answer = handle(M3ua.decode(msg, 0, len), link);
                } catch (RuntimeException e) {
                    // one bad message must never cost the association (other subscribers' checks ride on it)
                    stats.error();
                    continue;
                }
                if (answer != null) {
                    out.write(answer);
                    out.flush();
                }
            }
        } catch (IOException e) {
            log.debug("M3UA peer {} closed: {}", link, e.getMessage());
        }
    }

    byte[] handle(M3ua.Msg m, String link) {
        byte[] ack = M3ua.ackFor(m);
        if (ack != null) {
            return ack;
        }
        M3ua.Data d;
        Tcap.Message t;
        try {
            d = M3ua.data(m);
            if (d == null) {
                return null;
            }
            t = Tcap.decode(d.tcap());
        } catch (RuntimeException e) {
            stats.error();
            return null;
        }
        if (t.type() != Tcap.Type.BEGIN || t.otid() == null) {
            return null;
        }
        for (Tcap.Component c : t.components()) {
            if (c.kind() != Tcap.ComponentKind.INVOKE || c.opCode() != MapOps.CHECK_IMEI) {
                continue;
            }
            long t0 = System.nanoTime();
            MapOps.Facts f = MapOps.invokeArg(MapOps.CHECK_IMEI, c.parameter());
            Decider.Decision dec = decider.decide(f.imei(), f.imsi());
            byte[] tcap = Tcap.end(t.otid(), Tcap.returnResultLast(c.invokeId(), MapOps.CHECK_IMEI, MapOps.checkImeiRes(dec.status())));
            String ourGt = cfg.localGt() == null || cfg.localGt().isBlank() ? d.calledGt() : cfg.localGt();
            byte[] answer = M3ua.dataMessage(d.dpc(), d.opc(), ourGt, d.calledSsn(), d.callingGt(), d.callingSsn(), tcap);
            stats.answered(dec, System.nanoTime() - t0, "MAP");
            stats.observe(ObservationSource.MAP_CHECK_IMEI, f.imsi(), f.imei(), false, d.callingGt(), d.callingGt(), Rat.RAT_UNSPECIFIED, link);
            return answer;
        }
        return null;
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
