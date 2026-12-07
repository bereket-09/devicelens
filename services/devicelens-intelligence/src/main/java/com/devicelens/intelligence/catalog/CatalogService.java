package com.devicelens.intelligence.catalog;

import com.devicelens.core.Topics;
import com.devicelens.intelligence.ch.ClickHouse;
import com.devicelens.intelligence.catalog.CatalogImporter.Device;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Service;

import java.io.BufferedReader;
import java.nio.charset.StandardCharsets;
import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Device catalog: TAC rows and model specs in Postgres, a small slice published on {@code dmc.catalog}
 * for the Detection Engine, and a copy in ClickHouse for analytics joins. GSMA rows win over open
 * data for the same TAC; manual overrides win over both and survive re-imports.
 */
@Service
public class CatalogService {

    private static final Logger log = LoggerFactory.getLogger(CatalogService.class);

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final KafkaTemplate<String, byte[]> kafka;
    private final ClickHouse ch;
    private final Set<String> ourNrBands;
    private final ImageStore images;
    private final Map<String, Map<String, Object>> summaryCache = new ConcurrentHashMap<>();

    public CatalogService(JdbcTemplate jdbc, ObjectMapper json, KafkaTemplate<String, byte[]> kafka, ClickHouse ch,
                          @Value("${devicelens.network.nr-bands:n78,n41,n28}") List<String> ourNrBands,
                          ImageStore images) {
        this.jdbc = jdbc;
        this.json = json;
        this.kafka = kafka;
        this.ch = ch;
        this.ourNrBands = new HashSet<>(ourNrBands);
        this.images = images;
    }

    public Set<String> ourNrBands() {
        return ourNrBands;
    }

    // ------------------------------------------------------------------------------------- imports

    public Map<String, Object> importDevices(BufferedReader in, String format) throws Exception {
        List<Device> batch = new ArrayList<>(2000);
        int[] counts = new int[2]; // inserted+updated, kept (gsma protected)
        CatalogImporter.Result r = new CatalogImporter(json).read(in, format, d -> {
            batch.add(d);
            if (batch.size() == 2000) {
                counts[0] += upsert(batch);
                batch.clear();
            }
        });
        counts[0] += upsert(batch);
        summaryCache.clear();
        totals.invalidateAll();
        int published = publishAll();
        refreshClickHouse();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("imported", r.read());
        out.put("written", counts[0]);
        out.put("skipped", r.skipped() + (r.read() - counts[0]));
        out.put("unmappedColumns", r.unmappedColumns());
        out.put("published", published);
        return out;
    }

