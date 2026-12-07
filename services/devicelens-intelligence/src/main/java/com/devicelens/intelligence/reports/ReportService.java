package com.devicelens.intelligence.reports;

import com.devicelens.intelligence.ch.ClickHouse;
import com.devicelens.intelligence.reports.ReportCatalog.Column;
import com.devicelens.intelligence.reports.ReportCatalog.Params;
import com.devicelens.intelligence.reports.ReportCatalog.Report;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/**
 * Runs library and custom reports, keeps their results (compressed) for download, renders CSV and a
 * printable HTML document, and runs schedules with optional signed webhook delivery.
 */
@Service
public class ReportService {

    private static final Logger log = LoggerFactory.getLogger(ReportService.class);

    private final ClickHouse ch;
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final String tenant;
    private final int activeDays;
    private final byte[] webhookSecret;
    @Value("${devicelens.allow-private-webhooks:false}")
    private boolean allowPrivateWebhooks;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    public ReportService(ClickHouse ch, JdbcTemplate jdbc, ObjectMapper json, @Value("${devicelens.tenant:lab}") String tenant,
                         @Value("${devicelens.insights.active-days:30}") int activeDays,
                         @Value("${devicelens.reports.webhook-secret:lab-report-secret}") String webhookSecret,
                         @Value("${devicelens.allow-default-secrets:false}") boolean allowDefaults) {
        this.ch = ch;
        this.jdbc = jdbc;
        this.json = json;
        this.tenant = tenant;
        this.activeDays = activeDays;
        this.webhookSecret = com.devicelens.core.Secrets.require("devicelens.reports.webhook-secret", webhookSecret, allowDefaults).getBytes(StandardCharsets.UTF_8);
    }

    // -------------------------------------------------------------------------------- catalog

    /** Reports that list subscriber identifiers: fraud or admin only (runs, downloads, schedules). */
    public static final java.util.Set<String> PII = java.util.Set.of("sim-swap-log", "sim-box-candidates", "top-offenders", "number-recycling");

    static boolean has(String roles, String... any) {
        if (roles == null) {
            return false;
        }
        java.util.List<String> r = java.util.Arrays.stream(roles.split(",")).map(String::trim).toList();
        return r.contains("admin") || java.util.Arrays.stream(any).anyMatch(r::contains);
    }

