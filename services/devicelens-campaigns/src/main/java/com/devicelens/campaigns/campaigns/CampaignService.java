package com.devicelens.campaigns.campaigns;

import com.devicelens.campaigns.ch.ClickHouse;
import com.devicelens.campaigns.channels.OmaCp;
import com.devicelens.campaigns.channels.SmppClient;
import com.devicelens.campaigns.channels.Webhook;
import com.devicelens.campaigns.segments.SegmentQuery;
import com.devicelens.campaigns.segments.SegmentService;
import com.devicelens.proto.v1.DeviceEvent;
import com.devicelens.signalling.smpp.Smpp;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.PostConstruct;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Campaign lifecycle (draft → approval → running → completed), audience build, sending and receipts.
 *
 * <p>Hard gates before anything is queued: a CONFIRMED number within the campaign freshness window
 * (Identity Service), no opt-out / DND, and the per-number frequency cap. Skipped recipients are kept
 * with their reason so reach after consent is visible. Sending runs per campaign at its throttle,
 * outside quiet hours, with SMSC backpressure from the SMPP window.
 */
@Service
public class CampaignService {

    private static final Logger log = LoggerFactory.getLogger(CampaignService.class);
    static final Set<String> EDITABLE = Set.of("DRAFT", "PENDING_APPROVAL");
    /** Events detected longer ago than this do not trigger messages. */
    static final long TRIGGER_MAX_AGE_MS = 6 * 3600_000L;
    /** Attempts for a webhook-channel delivery before it is marked failed. */
    static final int WEBHOOK_ATTEMPTS = 5;

    private final JdbcTemplate jdbc;
    private final ClickHouse ch;
    private final SegmentService segments;
    private final SmppClient smpp;
    private final Webhook webhook;
    private final ObjectMapper json;
    private final MeterRegistry registry;
    private final String tenant;
    private final String identityUrl;
    private final String serviceKey;
    private final boolean makerChecker;
    /** Quiet hours are the subscribers' local time, not the server's. */
    private final java.time.ZoneId zone;
    @Value("${devicelens.allow-private-webhooks:false}")
    private boolean allowPrivateWebhooks;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
    private final ExecutorService senders = Executors.newVirtualThreadPerTaskExecutor();
    private final Map<String, Boolean> sending = new ConcurrentHashMap<>();
    private final AtomicInteger udhRef = new AtomicInteger();

    public CampaignService(JdbcTemplate jdbc, ClickHouse ch, SegmentService segments, SmppClient smpp, Webhook webhook, ObjectMapper json,
                           MeterRegistry registry, @Value("${devicelens.tenant:lab}") String tenant,
                           @Value("${devicelens.identity.url:http://localhost:8440}") String identityUrl,
                           @Value("${devicelens.service-key:}") String serviceKey,
                           @Value("${devicelens.campaigns.maker-checker:true}") boolean makerChecker,
                           @Value("${devicelens.timezone:}") String zone) {
        this.zone = zone == null || zone.isBlank() ? java.time.ZoneId.systemDefault() : java.time.ZoneId.of(zone);
        if (zone == null || zone.isBlank()) {
            log.warn("devicelens.timezone (DEVICELENS_TIMEZONE) is not set: quiet hours use the server zone {}; set the operator's zone", this.zone);
        }
        this.jdbc = jdbc;
        this.ch = ch;
        this.segments = segments;
        this.smpp = smpp;
        this.webhook = webhook;
        this.json = json;
        this.registry = registry;
        this.tenant = tenant;
        this.identityUrl = identityUrl;
        this.serviceKey = serviceKey;
        this.makerChecker = makerChecker;
    }

    @PostConstruct
    void listen() {
        smpp.onReceipt(this::onReceipt);
        smpp.onMo(this::onMo);
    }

    // ------------------------------------------------------------------------------------- CRUD

    static final String COLS = "id, name, kind, channel, segment_id AS \"segmentId\", filter::text AS filter, message, sender, profile_id AS \"profileId\", "
            + "webhook_url AS \"webhookUrl\", trigger_type AS \"triggerType\", trigger_subkind AS \"triggerSubkind\", throttle_per_sec AS \"throttlePerSec\", "
            + "quiet_from_hour AS \"quietFromHour\", quiet_to_hour AS \"quietToHour\", frequency_cap_days AS \"frequencyCapDays\", start_at AS \"startAt\", "
            + "end_at AS \"endAt\", status, created_by AS \"createdBy\", approved_by AS \"approvedBy\", approved_at AS \"approvedAt\", created_at AS \"createdAt\", "
            + "updated_at AS \"updatedAt\", audience_built_at AS \"audienceBuiltAt\"";

    /**
     * Delivery funnels of finished campaigns never change: cached by id + last update, so the campaign list does
     * not recount every finished campaign's deliveries (hundreds of thousands of rows) on each page load.
     */
    private final java.util.Map<String, Map<String, Object>> finishedStats = java.util.Collections.synchronizedMap(
            new java.util.LinkedHashMap<>(256, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(java.util.Map.Entry<String, Map<String, Object>> e) {
                    return size() > 5_000;
                }
            });

    /** Fill the finished-campaign cache at startup so the first page load is fast too. */
    @org.springframework.context.event.EventListener(org.springframework.boot.context.event.ApplicationReadyEvent.class)
    public void warmList() {
        Thread.ofVirtual().start(() -> {
            try {
                list();
            } catch (RuntimeException ignored) {
                // database not ready yet: the first request fills the cache instead
            }
        });
    }

