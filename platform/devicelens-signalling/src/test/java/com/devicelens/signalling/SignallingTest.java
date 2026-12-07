package com.devicelens.signalling;

import static org.assertj.core.api.Assertions.assertThat;

import com.devicelens.signalling.diameter.Diameter;
import com.devicelens.signalling.diameter.DiameterExtractor;
import com.devicelens.signalling.diameter.DiameterMessages;
import com.devicelens.signalling.m3ua.M3ua;
import com.devicelens.signalling.map.DialogCorrelator;
import com.devicelens.signalling.map.MapOps;
import com.devicelens.signalling.map.Tcap;
import org.junit.jupiter.api.Test;

import java.util.List;

class SignallingTest {

    static final String IMSI = "001010000042117";
    static final String MSISDN = "999911042117";
    static final String IMEI14 = "35947319412276";

    @Test
    void s6aUlrAndUlaGiveImsiImeiAndMsisdn() {
        byte[] ulr = DiameterMessages.ulr(7, "mme1;1;1", "mme1.epc.lab", "epc.lab", IMSI, IMEI14, "07", 1004, "00f110");
        DiameterExtractor.Extract e = DiameterExtractor.extract(Diameter.decode(ulr));
        assertThat(e.kind()).isEqualTo(DiameterExtractor.Kind.S6A_ULR);
        assertThat(e.imsi()).isEqualTo(IMSI);
        assertThat(e.imei()).isEqualTo(IMEI14 + "07");
        assertThat(e.rat()).isEqualTo("EUTRAN");
        assertThat(e.visitedPlmn()).isEqualTo("00101");
        assertThat(e.originHost()).isEqualTo("mme1.epc.lab");

        DiameterExtractor.Extract a = DiameterExtractor.extract(Diameter.decode(DiameterMessages.ula(7, "mme1;1;1", "hss.epc.lab", "epc.lab", MSISDN)));
        assertThat(a.kind()).isEqualTo(DiameterExtractor.Kind.S6A_ULA);
        assertThat(a.msisdn()).isEqualTo(MSISDN);
        assertThat(a.sessionId()).isEqualTo("mme1;1;1");
    }

    @Test
    void gyCcrGivesTripletAndContext() {
        byte[] ccr = DiameterMessages.gyCcr(9, "pgw;9", "pgw1.epc.lab", "epc.lab", 1, 0, MSISDN, IMSI, IMEI14 + "05",
                "internet", "10.20.30.40", (byte) 6, "00101", "8200f110000100f1100001abcd");
        DiameterExtractor.Extract e = DiameterExtractor.extract(Diameter.decode(ccr));
        assertThat(e.kind()).isEqualTo(DiameterExtractor.Kind.GY_CCR);
        assertThat(e.imsi()).isEqualTo(IMSI);
        assertThat(e.msisdn()).isEqualTo(MSISDN);
        assertThat(e.imei()).isEqualTo(IMEI14 + "05");
        assertThat(e.apn()).isEqualTo("internet");
        assertThat(e.ueIp()).isEqualTo("10.20.30.40");
        assertThat(e.rat()).isEqualTo("EUTRAN");
        assertThat(e.requestType()).isEqualTo("INITIAL");
    }

    @Test
    void s13EcrAndEcaRoundTrip() {
        byte[] ecr = DiameterMessages.ecr(3, "mme1;3", "mme1.epc.lab", "epc.lab", IMSI, IMEI14, "02");
        Diameter.Message m = Diameter.decode(ecr);
        assertThat(DiameterExtractor.extract(m).imei()).isEqualTo(IMEI14 + "02");
        Diameter.Message eca = Diameter.decode(DiameterMessages.eca(m, "eir.lab", "epc.lab", 1));
        assertThat(eca.isRequest()).isFalse();
        assertThat(eca.avp(Diameter.EQUIPMENT_STATUS, Diameter.VENDOR_3GPP).u32()).isEqualTo(1);
        assertThat(eca.hopByHop()).isEqualTo(3);
    }

    @Test
    void mapUpdateLocationJoinedWithInsertSubscriberData() {
        DialogCorrelator c = new DialogCorrelator(1000, 30_000);
        byte[] begin = Tcap.begin(0x1111, Tcap.invoke(1, MapOps.UPDATE_LOCATION,
                MapOps.updateLocationArg(IMSI, "999900000020", "999900000020", IMEI14 + "07")));
        List<MapOps.Facts> f1 = c.onMessage("999900000101", "999900000001", Tcap.decode(begin), 1000);
        assertThat(f1).hasSize(1);
        assertThat(f1.get(0).imsi()).isEqualTo(IMSI);
        assertThat(f1.get(0).imei()).isEqualTo(IMEI14 + "07");
        assertThat(f1.get(0).node()).isEqualTo("999900000020");

        byte[] cont = Tcap.cont(0x2222, 0x1111, Tcap.invoke(2, MapOps.INSERT_SUBSCRIBER_DATA, MapOps.insertSubscriberDataArg(null, MSISDN)));
        List<MapOps.Facts> f2 = c.onMessage("999900000001", "999900000101", Tcap.decode(cont), 1200);
        assertThat(f2).hasSize(1);
        assertThat(f2.get(0).imsi()).isEqualTo(IMSI);
        assertThat(f2.get(0).msisdn()).isEqualTo(MSISDN);
    }

