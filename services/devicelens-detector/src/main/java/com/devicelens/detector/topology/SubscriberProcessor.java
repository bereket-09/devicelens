package com.devicelens.detector.topology;

import com.devicelens.core.Imei;
import com.devicelens.core.Keys;
import com.devicelens.detector.catalog.CatalogEntry;
import com.devicelens.detector.rules.RuleSet;
import com.devicelens.proto.v1.BaselineDevice;
import com.devicelens.proto.v1.Binding;
import com.devicelens.proto.v1.BindingSource;
import com.devicelens.proto.v1.BindingState;
import com.devicelens.proto.v1.DeviceEvent;
import com.devicelens.proto.v1.EirPolicyEntry;
import com.devicelens.proto.v1.EventType;
import com.devicelens.proto.v1.Observation;
import com.devicelens.proto.v1.ObservationSource;
import com.devicelens.proto.v1.PairSighting;
import com.devicelens.proto.v1.ProvisioningChange;
import com.devicelens.proto.v1.Rat;
import com.devicelens.proto.v1.SubscriberState;
import com.devicelens.proto.v1.TripletChange;
import org.apache.kafka.streams.processor.api.Processor;
import org.apache.kafka.streams.processor.api.ProcessorContext;
import org.apache.kafka.streams.processor.api.Record;
import org.apache.kafka.streams.state.KeyValueStore;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

/**
 * IMSI-keyed stage: merges each observation into the subscriber's state and applies the rules that
 * only need one subscriber's history (SPEC §4). Forwards new SIM-device and SIM-number pairs to the
 * IMEI and MSISDN views, and writes state on change (plus a heartbeat).
 */
public class SubscriberProcessor implements Processor<String, Observation, String, Object> {

    static final String STORE = "subscribers";
    static final long DAY = 86_400_000L;
    static final long KEEPALIVE_MS = DAY / 3;
    /** Minimum time between emits caused only by an area move. */
    static final long LOCATION_EMIT_MS = 15 * 60_000L;
    static final long RETENTION_MS = 400 * DAY;
    static final long ROAMER_RETENTION_MS = 30 * DAY;
    /**
     * An observation older than the state by more than this (clock skew between sources) still counts as
     * activity but never rewrites the triplet: newer facts win, so out-of-order input cannot move a
     * subscriber back to an old device or number.
     */
    static final long LATE_TOLERANCE_MS = 30_000L;
    /** Observation times further in the future than this are clamped: one bad clock must not blind a subscriber. */
    static final long FUTURE_SKEW_MS = 300_000L;
    /** Window and cap for the rolling device-change count (deviceChanges12m). */
    static final long CHANGE_WINDOW_MS = 365 * DAY;
    static final int CHANGE_HISTORY_MAX = 32;

    private ProcessorContext<String, Object> ctx;
    private KeyValueStore<String, SubscriberState> store;
    private Lookups lookups;

    @Override
    public void init(ProcessorContext<String, Object> context) {
        this.ctx = context;
        this.store = context.getStateStore(STORE);
        this.lookups = new Lookups(context);
        // home subscribers are kept 400 days (number-recycling and device history); roamers 30 days
        new StateSweeper<>(context, store, st -> st.getLastSeenMs() + (st.getRoaming() ? ROAMER_RETENTION_MS : RETENTION_MS));
    }

