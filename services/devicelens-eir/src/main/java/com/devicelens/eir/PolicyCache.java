package com.devicelens.eir;

import com.devicelens.core.Topics;
import com.devicelens.proto.v1.EirPolicyEntry;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.ByteArrayDeserializer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Properties;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentSkipListMap;

/**
 * The whole EIR policy in memory: IMEI and TAC maps plus a range index. Loaded from the compacted
 * {@code dmc.eir.policy} topic (every partition, from the beginning, no consumer group) and then
 * followed live. Answers never leave the process; until the first full load completes the gateway
 * is not ready and answers fail open.
 */
@Component
public class PolicyCache implements SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(PolicyCache.class);

    public record Entry(EirPolicyEntry.ListType list, String reason, long expiresAtMs, EirPolicyEntry.Origin origin) {
    }

    /** The lists as one immutable-by-convention snapshot: rebuilt on reconnect, then swapped in. */
    static final class Lists {
        final Map<String, Entry> imeis = new ConcurrentHashMap<>();
        final Map<String, Entry> tacs = new ConcurrentHashMap<>();
        /** key "from-to" (14-digit bodies): sorted by start, overlaps allowed. */
        final NavigableMap<String, Entry> ranges = new ConcurrentSkipListMap<>();
        /** Interval index over {@link #ranges}; rebuilt on the first lookup after a change. */
        volatile RangeIndex index = RangeIndex.EMPTY;
        volatile boolean dirty;

        RangeIndex index() {
            if (dirty) {
                synchronized (this) {
                    if (dirty) {
                        dirty = false;
                        index = RangeIndex.build(ranges);
                    }
                }
            }
            return index;
        }
    }

    private volatile Lists live = new Lists();
    private final String bootstrap;
    private final String tenant;
    private volatile boolean loaded;
    private volatile long lastPollMs;
    private volatile boolean running;
    private Thread thread;

    public PolicyCache(@Value("${spring.kafka.bootstrap-servers}") String bootstrap, @Value("${devicelens.tenant:lab}") String tenant) {
        this.bootstrap = bootstrap;
        this.tenant = tenant;
    }

    public boolean loaded() {
        return loaded;
    }

    /** Last time the broker answered (not merely the last poll): silence here means the policy may be stale. */
    public long lastPollMs() {
        return lastPollMs;
    }

    public Map<String, Integer> sizes() {
        Lists l = live;
        return Map.of("imei", l.imeis.size(), "tac", l.tacs.size(), "range", l.ranges.size());
    }

    static int severity(EirPolicyEntry.ListType t) {
        return t == EirPolicyEntry.ListType.BLACK ? 3 : t == EirPolicyEntry.ListType.GREY ? 2 : 1;
    }

    /** Most specific match wins: IMEI, then the most severe covering range, then TAC. Expired entries are ignored. */
    public Entry lookup(String imei14) {
        long now = System.currentTimeMillis();
        Lists l = live;
        Entry e = l.imeis.get(imei14);
        if (live(e, now)) {
            return e;
        }
        Entry best = null;
        if (!l.ranges.isEmpty()) {
            try {
                best = l.index().lookup(Long.parseLong(imei14), now);
            } catch (NumberFormatException ignored) {
                // not numeric: no range can cover it
            }
        }
        if (best != null) {
            return best;
        }
        e = l.tacs.get(imei14.substring(0, 8));
        return live(e, now) ? e : null;
    }

    static boolean live(Entry e, long now) {
        return e != null && (e.expiresAtMs() == 0 || e.expiresAtMs() > now);
    }

    void apply(String key, byte[] value) {
        apply(live, key, value);
    }

    /** Applies one record; key is tenant|kind|value, a null value removes it. */
    void apply(Lists l, String key, byte[] value) {
        String[] k = key.split("\\|", 3);
        if (k.length != 3 || !k[0].equals(tenant)) {
            return;
        }
        String kind = k[1], v = k[2];
        if (value == null) {
            switch (kind) {
                case "IMEI" -> l.imeis.remove(v);
                case "TAC" -> l.tacs.remove(v);
                case "IMEI_RANGE" -> {
                    l.ranges.remove(v);
                    l.dirty = true;
                }
                default -> { }
            }
            return;
        }
        try {
            EirPolicyEntry p = EirPolicyEntry.parseFrom(value);
            Entry e = new Entry(p.getList(), p.getReason(), p.getExpiresAtMs(), p.getOrigin());
            switch (p.getKind()) {
                case IMEI -> l.imeis.put(p.getValue(), e);
                case TAC -> l.tacs.put(p.getValue(), e);
                case IMEI_RANGE -> {
                    l.ranges.put(p.getValue(), e);
                    l.dirty = true;
                }
                default -> { }
            }
        } catch (Exception ex) {
            log.warn("bad policy entry {}", key);
        }
    }

    @Override
    public void start() {
        running = true;
        thread = Thread.ofPlatform().name("eir-policy").daemon().start(this::run);
    }

    void run() {
        Properties p = new Properties();
        p.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrap);
        p.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, false);
        p.put(ConsumerConfig.MAX_POLL_RECORDS_CONFIG, 10_000);
        while (running) {
            try (KafkaConsumer<String, byte[]> c = new KafkaConsumer<>(p, new StringDeserializer(), new ByteArrayDeserializer())) {
                List<TopicPartition> parts = c.partitionsFor(Topics.EIR_POLICY.name(), Duration.ofSeconds(10)).stream()
                        .map(i -> new TopicPartition(i.topic(), i.partition())).toList();
                c.assign(parts);
                c.seekToBeginning(parts);
                Map<TopicPartition, Long> end = c.endOffsets(parts, Duration.ofSeconds(10));
                long t0 = System.currentTimeMillis();
                // (Re)load into fresh lists; the current ones keep answering until the load is complete.
                Lists building = new Lists();
                boolean swapped = false;
                long lastCheck = 0;
                while (running) {
                    for (ConsumerRecord<String, byte[]> r : c.poll(Duration.ofMillis(500))) {
                        apply(swapped ? live : building, r.key(), r.value());
                    }
                    if (swapped) {
                        live.index();   // rebuild the range index here, not on an answering thread
                    }
                    if (!swapped && parts.stream().allMatch(tp -> c.position(tp) >= end.get(tp))) {
                        building.index();
                        live = building;
                        swapped = true;
                        loaded = true;
                        lastPollMs = System.currentTimeMillis();
                        log.info("EIR policy loaded in {} ms: {}", System.currentTimeMillis() - t0, sizes());
                    }
                    if (System.currentTimeMillis() - lastCheck > 10_000) {
                        c.endOffsets(parts, Duration.ofSeconds(3));   // throws when the broker is unreachable
                        lastCheck = System.currentTimeMillis();
                        if (swapped) {
                            lastPollMs = lastCheck;
                        }
                    }
                }
            } catch (Exception e) {
                log.warn("policy consumer error, reconnecting: {}", e.getMessage());
                try {
                    Thread.sleep(2000);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        }
    }

    @Override
    public void stop() {
        running = false;
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    /** Test hook. */
    void markLoaded() {
        loaded = true;
        lastPollMs = System.currentTimeMillis();
    }
}
