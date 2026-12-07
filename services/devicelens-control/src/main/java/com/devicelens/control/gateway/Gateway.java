package com.devicelens.control.gateway;

import com.devicelens.control.audit.AuditService;
import com.devicelens.control.auth.AuthController;
import com.devicelens.control.auth.CanonicalPath;
import com.devicelens.control.auth.Jwt;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Backend-for-frontend: every console call not served here is routed to the owning service with the
 * user's identity ({@code X-DeviceLens-Actor}, {@code X-DeviceLens-Roles}) and the deployment service
 * key. Writes are role-checked here and audited; services never see unauthenticated traffic.
 * Responses stream through (event streams included).
 */
@RestController
public class Gateway {

    /** Path prefix → service, first match wins. */
    record Route(String prefix, String service) {
    }

    /** Method + prefix → roles allowed to call it (admin always allowed). */
    record Guard(String method, String prefix, Set<String> roles) {
    }

    static final List<Route> ROUTES = List.of(
            new Route("/api/v1/identity/", "identity"),
            new Route("/api/v1/segments", "campaigns"),
            new Route("/api/v1/campaigns", "campaigns"),
            new Route("/api/v1/device-settings", "campaigns"),
            new Route("/api/v1/consent", "campaigns"),
            new Route("/device-data/", "intelligence"),
            new Route("/api/v1/", "intelligence"));

    static final List<Guard> GUARDS = List.of(
            new Guard("POST", "/api/v1/identity/reveal", Set.of("identity:reveal")),
            new Guard("POST", "/api/v1/identity/lookups", Set.of("fraud")),
            new Guard("GET", "/api/v1/identity/audit", Set.of("admin")),
            new Guard("*", "/api/v1/eir/", Set.of("fraud")),
            new Guard("PATCH", "/api/v1/cases", Set.of("fraud")),
            new Guard("POST", "/api/v1/cases/scoring", Set.of("fraud")),
            new Guard("POST", "/api/v1/campaigns", Set.of("marketing")),
            new Guard("PUT", "/api/v1/campaigns", Set.of("marketing")),
            new Guard("*", "/api/v1/segments", Set.of("marketing")),
            new Guard("*", "/api/v1/device-settings", Set.of("marketing")),
            new Guard("*", "/api/v1/consent", Set.of("marketing")),
            new Guard("*", "/api/v1/catalog/", Set.of("admin")),
            new Guard("POST", "/api/v1/alerts/incidents", Set.of("fraud", "viewer")),
            new Guard("*", "/api/v1/alerts", Set.of("admin")),
            new Guard("*", "/api/v1/reports/schedules", Set.of("admin", "marketing", "fraud")),
            new Guard("*", "/api/v1/connectors", Set.of("admin")));

    /**
     * Reads that are not for every signed-in role. Exact paths: the subscriber directory lists numbers and
     * IMSIs in bulk (profiles of one subscriber stay readable by all roles); connector and alert-rule
     * configuration carries partner URLs and client identities.
     */
    static final List<Guard> READ_GUARDS = List.of(
            new Guard("GET", "=/api/v1/subscribers", Set.of("fraud", "viewer")),
            new Guard("GET", "/api/v1/connectors", Set.of("admin")),
            new Guard("GET", "/api/v1/alerts/rules", Set.of("admin", "fraud")),
            new Guard("GET", "/api/v1/identity/audit", Set.of("admin")));

    static final List<String> SERVICE_ONLY = List.of("/api/v1/identity/resolve", "/api/v1/identity/tokens");