    @Override
    public void process(Record<String, Observation> rec) {
        Observation o = rec.value();
        if (o == null || o.getImsi().isEmpty()) {
            return;
        }
        String tenant = o.getTenant().isEmpty() ? "default" : o.getTenant();
        String imsi = o.getImsi();
        String key = Keys.subject(tenant, imsi);
        // clamp against this process's clock: the record timestamp may carry the same bad source time
        long limit = System.currentTimeMillis() + FUTURE_SKEW_MS;
        long now = Math.min(o.getObservedAtMs() > 0 ? o.getObservedAtMs() : rec.timestamp(), limit);
        RuleSet rs = lookups.rules(tenant);
        List<String> obsIds = o.getId().isEmpty() ? List.of() : List.of(o.getId());

        SubscriberState prev = store.get(key);
        boolean isNew = prev == null;
        SubscriberState.Builder s = isNew
                ? SubscriberState.newBuilder().setTenant(tenant).setImsi(imsi).setFirstSeenMs(now)
                    .setBindingState(BindingState.PENDING).setIot(rs.isIot(imsi))
                : prev.toBuilder();
        boolean late = !isNew && now + LATE_TOLERANCE_MS < s.getLastSeenMs();
        boolean changed = isNew || !late && pruneChanges(s, now);
        // area moves alone are rate-limited: a commuting subscriber must not emit a state per cell area
        boolean moved = false;
        TripletChange locationChange = null;
        List<DeviceEvent> events = new ArrayList<>();
        List<TripletChange> changes = new ArrayList<>();

        if (isNew && o.getSourceKind() != ObservationSource.HEARTBEAT) {
            RuleSet.Rule r = rs.rule(EventType.NEW_SUBSCRIBER);
            if (Events.allowed(r, imsi, null, null)) {
                events.add(Events.base(rs, EventType.NEW_SUBSCRIBER, imsi, now, now, imsi, o.getMsisdn(), null, null,
                        o.getAttribution(), obsIds).build());
            }
        }

        // --- context: roaming, RAT, location --------------------------------------------------------
        if (!late) {
            // roaming changes only on a source that knows it; unknown keeps the last known value
            if (o.hasContext() && o.getContext().hasRoaming()) {
                boolean roaming = o.getContext().getRoaming();
                if (!isNew && roaming != s.getRoaming()) {
                    changes.add(change(tenant, imsi, now, TripletChange.Field.ROAMING, Boolean.toString(s.getRoaming()), Boolean.toString(roaming), o));
                    changed = true;
                }
                s.setRoaming(roaming);
            }
            if (o.getRat() != Rat.RAT_UNSPECIFIED) {
                int bit = 1 << o.getRat().getNumber();
                if ((s.getRatMask() & bit) == 0) {
                    s.setRatMask(s.getRatMask() | bit);
                    changed = true;
                }
                long day = Math.floorDiv(now, 86_400_000L);
                if (s.getRatDay() != day) {
                    s.setRatDay(day).setRatMaskDay(0);
                }
                if ((s.getRatMaskDay() & bit) == 0) {
                    s.setRatMaskDay(s.getRatMaskDay() | bit);   // first use of this radio today: the daily row must know
                    changed = true;
                }
                if (s.getLastRat() != o.getRat()) {
                    if (!isNew) {
                        changes.add(change(tenant, imsi, now, TripletChange.Field.RAT, s.getLastRat().name(), o.getRat().name(), o));
                    }
                    s.setLastRat(o.getRat());
                    changed = true;
                }
            }
            if (o.hasContext() && o.getContext().hasLocation()) {
                var loc = o.getContext().getLocation();
                if (!loc.getArea().isEmpty() && !loc.getArea().equals(s.getLastLocation().getArea())) {
                    if (!isNew) {
                        locationChange = change(tenant, imsi, now, TripletChange.Field.LOCATION, s.getLastLocation().getArea(), loc.getArea(), o);
                    }
                    moved = true;
                }
                s.setLastLocation(loc);
            }
        }

        // --- number binding -------------------------------------------------------------------------
        String msisdn = o.getMsisdn();
        ProvisioningChange prov = o.hasContext() ? o.getContext().getProvisioningChange() : ProvisioningChange.PROVISIONING_UNSPECIFIED;
        boolean forwardMsisdn = false;
        if (!msisdn.isEmpty() && !late) {
            if (s.getMsisdn().isEmpty()) {
                s.setMsisdn(msisdn).setMsisdnSinceMs(now).setBindingState(BindingState.CONFIRMED_BINDING).setBindingConfirmedMs(now);
                ctx.forward(new Record<>(key, binding(tenant, imsi, msisdn, now, o), now), TopologyNames.SINK_IDENTITY);
                forwardMsisdn = true;
                changed = true;
            } else if (!s.getMsisdn().equals(msisdn)) {
                RuleSet.Rule r = rs.rule(EventType.MSISDN_CHANGE);
                if (Events.allowed(r, imsi, s.getTac(), s.getImei14())) {
                    events.add(Events.base(rs, EventType.MSISDN_CHANGE, imsi + "|" + msisdn, now, now, imsi, msisdn,
                                    nz(s.getImei14()), nz(s.getTac()), o.getAttribution(), obsIds)
                            .setPrevious(Events.previous(imsi, s.getMsisdn(), nz(s.getImei14()), nz(s.getTac()), s.getMsisdnSinceMs()))
                            .build());
                }
                changes.add(change(tenant, imsi, now, TripletChange.Field.MSISDN, s.getMsisdn(), msisdn, o));
                s.setMsisdn(msisdn).setMsisdnSinceMs(now).setBindingState(BindingState.CONFIRMED_BINDING).setBindingConfirmedMs(now);
                ctx.forward(new Record<>(key, binding(tenant, imsi, msisdn, now, o), now), TopologyNames.SINK_IDENTITY);
                forwardMsisdn = true;
                changed = true;
            } else {
                if (s.getBindingState() != BindingState.CONFIRMED_BINDING) {
                    s.setBindingState(BindingState.CONFIRMED_BINDING);
                    changed = true;
                }
                // Same number re-confirmed: refresh the binding's last-confirmed once a day so the
                // Identity Service can tell CONFIRMED from STALE (IDENTITY.md §4).
                if (now - s.getBindingConfirmedMs() >= DAY) {
                    Binding.Builder b = binding(tenant, imsi, msisdn, s.getMsisdnSinceMs(), o).toBuilder().setLastConfirmedMs(now);
                    ctx.forward(new Record<>(key, b.build(), now), TopologyNames.SINK_IDENTITY);
                    s.setBindingConfirmedMs(now);
                }
            }
        }
        if (prov != ProvisioningChange.PROVISIONING_UNSPECIFIED) {
            forwardMsisdn = true;
        }
        // Provisioning says this subscription has no number (data-only / IoT SIM): a valid state, not a
        // pending one (IDENTITY.md ID4). Recorded once so lookups are never queued for it.
        if (msisdn.isEmpty() && s.getMsisdn().isEmpty() && o.getSourceKind() == com.devicelens.proto.v1.ObservationSource.PROVISIONING
                && s.getBindingState() != BindingState.NO_MSISDN) {
            s.setBindingState(BindingState.NO_MSISDN);
            ctx.forward(new Record<>(key, binding(tenant, imsi, "", now, o).toBuilder().setState(BindingState.NO_MSISDN).build(), now),
                    TopologyNames.SINK_IDENTITY);
            changed = true;
        }

        // --- device -----------------------------------------------------------------------------------
        boolean forwardImei = false;
        String imeiRaw = o.getImeiRaw();
        if (!imeiRaw.isEmpty()) {
            Imei.Parsed p = Imei.parse(imeiRaw, o.getCheckDigitPresent());
            if (!p.valid()) {
                RuleSet.Rule r = rs.rule(EventType.INVALID_IMEI);
                if (Events.allowed(r, imsi, p.tac(), p.body())) {
                    events.add(Events.base(rs, EventType.INVALID_IMEI, imsi + "|" + p.body(), now, Events.dayBucket(now), imsi,
                                    s.getMsisdn(), p.body(), p.tac(), o.getAttribution(), obsIds)
                            .putDetails("reason", p.invalidReason()).putDetails("raw", imeiRaw).build());
                }
            } else if (!late) {
                String imei = p.body();
                String tac = p.tac();
                CatalogEntry cat = lookups.catalog(tac);

                EirPolicyEntry pol = lookups.policy(tenant, imei, tac);
                if (pol != null && (pol.getList() == EirPolicyEntry.ListType.BLACK || pol.getList() == EirPolicyEntry.ListType.GREY)) {
                    RuleSet.Rule r = rs.rule(EventType.BLOCKED_DEVICE);
                    if (Events.allowed(r, imsi, tac, imei)) {
                        events.add(Events.base(rs, EventType.BLOCKED_DEVICE, imsi + "|" + imei, now, Events.dayBucket(now), imsi,
                                        s.getMsisdn(), imei, tac, o.getAttribution(), obsIds)
                                .putDetails("list", pol.getList().name()).putDetails("origin", pol.getOrigin().name())
                                .putDetails("reason", pol.getReason()).build());
                    }
                }

                int idx = baselineIndex(s, imei);
                if (imei.equals(s.getImei14())) {
                    touch(s, idx, now);
                    String sv = p.sv().orElse("");
                    if (!sv.isEmpty() && !s.getImeisvSv().isEmpty() && !sv.equals(s.getImeisvSv())) {
                        RuleSet.Rule r = rs.rule(EventType.SOFTWARE_UPDATE);
                        if (Events.allowed(r, imsi, tac, imei)) {
                            events.add(Events.base(rs, EventType.SOFTWARE_UPDATE, imsi + "|" + imei + "|" + sv, now, now, imsi,
                                            s.getMsisdn(), imei, tac, o.getAttribution(), obsIds)
                                    .putDetails("from", s.getImeisvSv()).putDetails("to", sv).build());
                        }
                        changes.add(change(tenant, imsi, now, TripletChange.Field.IMEISV, s.getImeisvSv(), sv, o));
                        changed = true;
                    }
                    if (!sv.isEmpty()) {
                        s.setImeisvSv(sv);
                    }
                } else {
                    long baselineMs = rs.rule(EventType.DEVICE_CHANGE).num("baselineDays", 30) * DAY;
                    boolean knownRecent = idx >= 0 && now - s.getBaseline(idx).getLastSeenMs() <= baselineMs;
                    String oldImei = nz(s.getImei14());
                    String oldTac = nz(s.getTac());
                    RuleSet.Rule dc = rs.rule(EventType.DEVICE_CHANGE);
                    // A dual-SIM phone has one IMEI per slot: the SIM moving slots looks like a new IMEI with the
                    // same TAC and a neighbouring serial. Not a device change; it only joins the baseline.
                    boolean slotSwap = !knownRecent && oldImei != null && slotSwap(oldImei, imei, (int) dc.num("dualSimSerialGap", 2));
                    if (!knownRecent && oldImei != null && !slotSwap) {
                        RuleSet.Rule r = dc;
                        if (Events.allowed(r, imsi, tac, imei)) {
                            CatalogEntry oldCat = lookups.catalog(oldTac);
                            events.add(Events.base(rs, EventType.DEVICE_CHANGE, imsi + "|" + imei, now, now, imsi,
                                            s.getMsisdn(), imei, tac, o.getAttribution(), obsIds)
                                    .setSubkind(classify(oldCat, cat))
                                    .setPrevious(Events.previous(imsi, s.getMsisdn(), oldImei, oldTac, s.getDeviceSinceMs()))
                                    .putDetails("model", cat == null ? "unknown" : nz2(cat.name()))
                                    .putDetails("previousModel", oldCat == null ? "unknown" : nz2(oldCat.name()))
                                    .build());
                        }
                        recordDeviceChange(s, now);
                    }
                    if (cat == null && !knownRecent) {
                        RuleSet.Rule r = rs.rule(EventType.UNKNOWN_TAC);
                        if (Events.allowed(r, imsi, tac, imei)) {
                            events.add(Events.base(rs, EventType.UNKNOWN_TAC, imsi + "|" + tac, now, Events.dayBucket(now), imsi,
                                    s.getMsisdn(), imei, tac, o.getAttribution(), obsIds).build());
                        }
                    }
                    if (cat != null && s.getIot() && rs.handsetTypes.contains(nz2(cat.deviceType()))) {
                        RuleSet.Rule r = rs.rule(EventType.IOT_SIM_IN_HANDSET);
                        if (Events.allowed(r, imsi, tac, imei)) {
                            events.add(Events.base(rs, EventType.IOT_SIM_IN_HANDSET, imsi + "|" + imei, now, Events.dayBucket(now), imsi,
                                            s.getMsisdn(), imei, tac, o.getAttribution(), obsIds)
                                    .putDetails("deviceType", nz2(cat.deviceType())).putDetails("model", nz2(cat.name())).build());
                        }
                    }
                    if (idx >= 0) {
                        touch(s, idx, now);
                    } else {
                        addToBaseline(s, imei, now, Math.max(rs.baselineSize, (int) rs.rule(EventType.SIM_HOPPING).num("distinctImeis", 3) + 1));   // room to count to the hopping threshold
                        forwardImei = true;
                        // SIM hopping: distinct new devices for this SIM inside the window.
                        RuleSet.Rule hop = rs.rule(EventType.SIM_HOPPING);
                        long win = hop.num("windowHours", 24) * 3_600_000L;
                        long recent = s.getBaselineList().stream().filter(d -> now - d.getFirstSeenMs() <= win).count();
                        if (recent >= hop.num("distinctImeis", 3) && Events.allowed(hop, imsi, tac, imei)) {
                            events.add(Events.base(rs, EventType.SIM_HOPPING, imsi, now, Events.windowBucket(now, win), imsi,
                                            s.getMsisdn(), imei, tac, o.getAttribution(), obsIds)
                                    .putDetails("distinctImeis", Long.toString(recent)).putDetails("windowHours", Long.toString(win / 3_600_000L))
                                    .build());
                        }
                    }
                    changes.add(change(tenant, imsi, now, TripletChange.Field.IMEI, s.getImei14(), imei, o));
                    s.setImei14(imei).setTac(tac).setDeviceSinceMs(now);
                    s.setImeisvSv(p.sv().orElse(""));
                    changed = true;
                }
            }
        }

        // --- bookkeeping ------------------------------------------------------------------------------
        if (now > s.getLastSeenMs()) {
            s.setLastSeenMs(now);
        }
        if (o.hasAttribution()) {
            s.setLastSource(o.getAttribution());
        }
        // a third of the IMEI/MSISDN views' 24 h activity window, so SIMs in a box refreshing out of phase still overlap
        boolean keepalive = now - s.getKeepaliveMs() >= KEEPALIVE_MS;
        if (keepalive) {
            s.setKeepaliveMs(now);
        }
        if (!s.getImei14().isEmpty() && (forwardImei || keepalive)) {
            ctx.forward(new Record<>(Keys.subject(tenant, s.getImei14()), sighting(s, now, o, prov, !forwardImei), now),
                    TopologyNames.SINK_IMEI_SIGHTINGS);
        }
        if (!s.getMsisdn().isEmpty() && (forwardMsisdn || keepalive)) {
            ctx.forward(new Record<>(Keys.subject(tenant, s.getMsisdn()), sighting(s, now, o, prov, !forwardMsisdn), now),
                    TopologyNames.SINK_MSISDN_SIGHTINGS);
        }

        if (!rs.customRules.isEmpty()) {
            customRules(rs, tenant, imsi, s, o, events, changed || moved, now, obsIds);
        }

        long heartbeatMs = rs.heartbeatMinutes * 60_000L;
        boolean emit = changed || now - s.getEmittedMs() >= heartbeatMs || moved && now - s.getEmittedMs() >= LOCATION_EMIT_MS;
        if (locationChange != null && emit) {
            changes.add(locationChange);   // recorded with the emit; moves in between are folded into the next one
        }
        if (emit) {
            s.setEmittedMs(now);
        }
        SubscriberState next = s.build();
        store.put(key, next);
        for (DeviceEvent e : events) {
            ctx.forward(new Record<>(key, e, now), TopologyNames.SINK_EVENTS);
        }
        for (TripletChange c : changes) {
            ctx.forward(new Record<>(key, c, now), TopologyNames.SINK_CHANGES);
        }
        if (emit) {
            ctx.forward(new Record<>(key, next, now), TopologyNames.SINK_STATE);
        }
    }

