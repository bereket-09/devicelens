package com.devicelens.collector.core;

import com.devicelens.core.Keys;
import com.devicelens.core.Topics;
import com.devicelens.proto.v1.CollectionMode;
import com.devicelens.proto.v1.CollectorStats;
import com.devicelens.proto.v1.Completeness;
import com.devicelens.proto.v1.Observation;
import com.devicelens.proto.v1.ProvisioningChange;
import com.devicelens.proto.v1.SourceAttribution;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;

/**
 * The single exit of every adapter: completes the observation (id, tenant, times, attribution,
 * completeness), drops repeats at the edge (bounded LRU keyed by subscriber, with a per-key heartbeat
 * so last-seen stays correct), publishes to {@code dmc.obs.raw}, and counts per adapter / link / node.
 */
@Component
public class Publisher {

    private final KafkaTemplate<String, byte[]> kafka;
    private final CollectorProperties props;
    private final String tenant;
    private final Cache<String, Known> seen;   // key tenant|imsi -> facts already sent
    private final Map<String, Window> windows = new ConcurrentHashMap<>();
    private final Counter published;
    private final Counter deduped;
    private final Counter dropped;

    /** What this collector last told the core about one subscriber. */
    /**
     * Facts already sent for one IMSI, as 32-bit fingerprints (0 = not known yet): ~40 bytes instead of five
     * strings, so the cache can hold the whole active base of a site. A hash collision can only hide a
     * change until the next heartbeat.
     */
    record Known(int msisdn, int imei, int rat, int area, byte roaming, long lastSentMs) {
    }

    static final class Window {
        final String adapter, link, node;
        final LongAdder received = new LongAdder(), published = new LongAdder(), deduplicated = new LongAdder(),
                errors = new LongAdder(), withImsi = new LongAdder(), withMsisdn = new LongAdder(), withImei = new LongAdder();

        Window(String adapter, String link, String node) {
            this.adapter = adapter;
            this.link = link;
            this.node = node;
        }
    }

    @org.springframework.beans.factory.annotation.Value("${devicelens.country-code:}")
    private String countryCode = "";

    /**
     * International format, digits only, as the identity graph stores numbers: "+999 911…", "00999911…",
     * "0911…" and a national-format "911…" (MAP nature of address national) all become "999911…". Numbers
     * already in international format (another country's roamer) are left as they are.
     */
    public static String normaliseMsisdn(String raw, String cc) {
        String d = raw.replaceAll("[^0-9]", "");
        if (d.startsWith("00")) {
            return d.substring(2);
        }
        if (cc == null || cc.isBlank() || d.startsWith(cc)) {
            return d;
        }
        if (d.startsWith("0")) {
            return cc + d.substring(1);
        }
        return d.length() <= 10 ? cc + d : d;   // national significant number without trunk prefix
    }

    /** Non-zero fingerprint of a non-empty value; 0 means "not in this observation". */
    static int fp(String v) {
        if (v == null || v.isEmpty()) {
            return 0;
        }
        int h = v.hashCode();
        return h == 0 ? 1 : h;
    }

    public Publisher(KafkaTemplate<String, byte[]> kafka, CollectorProperties props, MeterRegistry registry,
                     @Value("${devicelens.tenant:lab}") String tenant) {
        this.kafka = kafka;
        this.props = props;
        this.tenant = tenant;
        this.seen = Caffeine.newBuilder().maximumSize(props.dedup().maxEntries()).build();
        this.published = registry.counter("devicelens_collector_observations_published_total");
        this.deduped = registry.counter("devicelens_collector_observations_deduplicated_total");
        this.dropped = registry.counter("devicelens_collector_observations_without_imsi_total");
        registry.gauge("devicelens_collector_dedup_entries", seen, c -> c.estimatedSize());
    }

    public String tenant() {
        return tenant;
    }

    public SourceAttribution.Builder attribution(String adapter, CollectionMode mode, String link, String peer, String node, String iface) {
        return SourceAttribution.newBuilder().setCollectorId(props.id()).setSite(props.site()).setAdapter(adapter).setMode(mode)
                .setLink(nz(link)).setPeer(nz(peer)).setNode(nz(node)).setInterface(nz(iface));
    }

