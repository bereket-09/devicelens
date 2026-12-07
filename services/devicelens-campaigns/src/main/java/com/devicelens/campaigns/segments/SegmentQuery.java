package com.devicelens.campaigns.segments;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Compiles a segment filter (JSON object) to a ClickHouse WHERE clause over the active device base
 * (subscriber_latest ⋈ catalog). Every field is optional; values are validated, never interpolated raw.
 *
 * <pre>
 * { "deviceTypes": ["SMARTPHONE"], "brands": ["Samsung"], "os": ["Android"], "modelIds": [...], "tacs": [...],
 *   "capabilities": {"nr": true, "ourNr": true, "lte": true, "volte": true, "esim": false},
 *   "ratUsed": {"NR": false, "EUTRAN": true}, "releaseYearMax": 2018, "releaseYearMin": 2015,
 *   "roaming": false, "iot": false, "areas": ["10001"], "lastSeenDays": 30, "bindingStates": ["CONFIRMED"],
 *   "eventWithinDays": {"type": "DEVICE_CHANGE", "subkind": "UPGRADE", "days": 7} }
 * </pre>
 */
public final class SegmentQuery {

    static final Set<String> RATS = Set.of("GERAN", "UTRAN", "EUTRAN", "NR");
    static final Map<String, Integer> RAT_BIT = Map.of("GERAN", 1, "UTRAN", 2, "EUTRAN", 3, "NR", 4);
    static final Map<String, String> CAPS = Map.of("nr", "c.net_5g", "lte", "c.net_4g", "volte", "c.volte", "vonr", "c.vonr",
            "vowifi", "c.vowifi", "esim", "c.esim", "ourNr", "c.supports_our_nr");

    private SegmentQuery() {
    }

    /** FROM clause shared by preview, audience and trigger checks. */
    public static String from(String tenant, int defaultLastSeenDays) {
        // the join's right side is held in memory: only the TACs present on the network (thousands), not the whole
        // GSMA catalog (hundreds of thousands), and only the columns segment filters use
        return "(SELECT * FROM subscriber_latest FINAL WHERE tenant=" + lit(tenant) + ") s LEFT JOIN (SELECT tac, brand, name, model_id, device_type, os, "
                + "release_year, net_4g, net_5g, volte, vonr, vowifi, esim, supports_our_nr FROM catalog FINAL WHERE tac IN "
                + "(SELECT tac FROM subscriber_latest WHERE tenant=" + lit(tenant) + ")) c ON c.tac = s.tac";
    }

    /** Every key a segment filter may use; anything else is rejected rather than silently ignored. */
    static final Set<String> KEYS = Set.of("deviceTypes", "brands", "os", "modelIds", "tacs", "areas", "bindingStates", "capabilities", "ratUsed",
            "releaseYearMax", "releaseYearMin", "roaming", "iot", "unknownDevice", "eventWithinDays", "lastSeenDays", "allActive");

    /**
     * Number of real constraints (everything except the activity window). A campaign whose filter has
     * none would target the whole active base, so it must say so explicitly with {@code "allActive": true}.
     */
    public static int constraints(Map<String, Object> f) {
        return (int) f.keySet().stream().filter(k -> !k.equals("lastSeenDays") && !k.equals("allActive")).count();
    }