    /** Upserts; an open-data row never replaces a GSMA row for the same TAC. */
    int upsert(List<Device> rows) {
        if (rows.isEmpty()) {
            return 0;
        }
        int[] n = jdbc.batchUpdate("""
                INSERT INTO catalog_device (tac, model_id, brand, name, model_code, device_type, os, release_year,
                  net_2g, net_3g, net_4g, net_5g, volte, vonr, vowifi, esim, nfc, dual_sim, wifi, nr_bands, lte_bands, tags,
                  evidence, origin, sources, updated_at)
                VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?::jsonb, now())
                ON CONFLICT (tac) DO UPDATE SET
                  model_id = coalesce(EXCLUDED.model_id, catalog_device.model_id),
                  brand = coalesce(EXCLUDED.brand, catalog_device.brand), name = coalesce(EXCLUDED.name, catalog_device.name),
                  model_code = coalesce(EXCLUDED.model_code, catalog_device.model_code),
                  device_type = coalesce(EXCLUDED.device_type, catalog_device.device_type), os = coalesce(EXCLUDED.os, catalog_device.os),
                  release_year = coalesce(EXCLUDED.release_year, catalog_device.release_year),
                  net_2g = coalesce(EXCLUDED.net_2g, catalog_device.net_2g), net_3g = coalesce(EXCLUDED.net_3g, catalog_device.net_3g),
                  net_4g = coalesce(EXCLUDED.net_4g, catalog_device.net_4g), net_5g = coalesce(EXCLUDED.net_5g, catalog_device.net_5g),
                  volte = coalesce(EXCLUDED.volte, catalog_device.volte), vonr = coalesce(EXCLUDED.vonr, catalog_device.vonr),
                  vowifi = coalesce(EXCLUDED.vowifi, catalog_device.vowifi), esim = coalesce(EXCLUDED.esim, catalog_device.esim),
                  nfc = coalesce(EXCLUDED.nfc, catalog_device.nfc), dual_sim = coalesce(EXCLUDED.dual_sim, catalog_device.dual_sim),
                  wifi = coalesce(EXCLUDED.wifi, catalog_device.wifi),
                  nr_bands = CASE WHEN cardinality(EXCLUDED.nr_bands) > 0 THEN EXCLUDED.nr_bands ELSE catalog_device.nr_bands END,
                  lte_bands = CASE WHEN cardinality(EXCLUDED.lte_bands) > 0 THEN EXCLUDED.lte_bands ELSE catalog_device.lte_bands END,
                  tags = CASE WHEN cardinality(EXCLUDED.tags) > 0 THEN EXCLUDED.tags ELSE catalog_device.tags END,
                  evidence = EXCLUDED.evidence, origin = EXCLUDED.origin,
                  sources = catalog_device.sources || EXCLUDED.sources, updated_at = now()
                WHERE catalog_device.origin <> 'gsma' OR EXCLUDED.origin = 'gsma'
                """, rows, rows.size(), (ps, d) -> {
            int i = 1;
            ps.setString(i++, d.tac());
            ps.setString(i++, d.modelId());
            ps.setString(i++, d.brand());
            ps.setString(i++, d.name());
            ps.setString(i++, d.modelCode());
            ps.setString(i++, d.deviceType());
            ps.setString(i++, d.os());
            ps.setObject(i++, d.releaseYear());
            for (Boolean b : new Boolean[]{d.net2g(), d.net3g(), d.net4g(), d.net5g(), d.volte(), d.vonr(), d.vowifi(), d.esim(), d.nfc(), d.dualSim()}) {
                ps.setObject(i++, b);
            }
            ps.setString(i++, d.wifi());
            ps.setArray(i++, ps.getConnection().createArrayOf("text", d.nrBands().toArray()));
            ps.setArray(i++, ps.getConnection().createArrayOf("int4", d.lteBands().toArray()));
            ps.setArray(i++, ps.getConnection().createArrayOf("text", d.tags().toArray()));
            ps.setString(i++, d.evidence());
            ps.setString(i++, d.origin());
            try {
                ps.setString(i, json.writeValueAsString(d.sources() == null ? Map.of() : d.sources()));
            } catch (Exception e) {
                ps.setString(i, "{}");
            }
        })[0];
        int written = 0;
        for (int x : n) {
            written += Math.max(0, x);
        }
        return written;
    }

    /** models.jsonl from tools/catalog-builder: specs per model id (screen, chipset, cameras, image …). */
    public int importModels(BufferedReader in) throws Exception {
        List<Object[]> rows = new ArrayList<>();
        String line;
        int n = 0;
        while ((line = in.readLine()) != null) {
            if (line.isBlank()) {
                continue;
            }
            JsonNode m = json.readTree(line);
            JsonNode specs = m.path("specs");
            rows.add(new Object[]{m.path("id").asText(), m.path("category").asText(null), CatalogImporter.title(m.path("brand").asText(null)),
                    specs.path("name").asText(null), json.writeValueAsString(specs)});
            if (rows.size() == 1000) {
                n += flushModels(rows);
            }
        }
        n += flushModels(rows);
        int filled = fillFromModels();
        log.info("models imported: {}; TAC rows filled from model specs: {}", n, filled);
        summaryCache.clear();
        totals.invalidateAll();
        refreshClickHouse();
        return n;
    }

