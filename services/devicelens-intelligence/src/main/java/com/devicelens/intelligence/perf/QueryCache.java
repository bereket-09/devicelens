package com.devicelens.intelligence.perf;

import com.github.benmanes.caffeine.cache.Caffeine;
import com.github.benmanes.caffeine.cache.LoadingCache;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.binder.cache.CaffeineCacheMetrics;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Supplier;

/**
 * Stale-while-revalidate cache for dashboard aggregates. A dashboard read never waits on ClickHouse once the
 * key is warm: after {@code refresh} the next read returns the cached answer at once and recomputes it in the
 * background; after {@code expire} with no reads the entry is dropped. Aggregates over 30 days of a 50M base
 * do not change meaningfully in 30 s, and every answer says when it was computed ({@code asOf}).
 *
 * <p>Also runs independent sub-queries in parallel on virtual threads ({@link #all}).
 */
@Component
public class QueryCache {

    private record Entry(Object value, long computedAt) {
    }

    private final Map<String, Supplier<Object>> loaders = new ConcurrentHashMap<>();
    private final LoadingCache<String, Entry> cache;
    private final ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor();

    public QueryCache(@Value("${devicelens.insights.cache-refresh-seconds:30}") long refreshSeconds,
                      @Value("${devicelens.insights.cache-expire-minutes:15}") long expireMinutes, MeterRegistry registry) {
        this.cache = Caffeine.newBuilder()
                .maximumSize(2_000)
                .refreshAfterWrite(Duration.ofSeconds(Math.max(1, refreshSeconds)))
                .expireAfterWrite(Duration.ofMinutes(Math.max(1, expireMinutes)))
                .executor(pool)
                .recordStats()
                .build(key -> new Entry(loaders.get(key).get(), System.currentTimeMillis()));
        CaffeineCacheMetrics.monitor(registry, cache, "insights");
    }

    /** Cached value for {@code key}; computes it on first use (that one caller waits). */
    @SuppressWarnings("unchecked")
    public <T> T get(String key, Supplier<T> loader) {
        loaders.putIfAbsent(key, (Supplier<Object>) loader);
        return (T) cache.get(key).value();
    }

    /** When the cached value for {@code key} was computed (epoch ms), or now if not cached. */
    public long computedAt(String key) {
        Entry e = cache.getIfPresent(key);
        return e == null ? System.currentTimeMillis() : e.computedAt();
    }

    /** Drops every cached aggregate (after a catalog import or a settings change). */
    public void invalidateAll() {
        cache.invalidateAll();
    }

    /** Runs independent queries concurrently and returns their results in order; the first failure is rethrown. */
    public Object[] all(Callable<?>... tasks) {
        Future<?>[] f = new Future<?>[tasks.length];
        for (int i = 0; i < tasks.length; i++) {
            f[i] = pool.submit(tasks[i]);
        }
        Object[] out = new Object[tasks.length];
        try {
            for (int i = 0; i < tasks.length; i++) {
                out[i] = f[i].get();
            }
        } catch (java.util.concurrent.ExecutionException e) {
            for (Future<?> x : f) {
                x.cancel(true);
            }
            if (e.getCause() instanceof RuntimeException r) {
                throw r;
            }
            throw new IllegalStateException(e.getCause());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
        return out;
    }
}
