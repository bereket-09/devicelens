package com.devicelens.identity.vault;

import com.devicelens.identity.IdentityProperties;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Pseudonymisation (IDENTITY.md §7): clear identifiers live only here. A token is a keyed HMAC of
 * tenant+kind+value, so the same subscriber always gets the same token (joins work across stores)
 * while the value cannot be recovered without the vault. Reveals decrypt the stored AES-GCM copy and
 * are role-gated and audited by the caller.
 */
@Component
public class TokenVault {

    private final JdbcTemplate jdbc;
    private final byte[] macKey;
    private final SecretKeySpec aesKey;
    private final SecureRandom random = new SecureRandom();

    public TokenVault(JdbcTemplate jdbc, IdentityProperties props, @org.springframework.beans.factory.annotation.Value("${devicelens.allow-default-secrets:false}") boolean allowDefaults)
            throws GeneralSecurityException {
        com.devicelens.core.Secrets.require("devicelens.identity.token-key", props.tokenKey(), allowDefaults);
        this.jdbc = jdbc;
        byte[] master = MessageDigest.getInstance("SHA-256").digest(props.tokenKey().getBytes(StandardCharsets.UTF_8));
        this.macKey = derive(master, "token-mac");
        this.aesKey = new SecretKeySpec(derive(master, "token-enc"), "AES");
    }

    private static byte[] derive(byte[] master, String label) throws GeneralSecurityException {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(master, "HmacSHA256"));
        return mac.doFinal(label.getBytes(StandardCharsets.UTF_8));
    }

    public String token(String tenant, String kind, String value) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(macKey, "HmacSHA256"));
            byte[] h = mac.doFinal((tenant + "|" + kind + "|" + value).getBytes(StandardCharsets.UTF_8));
            return "tk_" + kind.substring(0, 2).toLowerCase() + "_" + Base64.getUrlEncoder().withoutPadding().encodeToString(h).substring(0, 26);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Tokenises values and stores the encrypted value so a later reveal is possible. */
    public Map<String, String> tokenize(String tenant, String kind, List<String> values) {
        Map<String, String> out = new LinkedHashMap<>();
        List<Object[]> rows = values.stream().distinct().map(v -> {
            String t = token(tenant, kind, v);
            out.put(v, t);
            return new Object[]{t, tenant, kind, encrypt(v)};
        }).toList();
        jdbc.batchUpdate("INSERT INTO token (token, tenant, kind, value_enc) VALUES (?,?,?,?) ON CONFLICT DO NOTHING", rows);
        return out;
    }

    public Map<String, String> reveal(String tenant, List<String> tokens) {
        Map<String, String> out = new LinkedHashMap<>();
        for (String t : tokens) {
            jdbc.query("SELECT value_enc FROM token WHERE token=? AND tenant=?", rs -> {
                out.put(t, decrypt(rs.getBytes(1)));
            }, t, tenant);
        }
        return out;
    }

    byte[] encrypt(String v) {
        try {
            byte[] iv = new byte[12];
            random.nextBytes(iv);
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.ENCRYPT_MODE, aesKey, new GCMParameterSpec(128, iv));
            byte[] ct = c.doFinal(v.getBytes(StandardCharsets.UTF_8));
            return ByteBuffer.allocate(12 + ct.length).put(iv).put(ct).array();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    String decrypt(byte[] b) {
        try {
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.DECRYPT_MODE, aesKey, new GCMParameterSpec(128, b, 0, 12));
            return new String(c.doFinal(b, 12, b.length - 12), StandardCharsets.UTF_8);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }
}
