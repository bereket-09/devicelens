package com.devicelens.intelligence;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;

/**
 * Internal API guard. Everything needs the deployment service key except an explicit allow-list; the
 * decision is made on the decoded path, and paths that could be read differently by the dispatcher
 * (path parameters, empty or dot segments, double encoding) are rejected outright.
 */
@Component
@Order(0)
public class ServiceKeyFilter extends OncePerRequestFilter {

    static final List<String> OPEN = List.of("/actuator/", "/device-data/", "/api/v1/catalog-images/", "/v3/api-docs", "/swagger-ui");

    private final byte[] key;

    public ServiceKeyFilter(@Value("${devicelens.service-key:}") String key, @Value("${devicelens.allow-default-secrets:false}") boolean allowDefaults) {
        this.key = com.devicelens.core.Secrets.require("devicelens.service-key", key, allowDefaults).getBytes(StandardCharsets.UTF_8);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain) throws ServletException, IOException {
        String path;
        try {
            path = new URI(req.getRequestURI()).getPath();
        } catch (Exception e) {
            path = null;
        }
        if (path == null || path.contains("%") || path.contains(";") || path.contains("//") || path.contains("\\") || path.contains("/./")
                || path.contains("/../") || path.endsWith("/..")) {
            res.setStatus(400);
            res.setContentType("application/json");
            res.getWriter().write("{\"error\":\"bad_request\",\"detail\":\"invalid path\"}");
            return;
        }
        final String p = path;
        if (OPEN.stream().anyMatch(p::startsWith)) {
            chain.doFilter(req, res);
            return;
        }
        String given = req.getHeader("X-Service-Key");
        if (given == null || !MessageDigest.isEqual(key, given.getBytes(StandardCharsets.UTF_8))) {
            res.setStatus(401);
            res.setContentType("application/json");
            res.getWriter().write("{\"error\":\"unauthorized\",\"detail\":\"internal API: call through the Control Center\"}");
            return;
        }
        chain.doFilter(req, res);
    }
}
