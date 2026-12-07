package com.devicelens.core;

import org.junit.jupiter.api.Test;

import java.net.InetAddress;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class GuardsTest {

    @Test
    void peerAllowListAndCap() throws Exception {
        PeerGuard g = new PeerGuard(List.of("10.20.1.5", "10.30.0.0/16"), 2);
        assertThat(g.admit(InetAddress.getByName("10.20.1.5"))).isTrue();
        assertThat(g.admit(InetAddress.getByName("10.30.200.7"))).isTrue();
        assertThat(g.admit(InetAddress.getByName("10.30.9.9"))).as("cap of 2").isFalse();
        g.release();
        assertThat(g.admit(InetAddress.getByName("10.31.0.1"))).as("outside the prefix").isFalse();
        assertThat(new PeerGuard(List.of(), 5).openToAll()).isTrue();
    }

    @Test
    void secretsAndWebhookTargets() {
        assertThatThrownBy(() -> Secrets.require("k", "lab-service-key", false)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> Secrets.require("k", " ", true)).isInstanceOf(IllegalStateException.class);
        assertThat(Secrets.require("k", "lab-service-key", true)).isEqualTo("lab-service-key");
        assertThat(Secrets.matches("abc", "abc")).isTrue();
        assertThat(Secrets.matches("abc", null)).isFalse();
        assertThatThrownBy(() -> UrlGuard.check("http://127.0.0.1:8450/api", false)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> UrlGuard.check("http://169.254.169.254/latest", false)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> UrlGuard.check("ftp://example.com/x", false)).isInstanceOf(IllegalArgumentException.class);
        assertThat(UrlGuard.check("http://localhost:8490/lab/webhook-sink", true)).isNotBlank();
    }
}
