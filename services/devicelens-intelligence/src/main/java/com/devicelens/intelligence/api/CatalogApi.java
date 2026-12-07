package com.devicelens.intelligence.api;

import com.devicelens.intelligence.catalog.CatalogService;
import com.devicelens.intelligence.ch.ClickHouse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.io.BufferedReader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static com.devicelens.intelligence.ch.ClickHouse.lit;

/** Device catalog and model pages (CONTRACTS.md §3: /catalog, /devices/tac, /devices/models). */
@RestController
@RequestMapping("/api/v1")
public class CatalogApi {

    private final CatalogService catalog;
    private final ClickHouse ch;
    private final String tenant;
    private final String importDir;

    public CatalogApi(CatalogService catalog, ClickHouse ch, @Value("${devicelens.tenant:lab}") String tenant,
                      @Value("${devicelens.catalog.import-dir:}") String importDir) {
        this.catalog = catalog;
        this.ch = ch;
        this.tenant = tenant;
        this.importDir = importDir;
    }

    @GetMapping("/catalog")
    public Map<String, Object> list(@RequestParam(required = false) String q, @RequestParam(required = false) String type,
                                    @RequestParam(required = false) String evidence, @RequestParam(defaultValue = "0") int page,
                                    @RequestParam(defaultValue = "50") int size, jakarta.servlet.http.HttpServletRequest req) {
        int p = Math.max(0, page), sz = Math.min(Math.max(size, 1), 500);
        Map<String, Object> out = new java.util.LinkedHashMap<>(catalog.page(q, type, evidence, p, sz));
        out.put("_links", com.devicelens.core.Hal.pageLinks(req.getRequestURI(), req.getQueryString(), p, sz, ((Number) out.get("total")).longValue()));
        return out;
    }

    @PutMapping("/catalog/{tac}")
    public Map<String, Object> override(@PathVariable String tac, @RequestBody Map<String, Object> fields) throws Exception {
        Map<String, Object> s = catalog.override(tac, fields);
        if (s == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "unknown TAC " + tac);
        }
        return s;
    }

    /** Upload: format=gsma (GSMA export CSV / pipe / tab, or gsma_import.py JSONL) or lab (catalog-builder JSONL), or models. */
    @PostMapping("/catalog/import")
    public Map<String, Object> importFile(@RequestParam(defaultValue = "gsma") String format, @RequestParam("file") MultipartFile file) throws Exception {
        try (BufferedReader r = CatalogService.reader(file.getInputStream())) {
            return run(format, r);
        }
    }

    /** Server-side import from the configured import folder (large files; also used by the lab bootstrap). */
    @PostMapping("/catalog/import-local")
    public Map<String, Object> importLocal(@RequestParam(defaultValue = "lab") String format, @RequestParam String file) throws Exception {
        if (importDir == null || importDir.isBlank()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "devicelens.catalog.import-dir is not configured");
        }
        Path p = Path.of(importDir).resolve(file).normalize();
        if (!p.startsWith(Path.of(importDir).normalize()) || !Files.isRegularFile(p)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "file not found in the import folder");
        }
        try (BufferedReader r = CatalogService.reader(Files.newInputStream(p))) {
            return run(format, r);
        }
    }

    private Map<String, Object> run(String format, BufferedReader r) throws Exception {
        if ("models".equals(format)) {
            return Map.of("models", catalog.importModels(r), "published", catalog.publishAll());
        }
        if (!List.of("gsma", "lab").contains(format)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "format must be gsma, lab or models");
        }
        try {
            return catalog.importDevices(r, format);
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage());
        }
    }

    @GetMapping("/devices/tac/{tac}")
    public Map<String, Object> tac(@PathVariable String tac) {
        Map<String, Object> s = catalog.summary(tac);
        if (s == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "TAC " + tac + " is not in the catalog");
        }
        return s;
    }

    @GetMapping("/devices/models/{modelId}")
    public Map<String, Object> model(@PathVariable String modelId) {
        Map<String, Object> m = catalog.model(modelId);
        if (m == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "unknown model " + modelId);
        }
        @SuppressWarnings("unchecked") List<String> tacs = (List<String>) m.get("tacs");
        String in = String.join(",", tacs.stream().map(ClickHouse::lit).toList());
        Map<String, Object> net = new LinkedHashMap<>();
        try {
            Map<String, Object> r = ch.query("SELECT count() AS subs, countIf(first_seen >= now() - INTERVAL 90 DAY) AS new90, countIf(bitTest(rat_mask, 4)) AS nr "
                    + "FROM subscriber_latest FINAL WHERE tenant=" + lit(tenant) + " AND tac IN (" + in + ") AND last_seen >= now() - INTERVAL 30 DAY").get(0);
            long subs = InsightsApi.n(r, "subs");
            net.put("subscribers", subs);
            net.put("growth90d", subs == 0 ? 0 : Math.round(1000.0 * InsightsApi.n(r, "new90") / subs) / 1000.0);
            net.put("usedNrShare", subs == 0 ? 0 : Math.round(1000.0 * InsightsApi.n(r, "nr") / subs) / 1000.0);
            net.put("fraudEvents30d", InsightsApi.n(ch.query("SELECT count() AS n FROM events FINAL WHERE tenant=" + lit(tenant) + " AND tac IN (" + in
                    + ") AND event_time >= now() - INTERVAL 30 DAY AND type IN ('SIM_HOPPING','IMEI_SHARED','SIM_BOX_SUSPECT','IOT_SIM_IN_HANDSET','BLOCKED_DEVICE')").get(0), "n"));
            List<Map<String, Object>> weekly = new ArrayList<>();
            for (Map<String, Object> w : ch.query("SELECT toString(toMonday(date)) AS week, uniqExact(imsi) AS subscribers FROM subscriber_daily WHERE tenant=" + lit(tenant)
                    + " AND tac IN (" + in + ") AND date >= today() - 84 GROUP BY week ORDER BY week")) {
                weekly.add(Map.of("week", w.get("week"), "subscribers", InsightsApi.n(w, "subscribers")));
            }
            net.put("weekly", weekly);
        } catch (RuntimeException e) {
            net.putIfAbsent("subscribers", 0);
            net.putIfAbsent("growth90d", 0);
            net.putIfAbsent("usedNrShare", 0);
            net.putIfAbsent("fraudEvents30d", 0);
            net.putIfAbsent("weekly", List.of());
        }
        m.put("network", net);
        return m;
    }
}
