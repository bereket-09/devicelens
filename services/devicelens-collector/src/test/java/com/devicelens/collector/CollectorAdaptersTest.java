package com.devicelens.collector;

import com.devicelens.collector.adapters.DiameterMirror;
import com.devicelens.collector.adapters.FileDrop;
import com.devicelens.collector.adapters.M3uaMirror;
import com.devicelens.collector.core.CollectorProperties;
import com.devicelens.collector.core.Publisher;
import com.devicelens.proto.v1.Observation;
import com.devicelens.proto.v1.ObservationSource;
import com.devicelens.proto.v1.ProvisioningChange;
import com.devicelens.signalling.diameter.Diameter;
import com.devicelens.signalling.diameter.DiameterMessages;
import com.devicelens.signalling.m3ua.M3ua;
import com.devicelens.signalling.map.MapOps;
import com.devicelens.signalling.map.Tcap;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.springframework.kafka.core.KafkaTemplate;

import java.io.ByteArrayOutputStream;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class CollectorAdaptersTest {

    @TempDir
    Path tmp;

    KafkaTemplate<String, byte[]> kafka;
    CollectorProperties props;
    Publisher pub;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        kafka = mock(KafkaTemplate.class);
        org.mockito.Mockito.when(kafka.send(any(ProducerRecord.class))).thenReturn(new java.util.concurrent.CompletableFuture<>());
        props = new CollectorProperties("col-1", "lab", "", new CollectorProperties.Dedup(1000, 360),
                new CollectorProperties.Diameter(false, 0, "dmc.lab", "lab"), new CollectorProperties.M3ua(false, 0),
                new CollectorProperties.Files(true, tmp.resolve("records").toString(), tmp.resolve("prov").toString(), 5));
        pub = new Publisher(kafka, props, new SimpleMeterRegistry(), "lab");
    }

    @SuppressWarnings("unchecked")
    List<Observation> sent() throws Exception {
        ArgumentCaptor<ProducerRecord<String, byte[]>> c = ArgumentCaptor.forClass(ProducerRecord.class);
        try {
            verify(kafka, atLeast(1)).send(c.capture());
        } catch (Throwable none) {
            return List.of();
        }
        List<Observation> out = new ArrayList<>();
        for (ProducerRecord<String, byte[]> r : c.getAllValues()) {
            out.add(Observation.parseFrom(r.value()));
        }
        return out;
    }

    static Object call(Object target, String name, Class<?>[] types, Object... args) throws Exception {
        Method m = target.getClass().getDeclaredMethod(name, types);
        m.setAccessible(true);
        return m.invoke(target, args);
    }

    @Test
    void diameterMirrorAnswersCerAndJoinsUlaToUlr() throws Exception {
        DiameterMirror d = new DiameterMirror(pub, props, "00101", new SimpleMeterRegistry());
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        Class<?>[] t = {byte[].class, DiameterMirror.Reply.class, String.class};
        DiameterMirror.Reply reply = out::write;
        call(d, "handle", t, DiameterMessages.cer(7, "dra.lab", "lab", "10.0.0.1", 16777251L), reply, "l1");
        Diameter.Message cea = Diameter.decode(out.toByteArray());
        assertThat(cea.isRequest()).isFalse();
        assertThat(cea.commandCode()).isEqualTo(Diameter.CMD_CER);

        call(d, "handle", t, DiameterMessages.ulr(1, "s1", "mme.lab", "lab", "001010000000001", "35123456789012", "05", 1004, "00f110"), reply, "l1");
        call(d, "handle", t, DiameterMessages.ula(1, "s1", "hss.lab", "lab", "999911000001"), reply, "l1");
        List<Observation> obs = sent();
        assertThat(obs).hasSize(2);
        assertThat(obs.get(0).getSourceKind()).isEqualTo(ObservationSource.S6A_ULR);
        assertThat(obs.get(0).getImeiRaw()).startsWith("35123456789012");
        assertThat(obs.get(1).getImsi()).isEqualTo("001010000000001");
        assertThat(obs.get(1).getMsisdn()).isEqualTo("999911000001");
        // an answer whose request went to another collector cannot be joined: counted, not guessed
        call(d, "handle", t, DiameterMessages.ula(2, "s-elsewhere", "hss.lab", "lab", "999911000002"), reply, "l1");
        assertThat(d.unjoinedAnswers()).isEqualTo(1);
    }

    @Test
    void m3uaMirrorReassemblesSegmentedInsertSubscriberData() throws Exception {
        M3uaMirror m = new M3uaMirror(pub, props, new SimpleMeterRegistry());
        byte[] tcap = Tcap.begin(0x77, Tcap.invoke(1, MapOps.CHECK_IMEI, MapOps.checkImeiArg("351234567890120", "001010000000008")));
        Class<?>[] t = {byte[].class, M3uaMirror.Reply.class, String.class};
        M3uaMirror.Reply none = b -> { };
        for (byte[] seg : M3ua.segmentedDataMessages(2, 1, "999900000010", 8, "999900000020", 9, tcap, 12, 42)) {
            call(m, "onFrame", t, seg, none, "stp-1");
        }
        List<Observation> obs = sent();
        assertThat(obs).hasSize(1);
        assertThat(obs.get(0).getImsi()).isEqualTo("001010000000008");
    }

    @Test
    void m3uaMirrorAcksAspUpAndDecodesCheckImei() throws Exception {
        M3uaMirror m = new M3uaMirror(pub, props, new SimpleMeterRegistry());
        byte[] aspup = M3ua.encode(M3ua.CLASS_ASPSM, M3ua.ASPUP, new byte[0]);
        assertThat(M3ua.ackFor(M3ua.decode(aspup, 0, aspup.length))).isNotNull();

        byte[] tcap = Tcap.begin(99, Tcap.invoke(1, MapOps.CHECK_IMEI, MapOps.checkImeiArg("351234567890120", "001010000000002")));
        byte[] data = M3ua.dataMessage(2, 1, "999900000010", 8, "999900000020", 9, tcap);
        M3ua.Data dd = M3ua.data(M3ua.decode(data, 0, data.length));
        call(m, "handle", new Class<?>[]{M3ua.Data.class, String.class}, dd, "stp-1");
        List<Observation> obs = sent();
        assertThat(obs).hasSize(1);
        assertThat(obs.get(0).getSourceKind()).isEqualTo(ObservationSource.MAP_CHECK_IMEI);
        assertThat(obs.get(0).getImsi()).isEqualTo("001010000000002");
        assertThat(obs.get(0).getAttribution().getPeer()).isEqualTo("999900000010");
    }

    @Test
    void publisherDropsRepeatsButPassesChanges() throws Exception {
        Observation.Builder a = Observation.newBuilder().setImsi("001010000000003").setMsisdn("999911000003").setImeiRaw("35123456789012")
                .setAttribution(pub.attribution("api", com.devicelens.proto.v1.CollectionMode.FEED, "x", null, null, "API"));
        assertThat(pub.publish(a.clone())).isTrue();
        assertThat(pub.publish(a.clone())).isFalse();
        assertThat(pub.publish(a.clone().setImeiRaw("86000000000001"))).isTrue();
        assertThat(pub.publish(Observation.newBuilder().setMsisdn("999911000009")
                .setAttribution(pub.attribution("api", com.devicelens.proto.v1.CollectionMode.FEED, "x", null, null, "API")))).isFalse();
    }

    @Test
    void fileDropLoadsProvisioningCsvAndMovesIt() throws Exception {
        Path prov = Files.createDirectories(tmp.resolve("prov"));
        Path f = prov.resolve("swap.csv");
        Files.writeString(f, "ts,change,imsi,msisdn,iccid\n2026-11-17T01:00:00Z,SIM_REPLACED,001010000000004,999911000004,8999901\n");
        new FileDrop(pub, props).scan();
        assertThat(sent()).as("a file still being written is left alone").isEmpty();
        Files.setLastModifiedTime(f, java.nio.file.attribute.FileTime.fromMillis(System.currentTimeMillis() - 60_000));
        new FileDrop(pub, props).scan();
        List<Observation> obs = sent();
        assertThat(obs).hasSize(1);
        assertThat(obs.get(0).getContext().getProvisioningChange()).isEqualTo(ProvisioningChange.SIM_REPLACED);
        assertThat(obs.get(0).getContext().getIccid()).isEqualTo("8999901");
        try (var done = Files.list(prov.resolve("done"))) {
            assertThat(done.map(x -> x.getFileName().toString())).anyMatch(n -> n.endsWith("swap.csv"));
        }
    }
}
