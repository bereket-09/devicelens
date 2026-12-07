package com.devicelens.control.auth;

import com.devicelens.control.audit.AuditService;
import jakarta.annotation.PostConstruct;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Sign-in, current user, and user administration (admin only). */
@RestController
@RequestMapping("/api/v1")
public class AuthController {

    private static final Logger log = LoggerFactory.getLogger(AuthController.class);
    static final Set<String> ROLES = Set.of("admin", "fraud", "marketing", "viewer", "identity:reveal");

    private final JdbcTemplate jdbc;
    private final Jwt jwt;
    private final AuditService audit;
    private final BCryptPasswordEncoder bcrypt = new BCryptPasswordEncoder(10);
    private final String tenant;
    private final String labUsers;
    private final Sessions sessions;
    /** Hash of a random password: unknown usernames cost the same bcrypt work as known ones. */
    private final String dummyHash = new BCryptPasswordEncoder(10).encode(java.util.UUID.randomUUID().toString());

    public AuthController(JdbcTemplate jdbc, Jwt jwt, AuditService audit, @Value("${devicelens.tenant:lab}") String tenant,
                          @Value("${devicelens.auth.seed-users:}") String labUsers, Sessions sessions) {
        this.sessions = sessions;
        this.jdbc = jdbc;
        this.jwt = jwt;
        this.audit = audit;
        this.tenant = tenant;
        this.labUsers = labUsers;
    }

    /** Seeds users from configuration ("user:Display Name:role+role:password;..."), only when the table is empty. */
    @PostConstruct
    void seed() {
        Long n = jdbc.queryForObject("SELECT count(*) FROM app_user", Long.class);
        if (n != null && n > 0 || labUsers == null || labUsers.isBlank()) {
            return;
        }
        for (String u : labUsers.split(";")) {
            // user:Display Name:role+role:password — roles may contain ':' (identity:reveal), the password is the last field
            int a = u.indexOf(':'), b = u.indexOf(':', a + 1), z = u.lastIndexOf(':');
            if (a < 0 || b < 0 || z <= b) {
                continue;
            }
            String[] f = {u.substring(0, a), u.substring(a + 1, b), u.substring(b + 1, z), u.substring(z + 1)};
            {
                jdbc.update("INSERT INTO app_user (username, display_name, password_hash, roles, tenant) VALUES (?,?,?,?,?) ON CONFLICT DO NOTHING",
                        ps -> {
                            ps.setString(1, f[0]);
                            ps.setString(2, f[1]);
                            ps.setString(3, bcrypt.encode(f[3]));
                            ps.setArray(4, ps.getConnection().createArrayOf("text", f[2].split("\\+")));
                            ps.setString(5, tenant);
                        });
            }
        }
        log.info("seeded {} users from devicelens.auth.seed-users", labUsers.split(";").length);
    }

    public record Login(String username, String password) {
    }

