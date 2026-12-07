package com.devicelens.control.rules;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Backtest over the history in ClickHouse: what the rule produced in the window, and for the
 * count-based rules what the proposed thresholds would produce (recomputed from triplet changes in
 * fixed windows of the rule's length). Other rules report current matches only.
 */
@Component
public class Backtest {

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
    private final ObjectMapper json;
    private final String url, auth, tenant;

    public Backtest(ObjectMapper json, @Value("${devicelens.clickhouse.url:http://localhost:18123}") String url,
                    @Value("${devicelens.clickhouse.user:devicelens}") String user, @Value("${devicelens.clickhouse.password:devicelens-lab}") String pw,
                    @Value("${devicelens.tenant:lab}") String tenant) {
        this.json = json;
        this.url = url;
        this.auth = "Basic " + Base64.getEncoder().encodeToString((user + ":" + pw).getBytes(StandardCharsets.UTF_8));
        this.tenant = tenant;
    }

    JsonNode q(String sql) throws Exception {
        HttpResponse<String> r = http.send(HttpRequest.newBuilder(URI.create(url + "/?database=devicelens" + com.devicelens.core.ClickHouseSettings.read() + "&query=" + URLEncoder.encode(sql + " FORMAT JSON", StandardCharsets.UTF_8)))
                .header("Authorization", auth).timeout(Duration.ofSeconds(60)).GET().build(), HttpResponse.BodyHandlers.ofString());
        if (r.statusCode() != 200) {
            throw new IllegalStateException(r.body());
        }
        return json.readTree(r.body()).path("data");
    }

    static String lit(String s) {
        return "'" + s.replace("\\", "\\\\").replace("'", "\\'") + "'";
    }

    public Map<String, Object> run(String type, Map<String, Object> params, int days) throws Exception {
        int d = Math.max(1, Math.min(days, 90));
        long current = q("SELECT count() AS n FROM events FINAL WHERE tenant=" + lit(tenant) + " AND type=" + lit(type) + " AND event_time >= now() - INTERVAL "
                + d + " DAY AND shadow = 0").get(0).path("n").asLong();
        long observations = q("SELECT count() AS n FROM changes WHERE tenant=" + lit(tenant) + " AND at >= now() - INTERVAL " + d + " DAY").get(0).path("n").asLong();
        String hitSql = switch (type) {
            case "SIM_HOPPING" -> "SELECT imsi AS subject, 'IMSI' AS subjectType, toString(max(at)) AS last_at, uniqExact(new_value) AS n FROM changes WHERE tenant="
                    + lit(tenant) + " AND field='IMEI' AND at >= now() - INTERVAL " + d + " DAY GROUP BY imsi, toStartOfInterval(at, INTERVAL "
                    + num(params, "windowHours", 24) + " HOUR) HAVING n >= " + num(params, "distinctImeis", 3);
            case "IMEI_SHARED", "SIM_BOX_SUSPECT" -> "SELECT new_value AS subject, 'IMEI' AS subjectType, toString(max(at)) AS last_at, uniqExact(imsi) AS n FROM changes WHERE tenant="
                    + lit(tenant) + " AND field='IMEI' AND at >= now() - INTERVAL " + d + " DAY GROUP BY new_value, toStartOfInterval(at, INTERVAL "
                    + num(params, "windowHours", 24) + " HOUR) HAVING n >= " + num(params, "distinctImsis", "SIM_BOX_SUSPECT".equals(type) ? 5 : 2);
            default -> null;
        };
        long proposed = current;
        List<Map<String, Object>> sample = new ArrayList<>();
        if (hitSql != null) {
            proposed = q("SELECT count() AS n FROM (" + hitSql + ")").get(0).path("n").asLong();
            for (JsonNode h : q(hitSql + " ORDER BY n DESC LIMIT 10")) {
                Map<String, Object> s = new LinkedHashMap<>();
                s.put("subject", h.path("subject").asText());
                s.put("subjectType", h.path("subjectType").asText());
                s.put("at", h.path("last_at").asText().replace(' ', 'T') + "Z");
                s.put("matchedBy", "proposed thresholds");
                s.put("details", Map.of("distinct", h.path("n").asText()));
                sample.add(s);
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ruleId", type);
        out.put("windowDays", d);
        out.put("observationsReplayed", observations);
        out.put("matchesCurrent", current);
        out.put("matchesNew", proposed);
        out.put("differenceCount", proposed - current);
        out.put("sampleHits", sample);
        out.put("method", hitSql == null ? "current matches only for this rule type" : "recomputed from triplet changes in fixed windows");
        return out;
    }

    static long num(Map<String, Object> p, String k, long def) {
        Object v = p == null ? null : p.get(k);
        return v instanceof Number n ? n.longValue() : v instanceof String s && s.matches("\\d+") ? Long.parseLong(s) : def;
    }
}