    public List<Map<String, Object>> list() {
        return jdbc.queryForList("SELECT " + COLS + " FROM campaign WHERE tenant=? ORDER BY updated_at DESC", tenant).stream().map(c -> {
            String st = String.valueOf(c.get("status"));
            if (!Set.of("COMPLETED", "CANCELLED", "STOPPED", "ARCHIVED").contains(st)) {
                return withStats(c);
            }
            String key = c.get("id") + "|" + c.get("updatedAt");
            return finishedStats.computeIfAbsent(key, k -> withStats(c));
        }).toList();
    }

    public Map<String, Object> get(String id) {
        List<Map<String, Object>> r = jdbc.queryForList("SELECT " + COLS + " FROM campaign WHERE tenant=? AND id=?", tenant, id);
        return r.isEmpty() ? null : withStats(r.get(0));
    }

    Map<String, Object> withStats(Map<String, Object> c) {
        Map<String, Object> m = new LinkedHashMap<>(c);
        try {
            m.put("filter", c.get("filter") == null ? null : json.readValue(String.valueOf(c.get("filter")), Map.class));
        } catch (Exception e) {
            m.put("filter", null);
        }
        Map<String, Long> st = new LinkedHashMap<>();
        for (String s : List.of("QUEUED", "SENDING", "SENT", "DELIVERED", "FAILED", "SKIPPED")) {
            st.put(s, 0L);
        }
        jdbc.query("SELECT status, count(*) FROM delivery WHERE campaign_id=? GROUP BY status", rs -> {
            st.put(rs.getString(1), rs.getLong(2));
        }, c.get("id"));
        long targeted = st.values().stream().mapToLong(Long::longValue).sum();
        Map<String, Object> funnel = new LinkedHashMap<>();
        funnel.put("targeted", targeted);
        funnel.put("skipped", st.get("SKIPPED"));
        funnel.put("queued", st.get("QUEUED") + st.get("SENDING"));
        funnel.put("sent", st.get("SENT") + st.get("DELIVERED") + st.get("FAILED"));
        funnel.put("delivered", st.get("DELIVERED"));
        funnel.put("failed", st.get("FAILED"));
        m.put("stats", funnel);
        Map<String, Long> reasons = new LinkedHashMap<>();
        jdbc.query("SELECT reason, count(*) FROM delivery WHERE campaign_id=? AND status IN ('SKIPPED','FAILED') GROUP BY reason ORDER BY 2 DESC", rs -> {
            reasons.put(rs.getString(1), rs.getLong(2));
        }, c.get("id"));
        m.put("reasons", reasons);
        return m;
    }

    @SuppressWarnings("unchecked")
    public Map<String, Object> save(String id, Map<String, Object> b, String actor) throws Exception {
        String channel = String.valueOf(b.getOrDefault("channel", "SMS"));
        if (!Set.of("SMS", "OTA", "WEBHOOK", "USSD").contains(channel)) {
            throw new IllegalArgumentException("channel must be SMS, OTA, WEBHOOK or USSD");
        }
        if ("USSD".equals(channel)) {
            throw new IllegalArgumentException("USSD push needs network-initiated USSD in the MAP gateway (planned, BACKLOG E7)");
        }
        String kind = String.valueOf(b.getOrDefault("kind", "ONE_OFF"));
        if (b.get("webhookUrl") != null && !String.valueOf(b.get("webhookUrl")).isBlank()) {
            com.devicelens.core.UrlGuard.check(String.valueOf(b.get("webhookUrl")), allowPrivateWebhooks);
        } else if ("WEBHOOK".equals(channel)) {
            throw new IllegalArgumentException("a webhook campaign needs webhookUrl");
        }
        if (!Set.of("ONE_OFF", "TRIGGERED").contains(kind)) {
            throw new IllegalArgumentException("kind must be ONE_OFF or TRIGGERED");
        }
        if ("TRIGGERED".equals(kind) && (b.get("triggerType") == null || !String.valueOf(b.get("triggerType")).matches("[A-Z_]+"))) {
            throw new IllegalArgumentException("a triggered campaign needs triggerType (an event type such as DEVICE_CHANGE)");
        }
        String message = b.get("message") == null ? "" : String.valueOf(b.get("message"));
        if ("SMS".equals(channel) && message.isBlank()) {
            throw new IllegalArgumentException("an SMS campaign needs a message");
        }
        if (message.length() > 1530) {
            throw new IllegalArgumentException("message is longer than 10 SMS parts");
        }
        String sender = b.get("sender") == null ? "DeviceLens" : String.valueOf(b.get("sender")).trim();
        if (!sender.matches("[A-Za-z0-9 ._-]{1,11}") && !sender.matches("\\+?\\d{3,15}")) {
            throw new IllegalArgumentException("sender must be up to 11 letters/digits (alphanumeric) or a number of up to 15 digits");
        }
        if ("OTA".equals(channel) && (b.get("profileId") == null || String.valueOf(b.get("profileId")).isBlank())) {
            throw new IllegalArgumentException("an OTA campaign needs a settings profile (profileId)");
        }
        int throttle = range(b, "throttlePerSec", 50, 1, 2000);
        int quietFrom = range(b, "quietFromHour", 21, 0, 23);
        int quietTo = range(b, "quietToHour", 8, 0, 23);
        int cap = range(b, "frequencyCapDays", 7, 0, 365);
        Map<String, Object> filter = (Map<String, Object>) b.get("filter");
        if (filter != null) {
            SegmentQuery.where(filter, tenant);
        }
        if (id != null && get(id) == null) {
            throw new IllegalArgumentException("no campaign " + id);
        }
        String cid = id == null ? "cmp_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12) : id;
        int changed = jdbc.update("""
                INSERT INTO campaign (id, tenant, name, kind, channel, segment_id, filter, message, sender, profile_id, webhook_url, trigger_type,
                  trigger_subkind, throttle_per_sec, quiet_from_hour, quiet_to_hour, frequency_cap_days, created_by, status)
                VALUES (?,?,?,?,?,?,?::jsonb,?,?,?,?,?,?,?,?,?,?,?, 'DRAFT')
                ON CONFLICT (id) DO UPDATE SET name=EXCLUDED.name, kind=EXCLUDED.kind, channel=EXCLUDED.channel, segment_id=EXCLUDED.segment_id,
                  filter=EXCLUDED.filter, message=EXCLUDED.message, sender=EXCLUDED.sender, profile_id=EXCLUDED.profile_id, webhook_url=EXCLUDED.webhook_url,
                  trigger_type=EXCLUDED.trigger_type, trigger_subkind=EXCLUDED.trigger_subkind, throttle_per_sec=EXCLUDED.throttle_per_sec,
                  quiet_from_hour=EXCLUDED.quiet_from_hour, quiet_to_hour=EXCLUDED.quiet_to_hour, frequency_cap_days=EXCLUDED.frequency_cap_days,
                  status='DRAFT', updated_at=now()
                WHERE campaign.tenant = EXCLUDED.tenant AND campaign.status IN ('DRAFT', 'PENDING_APPROVAL')
                """, cid, tenant, String.valueOf(b.getOrDefault("name", "Untitled campaign")), kind, channel, b.get("segmentId"),
                filter == null ? null : json.writeValueAsString(filter), message, sender, b.get("profileId"),
                b.get("webhookUrl"), b.get("triggerType"), b.get("triggerSubkind"), throttle, quietFrom, quietTo, cap, actor);
        if (changed == 0) {
            // the status check is part of the UPDATE: a campaign that started meanwhile is never reset to draft
            throw new IllegalStateException("only draft campaigns can be edited; pause or stop first and clone");
        }
        return get(cid);
    }

