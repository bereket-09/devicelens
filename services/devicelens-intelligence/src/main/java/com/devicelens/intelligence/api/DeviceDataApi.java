package com.devicelens.intelligence.api;

import com.devicelens.intelligence.catalog.CatalogService;
import com.devicelens.intelligence.ch.ClickHouse;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import static com.devicelens.intelligence.ch.ClickHouse.lit;

/**
 * Device Data API (CONTRACTS.md §4) for connectors such as NAP (CAMARA SIM Swap, Device Swap)
 * and banks. API-key clients with scopes and a per-client rate cap. Unknown numbers answer 200 with
 * {@code known: false} and nulls, never a false "no change".
 */
@RestController
public class DeviceDataApi {

    record Client(String id, List<String> scopes, int ratePerSecond) {
    }

    private final JdbcTemplate jdbc;
    private final ClickHouse ch;
    private final CatalogService catalog;
    private final MeterRegistry registry;
    private final String tenant;
    private final String labKey;
    private final Map<String, long[]> buckets = new ConcurrentHashMap<>();

    public DeviceDataApi(JdbcTemplate jdbc, ClickHouse ch, CatalogService catalog, MeterRegistry registry,
                         @Value("${devicelens.tenant:lab}") String tenant, @Value("${devicelens.device-data.lab-key:}") String labKey) {
        this.jdbc = jdbc;
        this.ch = ch;
        this.catalog = catalog;
        this.registry = registry;
        this.tenant = tenant;
        this.labKey = labKey;
    }

