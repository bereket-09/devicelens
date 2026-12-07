package com.devicelens.intelligence.reports;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import static com.devicelens.intelligence.ch.ClickHouse.lit;

/**
 * The built-in report library. Every report is a parameterised ClickHouse query over the analytics
 * store, with column labels and a chart hint for the console. Parameters are validated before they
 * reach SQL (numbers clamped, text matched against a safe pattern).
 */
public final class ReportCatalog {

    /** Validated parameters. */
    public record Params(String tenant, int days, int limit, String area, String brand, String deviceType, int activeDays) {
        String areaFilter(String col) {
            return area == null ? "" : " AND " + col + " = " + lit(area);
        }

        String brandFilter(String col) {
            return brand == null ? "" : " AND " + col + " = " + lit(brand);
        }

        String typeFilter(String col) {
            return deviceType == null ? "" : " AND " + col + " = " + lit(deviceType);
        }
    }

    public record Param(String key, String label, String type, Object defaultValue) {
    }

    public record Column(String key, String label, String format) {
    }

    /** chart: bar | line | stacked | none; x = category/time column, y = value columns. */
    public record Chart(String type, String x, List<String> y) {
    }

    public record Report(String id, String title, String category, String description, String audience, List<Param> params, List<Column> columns,
                         Chart chart, Function<Params, String> sql) {
    }

    static final Param DAYS = new Param("days", "Period (days)", "number", 30);
    static final Param LIMIT = new Param("limit", "Rows", "number", 50);
    static final Param AREA = new Param("area", "Area (TAI/LAI)", "string", null);
    static final Param BRAND = new Param("brand", "Brand", "string", null);
    static final Param TYPE = new Param("deviceType", "Device type", "select:SMARTPHONE,FEATURE_PHONE,TABLET,ROUTER,MODEM,IOT_MODULE,WEARABLE", null);

    static Column c(String k, String l) {
        return new Column(k, l, "text");
    }

    static Column n(String k, String l) {
        return new Column(k, l, "number");
    }

    /** Distinct counts that overlap between rows (subscribers per week, per event type): shown as numbers, never totalled. */
    static Column u(String k, String l) {
        return new Column(k, l, "count");
    }

    /** Averages and ratios that must not be summed. */
    static Column dec(String k, String l) {
        return new Column(k, l, "decimal");
    }

    static Column pct(String k, String l) {
        return new Column(k, l, "percent");
    }

    static Column t(String k, String l) {
        return new Column(k, l, "time");
    }

    /** Active base joined with the catalog (same definition as the insights). */
    static String base(Params p) {
        return "(SELECT s.imsi AS imsi, s.msisdn AS msisdn, s.imei14 AS imei14, s.tac AS tac, s.rat_mask AS rat_mask, s.roaming AS roaming, s.iot AS iot, "
                + "s.area AS area, s.first_seen AS first_seen, s.last_seen AS last_seen, if(c.brand = '', 'Unknown', c.brand) AS brand, "
                + "if(c.name = '', concat('TAC ', s.tac), c.name) AS model, c.model_id AS model_id, if(c.device_type = '', 'UNKNOWN', c.device_type) AS device_type, "
                + "if(c.os = '', 'Unknown', c.os) AS os, c.release_year AS release_year, c.net_4g AS net_4g, c.net_5g AS net_5g, c.volte AS volte, "
                + "c.supports_our_nr AS our_nr, c.esim AS esim, c.vowifi AS vowifi, c.vonr AS vonr, c.tac != '' AS known "
                + "FROM (SELECT * FROM subscriber_latest FINAL WHERE tenant=" + lit(p.tenant()) + " AND last_seen >= now() - INTERVAL " + p.activeDays() + " DAY) s "
                + "LEFT JOIN (SELECT * FROM catalog FINAL) c ON c.tac = s.tac WHERE 1" + p.areaFilter("s.area") + p.brandFilter("c.brand") + p.typeFilter("c.device_type") + ")";
    }

    static String events(Params p, String types) {
        return "(SELECT * FROM events FINAL WHERE tenant=" + lit(p.tenant()) + " AND shadow = 0 AND event_time >= now() - INTERVAL " + p.days() + " DAY"
                + (types == null ? "" : " AND type IN (" + types + ")") + ")";
    }

    /** The fraud event types, one definition for reports and the overview trends. */
    public static final String FRAUD = "'SIM_HOPPING','IMEI_SHARED','SIM_BOX_SUSPECT','IOT_SIM_IN_HANDSET','BLOCKED_DEVICE','INVALID_IMEI','CUSTOM_RULE'";

    public static final Map<String, Report> ALL = new LinkedHashMap<>();

