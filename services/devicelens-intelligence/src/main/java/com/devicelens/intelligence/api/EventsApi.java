package com.devicelens.intelligence.api;

import com.devicelens.intelligence.cases.CaseService;
import com.devicelens.intelligence.catalog.CatalogService;
import com.devicelens.intelligence.ch.ClickHouse;
import com.devicelens.intelligence.ingest.LiveEvents;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.devicelens.intelligence.ch.ClickHouse.lit;

/** Events (ClickHouse), live stream (SSE) and fraud cases (Postgres). */
@RestController
@RequestMapping("/api/v1")
public class EventsApi {

    private static final Set<String> SEVERITIES = Set.of("INFO", "LOW", "MEDIUM", "HIGH", "CRITICAL");

    private final ClickHouse ch;
    private final CaseService cases;
    private final LiveEvents live;
    private final CatalogService catalog;
    private final String tenant;

    private final com.devicelens.intelligence.perf.QueryCache perf;
    /** Totals for the same filter barely move between page flips; recounting every page doubled the latency. */
    private final com.github.benmanes.caffeine.cache.Cache<String, Long> totals = com.github.benmanes.caffeine.cache.Caffeine.newBuilder()
            .maximumSize(500).expireAfterWrite(java.time.Duration.ofSeconds(15)).build();

    public EventsApi(ClickHouse ch, CaseService cases, LiveEvents live, CatalogService catalog, @Value("${devicelens.tenant:lab}") String tenant,
                     com.devicelens.intelligence.perf.QueryCache perf) {
        this.perf = perf;
        this.ch = ch;
        this.cases = cases;
        this.live = live;
        this.catalog = catalog;
        this.tenant = tenant;
    }

    /** Widening windows for "newest first" pages: the newest rows almost always sit in the last hour. */
    static final String[] WINDOWS = {"1 HOUR", "1 DAY", "7 DAY", null};

    /**
     * Newest-first page. Without a caller-given start time, tries the last hour, then a day, then a week, then
     * everything, stopping at the first window that holds offset + size rows: the page is identical to the
     * unbounded query (rows are ordered by time) but reads a fraction of the partitions.
     */
    List<Map<String, Object>> newest(String where, boolean widen, int size, long offset) {
        for (String win : widen ? WINDOWS : new String[]{null}) {
            String bound = win == null ? "" : " AND event_time >= now() - INTERVAL " + win;
            List<Map<String, Object>> rows = ch.query("SELECT * FROM events FINAL WHERE " + where + bound
                    + " ORDER BY event_time DESC LIMIT " + size + " OFFSET " + offset);
            if (rows.size() == size || win == null) {
                return rows;
            }
        }
        return List.of();
    }

