package com.devicelens.signalling.map;

import com.devicelens.signalling.ber.Tbcd;
import com.devicelens.signalling.ber.Tlv;

import java.util.List;

/**
 * MAP (3GPP TS 29.002) operations DeviceLens reads, with argument decoders and encoders.
 * Decoders are tolerant: unknown or missing optional elements are skipped, never fatal.
 */
public final class MapOps {

    public static final int UPDATE_LOCATION = 2, CANCEL_LOCATION = 3, INSERT_SUBSCRIBER_DATA = 7, SEND_ROUTING_INFO = 22,
            UPDATE_GPRS_LOCATION = 23, CHECK_IMEI = 43, MT_FORWARD_SM = 44, SRI_FOR_SM = 45, MO_FORWARD_SM = 46,
            PROCESS_USSD = 59, PURGE_MS = 67;

    /** Identity facts from one component. Any field may be null. */
    public record Facts(Integer opCode, String imsi, String msisdn, String imei, boolean imeiIsImeisv, String node,
                        String rat, String equipmentStatus) {
        static Facts empty(int op) {
            return new Facts(op, null, null, null, false, null, null, null);
        }
    }

    private MapOps() {
    }

    /** Decodes the argument of an Invoke. */
    public static Facts invokeArg(int op, byte[] param) {
        if (param.length == 0) {
            return Facts.empty(op);
        }
        Tlv p = Tlv.parse(param);
        try {
            return switch (op) {
                case CHECK_IMEI -> checkImei(p);
                case UPDATE_LOCATION -> updateLocation(p);
                case UPDATE_GPRS_LOCATION -> updateGprsLocation(p);
                case INSERT_SUBSCRIBER_DATA -> insertSubscriberData(p);
                case SRI_FOR_SM, SEND_ROUTING_INFO -> new Facts(op, null, msisdnCtx0(p), null, false, null, null, null);
                case MO_FORWARD_SM -> moForwardSm(p);
                case MT_FORWARD_SM -> mtForwardSm(p);
                case PURGE_MS -> new Facts(op, firstImsi(p), null, null, false, null, null, null);
                case PROCESS_USSD -> ussd(p);
                default -> Facts.empty(op);
            };
        } catch (RuntimeException e) {
            return Facts.empty(op);
        }
    }

    /** Decodes the result of a ReturnResultLast (opCode known from the result or the pending invoke). */
    public static Facts resultArg(int op, byte[] param) {
        if (param.length == 0) {
            return Facts.empty(op);
        }
        Tlv p = Tlv.parse(param);
        try {
            if (op == SRI_FOR_SM) {
                String imsi = firstImsi(p);
                String node = null;
                Tlv li = p.constructed ? p.child(Tlv.CONTEXT, 0) : null;
                if (li != null) {
                    Tlv nn = li.child(Tlv.CONTEXT, 1);
                    if (nn != null) {
                        node = Tbcd.decodeAddress(nn.value);
                    }
                }
                return new Facts(op, imsi, null, null, false, node, null, null);
            }
            if (op == CHECK_IMEI) {
                Tlv es = p.constructed ? p.child(Tlv.UNIVERSAL, 10) : p;
                String status = es == null ? null : switch ((int) es.asLong()) {
                    case 0 -> "WHITE"; case 1 -> "BLACK"; case 2 -> "GREY"; default -> null; };
                return new Facts(op, null, null, null, false, null, null, status);
            }
            if (op == SEND_ROUTING_INFO) {
                return new Facts(op, firstImsiDeep(p), null, null, false, null, null, null);
            }
        } catch (RuntimeException ignored) {
            // tolerate
        }
        return Facts.empty(op);
    }

    // CheckIMEI: v1/v2 argument is the IMEI itself; v3 is SEQUENCE { imei, requestedEquipmentInfo, ext, ... }.
    // Some vendors add the IMSI as a context-tagged element; it is used when present (8 octets after imei).
    static Facts checkImei(Tlv p) {
        if (!p.constructed && p.is(Tlv.UNIVERSAL, 4)) {
            return new Facts(CHECK_IMEI, null, null, Tbcd.decode(p.value), false, null, null, null);
        }
        String imei = null, imsi = null;
        for (Tlv t : p.children()) {
            if (imei == null && t.is(Tlv.UNIVERSAL, 4)) {
                imei = Tbcd.decode(t.value);
            } else if (t.tagClass == Tlv.CONTEXT && !t.constructed && t.value.length >= 3 && t.value.length <= 8 && imei != null) {
                imsi = Tbcd.decode(t.value);
            }
        }
        return new Facts(CHECK_IMEI, imsi, null, imei, false, null, null, null);
    }