    static int num(Object o, int def) {
        return o instanceof Number n ? n.intValue() : def;
    }

    static int range(Map<String, Object> b, String key, int def, int min, int max) {
        Object o = b.get(key);
        if (o == null) {
            return def;
        }
        int v;
        if (o instanceof Number n) {
            v = n.intValue();
        } else {
            try {
                v = Integer.parseInt(String.valueOf(o).trim());
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException(key + " must be a number");
            }
        }
        if (v < min || v > max) {
            throw new IllegalArgumentException(key + " must be " + min + "-" + max);
        }
        return v;
    }

    /** start | pause | stop | approve | submit. */
    public Map<String, Object> action(String id, String action, String actor) {
        Map<String, Object> c = get(id);
        if (c == null) {
            throw new IllegalArgumentException("no campaign " + id);
        }
        String st = String.valueOf(c.get("status"));
        switch (action) {
            case "submit" -> transition(id, st, Set.of("DRAFT"), "PENDING_APPROVAL");
            case "approve" -> {
                if (!Set.of("PENDING_APPROVAL", "DRAFT").contains(st)) {
                    throw new IllegalStateException("cannot approve a " + st + " campaign");
                }
                if (makerChecker && actor == null) {
                    throw new IllegalStateException("maker-checker: approval needs a signed-in user");
                }
                if (makerChecker && actor.equals(c.get("createdBy"))) {
                    throw new IllegalStateException("maker-checker: the creator cannot approve their own campaign");
                }
                jdbc.update("UPDATE campaign SET status='APPROVED', approved_by=?, approved_at=now(), updated_at=now() WHERE id=?", actor, id);
            }
            case "start" -> {
                Map<String, Object> f = effectiveFilter(c);
                if (SegmentQuery.constraints(f) == 0 && !Boolean.TRUE.equals(f.get("allActive"))) {
                    throw new IllegalStateException("this campaign has no audience conditions and would reach the whole active base; "
                            + "add a condition or set \"allActive\": true in the filter");
                }
                transition(id, st, Set.of("APPROVED", "PAUSED"), "RUNNING");
                // ONE_OFF audiences are built (or resumed after an interruption) by dispatch()
            }
            case "pause" -> transition(id, st, Set.of("RUNNING"), "PAUSED");
            case "stop" -> {
                transition(id, st, Set.of("RUNNING", "PAUSED", "APPROVED"), "STOPPED");
                jdbc.update("UPDATE delivery SET status='SKIPPED', reason='campaign stopped' WHERE campaign_id=? AND status='QUEUED'", id);
            }
            default -> throw new IllegalArgumentException("unknown action " + action);
        }
        return get(id);
    }

    void transition(String id, String from, Set<String> allowed, String to) {
        if (!allowed.contains(from)) {
            throw new IllegalStateException("cannot move a " + from + " campaign to " + to);
        }
        // conditional on the status we checked: two concurrent actions cannot both win
        if (jdbc.update("UPDATE campaign SET status=?, updated_at=now() WHERE id=? AND status=?", to, id, from) == 0) {
            throw new IllegalStateException("the campaign changed meanwhile; reload and try again");
        }
    }

    // ----------------------------------------------------------------------------- audience build

    @SuppressWarnings("unchecked")
    Map<String, Object> effectiveFilter(Map<String, Object> c) {
        Map<String, Object> f = new HashMap<>();
        if (c.get("segmentId") != null) {
            Map<String, Object> seg = segments.get(String.valueOf(c.get("segmentId")));
            if (seg != null) {
                f.putAll((Map<String, Object>) seg.get("filter"));
            }
        }
        if (c.get("filter") instanceof Map<?, ?> m) {
            f.putAll((Map<String, Object>) m);
        }
        return f;
    }

