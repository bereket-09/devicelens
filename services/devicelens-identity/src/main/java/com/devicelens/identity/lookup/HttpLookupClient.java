package com.devicelens.identity.lookup;

import com.devicelens.identity.IdentityProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Optional;

/**
 * HTTP bridge to a lookup gateway: {@code POST endpoint {"imsi": "...", "method": "SLH"}} answering
 * {@code {"msisdn": "..."}} (200), 404 for "no number", anything else as an error to retry.
 */
public class HttpLookupClient implements LookupClient {

    private final HttpClient http;
    private final ObjectMapper json;
    private final IdentityProperties.Lookup cfg;

    public HttpLookupClient(ObjectMapper json, IdentityProperties.Lookup cfg) {
        this.json = json;
        this.cfg = cfg;
        this.http = HttpClient.newBuilder().connectTimeout(Duration.ofMillis(cfg.timeoutMs())).build();
    }

    @Override
    public Optional<String> msisdnFor(String imsi) throws Exception {
        String body = json.writeValueAsString(java.util.Map.of("imsi", imsi, "method", cfg.method()));
        HttpResponse<String> r = http.send(HttpRequest.newBuilder(URI.create(cfg.endpoint())).timeout(Duration.ofMillis(cfg.timeoutMs()))
                .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(body)).build(),
                HttpResponse.BodyHandlers.ofString());
        if (r.statusCode() == 404) {
            return Optional.empty();
        }
        if (r.statusCode() / 100 != 2) {
            throw new IllegalStateException("lookup gateway answered " + r.statusCode());
        }
        JsonNode n = json.readTree(r.body()).path("msisdn");
        return n.isTextual() && !n.asText().isBlank() ? Optional.of(n.asText().replace("+", "")) : Optional.empty();
    }

    @Override
    public String method() {
        return cfg.method();
    }
}
