package com.devicelens.detector.topology;

import com.devicelens.core.Keys;
import com.devicelens.detector.rules.RuleSet;
import com.devicelens.proto.v1.EventType;
import com.devicelens.proto.v1.ImsiSeen;
import com.devicelens.proto.v1.MsisdnState;
import com.devicelens.proto.v1.PairSighting;
import com.devicelens.proto.v1.ProvisioningChange;
import org.apache.kafka.streams.processor.api.Processor;
import org.apache.kafka.streams.processor.api.ProcessorContext;
import org.apache.kafka.streams.processor.api.Record;
import org.apache.kafka.streams.state.KeyValueStore;

import java.util.ArrayList;
import java.util.List;

/**
 * MSISDN-keyed view: which SIM the number is on (IDENTITY.md, RULES.md SIM_SWAP / NUMBER_RECYCLED).
 *
 * <p>Provisioning changes are authoritative (confidence 1.0). Without them the swap is derived from
 * signalling: the number appears on a new IMSI; if the old IMSI had been silent for at least
 * {@code recycleGapDays} it is a recycled number, otherwise a SIM swap with confidence below 1 and a
 * time window that starts at the old SIM's last sighting. Roamers never trigger a signalling swap.
 */
public class MsisdnProcessor implements Processor<String, PairSighting, String, Object> {

    static final String STORE = "msisdns";

    private ProcessorContext<String, Object> ctx;
    private KeyValueStore<String, MsisdnState> store;
    private Lookups lookups;

    @Override
    public void init(ProcessorContext<String, Object> context) {
        this.ctx = context;
        this.store = context.getStateStore(STORE);
        // kept beyond the recycling gap: a number silent for 400 days is treated as new
        new StateSweeper<>(context, store, st -> st.getLastSeenMs() + SubscriberProcessor.RETENTION_MS);
        this.lookups = new Lookups(context);
    }

    @Override
    public void process(Record<String, PairSighting> rec) {
        PairSighting p = rec.value();
        if (p == null || p.getMsisdn().isEmpty()) {
            return;
        }
        long now = p.getAtMs();
        MsisdnState st = store.get(rec.key());
        if (st == null) {
            store.put(rec.key(), MsisdnState.newBuilder().setTenant(p.getTenant()).setMsisdn(p.getMsisdn())
                    .setImsi(p.getImsi()).setSinceMs(now).setLastSeenMs(now).build());
            return;
        }
        if (st.getImsi().equals(p.getImsi())) {
            MsisdnState.Builder b = st.toBuilder().setLastSeenMs(Math.max(st.getLastSeenMs(), now));
            if (p.getProvisioningChange() == ProvisioningChange.SIM_REPLACED) {
                // Replacement reported for the same IMSI (e.g. same-profile eSIM transfer): authoritative swap.
                emitSwap(p, st, now, 1.0, "provisioning", 0L);
                b.setSinceMs(now);
            }
            store.put(rec.key(), b.build());
            return;
        }
        if (now < st.getSinceMs()) {
            return;   // late sighting of an older binding; history already moved on
        }
        if (p.getKeepalive()) {
            // A keep-alive from a SIM that is not the number's current SIM (e.g. the old SIM still attached
            // after a swap) refreshes history only; it never moves the number back.
            List<ImsiSeen> hist = new ArrayList<>(st.getHistoryList());
            for (int i = 0; i < hist.size(); i++) {
                if (hist.get(i).getImsi().equals(p.getImsi())) {
                    hist.set(i, hist.get(i).toBuilder().setLastSeenMs(Math.max(hist.get(i).getLastSeenMs(), now)).build());
                }
            }
            store.put(rec.key(), st.toBuilder().clearHistory().addAllHistory(hist).build());
            return;
        }

        RuleSet rs = lookups.rules(p.getTenant());
        long recycleGap = rs.rule(EventType.NUMBER_RECYCLED).num("recycleGapDays", 90) * SubscriberProcessor.DAY;
        long gap = now - st.getLastSeenMs();
        ProvisioningChange prov = p.getProvisioningChange();

        if (prov == ProvisioningChange.SIM_REPLACED) {
            emitSwap(p, st, now, 1.0, "provisioning", 0L);
        } else if (prov == ProvisioningChange.NUMBER_ASSIGNED || prov == ProvisioningChange.PORTED_IN) {
            emitRecycled(p, st, now, 1.0, "provisioning", gap);
        } else if (gap >= recycleGap) {
            emitRecycled(p, st, now, 0.7, "signalling", gap);
        } else if (!p.getRoaming()) {
            emitSwap(p, st, now, 0.8, "signalling", st.getLastSeenMs());
        }

        List<ImsiSeen> hist = new ArrayList<>(st.getHistoryList());
        hist.add(0, ImsiSeen.newBuilder().setImsi(st.getImsi()).setFirstSeenMs(st.getSinceMs()).setLastSeenMs(st.getLastSeenMs()).build());
        if (hist.size() > 8) {
            hist = new ArrayList<>(hist.subList(0, 8));
        }
        store.put(rec.key(), st.toBuilder().setImsi(p.getImsi()).setSinceMs(now).setLastSeenMs(now)
                .clearHistory().addAllHistory(hist).build());
    }

