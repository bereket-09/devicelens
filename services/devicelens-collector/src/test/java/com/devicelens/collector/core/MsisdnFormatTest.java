package com.devicelens.collector.core;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class MsisdnFormatTest {

    @Test
    void everySourceFormatBecomesInternational() {
        assertThat(Publisher.normaliseMsisdn("+999 911 000001", "999")).isEqualTo("999911000001");
        assertThat(Publisher.normaliseMsisdn("00999911000001", "999")).isEqualTo("999911000001");
        assertThat(Publisher.normaliseMsisdn("0911000001", "999")).isEqualTo("999911000001");
        assertThat(Publisher.normaliseMsisdn("911000001", "999")).isEqualTo("999911000001");
        assertThat(Publisher.normaliseMsisdn("999911000001", "999")).isEqualTo("999911000001");
        assertThat(Publisher.normaliseMsisdn("447700900123", "999")).isEqualTo("447700900123");   // foreign roamer untouched
        assertThat(Publisher.normaliseMsisdn("0911000001", "")).isEqualTo("0911000001");           // not configured
    }
}