    /** Pulls the audience from ClickHouse in pages and queues it through the consent gates. */
    void buildAudience(String id) {
        try {
            Map<String, Object> c = get(id);
            Map<String, Object> f = effectiveFilter(c);
            String base = segments.sql(f, "s.imsi AS imsi, s.msisdn AS msisdn, s.tac AS tac, c.brand AS brand, c.name AS name, c.device_type AS type, c.os AS os");
            String last = "";
            int total = 0;
            while (true) {
                List<Map<String, Object>> page = ch.query(base + " AND s.imsi > " + SegmentQuery.lit(last) + " ORDER BY s.imsi LIMIT 20000");
                if (page.isEmpty()) {
                    break;
                }
                enqueue(c, page);
                total += page.size();
                last = String.valueOf(page.get(page.size() - 1).get("imsi"));
            }
            jdbc.update("UPDATE campaign SET audience_built_at=now() WHERE id=?", id);
            log.info("campaign {}: audience {} recipients", id, total);
        } catch (Exception e) {
            log.error("campaign {}: audience build failed", id, e);
            jdbc.update("UPDATE campaign SET status='PAUSED', updated_at=now() WHERE id=?", id);
        }
    }

    /** Applies the gates and inserts deliveries (QUEUED or SKIPPED with a reason). */
    void enqueue(Map<String, Object> c, List<Map<String, Object>> rows) throws Exception {
        String channel = String.valueOf(c.get("channel"));
        Map<String, String> resolved = resolve(rows.stream().map(r -> String.valueOf(r.get("imsi"))).toList());
        Set<String> optedOut = new java.util.HashSet<>();
        Set<String> capped = new java.util.HashSet<>();
        List<String> numbers = new ArrayList<>(resolved.values());
        if (!numbers.isEmpty()) {
            jdbc.query("SELECT msisdn FROM opt_out WHERE tenant=? AND msisdn = ANY(?)", rs -> {
                optedOut.add(rs.getString(1));
            }, tenant, numbers.toArray(String[]::new));
            int cap = num(c.get("frequencyCapDays"), 7);
            if (cap > 0) {
                jdbc.query("SELECT DISTINCT msisdn FROM delivery WHERE msisdn = ANY(?) AND status IN ('SENT','DELIVERED') AND sent_at > now() - make_interval(days => ?)",
                        rs -> {
                            capped.add(rs.getString(1));
                        }, numbers.toArray(String[]::new), cap);
            }
        }
        List<Object[]> batch = new ArrayList<>(rows.size());
        for (Map<String, Object> r : rows) {
            String imsi = String.valueOf(r.get("imsi"));
            String msisdn = resolved.get(imsi);
            String status = "QUEUED", reason = null;
            if ("WEBHOOK".equals(channel)) {
                // IMSI-keyed delivery (IoT, data-only SIMs included, decision ID4); the number only when it is
                // CONFIRMED and the person has not opted out
                if (msisdn != null && optedOut.contains(msisdn)) {
                    status = "SKIPPED";
                    reason = "opted out / DND";
                } else if (msisdn != null && capped.contains(msisdn)) {
                    status = "SKIPPED";
                    reason = "frequency cap";
                }
            } else if (msisdn == null) {
                status = "SKIPPED";
                reason = String.valueOf(r.get("msisdn")).isEmpty() ? "no number (data-only or IoT SIM)" : "number not confirmed within freshness window";
            } else if (optedOut.contains(msisdn)) {
                status = "SKIPPED";
                reason = "opted out / DND";
            } else if (capped.contains(msisdn)) {
                status = "SKIPPED";
                reason = "frequency cap";
            } else if ("OTA".equals(channel) && ("iOS".equals(r.get("os")) || !Set.of("SMARTPHONE", "FEATURE_PHONE").contains(String.valueOf(r.get("type"))))) {
                status = "SKIPPED";
                reason = "device does not accept OMA CP";
            }
            Map<String, Object> ctx = new LinkedHashMap<>();
            ctx.put("brand", r.get("brand"));
            ctx.put("model", r.get("name"));
            ctx.put("tac", r.get("tac"));
            batch.add(new Object[]{c.get("id"), imsi, msisdn, status, reason, json.writeValueAsString(ctx)});
        }
        if ("TRIGGERED".equals(c.get("kind"))) {
            // A triggered campaign messages the same subscriber again on a later event, once the frequency
            // cap has passed since the previous message; a row still queued or in flight is left alone.
            int cap = num(c.get("frequencyCapDays"), 7);
            List<Object[]> rearm = new ArrayList<>(batch.size());
            for (Object[] r : batch) {
                rearm.add(new Object[]{r[0], r[1], r[2], r[3], r[4], r[5], cap});
            }
            jdbc.batchUpdate("INSERT INTO delivery (campaign_id, imsi, msisdn, status, reason, context) VALUES (?,?,?,?,?,?::jsonb) "
                    + "ON CONFLICT (campaign_id, imsi) DO UPDATE SET msisdn=EXCLUDED.msisdn, status=EXCLUDED.status, reason=EXCLUDED.reason, "
                    + "context=EXCLUDED.context, queued_at=now(), sent_at=NULL, done_at=NULL, message_id=NULL, parts=NULL "
                    + "WHERE delivery.status NOT IN ('QUEUED','SENDING') "
                    + "AND coalesce(delivery.done_at, delivery.sent_at, delivery.queued_at) < now() - make_interval(days => ?)", rearm);
            return;
        }
        jdbc.batchUpdate("INSERT INTO delivery (campaign_id, imsi, msisdn, status, reason, context) VALUES (?,?,?,?,?,?::jsonb) ON CONFLICT DO NOTHING", batch);
    }

