package com.devicelens.core;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class ImeiTest {

    // 49015420323751 has Luhn check digit 8 (3GPP TS 23.003 Annex B example).
    private static final String BODY = "49015420323751";

    @Test
    void fifteenDigitsFromMapKeepBodyAndSkipLuhn() {
        Imei.Parsed p = Imei.parse(BODY + "0", false);   // MAP spare digit 0
        assertThat(p.valid()).isTrue();
        assertThat(p.body()).isEqualTo(BODY);
        assertThat(p.tac()).isEqualTo("49015420");
    }

    @Test
    void luhnCheckedOnlyWhenSourceGuaranteesIt() {
        assertThat(Imei.luhnDigit(BODY)).isEqualTo('8');
        assertThat(Imei.parse(BODY + "8", true).valid()).isTrue();
        Imei.Parsed bad = Imei.parse(BODY + "0", true);
        assertThat(bad.valid()).isFalse();
        assertThat(bad.invalidReason()).isEqualTo("check digit mismatch");
    }

    @Test
    void imeisvSplitsSoftwareVersion() {
        Imei.Parsed p = Imei.parse(BODY + "07", false);
        assertThat(p.body()).isEqualTo(BODY);
        assertThat(p.sv()).contains("07");
    }

    @Test
    void sameDeviceSameKeyAcrossSources() {
        String fromMap = Imei.parse(BODY + "0", false).body();
        String fromS6a = Imei.parse(BODY + "8", true).body();
        String fromUl = Imei.parse(BODY + "12", false).body();
        assertThat(fromMap).isEqualTo(fromS6a).isEqualTo(fromUl);
    }

    @Test
    void testPatternsAndGarbageAreInvalid() {
        assertThat(Imei.parse("00000000000000", false).valid()).isFalse();
        assertThat(Imei.parse("11111111111111", false).valid()).isFalse();
        assertThat(Imei.parse("12AB", false).invalidReason()).isEqualTo("not digits");
        assertThat(Imei.parse("123", false).invalidReason()).isEqualTo("length 3");
    }

    @Test
    void eventIdsAreDeterministic() {
        String a = Keys.eventId("lab", "SIM_SWAP", 3, "001010000042117", 1763280000000L);
        String b = Keys.eventId("lab", "SIM_SWAP", 3, "001010000042117", 1763280000000L);
        String c = Keys.eventId("lab", "SIM_SWAP", 4, "001010000042117", 1763280000000L);
        assertThat(a).isEqualTo(b).isNotEqualTo(c).startsWith("ev_").hasSize(29);
    }
}
