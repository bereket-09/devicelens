package com.devicelens.core;

/**
 * Per-query guard rails for every read against ClickHouse, sent as HTTP URL settings. One heavy
 * report or ad-hoc builder query must not starve ingest or other users: memory is capped (large
 * GROUP BY / ORDER BY spill to disk instead of failing), run time is bounded, and a client that
 * gives up cancels its query on the server instead of leaving it running.
 *
 * <p>Sized by environment: {@code DEVICELENS_CH_QUERY_MEMORY} (bytes, default 4 GB) and
 * {@code DEVICELENS_CH_QUERY_SECONDS} (default 55, just under the 60 s client timeout) and
 * {@code DEVICELENS_CH_QUERY_THREADS} (0 = server default; small labs set 2 to bound aggregation memory).
 */
public final class ClickHouseSettings {

    private ClickHouseSettings() {
    }

    static long env(String name, long def) {
        try {
            String v = System.getenv(name);
            return v == null || v.isBlank() ? def : Long.parseLong(v.trim());
        } catch (NumberFormatException e) {
            return def;
        }
    }

    /** URL query-string fragment (starting with '&') for SELECT queries. */
    public static String read() {
        long mem = env("DEVICELENS_CH_QUERY_MEMORY", 4L << 30);
        long secs = env("DEVICELENS_CH_QUERY_SECONDS", 55);
        long threads = env("DEVICELENS_CH_QUERY_THREADS", 0);
        return "&prefer_column_name_to_alias=1"
                + "&max_memory_usage=" + mem
                + "&max_bytes_before_external_group_by=" + mem / 2
                + "&max_bytes_before_external_sort=" + mem / 2
                + "&max_execution_time=" + secs
                + "&cancel_http_readonly_queries_on_client_close=1"
                + "&use_skip_indexes_if_final=1"
                + (threads > 0 ? "&max_threads=" + threads : "");
    }

    /** Settings for DDL and inserts: alias handling only (no read limits). */
    public static String write() {
        return "&prefer_column_name_to_alias=1";
    }
}