    static void add(Report r) {
        ALL.put(r.id(), r);
    }

    static {
        // ------------------------------------------------------------------------------ market
        add(new Report("device-landscape", "Device landscape", "Market", "Active base by brand and model with share, 5G capability and average device age.",
                "Marketing, product", List.of(AREA, TYPE, LIMIT),
                List.of(c("brand", "Brand"), c("model", "Model"), n("subscribers", "Subscribers"), pct("share", "Share"), pct("nr_capable", "5G-capable"),
                        dec("avg_age_years", "Avg. age (years)")),
                new Chart("bar", "model", List.of("subscribers")),
                p -> "SELECT brand, model, count() AS subscribers, round(count() / (SELECT count() FROM " + base(p) + "), 4) AS share, "
                        + "round(avg(net_5g), 3) AS nr_capable, round(avgIf(toYear(now()) - release_year, release_year > 1990), 1) AS avg_age_years FROM " + base(p)
                        + " GROUP BY brand, model ORDER BY subscribers DESC LIMIT " + p.limit()));
        add(new Report("brand-share", "Brand share", "Market", "Subscribers per brand, OS and device type.", "Marketing, partners", List.of(AREA, TYPE),
                List.of(c("brand", "Brand"), n("subscribers", "Subscribers"), pct("share", "Share"), n("smartphones", "Smartphones"), n("feature_phones", "Feature phones"),
                        n("other", "Other devices")),
                new Chart("bar", "brand", List.of("subscribers")),
                p -> "SELECT brand, count() AS subscribers, round(count() / (SELECT count() FROM " + base(p) + "), 4) AS share, countIf(device_type='SMARTPHONE') AS smartphones, "
                        + "countIf(device_type='FEATURE_PHONE') AS feature_phones, countIf(device_type NOT IN ('SMARTPHONE','FEATURE_PHONE')) AS other FROM " + base(p)
                        + " GROUP BY brand ORDER BY subscribers DESC LIMIT 30"));
        add(new Report("brand-migration", "Brand migration", "Market", "Device changes from one brand to another in the period: who wins customers from whom.",
                "Marketing, retail partners", List.of(DAYS, LIMIT),
                List.of(c("from_brand", "From brand"), c("to_brand", "To brand"), n("changes", "Changes"), n("upgrades", "Upgrades"), n("downgrades", "Downgrades")),
                new Chart("bar", "to_brand", List.of("changes")),
                p -> "SELECT if(pc.brand = '', 'Unknown', pc.brand) AS from_brand, if(nc.brand = '', 'Unknown', nc.brand) AS to_brand, count() AS changes, "
                        + "countIf(e.subkind = 'UPGRADE') AS upgrades, countIf(e.subkind = 'DOWNGRADE') AS downgrades FROM " + events(p, "'DEVICE_CHANGE'") + " e "
                        + "LEFT JOIN (SELECT tac, brand FROM catalog FINAL) pc ON pc.tac = e.prev_tac LEFT JOIN (SELECT tac, brand FROM catalog FINAL) nc ON nc.tac = e.tac "
                        + "GROUP BY from_brand, to_brand ORDER BY changes DESC LIMIT " + p.limit()));
        add(new Report("model-trends", "Model trends (weekly)", "Market", "Weekly active subscribers for the top models: rising and falling devices.",
                "Marketing, product", List.of(new Param("days", "Period (days)", "number", 84), LIMIT),
                List.of(c("week", "Week"), c("model", "Model"), u("subscribers", "Subscribers")),
                new Chart("line", "week", List.of("subscribers")),
                p -> "WITH top AS (SELECT tac FROM subscriber_daily WHERE tenant=" + lit(p.tenant()) + " AND date >= today() - " + p.days()
                        + " AND tac != '' GROUP BY tac ORDER BY uniqExact(imsi) DESC LIMIT " + Math.min(p.limit(), 25) + ") SELECT toString(toMonday(d.date)) AS week, if(c.name = '', concat('TAC ', d.tac), c.name) AS model, "
                        + "uniqExact(d.imsi) AS subscribers FROM subscriber_daily d LEFT JOIN (SELECT tac, name FROM catalog FINAL) c ON c.tac = d.tac WHERE d.tenant="
                        + lit(p.tenant()) + " AND d.date >= today() - " + p.days() + " AND d.tac != '' AND d.tac IN (SELECT tac FROM top) GROUP BY week, model ORDER BY week, subscribers DESC"));
        add(new Report("device-changes-daily", "Device changes per day", "Market", "Upgrades, downgrades and same-model swaps per day.", "Marketing, retail",
                List.of(DAYS),
                List.of(c("date", "Date"), n("changes", "All changes"), n("upgrades", "Upgrades"), n("downgrades", "Downgrades"), n("same_model", "Same model"),
                        n("new_subscribers", "New subscribers")),
                new Chart("stacked", "date", List.of("upgrades", "downgrades", "same_model")),
                p -> "SELECT toString(toDate(event_time)) AS date, countIf(type='DEVICE_CHANGE') AS changes, countIf(type='DEVICE_CHANGE' AND subkind='UPGRADE') AS upgrades, "
                        + "countIf(type='DEVICE_CHANGE' AND subkind='DOWNGRADE') AS downgrades, countIf(type='DEVICE_CHANGE' AND subkind='SAME_MODEL') AS same_model, "
                        + "countIf(type='NEW_SUBSCRIBER') AS new_subscribers FROM " + events(p, "'DEVICE_CHANGE','NEW_SUBSCRIBER'") + " GROUP BY date ORDER BY date"));

        // ----------------------------------------------------------------------------- network
        add(new Report("nr-readiness-by-area", "5G readiness by area", "Network", "Per area: devices that support our 5G bands, how many actually use 5G, and the gap.",
                "RAN planning, marketing", List.of(TYPE, LIMIT),
                List.of(c("area", "Area"), n("subscribers", "Subscribers"), n("our_nr_capable", "5G-ready (our bands)"), n("on_nr", "Using 5G"), n("gap", "Ready, not on 5G"),
                        pct("readiness", "Readiness")),
                new Chart("bar", "area", List.of("our_nr_capable", "on_nr")),
                p -> "SELECT if(area = '', 'unknown', area) AS area, count() AS subscribers, countIf(our_nr = 1) AS our_nr_capable, countIf(bitTest(rat_mask, 4)) AS on_nr, "
                        + "countIf(our_nr = 1 AND rat_mask != 0 AND NOT bitTest(rat_mask, 4)) AS gap, round(countIf(our_nr = 1) / count(), 4) AS readiness FROM " + base(p)
                        + " GROUP BY area ORDER BY gap DESC LIMIT " + p.limit()));
        add(new Report("legacy-sunset", "2G/3G sunset exposure", "Network", "Subscribers whose devices cannot use 4G, by area and brand: who must be migrated before a sunset.",
                "Network strategy, retail", List.of(AREA, LIMIT),
                List.of(c("area", "Area"), c("brand", "Brand"), n("subscribers", "Subscribers"), n("feature_phones", "Feature phones"), n("smartphones", "Smartphones")),
                new Chart("bar", "brand", List.of("subscribers")),
                p -> "SELECT if(area = '', 'unknown', area) AS area, brand, count() AS subscribers, countIf(device_type='FEATURE_PHONE') AS feature_phones, "
                        + "countIf(device_type='SMARTPHONE') AS smartphones FROM " + base(p) + " WHERE known AND net_4g = 0 AND iot = 0 "
                        + "GROUP BY area, brand ORDER BY subscribers DESC LIMIT " + p.limit()));
        add(new Report("volte-readiness", "VoLTE readiness", "Network", "VoLTE-capable devices still seen only on 2G/3G (CS voice): candidates for VoLTE enablement.",
                "Core network, marketing", List.of(AREA, LIMIT),
                List.of(c("model", "Model"), n("subscribers", "Subscribers"), n("volte_capable", "VoLTE-capable"), n("legacy_only", "Seen only on 2G/3G")),
                new Chart("bar", "model", List.of("legacy_only")),
                p -> "SELECT model, count() AS subscribers, countIf(volte = 1) AS volte_capable, countIf(volte = 1 AND (bitTest(rat_mask, 1) OR bitTest(rat_mask, 2)) AND NOT bitTest(rat_mask, 3) AND NOT bitTest(rat_mask, 4)) AS legacy_only FROM "
                        + base(p) + " GROUP BY model HAVING volte_capable > 0 ORDER BY legacy_only DESC LIMIT " + p.limit()));
        add(new Report("rat-mix-daily", "Radio access mix per day", "Network", "Subscribers active on each radio technology per day.", "RAN planning",
                List.of(DAYS),
                List.of(c("day", "Date"), n("geran", "2G"), n("utran", "3G"), n("eutran", "4G"), n("nr", "5G")),
                new Chart("stacked", "day", List.of("geran", "utran", "eutran", "nr")),
                p -> "SELECT toString(date) AS day, countIf(bitTest(rat_mask, 1)) AS geran, countIf(bitTest(rat_mask, 2)) AS utran, countIf(bitTest(rat_mask, 3)) AS eutran, "
                        + "countIf(bitTest(rat_mask, 4)) AS nr FROM subscriber_daily FINAL WHERE tenant=" + lit(p.tenant()) + " AND date >= today() - " + p.days()
                        + " GROUP BY day ORDER BY day"));
        add(new Report("roaming-devices", "Roamers by device", "Network", "Subscribers seen roaming, by brand and device type.", "Roaming, wholesale",
                List.of(LIMIT),
                List.of(c("brand", "Brand"), c("device_type", "Type"), n("roamers", "Roaming subscribers"), pct("nr_capable", "5G-capable")),
                new Chart("bar", "brand", List.of("roamers")),
                p -> "SELECT brand, device_type, count() AS roamers, round(avg(net_5g), 3) AS nr_capable FROM " + base(p) + " WHERE roaming = 1 GROUP BY brand, device_type "
                        + "ORDER BY roamers DESC LIMIT " + p.limit()));

        // ------------------------------------------------------------------------------- fraud
        add(new Report("fraud-summary", "Fraud summary", "Fraud & security", "Fraud events per type and day.", "Fraud, revenue assurance", List.of(DAYS),
                List.of(c("date", "Date"), n("sim_hopping", "SIM hopping"), n("imei_shared", "IMEI shared"), n("sim_box", "SIM box"), n("iot_theft", "IoT SIM in handset"),
                        n("blocked", "Blocked device"), n("invalid_imei", "Invalid IMEI")),
                new Chart("stacked", "date", List.of("sim_hopping", "imei_shared", "sim_box", "iot_theft", "blocked", "invalid_imei")),
                p -> "SELECT toString(toDate(event_time)) AS date, countIf(type='SIM_HOPPING') AS sim_hopping, countIf(type='IMEI_SHARED') AS imei_shared, "
                        + "countIf(type='SIM_BOX_SUSPECT') AS sim_box, countIf(type='IOT_SIM_IN_HANDSET') AS iot_theft, countIf(type='BLOCKED_DEVICE') AS blocked, "
                        + "countIf(type='INVALID_IMEI') AS invalid_imei FROM " + events(p, FRAUD) + " GROUP BY date ORDER BY date"));
        add(new Report("sim-swap-log", "SIM swap log", "Fraud & security", "Every SIM swap in the period with the old and new SIM, the source and confidence: for banks and regulators.",
                "Fraud, banking partners, regulator", List.of(DAYS, new Param("limit", "Rows", "number", 500)),
                List.of(t("at", "Time"), c("msisdn", "Number"), c("previous_imsi", "Previous IMSI"), c("imsi", "New IMSI"), c("device", "Device"), c("source", "Source"),
                        pct("confidence", "Confidence")),
                new Chart("none", null, List.of()),
                p -> "SELECT toString(e.event_time) AS at, e.msisdn AS msisdn, e.prev_imsi AS previous_imsi, e.imsi AS imsi, if(c.name = '', e.tac, c.name) AS device, "
                        + "e.adapter AS source, e.confidence AS confidence FROM " + events(p, "'SIM_SWAP'") + " e LEFT JOIN (SELECT tac, name FROM catalog FINAL) c ON c.tac = e.tac "
                        + "ORDER BY e.event_time DESC LIMIT " + p.limit()));
        add(new Report("sim-box-candidates", "SIM box candidates", "Fraud & security", "Devices that carried the most distinct SIMs in the period (interconnect bypass).",
                "Fraud, interconnect", List.of(new Param("days", "Period (days)", "number", 7), LIMIT),
                List.of(c("imei", "IMEI"), c("device", "Device"), u("sims", "Distinct SIMs"), n("events", "Events"), t("last_seen", "Last seen")),
                new Chart("bar", "imei", List.of("sims")),
                p -> "SELECT ch.new_value AS imei, if(c.name = '', substring(ch.new_value, 1, 8), c.name) AS device, uniqExact(ch.imsi) AS sims, count() AS events, "
                        + "toString(max(ch.at)) AS last_seen FROM changes ch LEFT JOIN (SELECT tac, name FROM catalog FINAL) c ON c.tac = substring(ch.new_value, 1, 8) "
                        + "WHERE ch.tenant=" + lit(p.tenant()) + " AND ch.field='IMEI' AND ch.at >= now() - INTERVAL " + p.days() + " DAY GROUP BY imei, device HAVING sims >= 3 "
                        + "ORDER BY sims DESC LIMIT " + p.limit()));
        add(new Report("top-offenders", "Top offending subscribers", "Fraud & security", "Subscribers with the most fraud events in the period.", "Fraud",
                List.of(DAYS, LIMIT),
                List.of(c("imsi", "IMSI"), c("msisdn", "Number"), n("events", "Fraud events"), c("types", "Types"), t("last_event", "Last event")),
                new Chart("bar", "imsi", List.of("events")),
                p -> "SELECT imsi, any(msisdn) AS msisdn, count() AS events, arrayStringConcat(groupUniqArray(type), ', ') AS types, toString(max(event_time)) AS last_event FROM "
                        + events(p, FRAUD) + " GROUP BY imsi ORDER BY events DESC LIMIT " + p.limit()));
        add(new Report("number-recycling", "Number recycling", "Fraud & security", "Numbers re-issued to new customers: notify banks and services still bound to the old owner.",
                "Banking partners, regulator", List.of(DAYS, new Param("limit", "Rows", "number", 500)),
                List.of(t("at", "Time"), c("msisdn", "Number"), c("previous_imsi", "Previous IMSI"), c("imsi", "New IMSI")),
                new Chart("none", null, List.of()),
                p -> "SELECT toString(event_time) AS at, msisdn, prev_imsi AS previous_imsi, imsi FROM " + events(p, "'NUMBER_RECYCLED'") + " ORDER BY event_time DESC LIMIT " + p.limit()));

        // -------------------------------------------------------------------------- operations
        add(new Report("eir-activity", "EIR activity", "Operations", "EIR answers per day and site: white, grey, black and the slowest answer.", "Core network, security",
                List.of(DAYS),
                List.of(c("date", "Date"), c("site", "Site"), n("answers", "Answers"), n("white", "White"), n("grey", "Grey"), n("black", "Black"), dec("p99_ms", "p99 (ms)")),
                new Chart("stacked", "date", List.of("white", "grey", "black")),
                p -> "SELECT toString(toDate(window_start)) AS date, site, sum(received) AS answers, sum(eir_white) AS white, sum(eir_grey) AS grey, sum(eir_black) AS black, "
                        + "round(max(p99_answer_ms), 2) AS p99_ms FROM collector_stats WHERE adapter = 'eir' AND window_start >= now() - INTERVAL " + p.days() + " DAY "
                        + "GROUP BY date, site ORDER BY date, site"));
        add(new Report("source-quality", "Data source quality", "Operations", "Per collector and link: volume, identifier completeness, de-duplication and errors.",
                "Operations, integration", List.of(new Param("days", "Period (days)", "number", 1)),
                List.of(c("collector", "Collector"), c("adapter", "Adapter"), c("link", "Link"), n("total", "Received"), pct("msisdn", "With number"), pct("imei", "With IMEI"),
                        pct("dedup", "De-duplicated"), n("error_count", "Errors")),
                new Chart("bar", "link", List.of("total")),
                p -> "SELECT collector_id AS collector, adapter, link, sum(s.received) AS total, round(sum(s.with_msisdn) / greatest(1, sum(s.with_imsi)), 4) AS msisdn, "
                        + "round(sum(s.with_imei) / greatest(1, sum(s.with_imsi)), 4) AS imei, round(sum(s.deduplicated) / greatest(1, sum(s.received)), 4) AS dedup, sum(s.errors) AS error_count "
                        + "FROM collector_stats s WHERE window_start >= now() - INTERVAL " + p.days() + " DAY AND adapter != 'eir' GROUP BY collector, adapter, link ORDER BY total DESC"));
        add(new Report("unknown-tacs", "Devices missing from the catalog", "Operations", "TACs seen on the network without a catalog entry, by subscribers: what to ask GSMA for.",
                "Catalog owner", List.of(LIMIT),
                List.of(c("tac", "TAC"), n("subscribers", "Subscribers"), t("first_seen", "First seen")),
                new Chart("bar", "tac", List.of("subscribers")),
                p -> "SELECT tac, count() AS subscribers, toString(min(first_seen)) AS first_seen FROM " + base(p) + " WHERE NOT known AND tac != '' GROUP BY tac "
                        + "ORDER BY subscribers DESC LIMIT " + p.limit()));
        add(new Report("iot-fleet", "IoT fleet", "Operations", "IoT and M2M SIMs: active count, device types and SIMs seen in handsets.", "IoT business",
                List.of(LIMIT),
                List.of(c("device_type", "Device type"), c("brand", "Module brand"), n("sims", "SIMs"), n("in_handsets", "In handsets")),
                new Chart("bar", "brand", List.of("sims")),
                p -> "SELECT device_type, brand, count() AS sims, countIf(device_type IN ('SMARTPHONE','FEATURE_PHONE','TABLET')) AS in_handsets FROM " + base(p)
                        + " WHERE iot = 1 GROUP BY device_type, brand ORDER BY sims DESC LIMIT " + p.limit()));

        // ----------------------------------------------------------------- market (round 3)
        add(new Report("device-age-profile", "Device age profile", "Market", "Active base by device age (years since the model's release): the size of the upgrade market.",
                "Marketing, retail, finance", List.of(AREA, BRAND, TYPE),
                List.of(c("age_band", "Device age"), n("subscribers", "Subscribers"), pct("share", "Share"), n("smartphones", "Smartphones"), pct("nr_capable", "5G-capable")),
                new Chart("bar", "age_band", List.of("subscribers")),
                p -> "SELECT multiIf(release_year < 1990, 'Unknown', toYear(now()) - release_year <= 1, '0-1 years', toYear(now()) - release_year <= 3, '2-3 years', "
                        + "toYear(now()) - release_year <= 5, '4-5 years', '6+ years') AS age_band, count() AS subscribers, round(count() / sum(count()) OVER (), 4) AS share, "
                        + "countIf(device_type = 'SMARTPHONE') AS smartphones, round(avg(net_5g), 3) AS nr_capable FROM " + base(p)
                        + " GROUP BY age_band ORDER BY min(if(release_year < 1990, 999, toYear(now()) - release_year))"));
        add(new Report("upgrade-candidates", "Upgrade candidates by area", "Market", "Per area: subscribers on smartphones four or more years old, on devices without 4G, and on 4G devices that cannot use our 5G.",
                "Marketing, retail", List.of(BRAND, LIMIT),
                List.of(c("area", "Area"), n("subscribers", "Subscribers"), n("old_smartphones", "Smartphones 4+ years"), n("no_4g", "No 4G"),
                        n("not_5g_ready", "4G but not 5G-ready"), pct("upgrade_share", "Upgrade candidates")),
                new Chart("bar", "area", List.of("old_smartphones", "no_4g", "not_5g_ready")),
                p -> "SELECT area, count() AS subscribers, countIf(device_type = 'SMARTPHONE' AND release_year > 1990 AND toYear(now()) - release_year >= 4) AS old_smartphones, "
                        + "countIf(net_4g = 0) AS no_4g, countIf(net_4g = 1 AND our_nr = 0) AS not_5g_ready, "
                        + "round((old_smartphones + no_4g) / greatest(1, subscribers), 4) AS upgrade_share FROM " + base(p)
                        + " WHERE area != '' GROUP BY area ORDER BY old_smartphones + no_4g DESC LIMIT " + p.limit()));
        add(new Report("os-mix", "Operating systems", "Market", "Subscribers per device OS with share, average device age and eSIM capability: for app, content and self-care planning.",
                "Digital, product, partners", List.of(AREA, TYPE),
                List.of(c("os", "OS"), n("subscribers", "Subscribers"), pct("share", "Share"), dec("avg_age_years", "Avg. age (years)"), pct("esim_capable", "eSIM-capable")),
                new Chart("bar", "os", List.of("subscribers")),
                p -> "SELECT os, count() AS subscribers, round(count() / sum(count()) OVER (), 4) AS share, "
                        + "round(avgIf(toYear(now()) - release_year, release_year > 1990), 1) AS avg_age_years, round(avg(esim), 3) AS esim_capable FROM " + base(p)
                        + " GROUP BY os ORDER BY subscribers DESC"));
        add(new Report("new-devices", "New devices on the network", "Market", "Device models first seen on the network in the period, by subscribers: launches and grey imports.",
                "Marketing, catalog owner, partners", List.of(DAYS, LIMIT),
                List.of(c("tac", "TAC"), c("brand", "Brand"), c("model", "Model"), n("subscribers", "Subscribers"), c("first_day", "First seen")),
                new Chart("bar", "model", List.of("subscribers")),
                p -> "SELECT d.tac AS tac, if(c.brand = '', 'Unknown', c.brand) AS brand, if(c.name = '', concat('TAC ', d.tac), c.name) AS model, d.subscribers AS subscribers, "
                        + "toString(d.first_day) AS first_day FROM (SELECT tac, min(date) AS first_day, uniqExact(imsi) AS subscribers FROM subscriber_daily WHERE tenant = "
                        + lit(p.tenant()) + " AND tac != '' GROUP BY tac HAVING first_day >= today() - " + p.days() + ") d LEFT JOIN (SELECT tac, brand, name FROM catalog FINAL) c "
                        + "ON c.tac = d.tac ORDER BY d.subscribers DESC LIMIT " + p.limit()));

        // ---------------------------------------------------------------- network (round 3)
        add(new Report("area-profile", "Area device profile", "Network", "Per area: smartphone share, device age and 4G/5G/VoLTE/VoWiFi/eSIM capability: one row per cell area for RAN and retail planning.",
                "RAN planning, retail, marketing", List.of(BRAND, TYPE, LIMIT),
                List.of(c("area", "Area"), n("subscribers", "Subscribers"), pct("smartphones", "Smartphones"), dec("avg_age_years", "Avg. age (years)"), pct("lte", "4G-capable"),
                        pct("our_nr", "5G-ready"), pct("volte", "VoLTE"), pct("vowifi", "VoWiFi"), pct("esim", "eSIM"), n("iot", "IoT SIMs")),
                new Chart("bar", "area", List.of("subscribers")),
                p -> "SELECT area, count() AS subscribers, round(countIf(device_type = 'SMARTPHONE') / count(), 4) AS smartphones, "
                        + "round(avgIf(toYear(now()) - release_year, release_year > 1990), 1) AS avg_age_years, round(avg(net_4g), 4) AS lte, round(avg(our_nr), 4) AS our_nr, "
                        + "round(avg(volte), 4) AS volte, round(avg(vowifi), 4) AS vowifi, round(avg(esim), 4) AS esim, countIf(iot = 1) AS iot FROM " + base(p)
                        + " WHERE area != '' GROUP BY area ORDER BY subscribers DESC LIMIT " + p.limit()));
        add(new Report("esim-readiness", "eSIM readiness", "Network", "eSIM-capable devices per brand and model: the addressable base for eSIM sales and digital onboarding.",
                "Digital, product", List.of(AREA, LIMIT),
                List.of(c("brand", "Brand"), c("model", "Model"), n("subscribers", "Subscribers"), n("esim_capable", "eSIM-capable"), n("unknown", "Capability unknown")),
                new Chart("bar", "model", List.of("esim_capable")),
                p -> "SELECT brand, model, count() AS subscribers, countIf(esim = 1) AS esim_capable, countIf(isNull(esim)) AS unknown FROM " + base(p)
                        + " GROUP BY brand, model ORDER BY esim_capable DESC, subscribers DESC LIMIT " + p.limit()));

        // --------------------------------------------------------------- fraud (round 3)
        add(new Report("fraud-by-area", "Fraud by area", "Fraud & security", "Fraud events per area (the subscriber's current area) and type: where to send field teams and where SIM boxes sit.",
                "Fraud, security, regional teams", List.of(DAYS, LIMIT),
                List.of(c("area", "Area"), n("events", "Fraud events"), u("subscribers", "Subscribers"), n("sim_box", "SIM box"), n("sim_hopping", "SIM hopping"),
                        n("imei_shared", "IMEI shared"), n("iot_theft", "IoT SIM in handset")),
                new Chart("bar", "area", List.of("sim_box", "sim_hopping", "imei_shared", "iot_theft")),
                p -> "SELECT if(s.area = '', 'Unknown', s.area) AS area, count() AS events, uniqExact(e.imsi) AS subscribers, countIf(e.type = 'SIM_BOX_SUSPECT') AS sim_box, "
                        + "countIf(e.type = 'SIM_HOPPING') AS sim_hopping, countIf(e.type = 'IMEI_SHARED') AS imei_shared, countIf(e.type = 'IOT_SIM_IN_HANDSET') AS iot_theft FROM "
                        + events(p, FRAUD) + " e LEFT JOIN (SELECT imsi, area FROM subscriber_latest FINAL WHERE tenant = " + lit(p.tenant()) + ") s ON s.imsi = e.imsi "
                        + "GROUP BY area ORDER BY events DESC LIMIT " + p.limit()));
        add(new Report("fraud-by-model", "Fraud by device model", "Fraud & security", "Device models involved in fraud events, against their share of the base: models favoured by fraudsters.",
                "Fraud, interconnect", List.of(DAYS, LIMIT),
                List.of(c("model", "Model"), n("events", "Fraud events"), u("subscribers", "Subscribers involved"), u("devices", "Devices"), c("types", "Types")),
                new Chart("bar", "model", List.of("events")),
                p -> "SELECT if(c.name = '', concat('TAC ', e.tac), c.name) AS model, count() AS events, uniqExact(e.imsi) AS subscribers, uniqExact(e.imei14) AS devices, "
                        + "arrayStringConcat(groupUniqArray(e.type), ', ') AS types FROM " + events(p, FRAUD) + " e LEFT JOIN (SELECT tac, name FROM catalog FINAL) c ON c.tac = e.tac "
                        + "WHERE e.tac != '' GROUP BY model ORDER BY events DESC LIMIT " + p.limit()));
        add(new Report("rule-performance", "Rule performance", "Fraud & security", "Every detection rule (built-in and custom): live and shadow events, subscribers affected and confidence. Use it to tune thresholds before going live.",
                "Fraud analysts, rule owners", List.of(new Param("days", "Period (days)", "number", 7)),
                List.of(c("type", "Event type"), c("rule", "Rule"), n("live_events", "Live events"), n("shadow_events", "Shadow events"), u("subscribers", "Subscribers"),
                        dec("avg_confidence", "Avg. confidence"), t("last_event", "Last event")),
                new Chart("bar", "type", List.of("live_events", "shadow_events")),
                p -> "SELECT type, if(rule_id = '', '(built-in)', rule_id) AS rule, countIf(shadow = 0) AS live_events, countIf(shadow = 1) AS shadow_events, uniqExact(imsi) AS subscribers, "
                        + "round(avg(confidence), 2) AS avg_confidence, toString(max(event_time)) AS last_event FROM events FINAL WHERE tenant = " + lit(p.tenant())
                        + " AND event_time >= now() - INTERVAL " + p.days() + " DAY GROUP BY type, rule ORDER BY count() DESC"));

        // ---------------------------------------------------------- operations (round 3)
        add(new Report("dormant-sims", "Dormant SIMs", "Operations", "SIMs not seen for 30-90 days and for over 90 days, by area and device type: churn, reclamation and number-recycling planning.",
                "Customer base management, finance", List.of(LIMIT),
                List.of(c("area", "Area"), c("device_type", "Device type"), n("dormant_30_90", "Silent 30-90 days"), n("dormant_90", "Silent 90+ days"), n("active", "Active")),
                new Chart("bar", "area", List.of("dormant_30_90", "dormant_90")),
                p -> "SELECT if(s.area = '', 'Unknown', s.area) AS area, if(c.device_type = '', 'UNKNOWN', c.device_type) AS device_type, "
                        + "countIf(s.last_seen < now() - INTERVAL 30 DAY AND s.last_seen >= now() - INTERVAL 90 DAY) AS dormant_30_90, "
                        + "countIf(s.last_seen < now() - INTERVAL 90 DAY) AS dormant_90, countIf(s.last_seen >= now() - INTERVAL 30 DAY) AS active "
                        + "FROM (SELECT area, tac, last_seen FROM subscriber_latest FINAL WHERE tenant = " + lit(p.tenant()) + ") s "
                        + "LEFT JOIN (SELECT tac, device_type FROM catalog FINAL) c ON c.tac = s.tac GROUP BY area, device_type "
                        + "HAVING dormant_30_90 + dormant_90 > 0 ORDER BY dormant_30_90 + dormant_90 DESC LIMIT " + p.limit()));
        add(new Report("event-types", "Detection events by type", "Operations", "Every event type the platform produced in the period with volume, subscribers and the latest occurrence.",
                "Operations, product owner", List.of(DAYS),
                List.of(c("type", "Event type"), c("severity", "Severity"), n("events", "Events"), u("subscribers", "Subscribers"), t("first_event", "First"), t("last_event", "Last")),
                new Chart("bar", "type", List.of("events")),
                p -> "SELECT type, any(severity) AS severity, count() AS events, uniqExact(imsi) AS subscribers, toString(min(event_time)) AS first_event, "
                        + "toString(max(event_time)) AS last_event FROM " + events(p, null) + " GROUP BY type ORDER BY events DESC"));
        add(new Report("binding-quality", "Identity binding quality", "Operations", "Subscribers by binding state (confirmed, inferred, conflict, no number) per device type: how complete the IMSI-number-IMEI triplet is.",
                "Operations, integration, data protection", List.of(),
                List.of(c("binding_state", "Binding state"), c("device_type", "Device type"), n("subscribers", "Subscribers"), pct("share", "Share")),
                new Chart("bar", "binding_state", List.of("subscribers")),
                p -> "SELECT if(s.binding_state = '', 'UNKNOWN', s.binding_state) AS binding_state, if(c.device_type = '', 'UNKNOWN', c.device_type) AS device_type, "
                        + "count() AS subscribers, round(count() / sum(count()) OVER (), 4) AS share FROM (SELECT binding_state, tac FROM subscriber_latest FINAL WHERE tenant = "
                        + lit(p.tenant()) + " AND last_seen >= now() - INTERVAL " + p.activeDays() + " DAY) s LEFT JOIN (SELECT tac, device_type FROM catalog FINAL) c ON c.tac = s.tac "
                        + "GROUP BY binding_state, device_type ORDER BY subscribers DESC"));
    }

    private ReportCatalog() {
    }
}
