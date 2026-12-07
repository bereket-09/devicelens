package com.devicelens.intelligence.cases;

import com.devicelens.proto.v1.DeviceEvent;
import com.devicelens.core.CaseScoring;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Opens fraud cases when risk builds up around one SIM or one device ({@link CaseScoring}): every event earns
 * points, points add up over a rolling window, known combinations earn a bonus, and a case opens only at the
 * threshold. One SIM swap on its own is ordinary customer life and never reaches an analyst.
 *
 * <p>Settings come from the rule set ({@code caseScoring} on {@code dmc.rules}) and apply live.
 */
@Service
public class CaseService {

    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(CaseService.class);

    private final JdbcTemplate jdbc;
    private final com.fasterxml.jackson.databind.ObjectMapper json = new com.fasterxml.jackson.databind.ObjectMapper();
    private volatile CaseScoring.Config scoring = CaseScoring.DEFAULT;

    public CaseService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public CaseScoring.Config scoring() {
        return scoring;
    }

    /** The rule set is compacted on {@code dmc.rules}; every instance reads it from the start (own group). */
    @SuppressWarnings("unchecked")
    @org.springframework.kafka.annotation.KafkaListener(topics = "${devicelens.topics.rules:dmc.rules}",
            groupId = "devicelens-intelligence-rules-#{T(java.util.UUID).randomUUID()}",
            properties = {"auto.offset.reset=earliest", "enable.auto.commit=false"})
    public void onRules(org.apache.kafka.clients.consumer.ConsumerRecord<String, byte[]> r) {
        try {
            Map<String, Object> body = json.readValue(r.value(), Map.class);
            Object cs = body.get("caseScoring");
            scoring = CaseScoring.fromMap(cs instanceof Map<?, ?> m ? (Map<String, Object>) m : null);
            log.info("case scoring from rule set v{}: window {} days, threshold {}", body.get("version"), scoring.windowDays(), scoring.threshold());
        } catch (Exception e) {
            log.warn("ignoring unreadable rule set: {}", e.getMessage());
        }
    }

    static String subjectOf(DeviceEvent e) {
        return CaseScoring.DEVICE_KEYED.contains(e.getType().name()) ? e.getImei14() : e.getImsi();
    }

    /** One transaction: signals are stored only together with the case updates they cause. */
    @org.springframework.transaction.annotation.Transactional
    public void onEvents(List<DeviceEvent> events) {
        CaseScoring.Config c = scoring;
        List<DeviceEvent> relevant = events.stream()
                .filter(e -> CaseScoring.points(c, e.getType().name(), e.getSeverity().name()) > 0)
                .filter(e -> subjectOf(e) != null && !subjectOf(e).isBlank()).toList();
        if (relevant.isEmpty()) {
            return;
        }
        // replays and rebalances: a signal already stored does not count twice
        List<String> fresh = jdbc.queryForList("""
                INSERT INTO risk_signal (tenant, subject, event_id, type, severity, at, msisdn)
                SELECT * FROM unnest(?::text[], ?::text[], ?::text[], ?::text[], ?::text[], ?::timestamptz[], ?::text[])
                ON CONFLICT DO NOTHING RETURNING tenant || '|' || subject
                """, String.class,
                relevant.stream().map(DeviceEvent::getTenant).toArray(String[]::new),
                relevant.stream().map(CaseService::subjectOf).toArray(String[]::new),
                relevant.stream().map(DeviceEvent::getId).toArray(String[]::new),
                relevant.stream().map(e -> e.getType().name()).toArray(String[]::new),
                relevant.stream().map(e -> e.getSeverity().name()).toArray(String[]::new),
                relevant.stream().map(e -> new Timestamp(e.getEventTimeMs() > 0 ? e.getEventTimeMs() : System.currentTimeMillis())).toArray(Timestamp[]::new),
                relevant.stream().map(DeviceEvent::getMsisdn).toArray(String[]::new));
        Map<String, String> msisdns = new java.util.HashMap<>();
        relevant.forEach(e -> {
            if (!e.getMsisdn().isBlank()) {
                msisdns.put(e.getTenant() + "|" + subjectOf(e), e.getMsisdn());
            }
        });
        for (String key : new java.util.LinkedHashSet<>(fresh)) {
            int bar = key.indexOf('|');
            evaluate(c, key.substring(0, bar), key.substring(bar + 1), msisdns.get(key));
        }
    }

