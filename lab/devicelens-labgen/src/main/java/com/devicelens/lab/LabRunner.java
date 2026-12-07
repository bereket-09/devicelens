package com.devicelens.lab;

import com.devicelens.core.Keys;
import com.devicelens.core.Topics;
import com.devicelens.lab.Emitters.Emitter;
import com.devicelens.proto.v1.Observation;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;

import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.LongAdder;

/**
 * Runs the lab: builds a population, seeds identity (provisioning export), then generates traffic at a
 * target rate over one or more feeds for a duration. One generator thread per feed; the target rate is
 * split evenly across feeds.
 */
@Component
public class LabRunner {

    private static final Logger log = LoggerFactory.getLogger(LabRunner.class);

    public record RunRequest(Integer population, Long seed, List<String> feeds, Integer ratePerSec, Integer durationSec, Boolean seedIdentity,
                             Scenario.Mix mix) {
    }

    private final KafkaTemplate<String, byte[]> kafka;
    private final MeterRegistry registry;
    private final String tenant, collectorUrl, collectorHost, eirHost, ingestKey, catalog;
    private final int diameterPort, m3uaPort, eirPort;
    private final AtomicBoolean running = new AtomicBoolean();
    private final Map<String, LongAdder> sent = new ConcurrentHashMap<>();
    private final Map<String, String> errors = new ConcurrentHashMap<>();
    private volatile Population population;
    private volatile RunRequest current;
    private volatile Instant startedAt, endedAt;
    private volatile Emitters.EirEmitter eir;
    private final List<Thread> threads = new ArrayList<>();

    public LabRunner(KafkaTemplate<String, byte[]> kafka, MeterRegistry registry, @Value("${devicelens.tenant:lab}") String tenant,
                     @Value("${lab.collector.url:http://localhost:8420}") String collectorUrl, @Value("${lab.collector.host:localhost}") String collectorHost,
                     @Value("${lab.collector.diameter-port:3868}") int diameterPort, @Value("${lab.collector.m3ua-port:2905}") int m3uaPort,
                     @Value("${lab.eir.host:localhost}") String eirHost, @Value("${lab.eir.s13-port:3869}") int eirPort,
                     @Value("${lab.collector.ingest-key:lab-ingest-key}") String ingestKey, @Value("${lab.catalog:}") String catalog) {
        this.kafka = kafka;
        this.registry = registry;
        this.tenant = tenant;
        this.collectorUrl = collectorUrl;
        this.collectorHost = collectorHost;
        this.diameterPort = diameterPort;
        this.m3uaPort = m3uaPort;
        this.eirHost = eirHost;
        this.eirPort = eirPort;
        this.ingestKey = ingestKey;
        this.catalog = catalog;
    }

    public Population population() {
        return population;
    }