    /**
     * Compiles the filter. Strict: unknown keys, wrong value types, empty lists and out-of-range numbers
     * throw IllegalArgumentException; a filter that silently dropped a condition would widen the audience.
     */
    public static String where(Map<String, Object> f, String tenant) {
        for (String k : f.keySet()) {
            if (!KEYS.contains(k)) {
                throw new IllegalArgumentException("unknown segment field '" + k + "'");
            }
        }
        List<String> w = new ArrayList<>();
        int lastSeen = f.containsKey("lastSeenDays") ? intVal(f, "lastSeenDays", 1, 3650) : 30;
        w.add("s.last_seen >= now() - INTERVAL " + lastSeen + " DAY");
        in(w, "c.device_type", f, "deviceTypes");
        in(w, "c.brand", f, "brands");
        in(w, "c.os", f, "os");
        in(w, "c.model_id", f, "modelIds");
        in(w, "s.tac", f, "tacs");
        in(w, "s.area", f, "areas");
        in(w, "s.binding_state", f, "bindingStates");
        if (f.containsKey("capabilities")) {
            if (!(f.get("capabilities") instanceof Map<?, ?> caps) || caps.isEmpty()) {
                throw new IllegalArgumentException("capabilities must be a non-empty object of name: true|false");
            }
            caps.forEach((k, v) -> {
                String col = CAPS.get(String.valueOf(k));
                if (col == null || !(v instanceof Boolean b)) {
                    throw new IllegalArgumentException("capabilities." + k + ": unknown capability or not true/false");
                }
                w.add(col + " = " + (b ? 1 : 0));   // Nullable: unknown matches neither true nor false
            });
        }
        if (f.containsKey("ratUsed")) {
            if (!(f.get("ratUsed") instanceof Map<?, ?> rats) || rats.isEmpty()) {
                throw new IllegalArgumentException("ratUsed must be a non-empty object of RAT: true|false");
            }
            rats.forEach((k, v) -> {
                Integer bit = RAT_BIT.get(String.valueOf(k));
                if (bit == null || !(v instanceof Boolean b)) {
                    throw new IllegalArgumentException("ratUsed." + k + ": unknown RAT or not true/false");
                }
                // "not used" only for subscribers whose radio was observed at all
                w.add(b ? "bitTest(s.rat_mask, " + bit + ")" : "(s.rat_mask != 0 AND NOT bitTest(s.rat_mask, " + bit + "))");
            });
        }
        if (f.containsKey("releaseYearMax")) {
            w.add("c.release_year BETWEEN 1990 AND " + intVal(f, "releaseYearMax", 1990, 2100));
        }
        if (f.containsKey("releaseYearMin")) {
            w.add("c.release_year >= " + intVal(f, "releaseYearMin", 1990, 2100));
        }
        if (f.containsKey("roaming")) {
            w.add("s.roaming = " + (bool(f, "roaming") ? 1 : 0));
        }
        if (f.containsKey("iot")) {
            w.add("s.iot = " + (bool(f, "iot") ? 1 : 0));
        }
        if (f.containsKey("unknownDevice") && bool(f, "unknownDevice")) {
            w.add("c.tac = ''");
        }
        if (f.containsKey("allActive")) {
            bool(f, "allActive");
        }
        if (f.containsKey("eventWithinDays")) {
            if (!(f.get("eventWithinDays") instanceof Map<?, ?> ev)) {
                throw new IllegalArgumentException("eventWithinDays must be {type, subkind?, days}");
            }
            String type = String.valueOf(ev.get("type"));
            if (!type.matches("[A-Z_]+")) {
                throw new IllegalArgumentException("eventWithinDays.type must be an event type such as DEVICE_CHANGE");
            }
            Object d = ev.get("days");
            if (d != null && !(d instanceof Number)) {
                throw new IllegalArgumentException("eventWithinDays.days must be a number");
            }
            int days = d == null ? 7 : ((Number) d).intValue();
            if (days < 1 || days > 365) {
                throw new IllegalArgumentException("eventWithinDays.days must be 1-365");
            }
            String sub = ev.get("subkind") == null || String.valueOf(ev.get("subkind")).isBlank() ? "" : " AND subkind = " + lit(String.valueOf(ev.get("subkind")));
            w.add("s.imsi IN (SELECT imsi FROM events WHERE tenant=" + lit(tenant) + " AND type = " + lit(type) + sub
                    + " AND event_time >= now() - INTERVAL " + days + " DAY AND shadow = 0)");
        }
        return String.join(" AND ", w);
    }

    static int intVal(Map<String, Object> f, String key, int min, int max) {
        if (!(f.get(key) instanceof Number n) || n.doubleValue() != Math.rint(n.doubleValue())) {
            throw new IllegalArgumentException(key + " must be a whole number");
        }
        int v = n.intValue();
        if (v < min || v > max) {
            throw new IllegalArgumentException(key + " must be " + min + "-" + max);
        }
        return v;
    }

    static boolean bool(Map<String, Object> f, String key) {
        if (!(f.get(key) instanceof Boolean b)) {
            throw new IllegalArgumentException(key + " must be true or false");
        }
        return b;
    }

    static void in(List<String> w, String col, Map<String, Object> f, String key) {
        if (!f.containsKey(key)) {
            return;
        }
        if (!(f.get(key) instanceof Collection<?> c) || c.isEmpty()) {
            throw new IllegalArgumentException(key + " must be a non-empty list");
        }
        List<String> v = new ArrayList<>();
        for (Object o : c) {
            if (!(o instanceof String) && !(o instanceof Number)) {
                throw new IllegalArgumentException(key + " must contain text values");
            }
            v.add(lit(String.valueOf(o)));
        }
        w.add(col + " IN (" + String.join(",", v) + ")");
    }

    public static String lit(String s) {
        return "'" + (s == null ? "" : s.replace("\\", "\\\\").replace("'", "\\'")) + "'";
    }
}
