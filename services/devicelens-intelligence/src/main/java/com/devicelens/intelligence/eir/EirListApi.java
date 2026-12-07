package com.devicelens.intelligence.eir;

import com.devicelens.core.Topics;
import com.devicelens.intelligence.api.InsightsApi;
import com.devicelens.intelligence.ch.ClickHouse;
import com.devicelens.proto.v1.EirPolicyEntry;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Own EIR lists (white / grey / black by IMEI, TAC or IMEI range). Postgres is the record; every
 * change is mirrored to the compacted {@code dmc.eir.policy} topic that EIR Gateways load at start
 * and follow live. Expired entries are tombstoned by a sweeper.
 */
@RestController
@RequestMapping("/api/v1/eir")
public class EirListApi {

    public record EntryRequest(String kind, String value, String list, String reason, String expiresAt, String origin, String imsi) {
    }

    private final JdbcTemplate jdbc;
    private final KafkaTemplate<String, byte[]> kafka;
    private final ClickHouse ch;
    private final String tenant;
    private final org.springframework.transaction.support.TransactionTemplate tx;

    public EirListApi(JdbcTemplate jdbc, KafkaTemplate<String, byte[]> kafka, ClickHouse ch, @Value("${devicelens.tenant:lab}") String tenant,
                      org.springframework.transaction.support.TransactionTemplate tx) {
        this.tx = tx;
        this.jdbc = jdbc;
        this.kafka = kafka;
        this.ch = ch;
        this.tenant = tenant;
    }

    static String key(String tenant, String kind, String value) {
        return tenant + "|" + kind + "|" + value;
    }