    /** Throws 403 when the caller may not see this report. */
    public static void authorize(String reportId, String roles) {
        if (PII.contains(reportId) && !has(roles, "fraud")) {
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.FORBIDDEN,
                    "this report lists subscriber identifiers: fraud or admin role required");
        }
    }

    /** Masks IMEIs in a result unless the caller may reveal identifiers. */
    @SuppressWarnings("unchecked")
    public static Map<String, Object> mask(Map<String, Object> result, String roles) {
        if (has(roles, "identity:reveal")) {
            return result;
        }
        List<Map<String, Object>> rows = (List<Map<String, Object>>) result.get("rows");
        if (rows != null) {
            for (Map<String, Object> r : rows) {
                for (String k : List.of("imei", "imei14")) {
                    if (r.get(k) instanceof String v && v.length() >= 10) {
                        r.put(k, v.substring(0, 8) + "••••" + v.substring(v.length() - 2));
                    }
                }
            }
        }
        return result;
    }

    public List<Map<String, Object>> catalog() {
        List<Map<String, Object>> out = new ArrayList<>();
        out.add(customDefinition());
        for (Report r : ReportCatalog.ALL.values()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", r.id());
            m.put("title", r.title());
            m.put("category", r.category());
            m.put("description", r.description());
            m.put("audience", r.audience());
            m.put("params", r.params());
            m.put("columns", r.columns());
            m.put("chart", r.chart());
            out.add(m);
        }
        return out;
    }

    static final String SAFE = "[\\p{L}\\p{N} ._+/()-]{1,64}";

    Params params(Map<String, Object> in, Report r) {
        Map<String, Object> p = in == null ? Map.of() : in;
        int defDays = 30, defLimit = 50;
        for (ReportCatalog.Param d : r == null ? List.<ReportCatalog.Param>of() : r.params()) {
            if (d.key().equals("days") && d.defaultValue() instanceof Number n) {
                defDays = n.intValue();
            }
            if (d.key().equals("limit") && d.defaultValue() instanceof Number n) {
                defLimit = n.intValue();
            }
        }
        int days = clamp(p.get("days"), defDays, 1, 400);
        int limit = clamp(p.get("limit"), defLimit, 1, 10_000);
        return new Params(tenant, days, limit, text(p.get("area")), text(p.get("brand")), text(p.get("deviceType")), activeDays);
    }

    static int clamp(Object o, int def, int min, int max) {
        int v = o instanceof Number n ? n.intValue() : o instanceof String s && s.matches("\\d+") ? Integer.parseInt(s) : def;
        return Math.max(min, Math.min(max, v));
    }

    static String text(Object o) {
        if (o == null || String.valueOf(o).isBlank()) {
            return null;
        }
        String s = String.valueOf(o).trim();
        if (!s.matches(SAFE)) {
            throw new IllegalArgumentException("invalid filter value: " + s);
        }
        return s;
    }

    // ------------------------------------------------------------------------------ custom builder

    static final Map<String, String> DIMENSIONS = new LinkedHashMap<>();
    static final Map<String, String[]> MEASURES = new LinkedHashMap<>();

    static {
        DIMENSIONS.put("brand", "brand");
        DIMENSIONS.put("model", "model");
        DIMENSIONS.put("deviceType", "device_type");
        DIMENSIONS.put("os", "os");
        DIMENSIONS.put("area", "if(area = '', 'unknown', area)");
        DIMENSIONS.put("releaseYear", "toString(release_year)");
        DIMENSIONS.put("tac", "tac");
        DIMENSIONS.put("roaming", "if(roaming = 1, 'roaming', 'home')");
        DIMENSIONS.put("iot", "if(iot = 1, 'IoT SIM', 'consumer SIM')");
        DIMENSIONS.put("radio", "multiIf(bitTest(rat_mask, 4), '5G', bitTest(rat_mask, 3), '4G', bitTest(rat_mask, 2), '3G', bitTest(rat_mask, 1), '2G', 'unknown')");
        DIMENSIONS.put("firstSeenMonth", "toString(toStartOfMonth(first_seen))");
        MEASURES.put("subscribers", new String[]{"count()", "Subscribers", "number"});
        MEASURES.put("devices", new String[]{"uniqExact(imei14)", "Distinct devices", "number"});
        MEASURES.put("nrCapable", new String[]{"round(avg(net_5g), 4)", "5G-capable", "percent"});
        MEASURES.put("ourNr", new String[]{"round(avg(our_nr), 4)", "5G-ready (our bands)", "percent"});
        MEASURES.put("onNr", new String[]{"round(avg(bitTest(rat_mask, 4)), 4)", "Using 5G", "percent"});
        MEASURES.put("lteCapable", new String[]{"round(avg(net_4g), 4)", "4G-capable", "percent"});
        MEASURES.put("volteCapable", new String[]{"round(avg(volte), 4)", "VoLTE-capable", "percent"});
        MEASURES.put("avgAge", new String[]{"round(avgIf(toYear(now()) - release_year, release_year > 1990), 1)", "Avg. device age (years)", "decimal"});
        MEASURES.put("roamingShare", new String[]{"round(avg(roaming), 4)", "Roaming share", "percent"});
        MEASURES.put("knownShare", new String[]{"round(avg(known), 4)", "In catalog", "percent"});
    }

    Map<String, Object> customDefinition() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", "custom");
        m.put("title", "Custom report");
        m.put("category", "Builder");
        m.put("description", "Group the active base by any dimensions and pick the measures. Filters by area, brand and device type.");
        m.put("audience", "Anyone");
        m.put("dimensions", DIMENSIONS.keySet());
        Map<String, String> measures = new LinkedHashMap<>();
        MEASURES.forEach((k, v) -> measures.put(k, v[1]));
        m.put("measures", measures);
        m.put("params", List.of(ReportCatalog.AREA, ReportCatalog.BRAND, ReportCatalog.TYPE, ReportCatalog.LIMIT));
        return m;
    }

    @SuppressWarnings("unchecked")
    Map<String, Object> runCustom(Map<String, Object> body) {
        List<String> dims = (List<String>) body.getOrDefault("dimensions", List.of("brand"));
        List<String> meas = (List<String>) body.getOrDefault("measures", List.of("subscribers"));
        if (dims.isEmpty() || dims.size() > 4 || meas.isEmpty() || meas.size() > 8) {
            throw new IllegalArgumentException("pick 1–4 dimensions and 1–8 measures");
        }
        List<String> select = new ArrayList<>();
        List<Column> cols = new ArrayList<>();
        for (String d : dims) {
            String expr = DIMENSIONS.get(d);
            if (expr == null) {
                throw new IllegalArgumentException("unknown dimension " + d);
            }
            select.add(expr + " AS " + d);
            cols.add(new Column(d, d, "text"));
        }
        for (String m : meas) {
            String[] def = MEASURES.get(m);
            if (def == null) {
                throw new IllegalArgumentException("unknown measure " + m);
            }
            select.add(def[0] + " AS " + m);
            cols.add(new Column(m, def[1], def[2]));
        }
        Params p = params((Map<String, Object>) body.get("params"), null);
        String sql = "SELECT " + String.join(", ", select) + " FROM " + ReportCatalog.base(p) + " GROUP BY " + String.join(", ", dims) + " ORDER BY " + meas.get(0)
                + " DESC LIMIT " + p.limit();
        List<Map<String, Object>> rows = ch.query(sql);
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("title", "Custom report: " + String.join(" × ", dims));
        r.put("columns", cols);
        r.put("rows", rows);
        r.put("chart", new ReportCatalog.Chart("bar", dims.get(0), List.of(meas.get(0))));
        return r;
    }

    // ------------------------------------------------------------------------------------- run

    @SuppressWarnings("unchecked")
    public Map<String, Object> run(String reportId, Map<String, Object> body, String actor, String scheduleId) throws Exception {
        String id = "rep_" + UUID.randomUUID().toString().replace("-", "").substring(0, 14);
        Map<String, Object> paramsIn = body == null ? Map.of() : (Map<String, Object>) body.getOrDefault("params", body);
        jdbc.update("INSERT INTO report_run (id, tenant, report_id, schedule_id, params, status, requested_by) VALUES (?,?,?,?,?::jsonb,'RUNNING',?)",
                id, tenant, reportId, scheduleId, json.writeValueAsString(body == null ? Map.of() : body), actor);
        long t0 = System.currentTimeMillis();
        try {
            Map<String, Object> result;
            if ("custom".equals(reportId)) {
                result = runCustom(body == null ? Map.of() : body);
            } else {
                Report r = ReportCatalog.ALL.get(reportId);
                if (r == null) {
                    throw new IllegalArgumentException("unknown report " + reportId);
                }
                Params p = params(paramsIn, r);
                List<Map<String, Object>> rows = ch.query(r.sql().apply(p));
                result = new LinkedHashMap<>();
                result.put("title", r.title());
                result.put("description", r.description());
                result.put("columns", r.columns());
                result.put("rows", rows);
                result.put("chart", r.chart());
                result.put("params", p);
            }
            List<Map<String, Object>> rows = (List<Map<String, Object>>) result.get("rows");
            result.put("summary", summary(rows, (List<Column>) result.get("columns")));
            result.put("generatedAt", java.time.Instant.now().toString());
            result.put("runId", id);
            result.put("reportId", reportId);
            result.put("tookMs", System.currentTimeMillis() - t0);
            jdbc.update("UPDATE report_run SET status='DONE', finished_at=now(), row_count=?, result_gz=? WHERE id=?", rows.size(), gzip(json.writeValueAsBytes(result)), id);
            return result;
        } catch (Exception e) {
            jdbc.update("UPDATE report_run SET status='FAILED', finished_at=now(), error=? WHERE id=?", String.valueOf(e.getMessage()), id);
            throw e;
        }
    }

    /** Totals for number columns and min/max for the first one: the headline above the table. */
    static Map<String, Object> summary(List<Map<String, Object>> rows, List<Column> cols) {
        Map<String, Object> s = new LinkedHashMap<>();
        s.put("rows", rows.size());
        for (Column c : cols) {
            if ("number".equals(c.format())) {
                double sum = 0;
                for (Map<String, Object> r : rows) {
                    if (r.get(c.key()) instanceof Number n) {
                        sum += n.doubleValue();
                    }
                }
                s.put(c.key(), Math.round(sum * 100) / 100.0);
            }
        }
        return s;
    }

    public List<Map<String, Object>> runs(int limit) {
        return jdbc.queryForList("SELECT id, report_id AS \"reportId\", schedule_id AS \"scheduleId\", params::text AS params, status, started_at AS \"startedAt\", "
                + "finished_at AS \"finishedAt\", row_count AS \"rowCount\", error, requested_by AS \"requestedBy\" FROM report_run WHERE tenant=? ORDER BY started_at DESC LIMIT ?",
                tenant, limit);
    }

    @SuppressWarnings("unchecked")
    public Map<String, Object> result(String runId) throws Exception {
        byte[] gz = jdbc.query("SELECT result_gz FROM report_run WHERE tenant=? AND id=?", rs -> rs.next() ? rs.getBytes(1) : null, tenant, runId);
        if (gz == null) {
            return null;
        }
        return json.readValue(gunzip(gz), Map.class);
    }

    // ------------------------------------------------------------------------------- rendering

    @SuppressWarnings("unchecked")
    public String csv(Map<String, Object> result) {
        List<Map<String, Object>> cols = (List<Map<String, Object>>) (List<?>) toMaps(result.get("columns"));
        StringBuilder b = new StringBuilder("﻿");
        b.append(String.join(",", cols.stream().map(c -> esc(String.valueOf(c.get("label")))).toList())).append("\r\n");
        for (Map<String, Object> r : (List<Map<String, Object>>) result.get("rows")) {
            List<String> v = new ArrayList<>();
            for (Map<String, Object> c : cols) {
                Object o = r.get(String.valueOf(c.get("key")));
                v.add(esc(o == null ? "" : String.valueOf(o)));
            }
            b.append(String.join(",", v)).append("\r\n");
        }
        return b.toString();
    }

    List<Object> toMaps(Object cols) {
        return json.convertValue(cols, List.class);
    }

    static String esc(String s) {
        String v = s.startsWith("=") || s.startsWith("+") || s.startsWith("-") && !s.matches("-?\\d+(\\.\\d+)?") || s.startsWith("@") ? "'" + s : s;   // no formula injection
        return v.contains(",") || v.contains("\"") || v.contains("\n") ? "\"" + v.replace("\"", "\"\"") + "\"" : v;
    }

    static String html(String s) {
        return s == null ? "" : s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }

    /** A self-contained printable document (title, parameters, headline numbers, bar chart, table). */
    @SuppressWarnings("unchecked")
    public String htmlDocument(Map<String, Object> result) {
        List<Map<String, Object>> cols = (List<Map<String, Object>>) (List<?>) toMaps(result.get("columns"));
        List<Map<String, Object>> rows = (List<Map<String, Object>>) result.get("rows");
        Map<String, Object> chart = json.convertValue(result.get("chart"), Map.class);
        StringBuilder b = new StringBuilder();
        b.append("<!doctype html><html><head><meta charset=\"utf-8\"><title>").append(html(String.valueOf(result.get("title")))).append("</title><style>")
                .append("body{font:13px/1.45 -apple-system,Segoe UI,Inter,sans-serif;color:#1d232b;margin:32px;max-width:1100px}")
                .append("h1{font-size:22px;margin:0 0 4px}.meta{color:#5d6773;margin-bottom:18px}.kpis{display:flex;gap:12px;flex-wrap:wrap;margin:14px 0}")
                .append(".kpi{border:1px solid #dde2e8;border-radius:8px;padding:10px 14px}.kpi b{display:block;font-size:18px}")
                .append("table{border-collapse:collapse;width:100%;margin-top:14px}th,td{border-bottom:1px solid #e6e9ee;padding:6px 8px;text-align:left}")
                .append("th{background:#f4f6f9;font-weight:600}td.n{text-align:right;font-variant-numeric:tabular-nums}.bar{height:12px;background:#3d6fe0;border-radius:2px}")
                .append(".chart{margin-top:10px}.row{display:grid;grid-template-columns:260px 1fr 90px;gap:8px;align-items:center;margin:3px 0}")
                .append("@media print{body{margin:12mm}}</style></head><body>");
        b.append("<h1>").append(html(String.valueOf(result.get("title")))).append("</h1><div class=\"meta\">DeviceLens · generated ")
                .append(html(String.valueOf(result.get("generatedAt")))).append(" · tenant ").append(html(tenant));
        if (result.get("params") != null) {
            Map<String, Object> p = json.convertValue(result.get("params"), Map.class);
            p.remove("tenant");
            p.values().removeIf(v -> v == null);
            b.append(" · ").append(html(p.toString()));
        }
        b.append("</div>");
        if (result.get("description") != null) {
            b.append("<p>").append(html(String.valueOf(result.get("description")))).append("</p>");
        }
        Map<String, Object> summary = json.convertValue(result.get("summary"), Map.class);
        b.append("<div class=\"kpis\">");
        for (Map<String, Object> c : cols) {
            if (summary.containsKey(String.valueOf(c.get("key")))) {
                b.append("<div class=\"kpi\">").append(html(String.valueOf(c.get("label")))).append(" (total)<b>")
                        .append(String.format("%,.0f", ((Number) summary.get(String.valueOf(c.get("key")))).doubleValue())).append("</b></div>");
            }
        }
        b.append("<div class=\"kpi\">Rows<b>").append(rows.size()).append("</b></div></div>");
        if (chart != null && chart.get("x") != null && !"none".equals(chart.get("type")) && !((List<?>) chart.get("y")).isEmpty()) {
            String x = String.valueOf(chart.get("x")), y = String.valueOf(((List<?>) chart.get("y")).get(0));
            double max = rows.stream().mapToDouble(r -> r.get(y) instanceof Number n ? n.doubleValue() : 0).max().orElse(1);
            b.append("<div class=\"chart\">");
            rows.stream().limit(25).forEach(r -> {
                double v = r.get(y) instanceof Number n ? n.doubleValue() : 0;
                b.append("<div class=\"row\"><span>").append(html(String.valueOf(r.get(x)))).append("</span><div class=\"bar\" style=\"width:")
                        .append(max == 0 ? 0 : Math.max(1, Math.round(100 * v / max))).append("%\"></div><span>").append(String.format("%,.0f", v)).append("</span></div>");
            });
            b.append("</div>");
        }
        b.append("<table><thead><tr>");
        cols.forEach(c -> b.append("<th>").append(html(String.valueOf(c.get("label")))).append("</th>"));
        b.append("</tr></thead><tbody>");
        for (Map<String, Object> r : rows) {
            b.append("<tr>");
            for (Map<String, Object> c : cols) {
                Object v = r.get(String.valueOf(c.get("key")));
                String f = String.valueOf(c.get("format"));
                String text = v == null ? "" : "percent".equals(f) && v instanceof Number n ? String.format("%.1f%%", n.doubleValue() * 100)
                        : "decimal".equals(f) && v instanceof Number n ? String.format("%,.2f", n.doubleValue())
                        : ("number".equals(f) || "count".equals(f)) && v instanceof Number n ? (n.doubleValue() % 1 == 0 ? String.format("%,d", n.longValue()) : String.format("%,.2f", n.doubleValue()))
                        : String.valueOf(v);
                b.append("<td").append("number".equals(f) || "count".equals(f) || "percent".equals(f) || "decimal".equals(f) ? " class=\"n\"" : "").append(">").append(html(text)).append("</td>");
            }
            b.append("</tr>");
        }
        b.append("</tbody></table></body></html>");
        return b.toString();
    }

    // ---------------------------------------------------------------------------------- schedules

    public List<Map<String, Object>> schedules() {
        return jdbc.queryForList("SELECT id, report_id AS \"reportId\", name, params::text AS params, every, at_hour AS \"atHour\", webhook_url AS \"webhookUrl\", enabled, "
                + "next_run AS \"nextRun\", last_run AS \"lastRun\", last_error AS \"lastError\", created_by AS \"createdBy\" FROM report_schedule WHERE tenant=? ORDER BY created_at", tenant);
    }

    public Map<String, Object> schedule(Map<String, Object> b, String actor) throws Exception {
        String every = String.valueOf(b.getOrDefault("every", "DAILY"));
        if (!Set.of("DAILY", "WEEKLY", "MONTHLY").contains(every)) {
            throw new IllegalArgumentException("every must be DAILY, WEEKLY or MONTHLY");
        }
        String reportId = String.valueOf(b.get("reportId"));
        if (!"custom".equals(reportId) && !ReportCatalog.ALL.containsKey(reportId)) {
            throw new IllegalArgumentException("unknown report " + reportId);
        }
        int hour = clamp(b.get("atHour"), 6, 0, 23);
        if (b.get("webhookUrl") != null && !String.valueOf(b.get("webhookUrl")).isBlank()) {
            com.devicelens.core.UrlGuard.check(String.valueOf(b.get("webhookUrl")), allowPrivateWebhooks);
        }
        String id = "sch_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        jdbc.update("INSERT INTO report_schedule (id, tenant, report_id, name, params, every, at_hour, webhook_url, created_by, next_run) VALUES (?,?,?,?,?::jsonb,?,?,?,?,?)",
                id, tenant, reportId, String.valueOf(b.getOrDefault("name", reportId)), json.writeValueAsString(b.getOrDefault("params", Map.of())), every, hour,
                b.get("webhookUrl"), actor, at(next(every, hour, LocalDateTime.now(zone()))));
        return Map.of("id", id);
    }

    public void deleteSchedule(String id) {
        jdbc.update("DELETE FROM report_schedule WHERE tenant=? AND id=?", tenant, id);
    }

    static LocalDateTime next(String every, int hour, LocalDateTime now) {
        LocalDateTime t = now.withHour(hour).withMinute(0).withSecond(0).withNano(0);
        if (!t.isAfter(now)) {
            t = t.plusDays(1);
        }
        return switch (every) {
            case "WEEKLY" -> t.plusDays((8 - t.getDayOfWeek().getValue()) % 7);   // Mondays
            case "MONTHLY" -> t.getDayOfMonth() == 1 ? t : t.plusMonths(1).withDayOfMonth(1);
            default -> t;
        };
    }

    /** Schedule hours are the operator's local hours (devicelens.timezone), not the server's. */
    @Value("${devicelens.timezone:}")
    private String timezone;

    ZoneId zone() {
        return timezone == null || timezone.isBlank() ? ZoneId.systemDefault() : ZoneId.of(timezone);
    }

    Timestamp at(LocalDateTime local) {
        return Timestamp.from(local.atZone(zone()).toInstant());
    }

    static final int MAX_ATTEMPTS = 4;

    @SuppressWarnings("unchecked")
    @Scheduled(fixedDelay = 60_000)
    public void runDue() {
        for (Map<String, Object> s : jdbc.queryForList("SELECT id, report_id, params::text AS params, every, at_hour, webhook_url, name, failures FROM report_schedule "
                + "WHERE tenant=? AND enabled AND next_run <= now()", tenant)) {
            String id = String.valueOf(s.get("id"));
            // claim with a 30-minute lease: with several instances exactly one runs (and delivers) each schedule
            if (jdbc.update("UPDATE report_schedule SET next_run = now() + INTERVAL '30 minutes' WHERE id=? AND enabled AND next_run <= now()", id) == 0) {
                continue;
            }
            LocalDateTime nextSlot = next(String.valueOf(s.get("every")), ((Number) s.get("at_hour")).intValue(), LocalDateTime.now(zone()));
            try {
                Map<String, Object> params = json.readValue(String.valueOf(s.get("params")), Map.class);
                Map<String, Object> result = run(String.valueOf(s.get("report_id")), "custom".equals(s.get("report_id")) ? params : Map.of("params", params), "schedule", id);
                if (s.get("webhook_url") != null) {
                    deliver(String.valueOf(s.get("webhook_url")), String.valueOf(s.get("name")), result);
                }
                jdbc.update("UPDATE report_schedule SET last_run=now(), next_run=?, failures=0, last_error=NULL WHERE id=?", at(nextSlot), id);
            } catch (Exception e) {
                int failures = ((Number) s.getOrDefault("failures", 0)).intValue() + 1;
                log.warn("scheduled report {} failed (attempt {}): {}", id, failures, e.getMessage());
                if (failures < MAX_ATTEMPTS) {
                    // retry this period: 5, 10, 20 minutes
                    jdbc.update("UPDATE report_schedule SET next_run = now() + make_interval(mins => ?), failures=?, last_error=? WHERE id=?",
                            5 << (failures - 1), failures, String.valueOf(e.getMessage()), id);
                } else {
                    jdbc.update("UPDATE report_schedule SET last_run=now(), next_run=?, failures=0, last_error=? WHERE id=?",
                            at(nextSlot), "gave up after " + MAX_ATTEMPTS + " attempts: " + e.getMessage(), id);
                }
            }
        }
    }

    void deliver(String url, String name, Map<String, Object> result) throws Exception {
        com.devicelens.core.UrlGuard.check(url, allowPrivateWebhooks);
        byte[] body = csv(result).getBytes(StandardCharsets.UTF_8);
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(webhookSecret, "HmacSHA256"));
        HttpResponse<Void> r = http.send(HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(30)).header("Content-Type", "text/csv; charset=utf-8")
                .header("X-DeviceLens-Report", java.net.URLEncoder.encode(name, StandardCharsets.UTF_8)).header("X-DeviceLens-Signature", "sha256=" + HexFormat.of().formatHex(mac.doFinal(body)))
                .POST(HttpRequest.BodyPublishers.ofByteArray(body)).build(), HttpResponse.BodyHandlers.discarding());
        if (r.statusCode() / 100 != 2) {
            throw new IllegalStateException("webhook answered " + r.statusCode());
        }
    }

    static byte[] gzip(byte[] b) throws Exception {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        try (GZIPOutputStream g = new GZIPOutputStream(o)) {
            g.write(b);
        }
        return o.toByteArray();
    }

    static byte[] gunzip(byte[] b) throws Exception {
        try (GZIPInputStream g = new GZIPInputStream(new ByteArrayInputStream(b))) {
            return g.readAllBytes();
        }
    }
}
