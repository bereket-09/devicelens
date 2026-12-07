package com.devicelens.signalling.diameter;

import com.devicelens.signalling.ber.Tbcd;

import java.nio.charset.StandardCharsets;

import static com.devicelens.signalling.diameter.Diameter.*;

/** Ready-made messages for the lab generator, the EIR Gateway (S13 answers) and base peer handling. */
public final class DiameterMessages {

    private DiameterMessages() {
    }

    public static byte[] ulr(int hbh, String session, String originHost, String realm, String imsi, String imei14, String sv,
                             int ratType, String visitedPlmnHex) {
        Builder b = new Builder(true, CMD_ULR, APP_S6A, hbh, hbh)
                .add(utf8(SESSION_ID, 0, session)).add(u32(AUTH_SESSION_STATE, 0, 1))
                .add(utf8(ORIGIN_HOST, 0, originHost)).add(utf8(ORIGIN_REALM, 0, realm)).add(utf8(DEST_REALM, 0, realm))
                .add(utf8(USER_NAME, 0, imsi)).add(u32(RAT_TYPE, VENDOR_3GPP, ratType)).add(u32(ULR_FLAGS, VENDOR_3GPP, 0x22))
                .add(avp(VISITED_PLMN_ID, VENDOR_3GPP, true, hexBytes(visitedPlmnHex)));
        if (imei14 != null) {
            b.add(grouped(TERMINAL_INFORMATION, VENDOR_3GPP, utf8(IMEI, VENDOR_3GPP, imei14),
                    utf8(SOFTWARE_VERSION, VENDOR_3GPP, sv == null ? "01" : sv)));
        }
        return b.build();
    }

    public static byte[] ula(int hbh, String session, String originHost, String realm, String msisdn) {
        return new Builder(false, CMD_ULR, APP_S6A, hbh, hbh)
                .add(utf8(SESSION_ID, 0, session)).add(u32(RESULT_CODE, 0, 2001))
                .add(utf8(ORIGIN_HOST, 0, originHost)).add(utf8(ORIGIN_REALM, 0, realm))
                .add(grouped(SUBSCRIPTION_DATA, VENDOR_3GPP, avp(MSISDN, VENDOR_3GPP, true, Tbcd.encode(msisdn))))
                .build();
    }

    public static byte[] ecr(int hbh, String session, String originHost, String realm, String imsi, String imei14, String sv) {
        return new Builder(true, CMD_ECR, APP_S13, hbh, hbh)
                .add(utf8(SESSION_ID, 0, session)).add(u32(AUTH_SESSION_STATE, 0, 1))
                .add(utf8(ORIGIN_HOST, 0, originHost)).add(utf8(ORIGIN_REALM, 0, realm)).add(utf8(DEST_REALM, 0, realm))
                .add(utf8(USER_NAME, 0, imsi))
                .add(grouped(TERMINAL_INFORMATION, VENDOR_3GPP, utf8(IMEI, VENDOR_3GPP, imei14), utf8(SOFTWARE_VERSION, VENDOR_3GPP, sv)))
                .build();
    }

    /** ECA with Equipment-Status: 0 whitelisted, 1 blacklisted, 2 greylisted. */
    public static byte[] eca(Diameter.Message ecr, String originHost, String realm, int equipmentStatus) {
        return new Builder(false, CMD_ECR, APP_S13, ecr.hopByHop(), ecr.endToEnd())
                .add(utf8(SESSION_ID, 0, ecr.sessionId() == null ? "" : ecr.sessionId())).add(u32(RESULT_CODE, 0, 2001))
                .add(u32(AUTH_SESSION_STATE, 0, 1)).add(utf8(ORIGIN_HOST, 0, originHost)).add(utf8(ORIGIN_REALM, 0, realm))
                .add(u32(EQUIPMENT_STATUS, VENDOR_3GPP, equipmentStatus))
                .build();
    }

