package com.devicelens.core;

import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * HAL (application/hal+json conventions) helpers shared by every service: navigation links for paged
 * collections, RFC 8288 Link headers for endpoints that keep a plain JSON array body, and HAL-FORMS
 * templates describing the actions a resource allows in its current state.
 *
 * <p>Links are relative to the API root the client called (the Control Center gateway forwards paths
 * unchanged), so they work behind any host name.
 */
public final class Hal {

    private Hal() {
    }

    public static Map<String, Object> link(String href) {
        return Map.of("href", href);
    }

    public static Map<String, Object> link(String href, String method) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("href", href);
        m.put("method", method);
        return m;
    }

    /** {@code self / first / prev / next / last} for an offset-paged collection (page is 0-based). */
    public static Map<String, Object> pageLinks(String path, String query, int page, int size, long total) {
        Map<String, Object> links = new LinkedHashMap<>();
        long last = total <= 0 ? 0 : (total - 1) / Math.max(1, size);
        links.put("self", link(withParams(path, query, Map.of("page", String.valueOf(page), "size", String.valueOf(size)))));
        links.put("first", link(withParams(path, query, Map.of("page", "0", "size", String.valueOf(size)))));
        if (page > 0) {
            links.put("prev", link(withParams(path, query, Map.of("page", String.valueOf(page - 1), "size", String.valueOf(size)))));
        }
        if (page < last) {
            links.put("next", link(withParams(path, query, Map.of("page", String.valueOf(page + 1), "size", String.valueOf(size)))));
        }
        links.put("last", link(withParams(path, query, Map.of("page", String.valueOf(last), "size", String.valueOf(size)))));
        return links;
    }

    /** {@code self / next} for a cursor-paged collection. */
    public static Map<String, Object> cursorLinks(String path, String query, String nextCursor) {
        Map<String, Object> links = new LinkedHashMap<>();
        links.put("self", link(withParams(path, query, Map.of())));
        Map<String, String> noCursor = new LinkedHashMap<>();
        noCursor.put("cursor", null);
        links.put("first", link(withParams(path, query, noCursor)));
        if (nextCursor != null) {
            links.put("next", link(withParams(path, query, Map.of("cursor", nextCursor))));
        }
        return links;
    }

    /** RFC 8288 Link header value (first/prev/next/last) for array-bodied paged endpoints. */
    public static String linkHeader(String path, String query, int page, int size, long total) {
        List<String> parts = new ArrayList<>();
        pageLinks(path, query, page, size, total).forEach((rel, v) -> {
            if (!"self".equals(rel)) {
                parts.add("<" + ((Map<?, ?>) v).get("href") + ">; rel=\"" + rel + "\"");
            }
        });
        return String.join(", ", parts);
    }

    /** One HAL-FORMS property: a field the template accepts, optionally with its allowed values. */
    public static Map<String, Object> property(String name, boolean required, List<String> options) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("name", name);
        p.put("required", required);
        if (options != null && !options.isEmpty()) {
            p.put("options", Map.of("inline", options, "maxItems", 1));
        }
        return p;
    }

    /** One HAL-FORMS template: method, target and properties. */
    public static Map<String, Object> template(String title, String method, String target, List<Map<String, Object>> properties) {
        Map<String, Object> t = new LinkedHashMap<>();
        t.put("title", title);
        t.put("method", method);
        t.put("target", target);
        t.put("contentType", "application/json");
        t.put("properties", properties);
        return t;
    }

    /** The path with query parameters replaced (a null value removes the parameter). */
    static String withParams(String path, String query, Map<String, String> set) {
        Map<String, String> q = new LinkedHashMap<>();
        if (query != null && !query.isBlank()) {
            for (String kv : query.split("&")) {
                if (kv.isEmpty()) {
                    continue;
                }
                int i = kv.indexOf('=');
                String k = URLDecoder.decode(i < 0 ? kv : kv.substring(0, i), StandardCharsets.UTF_8);
                String v = i < 0 ? "" : URLDecoder.decode(kv.substring(i + 1), StandardCharsets.UTF_8);
                if (!k.equals("access_token")) {   // never echo a credential into a link
                    q.put(k, v);
                }
            }
        }
        set.forEach((k, v) -> {
            if (v == null) {
                q.remove(k);
            } else {
                q.put(k, v);
            }
        });
        if (q.isEmpty()) {
            return path;
        }
        StringBuilder sb = new StringBuilder(path).append('?');
        q.forEach((k, v) -> sb.append(URLEncoder.encode(k, StandardCharsets.UTF_8)).append('=').append(URLEncoder.encode(v, StandardCharsets.UTF_8)).append('&'));
        sb.setLength(sb.length() - 1);
        return sb.toString();
    }
}
