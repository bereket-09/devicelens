package com.devicelens.intelligence.ch;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.GZIPOutputStream;

/**
 * Minimal ClickHouse client over the HTTP interface: batched JSONEachRow inserts (gzip) and JSON
 * query results. No driver dependency; the analytics store is append-mostly and query-light.
 */
@Component
public class ClickHouse {

    private static final Logger log = LoggerFactory.getLogger(ClickHouse.class);

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
    private final ObjectMapper json;
    private final String base;
    private final String auth;
    private final String database;
    private volatile boolean ready;

    public ClickHouse(ObjectMapper json, @Value("${devicelens.clickhouse.url:http://localhost:18123}") String url,
                      @Value("${devicelens.clickhouse.user:devicelens}") String user,
                      @Value("${devicelens.clickhouse.password:devicelens-lab}") String password,
                      @Value("${devicelens.clickhouse.database:devicelens}") String database) {
        this.json = json;
        this.base = url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
        this.auth = "Basic " + Base64.getEncoder().encodeToString((user + ":" + password).getBytes(StandardCharsets.UTF_8));
        this.database = database;
    }

    public boolean ready() {
        return ready;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void applySchema() {
        try {
            String ddl = new String(new ClassPathResource("clickhouse/schema.sql").getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            for (String stmt : ddl.replaceAll("(?m)^--.*$", "").split(";")) {
                if (!stmt.isBlank()) {
                    execute(stmt.trim());
                }
            }
            backfill("events_by_subject", "events", "event_time", "INSERT INTO events_by_subject SELECT * FROM events WHERE %s");
            backfill("changes_by_imei", "changes", "at",
                    "INSERT INTO changes_by_imei SELECT tenant, new_value AS imei14, imsi, at FROM changes WHERE field = 'IMEI' AND %s");
            ready = true;
            log.info("ClickHouse schema ready ({})", base);
        } catch (Exception e) {
            log.warn("ClickHouse not available yet: {} — analytics will retry on next write", e.getMessage());
        }
    }

    /**
     * One-time copy of existing rows into a table that a new materialized view fills from now on. Rows the view
     * already copied are copied again; harmless here: the targets are de-duplicated (ReplacingMergeTree) or only
     * read through min/max/distinct.
     */
    void backfill(String name, String source, String timeCol, String insertSelect) throws Exception {
        if (!query("SELECT name FROM schema_backfill WHERE name = " + lit(name)).isEmpty()) {
            return;
        }
        long t0 = System.currentTimeMillis();
        // one day at a time, one thread: bounded memory whatever the history size
        for (Map<String, Object> d : query("SELECT DISTINCT toString(toDate(" + timeCol + ")) AS d FROM " + source + " ORDER BY d")) {
            execute(String.format(insertSelect, "toDate(" + timeCol + ") = toDate(" + lit(String.valueOf(d.get("d"))) + ")")
                    + " SETTINGS max_threads = 1, max_insert_threads = 1, max_block_size = 16384, min_insert_block_size_rows = 16384");
        }
        execute("INSERT INTO schema_backfill (name) VALUES (" + lit(name) + ")");
        log.info("backfilled {} in {} ms", name, System.currentTimeMillis() - t0);
    }

    private HttpRequest.Builder req(String query) {
        return req(query, false);
    }

    /** Reads carry the per-query guard rails (memory, time, cancel on disconnect). */
    private HttpRequest.Builder req(String query, boolean read) {
        String settings = read ? com.devicelens.core.ClickHouseSettings.read() : com.devicelens.core.ClickHouseSettings.write();
        return HttpRequest.newBuilder(URI.create(base + "/?database=" + database + settings + "&query=" + URLEncoder.encode(query, StandardCharsets.UTF_8)))
                .timeout(Duration.ofSeconds(60)).header("Authorization", auth);
    }

    public void execute(String sql) throws Exception {
        HttpResponse<String> r = http.send(req(sql).POST(HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.ofString());
        if (r.statusCode() != 200) {
            throw new IllegalStateException("ClickHouse " + r.statusCode() + ": " + r.body());
        }
    }

    /** Inserts rows (maps or records serialisable by Jackson) as gzip JSONEachRow. */
    public void insert(String table, List<?> rows) throws Exception {
        insert(table, rows, null);
    }

    /**
     * Inserts with a de-duplication token: the same token inserted again (a Kafka batch redelivered
     * after a failed commit) is dropped by ClickHouse on tables with a de-duplication window.
     */
    public void insert(String table, List<?> rows, String dedupToken) throws Exception {
        if (rows.isEmpty()) {
            return;
        }
        if (!ready) {
            applySchema();
        }
        ByteArrayOutputStream buf = new ByteArrayOutputStream(rows.size() * 200);
        try (GZIPOutputStream gz = new GZIPOutputStream(buf)) {
            for (Object row : rows) {
                gz.write(json.writeValueAsBytes(row));
                gz.write('\n');
            }
        }
        HttpResponse<String> r = http.send(req("INSERT INTO " + table + " SETTINGS date_time_input_format='best_effort'"
                        + (dedupToken == null ? "" : ", insert_deduplicate=1, insert_deduplication_token=" + lit(dedupToken)) + " FORMAT JSONEachRow")
                        .header("Content-Encoding", "gzip").POST(HttpRequest.BodyPublishers.ofByteArray(buf.toByteArray())).build(),
                HttpResponse.BodyHandlers.ofString());
        if (r.statusCode() != 200) {
            throw new IllegalStateException("ClickHouse insert into " + table + " failed " + r.statusCode() + ": " + r.body());
        }
    }

    /** Runs a SELECT; values come back as JSON nodes (64-bit integers as numbers). */
    public List<Map<String, Object>> query(String sql) {
        try {
            HttpResponse<String> r = http.send(req(sql + " FORMAT JSON SETTINGS output_format_json_quote_64bit_integers=0", true).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            if (r.statusCode() != 200) {
                throw new IllegalStateException("ClickHouse " + r.statusCode() + ": " + r.body());
            }
            JsonNode data = json.readTree(r.body()).path("data");
            List<Map<String, Object>> out = new ArrayList<>(data.size());
            for (JsonNode row : data) {
                Map<String, Object> m = new LinkedHashMap<>();
                row.fields().forEachRemaining(e -> m.put(e.getKey(), json.convertValue(e.getValue(), Object.class)));
                out.add(m);
            }
            return out;
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("ClickHouse query failed: " + e.getMessage(), e);
        }
    }

    /** Escapes a string literal for SQL built from validated parameters. */
    public static String lit(String s) {
        return "'" + (s == null ? "" : s.replace("\\", "\\\\").replace("'", "\\'")) + "'";
    }
}
