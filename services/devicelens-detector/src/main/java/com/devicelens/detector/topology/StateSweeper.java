package com.devicelens.detector.topology;

import org.apache.kafka.streams.KeyValue;
import org.apache.kafka.streams.processor.PunctuationType;
import org.apache.kafka.streams.processor.api.ProcessorContext;
import org.apache.kafka.streams.state.KeyValueIterator;
import org.apache.kafka.streams.state.KeyValueStore;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.function.ToLongFunction;

/**
 * Expires idle state so stores do not grow forever (churned SIMs, inbound roamers, retired devices).
 * Runs on wall-clock time in bounded slices: each run walks at most {@code slice} keys from where the
 * previous run stopped, so a 50M-key store is covered in about a day without long pauses. Deleting a
 * key also writes a tombstone to the changelog, so restores shrink too.
 */
final class StateSweeper<V> {

    static final Duration EVERY = Duration.ofMinutes(5);
    static final int SLICE = 200_000;

    private final KeyValueStore<String, V> store;
    private final ToLongFunction<V> retainUntil;
    private String cursor;
    long expired;

    /** retainUntil: epoch ms after which the value may be deleted. */
    StateSweeper(ProcessorContext<?, ?> ctx, KeyValueStore<String, V> store, ToLongFunction<V> retainUntil) {
        this.store = store;
        this.retainUntil = retainUntil;
        ctx.schedule(EVERY, PunctuationType.WALL_CLOCK_TIME, this::sweep);
    }

    void sweep(long now) {
        List<String> doomed = new ArrayList<>();
        int seen = 0;
        String last = null;
        try (KeyValueIterator<String, V> it = cursor == null ? store.all() : store.range(cursor, null)) {
            while (it.hasNext() && seen < SLICE) {
                KeyValue<String, V> kv = it.next();
                seen++;
                last = kv.key;
                if (kv.value != null && retainUntil.applyAsLong(kv.value) < now) {
                    doomed.add(kv.key);
                }
            }
            cursor = it.hasNext() ? last : null;   // wrap around at the end
        }
        for (String k : doomed) {
            store.delete(k);
        }
        expired += doomed.size();
    }
}
