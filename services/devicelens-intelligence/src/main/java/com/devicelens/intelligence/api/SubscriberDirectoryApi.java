package com.devicelens.intelligence.api;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Subscriber directory: the list behind the Subscribers page, built for a 50M-row table.
 *
 * <ul>
 *   <li><b>Keyset pagination</b> on (last_seen, imsi) with the {@code subscriber_recent} index: page 1 and page
 *       10,000 cost the same (an OFFSET would read and discard every earlier row).</li>
 *   <li><b>No exact count</b> of 50M rows per page: unfiltered lists report the planner estimate; filtered lists
 *       count up to 10,000 and say "10,000+" beyond that. Counts are cached for 30 s per filter.</li>
 *   <li>Identifier search is an exact match on indexed columns (IMSI, MSISDN, IMEI), never a scan.</li>
 *   <li>Device names come from a primary-key join on the page's 50 rows only.</li>
 * </ul>
 */
@RestController
@RequestMapping("/api/v1")
public class SubscriberDirectoryApi {

    static final int COUNT_CAP = 10_000;
    static final Set<String> BINDING = Set.of("CONFIRMED", "PENDING", "CONFLICT", "STALE", "NO_MSISDN");
    static final Set<String> RATS = Set.of("GERAN", "UTRAN", "EUTRAN", "NR", "WLAN");

    private final JdbcTemplate jdbc;
    private final String tenant;
    private final Cache<String, long[]> counts = Caffeine.newBuilder().maximumSize(1_000).expireAfterWrite(Duration.ofSeconds(30)).build();

    public SubscriberDirectoryApi(JdbcTemplate jdbc, @Value("${devicelens.tenant:lab}") String tenant) {
        this.jdbc = jdbc;
        this.tenant = tenant;
    }

