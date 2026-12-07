package com.devicelens.control.rules;

import com.devicelens.control.audit.AuditService;
import com.devicelens.control.auth.Jwt;
import com.devicelens.core.Topics;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The tenant's detection rule set (RULES.md): stored versioned in Postgres, published as JSON on the
 * compacted {@code dmc.rules} topic keyed by tenant, hot-reloaded by every Detection Engine instance.
 * The console sees one DetectionRule per template; this class maps between the two shapes.
 */
@Service
public class RulesService {

    /** Built-in templates with plain-language names and default severities/parameters (mirrors the detector's defaults). */
    static final Map<String, Object[]> TEMPLATES = new LinkedHashMap<>();

    static {
        TEMPLATES.put("NEW_SUBSCRIBER", new Object[]{"New subscriber", "First time a SIM is seen on the network.", "INFO", Map.of()});
        TEMPLATES.put("DEVICE_CHANGE", new Object[]{"Device change", "A SIM moved to a different phone (upgrade, downgrade or same model).", "INFO", Map.of("minDwellMinutes", 0)});
        TEMPLATES.put("SOFTWARE_UPDATE", new Object[]{"Software update", "Same phone, new software version (IMEISV).", "INFO", Map.of()});
        TEMPLATES.put("NEW_SIM_IN_DEVICE", new Object[]{"New SIM in a device", "A phone starts using a SIM it has not used before.", "INFO", Map.of()});
        TEMPLATES.put("MSISDN_CHANGE", new Object[]{"Number change", "The same SIM now carries a different number.", "LOW", Map.of()});
        TEMPLATES.put("SIM_SWAP", new Object[]{"SIM swap", "A number moved to a different SIM. Banks use this to stop account takeover.", "HIGH", Map.of("recycleGapDays", 90)});
        TEMPLATES.put("NUMBER_RECYCLED", new Object[]{"Number recycled", "A number was re-issued to a new customer after being idle.", "MEDIUM", Map.of("recycleGapDays", 90)});
        TEMPLATES.put("SIM_HOPPING", new Object[]{"SIM hopping", "One SIM moves across many phones in a short time.", "HIGH", Map.of("distinctImeis", 3, "windowHours", 24)});
        TEMPLATES.put("IMEI_SHARED", new Object[]{"IMEI shared", "Several SIMs report the same IMEI at once (cloned or fake IMEI).", "MEDIUM", Map.of("distinctImsis", 2, "windowHours", 24)});
        TEMPLATES.put("SIM_BOX_SUSPECT", new Object[]{"SIM box suspect", "Many SIMs rotate through one device: interconnect bypass.", "CRITICAL", Map.of("distinctImsis", 5, "windowHours", 24)});
        TEMPLATES.put("IOT_SIM_IN_HANDSET", new Object[]{"IoT SIM in a handset", "A SIM from an IoT range appears in a phone: stolen M2M SIM.", "CRITICAL", Map.of()});
        TEMPLATES.put("INVALID_IMEI", new Object[]{"Invalid IMEI", "Check digit or pattern is wrong: counterfeit or tampered device.", "HIGH", Map.of()});
        TEMPLATES.put("UNKNOWN_TAC", new Object[]{"Unknown device type", "The TAC is not in the catalog.", "LOW", Map.of()});
        TEMPLATES.put("BLOCKED_DEVICE", new Object[]{"Blocked device seen", "A black-listed device attached.", "HIGH", Map.of()});
    }

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final KafkaTemplate<String, String> kafka;
    private final AuditService audit;
    private final String tenant;

    public RulesService(JdbcTemplate jdbc, ObjectMapper json, KafkaTemplate<String, String> kafka, AuditService audit,
                        @Value("${devicelens.tenant:lab}") String tenant) {
        this.jdbc = jdbc;
        this.json = json;
        this.kafka = kafka;
        this.audit = audit;
        this.tenant = tenant;
    }

    record Current(int version, ObjectNode body, ObjectNode meta, String updatedBy, Instant updatedAt) {
    }

    Current current() {
        List<Current> r = jdbc.query("SELECT version, body::text, meta::text, updated_by, updated_at FROM rule_set WHERE tenant=? ORDER BY version DESC LIMIT 1",
                (rs, i) -> {
                    try {
                        return new Current(rs.getInt(1), (ObjectNode) json.readTree(rs.getString(2)), (ObjectNode) json.readTree(rs.getString(3)),
                                rs.getString(4), rs.getTimestamp(5).toInstant());
                    } catch (Exception e) {
                        throw new IllegalStateException(e);
                    }
                }, tenant);
        if (!r.isEmpty()) {
            return r.get(0);
        }
        ObjectNode body = json.createObjectNode().put("tenant", tenant).put("version", 1).put("heartbeatMinutes", 360).put("baselineSize", 4);
        body.putArray("iotImsiPrefixes");
        body.putObject("rules");
        return new Current(0, body, json.createObjectNode(), "built-in", Instant.EPOCH);
    }

