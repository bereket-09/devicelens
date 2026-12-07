package com.devicelens.identity.store;

import com.devicelens.identity.IdentityProperties;
import com.devicelens.proto.v1.Binding;
import com.devicelens.proto.v1.BindingSource;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The identity graph in Postgres (IDENTITY.md §3–4). Bindings are periods: a new number for an IMSI
 * closes the previous period, and a number moving to a new IMSI closes the number's period on the old
 * IMSI (unless both share an ICCID: multi-IMSI SIM). Evidence for a different number at the same time
 * as the current one is a CONFLICT, never a silent flip.
 */
@Repository
public class BindingStore {

    /** A binding period as read by the APIs. {@code state} already accounts for freshness. */
    public record BindingView(String imsi, String msisdn, String iccid, Instant validFrom, Instant validTo, Instant firstSeen,
                              Instant lastConfirmed, String state, double confidence, Map<String, SourceCount> sources,
                              String closedReason) {
    }

    public record SourceCount(long count, long last) {
    }

    private static final TypeReference<Map<String, SourceCount>> SOURCES = new TypeReference<>() {
    };

    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final ObjectMapper json;
    private final IdentityProperties props;
    private final Counter applied, conflicts, closed;

    public BindingStore(JdbcTemplate jdbc, TransactionTemplate tx, ObjectMapper json, IdentityProperties props, MeterRegistry registry) {
        this.jdbc = jdbc;
        this.tx = tx;
        this.json = json;
        this.props = props;
        this.applied = registry.counter("identity_bindings_applied_total");
        this.conflicts = registry.counter("identity_conflicts_total");
        this.closed = registry.counter("identity_bindings_closed_total");
    }

    private record Open(long id, String msisdn, String iccid, long lastConfirmedMs, String sources, String conflictMsisdn, long conflictAtMs) {
    }

    /** Applies a batch from {@code dmc.identity} in one transaction. Idempotent for replays. */
    public void apply(List<Binding> batch) {
        tx.executeWithoutResult(s -> batch.forEach(this::applyOne));
    }

