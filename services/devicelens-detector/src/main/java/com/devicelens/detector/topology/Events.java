package com.devicelens.detector.topology;

import com.devicelens.core.Keys;
import com.devicelens.detector.rules.RuleSet;
import com.devicelens.proto.v1.DeviceEvent;
import com.devicelens.proto.v1.EventType;
import com.devicelens.proto.v1.PreviousTriplet;
import com.devicelens.proto.v1.SourceAttribution;

import java.util.List;

/** Builds detection events with deterministic ids and applies rule mode, scope and exceptions. */
final class Events {

    private Events() {
    }

    /** True when the rule is on and neither its scope nor its exceptions exclude this subject. */
    static boolean allowed(RuleSet.Rule r, String imsi, String tac, String imei) {
        if (!r.active()) {
            return false;
        }
        if (!r.onlyImsiPrefixes.isEmpty() && (imsi == null || r.onlyImsiPrefixes.stream().noneMatch(imsi::startsWith))) {
            return false;
        }
        if (imsi != null && r.exceptImsiPrefixes.stream().anyMatch(imsi::startsWith)) {
            return false;
        }
        if (tac != null && r.exceptTacs.contains(tac)) {
            return false;
        }
        return imei == null || !r.exceptImeis.contains(imei);
    }

    /**
     * @param subject   what makes this occurrence unique for its rule (e.g. imsi + new imei)
     * @param bucketMs  event time used for the id; rules that should fire at most once per window pass a
     *                  window-aligned time so repeats inside the window collapse to one id
     */
    static DeviceEvent.Builder base(RuleSet rs, EventType type, String subject, long eventTimeMs, long bucketMs,
                                    String imsi, String msisdn, String imei, String tac, SourceAttribution attr,
                                    List<String> observationIds) {
        RuleSet.Rule r = rs.rule(type);
        DeviceEvent.Builder b = DeviceEvent.newBuilder()
                .setId(Keys.eventId(rs.tenant, type.name(), r.version, subject, bucketMs))
                .setVersion(1)
                .setTenant(rs.tenant)
                .setEventTimeMs(eventTimeMs)
                .setDetectedAtMs(System.currentTimeMillis())
                .setType(type)
                .setSeverity(r.severity)
                .setRuleId(type.name())
                .setRuleVersion(r.version)
                .setConfidence(1.0)
                .setShadow(r.mode == RuleSet.Mode.SHADOW);
        if (imsi != null) {
            b.setImsi(imsi);
        }
        if (msisdn != null && !msisdn.isEmpty()) {
            b.setMsisdn(msisdn);
        } else {
            b.setMsisdnPending(true);
        }
        if (imei != null) {
            b.setImei14(imei);
        }
        if (tac != null) {
            b.setTac(tac);
        }
        if (attr != null) {
            b.setAttribution(attr);
        }
        if (observationIds != null) {
            b.addAllObservationIds(observationIds);
        }
        return b;
    }

    static PreviousTriplet previous(String imsi, String msisdn, String imei, String tac, long sinceMs) {
        PreviousTriplet.Builder p = PreviousTriplet.newBuilder().setSinceMs(sinceMs);
        if (imsi != null) {
            p.setImsi(imsi);
        }
        if (msisdn != null) {
            p.setMsisdn(msisdn);
        }
        if (imei != null) {
            p.setImei14(imei);
        }
        if (tac != null) {
            p.setTac(tac);
        }
        return p.build();
    }

    static long dayBucket(long t) {
        return t - Math.floorMod(t, 86_400_000L);
    }

    static long windowBucket(long t, long windowMs) {
        return windowMs <= 0 ? t : t - Math.floorMod(t, windowMs);
    }
}
