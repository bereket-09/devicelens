package com.devicelens.signalling.m3ua;

import java.io.ByteArrayOutputStream;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;

/**
 * Reassembles segmented SCCP messages (XUDT/LUDT with the segmentation parameter, Q.714 §4.1.1.2) before
 * TCAP decoding. A message is identified by originating point code, calling address and segmentation local
 * reference. Segments are placed by their "remaining" count, so mirrored copies that arrive out of order
 * across links still reassemble; the first segment tells how many there are.
 *
 * <p>Bounded: at most {@code maxPending} partial messages (oldest dropped first) and each one expires after
 * {@code timeoutMs} (Q.714 T(reassembly) is 10–20 s). Not thread-safe; one per connection or synchronised.
 */
public final class SccpReassembler {

    private final int maxPending;
    private final long timeoutMs;
    private final LinkedHashMap<String, Partial> pending = new LinkedHashMap<>();
    private long expired;

    private static final class Partial {
        final long started;
        final TreeMap<Integer, byte[]> byRemaining = new TreeMap<>();
        int total = -1;   // known once the first segment arrives
        M3ua.Data first;

        Partial(long started) {
            this.started = started;
        }
    }

    public SccpReassembler(int maxPending, long timeoutMs) {
        this.maxPending = maxPending;
        this.timeoutMs = timeoutMs;
    }

    /**
     * Feeds one decoded DATA message. Returns it unchanged when it is not segmented, the reassembled message
     * when this segment completes one, or null while segments are still missing.
     */
    public synchronized M3ua.Data offer(M3ua.Data d, long now) {
        M3ua.Segment seg = d.segment();
        if (seg == null) {
            return d;
        }
        if (seg.first() && seg.remaining() == 0) {
            return d.withTcap(d.tcap());   // a single "segment": nothing to wait for
        }
        sweep(now);
        String key = d.opc() + "|" + d.callingGt() + "|" + d.callingSsn() + "|" + seg.localRef();
        Partial p = pending.get(key);
        if (p == null) {
            if (pending.size() >= maxPending) {
                Iterator<String> it = pending.keySet().iterator();
                it.next();
                it.remove();
                expired++;
            }
            p = new Partial(now);
            pending.put(key, p);
        }
        if (seg.first()) {
            p.total = seg.remaining() + 1;
            p.first = d;
        }
        p.byRemaining.put(seg.remaining(), d.tcap());
        if (p.total < 0 || p.byRemaining.size() < p.total) {
            return null;
        }
        pending.remove(key);
        ByteArrayOutputStream whole = new ByteArrayOutputStream();
        // highest "remaining" is the first segment; count down to 0
        for (int r = p.total - 1; r >= 0; r--) {
            byte[] piece = p.byRemaining.get(r);
            if (piece == null) {
                expired++;   // inconsistent counts: a duplicate key or a lost segment, drop the message
                return null;
            }
            whole.writeBytes(piece);
        }
        return p.first.withTcap(whole.toByteArray());
    }

    private void sweep(long now) {
        Iterator<Map.Entry<String, Partial>> it = pending.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<String, Partial> e = it.next();
            if (now - e.getValue().started <= timeoutMs) {
                break;   // insertion order: the rest are newer
            }
            it.remove();
            expired++;
        }
    }

    public synchronized int pending() {
        return pending.size();
    }

    /** Partial messages dropped (timed out, evicted, or inconsistent). */
    public synchronized long expired() {
        return expired;
    }
}
