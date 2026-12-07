package com.devicelens.core;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Condition language for operator-defined detection rules (RULES.md §5), shared by the Detection
 * Engine (evaluation) and the Control Center (validation, testing). Data, not code: all / any / not
 * over leaves {"field","op","value"}.
 */
public final class Conditions {

    private Conditions() {
    }

    public static final Set<String> FIELDS = Set.of("imsi", "msisdn", "imei", "tac", "brand", "model", "deviceType", "releaseYear", "nr", "lte", "rat",
            "roaming", "iot", "area", "cell", "visitedPlmn", "apn", "source", "events", "deviceChanges12m", "hour");
    public static final Set<String> OPS = Set.of("eq", "ne", "in", "notIn", "prefix", "gt", "gte", "lt", "lte", "contains", "exists");

    /** Rejects unknown fields/operators and malformed trees; returns the number of leaves. */
    @SuppressWarnings("unchecked")
    public static int validate(Object node, int depth) {
        if (depth > 8) {
            throw new IllegalArgumentException("condition nested too deep");
        }
        if (!(node instanceof Map<?, ?> m) || m.isEmpty()) {
            throw new IllegalArgumentException("condition must be an object");
        }
        if (m.containsKey("all") || m.containsKey("any")) {
            Object list = m.containsKey("all") ? m.get("all") : m.get("any");
            if (!(list instanceof List<?> l) || l.isEmpty()) {
                throw new IllegalArgumentException("all/any needs a non-empty list");
            }
            int n = 0;
            for (Object x : l) {
                n += validate(x, depth + 1);
            }
            return n;
        }
        if (m.containsKey("not")) {
            return validate(m.get("not"), depth + 1);
        }
        String field = String.valueOf(m.get("field")), op = String.valueOf(m.get("op"));
        if (!FIELDS.contains(field)) {
            throw new IllegalArgumentException("unknown field " + field + "; use one of " + FIELDS);
        }
        if (!OPS.contains(op)) {
            throw new IllegalArgumentException("unknown op " + op + "; use one of " + OPS);
        }
        if (("in".equals(op) || "notIn".equals(op)) && !(m.get("value") instanceof Collection<?>)) {
            throw new IllegalArgumentException(op + " needs a list value");
        }
        return 1;
    }

    /** Evaluates a condition against the step's facts. Missing facts never match (except exists=false / ne). */
    @SuppressWarnings("unchecked")
    public static boolean eval(Object node, Map<String, Object> facts) {
        Map<String, Object> m = (Map<String, Object>) node;
        if (m.containsKey("all")) {
            for (Object x : (List<?>) m.get("all")) {
                if (!eval(x, facts)) {
                    return false;
                }
            }
            return true;
        }
        if (m.containsKey("any")) {
            for (Object x : (List<?>) m.get("any")) {
                if (eval(x, facts)) {
                    return true;
                }
            }
            return false;
        }
        if (m.containsKey("not")) {
            return !eval(m.get("not"), facts);
        }
        Object v = facts.get(String.valueOf(m.get("field")));
        Object want = m.get("value");
        String op = String.valueOf(m.get("op"));
        if ("exists".equals(op)) {
            boolean has = v != null && !(v instanceof String s && s.isEmpty()) && !(v instanceof Collection<?> c && c.isEmpty());
            return want == null || Boolean.TRUE.equals(want) ? has : !has;
        }
        if (v == null) {
            return "ne".equals(op) || "notIn".equals(op);
        }
        return switch (op) {
            case "eq" -> same(v, want);
            case "ne" -> !same(v, want);
            case "in" -> ((Collection<?>) want).stream().anyMatch(w -> same(v, w));
            case "notIn" -> ((Collection<?>) want).stream().noneMatch(w -> same(v, w));
            case "prefix" -> String.valueOf(v).startsWith(String.valueOf(want));
            case "contains" -> v instanceof Collection<?> c ? c.stream().anyMatch(x -> same(x, want))
                    : String.valueOf(v).toLowerCase().contains(String.valueOf(want).toLowerCase());
            case "gt", "gte", "lt", "lte" -> {
                Double a = num(v), b = num(want);
                if (a == null || b == null) {
                    yield false;
                }
                yield switch (op) {
                    case "gt" -> a > b;
                    case "gte" -> a >= b;
                    case "lt" -> a < b;
                    default -> a <= b;
                };
            }
            default -> false;
        };
    }

    static boolean same(Object a, Object b) {
        if (a instanceof Number || b instanceof Number) {
            Double x = num(a), y = num(b);
            return x != null && x.equals(y);
        }
        if (a instanceof Boolean || b instanceof Boolean) {
            return String.valueOf(a).equalsIgnoreCase(String.valueOf(b));
        }
        return String.valueOf(a).equalsIgnoreCase(String.valueOf(b));
    }

    static Double num(Object o) {
        if (o instanceof Number n) {
            return n.doubleValue();
        }
        try {
            return o == null ? null : Double.valueOf(String.valueOf(o));
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
