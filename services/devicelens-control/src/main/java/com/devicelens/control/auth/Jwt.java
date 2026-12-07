package com.devicelens.control.auth;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.List;
import java.util.Map;

/** HS256 JWTs for console sessions (short-lived; the console signs in again when one expires). */
@Component
public class Jwt {

    public record Claims(String username, String displayName, List<String> roles, String tenant, long exp, long iat) {
    }

    private static final Base64.Encoder ENC = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder DEC = Base64.getUrlDecoder();

    private final ObjectMapper json;
    private final byte[] key;
    private final long ttlSeconds;

    public Jwt(ObjectMapper json, @Value("${devicelens.auth.jwt-secret}") String secret, @Value("${devicelens.auth.session-hours:10}") long hours,
               @Value("${devicelens.allow-default-secrets:false}") boolean allowDefaults) {
        com.devicelens.core.Secrets.require("devicelens.auth.jwt-secret", secret, allowDefaults);
        if (secret == null || secret.length() < 16) {
            throw new IllegalStateException("devicelens.auth.jwt-secret must be at least 16 characters");
        }
        this.json = json;
        this.key = secret.getBytes(StandardCharsets.UTF_8);
        this.ttlSeconds = hours * 3600;
    }

    public String issue(String username, String displayName, List<String> roles, String tenant) throws Exception {
        long now = System.currentTimeMillis() / 1000;
        String h = ENC.encodeToString("{\"alg\":\"HS256\",\"typ\":\"JWT\"}".getBytes(StandardCharsets.UTF_8));
        String p = ENC.encodeToString(json.writeValueAsBytes(Map.of("sub", username, "name", displayName, "roles", roles, "tenant", tenant,
                "iat", now, "exp", now + ttlSeconds)));
        return h + "." + p + "." + ENC.encodeToString(sign(h + "." + p));
    }

    @SuppressWarnings("unchecked")
    public Claims verify(String token) {
        try {
            String[] parts = token.split("\\.");
            if (parts.length != 3 || !MessageDigest.isEqual(sign(parts[0] + "." + parts[1]), DEC.decode(parts[2]))) {
                return null;
            }
            Map<String, Object> c = json.readValue(DEC.decode(parts[1]), Map.class);
            long exp = ((Number) c.get("exp")).longValue();
            if (exp < System.currentTimeMillis() / 1000) {
                return null;
            }
            return new Claims((String) c.get("sub"), (String) c.get("name"), (List<String>) c.get("roles"), (String) c.get("tenant"), exp,
                    c.get("iat") instanceof Number n ? n.longValue() : 0);
        } catch (Exception e) {
            return null;
        }
    }

    byte[] sign(String data) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(key, "HmacSHA256"));
        return mac.doFinal(data.getBytes(StandardCharsets.UTF_8));
    }
}
