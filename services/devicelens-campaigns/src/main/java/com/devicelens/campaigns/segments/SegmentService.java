package com.devicelens.campaigns.segments;

import com.devicelens.campaigns.ch.ClickHouse;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Saved segments and live previews over the active base in ClickHouse. */
@Service
public class SegmentService {

    private final JdbcTemplate jdbc;
    private final ClickHouse ch;
    private final ObjectMapper json;
    private final String tenant;

    public SegmentService(JdbcTemplate jdbc, ClickHouse ch, ObjectMapper json, @Value("${devicelens.tenant:lab}") String tenant) {
        this.jdbc = jdbc;
        this.ch = ch;
        this.json = json;
        this.tenant = tenant;
    }

    public String tenant() {
        return tenant;
    }

    public String sql(Map<String, Object> filter, String select) {
        return "SELECT " + select + " FROM " + SegmentQuery.from(tenant, 30) + " WHERE " + SegmentQuery.where(filter, tenant);
    }

    /** Count, reachable by SMS (confirmed number), OTA-capable reach (handsets except iOS), composition and a sample. */
    public Map<String, Object> preview(Map<String, Object> filter) {
        Map<String, Object> r = ch.query(sql(filter, "count() AS count, countIf(s.msisdn != '' AND s.binding_state = 'CONFIRMED') AS reachable, "
                + "countIf(s.msisdn != '' AND s.binding_state = 'CONFIRMED' AND c.device_type IN ('SMARTPHONE','FEATURE_PHONE') AND c.os NOT IN ('iOS','')) AS otaCapable, "
                + "countIf(s.msisdn = '') AS numberless")).get(0);
        Map<String, Object> out = new LinkedHashMap<>(r);
        out.put("byBrand", ch.query(sql(filter, "if(c.brand = '', 'Unknown', c.brand) AS brand, count() AS count") + " GROUP BY brand ORDER BY count DESC LIMIT 8"));
        out.put("byType", ch.query(sql(filter, "if(c.device_type = '', 'UNKNOWN', c.device_type) AS type, count() AS count") + " GROUP BY type ORDER BY count DESC"));
        List<Map<String, Object>> sample = new ArrayList<>();
        for (Map<String, Object> s : ch.query(sql(filter, "s.imsi AS imsi, s.msisdn AS msisdn, c.brand AS brand, c.name AS name, s.tac AS tac") + " LIMIT 10")) {
            Map<String, Object> m = new LinkedHashMap<>(s);
            String msisdn = String.valueOf(s.get("msisdn"));
            m.put("msisdn", msisdn.length() > 6 ? msisdn.substring(0, msisdn.length() - 4) + "••••" : msisdn);
            sample.add(m);
        }
        out.put("sample", sample);
        return out;
    }

    public List<Map<String, Object>> list() {
        return jdbc.queryForList("SELECT id, name, description, filter::text AS filter, last_count AS count, counted_at AS \"countedAt\", "
                + "created_by AS \"createdBy\", updated_at AS \"updatedAt\" FROM segment WHERE tenant=? ORDER BY updated_at DESC", tenant)
                .stream().map(this::parseFilter).toList();
    }

    public Map<String, Object> get(String id) {
        List<Map<String, Object>> r = jdbc.queryForList("SELECT id, name, description, filter::text AS filter, last_count AS count, counted_at AS \"countedAt\" "
                + "FROM segment WHERE tenant=? AND id=?", tenant, id);
        return r.isEmpty() ? null : parseFilter(r.get(0));
    }

    @SuppressWarnings("unchecked")
    Map<String, Object> parseFilter(Map<String, Object> row) {
        Map<String, Object> m = new LinkedHashMap<>(row);
        try {
            m.put("filter", json.readValue(String.valueOf(row.get("filter")), Map.class));
        } catch (Exception e) {
            m.put("filter", Map.of());
        }
        return m;
    }

    @SuppressWarnings("unchecked")
    public Map<String, Object> save(String id, Map<String, Object> body, String actor) throws Exception {
        Map<String, Object> filter = (Map<String, Object>) body.getOrDefault("filter", Map.of());
        SegmentQuery.where(filter, tenant);   // validate
        long count = ((Number) ch.query(sql(filter, "count() AS n")).get(0).get("n")).longValue();
        String sid = id == null ? "seg_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12) : id;
        jdbc.update("INSERT INTO segment (id, tenant, name, description, filter, last_count, counted_at, created_by) VALUES (?,?,?,?,?::jsonb,?,now(),?) "
                        + "ON CONFLICT (id) DO UPDATE SET name=EXCLUDED.name, description=EXCLUDED.description, filter=EXCLUDED.filter, "
                        + "last_count=EXCLUDED.last_count, counted_at=now(), updated_at=now()",
                sid, tenant, String.valueOf(body.getOrDefault("name", "Untitled segment")), (String) body.get("description"),
                json.writeValueAsString(filter), count, actor);
        return get(sid);
    }

    /** Deletes a segment no campaign uses; returns the number of campaigns that still reference it (0 = deleted). */
    public int delete(String id) {
        Integer used = jdbc.queryForObject("SELECT count(*) FROM campaign WHERE tenant=? AND segment_id=?", Integer.class, tenant, id);
        if (used != null && used > 0) {
            return used;   // campaigns keep their audience definition for audit; archive the campaigns first
        }
        jdbc.update("DELETE FROM segment WHERE tenant=? AND id=?", tenant, id);
        return 0;
    }
}
