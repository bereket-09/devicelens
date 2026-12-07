package com.devicelens.eir;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * EIR Gateway settings (CONFIGURATION.md → EIR tab). The role decides how list hits are answered:
 * OBSERVER answers white to everything (shadow: decisions are only counted and audited),
 * PRE_FILTER answers black hits as grey (devices keep working, the network can restrict them),
 * FULL answers as listed. Every list has its own kill switch.
 */
@ConfigurationProperties(prefix = "devicelens.eir")
public record EirProperties(String id, String site, Role role, Lists lists, Safety safety, Diameter diameter, Map map) {

    public enum Role { OBSERVER, PRE_FILTER, FULL }

    public record Lists(boolean black, boolean grey, boolean white) {
    }

    /** Fail-open triggers: policy older than maxPolicyAgeSeconds without a live consumer, or a slow decision. */
    public record Safety(int latencyBudgetMicros, int maxPolicyAgeSeconds, boolean killSwitch) {
    }

    public record Diameter(boolean enabled, int port, String originHost, String originRealm) {
    }

    public record Map(boolean enabled, int port, String localGt) {
    }
}