    /** Facts of this step for operator rules: identity, device (catalog), network, and built-in events raised. */
    private void customRules(RuleSet rs, String tenant, String imsi, SubscriberState.Builder s, Observation o, List<DeviceEvent> events, boolean changed,
                             long now, List<String> obsIds) {
        java.util.Map<String, Object> f = null;
        boolean builtInEvents = !events.isEmpty();   // snapshot: custom events never trigger other custom rules
        long day = Events.dayBucket(now);
        String daySuffix = "|" + day;
        // markers from earlier days are dropped
        java.util.List<String> fired = new java.util.ArrayList<>(s.getCustomFiredList().stream().filter(x -> x.endsWith(daySuffix)).toList());
        boolean firedChanged = fired.size() != s.getCustomFiredCount();
        for (com.devicelens.detector.rules.CustomRule r : rs.customRules) {
            if (r.mode == RuleSet.Mode.OFF || r.when == null || r.when.isEmpty()) {
                continue;
            }
            boolean go = switch (r.trigger == null ? "CHANGE" : r.trigger) {
                case "EVENT" -> builtInEvents;
                case "ANY" -> true;
                default -> changed || builtInEvents;
            };
            String marker = r.id + "|" + r.version + daySuffix;
            if (!go || fired.contains(marker)) {
                continue;
            }
            if (f == null) {
                f = new java.util.HashMap<>();
                f.put("imsi", imsi);
                f.put("msisdn", s.getMsisdn());
                f.put("imei", s.getImei14());
                f.put("tac", s.getTac());
                CatalogEntry cat = s.getTac().isEmpty() ? null : lookups.catalog(s.getTac());
                if (cat != null) {
                    f.put("brand", cat.brand());
                    f.put("model", cat.name());
                    f.put("deviceType", cat.deviceType());
                    f.put("releaseYear", cat.releaseYear());
                    f.put("nr", cat.nr());
                    f.put("lte", cat.lte());
                }
                f.put("rat", s.getLastRat().name());
                f.put("roaming", s.getRoaming());
                f.put("iot", s.getIot());
                f.put("area", s.getLastLocation().getArea());
                f.put("cell", s.getLastLocation().getCell());
                f.put("visitedPlmn", o.hasContext() ? o.getContext().getVisitedPlmn() : "");
                f.put("apn", o.hasContext() ? o.getContext().getApn() : "");
                f.put("source", o.getSourceKind().name());
                f.put("events", events.stream().filter(e -> e.getType() != EventType.CUSTOM_RULE).map(e -> e.getType().name()).toList());
                f.put("deviceChanges12m", s.getDeviceChanges12M());
                f.put("hour", java.time.Instant.ofEpochMilli(now).atZone(java.time.ZoneOffset.UTC).getHour());
            }
            boolean hit;
            try {
                hit = com.devicelens.detector.rules.CustomRule.eval(r.when, f);
            } catch (RuntimeException e) {
                continue;   // a rule that cannot be evaluated never stops detection
            }
            if (!hit) {
                continue;
            }
            DeviceEvent.Builder b = Events.base(rs, EventType.CUSTOM_RULE, imsi, now, Events.dayBucket(now), imsi, s.getMsisdn(),
                    s.getImei14().isEmpty() ? null : s.getImei14(), s.getTac().isEmpty() ? null : s.getTac(), o.getAttribution(), obsIds);
            b.setId(com.devicelens.core.Keys.eventId(tenant, "CUSTOM_RULE:" + r.id, r.version, imsi, Events.dayBucket(now)))
                    .setSeverity(r.severity == null ? com.devicelens.proto.v1.Severity.MEDIUM : r.severity)
                    .setRuleId(r.id).setRuleVersion(r.version).setSubkind(r.name == null ? r.id : r.name)
                    .setShadow(r.mode == RuleSet.Mode.SHADOW).putDetails("rule", r.name == null ? r.id : r.name);
            events.add(b.build());
            fired.add(marker);
            firedChanged = true;
        }
        if (firedChanged) {
            s.clearCustomFired().addAllCustomFired(fired);
        }
    }

