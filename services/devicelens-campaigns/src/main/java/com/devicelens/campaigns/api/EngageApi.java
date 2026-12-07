package com.devicelens.campaigns.api;

import com.devicelens.campaigns.campaigns.CampaignService;
import com.devicelens.campaigns.channels.OmaCp;
import com.devicelens.campaigns.channels.SmppClient;
import com.devicelens.campaigns.segments.SegmentService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Engage API (CONTRACTS.md §3): segments, campaigns, deliveries, device settings profiles, consent. */
@RestController
@RequestMapping("/api/v1")
public class EngageApi {

    private final SegmentService segments;
    private final CampaignService campaigns;
    private final SmppClient smpp;
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    public EngageApi(SegmentService segments, CampaignService campaigns, SmppClient smpp, JdbcTemplate jdbc, ObjectMapper json) {
        this.segments = segments;
        this.campaigns = campaigns;
        this.smpp = smpp;
        this.jdbc = jdbc;
        this.json = json;
    }

    @ExceptionHandler(IllegalArgumentException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public Map<String, String> bad(IllegalArgumentException e) {
        return Map.of("error", "bad_request", "detail", String.valueOf(e.getMessage()));
    }

    @ExceptionHandler(IllegalStateException.class)
    @ResponseStatus(HttpStatus.CONFLICT)
    public Map<String, String> conflict(IllegalStateException e) {
        return Map.of("error", "conflict", "detail", String.valueOf(e.getMessage()));
    }

    // ---------------------------------------------------------------------------------- segments

    @GetMapping("/segments")
    public List<Map<String, Object>> segments(@RequestParam(required = false) Integer page, @RequestParam(required = false) Integer size, jakarta.servlet.http.HttpServletRequest req, jakarta.servlet.http.HttpServletResponse res) {
        return paged(segments.list(), page, size, req, res);
    }

    /**
     * Optional paging for array-bodied lists: without {@code page} the whole list (original contract); with it,
     * one page plus {@code X-Total-Count} and an RFC 8288 {@code Link} header (first/prev/next/last).
     */
    static <T> List<T> paged(List<T> all, Integer page, Integer size, jakarta.servlet.http.HttpServletRequest req,
                             jakarta.servlet.http.HttpServletResponse res) {
        if (page == null) {
            return all;
        }
        int p = Math.max(0, page), sz = Math.min(Math.max(size == null ? 25 : size, 1), 200);
        res.setHeader("X-Total-Count", String.valueOf(all.size()));
        res.setHeader("Link", com.devicelens.core.Hal.linkHeader(req.getRequestURI(), req.getQueryString(), p, sz, all.size()));
        int from = Math.min(all.size(), p * sz);
        return all.subList(from, Math.min(all.size(), from + sz));
    }

    /**
     * HATEOAS for a campaign: links for exactly the actions its status allows (and, under maker-checker, no
     * "approve" for its own creator), so clients render buttons from links instead of re-implementing the rules.
     */
    static Map<String, Object> withLinks(Map<String, Object> c, String actor) {
        Map<String, Object> m = new LinkedHashMap<>(c);
        String id = String.valueOf(c.get("id"));
        String base = "/api/v1/campaigns/" + id;
        Map<String, Object> links = new LinkedHashMap<>();
        links.put("self", com.devicelens.core.Hal.link(base));
        links.put("deliveries", com.devicelens.core.Hal.link(base + "/deliveries?page=0&size=50"));
        if (c.get("segmentId") != null) {
            links.put("segment", com.devicelens.core.Hal.link("/api/v1/segments/" + c.get("segmentId")));
        }
        String st = String.valueOf(c.get("status"));
        switch (st) {
            case "DRAFT" -> {
                links.put("edit", com.devicelens.core.Hal.link(base, "PUT"));
                links.put("submit", com.devicelens.core.Hal.link(base + "/submit", "POST"));
            }
            case "PENDING_APPROVAL" -> {
                if (actor == null || !actor.equals(c.get("createdBy"))) {
                    links.put("approve", com.devicelens.core.Hal.link(base + "/approve", "POST"));
                }
            }
            case "APPROVED" -> {
                links.put("start", com.devicelens.core.Hal.link(base + "/start", "POST"));
                links.put("stop", com.devicelens.core.Hal.link(base + "/stop", "POST"));
            }
            case "RUNNING" -> {
                links.put("pause", com.devicelens.core.Hal.link(base + "/pause", "POST"));
                links.put("stop", com.devicelens.core.Hal.link(base + "/stop", "POST"));
            }
            case "PAUSED" -> {
                links.put("start", com.devicelens.core.Hal.link(base + "/start", "POST"));
                links.put("stop", com.devicelens.core.Hal.link(base + "/stop", "POST"));
            }
            default -> {
                // COMPLETED / STOPPED: read-only
            }
        }
        m.put("_links", links);
        return m;
    }

    @GetMapping("/segments/{id}")
    public Map<String, Object> segment(@PathVariable String id) {
        Map<String, Object> s = segments.get(id);
        if (s == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "no segment " + id);
        }
        return s;
    }

