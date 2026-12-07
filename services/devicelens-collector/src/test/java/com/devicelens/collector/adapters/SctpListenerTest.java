package com.devicelens.collector.adapters;

import static org.assertj.core.api.Assertions.assertThat;

import com.devicelens.core.PeerGuard;
import com.devicelens.signalling.diameter.Diameter;
import com.devicelens.signalling.diameter.DiameterMessages;
import com.devicelens.signalling.m3ua.M3ua;
import com.devicelens.signalling.m3ua.SccpReassembler;
import com.devicelens.signalling.map.MapOps;
import com.devicelens.signalling.map.Tcap;
import com.sun.nio.sctp.MessageInfo;
import com.sun.nio.sctp.SctpChannel;
import com.sun.nio.sctp.SctpServerChannel;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Real kernel SCTP: runs where the OS has it (Linux with lksctp, e.g. the collector image or a CI runner) and
 * is skipped elsewhere (macOS). Verified 2026-11-17 in eclipse-temurin:21-jre-alpine with lksctp-tools under
 * OrbStack's Linux kernel: ASPUP ack and segmented DATA on PPID 3, CER/CEA on PPID 46.
 */
class SctpListenerTest {

    static boolean kernelSctp() {
        try (SctpServerChannel ch = SctpServerChannel.open()) {
            return true;
        } catch (Throwable e) {
            return false;
        }
    }

    static byte[] receive(SctpChannel c, int[] ppid) throws Exception {
        ByteBuffer b = ByteBuffer.allocate(4096);
        MessageInfo mi = c.receive(b, null, null);
        ppid[0] = mi.payloadProtocolID();
        b.flip();
        byte[] out = new byte[b.remaining()];
        b.get(out);
        return out;
    }

    @Test
    void m3uaAndDiameterOverKernelSctp() throws Exception {
        Assumptions.assumeTrue(kernelSctp(), "no kernel SCTP on this OS");
        PeerGuard guard = new PeerGuard(List.of(), 8);
        SccpReassembler r = new SccpReassembler(10, 20_000);
        AtomicReference<byte[]> whole = new AtomicReference<>();
        CountDownLatch got = new CountDownLatch(1);
        try (SctpListener m3 = SctpListener.open(12905, "m3ua", 3, 1 << 16);
             SctpListener dia = SctpListener.open(13868, "diameter", 46, 1 << 20)) {
            m3.run(guard, (msg, reply, link) -> {
                M3ua.Msg m = M3ua.decode(msg, 0, msg.length);
                byte[] ack = M3ua.ackFor(m);
                if (ack != null) {
                    reply.send(ack);
                    return;
                }
                M3ua.Data d = r.offer(M3ua.data(m), System.currentTimeMillis());
                if (d != null) {
                    whole.set(d.tcap());
                    got.countDown();
                }
            });
            dia.run(guard, (msg, reply, link) -> reply.send(DiameterMessages.answerWith(Diameter.decode(msg), "dmc.lab", "lab")));
            int[] ppid = new int[1];

            try (SctpChannel c = SctpChannel.open(new InetSocketAddress("127.0.0.1", 12905), 0, 0)) {
                c.send(ByteBuffer.wrap(M3ua.encode(M3ua.CLASS_ASPSM, M3ua.ASPUP, new byte[0])), MessageInfo.createOutgoing(null, 0).payloadProtocolID(3));
                byte[] ack = receive(c, ppid);
                assertThat(M3ua.decode(ack, 0, ack.length).msgType()).isEqualTo(M3ua.ASPUP_ACK);
                assertThat(ppid[0]).isEqualTo(3);
                byte[] tcap = Tcap.begin(0x77, Tcap.invoke(1, MapOps.CHECK_IMEI, MapOps.checkImeiArg("351234567890120", "001010000000008")));
                for (byte[] seg : M3ua.segmentedDataMessages(2, 1, "999900000010", 8, "999900000020", 9, tcap, 12, 42)) {
                    c.send(ByteBuffer.wrap(seg), MessageInfo.createOutgoing(null, 1).payloadProtocolID(3));
                }
                assertThat(got.await(5, TimeUnit.SECONDS)).isTrue();
                assertThat(whole.get()).isEqualTo(tcap);
            }
            try (SctpChannel c = SctpChannel.open(new InetSocketAddress("127.0.0.1", 13868), 0, 0)) {
                c.send(ByteBuffer.wrap(DiameterMessages.cer(7, "dra.lab", "lab", "10.0.0.1", 16777251L)), MessageInfo.createOutgoing(null, 0).payloadProtocolID(46));
                Diameter.Message cea = Diameter.decode(receive(c, ppid));
                assertThat(cea.isRequest()).isFalse();
                assertThat(cea.commandCode()).isEqualTo(Diameter.CMD_CER);
                assertThat(ppid[0]).isEqualTo(46);
            }
        }
    }
}
