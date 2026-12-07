package com.devicelens.control.topology;

import com.devicelens.control.auth.AuthController;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;

/**
 * The platform as a graph: where traffic enters, which service handles it next, and how each hop is doing.
 *
 * <p>{@code GET /system/topology} reads Prometheus (which already scrapes every service), so the console shows
 * the same numbers as Grafana: is the service up, how many records per second cross each link, how far a
 * Kafka consumer is behind, whether the SMSC bind is up. Nothing is estimated in the browser.
 *
 * <p>{@code POST /system/topology/check} actively validates the links: it calls each service's health
 * endpoint and reports the answer and its latency, so an operator can tell "no traffic" from "broken".
 */
@RestController
@RequestMapping("/api/v1/system")
public class TopologyController {

    /** A box on the map. {@code service} is the Prometheus {@code service} label, null for things outside DeviceLens. */
    record Node(String id, String label, String kind, String service, String detail) {
    }

    /** An arrow. {@code rate} and {@code error} are PromQL; {@code lag} is the consumer lag of the receiving side. */
    record Edge(String id, String from, String to, String label, String rate, String error, String lag) {
    }

    static final List<Node> NODES = List.of(
            new Node("ss7", "SS7 / MAP links", "network", null, "M3UA mirror of the MAP traffic (HLR, VLR, MSC)"),
            new Node("diameter", "Diameter links", "network", null, "S6a / S13 mirror from the DRA"),
            new Node("labgen", "Lab traffic generator", "network", "labgen", "Synthetic subscribers for the lab"),
            new Node("collector", "Collector", "service", "collector", "Decodes SS7 and Diameter, removes duplicates"),
            new Node("eir", "EIR gateway", "service", "eir", "Answers device checks (MAP CheckIMEI, S13 ECR)"),
            new Node("kafka", "Event bus", "store", "kafka", "Redpanda / Kafka topics"),
            new Node("detector", "Detector", "service", "detector", "Device and SIM changes, fraud patterns"),
            new Node("identity", "Identity", "service", "identity", "Binds numbers, IMSIs and devices"),
            new Node("intelligence", "Intelligence", "service", "intelligence", "Profiles, cases, reports, APIs"),
            new Node("clickhouse", "Analytics store", "store", "clickhouse", "ClickHouse"),
            new Node("campaigns", "Campaigns", "service", "campaigns", "Segments and outreach"),
            new Node("smsc", "SMSC (SMPP)", "partner", "smppsim", "Operator SMSC; the lab uses a simulator"),
            new Node("apiclients", "Device Data API clients", "partner", null, "Banks and partners (CAMARA-style)"),
            new Node("webhooks", "Webhook subscribers", "partner", null, "SIEM / SOC and partner systems"),
            new Node("console", "Console and API", "service", "control", "Sign-in, roles, gateway"));

    static final String R = "[2m]";