    @PostMapping("/auth/login")
    public Map<String, Object> login(@RequestBody Login l, HttpServletRequest req) throws Exception {
        String name = l.username() == null ? "" : l.username().trim();
        // per user+client (5 tries) and per user (50): one attacker cannot lock out everyone behind a proxy
        String fwd = req.getHeader("X-Forwarded-For");
        String client = "c:" + name + "|" + (fwd != null && !fwd.isBlank() ? fwd.split(",")[0].trim() : req.getRemoteAddr());
        if (sessions.locked("u:" + name) || sessions.locked(client)) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "too many failed sign-ins; try again in 15 minutes");
        }
        List<Map<String, Object>> r = jdbc.queryForList("SELECT username, display_name, password_hash, roles, tenant, email FROM app_user WHERE username=? AND enabled", name);
        boolean ok = bcrypt.matches(l.password() == null ? "" : l.password(), r.isEmpty() ? dummyHash : (String) r.get(0).get("password_hash"));
        if (r.isEmpty() || l.password() == null || !ok) {
            sessions.failed("u:" + name);
            sessions.failed(client);
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "wrong username or password");
        }
        sessions.succeeded("u:" + name);
        sessions.succeeded(client);
        Map<String, Object> u = r.get(0);
        List<String> roles = Arrays.asList((String[]) ((java.sql.Array) u.get("roles")).getArray());
        jdbc.update("UPDATE app_user SET last_login=now() WHERE username=?", u.get("username"));
        String token = jwt.issue((String) u.get("username"), (String) u.get("display_name"), roles, (String) u.get("tenant"));
        audit.record(new Jwt.Claims((String) u.get("username"), (String) u.get("display_name"), roles, tenant, 0, 0), "SIGN_IN", "user", (String) u.get("username"), null, null, null);
        return Map.of("token", token, "user", user(u.get("username"), u.get("display_name"), roles, u.get("tenant"), u.get("email")));
    }

    static Map<String, Object> user(Object username, Object name, List<String> roles, Object tenant, Object email) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("username", username);
        m.put("displayName", name);
        m.put("roles", roles);
        m.put("tenant", tenant);
        m.put("email", email);
        return m;
    }

    public static Jwt.Claims claims(HttpServletRequest req) {
        return (Jwt.Claims) req.getAttribute(AuthFilter.CLAIMS);
    }

    public static void require(HttpServletRequest req, String... roles) {
        Jwt.Claims c = claims(req);
        if (c == null || (c.roles().stream().noneMatch(r -> r.equals("admin")) && Arrays.stream(roles).noneMatch(c.roles()::contains))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "needs role " + String.join(" or ", roles));
        }
    }

    @GetMapping("/auth/me")
    public Map<String, Object> me(HttpServletRequest req) {
        Jwt.Claims c = claims(req);
        return user(c.username(), c.displayName(), c.roles(), c.tenant(), null);
    }

    @GetMapping("/users")
    public List<Map<String, Object>> users(HttpServletRequest req) {
        require(req, "admin");
        return jdbc.queryForList("SELECT username, display_name AS \"displayName\", roles::text[] AS roles, tenant, email, enabled, last_login AS \"lastLogin\" "
                + "FROM app_user ORDER BY username").stream().map(r -> {
            Map<String, Object> m = new LinkedHashMap<>(r);
            try {
                m.put("roles", Arrays.asList((String[]) ((java.sql.Array) r.get("roles")).getArray()));
            } catch (Exception e) {
                m.put("roles", List.of());
            }
            return m;
        }).toList();
    }

    @PostMapping("/users")
    public Map<String, Object> create(HttpServletRequest req, @RequestBody Map<String, Object> b) {
        require(req, "admin");
        @SuppressWarnings("unchecked") List<String> roles = (List<String>) b.getOrDefault("roles", List.of("viewer"));
        if (!ROLES.containsAll(roles)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "roles must be among " + ROLES);
        }
        String pw = String.valueOf(b.getOrDefault("password", ""));
        if (pw.length() < 10) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "password needs at least 10 characters");
        }
        if (!(b.get("username") instanceof String un) || !un.trim().matches("[A-Za-z0-9._@-]{2,64}")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "username: 2–64 letters, digits, . _ @ -");
        }
        String username = un.trim();
        jdbc.update("INSERT INTO app_user (username, display_name, password_hash, roles, tenant, email) VALUES (?,?,?,?,?,?)", ps -> {
            ps.setString(1, username);
            ps.setString(2, String.valueOf(b.getOrDefault("displayName", username)));
            ps.setString(3, bcrypt.encode(pw));
            ps.setArray(4, ps.getConnection().createArrayOf("text", roles.toArray()));
            ps.setString(5, tenant);
            ps.setString(6, (String) b.get("email"));
        });
        audit.record(claims(req), "USER_CREATE", "user", username, "roles " + roles, null, Map.of("roles", roles));
        return Map.of("username", username, "roles", roles);
    }

    @PatchMapping("/users/{username}")
    public Map<String, Object> patch(HttpServletRequest req, @PathVariable String username, @RequestBody Map<String, Object> b) {
        require(req, "admin");
        boolean removesAdmin = Boolean.FALSE.equals(b.get("enabled")) || b.get("roles") instanceof List<?> rl && !rl.contains("admin");
        if (removesAdmin) {
            Long others = jdbc.queryForObject("SELECT count(*) FROM app_user WHERE enabled AND 'admin' = ANY(roles) AND username <> ?", Long.class, username);
            Long self = jdbc.queryForObject("SELECT count(*) FROM app_user WHERE enabled AND 'admin' = ANY(roles) AND username = ?", Long.class, username);
            if (self != null && self > 0 && (others == null || others == 0)) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "this is the last enabled admin");
            }
        }
        if (b.get("roles") instanceof List<?> roles) {
            if (!ROLES.containsAll(roles)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "unknown role");
            }
            jdbc.update("UPDATE app_user SET roles=? WHERE username=?", ps -> {
                ps.setArray(1, ps.getConnection().createArrayOf("text", roles.toArray()));
                ps.setString(2, username);
            });
        }
        if (b.get("enabled") instanceof Boolean e) {
            jdbc.update("UPDATE app_user SET enabled=? WHERE username=?", e, username);
        }
        if (b.get("password") instanceof String pw && pw.length() >= 10) {
            // tokens issued before now stop working (Sessions compares iat)
            jdbc.update("UPDATE app_user SET password_hash=?, password_changed_at=now() + INTERVAL '1 second' WHERE username=?", bcrypt.encode(pw), username);
        }
        Map<String, Object> safe = new LinkedHashMap<>(b);
        safe.remove("password");
        sessions.forget(username);
        audit.record(claims(req), "USER_UPDATE", "user", username, safe.toString(), null, safe);
        return Map.of("username", username, "updated", true);
    }
}
