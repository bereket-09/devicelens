package com.devicelens.campaigns;

import com.devicelens.campaigns.channels.OmaCp;
import com.devicelens.campaigns.segments.SegmentQuery;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class EngageUnitTest {

    @Test
    void segmentFilterCompilesSafely() {
        String w = SegmentQuery.where(Map.of("deviceTypes", List.of("SMARTPHONE"), "brands", List.of("O'Brien"),
                "capabilities", Map.of("ourNr", true), "ratUsed", Map.of("NR", false), "releaseYearMax", 2018,
                "eventWithinDays", Map.of("type", "DEVICE_CHANGE", "subkind", "UPGRADE", "days", 7)), "lab");
        assertThat(w).contains("c.device_type IN ('SMARTPHONE')").contains("c.brand IN ('O\\'Brien')")
                .contains("c.supports_our_nr = 1").contains("NOT bitTest(s.rat_mask, 4)").contains("c.release_year BETWEEN 1990 AND 2018")
                .contains("type = 'DEVICE_CHANGE' AND subkind = 'UPGRADE'").contains("INTERVAL 30 DAY");
        assertThatThrownBy(() -> SegmentQuery.where(Map.of("capabilities", Map.of("x; DROP", true)), "lab")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> SegmentQuery.where(Map.of("eventWithinDays", Map.of("type", "X') OR 1=1 --")), "lab"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void omaCpRendersWbxmlPushAndParts() throws Exception {
        byte[] w = OmaCp.wbxml(Map.of("apn", "internet.lab", "username", "u", "password", "p", "mmsc", "http://mms.lab", "proxy", "10.0.0.1",
                "proxyPort", "8080"), "Lab Internet");
        assertThat(w[0]).isEqualTo((byte) 0x01);
        assertThat(w[1]).isEqualTo((byte) 0x0B);
        assertThat(new String(w, java.nio.charset.StandardCharsets.UTF_8)).contains("NAPDEF").contains("internet.lab").contains("w4").contains("PXPHYSICAL");
        byte[] push = OmaCp.wspPush(w, "NETWPIN", "001010000000001", null);
        assertThat(push[1]).isEqualTo((byte) 0x06);
        assertThat(new String(push, java.nio.charset.StandardCharsets.US_ASCII)).containsPattern("[0-9A-F]{40}");
        List<byte[]> parts = OmaCp.smsParts(push, 7);
        assertThat(parts.size()).isGreaterThan(1);
        assertThat(parts).allSatisfy(p -> assertThat(p.length).isLessThanOrEqualTo(140));
        assertThat(parts.get(0)[3]).isEqualTo((byte) 0x0B);   // dest port 2948 high byte
        assertThat(parts.get(0)[9]).isEqualTo((byte) 7);      // concat reference
    }
}
