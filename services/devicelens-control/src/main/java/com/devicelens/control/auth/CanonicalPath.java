package com.devicelens.control.auth;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.net.URI;

/**
 * Decides on the path the backend will see. The raw request URI is decoded once; anything that could
 * make the gateway and a backend disagree about the path (dot segments, empty segments, path
 * parameters, backslashes, double encoding) is rejected. Every later check (auth, role guards,
 * routing) uses the canonical path stored here.
 */
@Component
@Order(-10)
public class CanonicalPath extends OncePerRequestFilter {

    public static final String ATTR = "devicelens.path";

    public static String of(HttpServletRequest req) {
        Object p = req.getAttribute(ATTR);
        return p == null ? req.getRequestURI() : (String) p;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain) throws ServletException, IOException {
        String raw = req.getRequestURI();
        String decoded;
        try {
            decoded = new URI(raw).getPath();
        } catch (Exception e) {
            decoded = null;
        }
        if (decoded == null || decoded.contains("%") || decoded.contains("//") || decoded.contains("\\") || decoded.contains(";")
                || decoded.contains("/./") || decoded.contains("/../") || decoded.endsWith("/..") || decoded.endsWith("/.")) {
            res.setStatus(400);
            res.setContentType("application/json");
            res.getWriter().write("{\"error\":\"bad_request\",\"detail\":\"invalid path\"}");
            return;
        }
        req.setAttribute(ATTR, decoded);
        chain.doFilter(req, res);
    }
}
