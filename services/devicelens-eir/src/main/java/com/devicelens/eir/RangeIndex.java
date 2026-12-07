package com.devicelens.eir;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

/**
 * Immutable interval index over IMEI ranges. The number line is cut at every range boundary into
 * elementary segments; each segment holds the ranges that cover it, most severe first. A lookup is
 * one binary search plus a scan of the (usually one-element) covering list for the first live entry,
 * so it stays O(log n) however many ranges overlap the queried IMEI's neighbourhood.
 */
final class RangeIndex {

    static final RangeIndex EMPTY = new RangeIndex(new long[0], new PolicyCache.Entry[0][]);

    private final long[] starts;
    private final PolicyCache.Entry[][] covering;

    private RangeIndex(long[] starts, PolicyCache.Entry[][] covering) {
        this.starts = starts;
        this.covering = covering;
    }

    int segments() {
        return starts.length;
    }

    /** Keys are "from-to" over 14-digit IMEI bodies; malformed keys are skipped. */
    static RangeIndex build(Map<String, PolicyCache.Entry> ranges) {
        record R(long from, long to, PolicyCache.Entry e) { }
        List<R> rs = new ArrayList<>(ranges.size());
        TreeSet<Long> cuts = new TreeSet<>();
        ranges.forEach((k, e) -> {
            int dash = k.indexOf('-');
            if (dash <= 0) {
                return;
            }
            try {
                long from = Long.parseLong(k.substring(0, dash)), to = Long.parseLong(k.substring(dash + 1));
                if (from <= to) {
                    rs.add(new R(from, to, e));
                    cuts.add(from);
                    cuts.add(to + 1);
                }
            } catch (NumberFormatException ignored) {
                // not a numeric range
            }
        });
        if (rs.isEmpty()) {
            return EMPTY;
        }
        long[] b = cuts.stream().mapToLong(Long::longValue).toArray();
        rs.sort(Comparator.comparingLong(R::from));
        List<Long> starts = new ArrayList<>();
        List<PolicyCache.Entry[]> cov = new ArrayList<>();
        List<R> active = new ArrayList<>();
        int next = 0;
        boolean lastEmpty = true;
        for (long s : b) {
            while (next < rs.size() && rs.get(next).from() <= s) {
                active.add(rs.get(next++));
            }
            active.removeIf(r -> r.to() < s);
            if (active.isEmpty() && lastEmpty) {
                continue;   // consecutive uncovered segments collapse into one
            }
            starts.add(s);
            cov.add(active.stream().map(R::e)
                    .sorted(Comparator.comparingInt((PolicyCache.Entry e) -> PolicyCache.severity(e.list())).reversed())
                    .toArray(PolicyCache.Entry[]::new));
            lastEmpty = active.isEmpty();
        }
        long[] st = new long[starts.size()];
        for (int i = 0; i < st.length; i++) {
            st[i] = starts.get(i);
        }
        return new RangeIndex(st, cov.toArray(new PolicyCache.Entry[0][]));
    }

    /** Most severe live range covering the IMEI, or null. */
    PolicyCache.Entry lookup(long imei, long now) {
        int i = Arrays.binarySearch(starts, imei);
        if (i < 0) {
            i = -i - 2;
        }
        if (i < 0) {
            return null;
        }
        for (PolicyCache.Entry e : covering[i]) {
            if (PolicyCache.live(e, now)) {
                return e;
            }
        }
        return null;
    }
}
