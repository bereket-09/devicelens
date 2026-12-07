package com.devicelens.intelligence.api;

import com.devicelens.intelligence.cases.CaseService;
import com.devicelens.intelligence.ch.ClickHouse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static com.devicelens.intelligence.ch.ClickHouse.lit;

/**
 * Network-wide analytics from ClickHouse: the active base is subscribers seen within
 * {@code devicelens.insights.active-days} (default 30), joined to the catalog by TAC.
 */
@RestController
@RequestMapping("/api/v1/insights")
public class InsightsApi {

    private final ClickHouse ch;
    private final CaseService cases;
    private final String tenant;
    private final int activeDays;

    private final com.devicelens.intelligence.perf.QueryCache cache;

    public InsightsApi(ClickHouse ch, CaseService cases, @Value("${devicelens.tenant:lab}") String tenant,
                       @Value("${devicelens.insights.active-days:30}") int activeDays, com.devicelens.intelligence.perf.QueryCache cache) {
        this.cache = cache;
        this.ch = ch;
        this.cases = cases;
        this.tenant = tenant;
        this.activeDays = activeDays;
    }

    /** Active base, one row per IMSI, with catalog columns. */
    String base() {
        return "(SELECT s.imsi AS imsi, s.imei14 AS imei14, s.tac AS tac, s.rat_mask AS rat_mask, s.iot AS iot, s.roaming AS roaming, "
                + "s.first_seen AS first_seen, c.model_id AS model_id, c.brand AS brand, c.name AS name, c.device_type AS device_type, c.os AS os, "
                + "c.net_4g AS net_4g, c.net_5g AS net_5g, c.volte AS volte, c.vonr AS vonr, c.vowifi AS vowifi, c.esim AS esim, "
                + "c.supports_our_nr AS supports_our_nr, c.release_year AS release_year, c.tac != '' AS known "
                + "FROM (SELECT imsi, imei14, tac, rat_mask, iot, roaming, first_seen FROM subscriber_latest FINAL WHERE " + active() + ") s "
                // only the TACs on the network (thousands), not the whole GSMA catalog (hundreds of thousands)
                + "LEFT JOIN (SELECT tac, model_id, brand, name, device_type, os, net_4g, net_5g, volte, vonr, vowifi, esim, supports_our_nr, release_year "
                + "FROM catalog FINAL WHERE tac IN (SELECT tac FROM subscriber_latest WHERE " + active() + ")) c ON c.tac = s.tac)";
    }

    private String active() {
        return "tenant=" + lit(tenant) + " AND last_seen >= now() - INTERVAL " + activeDays + " DAY";
    }

    /**
     * Computes the dashboards once at startup and then every refresh period, so the first operator after a
     * restart (or after a quiet night) does not wait on the cold aggregation either.
     */
    // Warm at startup, then rarely: between warm-ups the cache refreshes only when someone reads it
    // (stale-while-revalidate), so an idle console costs ClickHouse nothing.
    @org.springframework.scheduling.annotation.Scheduled(initialDelayString = "${devicelens.insights.warm-initial-ms:20000}",
            fixedDelayString = "${devicelens.insights.warm-every-ms:900000}")
    public void warm() {
        try {
            overview();
            landscape();
            devices();
            readiness();
            trends(30);
        } catch (RuntimeException e) {
            log.debug("dashboard warm-up skipped: {}", e.getMessage());
        }
    }

    /** Serves {@code key} from the stale-while-revalidate cache and stamps when it was computed. */
    private Map<String, Object> cached(String key, java.util.function.Supplier<Map<String, Object>> compute) {
        Map<String, Object> v = cache.get(key, compute);
        Map<String, Object> out = new LinkedHashMap<>(v);
        out.put("asOf", Instant.ofEpochMilli(cache.computedAt(key)).toString());
        return out;
    }

    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(InsightsApi.class);