    public synchronized Map<String, Object> start(RunRequest r) throws Exception {
        if (running.get()) {
            throw new IllegalStateException("a run is in progress; stop it first");
        }
        int size = r.population() == null ? 50_000 : r.population();
        long seed = r.seed() == null ? 42 : r.seed();
        if (population == null || population.size != size) {
            long t0 = System.currentTimeMillis();
            population = new Population(size, seed, catalog == null || catalog.isBlank() ? null : Path.of(catalog));
            log.info("population {} built in {} ms ({} handset TACs, {} 5G)", size, System.currentTimeMillis() - t0, population.handsets.size(),
                    population.fiveG.size());
        }
        if (!Boolean.FALSE.equals(r.seedIdentity())) {
            seedIdentity();
        }
        current = r;
        sent.clear();
        errors.clear();
        running.set(true);
        startedAt = Instant.now();
        endedAt = null;
        List<String> feeds = r.feeds() == null || r.feeds().isEmpty() ? List.of("kafka") : r.feeds();
        int rate = r.ratePerSec() == null ? 2000 : r.ratePerSec();
        int perFeed = Math.max(1, rate / feeds.size());
        long until = System.currentTimeMillis() + (r.durationSec() == null ? 300 : r.durationSec()) * 1000L;
        Scenario.Mix mix = r.mix() == null ? Scenario.Mix.defaults() : r.mix();
        threads.clear();
        int n = 0;
        for (String feed : feeds) {
            long fseed = seed + 1000L * (++n);
            threads.add(Thread.ofPlatform().name("labgen-" + feed).start(() -> generate(feed, perFeed, until, new Scenario(population, mix, fseed))));
        }
        Thread.ofVirtual().start(() -> {
            threads.forEach(t -> {
                try {
                    t.join();
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
            });
            running.set(false);
            endedAt = Instant.now();
            log.info("run finished: {}", counts());
        });
        return status();
    }

    /** Full provisioning export: every subscriber's IMSI–MSISDN–ICCID binding (identity minimum ID1). */
    void seedIdentity() {
        long t0 = System.currentTimeMillis();
        Population p = population;
        for (int i = 0; i < p.size; i++) {
            Scenario.Op op = new Scenario.Op(Scenario.Kind.PROVISIONING, p.imsi[i], p.msisdn[i], null, null, 0, p.area[i], false, null, p.iccid[i], "seed");
            Observation o = Emitters.observation(op, tenant, "labgen-provisioning");
            kafka.send(new ProducerRecord<>(Topics.OBS_RAW.name(), Keys.subject(tenant, op.imsi()), o.toByteArray()));
        }
        kafka.flush();
        log.info("seeded {} provisioning rows in {} ms", p.size, System.currentTimeMillis() - t0);
    }

    void generate(String feed, int rate, long until, Scenario sc) {
        Counter c = registry.counter("devicelens_labgen_operations_total", "feed", feed);
        LongAdder count = sent.computeIfAbsent(feed, k -> new LongAdder());
        try (Emitter e = emitter(feed)) {
            long slice = 20;   // ms
            double perSlice = rate * slice / 1000.0, carry = 0;
            long next = System.currentTimeMillis();
            while (running.get() && System.currentTimeMillis() < until) {
                carry += perSlice;
                int k = (int) carry;
                carry -= k;
                for (int i = 0; i < k; i++) {
                    Scenario.Op op = sc.next();
                    if (op.kind() == Scenario.Kind.PROVISIONING && !feed.equals("kafka") && !feed.equals("http")) {
                        // binary feeds cannot carry provisioning: send it as the operator's provisioning feed would
                        kafka.send(new ProducerRecord<>(Topics.OBS_RAW.name(), Keys.subject(tenant, op.imsi()), Emitters.observation(op, tenant, "labgen-provisioning").toByteArray()));
                        continue;
                    }
                    e.emit(op);
                    count.increment();
                    c.increment();
                }
                e.flush();
                next += slice;
                long sleep = next - System.currentTimeMillis();
                if (sleep > 0) {
                    Thread.sleep(sleep);
                } else if (sleep < -2000) {
                    next = System.currentTimeMillis();   // fell behind: report achieved rate rather than burst
                }
            }
        } catch (Exception ex) {
            errors.put(feed, String.valueOf(ex.getMessage()));
            log.warn("feed {} stopped: {}", feed, ex.toString());
        }
    }

    Emitter emitter(String feed) throws Exception {
        return switch (feed) {
            case "kafka" -> new Emitters.KafkaEmitter(kafka, tenant);
            case "http" -> new Emitters.HttpEmitter(collectorUrl, ingestKey);
            case "diameter" -> new Emitters.DiameterEmitter(collectorHost, diameterPort);
            case "m3ua" -> new Emitters.M3uaEmitter(collectorHost, m3uaPort);
            case "eir" -> eir = new Emitters.EirEmitter(eirHost, eirPort);
            default -> throw new IllegalArgumentException("unknown feed " + feed + " (kafka, http, diameter, m3ua, eir)");
        };
    }

    public void stop() {
        running.set(false);
    }

    Map<String, Long> counts() {
        Map<String, Long> m = new LinkedHashMap<>();
        sent.forEach((k, v) -> m.put(k, v.sum()));
        return m;
    }

    public Map<String, Object> status() {
        Map<String, Object> s = new LinkedHashMap<>();
        s.put("running", running.get());
        s.put("request", current);
        s.put("population", population == null ? 0 : population.size);
        s.put("startedAt", startedAt);
        s.put("endedAt", endedAt);
        Map<String, Long> counts = counts();
        s.put("sent", counts);
        long secs = startedAt == null ? 0 : Math.max(1, ((endedAt == null ? Instant.now() : endedAt).toEpochMilli() - startedAt.toEpochMilli()) / 1000);
        s.put("achievedPerSec", secs == 0 ? 0 : counts.values().stream().mapToLong(Long::longValue).sum() / secs);
        s.put("errors", errors);
        if (eir != null) {
            long a = Math.max(1, eir.answers.sum());
            s.put("eir", Map.of("answers", eir.answers.sum(), "white", eir.white.sum(), "grey", eir.grey.sum(), "black", eir.black.sum(),
                    "avgMicros", eir.latencyMicros.sum() / a));
        }
        if (population != null) {
            Population p = population;
            s.put("planted", Map.of("hopperSims", p.hoppers.length, "simBoxSims", p.simBoxSims.length, "simBoxImei", p.simBoxImei,
                    "stolenIotSims", p.stolenIot.length, "clonedImeis", p.clonedImeis.length));
        }
        return s;
    }
}
