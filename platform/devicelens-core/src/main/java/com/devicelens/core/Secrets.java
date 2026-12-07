package com.devicelens.core;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Set;

/**
 * Startup guard for shared secrets: a production deployment must never run on a blank secret or one of
 * the published lab defaults. The lab opts in explicitly with DEVICELENS_ALLOW_DEFAULT_SECRETS=true.
 */
public final class Secrets {

    static final Set<String> LAB_DEFAULTS = Set.of("lab-service-key", "lab-only-jwt-secret-change-me", "lab-only-token-key-change-me", "lab-ingest-key",
            "lab-webhook-secret", "lab-report-secret", "lab-alert-secret", "lab-device-data-key");

    private Secrets() {
    }

    /** Returns the secret, or throws when it is blank or a lab default and defaults are not allowed. */
    public static String require(String name, String value, boolean allowDefaults) {
        if (value == null || value.isBlank()) {
            throw new IllegalStateException(name + " is not set: configure it (see deploy/lab/lab.env.example for the variable names)");
        }
        if (!allowDefaults && LAB_DEFAULTS.contains(value)) {
            throw new IllegalStateException(name + " still has its published lab default: set a unique value, or DEVICELENS_ALLOW_DEFAULT_SECRETS=true in a lab");
        }
        return value;
    }

    /** Constant-time comparison for keys sent by callers. */
    public static boolean matches(String expected, String given) {
        return given != null && MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8), given.getBytes(StandardCharsets.UTF_8));
    }
}
