package com.devicelens.collector.core;

import com.devicelens.proto.v1.Location;
import com.devicelens.proto.v1.Observation;
import com.devicelens.proto.v1.ObservationContext;
import com.devicelens.proto.v1.ObservationSource;
import com.devicelens.proto.v1.Rat;
import com.devicelens.signalling.diameter.DiameterExtractor;
import com.devicelens.signalling.map.MapOps;

/** Turns codec results into observations. */
public final class Mapping {

    private Mapping() {
    }

    public static Rat rat(String name) {
        if (name == null) {
            return Rat.RAT_UNSPECIFIED;
        }
        return switch (name.toUpperCase()) {
            case "GERAN", "2G", "GSM" -> Rat.GERAN;
            case "UTRAN", "3G", "UMTS" -> Rat.UTRAN;
            case "EUTRAN", "4G", "LTE" -> Rat.EUTRAN;
            case "NR", "5G" -> Rat.NR;
            case "NB_IOT", "NB-IOT" -> Rat.NB_IOT;
            case "LTE_M", "LTE-M" -> Rat.LTE_M;
            case "WLAN", "WIFI" -> Rat.WLAN;
            default -> Rat.RAT_UNSPECIFIED;
        };
    }

    /** IMSI MCC+MNC (2- or 3-digit MNC) compared with the home PLMN list decides roaming for Diameter. */
    public static boolean roaming(String visitedPlmn, String homePlmn) {
        return visitedPlmn != null && !visitedPlmn.isEmpty() && homePlmn != null && !homePlmn.isEmpty() && !visitedPlmn.equals(homePlmn);
    }

    public static Observation.Builder fromDiameter(DiameterExtractor.Extract e, String msisdnFromSession, String homePlmn) {
        ObservationSource src = switch (e.kind()) {
            case S6A_ULR -> ObservationSource.S6A_ULR;
            case S6A_ULA -> ObservationSource.S6A_ULA;
            case S6A_IDR -> ObservationSource.S6A_IDR;
            case S13_ECR -> ObservationSource.S13_ECR;
            case GX_CCR -> ObservationSource.GX_CCR;
            case GY_CCR -> ObservationSource.GY_CCR;
        };
        Observation.Builder o = Observation.newBuilder().setSourceKind(src).setRat(rat(e.rat()))
                .setCheckDigitPresent(e.checkDigit());
        if (e.imsi() != null) {
            o.setImsi(e.imsi());
        }
        String msisdn = e.msisdn() != null ? e.msisdn() : msisdnFromSession;
        if (msisdn != null) {
            o.setMsisdn(msisdn);
        }
        if (e.imei() != null) {
            o.setImeiRaw(e.imei());
        }
        ObservationContext.Builder c = ObservationContext.newBuilder();
        if (e.visitedPlmn() != null) {
            c.setVisitedPlmn(e.visitedPlmn()).setRoaming(roaming(e.visitedPlmn(), homePlmn));
        }
        if (e.apn() != null) {
            c.setApn(e.apn());
        }
        if (e.ueIp() != null) {
            c.setUeIp(e.ueIp());
        }
        if (e.userLocation() != null) {
            c.setLocation(Location.newBuilder().setKind("ULI").setArea(uliArea(e.userLocation())).setCell(e.userLocation()));
        }
        return o.setContext(c);
    }

    public static Observation.Builder fromMap(MapOps.Facts f, String peerGt) {
        ObservationSource src = switch (f.opCode() == null ? -1 : f.opCode()) {
            case MapOps.CHECK_IMEI -> ObservationSource.MAP_CHECK_IMEI;
            case MapOps.UPDATE_LOCATION -> ObservationSource.MAP_UPDATE_LOCATION;
            case MapOps.UPDATE_GPRS_LOCATION -> ObservationSource.MAP_UPDATE_GPRS_LOCATION;
            case MapOps.INSERT_SUBSCRIBER_DATA -> ObservationSource.MAP_INSERT_SUBSCRIBER_DATA;
            case MapOps.SRI_FOR_SM -> ObservationSource.MAP_SRI_SM;
            case MapOps.SEND_ROUTING_INFO -> ObservationSource.MAP_SRI;
            case MapOps.MO_FORWARD_SM -> ObservationSource.MAP_MO_FORWARD_SM;
            case MapOps.MT_FORWARD_SM -> ObservationSource.MAP_MT_FORWARD_SM;
            case MapOps.PROCESS_USSD -> ObservationSource.MAP_USSD;
            case MapOps.PURGE_MS -> ObservationSource.MAP_PURGE_MS;
            default -> ObservationSource.PROBE;
        };
        Observation.Builder o = Observation.newBuilder().setSourceKind(src);
        if (f.imsi() != null) {
            o.setImsi(f.imsi());
        }
        if (f.msisdn() != null) {
            o.setMsisdn(f.msisdn());
        }
        if (f.imei() != null) {
            o.setImeiRaw(f.imei());   // MAP IMEI: 15th digit is a spare, never Luhn-checked
        }
        Rat r = rat(f.rat());
        if (r == Rat.RAT_UNSPECIFIED && src == ObservationSource.MAP_UPDATE_LOCATION) {
            r = Rat.GERAN;   // CS attach: 2G/3G; UTRAN vs GERAN is not distinguishable from UL alone
        }
        return o.setRat(r);
    }

    /**
     * ULI hex → area code for location analytics: the first 5 octets after the type byte, which is the
     * LAI for CGI/SAI/RAI (0/1/2), the TAI for TAI and TAI+ECGI (128/130), and PLMN + eNodeB prefix for an
     * ECGI-only ULI (129): never the cell, so moving between cells of one area is not a location change.
     */
    public static String uliArea(String hex) {
        return hex.length() >= 12 ? hex.substring(2, 12) : hex;
    }
}
