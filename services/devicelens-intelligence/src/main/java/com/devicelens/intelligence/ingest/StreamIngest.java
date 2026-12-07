package com.devicelens.intelligence.ingest;

import com.devicelens.intelligence.cases.CaseService;
import com.devicelens.intelligence.ch.ClickHouse;
import com.devicelens.proto.v1.BaselineDevice;
import com.devicelens.proto.v1.CollectorStats;
import com.devicelens.proto.v1.DeviceEvent;
import com.devicelens.proto.v1.SourceAttribution;
import com.devicelens.proto.v1.SubscriberState;
import com.devicelens.proto.v1.TripletChange;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.MeterRegistry;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Keeps the read stores current from the Detection Engine's topics (batch listeners, at-least-once;
 * every write is idempotent): events and changes into ClickHouse, latest subscriber state into
 * Postgres (point lookups) and ClickHouse (analytics), collector statistics into ClickHouse.
 */
@Component
public class StreamIngest {

    private static final Logger log = LoggerFactory.getLogger(StreamIngest.class);

    private final ClickHouse ch;
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final CaseService cases;
    private final LiveEvents live;
    private final MeterRegistry registry;

    public StreamIngest(ClickHouse ch, JdbcTemplate jdbc, ObjectMapper json, CaseService cases, LiveEvents live, MeterRegistry registry) {
        this.ch = ch;
        this.jdbc = jdbc;
        this.json = json;
        this.cases = cases;
        this.live = live;
        this.registry = registry;
    }

    static String iso(long ms) {
        return ms <= 0 ? "1970-01-01 00:00:00.000" : Instant.ofEpochMilli(ms).toString();
    }

    // ------------------------------------------------------------------------------------- events

    @KafkaListener(topics = "${devicelens.topics.events:dmc.events}", groupId = "devicelens-intelligence-events", batch = "true")
    public void events(List<ConsumerRecord<String, byte[]>> records) throws Exception {
        List<Map<String, Object>> rows = new ArrayList<>(records.size());
        List<DeviceEvent> forCases = new ArrayList<>();
        for (ConsumerRecord<String, byte[]> r : records) {
            DeviceEvent e = parse(r, DeviceEvent::parseFrom);
            if (e == null) {
                continue;
            }
            rows.add(eventRow(e));
            if (!e.getShadow()) {
                forCases.add(e);
                live.publish(e);
            }
        }
        ch.insert("events", rows);
        cases.onEvents(forCases);
        registry.counter("intelligence_events_ingested_total").increment(rows.size());
    }

