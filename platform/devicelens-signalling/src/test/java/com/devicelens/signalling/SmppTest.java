package com.devicelens.signalling;

import com.devicelens.signalling.smpp.Smpp;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class SmppTest {

    @Test
    void submitRoundTripAndReceipt() {
        Smpp.Sm sm = new Smpp.Sm("", 5, 0, "DeviceLens", 1, 1, "999911000001", 0, 0, 0, 1, 0, Smpp.gsm7("Hi {5G} €"), Map.of(0x0424, new byte[]{1}));
        Smpp.Pdu p = Smpp.decode(Smpp.sm(Smpp.SUBMIT_SM, 7, sm));
        assertThat(p.sequence()).isEqualTo(7);
        Smpp.Sm back = Smpp.parseSm(p.body());
        assertThat(back.destination()).isEqualTo("999911000001");
        assertThat(back.source()).isEqualTo("DeviceLens");
        assertThat(Smpp.decodeGsm7(back.shortMessage())).isEqualTo("Hi {5G} €");
        assertThat(back.tlvs()).containsKey(0x0424);
        assertThat(Smpp.messageId(Smpp.decode(Smpp.submitResp(0, 7, "abc123")).body())).isEqualTo("abc123");
        assertThat(Smpp.parseReceipt(Smpp.receipt("abc123", "DELIVRD", "000", "hello"))).containsEntry("id", "abc123").containsEntry("stat", "DELIVRD");
        String[] b = Smpp.bindFields(Smpp.decode(Smpp.bind(Smpp.BIND_TRANSCEIVER, 1, "dl", "pw", "CMT")).body());
        assertThat(b).containsExactly("dl", "pw", "CMT");
    }

    @Test
    void splitsLongMessages() {
        assertThat(Smpp.parts("a".repeat(160), 1)).hasSize(1);
        List<Smpp.Part> p = Smpp.parts("a".repeat(161), 9);
        assertThat(p).hasSize(2);
        assertThat(p.get(0).esmClass()).isEqualTo(0x40);
        assertThat(p.get(1).payload()[3]).isEqualTo((byte) 9);
        List<Smpp.Part> u = Smpp.parts("ሰላም ".repeat(20), 2);   // Amharic → UCS-2
        assertThat(u.get(0).dataCoding()).isEqualTo(8);
        assertThat(u).hasSize(2);
    }
}
