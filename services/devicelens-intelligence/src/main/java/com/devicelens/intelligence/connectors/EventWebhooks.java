package com.devicelens.intelligence.connectors;

import com.devicelens.intelligence.api.Views;
import com.devicelens.intelligence.ingest.StreamIngest;
import com.devicelens.proto.v1.DeviceEvent;
import com.devicelens.proto.v1.Severity;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.MeterRegistry;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Event webhooks: partners subscribe to event types and receive them as signed JSON within seconds.
 * Events go through a Postgres outbox (survives restarts), are delivered in batches of up to 100 per
 * subscription, retried with exponential backoff (max 12 attempts, ~6 h) and then dropped and counted.
 * IMEIs are only included when the subscription is allowed to see them.
 */
@RestController
@RequestMapping("/api/v1/connectors/event-webhooks")
public class EventWebhooks {

    private static final Logger log = LoggerFactory.getLogger(EventWebhooks.class);
    static final int MAX_ATTEMPTS = 12;

    record Sub(String id, String url, String secret, Set<String> types, int minSeverity, boolean includeImei) {
    }

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final MeterRegistry registry;
    private final String tenant;
    @Value("${devicelens.allow-private-webhooks:false}")
    private boolean allowPrivateWebhooks;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    private volatile List<Sub> subs = List.of();
    private volatile long subsLoadedAt;
    private final Map<String, Boolean> sending = new ConcurrentHashMap<>();

    public EventWebhooks(JdbcTemplate jdbc, ObjectMapper json, MeterRegistry registry, @Value("${devicelens.tenant:lab}") String tenant) {
        this.jdbc = jdbc;
        this.json = json;
        this.registry = registry;
        this.tenant = tenant;
    }

    List<Sub> subs() {
        if (System.currentTimeMillis() - subsLoadedAt > 10_000) {
            List<Sub> out = new ArrayList<>();
            jdbc.query("SELECT id, url, secret, event_types, min_severity, include_imei FROM event_subscription WHERE tenant=? AND enabled", rs -> {
                try {   // one malformed row must never stop delivery for the others
                    out.add(new Sub(rs.getString(1), rs.getString(2), rs.getString(3), new java.util.HashSet<>(Arrays.asList((String[]) rs.getArray(4).getArray())),
                            Severity.valueOf(rs.getString(5)).getNumber(), rs.getBoolean(6)));
                } catch (Exception e) {
                    log.warn("skipping malformed event subscription {}: {}", rs.getString(1), e.getMessage());
                }
            }, tenant);
            subs = out;
            subsLoadedAt = System.currentTimeMillis();
        }
        return subs;
    }

    @KafkaListener(topics = "${devicelens.topics.events:dmc.events}", groupId = "devicelens-intelligence-webhooks", batch = "true")
    public void onEvents(List<ConsumerRecord<String, byte[]>> records) throws Exception {
        List<Sub> active = subs();
        if (active.isEmpty()) {
            return;
        }
        List<Object[]> rows = new ArrayList<>();
        for (ConsumerRecord<String, byte[]> r : records) {
            if (r.value() == null) {
                continue;
            }
            DeviceEvent e;
            try {
                e = DeviceEvent.parseFrom(r.value());
            } catch (Exception ex) {
                continue;
            }
            if (e.getShadow()) {
                continue;
            }
            for (Sub s : active) {
                if ((s.types().contains(e.getType().name()) || s.types().contains("*")) && e.getSeverity().getNumber() >= s.minSeverity()) {
                    Map<String, Object> v = new LinkedHashMap<>(Views.event(StreamIngest.eventRow(e)));
                    if (!s.includeImei()) {
                        v.remove("imei");
                        if (v.get("details") instanceof Map<?, ?> det && det.containsKey("raw")) {
                            Map<String, Object> d2 = new LinkedHashMap<>();
                            det.forEach((k, x) -> {
                                if (!"raw".equals(k)) {
                                    d2.put(String.valueOf(k), x);
                                }
                            });
                            v.put("details", d2);
                        }
                        if (v.get("previous") instanceof Map<?, ?> prev) {
                            Map<String, Object> p = new LinkedHashMap<>();
                            prev.forEach((k, x) -> {
                                if (!"imei".equals(k)) {
                                    p.put(String.valueOf(k), x);
                                }
                            });
                            v.put("previous", p);
                        }
                    }
                    rows.add(new Object[]{s.id(), json.writeValueAsString(v)});
                }
            }
        }
        if (!rows.isEmpty()) {
            jdbc.batchUpdate("INSERT INTO event_outbox (subscription, payload) VALUES (?, ?::jsonb)", rows);
        }
    }

