package com.devicelens.detector.topology;

import com.devicelens.detector.catalog.CatalogEntry;
import com.devicelens.detector.rules.RuleSet;
import com.devicelens.proto.v1.EirPolicyEntry;
import com.google.protobuf.InvalidProtocolBufferException;
import org.apache.kafka.streams.processor.api.ProcessorContext;
import org.apache.kafka.streams.state.ReadOnlyKeyValueStore;
import org.apache.kafka.streams.state.ValueAndTimestamp;

import java.util.concurrent.ConcurrentHashMap;

/** Read access to the global stores (rules, catalog, EIR policy) with small parse caches. */
final class Lookups {

    static final String RULES_STORE = "rules-global";
    static final String CATALOG_STORE = "catalog-global";
    static final String POLICY_STORE = "policy-global";

    private final ReadOnlyKeyValueStore<String, String> rules;
    private final ReadOnlyKeyValueStore<String, String> catalog;
    private final ReadOnlyKeyValueStore<String, byte[]> policy;
    private final ConcurrentHashMap<String, CachedRules> ruleCache = new ConcurrentHashMap<>();

    private record CachedRules(String json, RuleSet rules, long checkedMs) {
    }

    /** Rule changes reach the detector within this long; between checks no store read happens. */
    static final long RULES_RECHECK_MS = 1_000;
    /** Catalog entries are re-read after this long (catalog imports are rare). */
    static final long CATALOG_TTL_MS = 300_000;
    static final int CATALOG_CACHE = 50_000;

    private record CachedEntry(CatalogEntry entry, long loadedMs) {
    }

    /** One Lookups per stream task (single-threaded): a plain access-ordered LRU is enough. */
    private final java.util.LinkedHashMap<String, CachedEntry> catalogCache = new java.util.LinkedHashMap<>(1024, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(java.util.Map.Entry<String, CachedEntry> e) {
            return size() > CATALOG_CACHE;
        }
    };

    Lookups(ProcessorContext<?, ?> ctx) {
        this.rules = unwrap(ctx.getStateStore(RULES_STORE));
        this.catalog = unwrap(ctx.getStateStore(CATALOG_STORE));
        this.policy = unwrap(ctx.getStateStore(POLICY_STORE));
    }

    @SuppressWarnings("unchecked")
    private static <V> ReadOnlyKeyValueStore<String, V> unwrap(Object store) {
        return (ReadOnlyKeyValueStore<String, V>) store;
    }

    RuleSet rules(String tenant) {
        long now = System.currentTimeMillis();
        CachedRules hot = ruleCache.get(tenant);
        if (hot != null && now - hot.checkedMs() < RULES_RECHECK_MS) {
            return hot.rules();
        }
        String json = rules.get(tenant);
        if (json == null) {
            json = rules.get("default");
        }
        if (json == null) {
            CachedRules d = ruleCache.computeIfAbsent("__defaults__" + tenant, t -> new CachedRules(null, RuleSet.defaults(tenant), 0));
            ruleCache.put(tenant, new CachedRules(null, d.rules(), now));
            return d.rules();
        }
        CachedRules c = hot;
        if (c == null || !json.equals(c.json())) {
            RuleSet rs;
            try {
                rs = RuleSet.parse(json, tenant);
            } catch (IllegalArgumentException e) {
                rs = c != null ? c.rules() : RuleSet.defaults(tenant);   // keep last good rule set
            }
            c = new CachedRules(json, rs, now);
        } else {
            c = new CachedRules(c.json(), c.rules(), now);
        }
        ruleCache.put(tenant, c);
        return c.rules();
    }

    CatalogEntry catalog(String tac) {
        if (tac == null) {
            return null;
        }
        long now = System.currentTimeMillis();
        CachedEntry c = catalogCache.get(tac);
        if (c != null && now - c.loadedMs() < CATALOG_TTL_MS) {
            return c.entry();
        }
        String json = catalog.get(tac);
        CatalogEntry e = json == null ? null : CatalogEntry.parse(json);
        catalogCache.put(tac, new CachedEntry(e, now));
        return e;
    }

    /** Returns the policy entry for this IMEI body or its TAC, if any (IMEI wins). */
    EirPolicyEntry policy(String tenant, String imei14, String tac) {
        EirPolicyEntry e = read(tenant + "|IMEI|" + imei14);
        if (e == null) {
            e = read(tenant + "|TAC|" + tac);
        }
        if (e != null && e.getExpiresAtMs() > 0 && e.getExpiresAtMs() < System.currentTimeMillis()) {
            return null;
        }
        return e;
    }

    private EirPolicyEntry read(String key) {
        byte[] v = policy.get(key);
        if (v == null) {
            return null;
        }
        try {
            return EirPolicyEntry.parseFrom(v);
        } catch (InvalidProtocolBufferException ex) {
            return null;
        }
    }

    static <V> V value(Object v) {
        if (v instanceof ValueAndTimestamp<?> vt) {
            @SuppressWarnings("unchecked")
            V inner = (V) vt.value();
            return inner;
        }
        @SuppressWarnings("unchecked")
        V cast = (V) v;
        return cast;
    }
}