    /** IMSI → CONFIRMED MSISDN from the Identity Service (use = campaigns freshness). */
    Map<String, String> resolve(List<String> imsis) throws Exception {
        byte[] body = json.writeValueAsBytes(Map.of("imsis", imsis, "use", "campaigns"));
        HttpResponse<String> r = http.send(HttpRequest.newBuilder(URI.create(identityUrl + "/api/v1/identity/resolve")).timeout(Duration.ofSeconds(30))
                .header("Content-Type", "application/json").header("X-Service-Key", serviceKey).POST(HttpRequest.BodyPublishers.ofByteArray(body)).build(),
                HttpResponse.BodyHandlers.ofString());
        if (r.statusCode() != 200) {
            throw new IllegalStateException("identity resolve failed: " + r.statusCode());
        }
        Map<String, String> out = new HashMap<>();
        json.readTree(r.body()).path("resolved").fields().forEachRemaining(e -> out.put(e.getKey(), e.getValue().asText()));
        return out;
    }

    // ------------------------------------------------------------------------------------ sending

    static boolean quiet(int from, int to, LocalTime now) {
        int h = now.getHour();
        if (from == to) {
            return false;
        }
        return from < to ? h >= from && h < to : h >= from || h < to;
    }

    private final Map<String, Boolean> building = new ConcurrentHashMap<>();

    @Scheduled(fixedDelay = 1000)
    public void dispatch() {
        for (Map<String, Object> c : jdbc.queryForList("SELECT " + COLS + " FROM campaign WHERE tenant=? AND status='RUNNING'", tenant)) {
            String id = String.valueOf(c.get("id"));
            if ("ONE_OFF".equals(c.get("kind")) && c.get("audienceBuiltAt") == null && building.putIfAbsent(id, true) == null) {
                // first start, a restart from PAUSED or an engine restart mid-build: (re)build; enqueue is idempotent
                senders.submit(() -> {
                    try {
                        buildAudience(id);
                    } finally {
                        building.remove(id);
                    }
                });
            }
            if (quiet(num(c.get("quietFromHour"), 21), num(c.get("quietToHour"), 8), LocalTime.now(zone))) {
                continue;
            }
            if (sending.putIfAbsent(id, true) == null) {
                senders.submit(() -> {
                    try {
                        sendBatch(c);
                    } finally {
                        sending.remove(id);
                    }
                });
            }
        }
    }