    @PostMapping("/segments")
    public Map<String, Object> create(@RequestHeader(value = "X-DeviceLens-Actor", required = false) String actor, @RequestBody Map<String, Object> b) throws Exception {
        return segments.save(null, b, actor);
    }

    @PutMapping("/segments/{id}")
    public Map<String, Object> update(@RequestHeader(value = "X-DeviceLens-Actor", required = false) String actor, @PathVariable String id,
                                      @RequestBody Map<String, Object> b) throws Exception {
        return segments.save(id, b, actor);
    }

    @DeleteMapping("/segments/{id}")
    public Map<String, Object> deleteSegment(@PathVariable String id) {
        int used = segments.delete(id);
        if (used > 0) {
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.CONFLICT,
                    "segment is used by " + used + " campaign" + (used == 1 ? "" : "s"));
        }
        return Map.of("deleted", id);
    }

    @SuppressWarnings("unchecked")
    @PostMapping("/segments/preview")
    public Map<String, Object> preview(@RequestBody Map<String, Object> b) {
        Object f = b.containsKey("filter") ? b.get("filter") : b;
        return segments.preview((Map<String, Object>) f);
    }

    // --------------------------------------------------------------------------------- campaigns

    @GetMapping("/campaigns")
    public List<Map<String, Object>> campaigns(@RequestParam(required = false) Integer page, @RequestParam(required = false) Integer size,
                                               @RequestHeader(value = "X-DeviceLens-Actor", required = false) String actor, jakarta.servlet.http.HttpServletRequest req, jakarta.servlet.http.HttpServletResponse res) {
        return paged(campaigns.list(), page, size, req, res).stream().map(c -> withLinks(c, actor)).toList();
    }

    @GetMapping("/campaigns/{id}")
    public Map<String, Object> campaign(@PathVariable String id, @RequestHeader(value = "X-DeviceLens-Actor", required = false) String actor) {
        Map<String, Object> c = campaigns.get(id);
        if (c == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "no campaign " + id);
        }
        return withLinks(c, actor);
    }

    @PostMapping("/campaigns")
    public Map<String, Object> createCampaign(@RequestHeader(value = "X-DeviceLens-Actor", required = false) String actor, @RequestBody Map<String, Object> b) throws Exception {
        return campaigns.save(null, b, actor);
    }

    @PutMapping("/campaigns/{id}")
    public Map<String, Object> updateCampaign(@RequestHeader(value = "X-DeviceLens-Actor", required = false) String actor, @PathVariable String id,
                                              @RequestBody Map<String, Object> b) throws Exception {
        return campaigns.save(id, b, actor);
    }

    @PostMapping("/campaigns/{id}/{action:start|pause|stop|approve|submit}")
    public Map<String, Object> action(@RequestHeader(value = "X-DeviceLens-Actor", required = false) String actor, @PathVariable String id,
                                      @PathVariable String action) {
        return campaigns.action(id, action, actor);
    }

    @GetMapping("/campaigns/{id}/deliveries")
    public Map<String, Object> deliveries(@PathVariable String id, @RequestParam(required = false) String status,
                                          @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "50") int size,
                                          jakarta.servlet.http.HttpServletRequest req) {
        int p = Math.max(0, page), sz = Math.min(Math.max(size, 1), 500);
        Map<String, Object> out = new LinkedHashMap<>(campaigns.deliveries(id, status, p, sz));
        Object total = out.get("total");
        if (total instanceof Number n) {
            out.put("_links", com.devicelens.core.Hal.pageLinks(req.getRequestURI(), req.getQueryString(), p, sz, n.longValue()));
        }
        return out;
    }

    @GetMapping("/campaigns/channels/status")
    public Map<String, Object> channels() {
        return Map.of("smpp", Map.of("bound", smpp.bound()));
    }

    // ----------------------------------------------------------------------- settings profiles

    @GetMapping("/device-settings/profiles")
    public List<Map<String, Object>> profiles() {
        return jdbc.queryForList("SELECT id, name, kind, settings::text AS settings, pin_mode AS \"pinMode\", created_at AS \"createdAt\" FROM settings_profile "
                + "WHERE tenant=? ORDER BY created_at", segments.tenant()).stream().map(r -> {
            Map<String, Object> m = new java.util.LinkedHashMap<>(r);
            try {
                @SuppressWarnings("unchecked") Map<String, Object> s = json.readValue(String.valueOf(r.get("settings")), Map.class);
                s.remove("password");
                m.put("settings", s);
            } catch (Exception e) {
                m.put("settings", Map.of());
            }
            return m;
        }).toList();
    }

    @PostMapping("/device-settings/profiles")
    public Map<String, Object> createProfile(@RequestBody Map<String, Object> b) throws Exception {
        String id = "prf_" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);
        String pin = String.valueOf(b.getOrDefault("pinMode", "NETWPIN"));
        if (!List.of("NETWPIN", "USERPIN", "NONE").contains(pin)) {
            throw new IllegalArgumentException("pinMode must be NETWPIN, USERPIN or NONE");
        }
        if ("USERPIN".equals(pin) && (b.get("userPin") == null || !String.valueOf(b.get("userPin")).matches("\\d{4,8}"))) {
            throw new IllegalArgumentException("USERPIN profiles need userPin: 4-8 digits the customer will type");
        }
        jdbc.update("INSERT INTO settings_profile (id, tenant, name, kind, settings, pin_mode, user_pin) VALUES (?,?,?,?,?::jsonb,?,?)", id, segments.tenant(),
                String.valueOf(b.getOrDefault("name", "APN profile")), String.valueOf(b.getOrDefault("kind", "APN")),
                json.writeValueAsString(b.getOrDefault("settings", Map.of())), pin, b.get("userPin"));
        return Map.of("id", id);
    }

    /** Renders a profile for review: WBXML size, WSP push, SMS part count and hex of the first part. */
    @SuppressWarnings("unchecked")
    @PostMapping("/device-settings/profiles/{id}/preview")
    public Map<String, Object> previewProfile(@PathVariable String id, @RequestParam(defaultValue = "001010000000001") String imsi) throws Exception {
        Map<String, Object> p = jdbc.queryForMap("SELECT name, settings::text AS settings, pin_mode, user_pin FROM settings_profile WHERE id=?", id);
        byte[] w = OmaCp.wbxml(json.readValue(String.valueOf(p.get("settings")), Map.class), String.valueOf(p.get("name")));
        byte[] push = OmaCp.wspPush(w, String.valueOf(p.get("pin_mode")), imsi, (String) p.get("user_pin"));
        List<byte[]> parts = OmaCp.smsParts(push, 1);
        return Map.of("wbxmlBytes", w.length, "pushBytes", push.length, "smsParts", parts.size(), "firstPartHex", HexFormat.of().formatHex(parts.get(0)),
                "pinMode", p.get("pin_mode"));
    }

    // ------------------------------------------------------------------------------------ consent

    @GetMapping("/consent/opt-outs")
    public Map<String, Object> optOuts(@RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "50") int size) {
        Long total = jdbc.queryForObject("SELECT count(*) FROM opt_out WHERE tenant=?", Long.class, segments.tenant());
        return Map.of("items", jdbc.queryForList("SELECT msisdn, source, created_at AS \"createdAt\" FROM opt_out WHERE tenant=? ORDER BY created_at DESC LIMIT ? OFFSET ?",
                segments.tenant(), size, (long) page * size), "total", total == null ? 0 : total, "page", page, "size", size);
    }

    @PostMapping("/consent/opt-outs")
    public Map<String, Object> addOptOuts(@RequestBody Map<String, Object> b) {
        @SuppressWarnings("unchecked") List<String> numbers = (List<String>) b.getOrDefault("msisdns", List.of());
        String source = String.valueOf(b.getOrDefault("source", "CONSOLE"));
        jdbc.batchUpdate("INSERT INTO opt_out (tenant, msisdn, source) VALUES (?,?,?) ON CONFLICT DO NOTHING",
                numbers.stream().map(n -> new Object[]{segments.tenant(), n.replaceAll("\\D", ""), source}).toList());
        return Map.of("added", numbers.size());
    }
}