    @Scheduled(fixedDelay = 2000)
    public void deliver() {
        for (Sub s : subs()) {
            if (sending.putIfAbsent(s.id(), true) != null) {
                continue;
            }
            try {
                deliverOne(s);
            } finally {
                sending.remove(s.id());
            }
        }
    }

    void deliverOne(Sub s) {
        // Claim with a lease: another instance skips these rows; a crash releases them after 60 s.
        List<Map<String, Object>> due = new ArrayList<>(jdbc.queryForList("UPDATE event_outbox SET next_at = now() + INTERVAL '60 seconds' WHERE id IN ("
                + "SELECT id FROM event_outbox WHERE subscription=? AND next_at <= now() ORDER BY id LIMIT 100 FOR UPDATE SKIP LOCKED) "
                + "RETURNING id, payload::text AS payload", s.id()));
        if (due.isEmpty()) {
            return;
        }
        due.sort(java.util.Comparator.comparingLong(d -> ((Number) d.get("id")).longValue()));
        StringBuilder body = new StringBuilder("{\"events\":[");
        for (int i = 0; i < due.size(); i++) {
            body.append(i == 0 ? "" : ",").append(due.get(i).get("payload"));
        }
        body.append("]}");
        byte[] b = body.toString().getBytes(StandardCharsets.UTF_8);
        Long[] ids = due.stream().map(d -> ((Number) d.get("id")).longValue()).toArray(Long[]::new);
        // stable across retries of the same rows, so a partner can de-duplicate (each event also has a stable id)
        String deliveryId = s.id() + "-" + ids[0] + "-" + ids[ids.length - 1];
        int status;
        String error = null;
        try {
            com.devicelens.core.UrlGuard.check(s.url(), allowPrivateWebhooks);   // re-checked at send time (DNS may have changed)
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(s.secret().getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            HttpResponse<Void> r = http.send(HttpRequest.newBuilder(URI.create(s.url())).timeout(Duration.ofSeconds(10)).header("Content-Type", "application/json")
                    .header("X-DeviceLens-Signature", "sha256=" + HexFormat.of().formatHex(mac.doFinal(b))).header("X-DeviceLens-Delivery", deliveryId)
                    .POST(HttpRequest.BodyPublishers.ofByteArray(b)).build(), HttpResponse.BodyHandlers.discarding());
            status = r.statusCode();
        } catch (Exception e) {
            status = 0;
            error = e.getClass().getSimpleName() + ": " + e.getMessage();
        }
        if (status / 100 == 2) {
            jdbc.update("DELETE FROM event_outbox WHERE id = ANY(?)", (Object) ids);
            jdbc.update("UPDATE event_subscription SET delivered = delivered + ?, last_status=?, last_delivery=now(), last_error=NULL WHERE id=?", due.size(), status, s.id());
            registry.counter("devicelens_event_webhook_delivered_total", "subscription", s.id()).increment(due.size());
        } else {
            // per-row attempts and backoff: fresh events are never dropped because old ones were
            jdbc.update("UPDATE event_outbox SET attempts = attempts + 1, next_at = now() + make_interval(secs => least(3600, 5 * power(2, attempts + 1))) "
                    + "WHERE id = ANY(?)", (Object) ids);
            int dropped = jdbc.queryForList("DELETE FROM event_outbox WHERE id = ANY(?) AND attempts >= ? RETURNING id", (Object) ids, MAX_ATTEMPTS).size();
            if (dropped > 0) {
                jdbc.update("UPDATE event_subscription SET failed = failed + ? WHERE id=?", dropped, s.id());
                registry.counter("devicelens_event_webhook_dropped_total", "subscription", s.id()).increment(dropped);
            }
            jdbc.update("UPDATE event_subscription SET last_status=?, last_error=? WHERE id=?", status, error == null ? "HTTP " + status : error, s.id());
            log.debug("webhook {} failed ({})", s.id(), status);
        }
    }

    // ------------------------------------------------------------------------------------- admin

    @GetMapping
    public List<Map<String, Object>> list() {
        return jdbc.queryForList("SELECT id, name, url, event_types::text[] AS \"eventTypes\", min_severity AS \"minSeverity\", include_imei AS \"includeImei\", enabled, "
                + "delivered, failed, last_status AS \"lastStatus\", last_delivery AS \"lastDelivery\", last_error AS \"lastError\", created_at AS \"createdAt\", "
                + "(SELECT count(*) FROM event_outbox o WHERE o.subscription = s.id) AS pending FROM event_subscription s WHERE tenant=? ORDER BY created_at", tenant)
                .stream().map(r -> {
                    Map<String, Object> m = new LinkedHashMap<>(r);
                    try {
                        m.put("eventTypes", Arrays.asList((String[]) ((java.sql.Array) r.get("eventTypes")).getArray()));
                    } catch (Exception e) {
                        m.put("eventTypes", List.of());
                    }
                    return m;
                }).toList();
    }

    @SuppressWarnings("unchecked")
    @PostMapping
    public Map<String, Object> create(@RequestBody Map<String, Object> b, @RequestHeader(value = "X-DeviceLens-Actor", required = false) String actor) {
        String url = String.valueOf(b.get("url"));
        try {
            com.devicelens.core.UrlGuard.check(url, allowPrivateWebhooks);
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage());
        }
        List<String> types = new ArrayList<>(new java.util.LinkedHashSet<>((List<String>) b.getOrDefault("eventTypes", List.of("SIM_SWAP"))));
        if (types.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "eventTypes must not be empty");
        }
        for (String t : types) {
            if (!"*".equals(t)) {
                try {
                    com.devicelens.proto.v1.EventType.valueOf(t);
                } catch (IllegalArgumentException e) {
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "unknown event type " + t);
                }
            }
        }
        String sev = String.valueOf(b.getOrDefault("minSeverity", "INFO"));
        if (!List.of("INFO", "LOW", "MEDIUM", "HIGH", "CRITICAL").contains(sev)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "minSeverity must be INFO, LOW, MEDIUM, HIGH or CRITICAL");
        }
        byte[] raw = new byte[24];
        new SecureRandom().nextBytes(raw);
        String secret = HexFormat.of().formatHex(raw);
        String id = "whk_" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);
        jdbc.update("INSERT INTO event_subscription (id, tenant, name, url, secret, event_types, min_severity, include_imei, created_by) VALUES (?,?,?,?,?,?,?,?,?)", ps -> {
            ps.setString(1, id);
            ps.setString(2, tenant);
            ps.setString(3, String.valueOf(b.getOrDefault("name", "webhook")));
            ps.setString(4, url);
            ps.setString(5, secret);
            ps.setArray(6, ps.getConnection().createArrayOf("text", types.toArray()));
            ps.setString(7, sev);
            ps.setBoolean(8, Boolean.TRUE.equals(b.get("includeImei")));
            ps.setString(9, actor);
        });
        subsLoadedAt = 0;
        return Map.of("id", id, "secret", secret, "note", "Shown once: the receiver verifies X-DeviceLens-Signature (HMAC-SHA256 of the body) with it.");
    }

    @DeleteMapping("/{id}")
    public Map<String, Object> delete(@PathVariable String id) {
        jdbc.update("DELETE FROM event_subscription WHERE tenant=? AND id=?", tenant, id);
        subsLoadedAt = 0;
        return Map.of("deleted", id);
    }
}
