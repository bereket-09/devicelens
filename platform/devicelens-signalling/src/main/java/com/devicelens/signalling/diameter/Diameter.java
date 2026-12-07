package com.devicelens.signalling.diameter;

import java.io.ByteArrayOutputStream;
import java.net.InetAddress;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Diameter (RFC 6733) message and AVP codec, enough for S6a, S13, Gx, Gy and base peer messages.
 * Grouped AVPs are decoded lazily through {@link Avp#children()}.
 */
public final class Diameter {

    public static final int VENDOR_3GPP = 10415;
    // Applications
    public static final int APP_BASE = 0, APP_CREDIT_CONTROL = 4, APP_S6A = 16777251, APP_S13 = 16777252, APP_GX = 16777238;
    // Commands
    public static final int CMD_CER = 257, CMD_DWR = 280, CMD_DPR = 282, CMD_CCR = 272, CMD_ULR = 316, CMD_IDR = 319, CMD_ECR = 324;
    // Base AVPs
    public static final int SESSION_ID = 263, ORIGIN_HOST = 264, ORIGIN_REALM = 296, DEST_HOST = 293, DEST_REALM = 283,
            USER_NAME = 1, RESULT_CODE = 268, AUTH_APP_ID = 258, VENDOR_ID = 266, PRODUCT_NAME = 269, HOST_IP = 257,
            ORIGIN_STATE_ID = 278, AUTH_SESSION_STATE = 277, CALLED_STATION_ID = 30, FRAMED_IP = 8, CC_REQUEST_TYPE = 416,
            CC_REQUEST_NUMBER = 415, SUBSCRIPTION_ID = 443, SUBSCRIPTION_ID_TYPE = 450, SUBSCRIPTION_ID_DATA = 444,
            USER_EQUIPMENT_INFO = 458, UE_INFO_TYPE = 459, UE_INFO_VALUE = 460, SERVICE_CONTEXT_ID = 461;
    // 3GPP AVPs (vendor 10415)
    public static final int TERMINAL_INFORMATION = 1401, IMEI = 1402, SOFTWARE_VERSION = 1403, VISITED_PLMN_ID = 1407,
            RAT_TYPE = 1032, SUBSCRIPTION_DATA = 1400, MSISDN = 701, ULR_FLAGS = 1405, USER_LOCATION_INFO = 22,
            SGSN_MCC_MNC = 18, SERVICE_INFORMATION = 873, PS_INFORMATION = 874, EQUIPMENT_STATUS = 1445, IMEISV_3GPP = 20;

    private Diameter() {
    }

    /** One AVP. {@code data} is the raw payload without padding. */
    public record Avp(int code, boolean vendorFlag, boolean mandatory, int vendorId, byte[] data) {

        public List<Avp> children() {
            return parseAvps(data, 0, data.length);
        }

        public Avp child(int code, int vendor) {
            for (Avp a : children()) {
                if (a.code == code && a.vendorId == vendor) {
                    return a;
                }
            }
            return null;
        }

        public String utf8() {
            return new String(data, StandardCharsets.UTF_8);
        }

        public long u32() {
            return ByteBuffer.wrap(data, 0, 4).getInt() & 0xFFFFFFFFL;
        }

        public String address() {
            if (data.length >= 6 && data[0] == 0 && data[1] == 1) {
                return ip(data, 2, 4);
            }
            if (data.length >= 18 && data[0] == 0 && data[1] == 2) {
                return ip(data, 2, 16);
            }
            return "";
        }
    }

    /** One message. */
    public record Message(int flags, int commandCode, int applicationId, int hopByHop, int endToEnd, List<Avp> avps) {

        public boolean isRequest() {
            return (flags & 0x80) != 0;
        }

        public Avp avp(int code) {
            return avp(code, 0);
        }

        public Avp avp(int code, int vendor) {
            for (Avp a : avps) {
                if (a.code == code && a.vendorId == vendor) {
                    return a;
                }
            }
            return null;
        }

        public List<Avp> all(int code, int vendor) {
            List<Avp> out = new ArrayList<>();
            for (Avp a : avps) {
                if (a.code == code && a.vendorId == vendor) {
                    out.add(a);
                }
            }
            return out;
        }

        public String str(int code) {
            Avp a = avp(code);
            return a == null ? null : a.utf8();
        }

        public String sessionId() {
            return str(SESSION_ID);
        }
    }

    /** Length of the message at {@code off}, or -1 if fewer than 4 bytes are available. */
    public static int frameLength(byte[] buf, int off, int available) {
        if (available < 4) {
            return -1;
        }
        return ((buf[off + 1] & 0xFF) << 16) | ((buf[off + 2] & 0xFF) << 8) | (buf[off + 3] & 0xFF);
    }

    public static Message decode(byte[] buf) {
        return decode(buf, 0, buf.length);
    }

    public static Message decode(byte[] buf, int off, int len) {
        if (len < 20 || (buf[off] & 0xFF) != 1) {
            throw new IllegalArgumentException("not a Diameter v1 message");
        }
        int msgLen = frameLength(buf, off, len);
        if (msgLen > len) {
            throw new IllegalArgumentException("truncated Diameter message");
        }
        ByteBuffer b = ByteBuffer.wrap(buf, off, msgLen);
        b.get();
        b.position(b.position() + 3);
        int flagsCmd = b.getInt();
        int flags = flagsCmd >>> 24;
        int cmd = flagsCmd & 0xFFFFFF;
        int app = b.getInt();
        int hbh = b.getInt();
        int e2e = b.getInt();
        return new Message(flags, cmd, app, hbh, e2e, parseAvps(buf, off + 20, off + msgLen));
    }

    static List<Avp> parseAvps(byte[] buf, int from, int to) {
        List<Avp> out = new ArrayList<>();
        int p = from;
        while (p + 8 <= to) {
            int code = ((buf[p] & 0xFF) << 24) | ((buf[p + 1] & 0xFF) << 16) | ((buf[p + 2] & 0xFF) << 8) | (buf[p + 3] & 0xFF);
            int flags = buf[p + 4] & 0xFF;
            int len = ((buf[p + 5] & 0xFF) << 16) | ((buf[p + 6] & 0xFF) << 8) | (buf[p + 7] & 0xFF);
            boolean v = (flags & 0x80) != 0;
            int hdr = v ? 12 : 8;
            if (len < hdr || p + len > to) {
                break;
            }
            int vendor = v ? ((buf[p + 8] & 0xFF) << 24) | ((buf[p + 9] & 0xFF) << 16) | ((buf[p + 10] & 0xFF) << 8) | (buf[p + 11] & 0xFF) : 0;
            byte[] data = java.util.Arrays.copyOfRange(buf, p + hdr, p + len);
            out.add(new Avp(code, v, (flags & 0x40) != 0, vendor, data));
            p += (len + 3) & ~3;
        }
        return out;
    }

    // ------------------------------------------------------------------- encoding

    public static final class Builder {
        private final int flags, cmd, app, hbh, e2e;
        private final ByteArrayOutputStream avps = new ByteArrayOutputStream();

        public Builder(boolean request, int cmd, int app, int hbh, int e2e) {
            this.flags = request ? 0x80 : 0x00;
            this.cmd = cmd;
            this.app = app;
            this.hbh = hbh;
            this.e2e = e2e;
        }

        public Builder add(byte[] avp) {
            avps.writeBytes(avp);
            return this;
        }

        public byte[] build() {
            byte[] body = avps.toByteArray();
            int len = 20 + body.length;
            ByteBuffer b = ByteBuffer.allocate(len);
            b.putInt((1 << 24) | len);
            b.putInt((flags << 24) | cmd);
            b.putInt(app).putInt(hbh).putInt(e2e).put(body);
            return b.array();
        }
    }

    public static byte[] avp(int code, int vendor, boolean mandatory, byte[] data) {
        boolean v = vendor != 0;
        int hdr = v ? 12 : 8;
        int len = hdr + data.length;
        int padded = (len + 3) & ~3;
        ByteBuffer b = ByteBuffer.allocate(padded);
        b.putInt(code);
        b.putInt(((v ? 0x80 : 0) | (mandatory ? 0x40 : 0)) << 24 | len);
        if (v) {
            b.putInt(vendor);
        }
        b.put(data);
        return b.array();
    }

    public static byte[] utf8(int code, int vendor, String s) {
        return avp(code, vendor, true, s.getBytes(StandardCharsets.UTF_8));
    }

    public static byte[] u32(int code, int vendor, long v) {
        return avp(code, vendor, true, ByteBuffer.allocate(4).putInt((int) v).array());
    }

    public static byte[] grouped(int code, int vendor, byte[]... children) {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        for (byte[] c : children) {
            o.writeBytes(c);
        }
        return avp(code, vendor, true, o.toByteArray());
    }

    public static byte[] ipv4(int code, String dotted) {
        try {
            byte[] a = InetAddress.getByName(dotted).getAddress();
            byte[] d = new byte[2 + a.length];
            d[1] = (byte) (a.length == 4 ? 1 : 2);
            System.arraycopy(a, 0, d, 2, a.length);
            return avp(code, 0, true, d);
        } catch (Exception e) {
            throw new IllegalArgumentException(e);
        }
    }

    private static String ip(byte[] d, int off, int n) {
        try {
            return InetAddress.getByAddress(java.util.Arrays.copyOfRange(d, off, off + n)).getHostAddress();
        } catch (Exception e) {
            return "";
        }
    }
}