    /** Same TAC and serial numbers at most {@code gap} apart: the two IMEIs of one dual-SIM handset. */
    static boolean slotSwap(String oldImei, String newImei, int gap) {
        if (gap <= 0 || oldImei.length() < 14 || newImei.length() < 14 || !oldImei.regionMatches(0, newImei, 0, 8)) {
            return false;
        }
        try {
            long a = Long.parseLong(oldImei.substring(8, 14));
            long b = Long.parseLong(newImei.substring(8, 14));
            return a != b && Math.abs(a - b) <= gap;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    /** Adds a device change to the rolling 365-day history and refreshes the count. */
    static void recordDeviceChange(SubscriberState.Builder s, long now) {
        pruneChanges(s, now);
        List<Long> at = new ArrayList<>(s.getDeviceChangeAtMsList());
        at.add(now);
        if (at.size() > CHANGE_HISTORY_MAX) {
            at = at.subList(at.size() - CHANGE_HISTORY_MAX, at.size());
        }
        s.clearDeviceChangeAtMs().addAllDeviceChangeAtMs(at).setDeviceChanges12M(at.size());
    }

    /**
     * Drops changes older than 365 days so deviceChanges12m is a rolling count, not a lifetime one. Returns true
     * when the count moved (the state must be re-published).
     */
    static boolean pruneChanges(SubscriberState.Builder s, long now) {
        int n = s.getDeviceChangeAtMsCount();
        if (n == 0) {
            if (s.getDeviceChanges12M() != 0) {
                s.setDeviceChanges12M(0);   // state written before the history existed: start the window afresh
                return true;
            }
            return false;
        }
        if (now - s.getDeviceChangeAtMs(0) <= CHANGE_WINDOW_MS && s.getDeviceChanges12M() == n) {
            return false;
        }
        List<Long> keep = s.getDeviceChangeAtMsList().stream().filter(t -> now - t <= CHANGE_WINDOW_MS).toList();
        s.clearDeviceChangeAtMs().addAllDeviceChangeAtMs(keep).setDeviceChanges12M(keep.size());
        return true;
    }

    static String classify(CatalogEntry from, CatalogEntry to) {
        if (from == null || to == null) {
            return "UNKNOWN";
        }
        if (from.modelId() != null && from.modelId().equals(to.modelId())
                || from.name() != null && from.name().equalsIgnoreCase(to.name())) {
            return "SAME_MODEL";
        }
        if (from.deviceType() != null && to.deviceType() != null && !from.deviceType().equals(to.deviceType())) {
            return "TYPE_CHANGE";
        }
        int a = from.capabilityScore();
        int b = to.capabilityScore();
        return b > a ? "UPGRADE" : b < a ? "DOWNGRADE" : "LATERAL";
    }

    private static int baselineIndex(SubscriberState.Builder s, String imei) {
        for (int i = 0; i < s.getBaselineCount(); i++) {
            if (s.getBaseline(i).getImei14().equals(imei)) {
                return i;
            }
        }
        return -1;
    }

    private static void touch(SubscriberState.Builder s, int idx, long now) {
        if (idx < 0) {
            return;
        }
        BaselineDevice d = s.getBaseline(idx);
        s.setBaseline(idx, d.toBuilder().setLastSeenMs(Math.max(d.getLastSeenMs(), now)).setSightings(d.getSightings() + 1));
    }

    private static void addToBaseline(SubscriberState.Builder s, String imei, long now, int max) {
        List<BaselineDevice> list = new ArrayList<>(s.getBaselineList());
        list.add(BaselineDevice.newBuilder().setImei14(imei).setFirstSeenMs(now).setLastSeenMs(now).setSightings(1).build());
        if (list.size() > max) {
            list.sort(Comparator.comparingLong(BaselineDevice::getLastSeenMs));
            list = list.subList(list.size() - max, list.size());
        }
        s.clearBaseline().addAllBaseline(list);
    }

    private static Binding binding(String tenant, String imsi, String msisdn, long now, Observation o) {
        return Binding.newBuilder().setTenant(tenant).setImsi(imsi).setMsisdn(msisdn).setValidFromMs(now)
                .setFirstSeenMs(now).setLastConfirmedMs(now).setState(BindingState.CONFIRMED_BINDING).setConfidence(1.0)
                .setIccid(o.hasContext() ? o.getContext().getIccid() : "")
                .addSources(BindingSource.newBuilder().setKind(o.getSourceKind().name()).setCount(1).setLastMs(now))
                .build();
    }

    private static PairSighting sighting(SubscriberState.Builder s, long now, Observation o, ProvisioningChange prov, boolean keepalive) {
        PairSighting.Builder b = PairSighting.newBuilder().setTenant(s.getTenant()).setImsi(s.getImsi())
                .setImei14(s.getImei14()).setTac(s.getTac()).setMsisdn(s.getMsisdn()).setAtMs(now)
                .setRoaming(s.getRoaming()).setKeepalive(keepalive).setObservationId(o.getId());
        if (prov != null) {
            b.setProvisioningChange(prov);
        }
        if (o.hasAttribution()) {
            b.setAttribution(o.getAttribution());
        }
        return b.build();
    }

    private static TripletChange change(String tenant, String imsi, long at, TripletChange.Field f, String from, String to, Observation o) {
        TripletChange.Builder b = TripletChange.newBuilder().setId(changeId(tenant, imsi, at, f, to)).setTenant(tenant)
                .setAtMs(at).setImsi(imsi).setField(f).setOldValue(from == null ? "" : from).setNewValue(to == null ? "" : to);
        if (o.hasAttribution()) {
            b.setAttribution(o.getAttribution());
        }
        return b.build();
    }

    /** Deterministic: the same change replayed after a rebalance or crash carries the same id (de-duplicated downstream). */
    public static String changeId(String tenant, String imsi, long at, TripletChange.Field f, String to) {
        return UUID.nameUUIDFromBytes((tenant + "|" + imsi + "|" + at + "|" + f.name() + "|" + (to == null ? "" : to))
                .getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString();
    }

    private static String nz(String v) {
        return v == null || v.isEmpty() ? null : v;
    }

    private static String nz2(String v) {
        return v == null ? "" : v;
    }
}