    @GetMapping("/events")
    public Map<String, Object> events(@RequestParam(required = false) String type, @RequestParam(required = false) String severity,
                                      @RequestParam(required = false) String from, @RequestParam(required = false) String to,
                                      @RequestParam(required = false) String subject, @RequestParam(defaultValue = "false") boolean shadow,
                                      @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "50") int size,
                                      @org.springframework.web.bind.annotation.RequestHeader(value = "X-DeviceLens-Roles", required = false) String roles,
                                      jakarta.servlet.http.HttpServletRequest req) {
        boolean reveal = SubscriberApi.reveal(roles);
        StringBuilder w = new StringBuilder("tenant=" + lit(tenant) + " AND shadow = " + (shadow ? 1 : 0));
        if (type != null && !type.isBlank()) {
            List<String> types = new ArrayList<>();
            for (String t : type.split(",")) {
                if (!t.matches("[A-Z_]+")) {
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "bad type");
                }
                types.add(lit(t));
            }
            w.append(" AND type IN (").append(String.join(",", types)).append(")");
        }
        if (severity != null && !severity.isBlank()) {
            if (!SEVERITIES.contains(severity)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "bad severity");
            }
            w.append(" AND severity = ").append(lit(severity));
        }
        if (from != null) {
            w.append(" AND event_time >= toDateTime64(").append(Instant.parse(from).toEpochMilli() / 1000.0).append(", 3)");
        }
        if (to != null) {
            w.append(" AND event_time < toDateTime64(").append(Instant.parse(to).toEpochMilli() / 1000.0).append(", 3)");
        }
        if (subject != null && subject.matches("\\d{6,20}")) {
            w.append(" AND (imsi=").append(lit(subject)).append(" OR msisdn=").append(lit(subject)).append(" OR imei14=")
                    .append(lit(subject.length() >= 14 ? subject.substring(0, 14) : subject)).append(")");
        }
        int sz = Math.min(Math.max(size, 1), 500);
        long total;
        List<Map<String, Object>> items = new ArrayList<>();
        try {
            String where = w.toString();
            Long known = totals.getIfPresent(where);
            Object[] res = perf.all(
                    () -> known != null ? known : InsightsApi.n(ch.query("SELECT count() AS n FROM events FINAL WHERE " + where).get(0), "n"),
                    () -> newest(where, from == null, sz, (long) page * sz));
            total = (Long) res[0];
            totals.put(where, total);
            @SuppressWarnings("unchecked") List<Map<String, Object>> rows = (List<Map<String, Object>>) res[1];
            for (Map<String, Object> r : rows) {
                Map<String, Object> d = catalog.summary(Views.s(r.get("tac")));
                Map<String, Object> row = new java.util.LinkedHashMap<>(r);
                row.put("device", d == null ? null : d.get("name"));
                Map<String, Object> ev = Views.event(row);
                if (!reveal) {
                    ev.put("imei", Views.maskImei((String) ev.get("imei"), false));
                    if (ev.get("details") instanceof Map<?, ?> det && det.get("raw") instanceof String raw) {
                        Map<String, Object> d2 = new java.util.LinkedHashMap<>();
                        det.forEach((k, x) -> d2.put(String.valueOf(k), x));
                        d2.put("raw", Views.maskImei(raw, false));
                        ev.put("details", d2);
                    }
                    if (ev.get("previous") instanceof Map<?, ?> prev && prev.get("imei") != null) {
                        @SuppressWarnings("unchecked") Map<String, Object> p = (Map<String, Object>) prev;
                        p.put("imei", Views.maskImei((String) p.get("imei"), false));
                    }
                }
                items.add(ev);
            }
        } catch (RuntimeException e) {
            total = 0;
        }
        Map<String, Object> out = new java.util.LinkedHashMap<>(Map.of("items", items, "total", total, "page", page, "size", sz));
        out.put("_links", com.devicelens.core.Hal.pageLinks(req.getRequestURI(), req.getQueryString(), Math.max(0, page), sz, total));
        return out;
    }

    @GetMapping(value = "/events/stream", produces = "text/event-stream")
    public SseEmitter stream() {
        return live.subscribe();
    }

    @GetMapping("/cases")
    public Map<String, Object> cases(@RequestParam(required = false) String status, @RequestParam(required = false) String type,
                                     @RequestParam(required = false) String severity,
                                     @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "50") int size, jakarta.servlet.http.HttpServletRequest req) {
        if (severity != null && !severity.isBlank() && !SEVERITIES.contains(severity)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "bad severity");
        }
        int p = Math.max(0, page), sz = Math.min(Math.max(size, 1), 500);
        Map<String, Object> out = new java.util.LinkedHashMap<>(cases.page(tenant, status, type, severity, p, sz));
        out.put("_links", com.devicelens.core.Hal.pageLinks(req.getRequestURI(), req.getQueryString(), p, sz, ((Number) out.get("total")).longValue()));
        return out;
    }

    /** Fraud desk dashboard: cached 30 s like the other dashboards. */
    /**
     * What-if for the rule engine: with these scoring settings, how many cases would the last 14 days have
     * produced, of which kind, and how are subjects' scores spread? Estimated in ClickHouse over the scored
     * event types (windows are fixed buckets of windowDays here, so the figure is an estimate, labelled as such).
     */
    @org.springframework.web.bind.annotation.PostMapping("/cases/scoring/preview")
    @SuppressWarnings("unchecked")
    public Map<String, Object> scoringPreview(@org.springframework.web.bind.annotation.RequestBody(required = false) Map<String, Object> body) {
        com.devicelens.core.CaseScoring.Config c = body == null || body.isEmpty() ? cases.scoring() : com.devicelens.core.CaseScoring.fromMap(body);
        List<String> types = c.points().entrySet().stream().filter(e -> e.getValue() > 0).map(Map.Entry::getKey).toList();
        if (types.isEmpty()) {
            return Map.of("days", 14, "cases", 0, "perDay", 0, "byLead", List.of(), "histogram", List.of(), "estimate", true);
        }
        String typeArr = types.stream().map(ClickHouse::lit).collect(java.util.stream.Collectors.joining(","));
        String ptsArr = types.stream().map(t -> String.valueOf(c.points().get(t))).collect(java.util.stream.Collectors.joining(","));
        String dev = com.devicelens.core.CaseScoring.DEVICE_KEYED.stream().map(ClickHouse::lit).collect(java.util.stream.Collectors.joining(","));
        StringBuilder bonus = new StringBuilder("0");
        for (var combo : c.combos()) {
            if (!combo.types().isEmpty()) {
                bonus.append(" + if(hasAll(ts, [").append(combo.types().stream().map(ClickHouse::lit).collect(java.util.stream.Collectors.joining(",")))
                        .append("]), ").append(combo.bonus()).append(", 0)");
            }
        }
        String inner = "SELECT if(type IN (" + dev + "), imei14, imsi) AS subject, intDiv(toUInt32(event_time), " + (c.windowDays() * 86400) + ") AS bucket, type, "
                + "(1 + 0.5 * (least(count(), " + c.maxPerType() + ") - 1)) * transform(type, [" + typeArr + "], [" + ptsArr + "], 0) * if(max(severity = 'CRITICAL'), 1.5, 1) AS pts "
                + "FROM events_by_subject WHERE tenant=" + ClickHouse.lit(tenant) + " AND shadow = 0 AND event_time >= now() - INTERVAL 14 DAY "
                + "AND type IN (" + typeArr + ") GROUP BY subject, bucket, type";
        StringBuilder partOf = new StringBuilder("0");
        com.devicelens.core.CaseScoring.SUPERSEDES.forEach((summary, parts) -> partOf.append(" OR (type IN (")
                .append(parts.stream().map(ClickHouse::lit).collect(java.util.stream.Collectors.joining(","))).append(") AND has(ts, ").append(ClickHouse.lit(summary)).append("))"));
        String scored = "SELECT subject, bucket, sum(if(" + partOf + ", 0, pts)) + (" + bonus + ") AS score, argMax(type, pts) AS lead FROM (SELECT *, groupArray(type) OVER (PARTITION BY subject, bucket) AS ts FROM ("
                + inner + ")) GROUP BY subject, bucket, ts";
        int th = c.threshold();
        Map<String, Object> out = new java.util.LinkedHashMap<>();
        out.put("days", 14);
        out.put("estimate", true);
        out.put("threshold", th);
        List<Map<String, Object>> totals = ch.query("SELECT countIf(score >= " + th + ") AS cases, count() AS scored, uniqExact(subject) AS subjects FROM (" + scored + ")");
        long n = totals.isEmpty() ? 0 : ((Number) totals.get(0).get("cases")).longValue();
        out.put("cases", n);
        out.put("perDay", Math.round(n / 14.0 * 10) / 10.0);
        out.put("subjectsWithSignals", totals.isEmpty() ? 0 : totals.get(0).get("subjects"));
        out.put("byLead", ch.query("SELECT lead AS k, count() AS v FROM (" + scored + ") WHERE score >= " + th + " GROUP BY lead ORDER BY v DESC"));
        out.put("histogram", ch.query("SELECT least(intDiv(toUInt32(score), 20) * 20, 200) AS k, count() AS v FROM (" + scored + ") GROUP BY k ORDER BY k"));
        // what the old one-event-one-case behaviour would have opened in the same 14 days, for comparison
        List<Map<String, Object>> legacy = ch.query("SELECT uniqExact(type, if(type IN (" + dev + "), imei14, imsi)) AS n FROM events_by_subject WHERE tenant=" + ClickHouse.lit(tenant)
                + " AND shadow = 0 AND event_time >= now() - INTERVAL 14 DAY AND severity IN ('HIGH','CRITICAL') AND type IN ('SIM_SWAP','SIM_HOPPING','IMEI_SHARED',"
                + "'SIM_BOX_SUSPECT','IOT_SIM_IN_HANDSET','BLOCKED_DEVICE','NUMBER_RECYCLED','CUSTOM_RULE')");
        out.put("oneEventOneCase", legacy.isEmpty() ? 0 : legacy.get(0).get("n"));
        return out;
    }

    @GetMapping("/cases/scoring")
    public Map<String, Object> scoringInForce() {
        return com.devicelens.core.CaseScoring.toMap(cases.scoring());
    }

    @GetMapping("/cases/stats")
    public Map<String, Object> caseStats() {
        return perf.get("caseStats", () -> cases.stats(tenant));
    }

    @GetMapping("/cases/{id}")
    public Map<String, Object> caseFile(@PathVariable String id, jakarta.servlet.http.HttpServletRequest req) {
        Map<String, Object> c = cases.get(tenant, id);
        if (c == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "no case " + id);
        }
        return withCaseLinks(new java.util.LinkedHashMap<>(c), req.getRequestURI());
    }

    /**
     * HATEOAS for a case: links to its subject and events, and a HAL-FORMS "update" template listing only the
     * status moves allowed from the current status (closed cases offer none).
     */
    static Map<String, Object> withCaseLinks(Map<String, Object> c, String self) {
        String subject = String.valueOf(c.get("subject"));
        Map<String, Object> links = new java.util.LinkedHashMap<>();
        links.put("self", com.devicelens.core.Hal.link(self));
        links.put("subject", com.devicelens.core.Hal.link((String.valueOf(c.get("type")).equals("IMEI_SHARED") ? "/api/v1/devices/imei/" : "/api/v1/subscribers/") + subject));
        links.put("events", com.devicelens.core.Hal.link("/api/v1/events?subject=" + subject));
        c.put("_links", links);
        List<String> next = switch (String.valueOf(c.get("status"))) {
            case "OPEN" -> List.of("INVESTIGATING", "CONFIRMED", "DISMISSED");
            case "INVESTIGATING" -> List.of("CONFIRMED", "DISMISSED", "OPEN");
            case "CONFIRMED", "DISMISSED" -> List.of("CLOSED", "INVESTIGATING");
            default -> List.of();
        };
        if (!next.isEmpty()) {
            c.put("_templates", Map.of("default", com.devicelens.core.Hal.template("Update case", "PATCH", self, List.of(
                    com.devicelens.core.Hal.property("status", false, next),
                    com.devicelens.core.Hal.property("assignee", false, null),
                    com.devicelens.core.Hal.property("note", false, null)))));
        }
        return c;
    }

    @PatchMapping("/cases/{id}")
    public Map<String, Object> patch(@PathVariable String id, @RequestBody Map<String, Object> body) {
        try {
            Map<String, Object> c = cases.patch(tenant, id, body);
            if (c == null) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND, "no case " + id);
            }
            return c;
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage());
        }
    }
}
