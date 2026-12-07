package com.devicelens.campaigns.channels;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

/**
 * OMA Client Provisioning 1.1: renders an APN / MMS settings profile to WBXML, wraps it in a WSP push
 * (content type application/vnd.wap.connectivity-wbxml, SEC/MAC for NETWPIN or USERPIN) and splits it
 * into binary SMS parts with WDP port addressing (2948) and concatenation UDH.
 *
 * <p>Element and attribute names are written with the generic name/value attributes and inline strings,
 * which every CP 1.1 client must accept, so no vendor token tables are needed.
 */
public final class OmaCp {

    private OmaCp() {
    }

    static final int STR_I = 0x03, END = 0x01;
    static final int TAG_DOC = 0x05, TAG_CHAR = 0x06, TAG_PARM = 0x07;
    static final int ATTR_NAME = 0x05, ATTR_VALUE = 0x06, ATTR_VERSION = 0x45, ATTR_TYPE = 0x50;

    /** WBXML for one profile: NAPDEF (+ optional PXLOGICAL) and, for MMS, an APPLICATION w4. */
    public static byte[] wbxml(Map<String, Object> s, String profileName) {
        Buf b = new Buf();
        b.raw(0x01, 0x0B, 0x6A, 0x00);                  // WBXML 1.1, PROV 1.0 public id, UTF-8, empty string table
        b.raw(TAG_DOC | 0xC0).attr(ATTR_VERSION, "1.0").raw(END);
        String napId = "DL_NAP";
        b.characteristic("NAPDEF", () -> {
            b.parm("NAPID", napId);
            b.parm("BEARER", "GSM-GPRS");
            b.parm("NAME", profileName);
            b.parm("NAP-ADDRESS", str(s.get("apn")));
            b.parm("NAP-ADDRTYPE", "APN");
            if (!str(s.get("username")).isEmpty() || !str(s.get("password")).isEmpty()) {
                b.characteristic("NAPAUTHINFO", () -> {
                    b.parm("AUTHTYPE", str(s.get("authType")).isEmpty() ? "PAP" : str(s.get("authType")));
                    b.parm("AUTHNAME", str(s.get("username")));
                    b.parm("AUTHSECRET", str(s.get("password")));
                });
            }
        });
        String proxy = str(s.get("proxy"));
        if (!proxy.isEmpty()) {
            b.characteristic("PXLOGICAL", () -> {
                b.parm("PROXY-ID", "DL_PROXY");
                b.parm("NAME", profileName + " proxy");
                b.characteristic("PXPHYSICAL", () -> {
                    b.parm("PHYSICAL-PROXY-ID", "DL_PX");
                    b.parm("PXADDR", proxy);
                    b.parm("PXADDRTYPE", "IPV4");
                    b.parm("TO-NAPID", napId);
                    if (!str(s.get("proxyPort")).isEmpty()) {
                        b.characteristic("PORT", () -> b.parm("PORTNBR", str(s.get("proxyPort"))));
                    }
                });
            });
        }
        String mmsc = str(s.get("mmsc"));
        if (!mmsc.isEmpty()) {
            b.characteristic("APPLICATION", () -> {
                b.parm("APPID", "w4");
                b.parm("NAME", profileName + " MMS");
                b.parm("TO-NAPID", napId);
                if (!proxy.isEmpty()) {
                    b.parm("TO-PROXY", "DL_PROXY");
                }
                b.parm("ADDR", mmsc);
            });
        }
        b.raw(END);
        return b.out.toByteArray();
    }

