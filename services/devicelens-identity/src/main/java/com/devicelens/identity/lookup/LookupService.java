package com.devicelens.identity.lookup;

import com.devicelens.core.Keys;
import com.devicelens.core.Topics;
import com.devicelens.identity.IdentityProperties;
import com.devicelens.proto.v1.BindingState;
import com.devicelens.proto.v1.CollectionMode;
import com.devicelens.proto.v1.Observation;
import com.devicelens.proto.v1.ObservationSource;
import com.devicelens.proto.v1.SourceAttribution;
import com.devicelens.proto.v1.SubscriberState;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.MeterRegistry;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.sql.Timestamp;
import java.time.LocalTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * On-demand resolution queue (IDENTITY.md §5 step 4, decision ID2). PENDING home subscribers from
 * {@code dmc.state} are queued once; a worker drains the queue at the configured rate outside quiet
 * hours. An answer is published as a LOOKUP observation, so the binding takes the same path as every
 * other source (detector → dmc.identity → this service) and back-fills events.
 */
@Service
public class LookupService {

    private static final Logger log = LoggerFactory.getLogger(LookupService.class);

    private final JdbcTemplate jdbc;
    private final KafkaTemplate<String, byte[]> kafka;
    private final IdentityProperties.Lookup cfg;
    private final LookupClient client;
    private final String tenant;
    private final MeterRegistry registry;
    private double budget;
    private long budgetAt = System.nanoTime();

    public LookupService(JdbcTemplate jdbc, KafkaTemplate<String, byte[]> kafka, IdentityProperties props, ObjectMapper json,
                         MeterRegistry registry, @Value("${devicelens.tenant:lab}") String tenant) {
        this.jdbc = jdbc;
        this.kafka = kafka;
        this.cfg = props.lookup();
        this.registry = registry;
        this.tenant = tenant;
        this.client = cfg.enabled() && cfg.endpoint() != null && !cfg.endpoint().isBlank() ? new HttpLookupClient(json, cfg) : null;
        registry.gauge("identity_lookup_queue", jdbc, j -> {
            try {
                Long n = j.queryForObject("SELECT count(*) FROM lookup_request WHERE status='QUEUED'", Long.class);
                return n == null ? 0 : n;
            } catch (Exception e) {
                return -1;
            }
        });
    }

    public boolean enabled() {
        return client != null;
    }

    boolean home(String imsi) {
        return cfg.homeImsiPrefixes() == null || cfg.homeImsiPrefixes().isEmpty() || cfg.homeImsiPrefixes().stream().anyMatch(imsi::startsWith);
    }

    @KafkaListener(topics = "${devicelens.topics.state:dmc.state}", groupId = "devicelens-identity-pending", batch = "true",
            autoStartup = "${devicelens.identity.lookup.enabled:false}")
    public void onState(List<ConsumerRecord<String, byte[]>> records) {
        List<Object[]> rows = new java.util.ArrayList<>();
        for (ConsumerRecord<String, byte[]> r : records) {
            if (r.value() == null) {
                continue;
            }
            try {
                SubscriberState s = SubscriberState.parseFrom(r.value());
                if (s.getBindingState() == BindingState.PENDING && s.getMsisdn().isEmpty() && home(s.getImsi()) && !s.getRoaming()) {
                    rows.add(new Object[]{s.getTenant(), s.getImsi()});
                }
            } catch (Exception e) {
                // undecodable state: ignore, the detector re-emits on its heartbeat
            }
        }
        if (!rows.isEmpty()) {
            jdbc.batchUpdate("INSERT INTO lookup_request (tenant, imsi) VALUES (?,?) ON CONFLICT DO NOTHING", rows);
        }
    }

    /** Manual enqueue (Control Center: "Resolve now" on a subscriber page). */
    public void enqueue(String tenant, String imsi, String actor) {
        jdbc.update("INSERT INTO lookup_request (tenant, imsi) VALUES (?,?) ON CONFLICT (tenant, imsi) DO UPDATE SET status='QUEUED', next_at=now()",
                tenant, imsi);
        jdbc.update("INSERT INTO audit (tenant, actor, action, subject) VALUES (?,?,?,?)", tenant, actor, "LOOKUP_ENQUEUE", imsi);
    }

