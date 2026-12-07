package com.devicelens.signalling.map;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Joins the two halves of MAP dialogs seen on mirrored traffic (REVIEW.md finding 3):
 * <ul>
 *   <li>UpdateLocation (VLR → HLR, Begin, otid X) gives the IMSI; InsertSubscriberData arrives from the HLR
 *       in a Continue with dtid X and carries the MSISDN → IMSI + MSISDN binding.</li>
 *   <li>SRI-for-SM (SMSC → HLR, Begin, otid Y) gives the MSISDN; the End with dtid Y carries the IMSI.</li>
 * </ul>
 * State is bounded (LRU) and entries expire after {@code ttlMs}; dialogs last seconds in practice.
 */
public final class DialogCorrelator {

    private record Pending(String imsi, String msisdn, int opCode, long at) {
    }

    private final int maxEntries;
    private final long ttlMs;
    private final Map<String, Pending> pending;

    public DialogCorrelator(int maxEntries, long ttlMs) {
        this.maxEntries = maxEntries;
        this.ttlMs = ttlMs;
        this.pending = new LinkedHashMap<>(1024, 0.75f, false) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, Pending> e) {
                return size() > DialogCorrelator.this.maxEntries;
            }
        };
    }

    public synchronized int size() {
        return pending.size();
    }

    /** Without addresses (probe exports of bare TCAP): dialogs are keyed by transaction id alone. */
    public List<MapOps.Facts> onMessage(Tcap.Message m, long now) {
        return onMessage(null, null, m, now);
    }

    /**
     * Returns the identity facts found in this TCAP message, joined with its dialog where possible.
     * Transaction ids are only unique per originating node, so a dialog is keyed by the originator's
     * address and its id: the Begin's calling GT + otid, matched by the response's called GT + dtid.
     */
    public synchronized List<MapOps.Facts> onMessage(String callingGt, String calledGt, Tcap.Message m, long now) {
        List<MapOps.Facts> out = new ArrayList<>();
        Long myId = m.otid();
        Long peerId = m.dtid();
        // without the originating node, a bare transaction id collides across nodes: such messages are
        // decoded on their own but never joined (a wrong join would bind an IMSI to another dialog's number)
        String myKey = myId == null || callingGt == null || callingGt.isEmpty() ? null : callingGt + "|" + myId;
        String peerKey = peerId == null || calledGt == null || calledGt.isEmpty() ? null : calledGt + "|" + peerId;
        Pending dialog = peerKey == null ? null : pending.get(peerKey);
        if (dialog != null && now - dialog.at > ttlMs) {
            pending.remove(peerKey);
            dialog = null;
        }
        for (Tcap.Component c : m.components()) {
            MapOps.Facts f = switch (c.kind()) {
                case INVOKE -> MapOps.invokeArg(c.opCode(), c.parameter());
                case RETURN_RESULT_LAST, RETURN_RESULT_NOT_LAST -> MapOps.resultArg(
                        c.opCode() >= 0 ? c.opCode() : dialog == null ? -1 : dialog.opCode, c.parameter());
                default -> null;
            };
            if (f == null) {
                continue;
            }
            // Fill IMSI / MSISDN from the other half of the dialog.
            if (dialog != null) {
                String imsi = f.imsi() != null ? f.imsi() : dialog.imsi;
                String msisdn = f.msisdn() != null ? f.msisdn() : dialog.msisdn;
                f = new MapOps.Facts(f.opCode(), imsi, msisdn, f.imei(), f.imeiIsImeisv(), f.node(), f.rat(), f.equipmentStatus());
            }
            // Remember what this side said, for the response.
            if (m.type() == Tcap.Type.BEGIN && myId != null && (f.imsi() != null || f.msisdn() != null)) {
                pending.put(myKey, new Pending(f.imsi(), f.msisdn(), f.opCode() == null ? -1 : f.opCode(), now));
            }
            if (f.imsi() != null || f.msisdn() != null || f.imei() != null) {
                out.add(f);
            }
        }
        if ((m.type() == Tcap.Type.END || m.type() == Tcap.Type.ABORT) && peerKey != null) {
            pending.remove(peerKey);
        }
        return out;
    }
}