    @GetMapping("/subscribers")
    public Map<String, Object> list(@RequestParam(required = false) String q,
                                    @RequestParam(required = false) String binding,
                                    @RequestParam(required = false) String rat,
                                    @RequestParam(required = false) Boolean roaming,
                                    @RequestParam(required = false) Boolean iot,
                                    @RequestParam(required = false) String brand,
                                    @RequestParam(required = false) String tac,
                                    @RequestParam(required = false) String area,
                                    @RequestParam(required = false) Integer minChanges,
                                    @RequestParam(required = false) Integer seenDays,
                                    @RequestParam(required = false) String cursor,
                                    @RequestParam(defaultValue = "50") int size,
                                    @RequestHeader(value = "X-DeviceLens-Roles", required = false) String roles,
                                    jakarta.servlet.http.HttpServletRequest req) {
        int sz = Math.min(Math.max(size, 1), 200);
        StringBuilder w = new StringBuilder("s.tenant = ?");
        List<Object> args = new ArrayList<>(List.of(tenant));
        boolean filtered = false;
        if (q != null && !q.isBlank()) {
            String d = q.replace("+", "").replace(" ", "");
            if (!d.matches("\\d{6,20}")) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "search is by MSISDN, IMSI or IMEI digits");
            }
            w.append(" AND (s.imsi = ? OR s.msisdn = ? OR s.imei14 = ?)");
            args.add(d);
            args.add(d);
            args.add(d.length() >= 14 ? d.substring(0, 14) : d);
            filtered = true;
        }
        if (binding != null && !binding.isBlank()) {
            String b = binding.replace("_BINDING", "");
            if (!BINDING.contains(b)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "binding is one of CONFIRMED, PENDING, CONFLICT, STALE, NO_MSISDN");
            }
            // literal from the allow-list above: lets the planner match the partial index subscriber_unconfirmed
            w.append(" AND s.binding_state = '").append(b).append("'");
            filtered = true;
        }
        if (rat != null && !rat.isBlank()) {
            if (!RATS.contains(rat)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "rat is one of " + RATS);
            }
            w.append(" AND s.last_rat = ?");
            args.add(rat);
            filtered = true;
        }
        if (roaming != null) {
            w.append(" AND s.roaming = ?");
            args.add(roaming);
            filtered = true;
        }
        if (iot != null) {
            w.append(" AND s.iot = ?");
            args.add(iot);
            filtered = true;
        }
        if (tac != null && !tac.isBlank()) {
            if (!tac.matches("\\d{8}")) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "tac is 8 digits");
            }
            w.append(" AND s.tac = ?");
            args.add(tac);
            filtered = true;
        }
        if (brand != null && !brand.isBlank()) {
            w.append(" AND s.tac IN (SELECT tac FROM catalog_device WHERE lower(brand) = lower(?))");
            args.add(brand.trim());
            filtered = true;
        }
        if (area != null && !area.isBlank()) {
            w.append(" AND s.area = ?");
            args.add(area.trim());
            filtered = true;
        }
        if (minChanges != null && minChanges > 0) {
            w.append(" AND s.device_changes_12m >= ?");
            args.add(minChanges);
            filtered = true;
        }
        if (seenDays != null && seenDays > 0) {
            w.append(" AND s.last_seen >= ?");
            args.add(Timestamp.from(Instant.now().minus(Duration.ofDays(Math.min(seenDays, 3650)))));
            filtered = true;
        }
        String where = w.toString();
        String countKey = where + "|" + args;

        StringBuilder pageWhere = new StringBuilder(where);
        List<Object> pageArgs = new ArrayList<>(args);
        if (cursor != null && !cursor.isBlank()) {
            Object[] c = decode(cursor);
            pageWhere.append(" AND (s.last_seen, s.imsi) < (?, ?)");
            pageArgs.add(c[0]);
            pageArgs.add(c[1]);
        }
        pageArgs.add(sz + 1);
        boolean reveal = SubscriberApi.reveal(roles);
        List<Map<String, Object>> items = new ArrayList<>();
        Timestamp[] lastTs = new Timestamp[1];
        String[] lastImsi = new String[1];
        jdbc.query("SELECT s.imsi, s.msisdn, s.imei14, s.tac, s.binding_state, s.last_seen, s.first_seen, s.last_rat, s.area, s.roaming, s.iot, "
                        + "s.device_changes_12m, d.brand, coalesce(m.name, d.name) AS model, d.device_type "
                        + "FROM subscriber s LEFT JOIN catalog_device d ON d.tac = s.tac LEFT JOIN catalog_model m ON m.model_id = d.model_id "
                        + "WHERE " + pageWhere + " ORDER BY s.last_seen DESC, s.imsi DESC LIMIT ?",
                rs -> {
                    if (items.size() == sz) {
                        items.add(null);   // marker: there is a next page
                        return;
                    }
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("imsi", rs.getString("imsi"));
                    m.put("msisdn", Views.nn(rs.getString("msisdn")));
                    m.put("imei", Views.maskImei(Views.nn(rs.getString("imei14")), reveal));
                    m.put("tac", rs.getString("tac"));
                    String brandName = rs.getString("brand");
                    String model = rs.getString("model");
                    m.put("device", model == null ? null : brandName != null && !model.toUpperCase().startsWith(brandName.toUpperCase()) ? brandName + " " + model : model);
                    m.put("deviceType", rs.getString("device_type"));
                    String st = rs.getString("binding_state");
                    m.put("bindingState", st);
                    lastTs[0] = rs.getTimestamp("last_seen");
                    lastImsi[0] = rs.getString("imsi");
                    m.put("lastSeen", lastTs[0] == null ? null : lastTs[0].toInstant().toString());
                    Timestamp fs = rs.getTimestamp("first_seen");
                    m.put("firstSeen", fs == null ? null : fs.toInstant().toString());
                    m.put("rat", rs.getString("last_rat"));
                    m.put("area", rs.getString("area"));
                    m.put("roaming", rs.getBoolean("roaming"));
                    m.put("iot", rs.getBoolean("iot"));
                    m.put("deviceChanges12m", rs.getInt("device_changes_12m"));
                    items.add(m);
                }, pageArgs.toArray());
        boolean more = !items.isEmpty() && items.get(items.size() - 1) == null;
        if (more) {
            items.remove(items.size() - 1);
        }
        boolean f = filtered;
        long[] total = counts.get(countKey, k -> count(where, args, f));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("items", items);
        out.put("size", sz);
        out.put("nextCursor", more && lastTs[0] != null ? encode(lastTs[0], lastImsi[0]) : null);
        out.put("total", total[0]);
        out.put("totalExact", total[1] == 1);
        out.put("totalCapped", total[1] == 2);
        out.put("_links", com.devicelens.core.Hal.cursorLinks(req.getRequestURI(), req.getQueryString(), (String) out.get("nextCursor")));
        return out;
    }

    /** [count, kind]: kind 1 = exact, 0 = planner estimate (unfiltered), 2 = at least COUNT_CAP. */
    long[] count(String where, List<Object> args, boolean filtered) {
        if (!filtered) {
            Long est = jdbc.queryForObject("SELECT greatest(reltuples, 0)::bigint FROM pg_class WHERE oid = 'subscriber'::regclass", Long.class);
            if (est != null && est > COUNT_CAP) {
                return new long[]{est, 0};
            }
        }
        List<Object> a = new ArrayList<>(args);
        a.add(COUNT_CAP + 1);
        Long n = jdbc.queryForObject("SELECT count(*) FROM (SELECT 1 FROM subscriber s WHERE " + where + " LIMIT ?) x", Long.class, a.toArray());
        long v = n == null ? 0 : n;
        return v > COUNT_CAP ? new long[]{COUNT_CAP, 2} : new long[]{v, 1};
    }

    static String encode(Timestamp ts, String imsi) {
        String raw = ts.toInstant().toEpochMilli() + ":" + ts.getNanos() + ":" + imsi;
        return Base64.getUrlEncoder().withoutPadding().encodeToString(raw.getBytes(StandardCharsets.UTF_8));
    }

    static Object[] decode(String cursor) {
        try {
            String[] p = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8).split(":", 3);
            Timestamp ts = new Timestamp(Long.parseLong(p[0]));
            ts.setNanos(Integer.parseInt(p[1]));
            if (!p[2].matches("\\d{5,16}")) {
                throw new IllegalArgumentException("imsi");
            }
            return new Object[]{ts, p[2]};
        } catch (RuntimeException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "bad cursor");
        }
    }
}
