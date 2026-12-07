package com.devicelens.detector.rules;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.devicelens.proto.v1.EventType;
import com.devicelens.proto.v1.Severity;

import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Detection rules for one tenant (RULES.md). Every threshold, scope list, exception list, mode and
 * severity is data; defaults below are used for anything the published rule set leaves out.
 * Published as JSON on the compacted topic {@code dmc.rules}, keyed by tenant; hot-reloaded.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public class RuleSet {

    public enum Mode { OFF, SHADOW, ALERT, CASE, ENFORCE }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class Rule {
        public Mode mode = Mode.ALERT;
        public Severity severity;
        public int version = 1;
        public Map<String, Object> params = new HashMap<>();
        public List<String> exceptImsiPrefixes = List.of();
        public List<String> exceptTacs = List.of();
        public List<String> exceptImeis = List.of();
        public List<String> onlyImsiPrefixes = List.of();

        public long num(String key, long def) {
            Object v = params.get(key);
            return v instanceof Number n ? n.longValue() : v instanceof String s && !s.isBlank() ? Long.parseLong(s) : def;
        }

        public boolean active() {
            return mode != Mode.OFF;
        }
    }

    public String tenant = "default";
    public int version = 1;
    /** IMSI prefixes that identify IoT SIMs (IOT_SIM_IN_HANDSET, analytics). */
    public List<String> iotImsiPrefixes = List.of();
    /** Device types counted as handsets for IOT_SIM_IN_HANDSET. */
    public Set<String> handsetTypes = Set.of("SMARTPHONE", "FEATURE_PHONE", "TABLET");
    /** Emit a state update at least this often even without a change. */
    public long heartbeatMinutes = 360;
    /** Maximum IMEIs kept in a subscriber's baseline. */
    public int baselineSize = 4;
    public Map<EventType, Rule> rules = new EnumMap<>(EventType.class);
    /** Operator-defined rules, evaluated after the built-in ones (CustomRule). */
    public List<CustomRule> customRules = List.of();

    private static final Map<EventType, Severity> DEFAULT_SEVERITY = Map.ofEntries(
            Map.entry(EventType.NEW_SUBSCRIBER, Severity.INFO),
            Map.entry(EventType.DEVICE_CHANGE, Severity.INFO),
            Map.entry(EventType.SOFTWARE_UPDATE, Severity.INFO),
            Map.entry(EventType.NEW_SIM_IN_DEVICE, Severity.INFO),
            Map.entry(EventType.MSISDN_CHANGE, Severity.LOW),
            Map.entry(EventType.SIM_SWAP, Severity.HIGH),
            Map.entry(EventType.NUMBER_RECYCLED, Severity.MEDIUM),
            Map.entry(EventType.SIM_HOPPING, Severity.HIGH),
            Map.entry(EventType.IMEI_SHARED, Severity.MEDIUM),
            Map.entry(EventType.SIM_BOX_SUSPECT, Severity.CRITICAL),
            Map.entry(EventType.IOT_SIM_IN_HANDSET, Severity.CRITICAL),
            Map.entry(EventType.INVALID_IMEI, Severity.HIGH),
            Map.entry(EventType.UNKNOWN_TAC, Severity.LOW),
            Map.entry(EventType.BLOCKED_DEVICE, Severity.HIGH));

    /** Default parameters (RULES.md §3). */
    private static final Map<EventType, Map<String, Object>> DEFAULT_PARAMS = Map.of(
            EventType.SIM_HOPPING, Map.of("distinctImeis", 3, "windowHours", 24),
            EventType.IMEI_SHARED, Map.of("distinctImsis", 2, "windowHours", 24),
            EventType.SIM_BOX_SUSPECT, Map.of("distinctImsis", 5, "windowHours", 24),
            EventType.SIM_SWAP, Map.of("recycleGapDays", 90),
            EventType.NUMBER_RECYCLED, Map.of("recycleGapDays", 90),
            EventType.DEVICE_CHANGE, Map.of("minDwellMinutes", 0));

    public Rule rule(EventType type) {
        Rule r = rules.get(type);
        if (r == null) {
            r = new Rule();
            rules.put(type, r);
        }
        if (r.severity == null) {
            r.severity = DEFAULT_SEVERITY.getOrDefault(type, Severity.INFO);
        }
        Map<String, Object> defaults = DEFAULT_PARAMS.get(type);
        if (defaults != null) {
            defaults.forEach(r.params::putIfAbsent);
        }
        return r;
    }

    public boolean isIot(String imsi) {
        return imsi != null && iotImsiPrefixes.stream().anyMatch(imsi::startsWith);
    }

    public static RuleSet defaults(String tenant) {
        RuleSet rs = new RuleSet();
        rs.tenant = tenant;
        return rs;
    }

    private static final ObjectMapper JSON = new ObjectMapper();

    public static RuleSet parse(String json, String tenant) {
        try {
            RuleSet rs = JSON.readValue(json, RuleSet.class);
            if (rs.tenant == null) {
                rs.tenant = tenant;
            }
            return rs;
        } catch (Exception e) {
            throw new IllegalArgumentException("Invalid rule set JSON for tenant " + tenant + ": " + e.getMessage(), e);
        }
    }

    public String toJson() {
        try {
            return JSON.writeValueAsString(this);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