    private void emitSwap(PairSighting p, MsisdnState st, long now, double confidence, String basis, long windowStart) {
        RuleSet rs = lookups.rules(p.getTenant());
        RuleSet.Rule r = rs.rule(EventType.SIM_SWAP);
        if (!Events.allowed(r, p.getImsi(), p.getTac(), p.getImei14())) {
            return;
        }
        if ("signalling".equals(basis) && "provisioning".equals(String.valueOf(r.params.get("mode")))) {
            return;   // tenant only trusts provisioning for SIM swap
        }
        var e = Events.base(rs, EventType.SIM_SWAP, p.getMsisdn() + "|" + p.getImsi(), now, now, p.getImsi(), p.getMsisdn(),
                        nz(p.getImei14()), nz(p.getTac()), p.getAttribution(), ids(p))
                .setConfidence(confidence)
                .setPrevious(Events.previous(st.getImsi(), st.getMsisdn(), null, null, st.getSinceMs()))
                .putDetails("basis", basis);
        if (windowStart > 0) {
            e.setTimeWindowStartMs(windowStart);
        }
        ctx.forward(new Record<>(Keys.subject(p.getTenant(), p.getImsi()), e.build(), now), TopologyNames.SINK_EVENTS);
    }

    private void emitRecycled(PairSighting p, MsisdnState st, long now, double confidence, String basis, long gap) {
        RuleSet rs = lookups.rules(p.getTenant());
        RuleSet.Rule r = rs.rule(EventType.NUMBER_RECYCLED);
        if (!Events.allowed(r, p.getImsi(), p.getTac(), p.getImei14())) {
            return;
        }
        ctx.forward(new Record<>(Keys.subject(p.getTenant(), p.getImsi()), Events.base(rs, EventType.NUMBER_RECYCLED,
                        p.getMsisdn() + "|" + p.getImsi(), now, now, p.getImsi(), p.getMsisdn(), nz(p.getImei14()), nz(p.getTac()),
                        p.getAttribution(), ids(p))
                .setConfidence(confidence)
                .setPrevious(Events.previous(st.getImsi(), st.getMsisdn(), null, null, st.getSinceMs()))
                .putDetails("basis", basis).putDetails("silentDays", Long.toString(gap / SubscriberProcessor.DAY))
                .build(), now), TopologyNames.SINK_EVENTS);
    }

    private static List<String> ids(PairSighting p) {
        return p.getObservationId().isEmpty() ? List.of() : List.of(p.getObservationId());
    }

    private static String nz(String v) {
        return v == null || v.isEmpty() ? null : v;
    }
}