    // UpdateLocationArg ::= SEQUENCE { imsi, msc-Number [1], vlr-Number, ..., add-info [13] ADD-Info { imeisv [0], ... } }
    static Facts updateLocation(Tlv p) {
        List<Tlv> c = p.children();
        String imsi = null, vlr = null, imeisv = null;
        int octets = 0;
        for (Tlv t : c) {
            if (t.is(Tlv.UNIVERSAL, 4)) {
                if (octets == 0) {
                    imsi = Tbcd.decode(t.value);
                } else if (octets == 1) {
                    vlr = Tbcd.decodeAddress(t.value);
                }
                octets++;
            } else if (t.isContext(13) && t.constructed) {
                Tlv sv = t.child(Tlv.CONTEXT, 0);
                if (sv != null) {
                    imeisv = Tbcd.decode(sv.value);
                }
            }
        }
        return new Facts(UPDATE_LOCATION, imsi, null, imeisv, imeisv != null, vlr, null, null);
    }

    // UpdateGprsLocationArg ::= SEQUENCE { imsi, sgsn-Number, sgsn-Address, ..., add-info [4], ..., usedRAT-Type [8] }
    static Facts updateGprsLocation(Tlv p) {
        String imsi = null, sgsn = null, imeisv = null, rat = null;
        int octets = 0;
        for (Tlv t : p.children()) {
            if (t.is(Tlv.UNIVERSAL, 4)) {
                if (octets == 0) {
                    imsi = Tbcd.decode(t.value);
                } else if (octets == 1) {
                    sgsn = Tbcd.decodeAddress(t.value);
                }
                octets++;
            } else if (t.isContext(4) && t.constructed) {
                Tlv sv = t.child(Tlv.CONTEXT, 0);
                if (sv != null) {
                    imeisv = Tbcd.decode(sv.value);
                }
            } else if (t.isContext(8) && !t.constructed) {
                rat = switch ((int) t.asLong()) {
                    case 0 -> "UTRAN"; case 1 -> "GERAN"; case 4 -> "EUTRAN"; default -> null; };
            }
        }
        return new Facts(UPDATE_GPRS_LOCATION, imsi, null, imeisv, imeisv != null, sgsn, rat, null);
    }

    // InsertSubscriberDataArg ::= SEQUENCE { imsi [0] OPTIONAL, msisdn [1] OPTIONAL, ... }
    static Facts insertSubscriberData(Tlv p) {
        String imsi = null, msisdn = null;
        for (Tlv t : p.children()) {
            if (t.isContext(0) && !t.constructed) {
                imsi = Tbcd.decode(t.value);
            } else if (t.isContext(1) && !t.constructed) {
                msisdn = Tbcd.decodeAddress(t.value);
            }
        }
        return new Facts(INSERT_SUBSCRIBER_DATA, imsi, msisdn, null, false, null, null, null);
    }

    // MO-ForwardSM-Arg ::= SEQUENCE { sm-RP-DA, sm-RP-OA (msisdn [2]), sm-RP-UI, ext, imsi OPTIONAL }
    static Facts moForwardSm(Tlv p) {
        String msisdn = null, imsi = null;
        List<Tlv> c = p.children();
        for (int i = 0; i < c.size(); i++) {
            Tlv t = c.get(i);
            if (i == 1 && t.isContext(2)) {
                msisdn = Tbcd.decodeAddress(t.value);
            }
            if (i >= 3 && t.is(Tlv.UNIVERSAL, 4)) {
                imsi = Tbcd.decode(t.value);
            }
        }
        return new Facts(MO_FORWARD_SM, imsi, msisdn, null, false, null, null, null);
    }

    // MT-ForwardSM-Arg ::= SEQUENCE { sm-RP-DA (imsi [0]), sm-RP-OA, sm-RP-UI, ... }
    static Facts mtForwardSm(Tlv p) {
        List<Tlv> c = p.children();
        String imsi = !c.isEmpty() && c.get(0).isContext(0) ? Tbcd.decode(c.get(0).value) : null;
        return new Facts(MT_FORWARD_SM, imsi, null, null, false, null, null, null);
    }