    static String sha(String s) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    Client auth(String key, String scope) {
        if (key == null || key.isBlank()) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "X-Api-Key required");
        }
        Client c;
        if (!labKey.isBlank() && labKey.equals(key)) {
            c = new Client("lab", List.of("sim-change", "device-change", "recycling", "device", "device:imei"), 1000);
        } else {
            List<Client> r = jdbc.query("SELECT id, scopes, rate_per_s FROM api_client WHERE key_hash=? AND enabled", (rs, i) ->
                    new Client(rs.getString(1), Arrays.asList((String[]) rs.getArray(2).getArray()), rs.getInt(3)), sha(key));
            if (r.isEmpty()) {
                throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "unknown API key");
            }
            c = r.get(0);
        }
        if (!c.scopes().contains(scope)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "scope " + scope + " not granted");
        }
        long sec = System.currentTimeMillis() / 1000;
        long[] b = buckets.computeIfAbsent(c.id(), k -> new long[2]);
        synchronized (b) {
            if (b[0] != sec) {
                b[0] = sec;
                b[1] = 0;
            }
            if (++b[1] > c.ratePerSecond()) {
                throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "rate limit " + c.ratePerSecond() + "/s");
            }
        }
        registry.counter("device_data_api_requests_total", "client", c.id(), "scope", scope).increment();
        return c;
    }

    static String msisdn(String m) {
        String d = m == null ? "" : m.replaceAll("\\D", "");
        if (d.length() < 6) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "msisdn must be digits in international format");
        }
        return d;
    }

    Map<String, Object> sub(String msisdn) {
        List<Map<String, Object>> r = jdbc.queryForList("SELECT imsi, imei14, tac, device_since, msisdn_since, first_seen FROM subscriber WHERE tenant=? AND msisdn=? "
                + "ORDER BY last_seen DESC LIMIT 1", tenant, msisdn);
        return r.isEmpty() ? null : r.get(0);
    }

    /**
     * Latest event of the given types for a number. An analytics outage is an error (503), never "no
     * event": a bank must not read "no SIM swap" because the store did not answer.
     */
    Map<String, Object> lastEvent(String msisdn, String types, Long sinceMs) {
        List<Map<String, Object>> r;
        try {
            r = ch.query("SELECT type, event_time, confidence, adapter, time_window FROM (SELECT type, event_time, confidence, adapter, "
                    + "details['windowStart'] AS time_window FROM events FINAL WHERE tenant=" + lit(tenant) + " AND msisdn=" + lit(msisdn) + " AND type IN (" + types + ")"
                    + (sinceMs == null ? "" : " AND event_time >= toDateTime64(" + sinceMs / 1000.0 + ", 3)") + " AND shadow = 0) ORDER BY event_time DESC LIMIT 1");
        } catch (RuntimeException e) {
            registry.counter("device_data_api_unavailable_total").increment();
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "event history temporarily unavailable; retry");
        }
        return r.isEmpty() ? null : r.get(0);
    }

    @GetMapping("/device-data/v1/sim-change")
    public Map<String, Object> simChange(@RequestHeader(value = "X-Api-Key", required = false) String key, @RequestParam String msisdn) {
        auth(key, "sim-change");
        String m = msisdn(msisdn);
        Map<String, Object> s = sub(m);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("msisdn", m);
        out.put("known", s != null);
        Map<String, Object> e = lastEvent(m, "'SIM_SWAP'", null);
        if (e != null) {
            out.put("latestSimChange", Views.isoTime(e.get("event_time")));
            out.put("source", "provisioning".equals(e.get("adapter")) ? "provisioning" : "signalling");
            out.put("confidence", e.get("confidence"));
            if (!Views.s(e.get("time_window")).isEmpty()) {
                out.put("windowStart", e.get("time_window"));
            }
        } else {
            out.put("latestSimChange", null);
            out.put("source", null);
            out.put("confidence", s == null ? null : 1.0);
            if (s != null) {
                // no swap seen: the number has been on this SIM since we first bound it
                out.put("windowStart", s.get("msisdn_since") == null ? null : ((java.sql.Timestamp) s.get("msisdn_since")).toInstant().toString());
            }
        }
        return out;
    }

    @GetMapping("/device-data/v1/device-change")
    public Map<String, Object> deviceChange(@RequestHeader(value = "X-Api-Key", required = false) String key, @RequestParam String msisdn) {
        auth(key, "device-change");
        String m = msisdn(msisdn);
        Map<String, Object> s = sub(m);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("msisdn", m);
        out.put("known", s != null);
        Map<String, Object> e = lastEvent(m, "'DEVICE_CHANGE'", null);
        out.put("latestDeviceChange", e != null ? Views.isoTime(e.get("event_time"))
                : s != null && s.get("device_since") != null ? ((java.sql.Timestamp) s.get("device_since")).toInstant().toString() : null);
        out.put("confidence", e != null ? e.get("confidence") : s != null ? 0.9 : null);
        return out;
    }

    @GetMapping("/device-data/v1/recycling")
    public Map<String, Object> recycling(@RequestHeader(value = "X-Api-Key", required = false) String key, @RequestParam String msisdn,
                                         @RequestParam(required = false) String since) {
        auth(key, "recycling");
        String m = msisdn(msisdn);
        Map<String, Object> s = sub(m);
        Long sinceMs;
        try {
            sinceMs = since == null || since.isBlank() ? null : Instant.parse(since).toEpochMilli();
        } catch (java.time.format.DateTimeParseException ex) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "since must be an ISO-8601 instant");
        }
        Map<String, Object> e = lastEvent(m, "'NUMBER_RECYCLED'", sinceMs);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("msisdn", m);
        out.put("known", s != null);
        out.put("recycled", e != null ? Boolean.TRUE : s != null ? Boolean.FALSE : null);
        if (e != null) {
            out.put("at", Views.isoTime(e.get("event_time")));
        }
        return out;
    }

    @GetMapping("/device-data/v1/device")
    public Map<String, Object> device(@RequestHeader(value = "X-Api-Key", required = false) String key, @RequestParam String msisdn) {
        Client c = auth(key, "device");
        String m = msisdn(msisdn);
        Map<String, Object> s = sub(m);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("msisdn", m);
        out.put("known", s != null);
        Map<String, Object> d = s == null ? null : catalog.summary((String) s.get("tac"));
        out.put("tac", s == null ? null : s.get("tac"));
        out.put("brand", d == null ? null : d.get("brand"));
        out.put("model", d == null ? null : d.get("name"));
        out.put("deviceType", d == null ? null : d.get("deviceType"));
        if (d != null) {
            out.put("capabilities", d.get("caps"));
        }
        if (s != null && c.scopes().contains("device:imei")) {
            out.put("imei", s.get("imei14"));
        }
        return out;
    }

    // ---------------------------------------------------------------- client admin (via Control Center)

    /** Connectors list for the console (Device Data API clients; NAP is one of them by name). */
    @GetMapping("/api/v1/connectors")
    public List<Map<String, Object>> connectors() {
        return jdbc.queryForList("SELECT id, name, scopes, enabled, created_at FROM api_client WHERE tenant=? ORDER BY created_at", tenant).stream().map(r -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", r.get("id"));
            m.put("name", r.get("name"));
            m.put("type", String.valueOf(r.get("name")).toLowerCase().contains("nap") ? "NAP_CAMARA" : "DEVICE_DATA_API");
            m.put("apiKeyPrefix", "dl_");
            try {
                m.put("scopes", Arrays.asList((String[]) ((java.sql.Array) r.get("scopes")).getArray()));
            } catch (Exception e) {
                m.put("scopes", List.of());
            }
            m.put("status", Boolean.TRUE.equals(r.get("enabled")) ? "ACTIVE" : "REVOKED");
            m.put("requests24h", (long) registry.find("device_data_api_requests_total").tag("client", String.valueOf(r.get("id"))).counters().stream()
                    .mapToDouble(io.micrometer.core.instrument.Counter::count).sum());
            m.put("createdAt", r.get("created_at"));
            return m;
        }).toList();
    }

    @GetMapping("/api/v1/connectors/device-data-clients")
    public List<Map<String, Object>> clients() {
        return jdbc.queryForList("SELECT id, name, scopes, rate_per_s AS \"ratePerSecond\", enabled, created_at AS \"createdAt\" FROM api_client WHERE tenant=? ORDER BY created_at", tenant);
    }

    @PostMapping("/api/v1/connectors/device-data-clients")
    public Map<String, Object> create(@RequestBody Map<String, Object> body) {
        String name = String.valueOf(body.getOrDefault("name", "client"));
        @SuppressWarnings("unchecked") List<String> scopes = (List<String>) body.getOrDefault("scopes", List.of("sim-change", "device-change"));
        int rate = body.get("ratePerSecond") instanceof Number n ? n.intValue() : 50;
        byte[] raw = new byte[24];
        new SecureRandom().nextBytes(raw);
        String key = "dl_" + HexFormat.of().formatHex(raw);
        String id = "cli_" + HexFormat.of().formatHex(raw, 0, 6);
        jdbc.update("INSERT INTO api_client (id, tenant, name, key_hash, scopes, rate_per_s) VALUES (?,?,?,?,?,?)", ps -> {
            ps.setString(1, id);
            ps.setString(2, tenant);
            ps.setString(3, name);
            ps.setString(4, sha(key));
            ps.setArray(5, ps.getConnection().createArrayOf("text", scopes.toArray()));
            ps.setInt(6, rate);
        });
        return Map.of("id", id, "name", name, "apiKey", key, "note", "Shown once. Store it in the client's secret store.");
    }

    @DeleteMapping("/api/v1/connectors/device-data-clients/{id}")
    public Map<String, Object> disable(@PathVariable String id) {
        jdbc.update("UPDATE api_client SET enabled=false WHERE tenant=? AND id=?", tenant, id);
        return Map.of("id", id, "enabled", false);
    }
}
