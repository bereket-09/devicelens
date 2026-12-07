package com.devicelens.identity.api;

import com.devicelens.identity.lookup.LookupService;
import com.devicelens.identity.store.BindingStore;
import com.devicelens.identity.store.BindingStore.BindingView;
import com.devicelens.identity.vault.TokenVault;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Identity API (CONTRACTS.md §4). Called by other DeviceLens services and by the Control Center BFF,
 * which authenticates users and forwards {@code X-DeviceLens-Actor} and {@code X-DeviceLens-Roles}.
 * Every call carries the deployment service key; reveals need the {@code identity:reveal} role.
 */
@RestController
@RequestMapping("/api/v1/identity")
public class IdentityController {

    public record TokenizeRequest(String kind, List<String> values) {
    }

    public record RevealRequest(List<String> tokens, String reason) {
    }

    public record ResolveRequest(List<String> imsis, String use) {
    }

    private final BindingStore store;
    private final TokenVault vault;
    private final LookupService lookups;
    private final JdbcTemplate jdbc;
    private final String tenant;
    private final String serviceKey;

    public IdentityController(BindingStore store, TokenVault vault, LookupService lookups, JdbcTemplate jdbc,
                              @Value("${devicelens.tenant:lab}") String tenant, @Value("${devicelens.service-key:}") String serviceKey,
                              @Value("${devicelens.allow-default-secrets:false}") boolean allowDefaults) {
        this.store = store;
        this.vault = vault;
        this.lookups = lookups;
        this.jdbc = jdbc;
        this.tenant = tenant;
        this.serviceKey = com.devicelens.core.Secrets.require("devicelens.service-key", serviceKey, allowDefaults);
    }

    private void auth(String key) {
        if (!com.devicelens.core.Secrets.matches(serviceKey, key)) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "invalid service key");
        }
    }

    private static Instant at(String at) {
        return at == null || at.isBlank() ? null : Instant.parse(at);
    }

    @GetMapping("/imsi/{imsi}")
    public Map<String, Object> byImsi(@RequestHeader(value = "X-Service-Key", required = false) String key, @PathVariable String imsi,
                                      @RequestParam(required = false) String at, @RequestParam(required = false) String use) {
        auth(key);
        List<BindingView> b = store.byImsi(tenant, imsi, at(at), use);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("imsi", imsi);
        out.put("at", at);
        out.put("binding", b.isEmpty() ? null : b.get(0));
        out.put("state", b.isEmpty() ? (lookups.enabled() ? "PENDING" : "UNKNOWN") : b.get(0).state());
        return out;
    }

    @GetMapping("/msisdn/{msisdn}")
    public Map<String, Object> byMsisdn(@RequestHeader(value = "X-Service-Key", required = false) String key, @PathVariable String msisdn,
                                        @RequestParam(required = false) String at, @RequestParam(required = false) String use) {
        auth(key);
        String m = msisdn.replace("+", "");
        List<BindingView> b = store.byMsisdn(tenant, m, at(at), use);
        return Map.of("msisdn", m, "bindings", b, "multiImsi", b.size() > 1);
    }

    @GetMapping("/iccid/{iccid}")
    public Map<String, Object> byIccid(@RequestHeader(value = "X-Service-Key", required = false) String key, @PathVariable String iccid) {
        auth(key);
        return Map.of("iccid", iccid, "bindings", store.byIccid(tenant, iccid));
    }

    @GetMapping("/history")
    public List<BindingView> history(@RequestHeader(value = "X-Service-Key", required = false) String key, @RequestParam String kind,
                                     @RequestParam String value, @RequestParam(defaultValue = "50") int limit) {
        auth(key);
        return store.history(tenant, kind, value.replace("+", ""), Math.min(limit, 500));
    }

    /** Bulk IMSI → MSISDN for campaign audiences; only CONFIRMED bindings within the use's freshness. */
    @PostMapping("/resolve")
    public Map<String, Object> resolve(@RequestHeader(value = "X-Service-Key", required = false) String key, @RequestBody ResolveRequest r) {
        auth(key);
        if (r.imsis().size() > 100_000) {
            throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE, "max 100000 IMSIs per call");
        }
        Map<String, String> m = store.resolveMsisdns(tenant, r.imsis(), r.use() == null ? "campaigns" : r.use());
        return Map.of("resolved", m, "unresolved", r.imsis().size() - m.size());
    }

    @PostMapping("/tokens")
    public Map<String, String> tokenize(@RequestHeader(value = "X-Service-Key", required = false) String key, @RequestBody TokenizeRequest r) {
        auth(key);
        if (!List.of("IMSI", "MSISDN", "IMEI", "ICCID").contains(r.kind())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "kind must be IMSI, MSISDN, IMEI or ICCID");
        }
        return vault.tokenize(tenant, r.kind(), r.values());
    }

    @PostMapping("/reveal")
    public Map<String, String> reveal(@RequestHeader(value = "X-Service-Key", required = false) String key,
                                      @RequestHeader(value = "X-DeviceLens-Actor", required = false) String actor,
                                      @RequestHeader(value = "X-DeviceLens-Roles", required = false) String roles, @RequestBody RevealRequest r) {
        auth(key);
        if (roles == null || Arrays.stream(roles.split(",")).map(String::trim).noneMatch(x -> x.equals("identity:reveal") || x.equals("admin"))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "identity:reveal role required");
        }
        if (r.reason() == null || r.reason().isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "a reason is required for every reveal");
        }
        Map<String, String> out = vault.reveal(tenant, r.tokens());
        jdbc.batchUpdate("INSERT INTO audit (tenant, actor, action, subject, detail) VALUES (?,?,?,?,?)",
                r.tokens().stream().map(t -> new Object[]{tenant, actor == null ? "unknown" : actor, "REVEAL", t, r.reason()}).toList());
        return out;
    }

    @PostMapping("/lookups/{imsi}")
    public Map<String, Object> lookup(@RequestHeader(value = "X-Service-Key", required = false) String key,
                                      @RequestHeader(value = "X-DeviceLens-Actor", required = false) String actor, @PathVariable String imsi) {
        auth(key);
        if (!lookups.enabled()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "on-demand lookups are not enabled for this deployment");
        }
        lookups.enqueue(tenant, imsi, actor == null ? "unknown" : actor);
        return Map.of("imsi", imsi, "status", "QUEUED");
    }

    @GetMapping("/readiness")
    public Map<String, Object> readiness(@RequestHeader(value = "X-Service-Key", required = false) String key) {
        auth(key);
        Map<String, Object> r = new LinkedHashMap<>(store.readiness(tenant));
        r.put("lookupsEnabled", lookups.enabled());
        return r;
    }

    @GetMapping("/audit")
    public List<Map<String, Object>> audit(@RequestHeader(value = "X-Service-Key", required = false) String key,
                                           @RequestParam(defaultValue = "100") int limit) {
        auth(key);
        return jdbc.queryForList("SELECT at, actor, action, subject, detail FROM audit WHERE tenant=? ORDER BY at DESC LIMIT ?", tenant, Math.min(limit, 1000));
    }
}