    /** WSP push PDU with SEC and MAC parameters (NETWPIN: HMAC-SHA1 keyed by the IMSI in EF_IMSI form). */
    public static byte[] wspPush(byte[] wbxml, String pinMode, String imsi, String userPin) throws Exception {
        ByteArrayOutputStream ct = new ByteArrayOutputStream();
        ct.write(0xB6);                                   // application/vnd.wap.connectivity-wbxml
        if (!"NONE".equals(pinMode)) {
            byte[] key = "USERPIN".equals(pinMode) ? userPin.getBytes(StandardCharsets.US_ASCII) : imsiKey(imsi);
            Mac mac = Mac.getInstance("HmacSHA1");
            mac.init(new SecretKeySpec(key, "HmacSHA1"));
            String hex = HexFormat.of().withUpperCase().formatHex(mac.doFinal(wbxml));
            ct.write(0x91);                               // SEC
            ct.write("USERPIN".equals(pinMode) ? 0x81 : 0x80);
            ct.write(0x92);                               // MAC
            ct.writeBytes(hex.getBytes(StandardCharsets.US_ASCII));
            ct.write(0x00);
        }
        byte[] c = ct.toByteArray();
        ByteArrayOutputStream h = new ByteArrayOutputStream();
        if (c.length == 1) {
            h.write(c[0]);
        } else {
            if (c.length <= 30) {
                h.write(c.length);
            } else {
                h.write(0x1F);
                h.writeBytes(uintvar(c.length));
            }
            h.writeBytes(c);
        }
        byte[] headers = h.toByteArray();
        ByteArrayOutputStream p = new ByteArrayOutputStream();
        p.write(0x01);                                    // transaction id
        p.write(0x06);                                    // push
        p.writeBytes(uintvar(headers.length));
        p.writeBytes(headers);
        p.writeBytes(wbxml);
        return p.toByteArray();
    }

    /** Binary SMS parts (UDH: WDP ports 2948←9200, plus concatenation when needed). */
    public static List<byte[]> smsParts(byte[] push, int ref) {
        int max = 140 - 7;                                // UDH with ports only: 7 octets
        List<byte[]> out = new ArrayList<>();
        if (push.length <= max) {
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            o.writeBytes(new byte[]{0x06, 0x05, 0x04, 0x0B, (byte) 0x84, 0x23, (byte) 0xF0});
            o.writeBytes(push);
            out.add(o.toByteArray());
            return out;
        }
        int chunk = 140 - 12;
        int total = (push.length + chunk - 1) / chunk;
        for (int i = 0; i < total; i++) {
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            o.writeBytes(new byte[]{0x0B, 0x05, 0x04, 0x0B, (byte) 0x84, 0x23, (byte) 0xF0, 0x00, 0x03, (byte) ref, (byte) total, (byte) (i + 1)});
            o.write(push, i * chunk, Math.min(chunk, push.length - i * chunk));
            out.add(o.toByteArray());
        }
        return out;
    }

    /** IMSI in EF_IMSI semi-octet form: first nibble 9 (odd length) or 1 (even), digits swapped per octet. */
    static byte[] imsiKey(String imsi) {
        String d = (imsi.length() % 2 == 1 ? "9" : "1") + imsi;
        if (d.length() % 2 == 1) {
            d += "F";
        }
        byte[] k = new byte[d.length() / 2];
        for (int i = 0; i < k.length; i++) {
            int lo = Character.digit(d.charAt(2 * i), 16), hi = Character.digit(d.charAt(2 * i + 1), 16);
            k[i] = (byte) ((hi << 4) | lo);
        }
        return k;
    }

    static byte[] uintvar(int v) {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        int[] parts = new int[5];
        int n = 0;
        do {
            parts[n++] = v & 0x7F;
            v >>>= 7;
        } while (v > 0);
        for (int i = n - 1; i >= 0; i--) {
            o.write(parts[i] | (i > 0 ? 0x80 : 0));
        }
        return o.toByteArray();
    }

    static String str(Object o) {
        return o == null ? "" : String.valueOf(o);
    }

    static final class Buf {
        final ByteArrayOutputStream out = new ByteArrayOutputStream();

        Buf raw(int... bs) {
            for (int b : bs) {
                out.write(b);
            }
            return this;
        }

        Buf attr(int token, String value) {
            out.write(token);
            out.write(STR_I);
            out.writeBytes(value.getBytes(StandardCharsets.UTF_8));
            out.write(0);
            return this;
        }

        void parm(String name, String value) {
            raw(TAG_PARM | 0x80).attr(ATTR_NAME, name).attr(ATTR_VALUE, value).raw(END);
        }

        void characteristic(String type, Runnable body) {
            raw(TAG_CHAR | 0xC0).attr(ATTR_TYPE, type).raw(END);
            body.run();
            raw(END);
        }
    }
}
