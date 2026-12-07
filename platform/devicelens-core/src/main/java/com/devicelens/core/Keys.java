package com.devicelens.core;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;

/** Record keys and deterministic ids shared by every service. */
public final class Keys {

    private Keys() {
    }

    /** Kafka record key: tenant and subject, so one tenant's subscriber always lands on one partition. */
    public static String subject(String tenant, String id) {
        return (tenant == null || tenant.isBlank() ? "default" : tenant) + "|" + id;
    }

    /**
     * Deterministic event id: the same rule, rule version, subject and event time always give the same
     * id, so replays and back-fills update an event instead of duplicating it (REVIEW.md finding 6).
     */
    public static String eventId(String tenant, String ruleId, int ruleVersion, String subject, long eventTimeMs) {
        String material = String.join("\u001f", tenant, ruleId, Integer.toString(ruleVersion), subject, Long.toString(eventTimeMs));
        try {
            byte[] h = MessageDigest.getInstance("SHA-256").digest(material.getBytes(StandardCharsets.UTF_8));
            return "ev_" + Base64.getUrlEncoder().withoutPadding().encodeToString(h).substring(0, 26);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
