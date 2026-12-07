package com.devicelens.collector.core;

import org.springframework.boot.context.properties.ConfigurationProperties;

/** Collector settings (CONFIGURATION.md "Data sources"); every value overridable by environment. */
@ConfigurationProperties(prefix = "devicelens.collector")
public record CollectorProperties(String id, String site, String ingestKey, Dedup dedup, Diameter diameter, M3ua m3ua, Files files) {

    public record Dedup(int maxEntries, long heartbeatMinutes) {
    }

    public record Diameter(boolean enabled, int port, String originHost, String originRealm) {
    }

    public record M3ua(boolean enabled, int port) {
    }

    public record Files(boolean enabled, String recordsDir, String provisioningDir, int scanSeconds) {
    }
}
