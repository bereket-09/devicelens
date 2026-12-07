package com.devicelens.control.settings;

import com.devicelens.control.audit.AuditService;
import com.devicelens.control.auth.AuthController;
import com.devicelens.control.auth.Jwt;
import com.devicelens.control.rules.Backtest;
import com.devicelens.control.rules.RulesService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Settings registry (CONFIGURATION.md §1): definitions ship with the product, values resolve
 * built-in → startup (environment / files) → console. Rule-set keys apply live through dmc.rules;
 * other keys are stored, audited and exported per service ({@code /settings/export?service=}) for the
 * deployment to apply on restart, which the console shows as a badge.
 */
@RestController
@RequestMapping("/api/v1")
public class SettingsController {

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final AuditService audit;
    private final RulesService rules;
    private final Backtest backtest;
    private final Environment env;
    private final String tenant;
    private final JsonNode registry;

    public SettingsController(JdbcTemplate jdbc, ObjectMapper json, AuditService audit, RulesService rules, Backtest backtest, Environment env,
                              @Value("${devicelens.tenant:lab}") String tenant) throws Exception {
        this.jdbc = jdbc;
        this.json = json;
        this.audit = audit;
        this.rules = rules;
        this.backtest = backtest;
        this.env = env;
        this.tenant = tenant;
        this.registry = json.readTree(new ClassPathResource("settings-registry.json").getInputStream());
    }

    Map<String, Object> values() {
        Map<String, Object> v = new LinkedHashMap<>();
        jdbc.query("SELECT key, value::text FROM setting_value WHERE tenant=?", rs -> {
            try {
                v.put(rs.getString(1), json.readValue(rs.getString(2), Object.class));
            } catch (Exception ignored) {
                // skip unreadable value
            }
        }, tenant);
        return v;
    }

    List<Map<String, Object>> definitions(String section) {
        Map<String, Object> values = values();
        List<Map<String, Object>> out = new ArrayList<>();
        for (JsonNode d : registry.path("definitions")) {
            if (section != null && !section.equals(d.path("section").asText())) {
                continue;
            }
            @SuppressWarnings("unchecked") Map<String, Object> m = json.convertValue(d, LinkedHashMap.class);
            String key = d.path("key").asText();
            String envKey = "DEVICELENS_" + key.toUpperCase().replaceAll("[^A-Z0-9]", "_");
            Object current = m.get("defaultValue");
            String layer = "built-in";
            if (env.getProperty(envKey) != null) {
                current = env.getProperty(envKey);
                layer = "startup";
            }
            if (values.containsKey(key)) {
                current = values.get(key);
                layer = "console";
            }
            m.put("currentValue", current);
            m.put("sourceLayer", layer);
            out.add(m);
        }
        return out;
    }

    @GetMapping("/settings")
    public List<Map<String, Object>> all() {
        return definitions(null);
    }

    @GetMapping("/settings-sections")
    public JsonNode sections() {
        return registry.path("sections");
    }

