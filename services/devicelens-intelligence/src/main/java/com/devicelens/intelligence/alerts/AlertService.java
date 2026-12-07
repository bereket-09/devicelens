package com.devicelens.intelligence.alerts;

import com.devicelens.intelligence.ch.ClickHouse;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Evaluates alert rules every minute: a rule breaching its threshold opens an incident (one open
 * incident per rule), a recovered rule resolves it. Opening and resolving are sent to the rule's
 * webhook (signed), at most once per cooldown. Ships with sensible defaults on first start.
 */
@Service
public class AlertService {

    private static final Logger log = LoggerFactory.getLogger(AlertService.class);

    private final JdbcTemplate jdbc;
    private final ClickHouse ch;
    private final ObjectMapper json;
    private final MeterRegistry registry;
    private final String tenant;
    private final byte[] secret;
    @Value("${devicelens.allow-private-webhooks:false}")
    private boolean allowPrivateWebhooks;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    public AlertService(JdbcTemplate jdbc, ClickHouse ch, ObjectMapper json, MeterRegistry registry, @Value("${devicelens.tenant:lab}") String tenant,
                        @Value("${devicelens.alerts.webhook-secret:lab-alert-secret}") String secret,
                        @Value("${devicelens.allow-default-secrets:false}") boolean allowDefaults) {
        this.jdbc = jdbc;
        this.ch = ch;
        this.json = json;
        this.registry = registry;
        this.tenant = tenant;
        this.secret = com.devicelens.core.Secrets.require("devicelens.alerts.webhook-secret", secret, allowDefaults).getBytes(StandardCharsets.UTF_8);
        registry.gauge("devicelens_alert_incidents_open", this, a -> {
            try {
                Long n = jdbc.queryForObject("SELECT count(*) FROM alert_incident WHERE tenant=? AND status <> 'RESOLVED'", Long.class, tenant);
                return n == null ? 0 : n;
            } catch (Exception e) {
                return -1;
            }
        });
    }

    /** Default rules: the NOC and fraud desk basics. Seeded once, editable afterwards. */
    @EventListener(ApplicationReadyEvent.class)
    public void seedDefaults() {
        Long n = jdbc.queryForObject("SELECT count(*) FROM alert_rule WHERE tenant=?", Long.class, tenant);
        if (n != null && n > 0) {
            return;
        }
        Object[][] d = {
                {"SIM box activity", "events_by_type", "SIM_BOX_SUSPECT", "ABOVE", 5, 60, "CRITICAL"},
                {"SIM swap surge", "events_by_type", "SIM_SWAP", "ABOVE", 200, 60, "HIGH"},
                {"IoT SIMs in handsets", "events_by_type", "IOT_SIM_IN_HANDSET", "ABOVE", 10, 60, "HIGH"},
                {"Fraud events spike", "fraud_events", null, "ABOVE", 500, 60, "HIGH"},
                {"Ingest stopped", "observations_per_s", null, "BELOW", 1, 10, "CRITICAL"},
                {"Number completeness dropped", "msisdn_completeness", null, "BELOW", 0.5, 30, "MEDIUM"},
                {"IMEI completeness dropped", "imei_completeness", null, "BELOW", 0.5, 30, "MEDIUM"},
                {"EIR failing open", "eir_fail_open_share", null, "ABOVE", 0.01, 10, "CRITICAL"},
                {"Decode errors", "collector_errors", null, "ABOVE", 100, 10, "MEDIUM"},
                {"Fraud case backlog", "open_cases", null, "ABOVE", 5000, 60, "MEDIUM"},
                {"Unknown devices rising", "unknown_device_share", null, "ABOVE", 0.05, 1440, "LOW"},
        };
        for (Object[] r : d) {
            jdbc.update("INSERT INTO alert_rule (id, tenant, name, metric, arg, comparator, threshold, window_min, severity, created_by) VALUES (?,?,?,?,?,?,?,?,?, 'built-in')",
                    "alr_" + UUID.randomUUID().toString().replace("-", "").substring(0, 10), tenant, r[0], r[1], r[2], r[3], ((Number) r[4]).doubleValue(), r[5], r[6]);
        }
        log.info("seeded {} default alert rules", d.length);
    }

