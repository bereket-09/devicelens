package com.devicelens.signalling.diameter;

import com.devicelens.signalling.ber.Tbcd;
import com.devicelens.signalling.diameter.Diameter.Avp;
import com.devicelens.signalling.diameter.Diameter.Message;

import java.nio.charset.StandardCharsets;

/**
 * Pulls the triplet and context out of S6a, S13, Gx and Gy messages (IDENTITY.md sources B and C).
 * Returns null for messages that carry nothing useful (watchdogs, capability exchange, answers we do
 * not use). ULA carries the MSISDN but no IMSI: the caller joins it to its ULR by Session-Id.
 */
public final class DiameterExtractor {

    public enum Kind { S6A_ULR, S6A_ULA, S6A_IDR, S13_ECR, GX_CCR, GY_CCR }

    /** What one Diameter message told us. Any field may be null. */
    public record Extract(Kind kind, String sessionId, String imsi, String msisdn, String imei, boolean checkDigit,
                          String rat, String visitedPlmn, String originHost, String originRealm, String apn,
                          String ueIp, String userLocation, String requestType) {
    }

    private DiameterExtractor() {
    }

    public static Extract extract(Message m) {
        int cmd = m.commandCode();
        int app = m.applicationId();
        String origin = m.str(Diameter.ORIGIN_HOST);
        String realm = m.str(Diameter.ORIGIN_REALM);
        String sid = m.sessionId();
        if (cmd == Diameter.CMD_ULR && m.isRequest()) {
            String[] ti = terminal(m.avp(Diameter.TERMINAL_INFORMATION, Diameter.VENDOR_3GPP));
            return new Extract(Kind.S6A_ULR, sid, m.str(Diameter.USER_NAME), null, ti[0], ti[0] != null && ti[0].length() == 15,
                    rat(m.avp(Diameter.RAT_TYPE, Diameter.VENDOR_3GPP)), plmn(m.avp(Diameter.VISITED_PLMN_ID, Diameter.VENDOR_3GPP)),
                    origin, realm, null, null, null, null);
        }
        if (cmd == Diameter.CMD_ULR && !m.isRequest() || cmd == Diameter.CMD_IDR && m.isRequest()) {
            Avp sub = m.avp(Diameter.SUBSCRIPTION_DATA, Diameter.VENDOR_3GPP);
            Avp ms = sub == null ? null : sub.child(Diameter.MSISDN, Diameter.VENDOR_3GPP);
            String msisdn = ms == null ? null : Tbcd.decode(ms.data());
            String imsi = m.str(Diameter.USER_NAME);
            if (msisdn == null && imsi == null) {
                return null;
            }
            return new Extract(cmd == Diameter.CMD_IDR ? Kind.S6A_IDR : Kind.S6A_ULA, sid, imsi, msisdn, null, false, null, null,
                    origin, realm, null, null, null, null);
        }
        if (cmd == Diameter.CMD_ECR && m.isRequest()) {
            String[] ti = terminal(m.avp(Diameter.TERMINAL_INFORMATION, Diameter.VENDOR_3GPP));
            return new Extract(Kind.S13_ECR, sid, m.str(Diameter.USER_NAME), null, ti[0], ti[0] != null && ti[0].length() == 15,
                    null, null, origin, realm, null, null, null, null);
        }
        if (cmd == Diameter.CMD_CCR && m.isRequest()) {
            String imsi = null, msisdn = null;
            for (Avp s : m.all(Diameter.SUBSCRIPTION_ID, 0)) {
                Avp type = s.child(Diameter.SUBSCRIPTION_ID_TYPE, 0);
                Avp data = s.child(Diameter.SUBSCRIPTION_ID_DATA, 0);
                if (type == null || data == null) {
                    continue;
                }
                long t = type.u32();
                if (t == 0) {
                    msisdn = data.utf8();
                } else if (t == 1) {
                    imsi = data.utf8();
                }
            }
            String imei = null;
            Avp uei = m.avp(Diameter.USER_EQUIPMENT_INFO, 0);
            if (uei != null) {
                Avp v = uei.child(Diameter.UE_INFO_VALUE, 0);
                if (v != null) {
                    imei = ueValue(v.data());
                }
            }
            // Gy carries RAT and location inside Service-Information/PS-Information; Gx at top level.
            Avp ps = null;
            Avp si = m.avp(Diameter.SERVICE_INFORMATION, Diameter.VENDOR_3GPP);
            if (si != null) {
                ps = si.child(Diameter.PS_INFORMATION, Diameter.VENDOR_3GPP);
            }
            Avp ratAvp = ps != null && ps.child(Diameter.RAT_TYPE, Diameter.VENDOR_3GPP) != null
                    ? ps.child(Diameter.RAT_TYPE, Diameter.VENDOR_3GPP) : m.avp(Diameter.RAT_TYPE, Diameter.VENDOR_3GPP);
            Avp uli = ps != null && ps.child(Diameter.USER_LOCATION_INFO, Diameter.VENDOR_3GPP) != null
                    ? ps.child(Diameter.USER_LOCATION_INFO, Diameter.VENDOR_3GPP) : m.avp(Diameter.USER_LOCATION_INFO, Diameter.VENDOR_3GPP);
            Avp apn = ps != null && ps.child(Diameter.CALLED_STATION_ID, 0) != null ? ps.child(Diameter.CALLED_STATION_ID, 0) : m.avp(Diameter.CALLED_STATION_ID);
            Avp ip = m.avp(Diameter.FRAMED_IP);
            Avp rt = m.avp(Diameter.CC_REQUEST_TYPE);
            Avp mccmnc = ps != null ? ps.child(Diameter.SGSN_MCC_MNC, Diameter.VENDOR_3GPP) : m.avp(Diameter.SGSN_MCC_MNC, Diameter.VENDOR_3GPP);
            Kind kind = app == Diameter.APP_GX ? Kind.GX_CCR : Kind.GY_CCR;
            String ipStr = null;
            if (ip != null && ip.data().length == 4) {
                ipStr = (ip.data()[0] & 0xFF) + "." + (ip.data()[1] & 0xFF) + "." + (ip.data()[2] & 0xFF) + "." + (ip.data()[3] & 0xFF);
            }
            return new Extract(kind, sid, imsi, msisdn, imei, false, ratFromAvp(ratAvp),
                    mccmnc == null ? null : mccmnc.utf8(), origin, realm, apn == null ? null : apn.utf8(), ipStr,
                    uli == null ? null : hex(uli.data()), rt == null ? null : switch ((int) rt.u32()) {
                        case 1 -> "INITIAL"; case 2 -> "UPDATE"; case 3 -> "TERMINATE"; case 4 -> "EVENT"; default -> null; });
        }
        return null;
    }

