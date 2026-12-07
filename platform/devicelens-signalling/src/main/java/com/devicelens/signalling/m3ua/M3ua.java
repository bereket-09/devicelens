package com.devicelens.signalling.m3ua;

import com.devicelens.signalling.ber.Tbcd;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;

/**
 * M3UA (RFC 4666) framing and SCCP (Q.713) UDT/XUDT unwrapping, enough to act as a mirror sink for an
 * STP: answer ASP management, and take TCAP payloads out of DATA messages.
 */
public final class M3ua {

    public static final int CLASS_MGMT = 0, CLASS_TRANSFER = 1, CLASS_ASPSM = 3, CLASS_ASPTM = 4;
    public static final int TYPE_DATA = 1, ASPUP = 1, ASPDN = 2, BEAT = 3, ASPUP_ACK = 4, ASPDN_ACK = 5, BEAT_ACK = 6,
            ASPAC = 1, ASPIA = 2, ASPAC_ACK = 3, ASPIA_ACK = 4;
    static final int TAG_PROTOCOL_DATA = 0x0210;

    /** Common header fields plus the raw body. */
    public record Msg(int msgClass, int msgType, byte[] body) {
    }

    /**
     * One decoded DATA message: MTP3 routing label, SCCP addresses and the TCAP payload. {@code segment} is
     * set when an XUDT/LUDT carries one piece of a segmented message (Q.714 §4.1.1.2); {@code tcap} then holds
     * only that piece and the caller must reassemble ({@link SccpReassembler}).
     */
    public record Data(int opc, int dpc, int si, String callingGt, int callingSsn, String calledGt, int calledSsn, byte[] tcap,
                       Segment segment) {
        public Data(int opc, int dpc, int si, String callingGt, int callingSsn, String calledGt, int calledSsn, byte[] tcap) {
            this(opc, dpc, si, callingGt, callingSsn, calledGt, calledSsn, tcap, null);
        }

        public Data withTcap(byte[] whole) {
            return new Data(opc, dpc, si, callingGt, callingSsn, calledGt, calledSsn, whole, null);
        }
    }

    /** SCCP segmentation parameter (Q.713 §3.17): first-segment flag, segments still to come, local reference. */
    public record Segment(boolean first, int remaining, int localRef) {
    }

    static final int SCCP_UDT = 0x09, SCCP_XUDT = 0x11, SCCP_LUDT = 0x13, OPT_SEGMENTATION = 0x10;

    private M3ua() {
    }

    public static int frameLength(byte[] b, int off, int avail) {
        return avail < 8 ? -1 : ByteBuffer.wrap(b, off + 4, 4).getInt();
    }

    public static Msg decode(byte[] b, int off, int len) {
        int cls = b[off + 2] & 0xFF;
        int type = b[off + 3] & 0xFF;
        return new Msg(cls, type, java.util.Arrays.copyOfRange(b, off + 8, off + len));
    }

    public static byte[] encode(int cls, int type, byte[] body) {
        ByteBuffer bb = ByteBuffer.allocate(8 + body.length);
        bb.put((byte) 1).put((byte) 0).put((byte) cls).put((byte) type).putInt(8 + body.length).put(body);
        return bb.array();
    }

    /** Builds the acknowledgement for an ASP management message, or null if none is needed. */
    public static byte[] ackFor(Msg m) {
        if (m.msgClass == CLASS_ASPSM) {
            return switch (m.msgType) {
                case ASPUP -> encode(CLASS_ASPSM, ASPUP_ACK, new byte[0]);
                case ASPDN -> encode(CLASS_ASPSM, ASPDN_ACK, new byte[0]);
                case BEAT -> encode(CLASS_ASPSM, BEAT_ACK, m.body);
                default -> null;
            };
        }
        if (m.msgClass == CLASS_ASPTM) {
            return switch (m.msgType) {
                case ASPAC -> encode(CLASS_ASPTM, ASPAC_ACK, m.body);
                case ASPIA -> encode(CLASS_ASPTM, ASPIA_ACK, m.body);
                default -> null;
            };
        }
        return null;
    }

    /** Extracts routing label and SCCP-carried TCAP from a DATA message; null if it carries no SCCP data. */
    public static Data data(Msg m) {
        if (m.msgClass != CLASS_TRANSFER || m.msgType != TYPE_DATA) {
            return null;
        }
        ByteBuffer bb = ByteBuffer.wrap(m.body);
        while (bb.remaining() >= 4) {
            int tag = bb.getShort() & 0xFFFF;
            int len = bb.getShort() & 0xFFFF;
            int valLen = len - 4;
            if (len < 4 || valLen > bb.remaining()) {
                throw new IllegalArgumentException("bad M3UA parameter length " + len);
            }
            if (tag == TAG_PROTOCOL_DATA) {
                if (valLen < 12) {
                    throw new IllegalArgumentException("protocol data too short");
                }
                int opc = bb.getInt();
                int dpc = bb.getInt();
                int si = bb.get() & 0xFF;
                bb.get(); // NI
                bb.get(); // MP
                bb.get(); // SLS
                byte[] sccp = new byte[valLen - 12];
                bb.get(sccp);
                return sccp(opc, dpc, si, sccp);
            }
            bb.position(Math.min(bb.limit(), bb.position() + ((valLen + 3) & ~3)));
        }
        return null;
    }

