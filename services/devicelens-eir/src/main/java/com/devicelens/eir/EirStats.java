package com.devicelens.eir;

import com.devicelens.core.Keys;
import com.devicelens.core.Topics;
import com.devicelens.proto.v1.CollectionMode;
import com.devicelens.proto.v1.CollectorStats;
import com.devicelens.proto.v1.Observation;
import com.devicelens.proto.v1.ObservationContext;
import com.devicelens.proto.v1.ObservationSource;
import com.devicelens.proto.v1.Rat;
import com.devicelens.proto.v1.SourceAttribution;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLongArray;
import java.util.concurrent.atomic.LongAdder;

/**
 * Publishes what the gateway saw (the CheckIMEI / ECR is an observation like any other, mode INLINE)
 * and reports answer counts and p99 latency to {@code dmc.collector.stats} (adapter "eir").
 * Publishing is fire-and-forget and never delays an answer.
 */
@Component
public class EirStats {

    private final KafkaTemplate<String, byte[]> kafka;
    private final EirProperties props;
    private final Decider decider;
    private final String tenant;
    private final Timer timer;
    private final MeterRegistry registry;
    private final LongAdder received = new LongAdder(), white = new LongAdder(), grey = new LongAdder(), black = new LongAdder(),
            errors = new LongAdder(), withImsi = new LongAdder(), withImei = new LongAdder();
    /** Latency buckets in microseconds: <50, <100, <250, <500, <1000, <2500, <5000, >=5000. */
    private final AtomicLongArray buckets = new AtomicLongArray(8);
    private static final int[] EDGES = {50, 100, 250, 500, 1000, 2500, 5000};
    private volatile long windowStart = System.currentTimeMillis();

    public EirStats(KafkaTemplate<String, byte[]> kafka, EirProperties props, Decider decider, MeterRegistry registry,
                    @Value("${devicelens.tenant:lab}") String tenant) {
        this.kafka = kafka;
        this.props = props;
        this.decider = decider;
        this.registry = registry;
        this.tenant = tenant;
        this.timer = Timer.builder("devicelens_eir_answer_seconds").publishPercentiles(0.5, 0.99).register(registry);
    }

    public void answered(Decider.Decision d, long nanos, String iface) {
        received.increment();
        switch (d.status()) {
            case Decider.BLACK -> black.increment();
            case Decider.GREY -> grey.increment();
            default -> white.increment();
        }
        long us = nanos / 1000;
        int i = 0;
        while (i < EDGES.length && us >= EDGES[i]) {
            i++;
        }
        buckets.incrementAndGet(i);
        timer.record(nanos, TimeUnit.NANOSECONDS);
        registry.counter("devicelens_eir_answers_total", "interface", iface, "status", String.valueOf(d.status()), "listed", d.listed(),
                "fail_open", String.valueOf(d.failOpen())).increment();
    }

    public void error() {
        errors.increment();
    }

    /** Publishes the check as an observation. Never throws: the answer path must not depend on Kafka. */
    public void observe(ObservationSource src, String imsi, String imeiRaw, boolean checkDigit, String peer, String node, Rat rat, String link) {
        try {
            publishObservation(src, imsi, imeiRaw, checkDigit, peer, node, rat, link);
        } catch (RuntimeException e) {
            registry.counter("devicelens_eir_publish_failures_total").increment();
        }
    }

    void publishObservation(ObservationSource src, String imsi, String imeiRaw, boolean checkDigit, String peer, String node, Rat rat, String link) {
        if (imsi == null || imsi.isEmpty()) {
            return;
        }
        withImsi.increment();
        if (imeiRaw != null && !imeiRaw.isEmpty()) {
            withImei.increment();
        }
        long now = System.currentTimeMillis();
        Observation o = Observation.newBuilder().setId(UUID.randomUUID().toString()).setTenant(tenant).setImsi(imsi)
                .setImeiRaw(imeiRaw == null ? "" : imeiRaw).setCheckDigitPresent(checkDigit).setSourceKind(src).setRat(rat)
                .setObservedAtMs(now).setReceivedAtMs(now).setContext(ObservationContext.newBuilder())
                .setAttribution(SourceAttribution.newBuilder().setCollectorId(props.id()).setSite(props.site()).setAdapter("eir")
                        .setMode(CollectionMode.INLINE).setLink(link == null ? "" : link).setPeer(peer == null ? "" : peer)
                        .setNode(node == null ? "" : node).setInterface(src.name()))
                .build();
        kafka.send(new ProducerRecord<>(Topics.OBS_RAW.name(), Keys.subject(tenant, imsi), o.toByteArray()));
    }

    long p99Micros() {
        long total = 0;
        for (int i = 0; i < 8; i++) {
            total += buckets.get(i);
        }
        if (total == 0) {
            return 0;
        }
        long target = (long) Math.ceil(total * 0.99), seen = 0;
        for (int i = 0; i < 8; i++) {
            seen += buckets.get(i);
            if (seen >= target) {
                return i < EDGES.length ? EDGES[i] : 10_000;
            }
        }
        return 10_000;
    }

    @Scheduled(fixedRate = 10_000)
    public void flush() {
        long now = System.currentTimeMillis();
        String mode = props.role().name() + (decider.failOpen() ? " fail-open" : "");
        CollectorStats s = CollectorStats.newBuilder().setCollectorId(props.id()).setSite(props.site()).setAdapter("eir").setLink(mode)
                .setWindowStartMs(windowStart).setWindowMs((int) (now - windowStart))
                .setReceived(received.sumThenReset()).setDecoded(0).setPublished(withImsi.sum()).setErrors(errors.sumThenReset())
                .setWithImsi(withImsi.sumThenReset()).setWithImei(withImei.sumThenReset())
                .setEirWhite(white.sumThenReset()).setEirGrey(grey.sumThenReset()).setEirBlack(black.sumThenReset())
                .setP99AnswerMs(p99Micros() / 1000.0).build();
        for (int i = 0; i < 8; i++) {
            buckets.set(i, 0);
        }
        windowStart = now;
        try {
            kafka.send(new ProducerRecord<>(Topics.COLLECTOR_STATS.name(), props.id(), s.toByteArray()));
        } catch (RuntimeException e) {
            registry.counter("devicelens_eir_publish_failures_total").increment();
        }
    }
}
