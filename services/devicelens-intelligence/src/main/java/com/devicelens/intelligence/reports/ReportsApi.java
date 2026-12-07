package com.devicelens.intelligence.reports;

import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

/** Reports API: library, run, results (JSON / CSV / HTML), history, schedules. */
@RestController
@RequestMapping("/api/v1/reports")
public class ReportsApi {

    private final ReportService reports;

    public ReportsApi(ReportService reports) {
        this.reports = reports;
    }

    @GetMapping
    public List<Map<String, Object>> catalog() {
        return reports.catalog();
    }

    @PostMapping("/{id}/run")
    public Map<String, Object> run(@PathVariable String id, @RequestBody(required = false) Map<String, Object> body,
                                   @RequestHeader(value = "X-DeviceLens-Actor", required = false) String actor,
                                   @RequestHeader(value = "X-DeviceLens-Roles", required = false) String roles) throws Exception {
        ReportService.authorize(id, roles);
        try {
            return ReportService.mask(reports.run(id, body, actor, null), roles);
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage());
        }
    }

    @GetMapping("/runs")
    public List<Map<String, Object>> runs(@RequestParam(defaultValue = "50") int limit) {
        return reports.runs(Math.min(limit, 500));
    }

    @GetMapping("/runs/{runId}")
    public ResponseEntity<?> result(@PathVariable String runId, @RequestParam(defaultValue = "json") String format,
                                    @RequestHeader(value = "X-DeviceLens-Roles", required = false) String roles) throws Exception {
        Map<String, Object> r = reports.result(runId);
        if (r == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "no result for " + runId);
        }
        ReportService.authorize(String.valueOf(r.get("reportId")), roles);
        r = ReportService.mask(r, roles);
        String base = String.valueOf(r.get("reportId")) + "-" + runId;
        return switch (format) {
            case "csv" -> ResponseEntity.ok().header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + base + ".csv\"")
                    .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8)).body(reports.csv(r));
            case "html" -> ResponseEntity.ok().contentType(new MediaType("text", "html", StandardCharsets.UTF_8))
                    .header(HttpHeaders.CONTENT_DISPOSITION, "inline; filename=\"" + base + ".html\"").body(reports.htmlDocument(r));
            default -> ResponseEntity.ok(r);
        };
    }

    @GetMapping("/schedules")
    public List<Map<String, Object>> schedules() {
        return reports.schedules();
    }

    @PostMapping("/schedules")
    public Map<String, Object> schedule(@RequestBody Map<String, Object> body, @RequestHeader(value = "X-DeviceLens-Actor", required = false) String actor,
                                        @RequestHeader(value = "X-DeviceLens-Roles", required = false) String roles) throws Exception {
        ReportService.authorize(String.valueOf(body.get("reportId")), roles);
        if (ReportService.PII.contains(String.valueOf(body.get("reportId"))) && body.get("webhookUrl") != null && !ReportService.has(roles, "identity:reveal")) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "delivering identifier reports outside the platform needs the identity:reveal role");
        }
        try {
            return reports.schedule(body, actor);
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage());
        }
    }

    @DeleteMapping("/schedules/{id}")
    public Map<String, Object> delete(@PathVariable String id) {
        reports.deleteSchedule(id);
        return Map.of("deleted", id);
    }
}