    /** Publishes unless it repeats what this subscriber last reported inside the heartbeat window. */
    public boolean publish(Observation.Builder o) {
        long now = System.currentTimeMillis();
        SourceAttribution a = o.getAttribution();
        Window w = windows.computeIfAbsent(a.getAdapter() + "|" + a.getLink() + "|" + a.getNode(),
                k -> new Window(a.getAdapter(), a.getLink(), a.getNode()));
        w.received.increment();
        if (o.getImsi().isEmpty()) {
            dropped.increment();
            return false;
        }
        if (o.getTenant().isEmpty()) {
            o.setTenant(tenant);
        }
        if (!o.getMsisdn().isEmpty()) {
            o.setMsisdn(normaliseMsisdn(o.getMsisdn(), countryCode));   // one format for every source
        }
        if (o.getId().isEmpty()) {
            o.setId(UUID.randomUUID().toString());
        }
        if (o.getReceivedAtMs() == 0) {
            o.setReceivedAtMs(now);
        }
        if (o.getObservedAtMs() == 0) {
            o.setObservedAtMs(now);
        }
        o.setCompleteness(Completeness.newBuilder().setHasImsi(true).setHasMsisdn(!o.getMsisdn().isEmpty())
                .setHasImei(!o.getImeiRaw().isEmpty()).setHasImeisv(o.getImeiRaw().length() == 16)
                .setHasLocation(o.hasContext() && o.getContext().hasLocation()));
        if (!o.getMsisdn().isEmpty()) {
            w.withMsisdn.increment();
        }
        if (!o.getImeiRaw().isEmpty()) {
            w.withImei.increment();
        }
        w.withImsi.increment();

        String key = Keys.subject(o.getTenant(), o.getImsi());
        boolean provisioning = o.hasContext() && o.getContext().getProvisioningChange() != ProvisioningChange.PROVISIONING_UNSPECIFIED;
        String imei = o.getImeiRaw().length() >= 14 ? o.getImeiRaw() : "";
        String area = o.hasContext() && o.getContext().hasLocation() ? o.getContext().getLocation().getArea() : "";
        // roaming only when the source actually knows it (tri-state): 0 unknown, 1 home, 2 roaming
        byte roaming = o.hasContext() && o.getContext().hasRoaming() ? (byte) (o.getContext().getRoaming() ? 2 : 1) : 0;
        int fMsisdn = fp(o.getMsisdn()), fImei = fp(imei), fRat = o.getRat().getNumber(), fArea = fp(area);
        Known k = seen.getIfPresent(key);
        long heartbeatMs = props.dedup().heartbeatMinutes() * 60_000L;
        boolean news = k == null || provisioning
                || fMsisdn != 0 && fMsisdn != k.msisdn()
                || fImei != 0 && fImei != k.imei()
                || fRat != 0 && fRat != k.rat()
                || fArea != 0 && fArea != k.area()
                || roaming != 0 && roaming != k.roaming();
        if (!news && now - k.lastSentMs() < heartbeatMs) {
            w.deduplicated.increment();
            deduped.increment();
            return false;
        }
        seen.put(key, new Known(fMsisdn == 0 && k != null ? k.msisdn() : fMsisdn, fImei == 0 && k != null ? k.imei() : fImei,
                fRat == 0 && k != null ? k.rat() : fRat, fArea == 0 && k != null ? k.area() : fArea,
                roaming == 0 && k != null ? k.roaming() : roaming, now));
        kafka.send(new ProducerRecord<>(Topics.OBS_RAW.name(), key, o.build().toByteArray())).whenComplete((r, ex) -> {
            if (ex != null) {
                // not delivered: forget it, so the next sighting is published instead of being de-duplicated away
                seen.invalidate(key);
                w.errors.increment();
            }
        });
        w.published.increment();
        published.increment();
        return true;
    }

    public void error(String adapter, String link) {
        windows.computeIfAbsent(adapter + "|" + link + "|", k -> new Window(adapter, link, "")).errors.increment();
    }

    @Scheduled(fixedRate = 10_000)
    void reportStats() {
        long now = System.currentTimeMillis();
        for (Window w : windows.values()) {
            long rec = w.received.sumThenReset();
            if (rec == 0) {
                continue;
            }
            CollectorStats s = CollectorStats.newBuilder().setCollectorId(props.id()).setSite(props.site()).setAdapter(w.adapter)
                    .setLink(w.link).setNode(w.node).setWindowStartMs(now - 10_000).setWindowMs(10_000).setReceived(rec)
                    .setDecoded(rec).setPublished(w.published.sumThenReset()).setDeduplicated(w.deduplicated.sumThenReset())
                    .setErrors(w.errors.sumThenReset()).setWithImsi(w.withImsi.sumThenReset())
                    .setWithMsisdn(w.withMsisdn.sumThenReset()).setWithImei(w.withImei.sumThenReset()).build();
            kafka.send(new ProducerRecord<>(Topics.COLLECTOR_STATS.name(), props.id() + "|" + w.adapter + "|" + w.link, s.toByteArray()));
        }
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }
}
