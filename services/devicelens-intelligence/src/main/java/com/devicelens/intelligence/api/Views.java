package com.devicelens.intelligence.api;

import java.util.LinkedHashMap;
import java.util.Map;

/** Shapes rows into the console contract (CONTRACTS.md §3). */
public final class Views {

    private Views() {
    }

    static String s(Object o) {
        return o == null ? "" : String.valueOf(o);
    }

    static String nn(Object o) {
        String v = s(o);
        return v.isEmpty() ? null : v;
    }

    static String isoTime(Object chTime) {
        String t = s(chTime);
        if (t.isEmpty() || t.startsWith("1970-01-01")) {
            return null;
        }
        return t.contains("T") ? t : t.replace(' ', 'T') + (t.endsWith("Z") ? "" : "Z");
    }

    /** ClickHouse events row (or the ingest map) → DeviceEvent JSON. */
    @SuppressWarnings("unchecked")
    public static Map<String, Object> event(Map<String, Object> r) {
        Map<String, Object> e = new LinkedHashMap<>();
        e.put("id", r.get("id"));
        e.put("version", r.get("version"));
        e.put("at", isoTime(r.get("event_time")));
        e.put("type", r.get("type"));
        e.put("subkind", nn(r.get("subkind")));
        e.put("severity", r.get("severity"));
        e.put("imsi", r.get("imsi"));
        e.put("msisdn", nn(r.get("msisdn")));
        e.put("imei", nn(r.get("imei14")));
        e.put("tac", nn(r.get("tac")));
        if (r.containsKey("device")) {
            e.put("device", nn(r.get("device")));
        }
        Map<String, Object> prev = new LinkedHashMap<>();   // mutable: callers may mask fields
        if (!s(r.get("prev_imsi")).isEmpty()) {
            prev.put("imsi", r.get("prev_imsi"));
        }
        if (!s(r.get("prev_msisdn")).isEmpty()) {
            prev.put("msisdn", r.get("prev_msisdn"));
        }
        if (!s(r.get("prev_imei14")).isEmpty()) {
            prev.put("imei", r.get("prev_imei14"));
        }
        if (!s(r.get("prev_tac")).isEmpty()) {
            prev.put("tac", r.get("prev_tac"));
        }
        if (!prev.isEmpty()) {
            e.put("previous", prev);
        }
        e.put("confidence", r.get("confidence"));
        e.put("roaming", "1".equals(s(r.get("roaming"))) || Boolean.TRUE.equals(r.get("roaming")));
        e.put("ruleId", nn(r.get("rule_id")));
        Map<String, Object> src = new LinkedHashMap<>();
        src.put("adapter", nn(r.get("adapter")));
        src.put("node", nn(r.get("node")));
        src.put("interface", nn(r.get("interface")));
        e.put("source", src);
        Object d = r.get("details");
        e.put("details", d instanceof Map ? d : Map.of());
        return e;
    }

    /** IMEI masked to TAC + last 2 digits unless the caller holds a reveal role. */
    public static String maskImei(String imei, boolean reveal) {
        if (imei == null || imei.isEmpty() || reveal || imei.length() < 10) {
            return imei;
        }
        return imei.substring(0, 8) + "••••" + imei.substring(imei.length() - 2);
    }
}