    static Data sccp(int opc, int dpc, int si, byte[] s) {
        int type = s[0] & 0xFF;
        int called, calling, data, optional = 0, dl, dataStart;
        if (type == SCCP_UDT) {
            called = 2 + (s[2] & 0xFF);
            calling = 3 + (s[3] & 0xFF);
            data = 4 + (s[4] & 0xFF);
            dl = s[data] & 0xFF;
            dataStart = data + 1;
        } else if (type == SCCP_XUDT) {
            called = 3 + (s[3] & 0xFF);
            calling = 4 + (s[4] & 0xFF);
            data = 5 + (s[5] & 0xFF);
            optional = (s[6] & 0xFF) == 0 ? 0 : 6 + (s[6] & 0xFF);
            dl = s[data] & 0xFF;
            dataStart = data + 1;
        } else if (type == SCCP_LUDT) {
            // two-octet pointers and data length, least significant octet first (Q.713 §2.3)
            called = 3 + u16le(s, 3);
            calling = 5 + u16le(s, 5);
            data = 7 + u16le(s, 7);
            int op = u16le(s, 9);
            optional = op == 0 ? 0 : 9 + op;
            dl = u16le(s, data);
            dataStart = data + 2;
        } else {
            return null;
        }
        if (dataStart + dl > s.length) {
            throw new IllegalArgumentException("SCCP data runs past the message");
        }
        Addr cd = addr(s, called);
        Addr cg = addr(s, calling);
        byte[] tcap = java.util.Arrays.copyOfRange(s, dataStart, dataStart + dl);
        return new Data(opc, dpc, si, cg.gt, cg.ssn, cd.gt, cd.ssn, tcap, optional == 0 ? null : segmentation(s, optional));
    }

    private static int u16le(byte[] s, int at) {
        return (s[at] & 0xFF) | (s[at + 1] & 0xFF) << 8;
    }

    /** Walks the optional part for the segmentation parameter; null when the message is not segmented. */
    private static Segment segmentation(byte[] s, int p) {
        while (p < s.length) {
            int name = s[p] & 0xFF;
            if (name == 0) {
                return null;            // end of optional parameters
            }
            if (p + 1 >= s.length) {
                return null;
            }
            int len = s[p + 1] & 0xFF;
            if (p + 2 + len > s.length) {
                throw new IllegalArgumentException("SCCP optional parameter runs past the message");
            }
            if (name == OPT_SEGMENTATION && len == 4) {
                int o = s[p + 2] & 0xFF;
                int ref = (s[p + 3] & 0xFF) << 16 | (s[p + 4] & 0xFF) << 8 | (s[p + 5] & 0xFF);
                return new Segment((o & 0x80) != 0, o & 0x0F, ref);
            }
            p += 2 + len;
        }
        return null;
    }

    private record Addr(String gt, int ssn) {
    }

    private static Addr addr(byte[] s, int at) {
        int len = s[at] & 0xFF;
        int ai = s[at + 1] & 0xFF;
        int p = at + 2;
        if ((ai & 0x01) != 0) {
            p += 2;   // point code
        }
        int ssn = 0;
        if ((ai & 0x02) != 0) {
            ssn = s[p++] & 0xFF;
        }
        int gti = (ai >> 2) & 0x0F;
        String gt = null;
        if (gti == 4) {
            int end = at + 1 + len;
            int encoding = s[p + 1] & 0x0F;   // 1 = BCD odd number of digits, 2 = BCD even
            p += 3;   // translation type, numbering plan/encoding, nature of address
            gt = Tbcd.decode(java.util.Arrays.copyOfRange(s, p, end));
            if (encoding == 1 && gt.length() == 2 * (end - p)) {
                gt = gt.substring(0, gt.length() - 1);   // SCCP fills an odd last digit with 0, not F
            }
        }
        return new Addr(gt, ssn);
    }

    // ----------------------------------------------------------------- encoding (lab)

