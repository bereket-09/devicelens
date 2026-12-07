package com.devicelens.signalling.smpp;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * SMPP 3.4 PDUs used by the Campaign Engine and the lab SMSC simulator: bind, submit_sm, deliver_sm
 * (delivery receipts and MO), enquire_link, unbind, generic_nack. Text encoding picks the GSM 7-bit
 * default alphabet when possible (data_coding 0) and UCS-2 otherwise (data_coding 8); long messages
 * are split with an 8-bit concatenation UDH.
 */
public final class Smpp {

    public static final int BIND_RECEIVER = 0x00000001, BIND_TRANSMITTER = 0x00000002, SUBMIT_SM = 0x00000004, DELIVER_SM = 0x00000005,
            UNBIND = 0x00000006, BIND_TRANSCEIVER = 0x00000009, ENQUIRE_LINK = 0x00000015, GENERIC_NACK = 0x80000000, RESP = 0x80000000;
    public static final int ESME_ROK = 0, ESME_RINVMSGLEN = 1, ESME_RINVCMDID = 3, ESME_RBINDFAIL = 0x0D, ESME_RTHROTTLED = 0x58, ESME_RSYSERR = 8;

    /** One PDU. Body is the raw mandatory+optional parameters. */
    public record Pdu(int commandId, int status, int sequence, byte[] body) {
        public boolean isResp() {
            return (commandId & RESP) != 0;
        }
    }

    /** submit_sm / deliver_sm fields we use. */
    public record Sm(String serviceType, int srcTon, int srcNpi, String source, int dstTon, int dstNpi, String destination, int esmClass,
                     int protocolId, int priority, int registeredDelivery, int dataCoding, byte[] shortMessage, Map<Integer, byte[]> tlvs) {
    }

    private Smpp() {
    }

    public static int frameLength(byte[] b, int off) {
        return ByteBuffer.wrap(b, off, 4).getInt();
    }

    public static byte[] encode(int commandId, int status, int seq, byte[] body) {
        ByteBuffer bb = ByteBuffer.allocate(16 + body.length);
        bb.putInt(16 + body.length).putInt(commandId).putInt(status).putInt(seq).put(body);
        return bb.array();
    }

    public static Pdu decode(byte[] b) {
        ByteBuffer bb = ByteBuffer.wrap(b);
        int len = bb.getInt();
        int id = bb.getInt();
        int st = bb.getInt();
        int seq = bb.getInt();
        byte[] body = new byte[len - 16];
        bb.get(body);
        return new Pdu(id, st, seq, body);
    }

    // ---------------------------------------------------------------------------------------- bind

    public static byte[] bind(int commandId, int seq, String systemId, String password, String systemType) {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        cstr(o, systemId);
        cstr(o, password);
        cstr(o, systemType);
        o.write(0x34);   // interface version 3.4
        o.write(0);
        o.write(0);
        cstr(o, "");
        return encode(commandId, 0, seq, o.toByteArray());
    }

    /** bind body → [systemId, password, systemType]. */
    public static String[] bindFields(byte[] body) {
        int[] p = {0};
        return new String[]{readC(body, p), readC(body, p), readC(body, p)};
    }

    public static byte[] bindResp(int commandId, int status, int seq, String systemId) {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        cstr(o, systemId);
        return encode(commandId | RESP, status, seq, o.toByteArray());
    }

    // ------------------------------------------------------------------------------------- submit

    public static byte[] sm(int commandId, int seq, Sm s) {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        cstr(o, s.serviceType());
        o.write(s.srcTon());
        o.write(s.srcNpi());
        cstr(o, s.source());
        o.write(s.dstTon());
        o.write(s.dstNpi());
        cstr(o, s.destination());
        o.write(s.esmClass());
        o.write(s.protocolId());
        o.write(s.priority());
        cstr(o, "");   // schedule_delivery_time
        cstr(o, "");   // validity_period
        o.write(s.registeredDelivery());
        o.write(0);    // replace_if_present
        o.write(s.dataCoding());
        o.write(0);    // sm_default_msg_id
        o.write(s.shortMessage().length);
        o.writeBytes(s.shortMessage());
        if (s.tlvs() != null) {
            s.tlvs().forEach((tag, v) -> {
                o.write(tag >> 8);
                o.write(tag);
                o.write(v.length >> 8);
                o.write(v.length);
                o.writeBytes(v);
            });
        }
        return encode(commandId, 0, seq, o.toByteArray());
    }