    /** One second's worth of sends at the campaign throttle. */
    void sendBatch(Map<String, Object> c) {
        String id = String.valueOf(c.get("id"));
        int rate = Math.max(1, num(c.get("throttlePerSec"), 50));
        long t0 = System.currentTimeMillis();
        // Claim rows atomically: several engine instances never send the same message.
        List<Map<String, Object>> due = jdbc.queryForList("UPDATE delivery SET status='SENDING', sent_at=now() WHERE (campaign_id, imsi) IN ("
                + "SELECT campaign_id, imsi FROM delivery WHERE campaign_id=? AND status='QUEUED' AND queued_at <= now() ORDER BY queued_at LIMIT ? FOR UPDATE SKIP LOCKED) "
                + "RETURNING imsi, msisdn, context::text AS context", id, rate);
        if (due.isEmpty()) {
            if ("ONE_OFF".equals(c.get("kind")) && jdbc.queryForObject("SELECT audience_built_at IS NOT NULL FROM campaign WHERE id=?", Boolean.class, id)
                    && jdbc.queryForObject("SELECT count(*) FROM delivery WHERE campaign_id=? AND status IN ('QUEUED','SENDING')", Long.class, id) == 0) {
                jdbc.update("UPDATE campaign SET status='COMPLETED', updated_at=now() WHERE id=? AND status='RUNNING'", id);
            }
            return;
        }
        java.util.Set<String> handled = new java.util.HashSet<>();
        try {
            // Consent is re-checked at send time: a STOP received after the audience was built wins.
            List<String> numbers = due.stream().map(d -> (String) d.get("msisdn")).filter(m -> m != null && !m.isEmpty()).toList();
            java.util.Set<String> optedOut = new java.util.HashSet<>();
            if (!numbers.isEmpty()) {
                jdbc.query("SELECT msisdn FROM opt_out WHERE tenant=? AND msisdn = ANY(?)", rs -> {
                    optedOut.add(rs.getString(1));
                }, tenant, numbers.toArray(String[]::new));
            }
            // The binding is re-checked too: a SIM swap or a recycled number since the audience was built must not
            // send the message to someone else's phone. One Identity call per batch.
            Map<String, String> now = Map.of();
            if (!"WEBHOOK".equals(c.get("channel"))) {
                try {
                    now = resolve(due.stream().map(d -> String.valueOf(d.get("imsi"))).toList());
                } catch (Exception e) {
                    // Identity unreachable: send nothing; the finally block returns the claims to the queue
                    log.warn("campaign {}: binding check failed, batch postponed: {}", id, e.getMessage());
                    return;
                }
            }
            List<Map<String, Object>> send = new ArrayList<>();
            for (Map<String, Object> d : due) {
                if (d.get("msisdn") != null && optedOut.contains((String) d.get("msisdn"))) {
                    jdbc.update("UPDATE delivery SET status='SKIPPED', reason='opted out before sending' WHERE campaign_id=? AND imsi=?", id, d.get("imsi"));
                    handled.add(String.valueOf(d.get("imsi")));
                } else if (!"WEBHOOK".equals(c.get("channel")) && !java.util.Objects.equals(now.get(String.valueOf(d.get("imsi"))), d.get("msisdn"))) {
                    jdbc.update("UPDATE delivery SET status='SKIPPED', reason='number changed or no longer confirmed before sending' WHERE campaign_id=? AND imsi=?",
                            id, d.get("imsi"));
                    handled.add(String.valueOf(d.get("imsi")));
                } else {
                    send.add(d);
                }
            }
            String channel = String.valueOf(c.get("channel"));
            if ("WEBHOOK".equals(channel)) {
                if (!send.isEmpty()) {
                    sendWebhook(c, send);
                    send.forEach(d -> handled.add(String.valueOf(d.get("imsi"))));
                }
            } else {
                // submits run concurrently inside the SMPP window; each row is marked handled the moment its
                // submit was attempted, so a later database error can never requeue (and resend) it
                List<java.util.concurrent.Future<Object[]>> futures = new ArrayList<>();
                for (Map<String, Object> d : send) {
                    futures.add(senders.submit(() -> {
                        Object[] r = sendOne(c, d);
                        if (!"QUEUED".equals(r[0]) || r[1] == null || !String.valueOf(r[1]).startsWith("retry")) {
                            synchronized (handled) {
                                handled.add(String.valueOf(d.get("imsi")));
                            }
                        }
                        return r;
                    }));
                }
                List<Object[]> outcomes = new ArrayList<>();
                for (var f : futures) {
                    try {
                        outcomes.add(f.get());
                    } catch (Exception e) {
                        log.warn("campaign {}: send failed: {}", id, e.toString());
                    }
                }
                for (Object[] r : outcomes) {
                    jdbc.update("UPDATE delivery SET status=?, reason=?, message_id=coalesce(?, message_id), parts=?, sent_at=now() WHERE campaign_id=? AND imsi=? "
                            + "AND status IN ('SENDING','SENT')", r);
                    synchronized (handled) {
                        handled.add(String.valueOf(r[5]));
                    }
                }
            }
        } finally {
            // anything claimed but not handled (an error mid-batch) goes back to the queue: never sent, never lost
            List<Object[]> back = new ArrayList<>();
            for (Map<String, Object> d : due) {
                if (!handled.contains(String.valueOf(d.get("imsi")))) {
                    back.add(new Object[]{id, d.get("imsi")});
                }
            }
            if (!back.isEmpty()) {
                jdbc.batchUpdate("UPDATE delivery SET status='QUEUED' WHERE campaign_id=? AND imsi=? AND status='SENDING'", back);
            }
        }
        long left = 1000 - (System.currentTimeMillis() - t0);
        if (left > 0) {
            try {
                Thread.sleep(left);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
        }
    }

    /** Rows left in SENDING by a stopped instance: outcome unknown, so never resent (no duplicate SMS). */
    @Scheduled(fixedDelay = 300_000)
    public void reapStale() {
        jdbc.update("UPDATE delivery SET status='FAILED', reason='interrupted while sending; not resent to avoid a duplicate' "
                + "WHERE status='SENDING' AND sent_at < now() - INTERVAL '30 minutes'");
    }

    Object[] sendOne(Map<String, Object> c, Map<String, Object> d) {
        String msisdn = String.valueOf(d.get("msisdn"));
        String imsi = String.valueOf(d.get("imsi"));
        String sender = java.util.Objects.toString(c.get("sender"), "DeviceLens");
        boolean alpha = !sender.matches("\\+?\\d+");
        List<byte[]> payloads = new ArrayList<>();
        int dc, esm;
        try {
            if ("OTA".equals(c.get("channel"))) {
                Map<String, Object> p = jdbc.queryForMap("SELECT name, settings::text AS settings, pin_mode, user_pin FROM settings_profile WHERE id=?", c.get("profileId"));
                @SuppressWarnings("unchecked") Map<String, Object> settings = json.readValue(String.valueOf(p.get("settings")), Map.class);
                byte[] push = OmaCp.wspPush(OmaCp.wbxml(settings, String.valueOf(p.get("name"))), String.valueOf(p.get("pin_mode")), imsi, (String) p.get("user_pin"));
                payloads.addAll(OmaCp.smsParts(push, udhRef.incrementAndGet() & 0xFF));
                dc = 0xF5;
                esm = 0x40;
            } else {
                String text = render(java.util.Objects.toString(c.get("message"), ""), msisdn, java.util.Objects.toString(d.get("context"), "{}"));
                if (text.isBlank()) {
                    return new Object[]{"FAILED", "empty message", null, 0, c.get("id"), imsi};
                }
                List<Smpp.Part> parts = Smpp.parts(text, udhRef.incrementAndGet() & 0xFF);
                parts.forEach(p -> payloads.add(p.payload()));
                dc = parts.get(0).dataCoding();
                esm = parts.get(0).esmClass();
            }
        } catch (Exception e) {
            return new Object[]{"FAILED", "render: " + e.getMessage(), null, 0, c.get("id"), imsi};
        }
        String firstId = null;
        // heartbeat: the stale-row reaper measures from the actual submit, not from the claim
        jdbc.update("UPDATE delivery SET sent_at=now() WHERE campaign_id=? AND imsi=?", c.get("id"), imsi);
        for (int i = 0; i < payloads.size(); i++) {
            Smpp.Sm sm = new Smpp.Sm("", alpha ? 5 : 1, alpha ? 0 : 1, sender, 1, 1, msisdn, esm, 0, 0, i == payloads.size() - 1 ? 1 : 0, dc, payloads.get(i), null);
            SmppClient.SubmitResult r = smpp.submit(sm);
            if (!r.ok()) {
                registry.counter("devicelens_campaign_sends_total", "channel", String.valueOf(c.get("channel")), "result", "failed").increment();
                if (i == 0 && (r.status() == SmppClient.NOT_SENT || r.status() == Smpp.ESME_RTHROTTLED)) {
                    // nothing reached the SMSC: safe to queue again
                    return new Object[]{"QUEUED", "retry: " + (r.status() == SmppClient.NOT_SENT ? "SMSC not connected" : "SMSC throttled"), null, 0, c.get("id"), imsi};
                }
                if (r.status() == SmppClient.NO_ANSWER) {
                    return new Object[]{"FAILED", "SMSC did not answer; not resent to avoid a duplicate", null, payloads.size(), c.get("id"), imsi};
                }
                return new Object[]{"FAILED", (i > 0 ? "partial: " + i + " of " + payloads.size() + " parts sent; " : "") + "SMSC status " + r.status(), null,
                        payloads.size(), c.get("id"), imsi};
            }
            if (i == payloads.size() - 1) {
                firstId = r.messageId();   // receipt is requested on the last part
                // record the id now: the receipt may arrive before this batch is finished
                jdbc.update("UPDATE delivery SET status='SENT', message_id=?, parts=? WHERE campaign_id=? AND imsi=?", firstId, payloads.size(), c.get("id"), imsi);
            }
        }
        registry.counter("devicelens_campaign_sends_total", "channel", String.valueOf(c.get("channel")), "result", "sent").increment();
        return new Object[]{"SENT", null, firstId, payloads.size(), c.get("id"), imsi};
    }

    String render(String template, String msisdn, String contextJson) {
        String t = template == null ? "" : template;
        try {
            JsonNode ctx = json.readTree(contextJson == null ? "{}" : contextJson);
            String brand = ctx.path("brand").asText(""), model = ctx.path("model").asText("");
            t = t.replace("{brand}", brand).replace("{model}", model.isEmpty() ? "your phone" : model).replace("{msisdn}", msisdn);
        } catch (Exception ignored) {
            // keep the template
        }
        return t;
    }

    void sendWebhook(Map<String, Object> c, List<Map<String, Object>> due) {
        List<Map<String, Object>> rec = new ArrayList<>();
        for (Map<String, Object> d : due) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("deliveryId", c.get("id") + ":" + d.get("imsi"));   // stable across retries: de-duplicate on it
            m.put("imsi", d.get("imsi"));
            m.put("msisdn", d.get("msisdn"));
            try {
                m.put("device", json.readValue(String.valueOf(d.get("context")), Map.class));
            } catch (Exception ignored) {
                // optional
            }
            rec.add(m);
        }
        String status, reason = null;
        try {
            int code = webhook.post(String.valueOf(c.get("webhookUrl")), String.valueOf(c.get("id")), rec);
            status = code / 100 == 2 ? "DELIVERED" : "FAILED";
            reason = code / 100 == 2 ? null : "webhook HTTP " + code;
        } catch (Exception e) {
            status = "FAILED";
            reason = "webhook: " + e.getMessage();
        }
        List<Object[]> u = new ArrayList<>();
        for (Map<String, Object> d : due) {
            u.add(new Object[]{c.get("id"), d.get("imsi")});
        }
        if ("DELIVERED".equals(status)) {
            jdbc.batchUpdate("UPDATE delivery SET status='DELIVERED', reason=NULL, attempts=attempts+1, sent_at=now(), done_at=now() WHERE campaign_id=? AND imsi=?", u);
        } else {
            // a webhook (unlike an SMS) is safe to resend: each recipient carries a stable deliveryId the
            // receiver de-duplicates on; back to the queue with backoff up to WEBHOOK_ATTEMPTS, then failed
            String r = reason;
            List<Object[]> v = u.stream().map(x -> new Object[]{WEBHOOK_ATTEMPTS, WEBHOOK_ATTEMPTS, "retry: " + r, r, WEBHOOK_ATTEMPTS, x[0], x[1]}).toList();
            jdbc.batchUpdate("UPDATE delivery SET attempts=attempts+1, status=CASE WHEN attempts+1 < ? THEN 'QUEUED' ELSE 'FAILED' END, "
                    + "reason=CASE WHEN attempts+1 < ? THEN ? ELSE ? END, queued_at=now() + make_interval(secs => 30 * (attempts+1)), sent_at=now(), "
                    + "done_at=CASE WHEN attempts+1 >= ? THEN now() END WHERE campaign_id=? AND imsi=?", v);
        }
    }