    /** Publishes the current set at start-up so a fresh cluster has it. */
    @EventListener(ApplicationReadyEvent.class)
    public void publishOnStart() {
        Current c = current();
        if (c.version() > 0) {
            kafka.send(Topics.RULES.name(), tenant, c.body().toString());
        }
    }

    public List<Map<String, Object>> list() {
        Current c = current();
        List<Map<String, Object>> out = new ArrayList<>();
        for (String t : TEMPLATES.keySet()) {
            out.add(view(t, c));
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    Map<String, Object> view(String type, Current c) {
        Object[] t = TEMPLATES.get(type);
        Map<String, Object> rule = c.body().path("rules").has(type) ? json.convertValue(c.body().path("rules").get(type), Map.class) : Map.of();
        Map<String, Object> meta = c.meta().has(type) ? json.convertValue(c.meta().get(type), Map.class) : Map.of();
        Map<String, Object> params = new LinkedHashMap<>((Map<String, Object>) t[3]);
        if (rule.get("params") instanceof Map<?, ?> p) {
            params.putAll((Map<String, Object>) p);
        }
        Map<String, Object> v = new LinkedHashMap<>();
        v.put("id", type);
        v.put("name", meta.getOrDefault("name", t[0]));
        v.put("description", meta.getOrDefault("description", t[1]));
        v.put("template", type);
        v.put("isCustom", false);
        v.put("parameters", params);
        Map<String, Object> scope = new LinkedHashMap<>();
        scope.put("imsiPrefixes", rule.getOrDefault("onlyImsiPrefixes", List.of()));
        v.put("scope", scope);
        Map<String, Object> exc = new LinkedHashMap<>();
        exc.put("tacAllowlist", rule.getOrDefault("exceptTacs", List.of()));
        exc.put("imsiAllowlist", rule.getOrDefault("exceptImsiPrefixes", List.of()));
        exc.put("imeiAllowlist", rule.getOrDefault("exceptImeis", List.of()));
        v.put("exceptions", exc);
        v.put("mode", rule.getOrDefault("mode", "ALERT"));
        v.put("severity", rule.getOrDefault("severity", t[2]));
        v.put("actions", meta.getOrDefault("actions", Map.of("emitEvent", true, "openCase", List.of("HIGH", "CRITICAL").contains(String.valueOf(rule.getOrDefault("severity", t[2]))))));
        v.put("suppression", meta.getOrDefault("suppression", Map.of("cooldownHours", 0, "maxAlertsPerHour", 0)));
        v.put("version", ((Number) rule.getOrDefault("version", 1)).intValue());
        v.put("updatedBy", meta.getOrDefault("updatedBy", c.updatedBy()));
        v.put("updatedAt", meta.getOrDefault("updatedAt", c.updatedAt().toString()));
        return v;
    }

    @SuppressWarnings("unchecked")
    public synchronized Map<String, Object> update(String type, Map<String, Object> in, Jwt.Claims who) throws Exception {
        if (!TEMPLATES.containsKey(type)) {
            throw new IllegalArgumentException("unknown rule " + type + " (custom CEL rules arrive with BACKLOG E4-S6)");
        }
        Current c = current();
        Map<String, Object> before = view(type, c);
        ObjectNode body = c.body().deepCopy();
        ObjectNode rules = body.with("rules");
        ObjectNode r = rules.has(type) ? (ObjectNode) rules.get(type) : rules.putObject(type);
        int ruleVersion = r.path("version").asInt(1) + 1;
        if (in.containsKey("mode")) {
            String mode = String.valueOf(in.get("mode"));
            if (!List.of("OFF", "SHADOW", "ALERT", "CASE", "ENFORCE").contains(mode)) {
                throw new IllegalArgumentException("mode must be OFF, SHADOW, ALERT, CASE or ENFORCE");
            }
            r.put("mode", mode);
        }
        if (in.containsKey("severity")) {
            String sev = String.valueOf(in.get("severity"));
            if (!List.of("INFO", "LOW", "MEDIUM", "HIGH", "CRITICAL").contains(sev)) {
                throw new IllegalArgumentException("unknown severity " + sev);
            }
            r.put("severity", sev);
        }
        if (in.get("parameters") instanceof Map<?, ?> p) {
            ObjectNode params = r.with("params");
            for (var e : ((Map<String, Object>) p).entrySet()) {
                if (!((Map<String, Object>) TEMPLATES.get(type)[3]).containsKey(e.getKey())) {
                    throw new IllegalArgumentException("unknown parameter " + e.getKey() + " for " + type);
                }
                params.set(e.getKey(), json.valueToTree(e.getValue()));
            }
        }
        if (in.get("scope") instanceof Map<?, ?> s && s.get("imsiPrefixes") instanceof List<?> l) {
            r.set("onlyImsiPrefixes", json.valueToTree(l));
        }
        if (in.get("exceptions") instanceof Map<?, ?> ex) {
            if (ex.get("tacAllowlist") instanceof List<?> l) {
                r.set("exceptTacs", json.valueToTree(l));
            }
            if (ex.get("imsiAllowlist") instanceof List<?> l) {
                r.set("exceptImsiPrefixes", json.valueToTree(l));
            }
            if (ex.get("imeiAllowlist") instanceof List<?> l) {
                r.set("exceptImeis", json.valueToTree(l));
            }
        }
        r.put("version", ruleVersion);
        int setVersion = c.version() + 1;
        body.put("version", setVersion);
        ObjectNode meta = c.meta().deepCopy();
        ObjectNode m = meta.has(type) ? (ObjectNode) meta.get(type) : meta.putObject(type);
        for (String k : List.of("name", "description", "actions", "suppression")) {
            if (in.containsKey(k)) {
                m.set(k, json.valueToTree(in.get(k)));
            }
        }
        m.put("updatedBy", who.username()).put("updatedAt", Instant.now().toString());
        jdbc.update("INSERT INTO rule_set (tenant, version, body, meta, updated_by) VALUES (?,?,?::jsonb,?::jsonb,?)", tenant, setVersion, body.toString(),
                meta.toString(), who.username());
        kafka.send(Topics.RULES.name(), tenant, body.toString()).get();
        Map<String, Object> after = view(type, new Current(setVersion, body, meta, who.username(), Instant.now()));
        audit.record(who, "RULE_UPDATE", "rule", type, "rule set v" + setVersion, before, after);
        return after;
    }

    // ------------------------------------------------------------------------------ custom rules

    @SuppressWarnings("unchecked")
    public List<Map<String, Object>> customRules() {
        Current c = current();
        if (!c.body().has("customRules")) {
            return List.of();
        }
        return json.convertValue(c.body().get("customRules"), List.class);
    }

    /** Creates or replaces one custom rule (validated), bumps its version and publishes the rule set. */
    @SuppressWarnings("unchecked")
    public synchronized Map<String, Object> saveCustom(String id, Map<String, Object> in, Jwt.Claims who) throws Exception {
        Object when = in.get("when");
        int leaves = com.devicelens.core.Conditions.validate(when, 0);
        if (leaves > 40) {
            throw new IllegalArgumentException("at most 40 conditions per rule");
        }
        String mode = String.valueOf(in.getOrDefault("mode", "SHADOW"));
        String sev = String.valueOf(in.getOrDefault("severity", "MEDIUM"));
        String trigger = String.valueOf(in.getOrDefault("trigger", "CHANGE"));
        if (!List.of("OFF", "SHADOW", "ALERT", "CASE").contains(mode) || !List.of("INFO", "LOW", "MEDIUM", "HIGH", "CRITICAL").contains(sev)
                || !List.of("EVENT", "CHANGE", "ANY").contains(trigger)) {
            throw new IllegalArgumentException("mode OFF|SHADOW|ALERT|CASE, severity INFO..CRITICAL, trigger EVENT|CHANGE|ANY");
        }
        Current c = current();
        ObjectNode body = c.body().deepCopy();
        com.fasterxml.jackson.databind.node.ArrayNode list = body.has("customRules") ? (com.fasterxml.jackson.databind.node.ArrayNode) body.get("customRules")
                : body.putArray("customRules");
        String rid = id == null ? "cr-" + java.util.UUID.randomUUID().toString().replace("-", "").substring(0, 8) : id;
        int version = 1;
        Object before = null;
        for (int i = 0; i < list.size(); i++) {
            if (rid.equals(list.get(i).path("id").asText())) {
                version = list.get(i).path("version").asInt(1) + 1;
                before = json.convertValue(list.get(i), Map.class);
                list.remove(i);
                break;
            }
        }
        if (id != null && before == null) {
            throw new IllegalArgumentException("no custom rule " + id);
        }
        if (list.size() >= 100) {
            throw new IllegalArgumentException("at most 100 custom rules");
        }
        ObjectNode r = list.addObject();
        r.put("id", rid).put("name", String.valueOf(in.getOrDefault("name", rid))).put("version", version).put("mode", mode).put("severity", sev)
                .put("trigger", trigger).put("updatedBy", who.username()).put("updatedAt", java.time.Instant.now().toString());
        r.set("when", json.valueToTree(when));
        int v = c.version() + 1;
        body.put("version", v);
        jdbc.update("INSERT INTO rule_set (tenant, version, body, meta, updated_by) VALUES (?,?,?::jsonb,?::jsonb,?)", tenant, v, body.toString(), c.meta().toString(),
                who.username());
        kafka.send(Topics.RULES.name(), tenant, body.toString()).get();
        Map<String, Object> after = json.convertValue(r, Map.class);
        audit.record(who, before == null ? "CUSTOM_RULE_CREATE" : "CUSTOM_RULE_UPDATE", "rule", rid, "rule set v" + v, before, after);
        return after;
    }

    public synchronized void deleteCustom(String id, Jwt.Claims who) throws Exception {
        Current c = current();
        ObjectNode body = c.body().deepCopy();
        if (!body.has("customRules")) {
            return;
        }
        com.fasterxml.jackson.databind.node.ArrayNode list = (com.fasterxml.jackson.databind.node.ArrayNode) body.get("customRules");
        for (int i = 0; i < list.size(); i++) {
            if (id.equals(list.get(i).path("id").asText())) {
                list.remove(i);
                int v = c.version() + 1;
                body.put("version", v);
                jdbc.update("INSERT INTO rule_set (tenant, version, body, meta, updated_by) VALUES (?,?,?::jsonb,?::jsonb,?)", tenant, v, body.toString(),
                        c.meta().toString(), who.username());
                kafka.send(Topics.RULES.name(), tenant, body.toString()).get();
                audit.record(who, "CUSTOM_RULE_DELETE", "rule", id, "rule set v" + v, null, null);
                return;
            }
        }
    }

    /** Applies a settings change that lives in the rule set (rules.* keys). */
    public synchronized void applySetting(String key, Object value, Jwt.Claims who) throws Exception {
        Current c = current();
        ObjectNode body = c.body().deepCopy();
        switch (key) {
            case "rules.heartbeatMinutes" -> body.put("heartbeatMinutes", ((Number) value).longValue());
            case "rules.baselineSize" -> body.put("baselineSize", ((Number) value).intValue());
            case "rules.iotImsiPrefixes" -> body.set("iotImsiPrefixes", json.valueToTree(value));
            default -> {
                return;
            }
        }
        int v = c.version() + 1;
        body.put("version", v);
        jdbc.update("INSERT INTO rule_set (tenant, version, body, meta, updated_by) VALUES (?,?,?::jsonb,?::jsonb,?)", tenant, v, body.toString(),
                c.meta().toString(), who.username());
        kafka.send(Topics.RULES.name(), tenant, body.toString()).get();
    }

    // ------------------------------------------------------------------------------ case scoring

    /** The case-scoring settings in force (rule set {@code caseScoring}, defaults where unset). */
    @SuppressWarnings("unchecked")
    public Map<String, Object> scoring() {
        Current c = current();
        Map<String, Object> raw = c.body().has("caseScoring") ? json.convertValue(c.body().get("caseScoring"), Map.class) : Map.of();
        Map<String, Object> out = new LinkedHashMap<>(com.devicelens.core.CaseScoring.toMap(com.devicelens.core.CaseScoring.fromMap(raw)));
        out.put("ruleSetVersion", c.version());
        out.put("custom", !raw.isEmpty());
        out.put("updatedBy", c.updatedBy());
        out.put("updatedAt", c.updatedAt().toString());
        return out;
    }

    /** Saves new scoring settings as a new rule-set version and publishes it; intelligence applies it live. */
    @SuppressWarnings("unchecked")
    public synchronized Map<String, Object> saveScoring(Map<String, Object> in, Jwt.Claims who) throws Exception {
        Current c = current();
        Map<String, Object> before = scoring();
        // normalise through the shared parser: clamps ranges and drops unknown keys
        Map<String, Object> clean = com.devicelens.core.CaseScoring.toMap(com.devicelens.core.CaseScoring.fromMap(in));
        ObjectNode body = c.body().deepCopy();
        body.set("caseScoring", json.valueToTree(clean));
        int v = c.version() + 1;
        body.put("version", v);
        jdbc.update("INSERT INTO rule_set (tenant, version, body, meta, updated_by) VALUES (?,?,?::jsonb,?::jsonb,?)", tenant, v, body.toString(),
                c.meta().toString(), who.username());
        kafka.send(Topics.RULES.name(), tenant, body.toString()).get();
        Map<String, Object> after = scoring();
        audit.record(who, "CASE_SCORING_UPDATE", "rule", "caseScoring", "rule set v" + v, before, after);
        return after;
    }
}