    static final Set<String> HOP = Set.of("connection", "content-length", "host", "transfer-encoding", "upgrade", "keep-alive", "authorization", "expect");

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).version(HttpClient.Version.HTTP_1_1).build();
    private final Map<String, String> services = new LinkedHashMap<>();
    private final String serviceKey;
    private final AuditService audit;

    public Gateway(AuditService audit, @Value("${devicelens.service-key:}") String serviceKey,
                   @Value("${devicelens.services.intelligence:http://localhost:8450}") String intelligence,
                   @Value("${devicelens.services.identity:http://localhost:8440}") String identity,
                   @Value("${devicelens.services.campaigns:http://localhost:8460}") String campaigns,
                   @Value("${devicelens.allow-default-secrets:false}") boolean allowDefaults) {
        com.devicelens.core.Secrets.require("devicelens.service-key", serviceKey, allowDefaults);
        this.audit = audit;
        this.serviceKey = serviceKey;
        services.put("intelligence", intelligence);
        services.put("identity", identity);
        services.put("campaigns", campaigns);
    }

    @RequestMapping({"/api/v1/**", "/device-data/**"})
    public void proxy(HttpServletRequest req, HttpServletResponse res) throws IOException {
        String path = CanonicalPath.of(req);
        String rawPath = req.getRequestURI();
        String method = req.getMethod();
        Jwt.Claims who = AuthController.claims(req);
        // service-to-service only: bulk number resolution and tokenisation never come from a browser
        if (SERVICE_ONLY.stream().anyMatch(path::startsWith)) {
            res.setStatus(403);
            res.setContentType("application/json");
            res.getWriter().write("{\"error\":\"forbidden\",\"detail\":\"internal endpoint\"}");
            return;
        }
        if ("GET".equals(method) || "HEAD".equals(method)) {
            for (Guard g : READ_GUARDS) {
                boolean hit = g.prefix().startsWith("=") ? path.equals(g.prefix().substring(1)) : path.startsWith(g.prefix());
                if (hit) {
                    AuthController.require(req, g.roles().toArray(String[]::new));
                    break;
                }
            }
        }
        {
            for (Guard g : GUARDS) {
                if (("GET".equals(method) || "HEAD".equals(method)) && !"GET".equals(g.method())) {
                    continue;
                }
                if ((g.method().equals("*") || g.method().equals(method)) && path.startsWith(g.prefix())) {
                    AuthController.require(req, g.roles().toArray(String[]::new));
                    break;
                }
            }
        }
        String target = services.get(ROUTES.stream().filter(r -> path.startsWith(r.prefix())).findFirst().orElseThrow().service());
        String query = req.getQueryString() == null ? "" : "?" + req.getQueryString().replaceAll("(^|&)access_token=[^&]*", "");
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(target + rawPath + query)).timeout(path.endsWith("/stream") ? Duration.ofHours(12) : Duration.ofMinutes(5));
        var names = req.getHeaderNames();
        while (names.hasMoreElements()) {
            String n = names.nextElement();
            if (!HOP.contains(n.toLowerCase()) && !n.toLowerCase().startsWith("x-devicelens-") && !n.equalsIgnoreCase("x-service-key")) {
                b.header(n, req.getHeader(n));
            }
        }
        b.header("X-Service-Key", serviceKey);
        if (who != null) {
            b.header("X-DeviceLens-Actor", who.username()).header("X-DeviceLens-Roles", String.join(",", who.roles()));
        }
        boolean hasBody = req.getContentLengthLong() > 0 || req.getHeader("Transfer-Encoding") != null;
        b.method(method, hasBody ? HttpRequest.BodyPublishers.ofInputStream(() -> {
            try {
                return req.getInputStream();
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
        }) : HttpRequest.BodyPublishers.noBody());
        HttpResponse<InputStream> r;
        try {
            r = http.send(b.build(), HttpResponse.BodyHandlers.ofInputStream());
        } catch (Exception e) {
            res.setStatus(502);
            res.setContentType("application/json");
            res.getWriter().write("{\"error\":\"service_unavailable\",\"detail\":\"" + target.replaceAll("https?://", "") + " did not answer\"}");
            return;
        }
        res.setStatus(r.statusCode());
        r.headers().map().forEach((k, v) -> {
            if (!HOP.contains(k.toLowerCase()) && !k.startsWith(":")) {
                v.forEach(x -> res.addHeader(k, x));
            }
        });
        if (!"GET".equals(method) && r.statusCode() < 400 && who != null) {
            audit.record(who, method + " " + path.replace("/api/v1", ""), path.split("/").length > 3 ? path.split("/")[3] : "api",
                    path.substring(path.lastIndexOf('/') + 1), null, null, null);
        }
        boolean stream = path.endsWith("/stream");
        try (InputStream in = r.body(); OutputStream out = res.getOutputStream()) {
            byte[] buf = new byte[stream ? 1024 : 65536];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
                if (stream) {
                    out.flush();
                }
            }
        } catch (IOException ignored) {
            // client went away (closed event stream)
        }
    }
}