    // ----------------------------------------------------------------------------- receipts / MO

    void onReceipt(String messageId, Map<String, String> r) {
        if (messageId == null) {
            return;
        }
        String stat = r.getOrDefault("stat", "");
        String status = "DELIVRD".equals(stat) ? "DELIVERED" : Set.of("ENROUTE", "ACCEPTD").contains(stat) ? null : "FAILED";
        if (status != null) {
            jdbc.update("UPDATE delivery SET status=?, reason=?, done_at=now() WHERE message_id=? AND status IN ('SENT','SENDING')", status,
                    "FAILED".equals(status) ? stat + " err " + r.getOrDefault("err", "") : null, messageId);
        }
    }

    @Value("${devicelens.country-code:}")
    private String countryCode;

    /** International format without '+' (as the identity graph stores numbers): "+999 911…", "00999911…", "0911…" → "999911…". */
    static String normaliseMsisdn(String raw, String countryCode) {
        String d = raw == null ? "" : raw.replaceAll("[^0-9]", "");
        if (d.startsWith("00")) {
            d = d.substring(2);
        } else if (d.startsWith("0") && countryCode != null && !countryCode.isBlank()) {
            d = countryCode + d.substring(1);
        }
        return d;
    }

    /** First word, letters and digits only: "Stop.", " stop please" → "STOP". */
    static String keyword(String text) {
        String t = text == null ? "" : text.trim();
        int sp = t.indexOf(' ');
        return (sp > 0 ? t.substring(0, sp) : t).replaceAll("[^\\p{L}\\p{N}]", "").toUpperCase();
    }