    private int flushModels(List<Object[]> rows) {
        if (rows.isEmpty()) {
            return 0;
        }
        jdbc.batchUpdate("INSERT INTO catalog_model (model_id, category, brand, name, specs) VALUES (?,?,?,?,?::jsonb) "
                + "ON CONFLICT (model_id) DO UPDATE SET category=EXCLUDED.category, brand=EXCLUDED.brand, name=EXCLUDED.name, specs=EXCLUDED.specs, updated_at=now()", rows);
        int n = rows.size();
        rows.clear();
        return n;
    }

    /** Publishes the detector's slice of every TAC on the compacted dmc.catalog topic. */
    public int publishAll() {
        int[] n = {0};
        jdbc.query("SELECT d.tac, d.brand, coalesce(m.name, d.name) AS name, d.model_id, d.device_type, d.release_year, d.net_5g, d.net_4g, d.override "
                + "FROM catalog_device d LEFT JOIN catalog_model m USING (model_id)", rs -> {
            Map<String, Object> e = new LinkedHashMap<>();
            e.put("tac", rs.getString("tac"));
            e.put("brand", rs.getString("brand"));
            e.put("name", rs.getString("name"));
            e.put("modelId", rs.getString("model_id"));
            e.put("deviceType", rs.getString("device_type"));
            e.put("releaseYear", rs.getObject("release_year"));
            e.put("nr", rs.getObject("net_5g"));
            e.put("lte", rs.getObject("net_4g"));
            applyOverride(e, rs.getString("override"));
            try {
                kafka.send(new ProducerRecord<>(Topics.CATALOG.name(), rs.getString("tac"), json.writeValueAsBytes(e)));
                n[0]++;
            } catch (Exception ex) {
                log.warn("cannot publish TAC {}", rs.getString("tac"));
            }
        });
        kafka.flush();
        return n[0];
    }

    /** Replaces the ClickHouse copy used by insights joins. */
    public void refreshClickHouse() {
        try {
            long version = System.currentTimeMillis();
            List<Map<String, Object>> batch = new ArrayList<>(10_000);
            jdbc.query("SELECT d.tac, d.model_id, d.brand, CASE WHEN m.name IS NOT NULL AND d.brand IS NOT NULL AND position(lower(d.brand) in lower(m.name)) = 0 "
                    + "THEN d.brand || ' ' || m.name ELSE coalesce(m.name, d.name) END AS name, d.device_type, d.os, d.release_year, d.net_4g, d.net_5g, d.volte, d.vonr, d.vowifi, "
                    + "d.esim, d.nr_bands, d.evidence FROM catalog_device d LEFT JOIN catalog_model m USING (model_id)", rs -> {
                Map<String, Object> r = new LinkedHashMap<>();
                r.put("tac", rs.getString("tac"));
                r.put("model_id", nz(rs.getString("model_id")));
                r.put("brand", nz(rs.getString("brand")));
                r.put("name", nz(rs.getString("name")));
                r.put("device_type", nz(rs.getString("device_type")));
                r.put("os", osFamily(rs.getString("os")));
                r.put("release_year", rs.getInt("release_year"));
                r.put("net_4g", tri(rs, "net_4g"));
                r.put("net_5g", tri(rs, "net_5g"));
                r.put("volte", tri(rs, "volte"));
                r.put("vonr", tri(rs, "vonr"));
                r.put("vowifi", tri(rs, "vowifi"));
                r.put("esim", tri(rs, "esim"));
                List<String> bands = arr(rs.getArray("nr_bands"));
                Integer ourNr = null;
                if (!bands.isEmpty()) {
                    ourNr = supportsOurNr(bands) ? 1 : 0;
                } else if (Boolean.FALSE.equals(rs.getObject("net_5g"))) {
                    ourNr = 0;
                }
                r.put("supports_our_nr", ourNr);
                r.put("evidence", rs.getString("evidence"));
                r.put("version", version);
                batch.add(r);
                if (batch.size() == 10_000) {
                    insertCh(batch);
                }
            });
            insertCh(batch);
            ch.execute("OPTIMIZE TABLE catalog FINAL");
        } catch (Exception e) {
            log.warn("ClickHouse catalog refresh failed: {}", e.getMessage());
        }
    }