    public Double measure(String metric, String arg, int windowMin) {
        AlertMetrics.Metric m = AlertMetrics.ALL.get(metric);
        if (m == null) {
            throw new IllegalArgumentException("unknown metric " + metric);
        }
        if (arg != null && !arg.matches("[A-Za-z0-9_.:-]{1,64}")) {
            throw new IllegalArgumentException("invalid argument " + arg);
        }
        if ("postgres".equals(m.source())) {
            return jdbc.queryForObject(m.sql(), Double.class, tenant);
        }
        List<Map<String, Object>> r = ch.query(m.render(tenant, windowMin, arg));
        if (r.isEmpty() || r.get(0).isEmpty()) {
            return null;
        }
        Object v = r.get(0).values().iterator().next();
        return v instanceof Number n ? n.doubleValue() : v == null ? null : Double.valueOf(String.valueOf(v));
    }

    @Scheduled(fixedDelay = 60_000, initialDelay = 30_000)
    public void evaluate() {
        for (Map<String, Object> r : jdbc.queryForList("SELECT * FROM alert_rule WHERE tenant=? AND enabled", tenant)) {
            String id = String.valueOf(r.get("id"));
            Double v;
            try {
                v = measure(String.valueOf(r.get("metric")), (String) r.get("arg"), ((Number) r.get("window_min")).intValue());
            } catch (Exception e) {
                log.debug("alert {} not evaluated: {}", id, e.getMessage());
                continue;
            }
            if (v == null || v.isNaN()) {
                continue;
            }
            double th = ((Number) r.get("threshold")).doubleValue();
            boolean breach = "ABOVE".equals(r.get("comparator")) ? v > th : v < th;
            jdbc.update("UPDATE alert_rule SET last_value=?, last_eval=now() WHERE id=?", v, id);
            List<Map<String, Object>> open = jdbc.queryForList("SELECT id, peak_value FROM alert_incident WHERE rule_id=? AND status IN ('OPEN','ACKNOWLEDGED')", id);
            if (breach && open.isEmpty()) {
                String inc = "inc_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
                int created = jdbc.update("INSERT INTO alert_incident (id, tenant, rule_id, peak_value, last_value) VALUES (?,?,?,?,?) ON CONFLICT DO NOTHING",
                        inc, tenant, id, v, v);
                if (created == 1) {   // only the evaluation that opened it notifies (no duplicates across instances)
                    registry.counter("devicelens_alert_incidents_opened_total", "severity", String.valueOf(r.get("severity"))).increment();
                    if (notify(r, "OPENED", inc, v)) {
                        jdbc.update("UPDATE alert_incident SET notified_open=true WHERE id=?", inc);
                    }
                }
            } else if (breach) {
                jdbc.update("UPDATE alert_incident SET last_value=?, peak_value=CASE WHEN ? = 'ABOVE' THEN greatest(peak_value, ?) ELSE least(peak_value, ?) END WHERE id=?",
                        v, r.get("comparator"), v, v, open.get(0).get("id"));
            } else if (!open.isEmpty()) {
                if (jdbc.update("UPDATE alert_incident SET status='RESOLVED', resolved_at=now(), last_value=? WHERE id=? AND status <> 'RESOLVED'", v,
                        open.get(0).get("id")) == 1 && notify(r, "RESOLVED", String.valueOf(open.get(0).get("id")), v)) {
                    jdbc.update("UPDATE alert_incident SET notified_resolve=true WHERE id=?", open.get(0).get("id"));
                }
            }
        }
        retryNotifications();
    }