    List<Map<String, Object>> q(String sql) {
        try {
            return ch.query(sql);
        } catch (RuntimeException e) {
            // a dashboard of zeros during an outage reads as "nothing happened": answer 503 instead
            log.warn("insights query failed: {}", e.getMessage());
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE,
                    "analytics store unavailable; try again shortly");
        }
    }

    public static long n(Map<String, Object> r, String k) {
        Object o = r == null ? null : r.get(k);
        return o instanceof Number x ? x.longValue() : o == null ? 0 : Long.parseLong(String.valueOf(o));
    }

    static Map<String, Object> first(List<Map<String, Object>> r) {
        return r.isEmpty() ? Map.of() : r.get(0);
    }

    @GetMapping("/overview")
    public Map<String, Object> overview() {
        return cached("overview", this::computeOverview);
    }

    @SuppressWarnings("unchecked")
    Map<String, Object> computeOverview() {
        String t = lit(tenant);
        Object[] r = cache.all(
                () -> first(q("SELECT count() AS subs, uniqExactIf(imei14, imei14 != '') AS devices, uniqExactIf(model_id, model_id != '') AS models, "
                + "countIf(net_4g = 1) AS lteCap, countIf(net_4g = 1 AND bitTest(rat_mask, 3)) AS lteUsed, countIf(volte = 1) AS volteCap, "
                + "countIf(net_5g = 1) AS nrCap, countIf(net_5g = 1 AND bitTest(rat_mask, 4)) AS nrUsed, countIf(known) AS knownDev FROM " + base())),
                () -> first(q("SELECT countIf(type='DEVICE_CHANGE' AND subkind='UPGRADE') AS upgrades, countIf(type='DEVICE_CHANGE') AS changes, "
                + "countIf(type='SIM_SWAP') AS swaps FROM events FINAL WHERE tenant=" + t + " AND event_time >= today() AND shadow = 0")),
                () -> first(q("SELECT uniqExact(collector_id) AS collectors, uniqExact(site) AS sites FROM collector_stats WHERE window_start >= now() - INTERVAL 5 MINUTE")),
                () -> first(q("SELECT sum(published) / 60 AS ops FROM collector_stats WHERE window_start >= now() - INTERVAL 60 SECOND")),
                () -> q("SELECT type, count() AS count FROM events FINAL WHERE tenant=" + t
                        + " AND event_time >= today() AND shadow = 0 GROUP BY type ORDER BY count DESC"),
                () -> q("SELECT toStartOfHour(window_start) AS h, sum(published) AS o FROM collector_stats WHERE window_start >= now() - INTERVAL 24 HOUR GROUP BY h"),
                // last 24 h of events: prune to the partitions/days in range before FINAL
                () -> q("SELECT toStartOfHour(event_time) AS h, count() AS e FROM events FINAL WHERE tenant=" + t
                        + " AND toDate(event_time) >= yesterday() AND event_time >= now() - INTERVAL 24 HOUR AND shadow = 0 GROUP BY h"),
                () -> cases.open(tenant));
        Map<String, Object> b = (Map<String, Object>) r[0];
        Map<String, Object> todayKinds = (Map<String, Object>) r[1];
        Map<String, Object> sources = (Map<String, Object>) r[2];
        Map<String, Object> obs = (Map<String, Object>) r[3];
        List<Map<String, Object>> byType = (List<Map<String, Object>>) r[4];
        long today = byType.stream().mapToLong(x -> n(x, "count")).sum();
        List<Map<String, Object>> obsH = (List<Map<String, Object>>) r[5];
        List<Map<String, Object>> evH = (List<Map<String, Object>>) r[6];
        Map<String, long[]> hours = new java.util.TreeMap<>();
        obsH.forEach(x -> hours.computeIfAbsent(Views.isoTime(x.get("h")), k -> new long[2])[0] = n(x, "o"));
        evH.forEach(x -> hours.computeIfAbsent(Views.isoTime(x.get("h")), k -> new long[2])[1] = n(x, "e"));
        List<Map<String, Object>> last24 = new ArrayList<>();
        hours.forEach((h, v) -> last24.add(Map.of("hour", h, "observations", v[0], "events", v[1])));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("subscribers", n(b, "subs"));
        out.put("devices", n(b, "devices"));
        out.put("models", n(b, "models"));
        Object ops = obs.get("ops");
        out.put("obsPerSec", ops instanceof Number x ? Math.round(x.doubleValue() * 10) / 10.0 : 0);
        out.put("eventsToday", today);
        out.put("openCases", r[7]);
        out.put("readiness", Map.of(
                "lte", Map.of("capable", n(b, "lteCap"), "used", n(b, "lteUsed")),
                "volte", Map.of("capable", n(b, "volteCap"), "used", 0),
                "nr", Map.of("capable", n(b, "nrCap"), "used", n(b, "nrUsed"))));
        long subsN = Math.max(1, n(b, "subs"));
        out.put("catalogCoverage", Math.round(1000.0 * n(b, "knownDev") / subsN) / 1000.0);
        out.put("upgradesToday", n(todayKinds, "upgrades"));
        out.put("deviceChangesToday", n(todayKinds, "changes"));
        out.put("simSwapsToday", n(todayKinds, "swaps"));
        out.put("collectorsReporting", n(sources, "collectors"));
        out.put("sitesReporting", n(sources, "sites"));
        out.put("eventsByType", byType);
        out.put("last24h", last24);
        return out;
    }

    @GetMapping("/landscape")
    public Map<String, Object> landscape() {
        return cached("landscape", this::computeLandscape);
    }

    /** One scan of the active base grouped by model; type, brand and OS totals are folded from it in memory. */
    Map<String, Object> computeLandscape() {
        List<Map<String, Object>> rows = q("SELECT if(device_type = '', 'UNKNOWN', device_type) AS t, if(brand = '', 'Unknown', brand) AS b, "
                + "if(os = '', 'Unknown', os) AS o, if(model_id != '', model_id, name) AS mk, any(model_id) AS modelId, any(name) AS name, count() AS c "
                + "FROM " + base() + " GROUP BY t, b, o, mk");
        long total = 0;
        Map<String, Long> byType = new java.util.HashMap<>();
        Map<String, Long> byBrand = new java.util.HashMap<>();
        Map<String, Long> byOs = new java.util.HashMap<>();
        Map<String, Map<String, Object>> models = new java.util.HashMap<>();
        for (Map<String, Object> r : rows) {
            long c = n(r, "c");
            total += c;
            byType.merge(Views.s(r.get("t")), c, Long::sum);
            byBrand.merge(Views.s(r.get("b")), c, Long::sum);
            byOs.merge(Views.s(r.get("o")), c, Long::sum);
            String name = Views.s(r.get("name"));
            if (!name.isEmpty()) {
                Map<String, Object> m = models.computeIfAbsent(Views.s(r.get("mk")), k -> {
                    Map<String, Object> x = new LinkedHashMap<>();
                    x.put("modelId", r.get("modelId"));
                    x.put("name", name);
                    x.put("brand", Views.s(r.get("b")).equals("Unknown") ? "" : Views.s(r.get("b")));
                    x.put("count", 0L);
                    return x;
                });
                m.put("count", (Long) m.get("count") + c);
            }
        }
        long tot = total;
        List<Map<String, Object>> top = models.values().stream()
                .sorted(Comparator.comparingLong((Map<String, Object> m) -> (Long) m.get("count")).reversed()).limit(20)
                .map(m -> {
                    String name = Views.s(m.get("name"));
                    String brand = Views.s(m.get("brand"));
                    if (!brand.isEmpty() && !name.toUpperCase().startsWith(brand.toUpperCase())) {
                        m.put("name", brand + " " + name);
                    }
                    m.put("share", tot == 0 ? 0 : Math.round(10000.0 * (Long) m.get("count") / tot) / 10000.0);
                    return m;
                }).toList();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("total", total);
        out.put("byType", topN(byType, Integer.MAX_VALUE));
        out.put("byBrand", topN(byBrand, 15));
        out.put("byOs", topN(byOs, 10));
        out.put("topModels", top);
        return out;
    }

    /** Device analytics: the deep device page (brands, age, capability adoption, switching flows, momentum). */
    @GetMapping("/devices")
    public Map<String, Object> devices() {
        return cached("devices", this::computeDevices);
    }

    @SuppressWarnings("unchecked")
    Map<String, Object> computeDevices() {
        String t = lit(tenant);
        String b = base();
        String ev30 = "FROM events FINAL WHERE tenant=" + t + " AND type='DEVICE_CHANGE' AND shadow = 0 AND event_time >= now() - INTERVAL 30 DAY";
        // brand of the TACs in recent device changes (old and new handset)
        String evBrands = "(SELECT tac, if(brand = '', 'Unknown', brand) AS brand, model_id, name, release_year, net_5g FROM catalog FINAL WHERE tac IN "
                + "(SELECT tac " + ev30 + " UNION DISTINCT SELECT prev_tac " + ev30 + "))";
        Object[] r = cache.all(
                () -> first(q("SELECT count() AS subs, uniqExactIf(model_id, model_id != '') AS models, uniqExact(tac) AS tacs, countIf(known) AS known, "
                        + "countIf(device_type = 'SMARTPHONE') AS smart, countIf(device_type = 'FEATURE_PHONE') AS feature, "
                        + "countIf(device_type IN ('IOT_MODULE', 'ROUTER', 'MODEM', 'TABLET', 'WEARABLE')) AS other, "
                        + "avgIf(release_year, release_year >= 1995) AS avgYear, medianIf(release_year, release_year >= 1995) AS medYear, "
                        + "countIf(net_4g = 1) AS lteCap, countIf(net_4g = 1 AND bitTest(rat_mask, 3)) AS lteUsed, "
                        + "countIf(net_5g = 1) AS nrCap, countIf(net_5g = 1 AND bitTest(rat_mask, 4)) AS nrUsed, countIf(supports_our_nr = 1) AS ourNr, "
                        + "countIf(volte = 1) AS volte, countIf(vonr = 1) AS vonr, countIf(vowifi = 1) AS vowifi, countIf(esim = 1) AS esim, "
                        + "countIf(known AND net_4g = 0) AS legacy FROM " + b)),
                () -> q("SELECT if(brand = '', 'Unknown', brand) AS brand, count() AS n, round(avgIf(release_year, release_year >= 1995), 1) AS year, "
                        + "round(countIf(net_4g = 1) / count(), 4) AS lte, round(countIf(net_5g = 1) / count(), 4) AS nr, round(countIf(volte = 1) / count(), 4) AS volte, "
                        + "round(countIf(esim = 1) / count(), 4) AS esim, round(countIf(bitTest(rat_mask, 4)) / count(), 4) AS nrUse "
                        + "FROM " + b + " GROUP BY brand ORDER BY n DESC LIMIT 12"),
                () -> q("SELECT release_year AS year, count() AS n, countIf(net_5g = 1) AS nr FROM " + b + " WHERE release_year BETWEEN 1995 AND toYear(now()) + 1 GROUP BY year ORDER BY year"),
                () -> q("SELECT if(device_type = '', 'UNKNOWN', device_type) AS k, count() AS v FROM " + b + " GROUP BY k ORDER BY v DESC"),
                () -> q("SELECT if(os = '', 'Unknown', os) AS k, count() AS v FROM " + b + " GROUP BY k ORDER BY v DESC LIMIT 8"),
                () -> q("SELECT if(model_id != '', model_id, name) AS mk, any(model_id) AS modelId, any(name) AS name, any(brand) AS brand, count() AS n, "
                        + "any(release_year) AS year, any(net_5g) AS nr, any(volte) AS volte FROM " + b + " WHERE name != '' GROUP BY mk ORDER BY n DESC LIMIT 15"),
                // brand switching: old handset brand -> new handset brand over 30 days
                () -> q("SELECT ifNull(p.brand, 'Unknown') AS fromBrand, ifNull(c.brand, 'Unknown') AS toBrand, count() AS n FROM (SELECT tac, prev_tac " + ev30
                        + ") e LEFT JOIN " + evBrands + " p ON p.tac = e.prev_tac LEFT JOIN " + evBrands + " c ON c.tac = e.tac "
                        + "GROUP BY fromBrand, toBrand ORDER BY n DESC LIMIT 60 SETTINGS join_use_nulls = 1"),
                () -> q("SELECT if(subkind = '', 'UNKNOWN', subkind) AS k, count() AS v " + ev30 + " GROUP BY k ORDER BY v DESC"),
                () -> q("SELECT toString(toDate(event_time)) AS d, countIf(subkind = 'UPGRADE') AS upgrades, countIf(subkind = 'DOWNGRADE') AS downgrades, "
                        + "countIf(subkind NOT IN ('UPGRADE', 'DOWNGRADE')) AS other " + ev30 + " GROUP BY d ORDER BY d"),
                // models gaining the most new users in 30 days
                () -> q("SELECT if(c.model_id != '', c.model_id, c.name) AS mk, any(c.model_id) AS modelId, any(c.name) AS name, any(c.brand) AS brand, "
                        + "count() AS n, any(c.release_year) AS year, any(c.net_5g) AS nr FROM (SELECT tac " + ev30 + ") e INNER JOIN " + evBrands
                        + " c ON c.tac = e.tac WHERE c.name != '' GROUP BY mk ORDER BY n DESC LIMIT 10"));
        Map<String, Object> k = (Map<String, Object>) r[0];
        long subs = Math.max(1, n(k, "subs"));
        Map<String, Object> out = new LinkedHashMap<>();
        Map<String, Object> kpi = new LinkedHashMap<>(k);
        kpi.put("knownShare", Math.round(10000.0 * n(k, "known") / subs) / 10000.0);
        out.put("kpis", kpi);
        out.put("brands", r[1]);
        out.put("years", r[2]);
        out.put("byType", r[3]);
        out.put("byOs", r[4]);
        List<Map<String, Object>> models = new ArrayList<>();
        for (Map<String, Object> m : (List<Map<String, Object>>) r[5]) {
            Map<String, Object> x = new LinkedHashMap<>(m);
            x.put("name", displayName(Views.s(m.get("brand")), Views.s(m.get("name"))));
            x.put("share", Math.round(10000.0 * n(m, "n") / subs) / 10000.0);
            models.add(x);
        }
        out.put("topModels", models);
        out.put("switching", r[6]);
        out.put("changeKinds", r[7]);
        out.put("changesByDay", r[8]);
        List<Map<String, Object>> rising = new ArrayList<>();
        for (Map<String, Object> m : (List<Map<String, Object>>) r[9]) {
            Map<String, Object> x = new LinkedHashMap<>(m);
            x.put("name", displayName(Views.s(m.get("brand")), Views.s(m.get("name"))));
            rising.add(x);
        }
        out.put("rising", rising);
        return out;
    }

    static String displayName(String brand, String name) {
        return brand.isEmpty() || name.toLowerCase().startsWith(brand.toLowerCase()) ? name : brand + " " + name;
    }

    static Map<String, Long> topN(Map<String, Long> m, int n) {
        Map<String, Long> out = new LinkedHashMap<>();
        m.entrySet().stream().sorted(Map.Entry.<String, Long>comparingByValue().reversed()).limit(n).forEach(e -> out.put(e.getKey(), e.getValue()));
        return out;
    }

    static Map<String, Long> kv(List<Map<String, Object>> rows) {
        Map<String, Long> m = new LinkedHashMap<>();
        rows.forEach(r -> m.put(Views.s(r.get("k")), n(r, "v")));
        return m;
    }

    @GetMapping("/readiness")
    public Map<String, Object> readiness() {
        return cached("readiness", this::computeReadiness);
    }

    Map<String, Object> computeReadiness() {
        Map<String, Object> r = first(q("SELECT count() AS total, "
                + "countIf(net_4g = 1) AS lteCap, countIf(net_4g = 1 AND bitTest(rat_mask, 3)) AS lteUsed, countIf(NOT known) AS unknownDev, "
                + "countIf(volte = 1) AS volteCap, countIf(net_5g = 1) AS nrCap, countIf(net_5g = 1 AND bitTest(rat_mask, 4)) AS nrUsed, "
                + "countIf(supports_our_nr = 1) AS ourNr, countIf(supports_our_nr = 1 AND bitTest(rat_mask, 4)) AS ourNrUsed, "
                + "countIf(esim = 1) AS esimCap, countIf(vowifi = 1) AS vowifiCap, countIf(vonr = 1) AS vonrCap, "
                + "countIf(supports_our_nr = 1 AND NOT bitTest(rat_mask, 4)) AS gapNr, "
                + "countIf(net_4g = 1 AND NOT bitTest(rat_mask, 3) AND NOT bitTest(rat_mask, 4) AND (bitTest(rat_mask, 1) OR bitTest(rat_mask, 2))) AS gapLte, "
                + "countIf(known AND net_4g = 0 AND device_type IN ('SMARTPHONE','FEATURE_PHONE','')) AS legacy, "
                + "countIf(net_5g = 1 AND supports_our_nr = 0) AS bandGap, countIf(isNull(net_4g)) AS u4g, countIf(isNull(volte)) AS uvolte, countIf(isNull(net_5g)) AS u5g, "
                + "countIf(isNull(supports_our_nr)) AS uour, countIf(isNull(vonr)) AS uvonr, countIf(isNull(vowifi)) AS uvowifi, countIf(isNull(esim)) AS uesim FROM " + base()));
        long unknown = n(r, "unknownDev");
        List<Map<String, Object>> caps = new ArrayList<>();
        caps.add(cap("4G LTE", n(r, "lteCap"), n(r, "lteUsed"), n(r, "u4g")));
        caps.add(cap("VoLTE", n(r, "volteCap"), -1, n(r, "uvolte")));
        caps.add(cap("5G NR", n(r, "nrCap"), n(r, "nrUsed"), n(r, "u5g")));
        caps.add(cap("5G on our bands", n(r, "ourNr"), n(r, "ourNrUsed"), n(r, "uour")));
        caps.add(cap("VoNR", n(r, "vonrCap"), -1, n(r, "uvonr")));
        caps.add(cap("VoWiFi", n(r, "vowifiCap"), -1, n(r, "uvowifi")));
        caps.add(cap("eSIM", n(r, "esimCap"), -1, n(r, "uesim")));
        List<Map<String, Object>> gaps = List.of(
                Map.of("id", "nr-ready-not-on-nr", "name", "5G-ready on our bands, not using 5G", "count", n(r, "gapNr")),
                Map.of("id", "lte-on-legacy", "name", "4G devices seen only on 2G/3G", "count", n(r, "gapLte")),
                Map.of("id", "legacy-devices", "name", "2G/3G-only phones (sunset exposure)", "count", n(r, "legacy")),
                Map.of("id", "nr-band-gap", "name", "5G devices without our 5G bands", "count", n(r, "bandGap")),
                Map.of("id", "unknown-tac", "name", "Devices not in the catalog", "count", unknown));
        return Map.of("total", n(r, "total"), "capabilities", caps, "gaps", gaps);
    }

    static Map<String, Object> cap(String name, long capable, long used, long unknown) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("capability", name);
        m.put("capable", capable);
        m.put("used", used < 0 ? null : used);
        m.put("unknown", unknown);
        return m;
    }

    @GetMapping("/trends")
    public Map<String, Object> trends(@RequestParam(defaultValue = "30") int days) {
        int d = Math.min(Math.max(days, 1), 365);
        return cached("trends:" + d, () -> computeTrends(d));
    }

    Map<String, Object> computeTrends(int d) {
        Map<String, Map<String, Object>> byDay = new java.util.TreeMap<>();
        for (Map<String, Object> r : q("SELECT toString(toDate(event_time)) AS d, countIf(type='NEW_SUBSCRIBER') AS newSubscribers, "
                + "countIf(type='DEVICE_CHANGE') AS deviceChanges, countIf(type='DEVICE_CHANGE' AND subkind='UPGRADE') AS upgrades, "
                + "countIf(type='DEVICE_CHANGE' AND subkind='DOWNGRADE') AS downgrades, countIf(type='SIM_SWAP') AS simSwaps, "
                + "countIf(type IN (" + com.devicelens.intelligence.reports.ReportCatalog.FRAUD + ")) AS fraudEvents "
                + "FROM events FINAL WHERE tenant=" + lit(tenant) + " AND event_time >= today() - " + d + " AND shadow = 0 GROUP BY d ORDER BY d")) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("date", r.get("d"));
            for (String k : List.of("newSubscribers", "deviceChanges", "upgrades", "downgrades", "simSwaps", "fraudEvents")) {
                m.put(k, n(r, k));
            }
            byDay.put(String.valueOf(r.get("d")), m);
        }
        return Map.of("days", new ArrayList<>(byDay.values()));
    }

    @GetMapping("/data-quality")
    public Map<String, Object> dataQuality() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : q("SELECT collector_id, adapter, link, sum(received) AS rec, sum(published) AS pub, sum(deduplicated) AS dd, sum(errors) AS err, "
                + "sum(with_imsi) AS wi, sum(with_msisdn) AS wm, sum(with_imei) AS we, max(window_start) AS last, "
                + "greatest(1, dateDiff('second', min(window_start), max(window_start)) + 10) AS secs "
                + "FROM collector_stats WHERE window_start >= now() - INTERVAL 5 MINUTE GROUP BY collector_id, adapter, link ORDER BY pub DESC LIMIT 200")) {
            long rec = Math.max(1, n(r, "rec"));
            long wi = Math.max(1, n(r, "wi"));
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("collectorId", r.get("collector_id"));
            m.put("adapter", r.get("adapter"));
            m.put("link", r.get("link"));
            m.put("ratePerSec", Math.round(10.0 * n(r, "rec") / n(r, "secs")) / 10.0);
            m.put("completeness", Map.of("imsi", Math.round(1000.0 * n(r, "wi") / rec) / 1000.0, "msisdn", Math.round(1000.0 * n(r, "wm") / wi) / 1000.0,
                    "imei", Math.round(1000.0 * n(r, "we") / wi) / 1000.0));
            m.put("dedupRatio", Math.round(1000.0 * n(r, "dd") / rec) / 1000.0);
            m.put("errors", n(r, "err"));
            m.put("lastHeartbeat", Views.isoTime(r.get("last")));
            out.add(m);
        }
        return Map.of("collectors", out);
    }
}
