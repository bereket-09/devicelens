package com.devicelens.control.auth;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/** Every /api/v1 call except sign-in needs a valid bearer token (or ?access_token= for EventSource). */
@Component
@Order(1)
public class AuthFilter extends OncePerRequestFilter {

    public static final String CLAIMS = "devicelens.claims";
    private final Jwt jwt;

    private final Sessions sessions;

    public AuthFilter(Jwt jwt, Sessions sessions) {
        this.jwt = jwt;
        this.sessions = sessions;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest req) {
        String p = CanonicalPath.of(req);
        return !p.startsWith("/api/v1/") || p.equals("/api/v1/auth/login") || p.startsWith("/api/v1/catalog-images/");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain) throws ServletException, IOException {
        String h = req.getHeader("Authorization");
        // A token in the query string is accepted only for the event stream (EventSource cannot send headers).
        String token = h != null && h.startsWith("Bearer ") ? h.substring(7)
                : CanonicalPath.of(req).endsWith("/events/stream") ? req.getParameter("access_token") : null;
        Jwt.Claims c = token == null ? null : sessions.current(jwt.verify(token));
        if (c == null) {
            res.setStatus(401);
            res.setContentType("application/json");
            res.getWriter().write("{\"error\":\"unauthorized\",\"detail\":\"sign in again\"}");
            return;
        }
        req.setAttribute(CLAIMS, c);
        chain.doFilter(req, res);
    }
}
