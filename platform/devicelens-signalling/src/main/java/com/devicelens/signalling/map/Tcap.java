package com.devicelens.signalling.map;

import com.devicelens.signalling.ber.Tlv;

import java.util.ArrayList;
import java.util.List;

/**
 * TCAP (ITU-T Q.773) message decoding and encoding: Begin, Continue, End, Abort with their Invoke /
 * ReturnResult components. Dialogue portions are skipped (not needed for identity extraction).
 */
public final class Tcap {

    public enum Type { BEGIN, CONTINUE, END, ABORT, UNIDIRECTIONAL }

    public enum ComponentKind { INVOKE, RETURN_RESULT_LAST, RETURN_RESULT_NOT_LAST, RETURN_ERROR, REJECT }

    public record Component(ComponentKind kind, int invokeId, int opCode, byte[] parameter) {
    }

    public record Message(Type type, Long otid, Long dtid, List<Component> components) {
    }

    private Tcap() {
    }

    public static Message decode(byte[] b) {
        Tlv root = Tlv.parse(b);
        if (root.tagClass != Tlv.APPLICATION) {
            throw new IllegalArgumentException("not TCAP");
        }
        Type type = switch (root.tagNumber) {
            case 1 -> Type.UNIDIRECTIONAL;
            case 2 -> Type.BEGIN;
            case 4 -> Type.END;
            case 5 -> Type.CONTINUE;
            case 7 -> Type.ABORT;
            default -> throw new IllegalArgumentException("unknown TCAP message " + root.tagNumber);
        };
        Long otid = null, dtid = null;
        List<Component> comps = new ArrayList<>();
        for (Tlv t : root.children()) {
            if (t.is(Tlv.APPLICATION, 8)) {
                otid = unsigned(t.value);
            } else if (t.is(Tlv.APPLICATION, 9)) {
                dtid = unsigned(t.value);
            } else if (t.is(Tlv.APPLICATION, 12)) {
                for (Tlv c : t.children()) {
                    Component comp = component(c);
                    if (comp != null) {
                        comps.add(comp);
                    }
                }
            }
        }
        return new Message(type, otid, dtid, comps);
    }

    private static Component component(Tlv c) {
        List<Tlv> f = c.children();
        if (f.isEmpty()) {
            return null;
        }
        int invokeId = (int) f.get(0).asLong();
        switch (c.tagNumber) {
            case 1 -> { // Invoke: invokeID, [linkedID], opCode, parameter
                int i = 1;
                if (i < f.size() && f.get(i).isContext(0)) {
                    i++;
                }
                if (i >= f.size()) {
                    return null;
                }
                int op = (int) f.get(i).asLong();
                byte[] param = i + 1 < f.size() ? raw(f.get(i + 1)) : new byte[0];
                return new Component(ComponentKind.INVOKE, invokeId, op, param);
            }
            case 2, 7 -> { // ReturnResult(Last|NotLast): invokeID, SEQUENCE { opCode, parameter }
                if (f.size() < 2) {
                    return new Component(c.tagNumber == 2 ? ComponentKind.RETURN_RESULT_LAST : ComponentKind.RETURN_RESULT_NOT_LAST, invokeId, -1, new byte[0]);
                }
                List<Tlv> r = f.get(1).children();
                int op = r.isEmpty() ? -1 : (int) r.get(0).asLong();
                byte[] param = r.size() > 1 ? raw(r.get(1)) : new byte[0];
                return new Component(c.tagNumber == 2 ? ComponentKind.RETURN_RESULT_LAST : ComponentKind.RETURN_RESULT_NOT_LAST, invokeId, op, param);
            }
            case 3 -> {
                return new Component(ComponentKind.RETURN_ERROR, invokeId, -1, new byte[0]);
            }
            default -> {
                return new Component(ComponentKind.REJECT, invokeId, -1, new byte[0]);
            }
        }
    }

    /** Re-encodes a parsed TLV so parameter bytes can be re-parsed as a standalone value. */
    static byte[] raw(Tlv t) {
        return Tlv.enc(t.tagClass, t.constructed, t.tagNumber, t.value);
    }

    private static long unsigned(byte[] v) {
        long x = 0;
        for (byte b : v) {
            x = (x << 8) | (b & 0xFF);
        }
        return x;
    }

    // ------------------------------------------------------------------ encoding

    public static byte[] tid(long id) {
        return new byte[]{(byte) (id >> 24), (byte) (id >> 16), (byte) (id >> 8), (byte) id};
    }

    public static byte[] invoke(int invokeId, int opCode, byte[] parameter) {
        return Tlv.enc(Tlv.CONTEXT, true, 1, Tlv.concat(Tlv.integer(invokeId), Tlv.integer(opCode), parameter));
    }

    public static byte[] returnResultLast(int invokeId, int opCode, byte[] parameter) {
        return Tlv.enc(Tlv.CONTEXT, true, 2, Tlv.concat(Tlv.integer(invokeId), Tlv.seq(Tlv.integer(opCode), parameter)));
    }

    public static byte[] begin(long otid, byte[]... components) {
        return Tlv.app(2, true, Tlv.app(8, false, tid(otid)), Tlv.app(12, true, components));
    }

    public static byte[] cont(long otid, long dtid, byte[]... components) {
        return Tlv.app(5, true, Tlv.app(8, false, tid(otid)), Tlv.app(9, false, tid(dtid)), Tlv.app(12, true, components));
    }

    public static byte[] end(long dtid, byte[]... components) {
        return Tlv.app(4, true, Tlv.app(9, false, tid(dtid)), Tlv.app(12, true, components));
    }
}
