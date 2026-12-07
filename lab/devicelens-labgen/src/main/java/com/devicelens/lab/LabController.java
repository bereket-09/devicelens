package com.devicelens.lab;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * Lab control: start/stop runs, status, a sample of subscribers for demos, and the HLR/HSS lookup stub
 * the Identity Service calls in the lab (answers from the generated population).
 */
@RestController
@RequestMapping("/lab")
public class LabController {

    private final LabRunner runner;

    public LabController(LabRunner runner) {
        this.runner = runner;
    }

    @PostMapping("/run")
    public Map<String, Object> run(@RequestBody LabRunner.RunRequest r) throws Exception {
        return runner.start(r);
    }

    @PostMapping("/stop")
    public Map<String, Object> stop() {
        runner.stop();
        return runner.status();
    }

    @GetMapping("/status")
    public Map<String, Object> status() {
        return runner.status();
    }

    @GetMapping("/sample")
    public List<Map<String, Object>> sample() {
        Population p = runner.population();
        if (p == null) {
            return List.of();
        }
        return java.util.stream.IntStream.of(0, 1, 2, 3, p.hoppers[0], p.simBoxSims[0], p.stolenIot[0]).mapToObj(i -> Map.<String, Object>of(
                "imsi", p.imsi[i], "msisdn", p.msisdn[i], "imei", p.imei[i], "iot", p.iot[i])).toList();
    }

    private final java.util.concurrent.atomic.AtomicLong webhookCalls = new java.util.concurrent.atomic.AtomicLong();
    private final java.util.concurrent.atomic.AtomicLong webhookItems = new java.util.concurrent.atomic.AtomicLong();
    private volatile String lastWebhook = "";
    private volatile String lastSignature = "";

    /** Lab receiver for campaign, report, alert and event webhooks: counts calls and keeps the last body. */
    @PostMapping("/webhook-sink")
    public Map<String, Object> sink(@RequestBody String body, @org.springframework.web.bind.annotation.RequestHeader(value = "X-DeviceLens-Signature", required = false) String sig) {
        webhookCalls.incrementAndGet();
        int n = body.split("\"type\"", -1).length - 1;
        webhookItems.addAndGet(Math.max(1, n));
        lastWebhook = body.length() > 4000 ? body.substring(0, 4000) : body;
        lastSignature = sig == null ? "" : sig;
        return Map.of("ok", true);
    }

    @GetMapping("/webhook-sink")
    public Map<String, Object> sinkStatus() {
        return Map.of("calls", webhookCalls.get(), "items", webhookItems.get(), "lastSignature", lastSignature, "last", lastWebhook);
    }

    public record LookupRequest(String imsi, String method) {
    }

    /** Lookup stub: SLh/Sh/SRI-for-LCS answer from the population (404 = no number). */
    @PostMapping("/lookup")
    public ResponseEntity<Map<String, Object>> lookup(@RequestBody LookupRequest r) {
        Population p = runner.population();
        if (p != null) {
            for (int i = 0; i < p.size; i++) {
                if (p.imsi[i].equals(r.imsi())) {
                    return p.msisdn[i].isEmpty() ? ResponseEntity.status(HttpStatus.NOT_FOUND).build() : ResponseEntity.ok(Map.of("msisdn", p.msisdn[i]));
                }
            }
        }
        return ResponseEntity.status(HttpStatus.NOT_FOUND).build();
    }
}