    private void insertCh(List<Map<String, Object>> batch) {
        try {
            ch.insert("catalog", batch);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        batch.clear();
    }

    static Integer tri(java.sql.ResultSet rs, String col) throws SQLException {
        Object o = rs.getObject(col);
        return o == null ? null : Boolean.TRUE.equals(o) ? 1 : 0;
    }

    /**
     * Fills TAC-level gaps from the model's specs (open data, evidence stays "inferred"): many TAC
     * sources name the model but carry no radio facts, while the model record does.
     */
    public int fillFromModels() {
        return jdbc.update("""
                UPDATE catalog_device d SET
                  net_2g = coalesce(d.net_2g, spec_bool(m.specs->>'net_2g')),
                  net_3g = coalesce(d.net_3g, spec_bool(m.specs->>'net_3g')),
                  net_4g = coalesce(d.net_4g, spec_bool(m.specs->>'net_4g')),
                  net_5g = coalesce(d.net_5g, spec_bool(m.specs->>'net_5g')),
                  volte  = coalesce(d.volte, spec_bool(m.specs->>'volte')),
                  nfc    = coalesce(d.nfc, spec_bool(m.specs->>'nfc')),
                  nr_bands = CASE WHEN cardinality(d.nr_bands) = 0 AND jsonb_typeof(m.specs->'nr_bands') = 'array'
                                  THEN ARRAY(SELECT jsonb_array_elements_text(m.specs->'nr_bands')) ELSE d.nr_bands END,
                  evidence = CASE WHEN d.evidence = 'observed' THEN 'inferred' ELSE d.evidence END
                FROM catalog_model m
                WHERE m.model_id = d.model_id AND d.origin <> 'gsma'
                  AND (d.net_4g IS NULL OR d.net_5g IS NULL OR d.volte IS NULL OR cardinality(d.nr_bands) = 0)
                """);
    }

    static String osFamily(String os) {
        if (os == null) {
            return "";
        }
        String o = os.toLowerCase();
        return o.startsWith("android") ? "Android" : o.startsWith("ios") || o.startsWith("ipados") ? "iOS" : o.contains("kai") ? "KaiOS"
                : o.contains("feature") ? "Feature phone" : os;
    }

    // --------------------------------------------------------------------------------------- reads

    public boolean supportsOurNr(List<String> bands) {
        return bands.stream().anyMatch(ourNrBands::contains);
    }

    private static final String SUMMARY_SQL = "SELECT d.*, m.name AS model_name, m.specs::text AS specs FROM catalog_device d LEFT JOIN catalog_model m USING (model_id) ";

    /** DeviceSummary (CONTRACTS.md §3) for a TAC, or null when the TAC is unknown. */
    public Map<String, Object> summary(String tac) {
        if (tac == null || tac.length() != 8) {
            return null;
        }
        Map<String, Object> hit = summaryCache.get(tac);
        if (hit != null) {
            return hit;
        }
        List<Map<String, Object>> r = jdbc.query(SUMMARY_SQL + "WHERE d.tac=?", (rs, i) -> toSummary(rs), tac);
        if (r.isEmpty()) {
            return null;
        }
        if (summaryCache.size() > 50_000) {
            summaryCache.clear();
        }
        summaryCache.put(tac, r.get(0));
        return r.get(0);
    }

    /** Totals per filter for 60 s: paging through the catalog must not recount 300K rows per page. */
    private final com.github.benmanes.caffeine.cache.Cache<String, Long> totals = com.github.benmanes.caffeine.cache.Caffeine.newBuilder()
            .maximumSize(1_000).expireAfterWrite(java.time.Duration.ofSeconds(60)).build();

    public Map<String, Object> page(String q, String type, String evidence, int page, int size) {
        StringBuilder where = new StringBuilder("WHERE true");
        List<Object> args = new ArrayList<>();
        if (q != null && !q.isBlank()) {
            if (q.matches("\\d{6,8}")) {
                // a range, not LIKE 'x%': the primary key serves it under any collation
                where.append(" AND d.tac BETWEEN ? AND ?");
                args.add(q);
                args.add((q + "99999999").substring(0, 8));
            } else {
                where.append(" AND lower(coalesce(d.brand,'') || ' ' || coalesce(d.name,'') || ' ' || coalesce(d.model_code,'')) LIKE ?");
                args.add("%" + q.toLowerCase() + "%");
            }
        }
        if (type != null && !type.isBlank()) {
            where.append(" AND device_type = ?");
            args.add(type);
        }
        if (evidence != null && !evidence.isBlank()) {
            where.append(" AND evidence = ?");
            args.add(evidence);
        }
        String countKey = where + "|" + args;
        Long total = totals.get(countKey, k -> jdbc.queryForObject("SELECT count(*) FROM catalog_device d " + where, Long.class, args.toArray()));
        List<Object> a2 = new ArrayList<>(args);
        a2.add(size);
        a2.add((long) page * size);
        List<Map<String, Object>> items = jdbc.query(SUMMARY_SQL + where + " ORDER BY d.release_year DESC NULLS LAST, d.tac LIMIT ? OFFSET ?",
                (rs, i) -> toSummary(rs), a2.toArray());
        return Map.of("items", items, "total", total == null ? 0 : total, "page", page, "size", size);
    }

    public Map<String, Object> override(String tac, Map<String, Object> fields) throws Exception {
        jdbc.update("UPDATE catalog_device SET override = coalesce(override, '{}'::jsonb) || ?::jsonb, origin = CASE WHEN origin='lab' THEN 'manual' ELSE origin END, "
                + "updated_at = now() WHERE tac = ?", json.writeValueAsString(fields), tac);
        summaryCache.remove(tac);
        Map<String, Object> s = summary(tac);
        if (s != null) {
            Map<String, Object> e = new LinkedHashMap<>();
            e.put("tac", tac);
            e.put("brand", s.get("brand"));
            e.put("name", s.get("name"));
            e.put("modelId", s.get("modelId"));
            e.put("deviceType", s.get("deviceType"));
            e.put("releaseYear", s.get("releaseYear"));
            e.put("nr", ((Map<?, ?>) ((Map<?, ?>) s.get("caps")).get("nr")).get("value"));
            e.put("lte", ((Map<?, ?>) ((Map<?, ?>) s.get("caps")).get("lte")).get("value"));
            kafka.send(new ProducerRecord<>(Topics.CATALOG.name(), tac, json.writeValueAsBytes(e)));
        }
        return s;
    }

    /** Model page data: specs grouped, TACs, model codes. */
    public Map<String, Object> model(String modelId) {
        List<Map<String, Object>> tacs = jdbc.query(SUMMARY_SQL + "WHERE d.model_id=? ORDER BY d.tac", (rs, i) -> toSummary(rs), modelId);
        if (tacs.isEmpty()) {
            return null;
        }
        Map<String, Object> out = new LinkedHashMap<>(tacs.get(0));
        out.put("tacs", tacs.stream().map(t -> t.get("tac")).toList());
        out.put("modelCodes", tacs.stream().map(t -> t.get("modelCode")).filter(x -> x != null).distinct().toList());
        String specs = jdbc.query("SELECT specs::text FROM catalog_model WHERE model_id=?", rs -> rs.next() ? rs.getString(1) : null, modelId);
        out.put("specs", groupSpecs(specs));
        List<Map<String, Object>> src = new ArrayList<>();
        src.add(Map.of("fact", "TAC allocation", "value", tacs.size() + " TACs", "source", tacs.get(0).get("origin").equals("gsma") ? "GSMA" : "open TAC data", "evidence",
                tacs.get(0).get("origin").equals("gsma") ? "confirmed" : "observed"));
        src.add(Map.of("fact", "Specifications", "value", specs == null ? "none" : "model specs", "source", "catalog-builder (open data)", "evidence", "inferred"));
        out.put("sources", src);
        return out;
    }

    Map<String, Map<String, String>> groupSpecs(String specsJson) {
        Map<String, Map<String, String>> g = new LinkedHashMap<>();
        if (specsJson == null) {
            return g;
        }
        try {
            JsonNode s = json.readTree(specsJson);
            put(g, "Platform", "OS", s, "os");
            put(g, "Platform", "UI", s, "ui");
            put(g, "Platform", "Chipset", s, "chipset");
            put(g, "Platform", "CPU", s, "cpu");
            put(g, "Platform", "GPU", s, "gpu");
            put(g, "Display", "Size and resolution", s, "display");
            put(g, "Display", "Type", s, "display_type");
            put(g, "Camera", "Rear", s, "rear_camera");
            put(g, "Camera", "Front", s, "front_camera");
            put(g, "Body", "Dimensions", s, "dimensions");
            put(g, "Body", "Weight (g)", s, "weight_g");
            put(g, "Body", "Protection", s, "ip_rating");
            put(g, "Memory", "RAM (GB)", s, "ram_gb");
            put(g, "Memory", "Storage (GB)", s, "storage_gb");
            put(g, "Battery", "Capacity (mAh)", s, "battery_mah");
            put(g, "Connectivity", "SIM", s, "sim");
            put(g, "Connectivity", "Wi-Fi", s, "wifi");
            put(g, "Connectivity", "Bluetooth", s, "bluetooth");
            put(g, "Network", "5G bands", s, "nr_bands");
            put(g, "Launch", "Released", s, "release_date");
        } catch (Exception ignored) {
            // specs are optional
        }
        return g;
    }

    private static void put(Map<String, Map<String, String>> g, String group, String label, JsonNode s, String f) {
        JsonNode v = s.path(f);
        if (v.isMissingNode() || v.isNull() || v.asText("").isBlank() && !v.isArray()) {
            return;
        }
        String text = v.isArray() ? String.join(", ", iter(v)) : v.asText();
        if (!text.isBlank()) {
            g.computeIfAbsent(group, k -> new LinkedHashMap<>()).put(label, text);
        }
    }

    private static List<String> iter(JsonNode a) {
        List<String> out = new ArrayList<>();
        a.forEach(x -> out.add(x.asText()));
        return out;
    }

    Map<String, Object> toSummary(ResultSet rs) throws SQLException {
        String evidence = rs.getString("evidence");
        Map<String, Object> s = new LinkedHashMap<>();
        String tac = rs.getString("tac");
        s.put("tac", tac);
        s.put("modelId", rs.getString("model_id"));
        s.put("brand", rs.getString("brand"));
        String modelName = rs.getString("model_name");
        String brand = rs.getString("brand");
        // model names usually start with the brand already ("Samsung Galaxy A14"): prefix it only when missing
        s.put("name", modelName != null ? (brand == null || modelName.toLowerCase().startsWith(brand.toLowerCase()) ? modelName : brand + " " + modelName)
                : rs.getString("name"));
        s.put("modelCode", rs.getString("model_code"));
        s.put("deviceType", rs.getString("device_type"));
        String specs = rs.getString("specs");
        JsonNode sp = null;
        try {
            sp = specs == null ? null : json.readTree(specs);
        } catch (Exception ignored) {
            // optional
        }
        String os = rs.getString("os");
        if (os == null && sp != null && sp.hasNonNull("os")) {
            os = sp.get("os").asText();
        }
        s.put("os", os);
        s.put("releaseYear", rs.getObject("release_year"));
        s.put("imageUrl", images.url(rs.getString("model_id")));
        Map<String, Object> caps = new LinkedHashMap<>();
        caps.put("gsm", valued(rs.getObject("net_2g"), evidence));
        caps.put("umts", valued(rs.getObject("net_3g"), evidence));
        caps.put("lte", valued(rs.getObject("net_4g"), evidence));
        caps.put("nr", valued(rs.getObject("net_5g"), evidence));
        caps.put("volte", valued(rs.getObject("volte"), evidence));
        caps.put("vonr", valued(rs.getObject("vonr"), evidence));
        caps.put("vowifi", valued(rs.getObject("vowifi"), evidence));
        caps.put("esim", valued(rs.getObject("esim"), evidence));
        caps.put("nfc", valued(rs.getObject("nfc") != null ? rs.getObject("nfc") : sp != null && sp.has("nfc") ? sp.get("nfc").asBoolean() : null, evidence));
        caps.put("dualSim", valued(rs.getObject("dual_sim"), evidence));
        caps.put("wifi", rs.getString("wifi") != null ? rs.getString("wifi") : sp != null && sp.hasNonNull("wifi") ? sp.get("wifi").asText() : null);
        s.put("caps", caps);
        List<String> nr = arr(rs.getArray("nr_bands"));
        if (nr.isEmpty() && sp != null && sp.has("nr_bands")) {
            nr = iter(sp.get("nr_bands"));
        }
        s.put("nrBands", nr);
        Boolean ours = null;
        if (!nr.isEmpty()) {
            ours = supportsOurNr(nr);
        } else if (Boolean.FALSE.equals(rs.getObject("net_5g"))) {
            ours = Boolean.FALSE;
        }
        s.put("supportsOurNr", ours);
        s.put("tags", arr(rs.getArray("tags")));
        s.put("highlights", highlights(sp));
        s.put("ourNrBands", ourNrBands.stream().sorted().toList());
        s.put("origin", rs.getString("origin"));
        Map<String, Object> o = new LinkedHashMap<>(s);
        applyOverride(o, rs.getString("override"));
        return o;
    }

    /** Up to four headline specs from the model record (only what the record actually has). */
    static List<Map<String, String>> highlights(JsonNode sp) {
        List<Map<String, String>> h = new ArrayList<>();
        if (sp == null) {
            return h;
        }
        String chip = text(sp, "chipset") != null ? text(sp, "chipset") : text(sp, "soc");
        if (chip != null) {
            h.add(Map.of("label", "chipset", "value", chip.replace("-", " ")));
        }
        String display = text(sp, "display");
        if (display != null) {
            h.add(Map.of("label", "display", "value", display.split(",")[0], "sub", text(sp, "display_type") == null ? "display" : text(sp, "display_type")));
        }
        if (sp.path("battery_mah").isNumber()) {
            h.add(Map.of("label", "battery", "value", String.format("%,d mAh", sp.path("battery_mah").asInt()), "sub", "battery"));
        }
        String cam = text(sp, "rear_camera");
        if (cam != null) {
            h.add(Map.of("label", "main camera", "value", cam.split("\\(")[0].split("  ")[0].trim(), "sub", "main camera"));
        } else if (sp.path("ram_gb").isNumber()) {
            h.add(Map.of("label", "memory", "value", sp.path("ram_gb").asInt() + " GB RAM", "sub", "memory"));
        }
        return h;
    }

    static String text(JsonNode n, String f) {
        JsonNode v = n.path(f);
        return v.isMissingNode() || v.isNull() || v.asText().isBlank() || "Unspecified".equalsIgnoreCase(v.asText()) ? null : v.asText();
    }

    @SuppressWarnings("unchecked")
    void applyOverride(Map<String, Object> s, String override) {
        if (override == null) {
            return;
        }
        try {
            Map<String, Object> o = json.readValue(override, Map.class);
            o.forEach((k, v) -> {
                if (s.get("caps") instanceof Map<?, ?> caps && caps.containsKey(k)) {
                    ((Map<String, Object>) caps).put(k, Map.of("value", v, "evidence", "confirmed", "source", "manual override"));
                } else {
                    s.put(k, v);
                }
            });
        } catch (Exception ignored) {
            // bad override JSON is ignored
        }
    }

    static Map<String, Object> valued(Object v, String evidence) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("value", v);
        m.put("evidence", v == null ? "unknown" : evidence);
        return m;
    }

    @SuppressWarnings("unchecked")
    static <T> List<T> arr(Array a) throws SQLException {
        if (a == null) {
            return List.of();
        }
        List<T> out = new ArrayList<>();
        for (Object o : (Object[]) a.getArray()) {
            out.add((T) o);
        }
        return out;
    }

    static String nz(String s) {
        return s == null ? "" : s;
    }

    public static BufferedReader reader(java.io.InputStream in) {
        return new BufferedReader(new java.io.InputStreamReader(in, StandardCharsets.UTF_8), 1 << 16);
    }
}
