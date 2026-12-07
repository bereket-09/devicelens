package com.devicelens.campaigns.channels;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

/**
 * Webhook channel: batches of recipients POSTed as JSON, signed with HMAC-SHA256 in
 * {@code X-DeviceLens-Signature}. Number-less SIMs (IoT, data-only) are reachable here by IMSI or
 * ICCID (decision ID4).
 */
@Component
public class Webhook {

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
    private final ObjectMapper json;
    private final byte[] secret;

    private final boolean allowPrivate;

    public Webhook(ObjectMapper json, @Value("${devicelens.campaigns.webhook-secret:lab-webhook-secret}") String secret,
                   @Value("${devicelens.allow-default-secrets:false}") boolean allowDefaults,
                   @Value("${devicelens.allow-private-webhooks:false}") boolean allowPrivate) {
        this.json = json;
        this.allowPrivate = allowPrivate;
        this.secret = com.devicelens.core.Secrets.require("devicelens.campaigns.webhook-secret", secret, allowDefaults).getBytes(StandardCharsets.UTF_8);
    }

    public int post(String url, String campaignId, List<Map<String, Object>> recipients) throws Exception {
        com.devicelens.core.UrlGuard.check(url, allowPrivate);   // re-checked at send time
        byte[] body = json.writeValueAsBytes(Map.of("campaignId", campaignId, "recipients", recipients));
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret, "HmacSHA256"));
        String sig = HexFormat.of().formatHex(mac.doFinal(body));
        HttpResponse<Void> r = http.send(HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(10))
                .header("Content-Type", "application/json").header("X-DeviceLens-Signature", "sha256=" + sig)
                .POST(HttpRequest.BodyPublishers.ofByteArray(body)).build(), HttpResponse.BodyHandlers.discarding());
        return r.statusCode();
    }
}
