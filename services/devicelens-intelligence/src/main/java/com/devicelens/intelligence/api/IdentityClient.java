package com.devicelens.intelligence.api;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

/** Calls the Identity Service; failures degrade to "unknown" rather than failing the page. */
@Component
public class IdentityClient {

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
    private final ObjectMapper json;
    private final String base;
    private final String key;

    public IdentityClient(ObjectMapper json, @Value("${devicelens.identity.url:http://localhost:8440}") String base,
                          @Value("${devicelens.service-key:}") String key) {
        this.json = json;
        this.base = base;
        this.key = key;
    }

    public JsonNode get(String path) {
        try {
            HttpResponse<String> r = http.send(HttpRequest.newBuilder(URI.create(base + "/api/v1/identity" + path)).timeout(Duration.ofSeconds(3))
                    .header("X-Service-Key", key).GET().build(), HttpResponse.BodyHandlers.ofString());
            return r.statusCode() == 200 ? json.readTree(r.body()) : null;
        } catch (Exception e) {
            return null;
        }
    }

    public JsonNode byImsi(String imsi) {
        return get("/imsi/" + enc(imsi));
    }

    public JsonNode byIccid(String iccid) {
        return get("/iccid/" + enc(iccid));
    }

    public JsonNode history(String kind, String value) {
        return get("/history?kind=" + kind + "&value=" + enc(value) + "&limit=100");
    }

    static String enc(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }
}
