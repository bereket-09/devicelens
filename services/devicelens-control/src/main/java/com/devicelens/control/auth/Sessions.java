package com.devicelens.control.auth;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Keeps sessions honest after sign-in: a token is only as good as the user's current record (enabled,
 * roles), re-read at most every 30 s. Also throttles sign-in attempts per username and per client.
 */
@Component
public class Sessions {

    record Cached(boolean enabled, List<String> roles, long pwdChangedSec, long at) {
    }

    private final JdbcTemplate jdbc;
    private final Map<String, Cached> users = new ConcurrentHashMap<>();
    private final Map<String, long[]> failures = new ConcurrentHashMap<>();

    public Sessions(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** Claims with the user's current roles, or null if the user was disabled or deleted. */
    public Jwt.Claims current(Jwt.Claims c) {
        if (c == null) {
            return null;
        }
        Cached u = users.get(c.username());
        if (u == null || System.currentTimeMillis() - u.at() > 30_000) {
            List<Cached> r = jdbc.query("SELECT enabled, roles, coalesce(extract(epoch FROM password_changed_at), 0)::bigint FROM app_user WHERE username=?",
                    (rs, i) -> new Cached(rs.getBoolean(1), Arrays.asList((String[]) rs.getArray(2).getArray()), rs.getLong(3), System.currentTimeMillis()), c.username());
            u = r.isEmpty() ? new Cached(false, List.of(), 0, System.currentTimeMillis()) : r.get(0);
            users.put(c.username(), u);
        }
        if (!u.enabled() || c.iat() < u.pwdChangedSec()) {
            return null;   // disabled, or the token predates a password change
        }
        return new Jwt.Claims(c.username(), c.displayName(), u.roles(), c.tenant(), c.exp(), c.iat());
    }

    public void forget(String username) {
        users.remove(username);
    }

    /** True when this key failed too often in the last 15 minutes (5 for user+client, 50 for a username alone). */
    public boolean locked(String key) {
        long[] f = failures.get(key);
        int limit = key.startsWith("u:") ? 50 : 5;
        return f != null && f[0] >= limit && System.currentTimeMillis() - f[1] < 15 * 60_000;
    }

    public void failed(String key) {
        failures.compute(key, (k, f) -> f == null || System.currentTimeMillis() - f[1] > 15 * 60_000 ? new long[]{1, System.currentTimeMillis()}
                : new long[]{f[0] + 1, System.currentTimeMillis()});
    }

    public void succeeded(String key) {
        failures.remove(key);
    }
}