    /** Scores one subject and opens or updates its case when the score reaches the threshold. */
    Map<String, Object> evaluate(CaseScoring.Config c, String tenant, String subject, String msisdn) {
        List<CaseScoring.Signal> signals = jdbc.query("""
                SELECT type, severity, at, event_id FROM risk_signal WHERE tenant=? AND subject=?
                  AND at >= (SELECT max(at) FROM risk_signal WHERE tenant=? AND subject=?) - make_interval(days => ?)
                """, (rs, i) -> new CaseScoring.Signal(rs.getString(1), rs.getString(2), rs.getTimestamp(3).toInstant(), rs.getString(4)),
                tenant, subject, tenant, subject, c.windowDays());
        CaseScoring.Result r = CaseScoring.score(c, signals);
        if (!r.opensCase()) {
            return null;
        }
        String reasons;
        try {
            reasons = json.writeValueAsString(Map.of("score", r.score(), "threshold", c.threshold(), "windowDays", c.windowDays(), "reasons", r.reasons()));
        } catch (Exception e) {
            reasons = "{}";
        }
        String last = signals.stream().max(java.util.Comparator.comparing(CaseScoring.Signal::at)).map(CaseScoring.Signal::eventId).orElse(null);
        List<Map<String, Object>> open = jdbc.queryForList("SELECT id, score FROM case_file WHERE tenant=? AND subject=? AND status IN ('OPEN','INVESTIGATING') "
                + "ORDER BY updated_at DESC LIMIT 1", tenant, subject);
        if (!open.isEmpty()) {
            jdbc.update("""
                    UPDATE case_file SET score=?, signals=?::jsonb, event_count=?, last_event=?, updated_at=now(),
                      severity = CASE WHEN ?='CRITICAL' OR severity='CRITICAL' THEN 'CRITICAL' WHEN ?='HIGH' OR severity='HIGH' THEN 'HIGH' ELSE ? END
                    WHERE id=?""", r.score(), reasons, signals.size(), last, r.severity(), r.severity(), r.severity(), open.get(0).get("id"));
            return open.get(0);
        }
        String id = "case_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        jdbc.update("""
                INSERT INTO case_file (id, tenant, type, severity, subject, msisdn, opened_at, updated_at, event_count, last_event, score, signals)
                VALUES (?,?,?,?,?,?,now(),now(),?,?,?,?::jsonb)
                ON CONFLICT (tenant, type, subject) WHERE status IN ('OPEN','INVESTIGATING') DO NOTHING""",
                id, tenant, r.leadType(), r.severity(), subject, msisdn, signals.size(), last, r.score(), reasons);
        return Map.of("id", id);
    }

    /**
     * Cases opened before scoring existed were one per event. Re-evaluate the untouched ones (open, nobody
     * assigned, no note) against the scoring and close those that do not reach the threshold, with the reason
     * written on the case. Runs once.
     */
    public Map<String, Object> rescoreLegacy(com.devicelens.intelligence.ch.ClickHouse ch) {
        // v2: scoring refined (summary patterns replace their parts, repeats count half); re-evaluates untouched open cases
        if (!jdbc.queryForList("SELECT name FROM case_job_done WHERE name='rescore-v2'", String.class).isEmpty()) {
            return Map.of("skipped", true);
        }
        CaseScoring.Config c = scoring;
        List<Map<String, Object>> legacy = jdbc.queryForList("SELECT id, tenant, subject, msisdn FROM case_file WHERE status='OPEN' "
                + "AND assignee IS NULL AND (note IS NULL OR note='') ORDER BY updated_at DESC");
        loadHistory(ch, c, legacy);
        int kept = 0;
        int merged = 0;
        int closed = 0;
        for (Map<String, Object> k : legacy) {
            String id = (String) k.get("id");
            if (!"OPEN".equals(jdbc.queryForObject("SELECT status FROM case_file WHERE id=?", String.class, id))) {
                continue;
            }
            Map<String, Object> hit = evaluate(c, (String) k.get("tenant"), (String) k.get("subject"), (String) k.get("msisdn"));
            if (hit != null && id.equals(hit.get("id"))) {
                kept++;
            } else if (hit != null) {
                jdbc.update("UPDATE case_file SET status='CLOSED', updated_at=now(), score=0, note=? WHERE id=?",
                        "Merged into case " + hit.get("id") + ": one case per subscriber now carries all of its signals.", id);
                merged++;
            } else {
                jdbc.update("UPDATE case_file SET status='CLOSED', updated_at=now(), score=0, note=? WHERE id=?",
                        "Closed automatically when risk scoring was introduced: the signals for this subject stay below "
                                + c.threshold() + " points within " + c.windowDays() + " days, so they are not worth an analyst's time on their own.", id);
                closed++;
            }
        }
        String detail = "kept " + kept + ", merged " + merged + ", closed " + closed;
        jdbc.update("INSERT INTO case_job_done (name, detail) VALUES ('rescore-v2', ?) ON CONFLICT DO NOTHING", detail);
        log.info("case rescoring: {} legacy open cases: {}", legacy.size(), detail);
        return Map.of("legacy", legacy.size(), "kept", kept, "merged", merged, "closed", closed);
    }

    /** Loads the recent signals of the given subjects from the event history, so rescoring sees what really happened. */
    private void loadHistory(com.devicelens.intelligence.ch.ClickHouse ch, CaseScoring.Config c, List<Map<String, Object>> cases) {
        String types = c.points().entrySet().stream().filter(e -> e.getValue() > 0).map(e -> com.devicelens.intelligence.ch.ClickHouse.lit(e.getKey()))
                .collect(java.util.stream.Collectors.joining(","));
        String deviceTypes = CaseScoring.DEVICE_KEYED.stream().map(com.devicelens.intelligence.ch.ClickHouse::lit).collect(java.util.stream.Collectors.joining(","));
        List<String> subjects = cases.stream().map(k -> (String) k.get("subject")).filter(x -> x != null && !x.isBlank()).distinct().toList();
        int days = c.windowDays() + 1;
        for (int i = 0; i < subjects.size(); i += 2000) {
            String in = subjects.subList(i, Math.min(subjects.size(), i + 2000)).stream().map(com.devicelens.intelligence.ch.ClickHouse::lit)
                    .collect(java.util.stream.Collectors.joining(","));
            List<Map<String, Object>> rows = ch.query("SELECT tenant, if(type IN (" + deviceTypes + "), imei14, imsi) AS subject, id, type, severity, "
                    + "toString(event_time) AS at, msisdn FROM events_by_subject WHERE shadow = 0 AND type IN (" + types + ") "
                    + "AND event_time >= now() - INTERVAL " + days + " DAY AND (imsi IN (" + in + ") OR imei14 IN (" + in + ")) "
                    + "LIMIT 1 BY tenant, id SETTINGS max_threads = 2");
            if (rows.isEmpty()) {
                continue;
            }
            jdbc.batchUpdate("INSERT INTO risk_signal (tenant, subject, event_id, type, severity, at, msisdn) VALUES (?,?,?,?,?,?::timestamptz,?) "
                    + "ON CONFLICT DO NOTHING", rows.stream().filter(r -> r.get("subject") != null && !String.valueOf(r.get("subject")).isBlank())
                    .map(r -> new Object[]{r.get("tenant"), r.get("subject"), r.get("id"), r.get("type"), r.get("severity"), r.get("at") + "Z", r.get("msisdn")})
                    .toList());
        }
    }

    /** Signals older than the longest window are no longer needed. */
    @org.springframework.scheduling.annotation.Scheduled(fixedDelay = 3_600_000, initialDelay = 900_000)
    public void pruneSignals() {
        jdbc.update("DELETE FROM risk_signal WHERE at < now() - INTERVAL '31 days'");
    }

    /** Seen-event ids are only needed for the Kafka replay horizon. */
    @org.springframework.scheduling.annotation.Scheduled(fixedDelay = 3_600_000, initialDelay = 600_000)
    public void forgetSeen() {
        jdbc.update("DELETE FROM case_event_seen WHERE seen_at < now() - INTERVAL '14 days'");
    }

    public Map<String, Object> page(String tenant, String status, String type, int page, int size) {
        return page(tenant, status, type, null, page, size);
    }

    public Map<String, Object> page(String tenant, String status, String type, String severity, int page, int size) {
        StringBuilder w = new StringBuilder("WHERE tenant=?");
        List<Object> a = new ArrayList<>(List.of(tenant));
        if (severity != null && !severity.isBlank()) {
            w.append(" AND severity=?");
            a.add(severity);
        }
        if (status != null && !status.isBlank()) {
            w.append(" AND status=?");
            a.add(status);
        }
        if (type != null && !type.isBlank()) {
            w.append(" AND type=?");
            a.add(type);
        }
        Long total = jdbc.queryForObject("SELECT count(*) FROM case_file " + w, Long.class, a.toArray());
        a.add(size);
        a.add((long) page * size);
        List<Map<String, Object>> items = jdbc.queryForList("SELECT id, type, severity, subject, msisdn, status, opened_at AS \"openedAt\", "
                + "updated_at AS \"updatedAt\", event_count AS \"eventCount\", last_event AS \"lastEvent\", assignee, note, score, signals::text AS signals FROM case_file " + w
                + " ORDER BY CASE status WHEN 'OPEN' THEN 0 WHEN 'INVESTIGATING' THEN 1 ELSE 2 END, updated_at DESC LIMIT ? OFFSET ?", a.toArray());
        return Map.of("items", items, "total", total == null ? 0 : total, "page", page, "size", size);
    }

    public Map<String, Object> get(String tenant, String id) {
        List<Map<String, Object>> r = jdbc.queryForList("SELECT id, type, severity, subject, msisdn, status, opened_at AS \"openedAt\", updated_at AS \"updatedAt\", "
                + "event_count AS \"eventCount\", last_event AS \"lastEvent\", assignee, note, score, signals::text AS signals FROM case_file WHERE tenant=? AND id=?", tenant, id);
        return r.isEmpty() ? null : r.get(0);
    }

    public Map<String, Object> patch(String tenant, String id, Map<String, Object> p) {
        if (p.containsKey("status")) {
            String s = String.valueOf(p.get("status"));
            if (!Set.of("OPEN", "INVESTIGATING", "CONFIRMED", "DISMISSED", "CLOSED").contains(s)) {
                throw new IllegalArgumentException("unknown status " + s);
            }
            jdbc.update("UPDATE case_file SET status=?, updated_at=now() WHERE tenant=? AND id=?", s, tenant, id);
        }
        if (p.containsKey("assignee")) {
            jdbc.update("UPDATE case_file SET assignee=?, updated_at=now() WHERE tenant=? AND id=?", p.get("assignee"), tenant, id);
        }
        if (p.containsKey("note")) {
            jdbc.update("UPDATE case_file SET note=?, updated_at=now() WHERE tenant=? AND id=?", p.get("note"), tenant, id);
        }
        return get(tenant, id);
    }

    /** Case-queue picture for the fraud desk: what is open, of which kind, how old, and how the queue moves. */
    public Map<String, Object> stats(String tenant) {
        Map<String, Object> out = new java.util.LinkedHashMap<>();
        out.put("byStatus", jdbc.queryForList("SELECT status AS k, count(*) AS v FROM case_file WHERE tenant=? GROUP BY status ORDER BY v DESC", tenant));
        out.put("openByType", jdbc.queryForList("SELECT type AS k, count(*) AS v FROM case_file WHERE tenant=? AND status IN ('OPEN','INVESTIGATING') "
                + "GROUP BY type ORDER BY v DESC", tenant));
        out.put("openBySeverity", jdbc.queryForList("SELECT severity AS k, count(*) AS v FROM case_file WHERE tenant=? AND status IN ('OPEN','INVESTIGATING') "
                + "GROUP BY severity ORDER BY v DESC", tenant));
        out.put("byDay", jdbc.queryForList("SELECT to_char(d, 'YYYY-MM-DD') AS d, "
                + "(SELECT count(*) FROM case_file WHERE tenant=? AND opened_at >= d AND opened_at < d + interval '1 day') AS opened, "
                + "(SELECT count(*) FROM case_file WHERE tenant=? AND status IN ('CONFIRMED','DISMISSED','CLOSED') AND updated_at >= d AND updated_at < d + interval '1 day') AS resolved "
                + "FROM generate_series(date_trunc('day', now()) - interval '13 days', date_trunc('day', now()), interval '1 day') d ORDER BY d", tenant, tenant));
        out.put("age", jdbc.queryForMap("SELECT count(*) FILTER (WHERE opened_at >= now() - interval '1 day') AS \"under1d\", "
                + "count(*) FILTER (WHERE opened_at < now() - interval '1 day' AND opened_at >= now() - interval '7 days') AS \"d1to7\", "
                + "count(*) FILTER (WHERE opened_at < now() - interval '7 days') AS \"over7d\", "
                + "count(*) FILTER (WHERE severity = 'CRITICAL') AS critical, count(*) FILTER (WHERE assignee IS NULL OR assignee = '') AS unassigned "
                + "FROM case_file WHERE tenant=? AND status IN ('OPEN','INVESTIGATING')", tenant));
        return out;
    }

    public long open(String tenant) {
        Long n = jdbc.queryForObject("SELECT count(*) FROM case_file WHERE tenant=? AND status IN ('OPEN','INVESTIGATING')", Long.class, tenant);
        return n == null ? 0 : n;
    }
}