    /** Terminal-Information → {imei15or14, softwareVersion}. IMEI AVP is UTF8String with check digit or spare. */
    static String[] terminal(Avp ti) {
        if (ti == null) {
            return new String[]{null, null};
        }
        Avp i = ti.child(Diameter.IMEI, Diameter.VENDOR_3GPP);
        Avp sv = ti.child(Diameter.SOFTWARE_VERSION, Diameter.VENDOR_3GPP);
        String imei = i == null ? null : i.utf8().replaceAll("\\D", "");
        if (imei != null && sv != null && imei.length() >= 14) {
            imei = imei.substring(0, 14) + sv.utf8().replaceAll("\\D", "");   // IMEISV: body + 2-digit SV
        }
        return new String[]{imei, sv == null ? null : sv.utf8()};
    }

    /** User-Equipment-Info-Value: IMEISV as ASCII digits, or BCD on some PGWs. */
    static String ueValue(byte[] v) {
        boolean ascii = v.length >= 14;
        for (byte b : v) {
            if (b < '0' || b > '9') {
                ascii = false;
                break;
            }
        }
        return ascii ? new String(v, StandardCharsets.US_ASCII) : Tbcd.decode(v);
    }

    static String rat(Avp a) {
        return a == null ? null : ratName(a.u32());
    }

    static String ratFromAvp(Avp a) {
        if (a == null) {
            return null;
        }
        if (a.data().length == 4) {
            return ratName(a.u32());
        }
        // 3GPP-RAT-Type (Gi/Gy, one octet): 1 UTRAN, 2 GERAN, 6 EUTRAN, 10 NR
        return switch (a.data()[0]) {
            case 1 -> "UTRAN"; case 2 -> "GERAN"; case 6 -> "EUTRAN"; case 10 -> "NR"; default -> null; };
    }

    static String ratName(long v) {
        return switch ((int) v) {
            case 1000 -> "UTRAN";
            case 1001 -> "GERAN";
            case 1004 -> "EUTRAN";
            case 1005 -> "NB_IOT";
            case 1009, 1010 -> "NR";
            case 0 -> "WLAN";
            default -> null;
        };
    }

    static String plmn(Avp a) {
        if (a == null || a.data().length != 3) {
            return null;
        }
        byte[] d = a.data();
        String mcc = "" + (d[0] & 0x0F) + ((d[0] >> 4) & 0x0F) + (d[1] & 0x0F);
        int mnc3 = (d[1] >> 4) & 0x0F;
        String mnc = "" + (d[2] & 0x0F) + ((d[2] >> 4) & 0x0F) + (mnc3 == 0xF ? "" : mnc3);
        return mcc + mnc;
    }

    static String hex(byte[] b) {
        StringBuilder sb = new StringBuilder();
        for (byte x : b) {
            sb.append(String.format("%02x", x));
        }
        return sb.toString();
    }
}