    void applyOne(Binding b) {
        if (b.getImsi().isEmpty()) {
            return;
        }
        applied.increment();
        String tenant = b.getTenant();
        long from = b.getValidFromMs();   // may move forward when a conflict is resolved below
        long confirmed = Math.max(b.getLastConfirmedMs(), from);
        List<Open> cur = jdbc.query("SELECT id, msisdn, iccid, (extract(epoch FROM last_confirmed)*1000)::bigint, sources::text, coalesce(conflict_msisdn, ''), "
                        + "coalesce((extract(epoch FROM conflict_at)*1000)::bigint, 0) FROM binding WHERE tenant=? AND imsi=? AND valid_to IS NULL FOR UPDATE",
                (rs, i) -> new Open(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getLong(4), rs.getString(5), rs.getString(6), rs.getLong(7)), tenant, b.getImsi());
        String state = b.getMsisdn().isEmpty() ? "NO_MSISDN" : "CONFIRMED";
        if (!cur.isEmpty()) {
            Open o = cur.get(0);
            if (o.msisdn().equals(b.getMsisdn())) {
                // Re-confirmed: a conflict clears once this number is confirmed again outside the conflict window.
                jdbc.update("UPDATE binding SET last_confirmed=greatest(last_confirmed, ?), sources=?::jsonb, "
                                + "iccid=CASE WHEN ?<>'' THEN ? ELSE iccid END, "
                                + "state=CASE WHEN state='CONFLICT' AND conflict_at IS NOT NULL AND ? > conflict_at + make_interval(secs => ?) THEN ? "
                                + "WHEN state='CONFLICT' THEN state ELSE ? END, "
                                + "conflict_msisdn=CASE WHEN state='CONFLICT' AND conflict_at IS NOT NULL AND ? > conflict_at + make_interval(secs => ?) THEN NULL ELSE conflict_msisdn END "
                                + "WHERE id=?",
                        ts(confirmed), merge(o.sources(), b.getSourcesList()), b.getIccid(), b.getIccid(), ts(confirmed), (double) props.conflictWindowSeconds(), state,
                        state, ts(confirmed), (double) props.conflictWindowSeconds(), o.id());
                return;
            }
            long window = props.conflictWindowSeconds() * 1000;
            if (from < o.lastConfirmedMs() && o.lastConfirmedMs() - from <= window) {
                boolean resolved = b.getMsisdn().equals(o.conflictMsisdn()) && o.conflictAtMs() > 0
                        && confirmed > o.conflictAtMs() + window && confirmed > o.lastConfirmedMs() + window;
                if (!resolved) {
                    // Two authoritative answers for overlapping time: flag, keep both visible, act on neither.
                    conflicts.increment();
                    jdbc.update("UPDATE binding SET state='CONFLICT', conflict_msisdn=?, conflict_at=? WHERE id=?", b.getMsisdn(), ts(from), o.id());
                    return;
                }
                // The conflicting number kept being confirmed well after the window while the old one was not:
                // it is the real number now. Close the old binding where its evidence ends and take over.
                from = o.lastConfirmedMs() + 1;
            }
            if (from < o.lastConfirmedMs()) {
                // Late evidence for an older period: record it as history, closed where the current one starts.
                insert(b, from, confirmed, state, "historical");
                return;
            }
            closed.increment();
            jdbc.update("UPDATE binding SET valid_to=?, closed_reason=? WHERE id=?", ts(from), "MSISDN_CHANGED", o.id());
        }
        if (!b.getMsisdn().isEmpty()) {
            // Serialise takeovers of one number: two IMSIs claiming it in parallel transactions must not both open it.
            jdbc.query("SELECT pg_advisory_xact_lock(hashtext(?))", rs -> null, tenant + "|" + b.getMsisdn());
            // Older evidence than the number's current holder: history, never a takeover.
            Long newerHolder = jdbc.query("SELECT (extract(epoch FROM valid_from)*1000)::bigint FROM binding WHERE tenant=? AND msisdn=? AND imsi<>? "
                    + "AND valid_to IS NULL AND valid_from > ? ORDER BY valid_from LIMIT 1", rs -> rs.next() ? rs.getLong(1) : null, tenant, b.getMsisdn(), b.getImsi(), ts(from));
            if (newerHolder != null) {
                jdbc.update("INSERT INTO binding (tenant, imsi, msisdn, iccid, valid_from, valid_to, first_seen, last_confirmed, state, confidence, sources, closed_reason) "
                                + "VALUES (?,?,?,?,?,?,?,?,'CONFIRMED',?,?::jsonb,'superseded') ON CONFLICT DO NOTHING",
                        tenant, b.getImsi(), b.getMsisdn(), b.getIccid(), ts(from), ts(Math.max(from, newerHolder)), ts(from), ts(Math.min(confirmed, newerHolder)),
                        b.getConfidence() == 0 ? 1.0 : b.getConfidence(), merge(null, b.getSourcesList()));
                return;
            }
            // The number moved to this IMSI: close it on any other IMSI, except a multi-IMSI SIM (same ICCID).
            int n = jdbc.update("UPDATE binding SET valid_to=?, closed_reason='NUMBER_MOVED' WHERE tenant=? AND msisdn=? AND imsi<>? "
                            + "AND valid_to IS NULL AND (? = '' OR iccid = '' OR iccid <> ?)",
                    ts(from), tenant, b.getMsisdn(), b.getImsi(), b.getIccid(), b.getIccid());
            if (n > 0) {
                closed.increment(n);
            }
        }
        insert(b, from, confirmed, state, null);
    }