    @GetMapping("/lists")
    public Map<String, Object> list(@RequestParam(required = false) String list, @RequestParam(required = false) String q,
                                    @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "50") int size,
                                    jakarta.servlet.http.HttpServletRequest req) {
        page = Math.max(0, page);
        size = Math.min(Math.max(size, 1), 500);
        StringBuilder w = new StringBuilder("WHERE tenant=?");
        List<Object> a = new ArrayList<>(List.of(tenant));
        if (list != null && !list.isBlank()) {
            w.append(" AND list=?");
            a.add(list);
        }
        if (q != null && !q.isBlank()) {
            w.append(" AND value LIKE ?");
            a.add(q.replaceAll("\\D", "") + "%");
        }
        Long total = jdbc.queryForObject("SELECT count(*) FROM eir_entry " + w, Long.class, a.toArray());
        a.add(Math.min(size, 500));
        a.add((long) page * size);
        List<Map<String, Object>> items = jdbc.queryForList("SELECT id::text AS id, kind, value, list, origin, reason, expires_at AS \"expiresAt\", "
                + "changed_by AS \"changedBy\", created_at AS \"createdAt\" FROM eir_entry " + w + " ORDER BY created_at DESC LIMIT ? OFFSET ?", a.toArray());
        Map<String, Object> counts = new LinkedHashMap<>();
        jdbc.query("SELECT list, count(*) FROM eir_entry WHERE tenant=? GROUP BY list", rs -> {
            counts.put(rs.getString(1), rs.getLong(2));
        }, tenant);
        Map<String, Object> out = new LinkedHashMap<>(Map.of("items", items, "total", total == null ? 0 : total, "page", page, "size", size, "counts", counts));
        out.put("_links", com.devicelens.core.Hal.pageLinks(req.getRequestURI(), req.getQueryString(), page, size, total == null ? 0 : total));
        return out;
    }

    @PostMapping("/lists")
    public Map<String, Object> add(@RequestHeader(value = "X-DeviceLens-Actor", required = false) String actor, @RequestBody EntryRequest r) {
        String kind = r.kind() == null ? "IMEI" : r.kind();
        if (!Set.of("IMEI", "TAC", "IMEI_RANGE").contains(kind) || !Set.of("WHITE", "GREY", "BLACK").contains(r.list())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "kind must be IMEI, TAC or IMEI_RANGE; list WHITE, GREY or BLACK");
        }
        String raw = r.value();
        if ("IMEI".equals(kind) && (raw == null || raw.isBlank()) && r.imsi() != null) {
            // "this subscriber's current device": resolved here, the console may only show a masked IMEI
            List<String> cur = jdbc.queryForList("SELECT imei14 FROM subscriber WHERE tenant=? AND imsi=? AND imei14 <> ''", String.class, tenant, r.imsi());
            if (cur.isEmpty()) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND, "no current device known for IMSI " + r.imsi());
            }
            raw = cur.get(0);
        }
        if (raw == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "value is required");
        }
        final String rawValue = raw;
        String value = switch (kind) {
            case "IMEI" -> {
                String d = rawValue.replaceAll("\\D", "");
                if (d.length() < 14) {
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "IMEI needs 14 or 15 digits");
                }
                yield d.substring(0, 14);
            }
            case "TAC" -> {
                String d = rawValue.replaceAll("\\D", "");
                if (d.length() != 8) {
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "TAC is 8 digits");
                }
                yield d;
            }
            default -> {
                String[] p = rawValue.split("-");
                if (p.length != 2 || !p[0].trim().matches("\\d{14}") || !p[1].trim().matches("\\d{14}") || p[0].trim().compareTo(p[1].trim()) > 0) {
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "range is from-to of 14-digit IMEI bodies");
                }
                yield p[0].trim() + "-" + p[1].trim();
            }
        };
        Timestamp exp;
        try {
            exp = r.expiresAt() == null || r.expiresAt().isBlank() ? null : Timestamp.from(Instant.parse(r.expiresAt()));
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "expiresAt must be an ISO-8601 instant");
        }
        String origin = r.origin() == null ? "OWN" : r.origin();
        if (!Set.of("OWN", "CEIR", "GSMA").contains(origin)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "origin must be OWN, CEIR or GSMA");
        }
        String by = actor == null ? "unknown" : actor;
        // Committed only once the EIR policy topic has acknowledged the entry: the UI never shows a list
        // entry the gateways do not enforce.
        tx.executeWithoutResult(st -> {
            jdbc.update("INSERT INTO eir_entry (tenant, kind, value, list, origin, reason, expires_at, changed_by) VALUES (?,?,?,?,?,?,?,?) "
                + "ON CONFLICT (tenant, kind, value) DO UPDATE SET list=EXCLUDED.list, origin=EXCLUDED.origin, reason=EXCLUDED.reason, "
                + "expires_at=EXCLUDED.expires_at, changed_by=EXCLUDED.changed_by, created_at=now()", tenant, kind, value, r.list(), origin, r.reason(), exp, by);
            publish(kind, value, r.list(), origin, r.reason(), exp, by);
        });
        return jdbc.queryForMap("SELECT id::text AS id, kind, value, list, origin, reason, expires_at AS \"expiresAt\" FROM eir_entry WHERE tenant=? AND kind=? AND value=?",
                tenant, kind, value);
    }

    @DeleteMapping("/lists/{id}")
    public Map<String, Object> remove(@PathVariable long id) {
        tx.executeWithoutResult(st -> {
            List<Map<String, Object>> r = jdbc.queryForList("DELETE FROM eir_entry WHERE tenant=? AND id=? RETURNING kind, value", tenant, id);
            if (r.isEmpty()) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND, "no entry " + id);
            }
            send(key(tenant, (String) r.get(0).get("kind"), (String) r.get(0).get("value")), null);
        });
        return Map.of("deleted", id);
    }

    void send(String key, byte[] value) {
        try {
            kafka.send(new ProducerRecord<>(Topics.EIR_POLICY.name(), key, value)).get(10, java.util.concurrent.TimeUnit.SECONDS);
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "EIR policy topic did not acknowledge; nothing was changed");
        }
    }

    void publish(String kind, String value, String list, String origin, String reason, Timestamp exp, String by) {
        EirPolicyEntry e = EirPolicyEntry.newBuilder().setTenant(tenant).setKind(EirPolicyEntry.Kind.valueOf(kind)).setValue(value)
                .setList(EirPolicyEntry.ListType.valueOf(list)).setOrigin(EirPolicyEntry.Origin.valueOf(origin))
                .setReason(reason == null ? "" : reason).setExpiresAtMs(exp == null ? 0 : exp.getTime())
                .setVersion(System.currentTimeMillis()).setChangedBy(by).build();
        send(key(tenant, kind, value), e.toByteArray());
    }

    /** Re-publishes everything (operator action after a topic loss; also used at lab bootstrap). */
    @PostMapping("/lists/republish")
    public Map<String, Object> republish() {
        int[] n = {0};
        jdbc.query("SELECT kind, value, list, origin, reason, expires_at, changed_by FROM eir_entry WHERE tenant=?", rs -> {
            publish(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5), rs.getTimestamp(6), rs.getString(7));
            n[0]++;
        }, tenant);
        return Map.of("published", n[0]);
    }

    @Scheduled(fixedDelay = 60_000)
    public void expire() {
        for (Map<String, Object> r : jdbc.queryForList("SELECT id, kind, value FROM eir_entry WHERE tenant=? AND expires_at IS NOT NULL AND expires_at < now()", tenant)) {
            try {
                // delete only if still expired (not renewed meanwhile), then tombstone what was deleted
                if (jdbc.update("DELETE FROM eir_entry WHERE id=? AND expires_at IS NOT NULL AND expires_at < now()", r.get("id")) == 0) {
                    continue;
                }
                send(key(tenant, (String) r.get("kind"), (String) r.get("value")), null);
            } catch (ResponseStatusException e) {
                return;   // broker unavailable: retry on the next sweep (gateways also ignore expired entries)
            }
        }
    }

    /** EIR Gateways report through dmc.collector.stats (adapter "eir"). */
    @GetMapping("/status")
    public Map<String, Object> status() {
        List<Map<String, Object>> sites = new ArrayList<>();
        try {
            for (Map<String, Object> r : ch.query("SELECT site, collector_id, any(link) AS mode, sum(received) / greatest(1, dateDiff('second', min(window_start), max(window_start)) + 10) AS aps, "
                    + "max(p99_answer_ms) AS p99, sum(eir_white) AS white, sum(eir_grey) AS grey, sum(eir_black) AS black, max(window_start) AS last "
                    + "FROM collector_stats WHERE adapter = 'eir' AND window_start >= now() - INTERVAL 5 MINUTE GROUP BY site, collector_id ORDER BY site")) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("site", r.get("site"));
                m.put("role", r.get("collector_id"));
                m.put("mode", r.get("mode"));
                Object aps = r.get("aps");
                m.put("answersPerSec", aps instanceof Number x ? Math.round(x.doubleValue() * 10) / 10.0 : 0);
                m.put("p99Ms", r.get("p99"));
                m.put("white", InsightsApi.n(r, "white"));
                m.put("grey", InsightsApi.n(r, "grey"));
                m.put("black", InsightsApi.n(r, "black"));
                m.put("failOpen", String.valueOf(r.get("mode")).contains("fail-open"));
                m.put("lastReport", r.get("last"));
                sites.add(m);
            }
        } catch (RuntimeException ignored) {
            // no EIR reports yet
        }
        return Map.of("sites", sites);
    }
}