    /** Gy CCR (Initial/Update) with Subscription-Id (E.164 + IMSI), User-Equipment-Info (IMEISV) and PS-Information. */
    public static byte[] gyCcr(int hbh, String session, String originHost, String realm, int requestType, int requestNumber,
                               String msisdn, String imsi, String imeisv16, String apn, String ueIp, byte rat3gpp, String sgsnMccMnc, String uliHex) {
        Builder b = new Builder(true, CMD_CCR, APP_CREDIT_CONTROL, hbh, hbh)
                .add(utf8(SESSION_ID, 0, session)).add(utf8(ORIGIN_HOST, 0, originHost)).add(utf8(ORIGIN_REALM, 0, realm))
                .add(utf8(DEST_REALM, 0, realm)).add(u32(AUTH_APP_ID, 0, APP_CREDIT_CONTROL))
                .add(utf8(SERVICE_CONTEXT_ID, 0, "32251@3gpp.org"))
                .add(u32(CC_REQUEST_TYPE, 0, requestType)).add(u32(CC_REQUEST_NUMBER, 0, requestNumber))
                .add(grouped(SUBSCRIPTION_ID, 0, u32(SUBSCRIPTION_ID_TYPE, 0, 0), utf8(SUBSCRIPTION_ID_DATA, 0, msisdn)))
                .add(grouped(SUBSCRIPTION_ID, 0, u32(SUBSCRIPTION_ID_TYPE, 0, 1), utf8(SUBSCRIPTION_ID_DATA, 0, imsi)));
        if (imeisv16 != null) {
            b.add(grouped(USER_EQUIPMENT_INFO, 0, u32(UE_INFO_TYPE, 0, 0),
                    avp(UE_INFO_VALUE, 0, false, imeisv16.getBytes(StandardCharsets.US_ASCII))));
        }
        if (ueIp != null) {
            b.add(ipv4Raw(FRAMED_IP, ueIp));
        }
        b.add(grouped(SERVICE_INFORMATION, VENDOR_3GPP, grouped(PS_INFORMATION, VENDOR_3GPP,
                utf8(CALLED_STATION_ID, 0, apn), avp(RAT_TYPE, VENDOR_3GPP, false, new byte[]{rat3gpp}),
                utf8(SGSN_MCC_MNC, VENDOR_3GPP, sgsnMccMnc),
                avp(USER_LOCATION_INFO, VENDOR_3GPP, false, hexBytes(uliHex)))));
        return b.build();
    }

    // Base protocol (EIR Gateway and mirror peers)
    public static byte[] answerWith(Diameter.Message req, String originHost, String realm, byte[]... extra) {
        Builder b = new Builder(false, req.commandCode(), req.applicationId(), req.hopByHop(), req.endToEnd())
                .add(u32(RESULT_CODE, 0, 2001)).add(utf8(ORIGIN_HOST, 0, originHost)).add(utf8(ORIGIN_REALM, 0, realm));
        for (byte[] e : extra) {
            b.add(e);
        }
        return b.build();
    }

    public static byte[] cer(int hbh, String host, String realm, String ip, long... apps) {
        Builder b = new Builder(true, CMD_CER, APP_BASE, hbh, hbh).add(utf8(ORIGIN_HOST, 0, host)).add(utf8(ORIGIN_REALM, 0, realm))
                .add(ipv4(HOST_IP, ip)).add(u32(VENDOR_ID, 0, VENDOR_3GPP)).add(utf8(PRODUCT_NAME, 0, "DeviceLens"));
        for (long a : apps) {
            b.add(u32(AUTH_APP_ID, 0, a));
        }
        return b.build();
    }

    private static byte[] ipv4Raw(int code, String dotted) {
        String[] p = dotted.split("\\.");
        return avp(code, 0, true, new byte[]{(byte) Integer.parseInt(p[0]), (byte) Integer.parseInt(p[1]),
                (byte) Integer.parseInt(p[2]), (byte) Integer.parseInt(p[3])});
    }

    static byte[] hexBytes(String hex) {
        byte[] out = new byte[hex.length() / 2];
        for (int i = 0; i < out.length; i++) {
            out[i] = (byte) Integer.parseInt(hex.substring(2 * i, 2 * i + 2), 16);
        }
        return out;
    }
}