    /** Wraps TCAP in SCCP UDT (route on GT, GTI 4) inside an M3UA DATA message. */
    public static byte[] dataMessage(int opc, int dpc, String callingGt, int callingSsn, String calledGt, int calledSsn, byte[] tcap) {
        byte[] cd = gtAddress(calledGt, calledSsn);
        byte[] cg = gtAddress(callingGt, callingSsn);
        ByteArrayOutputStream s = new ByteArrayOutputStream();
        s.write(0x09);                        // UDT
        s.write(0x80);                        // class 0, return on error
        s.write(3);                           // pointer to called
        s.write(3 + cd.length - 1 + 1 - 1 + 1 - 1);   // pointer to calling (relative to its own octet)
        s.write(3 + cd.length + cg.length - 2);      // pointer to data (relative to its own octet)
        s.writeBytes(cd);
        s.writeBytes(cg);
        s.write(tcap.length);
        s.writeBytes(tcap);
        byte[] sccp = s.toByteArray();
        // fix pointers precisely: called starts at index 5, calling after called, data after calling
        int calledAt = 5, callingAt = calledAt + cd.length, dataAt = callingAt + cg.length;
        sccp[2] = (byte) (calledAt - 2);
        sccp[3] = (byte) (callingAt - 3);
        sccp[4] = (byte) (dataAt - 4);

        return wrap(opc, dpc, sccp);
    }

    /**
     * Splits TCAP into XUDT segments of at most {@code maxSegment} octets (lab and tests: what an STP sends for
     * a long MAP message such as InsertSubscriberData with many services).
     */
    public static java.util.List<byte[]> segmentedDataMessages(int opc, int dpc, String callingGt, int callingSsn, String calledGt,
                                                             int calledSsn, byte[] tcap, int maxSegment, int localRef) {
        byte[] cd = gtAddress(calledGt, calledSsn);
        byte[] cg = gtAddress(callingGt, callingSsn);
        int n = (tcap.length + maxSegment - 1) / maxSegment;
        if (n > 16) {
            throw new IllegalArgumentException("SCCP allows at most 16 segments");
        }
        java.util.List<byte[]> out = new java.util.ArrayList<>();
        for (int i = 0; i < n; i++) {
            byte[] piece = java.util.Arrays.copyOfRange(tcap, i * maxSegment, Math.min(tcap.length, (i + 1) * maxSegment));
            ByteArrayOutputStream s = new ByteArrayOutputStream();
            int calledAt = 7, callingAt = calledAt + cd.length, dataAt = callingAt + cg.length, optAt = dataAt + 1 + piece.length;
            s.write(SCCP_XUDT);
            s.write(0x81);                    // class 1 (in sequence), return on error
            s.write(15);                      // hop counter
            s.write(calledAt - 3);
            s.write(callingAt - 4);
            s.write(dataAt - 5);
            s.write(optAt - 6);
            s.writeBytes(cd);
            s.writeBytes(cg);
            s.write(piece.length);
            s.writeBytes(piece);
            s.write(OPT_SEGMENTATION);
            s.write(4);
            s.write((i == 0 ? 0x80 : 0) | 0x40 | (n - 1 - i));
            s.write(localRef >> 16 & 0xFF);
            s.write(localRef >> 8 & 0xFF);
            s.write(localRef & 0xFF);
            s.write(0);                       // end of optional parameters
            out.add(wrap(opc, dpc, s.toByteArray()));
        }
        return out;
    }

    private static byte[] wrap(int opc, int dpc, byte[] sccp) {
        int pdLen = 4 + 12 + sccp.length;
        ByteBuffer pd = ByteBuffer.allocate((pdLen + 3) & ~3);
        pd.putShort((short) TAG_PROTOCOL_DATA).putShort((short) pdLen).putInt(opc).putInt(dpc)
                .put((byte) 3).put((byte) 2).put((byte) 0).put((byte) 0).put(sccp);
        return encode(CLASS_TRANSFER, TYPE_DATA, pd.array());
    }

    private static byte[] gtAddress(String gt, int ssn) {
        if (gt == null || gt.isEmpty()) {
            // peer routes on point code + SSN: answer on SSN (the MTP3 label carries the point codes)
            return new byte[]{2, 0x42, (byte) ssn};
        }
        byte[] digits = Tbcd.encode(gt);
        ByteArrayOutputStream a = new ByteArrayOutputStream();
        a.write(0x12);                        // route on GT, GTI 4, SSN present
        a.write(ssn);
        a.write(0x00);                        // translation type
        a.write((digits.length * 2 == gt.length() ? 0x12 : 0x11)); // ISDN plan, BCD even/odd
        a.write(0x04);                        // international
        a.writeBytes(digits);
        byte[] body = a.toByteArray();
        byte[] out = new byte[body.length + 1];
        out[0] = (byte) body.length;
        System.arraycopy(body, 0, out, 1, body.length);
        return out;
    }
}