    static final List<Edge> EDGES = List.of(
            // Per-link rates for the network side come from the collectors' own heartbeats (insights/data-quality);
            // the console joins them in, so these two carry no PromQL.
            new Edge("ss7-collector", "ss7", "collector", "MAP over M3UA", null, null, null),
            new Edge("diameter-collector", "diameter", "collector", "Diameter", null, null, null),
            new Edge("labgen-kafka", "labgen", "kafka", "direct events",
                    "sum(rate(devicelens_labgen_operations_total{feed=\"kafka\"}" + R + "))", null, null),
            new Edge("collector-kafka", "collector", "kafka", "observations",
                    "sum(rate(devicelens_collector_observations_published_total" + R + "))",
                    "sum(devicelens_collector_sccp_reassembly_dropped)", null),
            new Edge("eir-kafka", "eir", "kafka", "device checks",
                    "sum(rate(devicelens_eir_answers_total" + R + "))",
                    "sum(rate(devicelens_eir_publish_failures_total[5m]))", null),
            new Edge("kafka-detector", "kafka", "detector", "raw observations",
                    "sum(rate(kafka_consumer_fetch_manager_records_consumed_total{service=\"detector\"}" + R + "))", null,
                    "max(kafka_consumer_fetch_manager_records_lag_max{service=\"detector\"} >= 0)"),
            new Edge("kafka-identity", "kafka", "identity", "bindings",
                    "sum(rate(kafka_consumer_fetch_manager_records_consumed_total{service=\"identity\"}" + R + "))", null,
                    "max(kafka_consumer_fetch_manager_records_lag_max{service=\"identity\"} >= 0)"),
            new Edge("kafka-intelligence", "kafka", "intelligence", "events and state",
                    "sum(rate(kafka_consumer_fetch_manager_records_consumed_total{service=\"intelligence\"}" + R + "))", null,
                    "max(kafka_consumer_fetch_manager_records_lag_max{service=\"intelligence\"} >= 0)"),
            new Edge("detector-kafka", "detector", "kafka", "events",
                    "sum(rate(kafka_producer_record_send_total{service=\"detector\"}" + R + "))",
                    "sum(rate(kafka_producer_record_error_total{service=\"detector\"}[5m]))", null),
            new Edge("intelligence-clickhouse", "intelligence", "clickhouse", "history",
                    "sum(rate(kafka_consumer_fetch_manager_records_consumed_total{service=\"intelligence\"}" + R + "))", null, null),
            new Edge("kafka-campaigns", "kafka", "campaigns", "triggers",
                    "sum(rate(kafka_consumer_fetch_manager_records_consumed_total{service=\"campaigns\"}" + R + "))", null,
                    "max(kafka_consumer_fetch_manager_records_lag_max{service=\"campaigns\"} >= 0)"),
            new Edge("campaigns-smsc", "campaigns", "smsc", "SMPP submit_sm",
                    "sum(rate(devicelens_smpp_submits_total" + R + "))",
                    "sum(rate(devicelens_smpp_deliver_refused_total[5m]))", null),
            new Edge("intelligence-apiclients", "intelligence", "apiclients", "Device Data API",
                    "sum(rate(device_data_api_requests_total" + R + "))", null, null),
            new Edge("intelligence-webhooks", "intelligence", "webhooks", "event webhooks",
                    "sum(rate(devicelens_event_webhook_delivered_total[5m]))", null, null),
            new Edge("console-intelligence", "console", "intelligence", "API",
                    "sum(rate(http_server_requests_seconds_count{service=\"intelligence\"}" + R + "))",
                    "sum(rate(http_server_requests_seconds_count{service=\"intelligence\",status=~\"5..\"}[5m]))", null),
            new Edge("console-campaigns", "console", "campaigns", "API",
                    "sum(rate(http_server_requests_seconds_count{service=\"campaigns\"}" + R + "))",
                    "sum(rate(http_server_requests_seconds_count{service=\"campaigns\",status=~\"5..\"}[5m]))", null));

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2))
            .executor(Executors.newVirtualThreadPerTaskExecutor()).build();
    private final ObjectMapper json = new ObjectMapper();
    private final String prometheus;
    private final Map<String, String> healthUrls = new LinkedHashMap<>();
    private volatile Map<String, Object> cached;
    private volatile long cachedAt;
    private final Map<String, Object> lock = new ConcurrentHashMap<>();

    public TopologyController(@Value("${devicelens.prometheus-url:http://localhost:19090}") String prometheus,
                              @Value("${devicelens.services.collector:http://localhost:8420}") String collector,
                              @Value("${devicelens.services.eir:http://localhost:8425}") String eir,
                              @Value("${devicelens.services.detector:http://localhost:8430}") String detector,
                              @Value("${devicelens.services.identity:http://localhost:8440}") String identity,
                              @Value("${devicelens.services.intelligence:http://localhost:8450}") String intelligence,
                              @Value("${devicelens.services.campaigns:http://localhost:8460}") String campaigns,
                              @Value("${devicelens.services.smsc:http://localhost:8495}") String smsc,
                              @Value("${devicelens.services.labgen:}") String labgen) {
        this.prometheus = prometheus.replaceAll("/$", "");
        healthUrls.put("collector", collector);
        healthUrls.put("eir", eir);
        healthUrls.put("detector", detector);
        healthUrls.put("identity", identity);
        healthUrls.put("intelligence", intelligence);
        healthUrls.put("campaigns", campaigns);
        healthUrls.put("smsc", smsc);
        if (!labgen.isBlank()) {
            healthUrls.put("labgen", labgen);
        }
    }

    @GetMapping("/topology")
    public Map<String, Object> topology(HttpServletRequest req) {
        AuthController.require(req, "admin", "viewer", "fraud");
        long now = System.currentTimeMillis();
        Map<String, Object> c = cached;
        if (c != null && now - cachedAt < 4_000) {   // many viewers, one set of Prometheus queries
            return c;
        }
        synchronized (lock) {
            if (cached != null && System.currentTimeMillis() - cachedAt < 4_000) {
                return cached;
            }
            cached = compute();
            cachedAt = System.currentTimeMillis();
            return cached;
        }
    }

    private Map<String, Object> compute() {
        Map<String, Double> up = new LinkedHashMap<>();
        boolean promOk = true;
        String promError = null;
        try {
            for (JsonNode r : query("max by (service) (up{service!=\"\"})")) {
                up.put(r.path("metric").path("service").asText(), r.path("value").get(1).asDouble());
            }
            // infrastructure is scraped by job, not by service label
            for (JsonNode r : query("max by (job) (up{job=~\"redpanda|clickhouse\"})")) {
                up.put(r.path("metric").path("job").asText().equals("redpanda") ? "kafka" : "clickhouse", r.path("value").get(1).asDouble());
            }
        } catch (Exception e) {
            promOk = false;
            promError = e.getMessage();
        }
        Double smppBound = promOk ? scalar("max(devicelens_smpp_bound)") : null;

        List<Map<String, Object>> nodes = new ArrayList<>();
        for (Node n : NODES) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", n.id());
            m.put("label", n.label());
            m.put("kind", n.kind());
            m.put("detail", n.detail());
            String state = "unknown";
            if (n.service() != null && up.containsKey(n.service())) {
                state = up.get(n.service()) >= 1 ? "ok" : "down";
            } else if (n.service() != null && promOk) {
                state = n.id().equals("labgen") ? "absent" : "down";   // not scraped at all: not running
            }
            if (n.id().equals("smsc") && smppBound != null && smppBound < 1) {
                state = "down";
                m.put("note", "SMPP bind is down");
            }
            m.put("state", state);
            nodes.add(m);
        }

        List<Map<String, Object>> edges = new ArrayList<>();
        List<CompletableFuture<Void>> work = new ArrayList<>();
        for (Edge e : EDGES) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", e.id());
            m.put("from", e.from());
            m.put("to", e.to());
            m.put("label", e.label());
            edges.add(m);
            if (!promOk || e.rate() == null) {
                m.put("state", e.rate() == null ? "external" : "unknown");
                continue;
            }
            work.add(CompletableFuture.runAsync(() -> {
                Double rate = scalar(e.rate());
                Double err = e.error() == null ? null : scalar(e.error());
                Double lag = e.lag() == null ? null : scalar(e.lag());
                m.put("ratePerSec", rate == null ? 0.0 : round(rate));
                if (err != null) {
                    m.put("errors", round(err));
                }
                if (lag != null) {
                    m.put("lag", lag.longValue());
                }
            }, Executors.newVirtualThreadPerTaskExecutor()));
        }
        work.forEach(CompletableFuture::join);

        Map<String, String> nodeState = new LinkedHashMap<>();
        nodes.forEach(n -> nodeState.put((String) n.get("id"), (String) n.get("state")));
        for (Map<String, Object> m : edges) {
            if ("unknown".equals(m.get("state")) || "external".equals(m.get("state"))) {
                continue;
            }
            String from = nodeState.get(m.get("from"));
            String to = nodeState.get(m.get("to"));
            double rate = ((Number) m.getOrDefault("ratePerSec", 0.0)).doubleValue();
            double err = ((Number) m.getOrDefault("errors", 0.0)).doubleValue();
            long lag = ((Number) m.getOrDefault("lag", 0L)).longValue();
            String state;
            String why = null;
            if ("absent".equals(from) || "absent".equals(to)) {
                state = "absent";
            } else if ("down".equals(from) || "down".equals(to)) {
                state = "down";
                why = ("down".equals(to) ? m.get("to") : m.get("from")) + " is not answering";
            } else if (err > 0) {
                state = "warn";
                why = "errors on this link";
            } else if (lag > 10_000) {
                state = "warn";
                why = lag + " records waiting";
            } else if (rate > 0) {
                state = "ok";
            } else {
                state = "idle";
                why = "no traffic in the last 2 minutes";
            }
            m.put("state", state);
            if (why != null) {
                m.put("why", why);
            }
        }

        // Boxes outside DeviceLens (partners, network links) have no health of their own: show their links' state.
        for (Map<String, Object> n : nodes) {
            if (!"unknown".equals(n.get("state"))) {
                continue;
            }
            List<String> states = edges.stream().filter(e -> n.get("id").equals(e.get("from")) || n.get("id").equals(e.get("to")))
                    .map(e -> String.valueOf(e.get("state"))).toList();
            n.put("state", states.contains("ok") ? "ok" : states.contains("warn") ? "warn" : states.contains("idle") ? "idle" : "unknown");
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("nodes", nodes);
        out.put("edges", edges);
        out.put("source", promOk ? "prometheus" : "unavailable");
        if (promError != null) {
            out.put("error", "Prometheus not reachable: " + promError);
        }
        out.put("asOf", Instant.now().toString());
        return out;
    }

    /** Actively calls every service's health endpoint (and Prometheus); for the "Validate links" button. */
    @PostMapping("/topology/check")
    public Map<String, Object> check(HttpServletRequest req) {
        AuthController.require(req, "admin", "viewer", "fraud");
        Map<String, String> targets = new LinkedHashMap<>();
        healthUrls.forEach((k, v) -> targets.put(k, v + "/actuator/health"));
        targets.put("prometheus", prometheus + "/-/ready");
        List<CompletableFuture<Map<String, Object>>> futures = targets.entrySet().stream().map(t -> CompletableFuture.supplyAsync(() -> {
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("node", t.getKey());
            long start = System.nanoTime();
            try {
                HttpResponse<String> res = http.send(HttpRequest.newBuilder(URI.create(t.getValue())).timeout(Duration.ofSeconds(3)).GET().build(),
                        HttpResponse.BodyHandlers.ofString());
                r.put("ok", res.statusCode() == 200);
                r.put("status", res.statusCode());
                String body = res.body();
                if (body.startsWith("{")) {
                    r.put("answer", json.readTree(body).path("status").asText(""));
                }
            } catch (Exception e) {
                r.put("ok", false);
                r.put("answer", e.getClass().getSimpleName().replace("Exception", "") + (e.getMessage() == null ? "" : ": " + e.getMessage()));
            }
            r.put("ms", (System.nanoTime() - start) / 1_000_000);
            return r;
        }, Executors.newVirtualThreadPerTaskExecutor())).toList();
        List<Map<String, Object>> results = futures.stream().map(CompletableFuture::join).toList();
        cached = null;   // the next map read reflects what we just learned
        return Map.of("checkedAt", Instant.now().toString(), "results", results,
                "ok", results.stream().allMatch(r -> Boolean.TRUE.equals(r.get("ok"))));
    }

    private JsonNode query(String promql) throws Exception {
        String url = prometheus + "/api/v1/query?query=" + URLEncoder.encode(promql, StandardCharsets.UTF_8);
        HttpResponse<String> res = http.send(HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(3)).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        if (res.statusCode() != 200) {
            throw new IllegalStateException("HTTP " + res.statusCode());
        }
        return json.readTree(res.body()).path("data").path("result");
    }

    private Double scalar(String promql) {
        try {
            JsonNode r = query(promql);
            if (r.isEmpty()) {
                return null;
            }
            double v = r.get(0).path("value").get(1).asDouble();
            return Double.isNaN(v) ? null : v;
        } catch (Exception e) {
            return null;
        }
    }

    private static double round(double v) {
        return Math.round(v * 100) / 100.0;
    }
}
