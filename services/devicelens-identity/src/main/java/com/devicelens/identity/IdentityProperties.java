package com.devicelens.identity;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.List;
import java.util.Map;

/**
 * Identity settings (CONFIGURATION.md → Identity tab). Freshness is per use (decision ID3): a binding
 * older than the window for that use reads as STALE.
 */
@ConfigurationProperties(prefix = "devicelens.identity")
public record IdentityProperties(int freshnessDays, Map<String, Integer> freshnessByUse, long conflictWindowSeconds,
                                 String tokenKey, Lookup lookup) {

    /** On-demand lookups by IMSI (decision ID2): off by default, rate-capped, quiet hours. */
    public record Lookup(boolean enabled, String method, String endpoint, double ratePerSecond, int quietFromHour, int quietToHour,
                         List<String> homeImsiPrefixes, int giveUpDays, int retryMinutes, int timeoutMs) {
    }

    public int freshnessDays(String use) {
        if (use != null && freshnessByUse != null && freshnessByUse.containsKey(use)) {
            return freshnessByUse.get(use);
        }
        return freshnessDays;
    }
}
