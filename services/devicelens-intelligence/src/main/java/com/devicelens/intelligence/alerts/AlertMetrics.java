package com.devicelens.intelligence.alerts;

import java.util.LinkedHashMap;
import java.util.Map;

import static com.devicelens.intelligence.ch.ClickHouse.lit;

/** The metrics alerts can watch. Each returns one number for a tenant, a window and an optional argument. */
public final class AlertMetrics {

    public record Metric(String key, String label, String unit, String argLabel, String source, String sql) {
        /** {@code {tenant} {window} {arg}} are filled by {@link #render}. */
        public String render(String tenant, int windowMin, String arg) {
            return sql.replace("{tenant}", lit(tenant)).replace("{window}", String.valueOf(Math.max(1, windowMin)))
                    .replace("{arg}", lit(arg == null ? "" : arg));
        }
    }

    public static final Map<String, Metric> ALL = new LinkedHashMap<>();

    static void add(Metric m) {
        ALL.put(m.key(), m);
    }

    static {
        add(new Metric("events_by_type", "Events of a type in the window", "events", "Event type", "clickhouse",
                "SELECT count() FROM events WHERE tenant={tenant} AND type={arg} AND shadow = 0 AND event_time >= now() - INTERVAL {window} MINUTE"));
        add(new Metric("fraud_events", "Fraud events in the window (all fraud types)", "events", null, "clickhouse",
                "SELECT count() FROM events WHERE tenant={tenant} AND shadow = 0 AND event_time >= now() - INTERVAL {window} MINUTE AND type IN "
                        + "('SIM_HOPPING','IMEI_SHARED','SIM_BOX_SUSPECT','IOT_SIM_IN_HANDSET','BLOCKED_DEVICE','INVALID_IMEI','CUSTOM_RULE')"));
        add(new Metric("observations_per_s", "Observations per second (all collectors)", "per s", null, "clickhouse",
                "SELECT sum(published) / ({window} * 60) FROM collector_stats WHERE window_start >= now() - INTERVAL {window} MINUTE AND adapter != 'eir'"));
        add(new Metric("collector_silent_minutes", "Minutes since a collector last reported", "minutes", "Collector id", "clickhouse",
                "SELECT if(count() = 0, 9999, dateDiff('minute', max(window_start), now())) FROM collector_stats WHERE collector_id = {arg} "
                        + "AND window_start >= now() - INTERVAL 1 DAY"));
        add(new Metric("msisdn_completeness", "Share of observations carrying a number", "ratio", null, "clickhouse",
                "SELECT if(sum(with_imsi) = 0, 1, sum(with_msisdn) / sum(with_imsi)) FROM collector_stats WHERE window_start >= now() - INTERVAL {window} MINUTE AND adapter != 'eir'"));
        add(new Metric("imei_completeness", "Share of observations carrying an IMEI", "ratio", null, "clickhouse",
                "SELECT if(sum(with_imsi) = 0, 1, sum(with_imei) / sum(with_imsi)) FROM collector_stats WHERE window_start >= now() - INTERVAL {window} MINUTE AND adapter != 'eir'"));
        add(new Metric("eir_fail_open_share", "EIR answers given while failing open", "ratio", null, "clickhouse",
                "SELECT if(sum(received) = 0, 0, sumIf(received, position(link, 'fail-open') > 0) / sum(received)) FROM collector_stats "
                        + "WHERE adapter = 'eir' AND window_start >= now() - INTERVAL {window} MINUTE"));
        add(new Metric("eir_black_answers", "EIR black answers in the window", "answers", null, "clickhouse",
                "SELECT sum(eir_black) FROM collector_stats WHERE adapter = 'eir' AND window_start >= now() - INTERVAL {window} MINUTE"));
        add(new Metric("collector_errors", "Decode errors in the window", "errors", null, "clickhouse",
                "SELECT sum(errors) FROM collector_stats WHERE window_start >= now() - INTERVAL {window} MINUTE"));
        add(new Metric("open_cases", "Open fraud cases", "cases", null, "postgres",
                "SELECT count(*) FROM case_file WHERE tenant = ? AND status IN ('OPEN','INVESTIGATING')"));
        add(new Metric("unknown_device_share", "Active subscribers on devices missing from the catalog", "ratio", null, "clickhouse",
                "SELECT if(count() = 0, 0, countIf(c.tac = '') / count()) FROM (SELECT tac FROM subscriber_latest FINAL WHERE tenant={tenant} "
                        + "AND last_seen >= now() - INTERVAL 1 DAY AND tac != '') s LEFT JOIN (SELECT tac FROM catalog FINAL) c ON c.tac = s.tac"));
    }

    private AlertMetrics() {
    }
}