    private void insert(Binding b, long from, long confirmed, String state, String reason) {
        Long validTo = "historical".equals(reason) ? Long.valueOf(confirmed) : null;
        jdbc.update("INSERT INTO binding (tenant, imsi, msisdn, iccid, valid_from, valid_to, first_seen, last_confirmed, state, confidence, sources, closed_reason) "
                        + "VALUES (?,?,?,?,?,?,?,?,?,?,?::jsonb,?) ON CONFLICT DO NOTHING",
                b.getTenant(), b.getImsi(), b.getMsisdn(), b.getIccid(), ts(from), validTo == null ? null : ts(validTo),
                ts(b.getFirstSeenMs() == 0 ? from : b.getFirstSeenMs()), ts(confirmed), state,
                b.getConfidence() == 0 ? 1.0 : b.getConfidence(), merge(null, b.getSourcesList()), reason);
    }

    String merge(String existing, List<BindingSource> add) {
        try {
            Map<String, SourceCount> m = existing == null ? new LinkedHashMap<>() : new LinkedHashMap<>(json.readValue(existing, SOURCES));
            for (BindingSource s : add) {
                SourceCount c = m.get(s.getKind());
                m.put(s.getKind(), c == null ? new SourceCount(Math.max(1, s.getCount()), s.getLastMs())
                        : new SourceCount(c.count() + Math.max(1, s.getCount()), Math.max(c.last(), s.getLastMs())));
            }
            return json.writeValueAsString(m);
        } catch (Exception e) {
            return "{}";
        }
    }

    // ------------------------------------------------------------------------------------------- reads

    private RowMapper<BindingView> mapper(String use) {
        long windowMs = props.freshnessDays(use) * 86_400_000L;
        long now = System.currentTimeMillis();
        return (rs, i) -> {
            Timestamp to = rs.getTimestamp("valid_to");
            Instant last = rs.getTimestamp("last_confirmed").toInstant();
            String state = rs.getString("state");
            if ("CONFIRMED".equals(state) && to == null && now - last.toEpochMilli() > windowMs) {
                state = "STALE";
            }
            if (to != null && !"CONFLICT".equals(state)) {
                state = "CLOSED";
            }
            Map<String, SourceCount> src;
            try {
                src = json.readValue(rs.getString("sources"), SOURCES);
            } catch (Exception e) {
                src = Map.of();
            }
            return new BindingView(rs.getString("imsi"), rs.getString("msisdn"), rs.getString("iccid"),
                    rs.getTimestamp("valid_from").toInstant(), to == null ? null : to.toInstant(),
                    rs.getTimestamp("first_seen").toInstant(), last, state, rs.getDouble("confidence"), src, rs.getString("closed_reason"));
        };
    }

    private static final String COLS = "imsi, msisdn, iccid, valid_from, valid_to, first_seen, last_confirmed, state, confidence, sources::text AS sources, closed_reason, conflict_msisdn";

    /** The binding valid at {@code at} (IDENTITY.md: events resolve against the binding of their time). */
    public List<BindingView> byImsi(String tenant, String imsi, Instant at, String use) {
        if (at == null) {
            return jdbc.query("SELECT " + COLS + " FROM binding WHERE tenant=? AND imsi=? AND valid_to IS NULL", mapper(use), tenant, imsi);
        }
        return jdbc.query("SELECT " + COLS + " FROM binding WHERE tenant=? AND imsi=? AND valid_from<=? AND (valid_to IS NULL OR valid_to>?) "
                + "ORDER BY valid_from DESC LIMIT 1", mapper(use), tenant, imsi, ts(at.toEpochMilli()), ts(at.toEpochMilli()));
    }

    /** IMSIs holding a number at {@code at}; several are legitimate (multi-IMSI SIM, companion eSIM). */
    public List<BindingView> byMsisdn(String tenant, String msisdn, Instant at, String use) {
        if (at == null) {
            return jdbc.query("SELECT " + COLS + " FROM binding WHERE tenant=? AND msisdn=? AND valid_to IS NULL", mapper(use), tenant, msisdn);
        }
        return jdbc.query("SELECT " + COLS + " FROM binding WHERE tenant=? AND msisdn=? AND valid_from<=? AND (valid_to IS NULL OR valid_to>?)",
                mapper(use), tenant, msisdn, ts(at.toEpochMilli()), ts(at.toEpochMilli()));
    }

