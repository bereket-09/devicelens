package com.devicelens.eir;

import com.devicelens.proto.v1.EirPolicyEntry;
import com.devicelens.signalling.diameter.Diameter;
import com.devicelens.signalling.diameter.DiameterMessages;
import com.devicelens.signalling.m3ua.M3ua;
import com.devicelens.signalling.map.MapOps;
import com.devicelens.signalling.map.Tcap;
import com.devicelens.signalling.ber.Tlv;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.kafka.core.KafkaTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class EirGatewayTest {

    static EirProperties props(EirProperties.Role role, boolean black, boolean kill) {
        return new EirProperties("eir-1", "lab", role, new EirProperties.Lists(black, true, true), new EirProperties.Safety(2000, 60, kill),
                new EirProperties.Diameter(false, 0, "eir.lab", "lab"), new EirProperties.Map(false, 0, "999900000099"));
    }

    static PolicyCache loadedPolicy() {
        PolicyCache p = new PolicyCache("localhost:1", "lab");
        p.apply("lab|IMEI|35123456789012", entry(EirPolicyEntry.Kind.IMEI, "35123456789012", EirPolicyEntry.ListType.BLACK, 0));
        p.apply("lab|TAC|86000001", entry(EirPolicyEntry.Kind.TAC, "86000001", EirPolicyEntry.ListType.GREY, 0));
        p.apply("lab|IMEI_RANGE|35999900000000-35999900009999",
                entry(EirPolicyEntry.Kind.IMEI_RANGE, "35999900000000-35999900009999", EirPolicyEntry.ListType.BLACK, 0));
        p.apply("lab|IMEI|35111111111111", entry(EirPolicyEntry.Kind.IMEI, "35111111111111", EirPolicyEntry.ListType.BLACK, 1000));
        p.apply("other|IMEI|35222222222222", entry(EirPolicyEntry.Kind.IMEI, "35222222222222", EirPolicyEntry.ListType.BLACK, 0));
        p.markLoaded();
        return p;
    }

    static byte[] entry(EirPolicyEntry.Kind k, String v, EirPolicyEntry.ListType l, long exp) {
        return EirPolicyEntry.newBuilder().setTenant("lab").setKind(k).setValue(v).setList(l).setExpiresAtMs(exp).build().toByteArray();
    }

    @Test
    void fullRoleAnswersAsListedMostSpecificFirst() {
        Decider d = new Decider(loadedPolicy(), props(EirProperties.Role.FULL, true, false));
        assertThat(d.decide("35123456789012", null).status()).isEqualTo(Decider.BLACK);
        assertThat(d.decide("86000001000001", null).status()).isEqualTo(Decider.GREY);
        assertThat(d.decide("35999900005000", null).status()).isEqualTo(Decider.BLACK);
        assertThat(d.decide("35999900010000", null).status()).isEqualTo(Decider.WHITE);
        assertThat(d.decide("35111111111111", null).status()).as("expired").isEqualTo(Decider.WHITE);
        assertThat(d.decide("35222222222222", null).status()).as("other tenant").isEqualTo(Decider.WHITE);
    }

    @Test
    void rolesKillSwitchesAndFailOpen() {
        PolicyCache p = loadedPolicy();
        assertThat(new Decider(p, props(EirProperties.Role.OBSERVER, true, false)).decide("35123456789012", null))
                .satisfies(x -> {
                    assertThat(x.status()).isEqualTo(Decider.WHITE);
                    assertThat(x.shadow()).isTrue();
                    assertThat(x.listed()).isEqualTo("BLACK");
                });
        assertThat(new Decider(p, props(EirProperties.Role.PRE_FILTER, true, false)).decide("35123456789012", null).status()).isEqualTo(Decider.GREY);
        assertThat(new Decider(p, props(EirProperties.Role.FULL, false, false)).decide("35123456789012", null).status()).isEqualTo(Decider.WHITE);
        assertThat(new Decider(p, props(EirProperties.Role.FULL, true, true)).decide("35123456789012", null).failOpen()).isTrue();
        assertThat(new Decider(new PolicyCache("localhost:1", "lab"), props(EirProperties.Role.FULL, true, false)).decide("35123456789012", null))
                .satisfies(x -> assertThat(x.failOpen()).isTrue());
    }

    @Test
    @SuppressWarnings("unchecked")
    void s13AndMapAnswerFromPolicy() {
        EirProperties pr = props(EirProperties.Role.FULL, true, false);
        Decider d = new Decider(loadedPolicy(), pr);
        EirStats stats = new EirStats(mock(KafkaTemplate.class), pr, d, new SimpleMeterRegistry(), "lab");

        S13Server s13 = new S13Server(d, stats, pr);
        byte[] eca = s13.handle(DiameterMessages.ecr(5, "s1", "mme.lab", "lab", "001010000000001", "35123456789012", "01"), "t");
        Diameter.Message a = Diameter.decode(eca);
        assertThat(a.isRequest()).isFalse();
        assertThat(a.commandCode()).isEqualTo(Diameter.CMD_ECR);
        assertThat(a.hopByHop()).isEqualTo(5);
        assertThat(Diameter.decode(eca).toString()).isNotEmpty();
        assertThat(eca).containsSubsequence(new byte[]{0, 0, 0, 1});   // Equipment-Status 1 (black) as the last u32

        MapEirServer map = new MapEirServer(d, stats, pr);
        byte[] tcap = Tcap.begin(77, Tcap.invoke(3, MapOps.CHECK_IMEI, MapOps.checkImeiArg("861234000000017", "001010000000002")));
        byte[] req = M3ua.dataMessage(2, 1, "999900000010", 8, "999900000099", 9, tcap);
        byte[] ans = map.handle(M3ua.decode(req, 0, req.length), "t");
        M3ua.Data ad = M3ua.data(M3ua.decode(ans, 0, ans.length));
        assertThat(ad.opc()).isEqualTo(1);
        assertThat(ad.dpc()).isEqualTo(2);
        assertThat(ad.calledGt()).isEqualTo("999900000010");
        Tcap.Message end = Tcap.decode(ad.tcap());
        assertThat(end.type()).isEqualTo(Tcap.Type.END);
        assertThat(end.dtid()).isEqualTo(77L);
        Tcap.Component c = end.components().get(0);
        assertThat(c.kind()).isEqualTo(Tcap.ComponentKind.RETURN_RESULT_LAST);
        assertThat(c.invokeId()).isEqualTo(3);
        Tlv res = Tlv.parse(c.parameter());
        assertThat(res.children().get(0).value[0]).as("white: TAC 86123400 not listed").isEqualTo((byte) 0);
    }

    @Test
    @SuppressWarnings("unchecked")
    void answersEvenWhenKafkaFails() {
        EirProperties pr = props(EirProperties.Role.FULL, true, false);
        Decider d = new Decider(loadedPolicy(), pr);
        KafkaTemplate<String, byte[]> broken = mock(KafkaTemplate.class);
        org.mockito.Mockito.when(broken.send(org.mockito.ArgumentMatchers.<org.apache.kafka.clients.producer.ProducerRecord<String, byte[]>>any()))
                .thenThrow(new org.apache.kafka.common.KafkaException("broker down"));
        EirStats stats = new EirStats(broken, pr, d, new SimpleMeterRegistry(), "lab");
        byte[] eca = new S13Server(d, stats, pr).handle(DiameterMessages.ecr(9, "s9", "mme.lab", "lab", "001010000000001", "35123456789012", "01"), "t");
        assertThat(eca).isNotNull();
        assertThat(Diameter.decode(eca).hopByHop()).isEqualTo(9);
        stats.flush();   // stats publishing must not throw either
    }

    @Test
    void overlappingRangesUseTheMostSevereCoveringRange() {
        PolicyCache p = new PolicyCache("localhost:1", "lab");
        p.apply("lab|IMEI_RANGE|35000000000000-35999999999999", entry(EirPolicyEntry.Kind.IMEI_RANGE, "35000000000000-35999999999999", EirPolicyEntry.ListType.GREY, 0));
        p.apply("lab|IMEI_RANGE|35100000000000-35100000009999", entry(EirPolicyEntry.Kind.IMEI_RANGE, "35100000000000-35100000009999", EirPolicyEntry.ListType.BLACK, 0));
        p.apply("lab|IMEI_RANGE|35100000000000-35100000000099", entry(EirPolicyEntry.Kind.IMEI_RANGE, "35100000000000-35100000000099", EirPolicyEntry.ListType.WHITE, 0));
        p.markLoaded();
        assertThat(p.lookup("35100000000050").list()).isEqualTo(EirPolicyEntry.ListType.BLACK);   // nested, most severe wins
        assertThat(p.lookup("35100000050000").list()).isEqualTo(EirPolicyEntry.ListType.GREY);    // only the outer range covers it
        p.apply("lab|IMEI_RANGE|35100000000000-35100000009999", null);
        assertThat(p.lookup("35100000000050").list()).isEqualTo(EirPolicyEntry.ListType.GREY);
    }

    @Test
    void rangeLookupStaysFastWithManyOverlappingRanges() {
        PolicyCache p = new PolicyCache("localhost:1", "lab");
        // 20,000 nested and overlapping ranges, plus an expired black range over everything
        for (int i = 0; i < 20_000; i++) {
            String k = String.format("%014d-%014d", 35_000_000_000_000L + i * 1000L, 35_000_000_000_000L + i * 1000L + 50_000L);
            p.apply("lab|IMEI_RANGE|" + k, entry(EirPolicyEntry.Kind.IMEI_RANGE, k, i % 7 == 0 ? EirPolicyEntry.ListType.GREY : EirPolicyEntry.ListType.WHITE, 0));
        }
        String all = "35000000000000-35999999999999";
        p.apply("lab|IMEI_RANGE|" + all, entry(EirPolicyEntry.Kind.IMEI_RANGE, all, EirPolicyEntry.ListType.BLACK, 1));
        p.markLoaded();
        assertThat(p.lookup("35000000010500").list()).isEqualTo(EirPolicyEntry.ListType.GREY);   // covered by range 7 (grey) among whites; black expired
        assertThat(p.lookup("34999999999999")).isNull();
        assertThat(p.lookup("35000020050001")).isNull();   // past the last range
        long t0 = System.nanoTime();
        for (int i = 0; i < 100_000; i++) {
            p.lookup(String.format("%014d", 35_000_000_000_000L + (i * 7919L) % 20_000_000L));
        }
        long perLookupNs = (System.nanoTime() - t0) / 100_000;
        assertThat(perLookupNs).isLessThan(20_000);   // the old linear scan took milliseconds here
    }
}