    public static Sm parseSm(byte[] body) {
        int[] p = {0};
        String st = readC(body, p);
        int sTon = body[p[0]++] & 0xFF, sNpi = body[p[0]++] & 0xFF;
        String src = readC(body, p);
        int dTon = body[p[0]++] & 0xFF, dNpi = body[p[0]++] & 0xFF;
        String dst = readC(body, p);
        int esm = body[p[0]++] & 0xFF, pid = body[p[0]++] & 0xFF, prio = body[p[0]++] & 0xFF;
        readC(body, p);
        readC(body, p);
        int reg = body[p[0]++] & 0xFF;
        p[0]++;
        int dc = body[p[0]++] & 0xFF;
        p[0]++;
        int len = body[p[0]++] & 0xFF;
        byte[] msg = new byte[len];
        System.arraycopy(body, p[0], msg, 0, len);
        p[0] += len;
        Map<Integer, byte[]> tlvs = new LinkedHashMap<>();
        while (p[0] + 4 <= body.length) {
            int tag = ((body[p[0]] & 0xFF) << 8) | (body[p[0] + 1] & 0xFF);
            int l = ((body[p[0] + 2] & 0xFF) << 8) | (body[p[0] + 3] & 0xFF);
            byte[] v = new byte[l];
            System.arraycopy(body, p[0] + 4, v, 0, l);
            tlvs.put(tag, v);
            p[0] += 4 + l;
        }
        return new Sm(st, sTon, sNpi, src, dTon, dNpi, dst, esm, pid, prio, reg, dc, msg, tlvs);
    }

    public static byte[] submitResp(int status, int seq, String messageId) {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        cstr(o, messageId == null ? "" : messageId);
        return encode(SUBMIT_SM | RESP, status, seq, o.toByteArray());
    }

    public static String messageId(byte[] respBody) {
        int[] p = {0};
        return respBody.length == 0 ? "" : readC(respBody, p);
    }

    /** Delivery receipt text (SMPP 3.4 Appendix B). */
    public static String receipt(String id, String stat, String err, String text) {
        String now = java.time.format.DateTimeFormatter.ofPattern("yyMMddHHmm").format(java.time.LocalDateTime.now());
        return "id:" + id + " sub:001 dlvrd:" + ("DELIVRD".equals(stat) ? "001" : "000") + " submit date:" + now + " done date:" + now
                + " stat:" + stat + " err:" + err + " text:" + (text.length() > 20 ? text.substring(0, 20) : text);
    }

    /** Parses "id:... stat:..." receipts → map of keys. */
    public static Map<String, String> parseReceipt(String text) {
        Map<String, String> m = new LinkedHashMap<>();
        for (String k : List.of("id", "sub", "dlvrd", "stat", "err")) {
            int i = text.indexOf(k + ":");
            if (i >= 0) {
                int e = text.indexOf(' ', i);
                m.put(k, text.substring(i + k.length() + 1, e < 0 ? text.length() : e));
            }
        }
        return m;
    }

    // ------------------------------------------------------------------------------------ encoding

    private static final String GSM7 = "@£$¥èéùìòÇ\nØø\rÅåΔ_ΦΓΛΩΠΨΣΘΞ\u001bÆæßÉ !\"#¤%&'()*+,-./0123456789:;<=>?"
            + "¡ABCDEFGHIJKLMNOPQRSTUVWXYZÄÖÑÜ§¿abcdefghijklmnopqrstuvwxyzäöñüà";
    private static final String GSM7_EXT = "^{}\\[~]|€";

