package com.devicelens.detector.catalog;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * The slice of the device catalog the Detection Engine needs, published by Device Intelligence on the
 * compacted topic {@code dmc.catalog} keyed by TAC.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record CatalogEntry(String tac, String brand, String name, String modelId, String deviceType,
                           Integer releaseYear, Integer tierRank, Boolean nr, Boolean lte) {

    private static final ObjectMapper JSON = new ObjectMapper();

    public static CatalogEntry parse(String json) {
        try {
            return JSON.readValue(json, CatalogEntry.class);
        } catch (Exception e) {
            return null;
        }
    }

    public String toJson() {
        try {
            return JSON.writeValueAsString(this);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** Capability score used to tell upgrades from downgrades when the model changes. */
    public int capabilityScore() {
        int s = 0;
        if (Boolean.TRUE.equals(lte)) {
            s += 10;
        }
        if (Boolean.TRUE.equals(nr)) {
            s += 20;
        }
        if (tierRank != null) {
            s += tierRank * 5;
        }
        if (releaseYear != null) {
            s += Math.max(0, releaseYear - 2000);
        }
        return s;
    }
}