    /** Notifications the receiver did not acknowledge are retried every minute (for a day). */
    void retryNotifications() {
        for (Map<String, Object> i : jdbc.queryForList("SELECT i.id, i.status, i.last_value, i.notified_open, i.notified_resolve, r.* FROM alert_incident i "
                + "JOIN alert_rule r ON r.id = i.rule_id WHERE i.tenant=? AND r.webhook_url IS NOT NULL AND i.opened_at > now() - INTERVAL '1 day' "
                + "AND (NOT i.notified_open OR (i.status = 'RESOLVED' AND NOT i.notified_resolve))", tenant)) {
            double v = i.get("last_value") instanceof Number n ? n.doubleValue() : 0;
            if (!Boolean.TRUE.equals(i.get("notified_open")) && notify(i, "OPENED", String.valueOf(i.get("id")), v)) {
                jdbc.update("UPDATE alert_incident SET notified_open=true WHERE id=?", i.get("id"));
            }
            if ("RESOLVED".equals(i.get("status")) && !Boolean.TRUE.equals(i.get("notified_resolve")) && notify(i, "RESOLVED", String.valueOf(i.get("id")), v)) {
                jdbc.update("UPDATE alert_incident SET notified_resolve=true WHERE id=?", i.get("id"));
            }
        }
    }

