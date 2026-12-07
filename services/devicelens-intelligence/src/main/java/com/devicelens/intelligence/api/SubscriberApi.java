package com.devicelens.intelligence.api;

import com.devicelens.intelligence.catalog.CatalogService;
import com.devicelens.intelligence.ch.ClickHouse;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.time.Year;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.devicelens.intelligence.ch.ClickHouse.lit;

/**
 * Investigate: one subscriber (by MSISDN, IMSI, IMEI or ICCID), its timeline, activity and related
 * SIMs/devices; one device by IMEI; global search. Shapes follow CONTRACTS.md §3.
 */
@RestController
@RequestMapping("/api/v1")
public class SubscriberApi {

    private static final long DAY = 86_400_000L;
    private static final String[] RATS = {"GERAN", "UTRAN", "EUTRAN", "NR"};

    private final JdbcTemplate jdbc;
    private final ClickHouse ch;
    private final CatalogService catalog;
    private final IdentityClient identity;
    private final ObjectMapper json;
    private final String tenant;

    private final com.devicelens.intelligence.perf.QueryCache perf;

    public SubscriberApi(JdbcTemplate jdbc, ClickHouse ch, CatalogService catalog, IdentityClient identity, ObjectMapper json,
                         @Value("${devicelens.tenant:lab}") String tenant, com.devicelens.intelligence.perf.QueryCache perf) {
        this.perf = perf;
        this.jdbc = jdbc;
        this.ch = ch;
        this.catalog = catalog;
        this.identity = identity;
        this.json = json;
        this.tenant = tenant;
    }

    static boolean reveal(String roles) {
        return roles != null && Arrays.stream(roles.split(",")).map(String::trim).anyMatch(r -> r.equals("identity:reveal") || r.equals("admin"));
    }

    // ------------------------------------------------------------------------------------ resolve