    /** Runs before the SMSC is acknowledged: if this throws, the deliver_sm is refused and redelivered. */
    void onMo(String from, String text) {
        if (Set.of("STOP", "UNSUBSCRIBE", "END", "CANCEL", "ቁም").contains(keyword(text))) {
            jdbc.update("INSERT INTO opt_out (tenant, msisdn, source) VALUES (?,?, 'STOP_SMS') ON CONFLICT DO NOTHING", tenant, normaliseMsisdn(from, countryCode));
            registry.counter("devicelens_campaign_optouts_total", "source", "STOP_SMS").increment();
        }
    }

    // ------------------------------------------------------------------------------ triggered

    /**
     * Triggered campaigns: events of the configured type (and subkind) whose subscriber matches the
     * filter. Matching is batched: one ClickHouse query per campaign per poll, not per event.
     */
    @KafkaListener(topics = "${devicelens.topics.events:dmc.events}", groupId = "devicelens-campaigns-triggers", batch = "true")
    public void onEvents(List<ConsumerRecord<String, byte[]>> records) throws Exception {
        List<Map<String, Object>> triggered = jdbc.queryForList("SELECT " + COLS + " FROM campaign WHERE tenant=? AND status='RUNNING' AND kind='TRIGGERED'", tenant);
        if (triggered.isEmpty()) {
            return;
        }
        List<DeviceEvent> events = new ArrayList<>(records.size());
        for (ConsumerRecord<String, byte[]> r : records) {
            if (r.value() == null) {
                continue;
            }
            try {
                DeviceEvent e = DeviceEvent.parseFrom(r.value());
                // a backlog replay (consumer lag, restore) must not message people about old events
                if (!e.getShadow() && e.getDetectedAtMs() > System.currentTimeMillis() - TRIGGER_MAX_AGE_MS) {
                    events.add(e);
                }
            } catch (Exception ignored) {
                // undecodable: skip
            }
        }
        for (Map<String, Object> c : triggered) {
            Object sub = c.get("triggerSubkind");
            Map<String, DeviceEvent> hits = new LinkedHashMap<>();
            for (DeviceEvent e : events) {
                if (e.getType().name().equals(c.get("triggerType")) && (sub == null || String.valueOf(sub).isBlank() || String.valueOf(sub).equals(e.getSubkind()))) {
                    hits.put(e.getImsi(), e);
                }
            }
            if (hits.isEmpty()) {
                continue;
            }
            Map<String, Object> f = effectiveFilter(c);
            f.put("lastSeenDays", 3650);
            String in = String.join(",", hits.keySet().stream().map(SegmentQuery::lit).toList());
            List<Map<String, Object>> rows = new ArrayList<>(ch.query(segments.sql(f, "s.imsi AS imsi, s.msisdn AS msisdn, s.tac AS tac, c.brand AS brand, "
                    + "c.name AS name, c.device_type AS type, c.os AS os") + " AND s.imsi IN (" + in + ")"));
            if (f.size() <= 1) {
                // no device filter: subscribers whose state has not landed yet still qualify on the event's own device
                java.util.Set<String> found = new java.util.HashSet<>();
                rows.forEach(r -> found.add(String.valueOf(r.get("imsi"))));
                for (DeviceEvent e : hits.values()) {
                    if (!found.contains(e.getImsi())) {
                        Map<String, Object> r = new LinkedHashMap<>();
                        r.put("imsi", e.getImsi());
                        r.put("msisdn", e.getMsisdn());
                        r.put("tac", e.getTac());
                        rows.add(r);
                    }
                }
            }
            if (!rows.isEmpty()) {
                enqueue(c, rows);
                registry.counter("devicelens_campaign_triggers_total", "campaign", String.valueOf(c.get("id"))).increment(rows.size());
            }
        }
    }

    // --------------------------------------------------------------------------------- deliveries

    public Map<String, Object> deliveries(String id, String status, int page, int size) {
        StringBuilder w = new StringBuilder("WHERE campaign_id=?");
        List<Object> a = new ArrayList<>(List.of(id));
        if (status != null && !status.isBlank()) {
            w.append(" AND status=?");
            a.add(status);
        }
        Long total = jdbc.queryForObject("SELECT count(*) FROM delivery " + w, Long.class, a.toArray());
        a.add(size);
        a.add((long) page * size);
        List<Map<String, Object>> items = jdbc.queryForList("SELECT msisdn, imsi, status, reason, parts, coalesce(done_at, sent_at, queued_at) AS at FROM delivery " + w
                + " ORDER BY coalesce(done_at, sent_at, queued_at) DESC LIMIT ? OFFSET ?", a.toArray());
        return Map.of("items", items, "total", total == null ? 0 : total, "page", page, "size", size);
    }
}