    public List<BindingView> byIccid(String tenant, String iccid) {
        return jdbc.query("SELECT " + COLS + " FROM binding WHERE tenant=? AND iccid=? AND valid_to IS NULL", mapper(null), tenant, iccid);
    }

    public List<BindingView> history(String tenant, String kind, String value, int limit) {
        String col = "MSISDN".equalsIgnoreCase(kind) ? "msisdn" : "imsi";
        return jdbc.query("SELECT " + COLS + " FROM binding WHERE tenant=? AND " + col + "=? ORDER BY valid_from DESC LIMIT ?",
                mapper(null), tenant, value, limit);
    }

    /** Current binding per MSISDN for campaign audiences: only CONFIRMED within the campaign freshness window. */
    public Map<String, String> resolveMsisdns(String tenant, List<String> imsis, String use) {
        long cutoff = System.currentTimeMillis() - props.freshnessDays(use) * 86_400_000L;
        Map<String, String> out = new LinkedHashMap<>();
        for (int i = 0; i < imsis.size(); i += 1000) {
            List<String> chunk = imsis.subList(i, Math.min(imsis.size(), i + 1000));
            jdbc.query("SELECT imsi, msisdn FROM binding WHERE tenant=? AND valid_to IS NULL AND state='CONFIRMED' AND msisdn<>'' "
                            + "AND last_confirmed>=? AND imsi = ANY(?)",
                    rs -> {
                        out.put(rs.getString(1), rs.getString(2));
                    }, tenant, ts(cutoff), chunk.toArray(String[]::new));
        }
        return out;
    }

    /** Identity readiness (IDENTITY.md §7): counts by state and by confirming source. */
    public Map<String, Object> readiness(String tenant) {
        long cutoff = System.currentTimeMillis() - props.freshnessDays(null) * 86_400_000L;
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("open", jdbc.queryForObject("SELECT count(*) FROM binding WHERE tenant=? AND valid_to IS NULL", Long.class, tenant));
        out.put("confirmed", jdbc.queryForObject("SELECT count(*) FROM binding WHERE tenant=? AND valid_to IS NULL AND state='CONFIRMED' AND last_confirmed>=?",
                Long.class, tenant, ts(cutoff)));
        out.put("stale", jdbc.queryForObject("SELECT count(*) FROM binding WHERE tenant=? AND valid_to IS NULL AND state='CONFIRMED' AND last_confirmed<?",
                Long.class, tenant, ts(cutoff)));
        out.put("conflict", jdbc.queryForObject("SELECT count(*) FROM binding WHERE tenant=? AND valid_to IS NULL AND state='CONFLICT'", Long.class, tenant));
        out.put("noMsisdn", jdbc.queryForObject("SELECT count(*) FROM binding WHERE tenant=? AND valid_to IS NULL AND state='NO_MSISDN'", Long.class, tenant));
        Map<String, Long> bySource = new LinkedHashMap<>();
        jdbc.query("SELECT k, count(*) FROM binding, jsonb_object_keys(sources) k WHERE tenant=? AND valid_to IS NULL GROUP BY k ORDER BY 2 DESC",
                rs -> {
                    bySource.put(rs.getString(1), rs.getLong(2));
                }, tenant);
        out.put("bySource", bySource);
        Map<String, Long> lookups = new LinkedHashMap<>();
        jdbc.query("SELECT status, count(*) FROM lookup_request WHERE tenant=? GROUP BY status", rs -> {
            lookups.put(rs.getString(1), rs.getLong(2));
        }, tenant);
        out.put("lookups", lookups);
        out.put("freshnessDays", props.freshnessDays(null));
        return out;
    }

    static Timestamp ts(long ms) {
        return new Timestamp(ms);
    }
}