    boolean quiet(LocalTime now) {
        int h = now.getHour();
        int from = cfg.quietFromHour(), to = cfg.quietToHour();
        if (from == to) {
            return false;
        }
        return from < to ? h >= from && h < to : h >= from || h < to;
    }

    @Scheduled(fixedDelay = 1000)
    public void drain() {
        if (client == null || quiet(LocalTime.now())) {
            return;
        }
        long t = System.nanoTime();
        budget = Math.min(cfg.ratePerSecond(), budget + (t - budgetAt) / 1e9 * cfg.ratePerSecond());
        budgetAt = t;
        int n = (int) Math.floor(budget);
        if (n <= 0) {
            return;
        }
        // claim with a 5-minute lease: replicas never query the HLR for the same IMSI twice
        List<String[]> due = jdbc.query("UPDATE lookup_request SET next_at = now() + INTERVAL '5 minutes' WHERE (tenant, imsi) IN ("
                        + "SELECT tenant, imsi FROM lookup_request WHERE status='QUEUED' AND next_at<=now() ORDER BY next_at LIMIT ? FOR UPDATE SKIP LOCKED) "
                        + "RETURNING tenant, imsi",
                (rs, i) -> new String[]{rs.getString(1), rs.getString(2)}, n);
        budget -= due.size();
        for (String[] d : due) {
            resolve(d[0], d[1]);
        }
    }

    void resolve(String tenant, String imsi) {
        try {
            Optional<String> msisdn = client.msisdnFor(imsi);
            registry.counter("identity_lookup_total", "method", client.method(), "result", msisdn.isPresent() ? "msisdn" : "none").increment();
            if (msisdn.isPresent()) {
                publish(tenant, imsi, msisdn.get());
                jdbc.update("UPDATE lookup_request SET status='DONE', msisdn=?, method=?, attempts=attempts+1, done_at=now() WHERE tenant=? AND imsi=?",
                        msisdn.get(), client.method(), tenant, imsi);
            } else {
                jdbc.update("UPDATE lookup_request SET status='NO_ANSWER', method=?, attempts=attempts+1, done_at=now() WHERE tenant=? AND imsi=?",
                        client.method(), tenant, imsi);
            }
            jdbc.update("INSERT INTO audit (tenant, actor, action, subject, detail) VALUES (?,?,?,?,?)", tenant, "system", "LOOKUP", imsi,
                    client.method() + (msisdn.isPresent() ? " ok" : " none"));
        } catch (Exception e) {
            registry.counter("identity_lookup_total", "method", client.method(), "result", "error").increment();
            jdbc.update("UPDATE lookup_request SET attempts=attempts+1, last_error=?, next_at=now() + make_interval(mins => ? * least(attempts+1, 24)), "
                            + "status=CASE WHEN enqueued_at < now() - make_interval(days => ?) THEN 'UNKNOWN' ELSE 'QUEUED' END WHERE tenant=? AND imsi=?",
                    String.valueOf(e.getMessage()), cfg.retryMinutes(), cfg.giveUpDays(), tenant, imsi);
            log.debug("lookup {} failed: {}", imsi, e.getMessage());
        }
    }

    void publish(String tenant, String imsi, String msisdn) {
        long now = System.currentTimeMillis();
        Observation o = Observation.newBuilder().setId(UUID.randomUUID().toString()).setTenant(tenant).setImsi(imsi).setMsisdn(msisdn)
                .setSourceKind(ObservationSource.LOOKUP).setObservedAtMs(now).setReceivedAtMs(now)
                .setAttribution(SourceAttribution.newBuilder().setCollectorId("identity").setAdapter("lookup").setMode(CollectionMode.FEED)
                        .setInterface(client.method()))
                .build();
        try {
            // acknowledged before the request is marked DONE: a lost answer is retried, not forgotten
            kafka.send(new ProducerRecord<>(Topics.OBS_RAW.name(), Keys.subject(tenant, imsi), o.toByteArray())).get(10, java.util.concurrent.TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted publishing lookup result", e);
        } catch (Exception e) {
            throw new IllegalStateException("lookup result not published: " + e.getMessage(), e);
        }
    }

    static Timestamp ts(long ms) {
        return new Timestamp(ms);
    }

    public String tenant() {
        return tenant;
    }
}
