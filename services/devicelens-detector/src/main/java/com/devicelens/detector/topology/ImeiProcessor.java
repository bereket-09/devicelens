package com.devicelens.detector.topology;

import com.devicelens.core.Keys;
import com.devicelens.detector.rules.RuleSet;
import com.devicelens.proto.v1.EventType;
import com.devicelens.proto.v1.ImeiState;
import com.devicelens.proto.v1.ImsiSeen;
import com.devicelens.proto.v1.PairSighting;
import org.apache.kafka.streams.processor.api.Processor;
import org.apache.kafka.streams.processor.api.ProcessorContext;
import org.apache.kafka.streams.processor.api.Record;
import org.apache.kafka.streams.state.KeyValueStore;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * IMEI-keyed view: which SIMs used this device and when. Receives only new SIM-device pairs and daily
 * keep-alives. Detects NEW_SIM_IN_DEVICE, IMEI_SHARED (cloned IMEI or SIM swapping between devices) and
 * SIM_BOX_SUSPECT. The list of SIMs is bounded so a test or cloned IMEI cannot grow state without limit.
 */
public class ImeiProcessor implements Processor<String, PairSighting, String, Object> {

    static final String STORE = "imeis";
    static final int MAX_SIMS = 64;

    private ProcessorContext<String, Object> ctx;
    private KeyValueStore<String, ImeiState> store;
    private Lookups lookups;

    @Override
    public void init(ProcessorContext<String, Object> context) {
        this.ctx = context;
        this.store = context.getStateStore(STORE);
        // a device unseen for 90 days has no active SIM left in any window
        new StateSweeper<>(context, store, st -> st.getImsisList().stream().mapToLong(x -> x.getLastSeenMs()).max().orElse(0) + 90 * SubscriberProcessor.DAY);
        this.lookups = new Lookups(context);
    }

    @Override
    public void process(Record<String, PairSighting> rec) {
        PairSighting p = rec.value();
        if (p == null || p.getImei14().isEmpty()) {
            return;
        }
        RuleSet rs = lookups.rules(p.getTenant());
        RuleSet.Rule shared = rs.rule(EventType.IMEI_SHARED);
        RuleSet.Rule box = rs.rule(EventType.SIM_BOX_SUSPECT);
        RuleSet.Rule newSim = rs.rule(EventType.NEW_SIM_IN_DEVICE);
        long sharedWin = shared.num("windowHours", 24) * 3_600_000L;
        long boxWin = box.num("windowHours", 24) * 3_600_000L;
        long keepFor = Math.max(Math.max(sharedWin, boxWin), 30L * SubscriberProcessor.DAY);
        long now = p.getAtMs();

        ImeiState st = store.get(rec.key());
        ImeiState.Builder s = st == null
                ? ImeiState.newBuilder().setTenant(p.getTenant()).setImei14(p.getImei14())
                : st.toBuilder();
        List<ImsiSeen> sims = new ArrayList<>(s.getImsisList());
        sims.removeIf(x -> now - x.getLastSeenMs() > keepFor);

        int idx = -1;
        for (int i = 0; i < sims.size(); i++) {
            if (sims.get(i).getImsi().equals(p.getImsi())) {
                idx = i;
                break;
            }
        }
        String key = Keys.subject(p.getTenant(), p.getImsi());
        if (idx >= 0) {
            ImsiSeen x = sims.get(idx);
            sims.set(idx, x.toBuilder().setLastSeenMs(Math.max(x.getLastSeenMs(), now)).build());
        } else {
            if (!sims.isEmpty() && !p.getKeepalive() && Events.allowed(newSim, p.getImsi(), p.getTac(), p.getImei14())) {
                ImsiSeen last = sims.stream().max(Comparator.comparingLong(ImsiSeen::getLastSeenMs)).orElseThrow();
                ctx.forward(new Record<>(key, Events.base(rs, EventType.NEW_SIM_IN_DEVICE, p.getImei14() + "|" + p.getImsi(), now, now,
                                p.getImsi(), p.getMsisdn(), p.getImei14(), p.getTac(), p.getAttribution(), ids(p))
                        .setPrevious(Events.previous(last.getImsi(), null, p.getImei14(), p.getTac(), last.getFirstSeenMs()))
                        .build(), now), TopologyNames.SINK_EVENTS);
            }
            sims.add(ImsiSeen.newBuilder().setImsi(p.getImsi()).setFirstSeenMs(now).setLastSeenMs(now).build());
        }
        sims.sort(Comparator.comparingLong(ImsiSeen::getLastSeenMs).reversed());
        if (sims.size() > MAX_SIMS) {
            sims = new ArrayList<>(sims.subList(0, MAX_SIMS));
        }

        long activeShared = sims.stream().filter(x -> now - x.getLastSeenMs() <= sharedWin).count();
        long activeBox = sims.stream().filter(x -> now - x.getLastSeenMs() <= boxWin).count();
        if (activeBox >= box.num("distinctImsis", 5) && now - s.getSimboxAlertMs() > boxWin
                && Events.allowed(box, p.getImsi(), p.getTac(), p.getImei14())) {
            ctx.forward(new Record<>(key, Events.base(rs, EventType.SIM_BOX_SUSPECT, p.getImei14(), now, Events.windowBucket(now, boxWin),
                            p.getImsi(), p.getMsisdn(), p.getImei14(), p.getTac(), p.getAttribution(), ids(p))
                    .putDetails("distinctImsis", Long.toString(activeBox))
                    .putDetails("imsis", String.join(",", sims.stream().limit(10).map(ImsiSeen::getImsi).toList()))
                    .build(), now), TopologyNames.SINK_EVENTS);
            s.setSimboxAlertMs(now);
        } else if (activeShared >= shared.num("distinctImsis", 2) && now - s.getSharedAlertMs() > sharedWin
                && Events.allowed(shared, p.getImsi(), p.getTac(), p.getImei14())) {
            ctx.forward(new Record<>(key, Events.base(rs, EventType.IMEI_SHARED, p.getImei14(), now, Events.windowBucket(now, sharedWin),
                            p.getImsi(), p.getMsisdn(), p.getImei14(), p.getTac(), p.getAttribution(), ids(p))
                    .putDetails("distinctImsis", Long.toString(activeShared)).build(), now), TopologyNames.SINK_EVENTS);
            s.setSharedAlertMs(now);
        }
        store.put(rec.key(), s.clearImsis().addAllImsis(sims).build());
    }

    private static List<String> ids(PairSighting p) {
        return p.getObservationId().isEmpty() ? List.of() : List.of(p.getObservationId());
    }
}