    public static Map<String, Object> eventRow(DeviceEvent e) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("tenant", e.getTenant());
        m.put("id", e.getId());
        m.put("version", e.getVersion());
        m.put("event_time", iso(e.getEventTimeMs()));
        m.put("detected_at", iso(e.getDetectedAtMs()));
        m.put("type", e.getType().name());
        m.put("subkind", e.getSubkind());
        m.put("severity", e.getSeverity().name());
        m.put("imsi", e.getImsi());
        m.put("msisdn", e.getMsisdn());
        m.put("imei14", e.getImei14());
        m.put("tac", e.getTac());
        m.put("prev_imsi", e.getPrevious().getImsi());
        m.put("prev_msisdn", e.getPrevious().getMsisdn());
        m.put("prev_imei14", e.getPrevious().getImei14());
        m.put("prev_tac", e.getPrevious().getTac());
        m.put("prev_since", iso(e.getPrevious().getSinceMs()));
        m.put("confidence", e.getConfidence());
        m.put("roaming", e.getRoaming() ? 1 : 0);
        m.put("rule_id", e.getRuleId());
        m.put("shadow", e.getShadow() ? 1 : 0);
        SourceAttribution a = e.getAttribution();
        m.put("adapter", a.getAdapter());
        m.put("node", a.getNode());
        m.put("interface", a.getInterface());
        m.put("details", e.getDetailsMap());
        return m;
    }

    // ------------------------------------------------------------------------------------ changes

    @KafkaListener(topics = "${devicelens.topics.changes:dmc.changes}", groupId = "devicelens-intelligence-changes", batch = "true")
    public void changes(List<ConsumerRecord<String, byte[]>> records) throws Exception {
        List<Map<String, Object>> rows = new ArrayList<>(records.size());
        for (ConsumerRecord<String, byte[]> r : records) {
            TripletChange c = parse(r, TripletChange::parseFrom);
            if (c == null) {
                continue;
            }
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("tenant", c.getTenant());
            m.put("id", c.getId());
            m.put("at", iso(c.getAtMs()));
            m.put("imsi", c.getImsi());
            m.put("field", c.getField().name());
            m.put("old_value", c.getOldValue());
            m.put("new_value", c.getNewValue());
            m.put("adapter", c.getAttribution().getAdapter());
            m.put("node", c.getAttribution().getNode());
            rows.add(m);
        }
        ch.insert("changes", rows, batchToken(records));
    }

    // -------------------------------------------------------------------------------------- state

    @KafkaListener(topics = "${devicelens.topics.state:dmc.state}", groupId = "devicelens-intelligence-state", batch = "true",
            concurrency = "${devicelens.intelligence.state-consumers:3}")
    public void state(List<ConsumerRecord<String, byte[]>> records) throws Exception {
        Map<String, SubscriberState> latest = new LinkedHashMap<>();
        for (ConsumerRecord<String, byte[]> r : records) {
            SubscriberState s = parse(r, SubscriberState::parseFrom);
            if (s != null) {
                latest.merge(s.getTenant() + "|" + s.getImsi(), s, (a, b) -> b.getLastSeenMs() >= a.getLastSeenMs() ? b : a);
            }
        }
        if (latest.isEmpty()) {
            return;
        }
        List<Object[]> pg = new ArrayList<>(latest.size());
        List<Map<String, Object>> chLatest = new ArrayList<>(latest.size());
        List<Map<String, Object>> chDaily = new ArrayList<>(latest.size());
        for (SubscriberState s : latest.values()) {
            List<Map<String, Object>> baseline = new ArrayList<>();
            for (BaselineDevice d : s.getBaselineList()) {
                baseline.add(Map.of("imei14", d.getImei14(), "firstSeen", d.getFirstSeenMs(), "lastSeen", d.getLastSeenMs(), "sightings", d.getSightings()));
            }
            SourceAttribution a = s.getLastSource();
            Map<String, Object> src = new LinkedHashMap<>();
            src.put("collectorId", a.getCollectorId());
            src.put("site", a.getSite());
            src.put("adapter", a.getAdapter());
            src.put("mode", a.getMode().name());
            src.put("link", a.getLink());
            src.put("peer", a.getPeer());
            src.put("node", a.getNode());
            src.put("interface", a.getInterface());
            String state = s.getBindingState().name().replace("_BINDING", "");
            pg.add(new Object[]{s.getTenant(), s.getImsi(), s.getMsisdn(), state, s.getImei14(), s.getImeisvSv(), s.getTac(),
                    ts(s.getFirstSeenMs()), ts(s.getLastSeenMs()), ts(s.getDeviceSinceMs()), ts(s.getMsisdnSinceMs()), (int) s.getRatMask(),
                    s.getLastRat().name(), s.getLastLocation().getArea(), s.getLastLocation().getCell(), s.getRoaming(), s.getIot(),
                    s.getDeviceChanges12M(), json.writeValueAsString(src), json.writeValueAsString(baseline)});
            Map<String, Object> l = new LinkedHashMap<>();
            l.put("tenant", s.getTenant());
            l.put("imsi", s.getImsi());
            l.put("msisdn", s.getMsisdn());
            l.put("imei14", s.getImei14());
            l.put("tac", s.getTac());
            l.put("rat_mask", s.getRatMask());
            l.put("last_rat", s.getLastRat().name());
            l.put("roaming", s.getRoaming() ? 1 : 0);
            l.put("iot", s.getIot() ? 1 : 0);
            l.put("binding_state", state);
            l.put("area", s.getLastLocation().getArea());
            l.put("first_seen", iso(s.getFirstSeenMs()));
            l.put("last_seen", iso(s.getLastSeenMs()));
            chLatest.add(l);
            Map<String, Object> d = new LinkedHashMap<>();
            LocalDate day = LocalDate.ofInstant(Instant.ofEpochMilli(Math.max(1, s.getLastSeenMs())), ZoneOffset.UTC);
            d.put("date", day.toString());
            d.put("tenant", s.getTenant());
            d.put("imsi", s.getImsi());
            d.put("tac", s.getTac());
            // radios used on that day only; states from before the per-day mask existed fall back to the lifetime mask
            d.put("rat_mask", s.getRatDay() == day.toEpochDay() ? s.getRatMaskDay() : s.getRatDay() == 0 ? s.getRatMask() : 0);
            d.put("roaming", s.getRoaming() ? 1 : 0);
            d.put("area", s.getLastLocation().getArea());
            chDaily.add(d);
        }
        jdbc.batchUpdate("""
                INSERT INTO subscriber (tenant, imsi, msisdn, binding_state, imei14, sv, tac, first_seen, last_seen, device_since, msisdn_since,
                  rat_mask, last_rat, area, cell, roaming, iot, device_changes_12m, last_source, baseline)
                VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?::jsonb,?::jsonb)
                ON CONFLICT (tenant, imsi) DO UPDATE SET msisdn=EXCLUDED.msisdn, binding_state=EXCLUDED.binding_state, imei14=EXCLUDED.imei14,
                  sv=EXCLUDED.sv, tac=EXCLUDED.tac, first_seen=EXCLUDED.first_seen, last_seen=EXCLUDED.last_seen, device_since=EXCLUDED.device_since,
                  msisdn_since=EXCLUDED.msisdn_since, rat_mask=EXCLUDED.rat_mask, last_rat=EXCLUDED.last_rat, area=EXCLUDED.area, cell=EXCLUDED.cell,
                  roaming=EXCLUDED.roaming, iot=EXCLUDED.iot, device_changes_12m=EXCLUDED.device_changes_12m, last_source=EXCLUDED.last_source,
                  baseline=EXCLUDED.baseline
                WHERE subscriber.last_seen IS NULL OR EXCLUDED.last_seen >= subscriber.last_seen
                """, pg);
        ch.insert("subscriber_latest", chLatest);
        ch.insert("subscriber_daily", chDaily);
        registry.counter("intelligence_states_ingested_total").increment(pg.size());
    }

    // ---------------------------------------------------------------------------- collector stats

    @KafkaListener(topics = "${devicelens.topics.collector-stats:dmc.collector.stats}", groupId = "devicelens-intelligence-stats", batch = "true")
    public void stats(List<ConsumerRecord<String, byte[]>> records) throws Exception {
        List<Map<String, Object>> rows = new ArrayList<>();
        for (ConsumerRecord<String, byte[]> r : records) {
            CollectorStats s = parse(r, CollectorStats::parseFrom);
            if (s == null) {
                continue;
            }
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("window_start", iso(s.getWindowStartMs()));
            m.put("collector_id", s.getCollectorId());
            m.put("site", s.getSite());
            m.put("adapter", s.getAdapter());
            m.put("link", s.getLink());
            m.put("node", s.getNode());
            m.put("window_ms", s.getWindowMs());
            m.put("received", s.getReceived());
            m.put("published", s.getPublished());
            m.put("deduplicated", s.getDeduplicated());
            m.put("errors", s.getErrors());
            m.put("with_imsi", s.getWithImsi());
            m.put("with_msisdn", s.getWithMsisdn());
            m.put("with_imei", s.getWithImei());
            m.put("eir_white", s.getEirWhite());
            m.put("eir_grey", s.getEirGrey());
            m.put("eir_black", s.getEirBlack());
            m.put("p99_answer_ms", s.getP99AnswerMs());
            rows.add(m);
        }
        ch.insert("collector_stats", rows, batchToken(records));
    }

    // ---------------------------------------------------------------------------------- helpers

    /** Deterministic for a batch of offsets: a redelivered identical batch carries the same token. */
    static String batchToken(List<ConsumerRecord<String, byte[]>> records) throws Exception {
        java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-256");
        for (ConsumerRecord<String, byte[]> r : records) {
            md.update((r.topic() + ":" + r.partition() + ":" + r.offset() + ";").getBytes(java.nio.charset.StandardCharsets.US_ASCII));
        }
        return java.util.HexFormat.of().formatHex(md.digest());
    }

    interface Parser<T> {
        T parse(byte[] b) throws Exception;
    }

    private <T> T parse(ConsumerRecord<String, byte[]> r, Parser<T> p) {
        if (r.value() == null) {
            return null;
        }
        try {
            return p.parse(r.value());
        } catch (Exception e) {
            log.warn("undecodable record {}-{}@{}", r.topic(), r.partition(), r.offset());
            return null;
        }
    }

    static Timestamp ts(long ms) {
        return ms <= 0 ? null : new Timestamp(ms);
    }
}
