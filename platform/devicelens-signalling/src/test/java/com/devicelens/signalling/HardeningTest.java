package com.devicelens.signalling;

import com.devicelens.signalling.ber.Tlv;
import com.devicelens.signalling.m3ua.M3ua;
import com.devicelens.signalling.map.DialogCorrelator;
import com.devicelens.signalling.map.MapOps;
import com.devicelens.signalling.map.Tcap;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

/** Regression tests for malformed and adversarial input found in review. */
class HardeningTest {

    @Test
    void zeroLengthM3uaParameterIsRejectedNotLooped() {
        byte[] body = ByteBuffer.allocate(8).putShort((short) 0x0006).putShort((short) 0).putInt(0).array();   // routing context, length 0
        byte[] msg = M3ua.encode(M3ua.CLASS_TRANSFER, M3ua.TYPE_DATA, body);
        assertTimeoutPreemptively(Duration.ofSeconds(2), () ->
                assertThatThrownBy(() -> M3ua.data(M3ua.decode(msg, 0, msg.length))).isInstanceOf(IllegalArgumentException.class));
    }

    @Test
    void sameTransactionIdFromTwoVlrsDoesNotCrossBind() {
        DialogCorrelator c = new DialogCorrelator(100, 10_000);
        byte[] ulA = Tcap.begin(100, Tcap.invoke(1, MapOps.UPDATE_LOCATION, MapOps.updateLocationArg("001010000000001", "999900000101", "999900000101", null)));
        byte[] ulB = Tcap.begin(100, Tcap.invoke(1, MapOps.UPDATE_LOCATION, MapOps.updateLocationArg("001010000000002", "999900000202", "999900000202", null)));
        c.onMessage("999900000101", "999900000001", Tcap.decode(ulA), 0);
        c.onMessage("999900000202", "999900000001", Tcap.decode(ulB), 1);
        // HLR answers VLR-A's dialog (dtid 100, addressed to VLR-A) with A's number
        byte[] isd = Tcap.cont(900, 100, Tcap.invoke(2, MapOps.INSERT_SUBSCRIBER_DATA, MapOps.insertSubscriberDataArg(null, "999911000001")));
        List<MapOps.Facts> f = c.onMessage("999900000001", "999900000101", Tcap.decode(isd), 2);
        assertThat(f).hasSize(1);
        assertThat(f.get(0).imsi()).isEqualTo("001010000000001");
        assertThat(f.get(0).msisdn()).isEqualTo("999911000001");
    }

    @Test
    void dialogWithoutAnOriginatingNodeIsNeverJoined() {
        DialogCorrelator c = new DialogCorrelator(100, 10_000);
        byte[] ul = Tcap.begin(200, Tcap.invoke(1, MapOps.UPDATE_LOCATION, MapOps.updateLocationArg("001010000000003", "999900000303", "999900000303", null)));
        c.onMessage(null, null, Tcap.decode(ul), 0);
        byte[] isd = Tcap.cont(901, 200, Tcap.invoke(2, MapOps.INSERT_SUBSCRIBER_DATA, MapOps.insertSubscriberDataArg(null, "999911000003")));
        List<MapOps.Facts> f = c.onMessage(null, null, Tcap.decode(isd), 1);
        assertThat(f).allSatisfy(x -> assertThat(x.imsi()).isNull());   // the number is not attached to a guessed IMSI
    }

    @Test
    void deeplyNestedBerIsRejected() {
        int n = 5000;
        byte[] b = new byte[n * 2 + n * 2];
        for (int i = 0; i < n; i++) {
            b[2 * i] = 0x30;
            b[2 * i + 1] = (byte) 0x80;
        }
        assertThatThrownBy(() -> Tlv.parse(b)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void oddGlobalTitleWithZeroFillerAndSsnRoutedReply() {
        byte[] tcap = Tcap.begin(7, Tcap.invoke(1, MapOps.CHECK_IMEI, MapOps.checkImeiArg("351234567890120", "001010000000001")));
        byte[] msg = M3ua.dataMessage(2, 1, "99990000011", 8, "99990000022", 9, tcap);   // 11-digit (odd) GTs
        // emulate real SCCP: odd filler nibble 0 instead of F
        for (int i = 0; i < msg.length; i++) {
            if ((msg[i] & 0xF0) == 0xF0 && i > 30) {
                msg[i] = (byte) (msg[i] & 0x0F);
            }
        }
        M3ua.Data d = M3ua.data(M3ua.decode(msg, 0, msg.length));
        assertThat(d.callingGt()).isEqualTo("99990000011");
        assertThat(d.calledGt()).isEqualTo("99990000022");
        byte[] reply = M3ua.dataMessage(1, 2, null, 9, null, 8, Tcap.end(7));
        M3ua.Data r = M3ua.data(M3ua.decode(reply, 0, reply.length));
        assertThat(r.callingGt()).isNull();
        assertThat(r.calledSsn()).isEqualTo(8);
    }
}