    /** Finds the subscriber row for any identifier; ICCID goes through the Identity Service. */
    Map<String, Object> find(String id) {
        String v = id.replace("+", "").replace(" ", "");
        if (!v.matches("\\d{6,20}")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "identifier must be digits (MSISDN, IMSI, IMEI or ICCID)");
        }
        List<Map<String, Object>> r;
        if (v.length() >= 18 && v.startsWith("89")) {
            JsonNode b = identity.byIccid(v);
            if (b != null && b.path("bindings").size() > 0) {
                r = rows("imsi", b.path("bindings").get(0).path("imsi").asText());
                if (!r.isEmpty()) {
                    r.get(0).put("iccid", v);
                    return r.get(0);
                }
            }
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "no subscriber for ICCID " + v);
        }
        if (v.length() == 15 && !(r = rows("imsi", v)).isEmpty()) {
            return r.get(0);
        }
        if (!(r = rows("msisdn", v)).isEmpty()) {
            return r.get(0);
        }
        if (v.length() >= 14 && v.length() <= 16 && !(r = rows("imei14", v.substring(0, 14))).isEmpty()) {
            return r.get(0);
        }
        throw new ResponseStatusException(HttpStatus.NOT_FOUND, "no subscriber matches " + v);
    }

    private List<Map<String, Object>> rows(String col, String v) {
        return new ArrayList<>(jdbc.queryForList("SELECT *, last_source::text AS last_source_json, baseline::text AS baseline_json FROM subscriber "
                + "WHERE tenant=? AND " + col + "=? ORDER BY last_seen DESC NULLS LAST LIMIT 1", tenant, v));
    }

    static String iso(Object ts) {
        return ts instanceof java.sql.Timestamp t ? t.toInstant().toString() : ts == null ? null : ts.toString();
    }

    // ------------------------------------------------------------------------------------ the view

    @GetMapping("/subscribers/{id}")
    public Map<String, Object> subscriber(@PathVariable String id, @RequestHeader(value = "X-DeviceLens-Roles", required = false) String roles) throws Exception {
        DEGRADED.set(false);
        Map<String, Object> s = find(id);
        String imsi = (String) s.get("imsi");
        String imei = (String) s.get("imei14");
        String msisdn = (String) s.get("msisdn");
        Map<String, Object> v = new LinkedHashMap<>();
        v.put("tenant", tenant);
        v.put("imsi", imsi);
        v.put("msisdn", Views.nn(msisdn));
        v.put("iccid", s.get("iccid"));

        // Every lookup below is independent: run them together (latency = the slowest one, not the sum).
        long since30 = System.currentTimeMillis() - 30 * DAY, since365 = System.currentTimeMillis() - 365 * DAY;
        java.util.concurrent.atomic.AtomicBoolean degraded = new java.util.concurrent.atomic.AtomicBoolean();
        Object[] par = perf.all(
                () -> identity.byImsi(imsi),
                tracked(degraded, () -> ratMix(imsi, 30)),
                tracked(degraded, () -> q("SELECT uniqExactIf(new_value, at >= " + chTime(since30) + ") AS d30, uniqExactIf(new_value, at >= " + chTime(since365)
                        + ") AS d12 FROM changes WHERE tenant=" + lit(tenant) + " AND imsi=" + lit(imsi) + " AND field='IMEI'")),
                tracked(degraded, () -> q("SELECT uniqExact(area) AS a FROM subscriber_daily WHERE tenant=" + lit(tenant) + " AND imsi=" + lit(imsi)
                        + " AND date >= today() - 30 AND area <> ''")),
                tracked(degraded, () -> q("SELECT uniqExact(new_value) AS c FROM changes WHERE tenant=" + lit(tenant) + " AND imsi=" + lit(imsi)
                        + " AND field='LOCATION' AND at >= " + chTime(since30))),
                () -> msisdn != null && !msisdn.isEmpty() ? identity.history("MSISDN", msisdn) : null,
                tracked(degraded, () -> q("SELECT type, severity, count() AS n, max(event_time) AS last FROM events_by_subject FINAL WHERE tenant=" + lit(tenant)
                        + " AND imsi=" + lit(imsi) + " AND event_time >= now() - INTERVAL 30 DAY AND shadow = 0 GROUP BY type, severity")),
                () -> catalog.summary((String) s.get("tac")));
        if (degraded.get()) {
            DEGRADED.set(true);
        }

        // binding (Identity Service is the authority; fall back to the detector's state)
        JsonNode b = (JsonNode) par[0];
        JsonNode bind = b == null ? null : b.path("binding");
        String state = b != null ? b.path("state").asText() : String.valueOf(s.get("binding_state"));
        v.put("bindingState", state.equals("CLOSED") ? "STALE" : state);
        v.put("bindingConfidence", bind != null && !bind.isNull() ? bind.path("confidence").asDouble(1.0) : 0.0);
        List<Map<String, Object>> sources = new ArrayList<>();
        if (bind != null && bind.has("sources")) {
            bind.path("sources").fields().forEachRemaining(e -> sources.add(Map.of("kind", e.getKey(), "count", e.getValue().path("count").asLong(),
                    "last", Instant.ofEpochMilli(e.getValue().path("last").asLong()).toString())));
            if (bind.hasNonNull("iccid") && !bind.path("iccid").asText().isEmpty()) {
                v.put("iccid", bind.path("iccid").asText());
            }
        }
        sources.sort(Comparator.comparing((Map<String, Object> m) -> (String) m.get("last")).reversed());
        v.put("bindingSources", sources);

        v.put("imei", Views.maskImei(Views.nn(imei), reveal(roles)));
        v.put("imeisvSv", Views.nn(s.get("sv")));
        @SuppressWarnings("unchecked") Map<String, Object> device = (Map<String, Object>) par[7];
        v.put("device", device);
        v.put("deviceSince", iso(s.get("device_since")));
        v.put("firstSeen", iso(s.get("first_seen")));
        v.put("lastSeen", iso(s.get("last_seen")));
        v.put("lastSource", s.get("last_source_json") == null ? null : json.readValue((String) s.get("last_source_json"), Map.class));
        v.put("roaming", Boolean.TRUE.equals(s.get("roaming")));
        v.put("iot", Boolean.TRUE.equals(s.get("iot")));
        @SuppressWarnings("unchecked") Map<String, Integer> ratMix = (Map<String, Integer>) par[1];
        v.put("ratMix30d", ratMix);
        String lastRat = Views.nn(s.get("last_rat"));
        v.put("lastRat", "RAT_UNSPECIFIED".equals(lastRat) ? null : lastRat);
        Map<String, Object> loc = new LinkedHashMap<>();
        loc.put("area", Views.nn(s.get("area")));
        loc.put("cell", Views.nn(s.get("cell")));
        v.put("lastLocation", loc);

        // counts
        @SuppressWarnings("unchecked") List<Map<String, Object>> dev = (List<Map<String, Object>>) par[2];
        long d30 = num(dev, "d30") + 1, d12 = num(dev, "d12") + 1;
        @SuppressWarnings("unchecked") List<Map<String, Object>> areas = (List<Map<String, Object>>) par[3];
        @SuppressWarnings("unchecked") List<Map<String, Object>> cells = (List<Map<String, Object>>) par[4];
        long sims = 1;
        {
            JsonNode h = (JsonNode) par[5];
            if (h != null && h.isArray()) {
                Set<String> set = new LinkedHashSet<>();
                h.forEach(x -> set.add(x.path("imsi").asText()));
                sims = Math.max(1, set.size());
            }
        }
        Map<String, Object> counts = new LinkedHashMap<>();
        counts.put("devices30d", d30);
        counts.put("devices12m", d12);
        counts.put("simsAllTime", sims);
        counts.put("cells30d", Math.max(num(cells, "c"), loc.get("cell") == null ? 0 : 1));
        counts.put("regions30d", Math.max(num(areas, "a"), loc.get("area") == null ? 0 : 1));
        v.put("counts", counts);

        // risk from recent events
        @SuppressWarnings("unchecked") List<Map<String, Object>> ev = (List<Map<String, Object>>) par[6];
        int score = 0;
        List<Map<String, Object>> signals = new ArrayList<>();
        for (Map<String, Object> e : ev) {
            int w = switch (String.valueOf(e.get("severity"))) {
                case "CRITICAL" -> 45;
                case "HIGH" -> 30;
                case "MEDIUM" -> 12;
                case "LOW" -> 4;
                default -> 0;
            };
            score += w * Math.min(3, num(List.of(e), "n"));
            if (w >= 12) {
                signals.add(Map.of("name", label(String.valueOf(e.get("type"))), "value", num(List.of(e), "n") + " in 30 days"));
            }
        }
        if (Boolean.TRUE.equals(s.get("iot")) && device != null && "SMARTPHONE".equals(device.get("deviceType"))) {
            score += 30;
            signals.add(Map.of("name", "IoT SIM in a handset", "value", String.valueOf(device.get("name"))));
        }
        score = Math.min(100, score);
        if (DEGRADED.get()) {
            // part of the history is missing: do not claim "low risk" or recommend on incomplete data
            signals.add(Map.of("name", "Analytics store unavailable", "value", "history incomplete; risk not assessed"));
            v.put("risk", Map.of("score", score, "level", "unknown", "signals", signals));
            v.put("recommendations", List.of());
            v.put("analyticsDegraded", true);
        } else {
            v.put("risk", Map.of("score", score, "level", score >= 60 ? "high" : score >= 25 ? "medium" : "low", "signals", signals));
            v.put("recommendations", recommendations(device, ratMix, lastRat, ev));
        }
        DEGRADED.remove();
        return v;
    }

    /** Runs a section on a worker thread and carries its "analytics degraded" flag back to the request. */
    private <T> java.util.concurrent.Callable<T> tracked(java.util.concurrent.atomic.AtomicBoolean flag, java.util.concurrent.Callable<T> c) {
        return () -> {
            DEGRADED.set(false);
            try {
                return c.call();
            } finally {
                if (DEGRADED.get()) {
                    flag.set(true);
                }
                DEGRADED.remove();
            }
        };
    }

    static String label(String type) {
        String t = type.replace('_', ' ').toLowerCase();
        return Character.toUpperCase(t.charAt(0)) + t.substring(1);
    }

    List<Map<String, Object>> recommendations(Map<String, Object> device, Map<String, Integer> ratMix, String lastRat, List<Map<String, Object>> ev) {
        List<Map<String, Object>> out = new ArrayList<>();
        if (ev.stream().anyMatch(e -> "SIM_SWAP".equals(e.get("type")))) {
            out.add(Map.of("id", "verify-after-swap", "title", "Verify the customer before sensitive changes",
                    "reason", List.of("SIM swap in the last 30 days", "Hold number ports and high-value transactions until verified"),
                    "actions", List.of(Map.of("id", "open-case", "label", "Open case"), Map.of("id", "notify-bank", "label", "Notify partners"))));
        }
        if (device != null) {
            @SuppressWarnings("unchecked") Map<String, Map<String, Object>> caps = (Map<String, Map<String, Object>>) device.get("caps");
            boolean nr = Boolean.TRUE.equals(caps.get("nr").get("value"));
            boolean ours = Boolean.TRUE.equals(device.get("supportsOurNr"));
            if (nr && ours && ratMix.getOrDefault("NR", 0) == 0) {
                out.add(Map.of("id", "enable-5g", "title", "5G-ready device not using 5G",
                        "reason", List.of("Device supports our 5G bands " + String.join(", ", catalog.ourNrBands()), "No 5G sessions in 30 days"),
                        "actions", List.of(Map.of("id", "add-to-segment", "label", "Add to 5G campaign segment"), Map.of("id", "check-plan", "label", "Check 5G plan"))));
            } else if (nr && Boolean.FALSE.equals(device.get("supportsOurNr"))) {
                out.add(Map.of("id", "nr-band-mismatch", "title", "5G device without our 5G bands",
                        "reason", List.of("Device NR bands: " + device.get("nrBands"), "Our NR bands: " + catalog.ourNrBands()),
                        "actions", List.of(Map.of("id", "add-to-segment", "label", "Add to upgrade segment"))));
            }
            Object year = device.get("releaseYear");
            if (year instanceof Number y && Year.now().getValue() - y.intValue() >= 6) {
                out.add(Map.of("id", "upgrade-offer", "title", "Device upgrade offer",
                        "reason", List.of("Device released in " + y, Boolean.TRUE.equals(caps.get("lte").get("value")) ? "4G capable" : "No 4G: 2G/3G sunset risk"),
                        "actions", List.of(Map.of("id", "add-to-segment", "label", "Add to upgrade segment"))));
            }
            if (Boolean.TRUE.equals(caps.get("lte").get("value")) && ratMix.getOrDefault("EUTRAN", 0) == 0 && ratMix.getOrDefault("NR", 0) == 0
                    && (ratMix.getOrDefault("GERAN", 0) + ratMix.getOrDefault("UTRAN", 0)) > 0) {
                out.add(Map.of("id", "lte-unused", "title", "4G device stuck on 2G/3G",
                        "reason", List.of("Device supports LTE", "Only 2G/3G seen in 30 days: check SIM, plan or device settings"),
                        "actions", List.of(Map.of("id", "send-settings", "label", "Send network settings"))));
            }
        }
        return out;
    }

    Map<String, Integer> ratMix(String imsi, int days) {
        List<Map<String, Object>> r = q("SELECT countIf(bitTest(rat_mask, 1)) AS GERAN, countIf(bitTest(rat_mask, 2)) AS UTRAN, countIf(bitTest(rat_mask, 3)) AS EUTRAN, "
                + "countIf(bitTest(rat_mask, 4)) AS NR FROM subscriber_daily FINAL WHERE tenant=" + lit(tenant) + " AND imsi=" + lit(imsi) + " AND date >= today() - " + days);
        Map<String, Integer> m = new LinkedHashMap<>();
        for (String rat : RATS) {
            m.put(rat, (int) num(r, rat));
        }
        return m;
    }

    // ---------------------------------------------------------------------------------- timeline

    @GetMapping("/subscribers/{id}/timeline")
    public List<Map<String, Object>> timeline(@PathVariable String id, @RequestParam(required = false) String from, @RequestParam(required = false) String to) {
        Map<String, Object> s = find(id);
        String imsi = (String) s.get("imsi");
        long f, t;
        try {
            f = from == null || from.isBlank() ? System.currentTimeMillis() - 365 * DAY : Instant.parse(from).toEpochMilli();
            t = to == null || to.isBlank() ? System.currentTimeMillis() + DAY : Instant.parse(to).toEpochMilli();
        } catch (java.time.format.DateTimeParseException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "from/to must be ISO-8601 instants");
        }
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> e : q("SELECT * FROM events_by_subject FINAL WHERE tenant=" + lit(tenant) + " AND imsi=" + lit(imsi) + " AND event_time BETWEEN "
                + chTime(f) + " AND " + chTime(t) + " AND shadow = 0 ORDER BY event_time DESC LIMIT 500")) {
            String type = String.valueOf(e.get("type"));
            String lane = FRAUD_TYPES.contains(type) ? "RISK" : switch (type) {
                case "SIM_SWAP", "NEW_SIM_IN_DEVICE", "IOT_SIM_IN_HANDSET", "NEW_SUBSCRIBER" -> "SIM";
                case "MSISDN_CHANGE", "NUMBER_RECYCLED" -> "NUMBER";
                default -> "DEVICE";
            };
            Map<String, Object> i = new LinkedHashMap<>();
            i.put("at", Views.isoTime(e.get("event_time")));
            i.put("lane", lane);
            i.put("type", type);
            i.put("title", label(type) + (Views.s(e.get("subkind")).isEmpty() ? "" : " · " + label(Views.s(e.get("subkind")))));
            i.put("detail", detail(e));
            i.put("severity", e.get("severity"));
            i.put("source", Map.of("adapter", Views.s(e.get("adapter")), "node", Views.s(e.get("node")), "interface", Views.s(e.get("interface"))));
            out.add(i);
        }
        for (Map<String, Object> c : q("SELECT * FROM changes WHERE tenant=" + lit(tenant) + " AND imsi=" + lit(imsi) + " AND at BETWEEN "
                + chTime(f) + " AND " + chTime(t) + " AND field IN ('RAT','ROAMING','IMEISV','LOCATION') ORDER BY at DESC LIMIT 300")) {
            String field = String.valueOf(c.get("field"));
            Map<String, Object> i = new LinkedHashMap<>();
            i.put("at", Views.isoTime(c.get("at")));
            i.put("lane", field.equals("IMEISV") ? "DEVICE" : field.equals("LOCATION") ? "LOCATION" : "NETWORK");
            i.put("type", field + "_CHANGE");
            i.put("title", switch (field) {
                case "RAT" -> "Radio access changed";
                case "ROAMING" -> "true".equals(c.get("new_value")) ? "Started roaming" : "Back home";
                case "IMEISV" -> "Software version changed";
                default -> "Moved to a new area";
            });
            i.put("detail", Views.s(c.get("old_value")) + " → " + Views.s(c.get("new_value")));
            i.put("source", Map.of("adapter", Views.s(c.get("adapter")), "node", Views.s(c.get("node"))));
            out.add(i);
        }
        out.sort(Comparator.comparing((Map<String, Object> m) -> Views.s(m.get("at"))).reversed());
        return out;
    }

    /** Fraud and abuse event types: their own "RISK" lane on the lifeline. */
    static final java.util.Set<String> FRAUD_TYPES = java.util.Arrays.stream(
                    com.devicelens.intelligence.reports.ReportCatalog.FRAUD.replace("'", "").split(","))
            .map(String::trim).filter(x -> !x.isEmpty()).collect(java.util.stream.Collectors.toSet());

    String detail(Map<String, Object> e) {
        String type = String.valueOf(e.get("type"));
        Map<String, Object> cur = catalog.summary(Views.s(e.get("tac")));
        Map<String, Object> prev = catalog.summary(Views.s(e.get("prev_tac")));
        String curName = cur == null ? Views.s(e.get("tac")) : String.valueOf(cur.get("name"));
        String prevName = prev == null ? Views.s(e.get("prev_tac")) : String.valueOf(prev.get("name"));
        return switch (type) {
            case "DEVICE_CHANGE" -> prevName + " → " + curName;
            case "SOFTWARE_UPDATE" -> curName + " software updated";
            case "SIM_SWAP" -> "Number moved from IMSI " + Views.s(e.get("prev_imsi")) + " to " + Views.s(e.get("imsi"));
            case "MSISDN_CHANGE" -> Views.s(e.get("prev_msisdn")) + " → " + Views.s(e.get("msisdn"));
            case "NEW_SUBSCRIBER" -> "First seen" + (cur == null ? "" : " on " + curName);
            default -> curName.isEmpty() ? Views.s(e.get("imsi")) : curName;
        };
    }

    // ---------------------------------------------------------------------------------- activity

    @GetMapping("/subscribers/{id}/activity")
    public Map<String, Object> activity(@PathVariable String id, @RequestParam(defaultValue = "30") int days) {
        Map<String, Object> s = find(id);
        String imsi = (String) s.get("imsi");
        int d = Math.min(Math.max(days, 1), 365);
        List<Map<String, Object>> rows = q("SELECT toString(date) AS day, rat_mask, area FROM subscriber_daily FINAL WHERE tenant=" + lit(tenant)
                + " AND imsi=" + lit(imsi) + " AND date >= today() - " + d + " ORDER BY day");
        List<Map<String, Object>> changes = q("SELECT toString(toDate(at)) AS date, count() AS n FROM changes WHERE tenant=" + lit(tenant) + " AND imsi="
                + lit(imsi) + " AND at >= now() - INTERVAL " + d + " DAY GROUP BY date");
        Map<String, Long> byDay = new LinkedHashMap<>();
        changes.forEach(c -> byDay.put(String.valueOf(c.get("date")), num(List.of(c), "n")));
        List<Map<String, Object>> list = new ArrayList<>();
        Map<String, Long> areaDays = new LinkedHashMap<>();
        for (Map<String, Object> r : rows) {
            String date = String.valueOf(r.get("day"));
            list.add(Map.of("date", date, "observations", 1 + byDay.getOrDefault(date, 0L)));
            String a = Views.s(r.get("area"));
            if (!a.isEmpty()) {
                areaDays.merge(a, 1L, Long::sum);
            }
        }
        long total = Math.max(1, areaDays.values().stream().mapToLong(Long::longValue).sum());
        List<Map<String, Object>> locations = new ArrayList<>();
        areaDays.entrySet().stream().sorted(Map.Entry.<String, Long>comparingByValue().reversed()).limit(8)
                .forEach(e -> locations.add(Map.of("region", e.getKey(), "area", e.getKey(), "share", Math.round(1000.0 * e.getValue() / total) / 1000.0)));
        // ratMix: days on each radio; ratShare: share of active days on each radio (a day can use several radios)
        Map<String, Integer> mix = ratMix(imsi, d);
        long active = Math.max(1, rows.size());
        Map<String, Double> share = new LinkedHashMap<>();
        mix.forEach((k, v) -> share.put(k, Math.min(1.0, Math.round(1000.0 * v / active) / 1000.0)));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("days", list);
        out.put("activeDays", rows.size());
        out.put("ratMix", mix);
        out.put("ratShare", share);
        out.put("locations", locations);
        return out;
    }

    // ----------------------------------------------------------------------------------- related

    @GetMapping("/subscribers/{id}/related")
    public Map<String, Object> related(@PathVariable String id, @RequestHeader(value = "X-DeviceLens-Roles", required = false) String roles) throws Exception {
        boolean reveal = reveal(roles);
        Map<String, Object> s = find(id);
        String imsi = (String) s.get("imsi");
        String imei = Views.s(s.get("imei14"));
        List<Map<String, Object>> sims = new ArrayList<>();
        if (!imei.isEmpty()) {
            jdbc.query("SELECT imsi, last_seen FROM subscriber WHERE tenant=? AND imei14=? AND imsi<>? ORDER BY last_seen DESC LIMIT 20",
                    rs -> {
                        sims.add(Map.of("imsi", rs.getString(1), "lastSeen", rs.getTimestamp(2).toInstant().toString()));
                    }, tenant, imei, imsi);
            for (Map<String, Object> r : q("SELECT imsi, max(at) AS last FROM changes_by_imei WHERE tenant=" + lit(tenant) + " AND imei14="
                    + lit(imei) + " AND imsi <> " + lit(imsi) + " GROUP BY imsi ORDER BY last DESC LIMIT 20")) {
                if (sims.stream().noneMatch(x -> x.get("imsi").equals(r.get("imsi")))) {
                    sims.add(Map.of("imsi", r.get("imsi"), "lastSeen", Views.isoTime(r.get("last"))));
                }
            }
        }
        List<Map<String, Object>> devices = new ArrayList<>();
        List<Map<String, Object>> hist = q("SELECT at, old_value, new_value FROM changes WHERE tenant=" + lit(tenant) + " AND imsi=" + lit(imsi)
                + " AND field='IMEI' ORDER BY at");
        String start = iso(s.get("first_seen"));
        for (Map<String, Object> h : hist) {
            String old = Views.s(h.get("old_value"));
            if (!old.isEmpty()) {
                devices.add(device(old, start, Views.isoTime(h.get("at")), reveal));
            }
            start = Views.isoTime(h.get("at"));
        }
        if (!imei.isEmpty()) {
            devices.add(device(imei, iso(s.get("device_since")) != null ? iso(s.get("device_since")) : start, null, reveal));
        }
        java.util.Collections.reverse(devices);
        return Map.of("simsOnDevice", sims, "devicesForSim", devices);
    }

    private Map<String, Object> device(String imei, String from, String to, boolean reveal) {
        Map<String, Object> sum = catalog.summary(imei.length() >= 8 ? imei.substring(0, 8) : "");
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("imei", Views.maskImei(imei, reveal));
        m.put("tac", imei.length() >= 8 ? imei.substring(0, 8) : imei);
        m.put("name", sum == null ? "Unknown device" : sum.get("name"));
        m.put("from", from);
        m.put("to", to);
        return m;
    }

    // ---------------------------------------------------------------------------------- devices

    @GetMapping("/devices/imei/{imei}")
    public Map<String, Object> byImei(@PathVariable String imei, @RequestHeader(value = "X-DeviceLens-Roles", required = false) String roles) {
        String body = imei.replaceAll("\\D", "");
        if (body.length() < 14) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "IMEI needs at least 14 digits");
        }
        body = body.substring(0, 14);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("device", catalog.summary(body.substring(0, 8)));
        List<Map<String, Object>> cur = jdbc.queryForList("SELECT imsi, msisdn, last_seen, device_since, sv FROM subscriber WHERE tenant=? AND imei14=? "
                + "ORDER BY last_seen DESC LIMIT 1", tenant, body);
        if (!cur.isEmpty()) {
            out.put("currentSim", Map.of("imsi", cur.get(0).get("imsi"), "msisdn", Views.s(cur.get(0).get("msisdn"))));
        }
        List<Map<String, Object>> sims = new ArrayList<>();
        for (Map<String, Object> r : q("SELECT imsi, min(at) AS f, max(at) AS l FROM changes_by_imei WHERE tenant=" + lit(tenant) + " AND imei14="
                + lit(body) + " GROUP BY imsi ORDER BY f DESC LIMIT 50")) {
            sims.add(Map.of("imsi", r.get("imsi"), "from", Views.isoTime(r.get("f"))));
        }
        java.util.Set<Object> seen = new java.util.HashSet<>();
        sims.forEach(x -> seen.add(x.get("imsi")));
        // bounded: a placeholder or cloned IMEI can sit behind millions of SIMs
        jdbc.query("SELECT imsi, device_since FROM subscriber WHERE tenant=? AND imei14=? ORDER BY last_seen DESC LIMIT 200", rs -> {
            String imsi = rs.getString(1);
            java.sql.Timestamp since = rs.getTimestamp(2);
            if (seen.add(imsi)) {
                sims.add(Map.of("imsi", imsi, "from", since == null ? "" : since.toInstant().toString()));
            }
        }, tenant, body);
        out.put("sims", sims);
        out.put("simsTruncated", sims.size() >= 200);
        out.put("imei", Views.maskImei(body, reveal(roles)));
        List<Map<String, Object>> sv = new ArrayList<>();
        if (!cur.isEmpty()) {
            for (Map<String, Object> r : q("SELECT new_value AS sv, min(at) AS f FROM changes WHERE tenant=" + lit(tenant) + " AND imsi="
                    + lit(String.valueOf(cur.get(0).get("imsi"))) + " AND field='IMEISV' GROUP BY sv ORDER BY f DESC")) {
                sv.add(Map.of("sv", r.get("sv"), "from", Views.isoTime(r.get("f"))));
            }
            if (sv.isEmpty() && cur.get(0).get("sv") != null) {
                sv.add(Map.of("sv", cur.get(0).get("sv"), "from", iso(cur.get(0).get("device_since"))));
            }
        }
        out.put("softwareVersions", sv);
        return out;
    }

    @GetMapping("/search")
    public Map<String, Object> search(@RequestParam String q) {
        String v = q.trim();
        List<Map<String, Object>> subs = new ArrayList<>();
        List<Map<String, Object>> devices = new ArrayList<>();
        List<Map<String, Object>> models = new ArrayList<>();
        String d = v.replace("+", "").replace(" ", "");
        if (d.matches("\\d{4,20}")) {
            jdbc.query("SELECT imsi, msisdn FROM subscriber WHERE tenant=? AND (imsi=? OR msisdn=? OR imei14=?) LIMIT 10", rs -> {
                subs.add(Map.of("imsi", rs.getString(1), "msisdn", Views.s(rs.getString(2))));
            }, tenant, d, d, d.length() >= 14 ? d.substring(0, 14) : d);
            if (d.length() >= 6) {
                @SuppressWarnings("unchecked") List<Map<String, Object>> items = (List<Map<String, Object>>) catalog.page(d.substring(0, Math.min(8, d.length())), null, null, 0, 5).get("items");
                items.forEach(i -> devices.add(Map.of("tac", i.get("tac"), "name", Views.s(i.get("name")))));
            }
        } else if (v.length() >= 2) {
            jdbc.query("SELECT DISTINCT ON (coalesce(model_id, d.name)) coalesce(model_id, tac) AS id, coalesce(m.name, d.name) AS name, d.brand, d.tac "
                            + "FROM catalog_device d LEFT JOIN catalog_model m USING (model_id) "
                            + "WHERE lower(coalesce(d.brand,'') || ' ' || coalesce(d.name,'') || ' ' || coalesce(model_code,'')) LIKE ? LIMIT 10",
                    rs -> {
                        String name = rs.getString(2);
                        String brand = rs.getString(3);
                        models.add(Map.of("modelId", rs.getString(1), "name", brand != null && name != null && !name.toUpperCase().startsWith(brand.toUpperCase())
                                ? brand + " " + name : Views.s(name)));
                    }, "%" + v.toLowerCase() + "%");
        }
        return Map.of("subscribers", subs, "devices", devices, "models", models);
    }

    // ---------------------------------------------------------------------------------- helpers

    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(SubscriberApi.class);

    /** Set when any analytics section of the current request failed. */
    private static final ThreadLocal<Boolean> DEGRADED = ThreadLocal.withInitial(() -> false);

    /**
     * Optional page sections degrade to empty on an analytics error; the error is logged and the
     * response says it is incomplete, so an outage never reads as "no risk" or "no 5G use".
     */
    List<Map<String, Object>> q(String sql) {
        try {
            return ch.query(sql);
        } catch (RuntimeException e) {
            DEGRADED.set(true);
            log.warn("analytics query failed (section shown empty): {}", e.getMessage());
            return List.of();
        }
    }

    static String chTime(long ms) {
        return "toDateTime64(" + (ms / 1000.0) + ", 3)";
    }

    static long num(List<Map<String, Object>> r, String col) {
        if (r.isEmpty() || r.get(0).get(col) == null) {
            return 0;
        }
        Object o = r.get(0).get(col);
        return o instanceof Number n ? n.longValue() : Long.parseLong(String.valueOf(o));
    }
}