    public static boolean isGsm7(String s) {
        for (char c : s.toCharArray()) {
            if (GSM7.indexOf(c) < 0 && GSM7_EXT.indexOf(c) < 0) {
                return false;
            }
        }
        return true;
    }

    /** Unpacked GSM 7-bit septets, one per octet (what SMSCs expect with data_coding 0). */
    public static byte[] gsm7(String s) {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        for (char c : s.toCharArray()) {
            int i = GSM7.indexOf(c);
            if (i >= 0) {
                o.write(i);
            } else {
                o.write(0x1B);
                o.write(switch (c) {
                    case '^' -> 0x14;
                    case '{' -> 0x28;
                    case '}' -> 0x29;
                    case '\\' -> 0x2F;
                    case '[' -> 0x3C;
                    case '~' -> 0x3D;
                    case ']' -> 0x3E;
                    case '|' -> 0x40;
                    default -> 0x65;   // €
                });
            }
        }
        return o.toByteArray();
    }

    public static String decodeGsm7(byte[] b) {
        StringBuilder s = new StringBuilder();
        for (int i = 0; i < b.length; i++) {
            int v = b[i] & 0x7F;
            if (v == 0x1B && i + 1 < b.length) {
                int e = b[++i] & 0x7F;
                s.append(switch (e) {
                    case 0x14 -> '^';
                    case 0x28 -> '{';
                    case 0x29 -> '}';
                    case 0x2F -> '\\';
                    case 0x3C -> '[';
                    case 0x3D -> '~';
                    case 0x3E -> ']';
                    case 0x40 -> '|';
                    default -> '€';
                });
            } else {
                s.append(GSM7.charAt(v));
            }
        }
        return s.toString();
    }

    /** One SMS part ready for submit_sm: data coding, esm_class and payload (with UDH when split). */
    public record Part(int dataCoding, int esmClass, byte[] payload) {
    }

    /** Splits text into parts: 160/153 septets in GSM 7-bit, 70/67 characters in UCS-2. */
    public static List<Part> parts(String text, int ref) {
        boolean gsm = isGsm7(text);
        byte[] all = gsm ? gsm7(text) : text.getBytes(StandardCharsets.UTF_16BE);
        int single = gsm ? 160 : 140, multi = gsm ? 153 : 134;
        List<Part> out = new ArrayList<>();
        int dc = gsm ? 0 : 8;
        if (all.length <= single) {
            out.add(new Part(dc, 0, all));
            return out;
        }
        List<byte[]> chunks = new ArrayList<>();
        for (int i = 0; i < all.length; ) {
            int end = Math.min(all.length, i + multi);
            if (gsm && end < all.length && all[end - 1] == 0x1B) {
                end--;   // never split an escape sequence
            }
            if (!gsm && (end - i) % 2 == 1) {
                end--;
            }
            byte[] c = new byte[end - i];
            System.arraycopy(all, i, c, 0, c.length);
            chunks.add(c);
            i = end;
        }
        for (int n = 0; n < chunks.size(); n++) {
            byte[] c = chunks.get(n);
            byte[] p = new byte[6 + c.length];
            p[0] = 5;
            p[1] = 0;
            p[2] = 3;
            p[3] = (byte) ref;
            p[4] = (byte) chunks.size();
            p[5] = (byte) (n + 1);
            System.arraycopy(c, 0, p, 6, c.length);
            out.add(new Part(dc, 0x40, p));
        }
        return out;
    }

    // ------------------------------------------------------------------------------------ helpers

    static void cstr(ByteArrayOutputStream o, String s) {
        if (s != null) {
            o.writeBytes(s.getBytes(StandardCharsets.ISO_8859_1));
        }
        o.write(0);
    }

    static String readC(byte[] b, int[] p) {
        int s = p[0];
        while (p[0] < b.length && b[p[0]] != 0) {
            p[0]++;
        }
        String v = new String(b, s, p[0] - s, StandardCharsets.ISO_8859_1);
        p[0]++;
        return v;
    }
}