    /** Changes across sections in one go (the console's pending-changes bar). */
    @PutMapping("/settings")
    public List<Map<String, Object>> updateAll(HttpServletRequest req, @RequestBody Map<String, Object> changes) throws Exception {
        Map<String, Map<String, Object>> bySection = new LinkedHashMap<>();
        for (JsonNode d : registry.path("definitions")) {
            String k = d.path("key").asText();
            if (changes.containsKey(k)) {
                bySection.computeIfAbsent(d.path("section").asText(), x -> new LinkedHashMap<>()).put(k, changes.get(k));
            }
        }
        if (bySection.values().stream().mapToInt(Map::size).sum() != changes.size()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "unknown setting in " + changes.keySet());
        }
        for (JsonNode d : registry.path("definitions")) {   // all sections validated before any is written
            if (changes.containsKey(d.path("key").asText())) {
                AuthController.require(req, d.path("requiredRole").asText("admin"));
                validate(d, changes.get(d.path("key").asText()));
            }
        }
        for (var e : bySection.entrySet()) {
            update(req, e.getKey(), e.getValue());
        }
        return definitions(null);
    }

    @GetMapping("/settings/{section}")
    public List<Map<String, Object>> section(@PathVariable String section) {
        return definitions(section);
    }

    @PutMapping("/settings/{section}")
    public Map<String, Object> update(HttpServletRequest req, @PathVariable String section, @RequestBody Map<String, Object> changes) throws Exception {
        Jwt.Claims who = AuthController.claims(req);
        Map<String, JsonNode> defs = new LinkedHashMap<>();
        registry.path("definitions").forEach(d -> defs.put(d.path("key").asText(), d));
        List<String> applied = new ArrayList<>(), restart = new ArrayList<>();
        Map<String, Object> before = values();
        // validate and authorize every key before writing any (all or nothing)
        for (var e : changes.entrySet()) {
            JsonNode d = defs.get(e.getKey());
            if (d == null || !section.equals(d.path("section").asText())) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "unknown setting " + e.getKey() + " in " + section);
            }
            AuthController.require(req, d.path("requiredRole").asText("admin"));
            validate(d, e.getValue());
        }
        for (var e : changes.entrySet()) {
            JsonNode d = defs.get(e.getKey());
            jdbc.update("INSERT INTO setting_value (tenant, key, value, updated_by) VALUES (?,?,?::jsonb,?) ON CONFLICT (tenant, key) DO UPDATE SET value=EXCLUDED.value, "
                    + "updated_by=EXCLUDED.updated_by, updated_at=now()", tenant, e.getKey(), json.writeValueAsString(e.getValue()), who.username());
            if (e.getKey().startsWith("rules.")) {
                rules.applySetting(e.getKey(), e.getValue(), who);
            }
            ("live".equals(d.path("applies").asText()) ? applied : restart).add(e.getKey());
            audit.record(who, "SETTING_CHANGE", "setting", e.getKey(), null, before.get(e.getKey()), e.getValue());
        }
        return Map.of("appliedLive", applied, "needsRestart", restart, "definitions", definitions(section));
    }

    void validate(JsonNode d, Object v) {
        String t = d.path("type").asText();
        boolean ok = switch (t) {
            case "number", "duration" -> v instanceof Number n && n.doubleValue() >= 0;
            case "boolean" -> v instanceof Boolean;
            case "string" -> v instanceof String;
            case "multiselect" -> v instanceof List;
            case "select" -> {
                boolean found = false;
                for (JsonNode o : d.path("options")) {
                    found |= o.path("value").asText().equals(String.valueOf(v));
                }
                yield found;
            }
            default -> true;
        };
        if (!ok) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, d.path("label").asText() + ": invalid value " + v);
        }
    }

    /** Effective values for one service as environment variables (used by deploy tooling on restart). */
    @GetMapping("/settings/export")
    public Map<String, Object> export(HttpServletRequest req, @RequestParam String service) {
        AuthController.require(req, "admin");
        Map<String, Object> out = new LinkedHashMap<>();
        for (Map<String, Object> d : definitions(null)) {
            if (service.equals(d.get("service"))) {
                out.put("DEVICELENS_" + String.valueOf(d.get("key")).toUpperCase().replaceAll("[^A-Z0-9]", "_"), d.get("currentValue"));
            }
        }
        return out;
    }

    // ----------------------------------------------------------------------------------- rules

    @GetMapping("/rules")
    public List<Map<String, Object>> rules() {
        return rules.list();
    }

    @GetMapping("/rules/scoring")
    public Map<String, Object> scoring() {
        return rules.scoring();
    }

    @PutMapping("/rules/scoring")
    public Map<String, Object> saveScoring(HttpServletRequest req, @RequestBody Map<String, Object> body) throws Exception {
        AuthController.require(req, "fraud");
        return rules.saveScoring(body, AuthController.claims(req));
    }

    @PutMapping("/rules/{id}")
    public Map<String, Object> rule(HttpServletRequest req, @PathVariable String id, @RequestBody Map<String, Object> body) throws Exception {
        AuthController.require(req, "fraud");
        try {
            return rules.update(id, body, AuthController.claims(req));
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage());
        }
    }

    // ------------------------------------------------------------------------------ custom rules

    @GetMapping("/rules/custom")
    public Map<String, Object> customRules() {
        return Map.of("rules", rules.customRules(), "fields", com.devicelens.core.Conditions.FIELDS, "ops", com.devicelens.core.Conditions.OPS);
    }

    @PostMapping("/rules/custom")
    public Map<String, Object> createCustom(HttpServletRequest req, @RequestBody Map<String, Object> body) throws Exception {
        AuthController.require(req, "fraud");
        try {
            return rules.saveCustom(null, body, AuthController.claims(req));
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage());
        }
    }

    @PutMapping("/rules/custom/{id}")
    public Map<String, Object> updateCustom(HttpServletRequest req, @PathVariable String id, @RequestBody Map<String, Object> body) throws Exception {
        AuthController.require(req, "fraud");
        try {
            return rules.saveCustom(id, body, AuthController.claims(req));
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage());
        }
    }

    @org.springframework.web.bind.annotation.DeleteMapping("/rules/custom/{id}")
    public Map<String, Object> deleteCustom(HttpServletRequest req, @PathVariable String id) throws Exception {
        AuthController.require(req, "fraud");
        rules.deleteCustom(id, AuthController.claims(req));
        return Map.of("deleted", id);
    }

    /** Dry run: evaluates a condition against example facts (no side effects). */
    @SuppressWarnings("unchecked")
    @PostMapping("/rules/custom/test")
    public Map<String, Object> testCustom(@RequestBody Map<String, Object> body) {
        try {
            com.devicelens.core.Conditions.validate(body.get("when"), 0);
            Map<String, Object> facts = (Map<String, Object>) body.getOrDefault("facts", Map.of());
            return Map.of("matches", com.devicelens.core.Conditions.eval(body.get("when"), facts));
        } catch (IllegalArgumentException | ClassCastException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage());
        }
    }

    @SuppressWarnings("unchecked")
    @PostMapping("/rules/{id}/backtest")
    public Map<String, Object> backtest(HttpServletRequest req, @PathVariable String id, @RequestParam(defaultValue = "7") int days,
                                        @RequestBody(required = false) Map<String, Object> body) throws Exception {
        AuthController.require(req, "fraud");
        Map<String, Object> params = body != null && body.get("parameters") instanceof Map<?, ?> p ? (Map<String, Object>) p : Map.of();
        return backtest.run(id, params, days);
    }

    @GetMapping("/audit")
    public Map<String, Object> audit(HttpServletRequest req, @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "50") int size,
                                     @RequestParam(required = false) String user, @RequestParam(required = false) String action) {
        AuthController.require(req, "admin");
        return audit.page(Math.max(0, page), Math.min(Math.max(size, 1), 500), user, action);
    }
}
