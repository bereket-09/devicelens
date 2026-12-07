package com.devicelens.intelligence.alerts;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Alerting API: metric library, rules (with a live test), incidents. */
@RestController
@RequestMapping("/api/v1/alerts")
public class AlertsApi {

    private final AlertService alerts;

    public AlertsApi(AlertService alerts) {
        this.alerts = alerts;
    }

    @GetMapping("/metrics")
    public List<Map<String, Object>> metrics() {
        return AlertMetrics.ALL.values().stream().map(m -> {
            Map<String, Object> x = new LinkedHashMap<>();
            x.put("key", m.key());
            x.put("label", m.label());
            x.put("unit", m.unit());
            x.put("argLabel", m.argLabel());
            return x;
        }).toList();
    }

    @GetMapping("/rules")
    public List<Map<String, Object>> rules() {
        return alerts.rules();
    }

    @PostMapping("/rules")
    public Map<String, Object> create(@RequestBody Map<String, Object> b, @RequestHeader(value = "X-DeviceLens-Actor", required = false) String actor) {
        try {
            return alerts.saveRule(null, b, actor);
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage());
        }
    }

    @PutMapping("/rules/{id}")
    public Map<String, Object> update(@PathVariable String id, @RequestBody Map<String, Object> b,
                                      @RequestHeader(value = "X-DeviceLens-Actor", required = false) String actor) {
        try {
            return alerts.saveRule(id, b, actor);
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage());
        }
    }

    @DeleteMapping("/rules/{id}")
    public Map<String, Object> delete(@PathVariable String id) {
        alerts.deleteRule(id);
        return Map.of("deleted", id);
    }

    /** Current value of a metric, to set a sensible threshold. */
    @GetMapping("/test")
    public Map<String, Object> test(@RequestParam String metric, @RequestParam(required = false) String arg, @RequestParam(defaultValue = "60") int windowMin) {
        try {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("metric", metric);
            out.put("value", alerts.measure(metric, arg, windowMin));
            return out;
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage());
        }
    }

    @GetMapping("/incidents")
    public List<Map<String, Object>> incidents(@RequestParam(required = false) String status, @RequestParam(defaultValue = "100") int limit,
                                               @RequestParam(required = false) Integer page, @RequestParam(required = false) Integer size,
                                               jakarta.servlet.http.HttpServletRequest req, jakarta.servlet.http.HttpServletResponse res) {
        if (page == null) {
            return alerts.incidents(status, Math.min(Math.max(limit, 1), 1000), 0);   // original contract: newest N
        }
        int p = Math.max(0, page), sz = Math.min(Math.max(size == null ? 25 : size, 1), 200);
        long total = alerts.countIncidents(status);
        res.setHeader("X-Total-Count", String.valueOf(total));
        res.setHeader("Link", com.devicelens.core.Hal.linkHeader(req.getRequestURI(), req.getQueryString(), p, sz, total));
        return alerts.incidents(status, sz, (long) p * sz);
    }

    @PostMapping("/incidents/{id}/ack")
    public Map<String, Object> ack(@PathVariable String id, @RequestBody(required = false) Map<String, Object> b,
                                   @RequestHeader(value = "X-DeviceLens-Actor", required = false) String actor) {
        return alerts.ack(id, actor, b == null ? null : (String) b.get("note"));
    }

    @PostMapping("/evaluate")
    public Map<String, Object> evaluateNow() {
        alerts.evaluate();
        return Map.of("evaluated", true);
    }
}