    // USSD-Arg ::= SEQUENCE { dcs, string, alertingPattern OPTIONAL, msisdn [0] OPTIONAL, ... }
    static Facts ussd(Tlv p) {
        Tlv m = p.child(Tlv.CONTEXT, 0);
        return new Facts(PROCESS_USSD, null, m == null ? null : Tbcd.decodeAddress(m.value), null, false, null, null, null);
    }

    static String msisdnCtx0(Tlv p) {
        Tlv m = p.constructed ? p.child(Tlv.CONTEXT, 0) : null;
        return m == null ? null : Tbcd.decodeAddress(m.value);
    }

    static String firstImsi(Tlv p) {
        if (!p.constructed) {
            return p.is(Tlv.UNIVERSAL, 4) ? Tbcd.decode(p.value) : null;
        }
        Tlv i = p.child(Tlv.UNIVERSAL, 4);
        return i == null ? null : Tbcd.decode(i.value);
    }

    static String firstImsiDeep(Tlv p) {
        for (Tlv t : p.children()) {
            if (t.is(Tlv.UNIVERSAL, 4) || t.isContext(9) && !t.constructed) {
                return Tbcd.decode(t.value);
            }
        }
        return null;
    }

    // ------------------------------------------------------------------ encoders (lab and tests)

    public static byte[] checkImeiArg(String imei15, String imsi) {
        return Tlv.seq(Tlv.octets(Tbcd.encode(imei15)), Tlv.enc(Tlv.UNIVERSAL, false, 3, new byte[]{0x07, (byte) 0x80}),
                imsi == null ? null : Tlv.ctx(0, Tbcd.encode(imsi)));
    }

    public static byte[] checkImeiRes(int status) {
        return Tlv.seq(Tlv.enc(Tlv.UNIVERSAL, false, 10, new byte[]{(byte) status}));
    }

    public static byte[] updateLocationArg(String imsi, String msc, String vlr, String imeisv16) {
        return Tlv.seq(Tlv.octets(Tbcd.encode(imsi)), Tlv.ctx(1, Tbcd.encodeAddress(msc)), Tlv.octets(Tbcd.encodeAddress(vlr)),
                imeisv16 == null ? null : Tlv.ctxCons(13, Tlv.ctx(0, Tbcd.encode(imeisv16))));
    }

    public static byte[] updateGprsLocationArg(String imsi, String sgsn, String imeisv16, int usedRat) {
        return Tlv.seq(Tlv.octets(Tbcd.encode(imsi)), Tlv.octets(Tbcd.encodeAddress(sgsn)), Tlv.octets(new byte[]{0x04, 10, 0, 0, 1}),
                imeisv16 == null ? null : Tlv.ctxCons(4, Tlv.ctx(0, Tbcd.encode(imeisv16))),
                usedRat < 0 ? null : Tlv.ctx(8, new byte[]{(byte) usedRat}));
    }

    public static byte[] insertSubscriberDataArg(String imsi, String msisdn) {
        return Tlv.seq(imsi == null ? null : Tlv.ctx(0, Tbcd.encode(imsi)), Tlv.ctx(1, Tbcd.encodeAddress(msisdn)),
                Tlv.ctx(2, new byte[]{0x0A}));
    }

    public static byte[] sriForSmArg(String msisdn, String smsc) {
        return Tlv.seq(Tlv.ctx(0, Tbcd.encodeAddress(msisdn)), Tlv.ctx(1, new byte[]{(byte) 0xFF}), Tlv.ctx(2, Tbcd.encodeAddress(smsc)));
    }

    public static byte[] sriForSmRes(String imsi, String msc) {
        return Tlv.seq(Tlv.octets(Tbcd.encode(imsi)), Tlv.ctxCons(0, Tlv.ctx(1, Tbcd.encodeAddress(msc))));
    }

    public static byte[] moForwardSmArg(String smsc, String msisdn, String imsi) {
        return Tlv.seq(Tlv.ctx(4, Tbcd.encodeAddress(smsc)), Tlv.ctx(2, Tbcd.encodeAddress(msisdn)), Tlv.octets(new byte[]{0x01, 0x00}),
                imsi == null ? null : Tlv.octets(Tbcd.encode(imsi)));
    }
}