    /** Sends one notification; true only when the receiver acknowledged it (2xx) or there is no webhook. */
    boolean notify(Map<String, Object> rule, String what, String incident, double value) {
        Object url = rule.get("webhook_url");
        if (url == null || String.valueOf(url).isBlank()) {
            return true;
        }
        try {
            com.devicelens.core.UrlGuard.check(String.valueOf(url), allowPrivateWebhooks);
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("event", what);
            body.put("incident", incident);
            body.put("rule", rule.get("name"));
            body.put("severity", rule.get("severity"));
            body.put("metric", rule.get("metric"));
            body.put("arg", rule.get("arg"));
            body.put("value", value);
            body.put("threshold", rule.get("threshold"));
            body.put("comparator", rule.get("comparator"));
            body.put("tenant", tenant);
            byte[] b = json.writeValueAsBytes(body);
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret, "HmacSHA256"));
            HttpResponse<Void> r = http.send(HttpRequest.newBuilder(URI.create(String.valueOf(url))).timeout(Duration.ofSeconds(10))
                    .header("Content-Type", "application/json").header("X-DeviceLens-Delivery", incident + "-" + what)
                    .header("X-DeviceLens-Signature", "sha256=" + HexFormat.of().formatHex(mac.doFinal(b))).POST(HttpRequest.BodyPublishers.ofByteArray(b)).build(),
                    HttpResponse.BodyHandlers.discarding());
            if (r.statusCode() / 100 != 2) {
                log.warn("alert webhook for {} answered {}", rule.get("name"), r.statusCode());
                return false;
            }
            return true;
        } catch (Exception e) {
            log.warn("alert webhook for {} failed: {}", rule.get("name"), e.getMessage());
            return false;
        }
    }

    // --------------------------------------------------------------------------------------- API

    public List<Map<String, Object>> rules() {
        return jdbc.queryForList("SELECT id, name, metric, arg, comparator, threshold, window_min AS \"windowMin\", severity, webhook_url AS \"webhookUrl\", "
                + "cooldown_min AS \"cooldownMin\", enabled, last_value AS \"lastValue\", last_eval AS \"lastEval\", created_by AS \"createdBy\" FROM alert_rule "
                + "WHERE tenant=? ORDER BY CASE severity WHEN 'CRITICAL' THEN 0 WHEN 'HIGH' THEN 1 WHEN 'MEDIUM' THEN 2 ELSE 3 END, name", tenant);
    }

    public Map<String, Object> saveRule(String id, Map<String, Object> b, String actor) {
        String metric = String.valueOf(b.get("metric"));
        if (!AlertMetrics.ALL.containsKey(metric)) {
            throw new IllegalArgumentException("unknown metric " + metric);
        }
        String cmp = String.valueOf(b.getOrDefault("comparator", "ABOVE"));
        String sev = String.valueOf(b.getOrDefault("severity", "HIGH"));
        if (!Set.of("ABOVE", "BELOW").contains(cmp) || !Set.of("LOW", "MEDIUM", "HIGH", "CRITICAL").contains(sev)) {
            throw new IllegalArgumentException("comparator ABOVE|BELOW, severity LOW|MEDIUM|HIGH|CRITICAL");
        }
        if (b.get("webhookUrl") != null && !String.valueOf(b.get("webhookUrl")).isBlank()) {
            com.devicelens.core.UrlGuard.check(String.valueOf(b.get("webhookUrl")), allowPrivateWebhooks);
        }
        String arg = b.get("arg") == null || String.valueOf(b.get("arg")).isBlank() ? null : String.valueOf(b.get("arg"));
        measure(metric, arg, 1);   // validates the argument
        String rid = id == null ? "alr_" + UUID.randomUUID().toString().replace("-", "").substring(0, 10) : id;
        jdbc.update("""
                INSERT INTO alert_rule (id, tenant, name, metric, arg, comparator, threshold, window_min, severity, webhook_url, cooldown_min, enabled, created_by)
                VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?)
                ON CONFLICT (id) DO UPDATE SET name=EXCLUDED.name, metric=EXCLUDED.metric, arg=EXCLUDED.arg, comparator=EXCLUDED.comparator,
                  threshold=EXCLUDED.threshold, window_min=EXCLUDED.window_min, severity=EXCLUDED.severity, webhook_url=EXCLUDED.webhook_url,
                  cooldown_min=EXCLUDED.cooldown_min, enabled=EXCLUDED.enabled
                """, rid, tenant, String.valueOf(b.getOrDefault("name", metric)), metric, arg, cmp, ((Number) b.getOrDefault("threshold", 0)).doubleValue(),
                ((Number) b.getOrDefault("windowMin", 60)).intValue(), sev, b.get("webhookUrl"), ((Number) b.getOrDefault("cooldownMin", 30)).intValue(),
                !Boolean.FALSE.equals(b.get("enabled")), actor);
        return rules().stream().filter(r -> rid.equals(r.get("id"))).findFirst().orElseThrow();
    }

    public void deleteRule(String id) {
        jdbc.update("DELETE FROM alert_rule WHERE tenant=? AND id=?", tenant, id);
    }

    public List<Map<String, Object>> incidents(String status, int limit) {
        return incidents(status, limit, 0);
    }

    static String statusFilter(String status) {
        return status == null || status.isBlank() ? "" : " AND i.status = '" + (Set.of("OPEN", "ACKNOWLEDGED", "RESOLVED").contains(status) ? status : "OPEN") + "'";
    }

    public long countIncidents(String status) {
        Long n = jdbc.queryForObject("SELECT count(*) FROM alert_incident i WHERE i.tenant=?" + statusFilter(status), Long.class, tenant);
        return n == null ? 0 : n;
    }

    public List<Map<String, Object>> incidents(String status, int limit, long offset) {
        String w = statusFilter(status);
        return jdbc.queryForList("SELECT i.id, i.status, i.opened_at AS \"openedAt\", i.resolved_at AS \"resolvedAt\", i.peak_value AS \"peakValue\", "
                + "i.last_value AS \"lastValue\", i.ack_by AS \"ackBy\", i.note, r.id AS \"ruleId\", r.name AS \"rule\", r.severity, r.metric, r.arg, r.comparator, "
                + "r.threshold FROM alert_incident i JOIN alert_rule r ON r.id = i.rule_id WHERE i.tenant=?" + w + " ORDER BY i.opened_at DESC LIMIT ? OFFSET ?", tenant, limit, offset);
    }

    public Map<String, Object> ack(String id, String actor, String note) {
        jdbc.update("UPDATE alert_incident SET status='ACKNOWLEDGED', ack_by=?, note=coalesce(?, note) WHERE tenant=? AND id=? AND status='OPEN'", actor, note, tenant, id);
        return Map.of("id", id, "status", "ACKNOWLEDGED");
    }
}
