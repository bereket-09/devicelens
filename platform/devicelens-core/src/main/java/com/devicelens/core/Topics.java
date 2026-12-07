package com.devicelens.core;

import java.time.Duration;
import java.util.List;

/**
 * Kafka topic contract (CONTRACTS.md §2). Keys are always {@code tenant|subject}; values are Protobuf.
 * Partition counts are the lab defaults; production sizes them per SIZING.md (48 for the hot topics).
 */
public final class Topics {

    /** One topic: name, partitions, retention (null = compacted only), compaction. */
    public record Spec(String name, int partitions, Duration retention, boolean compacted, String valueType) {
    }

    public static final Spec OBS_RAW = new Spec("dmc.obs.raw", 12, Duration.ofHours(24), false, "Observation");
    public static final Spec EVENTS = new Spec("dmc.events", 12, Duration.ofDays(7), false, "DeviceEvent");
    public static final Spec CHANGES = new Spec("dmc.changes", 12, Duration.ofDays(7), false, "TripletChange");
    public static final Spec STATE = new Spec("dmc.state", 12, null, true, "SubscriberState");
    public static final Spec IDENTITY = new Spec("dmc.identity", 12, null, true, "Binding");
    public static final Spec EIR_POLICY = new Spec("dmc.eir.policy", 3, null, true, "EirPolicyEntry");
    public static final Spec COLLECTOR_STATS = new Spec("dmc.collector.stats", 3, Duration.ofDays(3), false, "CollectorStats");
    public static final Spec RULES = new Spec("dmc.rules", 1, null, true, "RuleSet (JSON)");
    public static final Spec CATALOG = new Spec("dmc.catalog", 3, null, true, "CatalogEntry (JSON)");
    /** Internal re-key topics of the Detection Engine (only new pairs and daily keep-alives). */
    public static final Spec IMEI_SIGHTINGS = new Spec("dmc.internal.imei-sightings", 12, Duration.ofDays(2), false, "PairSighting");
    public static final Spec MSISDN_SIGHTINGS = new Spec("dmc.internal.msisdn-sightings", 12, Duration.ofDays(2), false, "PairSighting");

    public static final List<Spec> ALL = List.of(OBS_RAW, EVENTS, CHANGES, STATE, IDENTITY, EIR_POLICY, COLLECTOR_STATS, RULES, CATALOG,
            IMEI_SIGHTINGS, MSISDN_SIGHTINGS);

    private Topics() {
    }
}
