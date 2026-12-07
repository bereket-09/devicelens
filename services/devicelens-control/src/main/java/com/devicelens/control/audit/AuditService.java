package com.devicelens.control.audit;

import com.devicelens.control.auth.Jwt;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;

/** Append-only audit log (the table refuses updates and deletes). */
@Service
public class AuditService {

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final String tenant;

    public AuditService(JdbcTemplate jdbc, ObjectMapper json, @Value("${devicelens.tenant:lab}") String tenant) {
        this.jdbc = jdbc;
        this.json = json;
        this.tenant = tenant;
    }

    public void record(Jwt.Claims who, String action, String targetType, String targetId, String details, Object before, Object after) {
        String diff = null;
        try {
            diff = before == null && after == null ? null : json.writeValueAsString(Map.of("before", before == null ? "" : before, "after", after == null ? "" : after));
        } catch (Exception ignored) {
            // diff is optional
        }
        jdbc.update("INSERT INTO audit (tenant, username, role, action, target_type, target_id, details, diff) VALUES (?,?,?,?,?,?,?,?::jsonb)", tenant,
                who == null ? "system" : who.username(), who == null ? "system" : String.join(",", who.roles()), action, targetType, targetId,
                details == null ? null : details.length() > 2000 ? details.substring(0, 2000) : details, diff);
    }

    public Map<String, Object> page(int page, int size, String user, String action) {
        StringBuilder w = new StringBuilder("WHERE tenant=?");
        List<Object> a = new java.util.ArrayList<>(List.of(tenant));
        if (user != null && !user.isBlank()) {
            w.append(" AND username=?");
            a.add(user);
        }
        if (action != null && !action.isBlank()) {
            w.append(" AND action ILIKE ?");
            a.add("%" + action + "%");
        }
        Long total = jdbc.queryForObject("SELECT count(*) FROM audit " + w, Long.class, a.toArray());
        a.add(size);
        a.add((long) page * size);
        List<Map<String, Object>> items = jdbc.queryForList("SELECT id::text AS id, at, username AS user, role, action, target_type AS \"targetType\", "
                + "target_id AS \"targetId\", details, diff::text AS diff FROM audit " + w + " ORDER BY at DESC LIMIT ? OFFSET ?", a.toArray());
        return Map.of("items", items, "total", total == null ? 0 : total, "page", page, "size", size);
    }
}