    @Test
    void sriForSmResultGivesImsiForNumber() {
        DialogCorrelator c = new DialogCorrelator(1000, 30_000);
        c.onMessage("999900000099", "999900000020", Tcap.decode(Tcap.begin(0x77, Tcap.invoke(1, MapOps.SRI_FOR_SM, MapOps.sriForSmArg(MSISDN, "999900000099")))), 1);
        List<MapOps.Facts> f = c.onMessage("999900000020", "999900000099", Tcap.decode(Tcap.end(0x77,
                Tcap.returnResultLast(1, MapOps.SRI_FOR_SM, MapOps.sriForSmRes(IMSI, "999900000020")))), 2);
        assertThat(f).hasSize(1);
        assertThat(f.get(0).imsi()).isEqualTo(IMSI);
        assertThat(f.get(0).msisdn()).isEqualTo(MSISDN);
        assertThat(f.get(0).node()).isEqualTo("999900000020");
        assertThat(c.size()).isZero();
    }

    @Test
    void checkImeiWithAndWithoutImsi() {
        MapOps.Facts f = MapOps.invokeArg(MapOps.CHECK_IMEI, MapOps.checkImeiArg(IMEI14 + "0", IMSI));
        assertThat(f.imei()).isEqualTo(IMEI14 + "0");
        assertThat(f.imsi()).isEqualTo(IMSI);
        MapOps.Facts g = MapOps.invokeArg(MapOps.CHECK_IMEI, MapOps.checkImeiArg(IMEI14 + "0", null));
        assertThat(g.imsi()).isNull();
        assertThat(MapOps.resultArg(MapOps.CHECK_IMEI, MapOps.checkImeiRes(2)).equipmentStatus()).isEqualTo("GREY");
    }

    @Test
    void m3uaDataCarriesTcapThroughSccp() {
        byte[] tcap = Tcap.begin(0x1234, Tcap.invoke(1, MapOps.MO_FORWARD_SM, MapOps.moForwardSmArg("999900000099", MSISDN, IMSI)));
        byte[] m3 = M3ua.dataMessage(20, 10, "999900000020", 8, "999900000010", 6, tcap);
        M3ua.Msg msg = M3ua.decode(m3, 0, M3ua.frameLength(m3, 0, m3.length));
        M3ua.Data d = M3ua.data(msg);
        assertThat(d.opc()).isEqualTo(20);
        assertThat(d.callingGt()).isEqualTo("999900000020");
        assertThat(d.calledSsn()).isEqualTo(6);
        MapOps.Facts f = new DialogCorrelator(10, 1000).onMessage(Tcap.decode(d.tcap()), 0).get(0);
        assertThat(f.msisdn()).isEqualTo(MSISDN);
        assertThat(f.imsi()).isEqualTo(IMSI);
        assertThat(M3ua.ackFor(new M3ua.Msg(M3ua.CLASS_ASPSM, M3ua.ASPUP, new byte[0]))).isNotNull();
    }

    @Test
    void xudtSegmentsReassembleInAnyOrder() {
        byte[] isd = Tcap.begin(0x4242, Tcap.invoke(1, MapOps.INSERT_SUBSCRIBER_DATA, MapOps.insertSubscriberDataArg(IMSI, MSISDN)));
        List<byte[]> parts = M3ua.segmentedDataMessages(20, 10, "999900000020", 7, "999900000010", 6, isd, 10, 0xABCDE);
        assertThat(parts.size()).isGreaterThan(2);
        com.devicelens.signalling.m3ua.SccpReassembler r = new com.devicelens.signalling.m3ua.SccpReassembler(10, 20_000);
        java.util.List<byte[]> shuffled = new java.util.ArrayList<>(parts);
        java.util.Collections.reverse(shuffled);   // mirrored copies over two links can arrive in any order
        M3ua.Data whole = null;
        for (int i = 0; i < shuffled.size(); i++) {
            byte[] m = shuffled.get(i);
            M3ua.Data d = M3ua.data(M3ua.decode(m, 0, m.length));
            assertThat(d.segment()).isNotNull();
            whole = r.offer(d, 1000 + i);
            if (i < shuffled.size() - 1) {
                assertThat(whole).isNull();
            }
        }
        assertThat(whole.tcap()).isEqualTo(isd);
        assertThat(whole.callingGt()).isEqualTo("999900000020");
        assertThat(r.pending()).isZero();
        MapOps.Facts f = new DialogCorrelator(10, 1000).onMessage(Tcap.decode(whole.tcap()), 0).get(0);
        assertThat(f.imsi()).isEqualTo(IMSI);
    }

    @Test
    void incompleteSegmentsExpireAndUnsegmentedPassThrough() {
        byte[] tcap = Tcap.begin(0x99, Tcap.invoke(1, MapOps.SRI_FOR_SM, MapOps.sriForSmArg(MSISDN, "999900000099")));
        List<byte[]> parts = M3ua.segmentedDataMessages(20, 10, "999900000020", 8, "999900000010", 6, tcap, 8, 7);
        com.devicelens.signalling.m3ua.SccpReassembler r = new com.devicelens.signalling.m3ua.SccpReassembler(10, 20_000);
        byte[] first = parts.get(0);
        assertThat(r.offer(M3ua.data(M3ua.decode(first, 0, first.length)), 0)).isNull();
        assertThat(r.pending()).isEqualTo(1);
        byte[] udt = M3ua.dataMessage(20, 10, "999900000020", 8, "999900000010", 6, tcap);
        M3ua.Data plain = M3ua.data(M3ua.decode(udt, 0, udt.length));
        assertThat(r.offer(plain, 30_000)).isSameAs(plain);
        byte[] second = parts.get(1);
        assertThat(r.offer(M3ua.data(M3ua.decode(second, 0, second.length)), 30_000)).isNull();   // first one timed out
        assertThat(r.expired()).isEqualTo(1);
    }
}
