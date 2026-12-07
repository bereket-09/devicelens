package com.devicelens.detector;

import static org.assertj.core.api.Assertions.assertThat;

import com.devicelens.core.ProtoSerde;
import com.devicelens.core.Topics;
import com.devicelens.detector.catalog.CatalogEntry;
import com.devicelens.detector.topology.DetectionTopology;
import com.devicelens.proto.v1.DeviceEvent;
import com.devicelens.proto.v1.EirPolicyEntry;
import com.devicelens.proto.v1.EventType;
import com.devicelens.proto.v1.Observation;
import com.devicelens.proto.v1.ObservationContext;
import com.devicelens.proto.v1.ObservationSource;
import com.devicelens.proto.v1.ProvisioningChange;
import com.devicelens.proto.v1.Rat;
import com.devicelens.proto.v1.SubscriberState;
import org.apache.kafka.common.serialization.Serdes;
import org.apache.kafka.streams.StreamsConfig;
import org.apache.kafka.streams.TestInputTopic;
import org.apache.kafka.streams.TestOutputTopic;
import org.apache.kafka.streams.TopologyTestDriver;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.util.List;
import java.util.Properties;
import java.util.UUID;

class DetectionTopologyTest {

    static final long T0 = 1_760_000_000_000L;
    static final long H = 3_600_000L;
    static final long D = 24 * H;
    // TACs: 35963387 Tecno Spark 8C (LTE, 2022), 35947319 Galaxy A34 5G (5G, 2023), 86123456 Quectel module
    static final String SPARK = "35963387";
    static final String A34 = "35947319";
    static final String MODULE = "86123456";

    TopologyTestDriver driver;
    TestInputTopic<String, Observation> obs;
    TestInputTopic<String, String> rules;
    TestInputTopic<String, String> catalog;
    TestInputTopic<String, EirPolicyEntry> policy;
    TestOutputTopic<String, DeviceEvent> events;
    TestOutputTopic<String, SubscriberState> state;

    @BeforeEach
    void setUp() throws Exception {
        Properties p = new Properties();
        p.put(StreamsConfig.APPLICATION_ID_CONFIG, "test-" + UUID.randomUUID());
        p.put(StreamsConfig.BOOTSTRAP_SERVERS_CONFIG, "dummy:9092");
        p.put(StreamsConfig.STATE_DIR_CONFIG, Files.createTempDirectory("dl").toString());
        driver = new TopologyTestDriver(DetectionTopology.build(), p);
        obs = driver.createInputTopic(Topics.OBS_RAW.name(), Serdes.String().serializer(), ProtoSerde.of(Observation.parser()).serializer());
        rules = driver.createInputTopic(Topics.RULES.name(), Serdes.String().serializer(), Serdes.String().serializer());
        catalog = driver.createInputTopic(Topics.CATALOG.name(), Serdes.String().serializer(), Serdes.String().serializer());
        policy = driver.createInputTopic(Topics.EIR_POLICY.name(), Serdes.String().serializer(), ProtoSerde.of(EirPolicyEntry.parser()).serializer());
        events = driver.createOutputTopic(Topics.EVENTS.name(), Serdes.String().deserializer(), ProtoSerde.of(DeviceEvent.parser()).deserializer());
        state = driver.createOutputTopic(Topics.STATE.name(), Serdes.String().deserializer(), ProtoSerde.of(SubscriberState.parser()).deserializer());
        catalog.pipeInput(SPARK, new CatalogEntry(SPARK, "Tecno", "Spark 8C", "tecno:spark-8c", "SMARTPHONE", 2022, 1, false, true).toJson());
        catalog.pipeInput(A34, new CatalogEntry(A34, "Samsung", "Galaxy A34 5G", "samsung:galaxy-a34-5g", "SMARTPHONE", 2023, 2, true, true).toJson());
        catalog.pipeInput(MODULE, new CatalogEntry(MODULE, "Quectel", "EC25", "quectel:ec25", "IOT_MODULE", 2019, 0, false, true).toJson());
    }

    @AfterEach
    void tearDown() {
        driver.close();
    }

    static String imei(String tac, int serial) {
        return tac + String.format("%06d", serial);
    }

    void see(String imsi, String msisdn, String imei, long at) {
        see(imsi, msisdn, imei, at, ObservationContext.getDefaultInstance());
    }

    void see(String imsi, String msisdn, String imei, long at, ObservationContext ctx) {
        Observation.Builder b = Observation.newBuilder().setId(UUID.randomUUID().toString()).setTenant("lab").setImsi(imsi)
                .setObservedAtMs(at).setSourceKind(ObservationSource.S6A_ULR).setRat(Rat.EUTRAN).setContext(ctx);
        if (msisdn != null) {
            b.setMsisdn(msisdn);
        }
        if (imei != null) {
            b.setImeiRaw(imei);
        }
        obs.pipeInput("lab|" + imsi, b.build(), at);
    }

    List<DeviceEvent> drain() {
        return events.readValuesToList();
    }

    List<EventType> types(List<DeviceEvent> list) {
        return list.stream().map(DeviceEvent::getType).toList();
    }

    @Test
    void newSubscriberAndUpgradeWithTacSubkind() {
        see("001010000000001", "999911000001", imei(SPARK, 1), T0);
        assertThat(types(drain())).containsExactly(EventType.NEW_SUBSCRIBER);
        see("001010000000001", "999911000001", imei(A34, 2), T0 + D);
        List<DeviceEvent> ev = drain();
        assertThat(types(ev)).containsExactly(EventType.DEVICE_CHANGE);
        assertThat(ev.get(0).getSubkind()).isEqualTo("UPGRADE");
        assertThat(ev.get(0).getPrevious().getTac()).isEqualTo(SPARK);
        assertThat(ev.get(0).getMsisdn()).isEqualTo("999911000001");
    }

    @Test
    void switchingBackToARecentDeviceIsNotAChange() {
        String imsi = "001010000000002";
        see(imsi, "999911000002", imei(SPARK, 3), T0);
        see(imsi, null, imei(A34, 4), T0 + H);           // second phone
        drain();
        see(imsi, null, imei(SPARK, 3), T0 + 2 * H);     // back to the first: inside the baseline
        see(imsi, null, imei(A34, 4), T0 + 3 * H);
        assertThat(types(drain())).doesNotContain(EventType.DEVICE_CHANGE);
    }

    @Test
    void softwareUpdateDetectedFromImeisv() {
        String imsi = "001010000000003";
        see(imsi, null, imei(A34, 5) + "01", T0);
        drain();
        see(imsi, null, imei(A34, 5) + "07", T0 + D);
        List<DeviceEvent> ev = drain();
        assertThat(types(ev)).containsExactly(EventType.SOFTWARE_UPDATE);
        assertThat(ev.get(0).getDetailsMap()).containsEntry("from", "01").containsEntry("to", "07");
    }

    @Test
    void invalidImeiFlaggedAndNotUsedAsDevice() {
        see("001010000000004", null, "00000000000000", T0);
        assertThat(types(drain())).contains(EventType.INVALID_IMEI);
        List<SubscriberState> st = state.readValuesToList();
        assertThat(st.get(st.size() - 1).getImei14()).isEmpty();
    }

    @Test
    void simBoxAfterFiveSimsInOneDeviceAndSharedBefore() {
        String box = imei(A34, 900);
        for (int i = 0; i < 5; i++) {
            see("00101000001000" + i, null, box, T0 + i * H);
        }
        List<EventType> t = types(drain());
        assertThat(t).contains(EventType.NEW_SIM_IN_DEVICE, EventType.IMEI_SHARED, EventType.SIM_BOX_SUSPECT);
        assertThat(t.stream().filter(x -> x == EventType.SIM_BOX_SUSPECT).count()).isEqualTo(1);
    }

    @Test
    void signallingSimSwapAndOldSimKeepaliveDoesNotFlipBack() {
        see("001010000000020", "999911000020", imei(A34, 20), T0);
        drain();
        see("001010000000021", "999911000020", imei(A34, 20), T0 + 2 * D);    // number on a new SIM, same phone
        List<DeviceEvent> ev = drain();
        DeviceEvent swap = ev.stream().filter(e -> e.getType() == EventType.SIM_SWAP).findFirst().orElseThrow();
        assertThat(swap.getConfidence()).isEqualTo(0.8);
        assertThat(swap.getPrevious().getImsi()).isEqualTo("001010000000020");
        assertThat(swap.getDetailsMap()).containsEntry("basis", "signalling");
        see("001010000000020", null, imei(A34, 20), T0 + 4 * D);              // old SIM still attached (keep-alive)
        assertThat(types(drain())).doesNotContain(EventType.SIM_SWAP);
    }

    @Test
    void provisioningSimReplacementIsAuthoritative() {
        see("001010000000030", "999911000030", null, T0);
        drain();
        see("001010000000031", "999911000030", null, T0 + D,
                ObservationContext.newBuilder().setProvisioningChange(ProvisioningChange.SIM_REPLACED).build());
        DeviceEvent swap = drain().stream().filter(e -> e.getType() == EventType.SIM_SWAP).findFirst().orElseThrow();
        assertThat(swap.getConfidence()).isEqualTo(1.0);
        assertThat(swap.getDetailsMap()).containsEntry("basis", "provisioning");
    }

    @Test
    void provisioningWithoutNumberIsNoMsisdnNotPending() {
        TestOutputTopic<String, com.devicelens.proto.v1.Binding> identity = driver.createOutputTopic(Topics.IDENTITY.name(), Serdes.String().deserializer(),
                ProtoSerde.of(com.devicelens.proto.v1.Binding.parser()).deserializer());
        obs.pipeInput("lab|001019000000001", Observation.newBuilder().setId("p1").setTenant("lab").setImsi("001019000000001").setObservedAtMs(T0)
                .setSourceKind(ObservationSource.PROVISIONING).setContext(ObservationContext.newBuilder().setIccid("8999901")).build(), T0);
        List<com.devicelens.proto.v1.Binding> b = identity.readValuesToList();
        assertThat(b).hasSize(1);
        assertThat(b.get(0).getState()).isEqualTo(com.devicelens.proto.v1.BindingState.NO_MSISDN);
        assertThat(state.readValuesToList().getLast().getBindingState()).isEqualTo(com.devicelens.proto.v1.BindingState.NO_MSISDN);
        // the same export row again does not re-emit
        obs.pipeInput("lab|001019000000001", Observation.newBuilder().setId("p2").setTenant("lab").setImsi("001019000000001").setObservedAtMs(T0 + D)
                .setSourceKind(ObservationSource.PROVISIONING).build(), T0 + D);
        assertThat(identity.readValuesToList()).isEmpty();
    }

    @Test
    void customRuleFiresOncePerDayAndHonoursShadow() {
        rules.pipeInput("lab", "{\"tenant\":\"lab\",\"customRules\":[{\"id\":\"cr-5g-upgrade\",\"name\":\"Upgraded to 5G\",\"severity\":\"HIGH\","
                + "\"trigger\":\"EVENT\",\"when\":{\"all\":[{\"field\":\"events\",\"op\":\"contains\",\"value\":\"DEVICE_CHANGE\"},"
                + "{\"field\":\"nr\",\"op\":\"eq\",\"value\":true},{\"field\":\"brand\",\"op\":\"in\",\"value\":[\"Samsung\"]}]}},"
                + "{\"id\":\"cr-shadow\",\"mode\":\"SHADOW\",\"trigger\":\"ANY\",\"when\":{\"field\":\"imsi\",\"op\":\"prefix\",\"value\":\"00101000000009\"}}]}");
        see("001010000000090", "999911000090", imei(SPARK, 1), T0);
        see("001010000000090", "999911000090", imei(A34, 2), T0 + H);
        List<DeviceEvent> ev = drain();
        List<DeviceEvent> custom = ev.stream().filter(e -> e.getType() == EventType.CUSTOM_RULE).toList();
        assertThat(custom).filteredOn(e -> e.getRuleId().equals("cr-5g-upgrade")).hasSize(1)
                .allSatisfy(e -> {
                    assertThat(e.getSeverity()).isEqualTo(com.devicelens.proto.v1.Severity.HIGH);
                    assertThat(e.getDetailsMap()).containsEntry("rule", "Upgraded to 5G");
                    assertThat(e.getShadow()).isFalse();
                });
        assertThat(custom).filteredOn(e -> e.getRuleId().equals("cr-shadow")).hasSize(1).allSatisfy(e -> assertThat(e.getShadow()).isTrue());
        // same subscriber, same day, another new 5G Samsung: a DEVICE_CHANGE, but the rule already fired today
        see("001010000000090", "999911000090", imei(A34, 30), T0 + 3 * H);
        List<DeviceEvent> again = drain();
        assertThat(again).anyMatch(e -> e.getType() == EventType.DEVICE_CHANGE);
        assertThat(again.stream().filter(e -> "cr-5g-upgrade".equals(e.getRuleId()))).isEmpty();
        // next day: fires again
        see("001010000000090", "999911000090", imei(A34, 40), T0 + D + 2 * H);
        assertThat(drain().stream().filter(e -> "cr-5g-upgrade".equals(e.getRuleId()))).hasSize(1);
    }

    @Test
    void numberRecycledAfterLongSilence() {
        see("001010000000040", "999911000040", null, T0);
        drain();
        see("001010000000041", "999911000040", null, T0 + 120 * D);
        assertThat(types(drain())).contains(EventType.NUMBER_RECYCLED).doesNotContain(EventType.SIM_SWAP);
    }

    @Test
    void roamerNeverTriggersSignallingSwap() {
        see("001010000000050", "999911000050", null, T0);
        drain();
        see("310150000000051", "999911000050", null, T0 + D, ObservationContext.newBuilder().setRoaming(true).build());
        assertThat(types(drain())).doesNotContain(EventType.SIM_SWAP);
    }

    @Test
    void iotSimInHandsetUsesRulesAndCatalog() {
        rules.pipeInput("lab", "{\"tenant\":\"lab\",\"iotImsiPrefixes\":[\"0010199\"]}");
        String iot = "001019900000001";
        see(iot, null, imei(MODULE, 1), T0);
        drain();
        see(iot, null, imei(A34, 77), T0 + H);
        assertThat(types(drain())).contains(EventType.IOT_SIM_IN_HANDSET);
    }

    @Test
    void ruleOffAndExceptionsAreRespected() {
        rules.pipeInput("lab", "{\"tenant\":\"lab\",\"rules\":{\"NEW_SUBSCRIBER\":{\"mode\":\"OFF\"},"
                + "\"DEVICE_CHANGE\":{\"exceptImsiPrefixes\":[\"0010100000001\"]}}}");
        see("001010000000100", null, imei(SPARK, 8), T0);
        see("001010000000100", null, imei(A34, 9), T0 + D);
        assertThat(drain()).isEmpty();
    }

    @Test
    void blockedDeviceFromEirPolicy() {
        policy.pipeInput("lab|TAC|" + SPARK, EirPolicyEntry.newBuilder().setTenant("lab").setKind(EirPolicyEntry.Kind.TAC)
                .setValue(SPARK).setList(EirPolicyEntry.ListType.BLACK).setOrigin(EirPolicyEntry.Origin.CEIR).setReason("stolen batch").build());
        see("001010000000060", null, imei(SPARK, 60), T0);
        assertThat(types(drain())).contains(EventType.BLOCKED_DEVICE);
    }

    @Test
    void replayGivesTheSameEventIds() {
        see("001010000000070", null, imei(SPARK, 70), T0);
        see("001010000000070", null, imei(A34, 71), T0 + D);
        List<String> first = drain().stream().map(DeviceEvent::getId).toList();
        tearDown();
        try {
            setUp();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        see("001010000000070", null, imei(SPARK, 70), T0);
        see("001010000000070", null, imei(A34, 71), T0 + D);
        List<String> second = drain().stream().map(DeviceEvent::getId).toList();
        assertThat(second).isEqualTo(first);
    }

    @Test
    void stateIsWrittenOnChangeOnly() {
        String imsi = "001010000000080";
        see(imsi, "999911000080", imei(A34, 80), T0);
        state.readValuesToList();
        for (int i = 1; i <= 10; i++) {
            see(imsi, "999911000080", imei(A34, 80), T0 + i * 60_000L);   // same triplet every minute
        }
        assertThat(state.readValuesToList()).isEmpty();
    }

    SubscriberState lastState() {
        List<SubscriberState> all = state.readValuesToList();
        return all.get(all.size() - 1);
    }

    @Test
    void olderObservationDoesNotMoveTheSubscriberBackToAnOldDevice() {
        String imsi = "001010000000041";
        see(imsi, "999911000041", imei(SPARK, 41), T0);
        see(imsi, null, imei(A34, 42), T0 + D);            // real upgrade
        drain();
        see(imsi, null, imei(SPARK, 41), T0 + D - 10 * 60_000);   // a slower source reports the old phone 10 min earlier
        assertThat(types(drain())).doesNotContain(EventType.DEVICE_CHANGE);
        assertThat(lastState().getImei14()).isEqualTo(imei(A34, 42));
    }

    @Test
    void futureTimestampIsClampedAndDoesNotBlindTheSubscriber() {
        String imsi = "001010000000043";
        long now = System.currentTimeMillis();
        see(imsi, "999911000043", imei(SPARK, 43), now);
        see(imsi, null, imei(SPARK, 43), now + 3 * H);      // a source with a clock 3 h ahead
        drain();
        see(imsi, null, imei(A34, 44), now + 6 * 60_000);   // a real device change minutes later is still seen
        assertThat(types(drain())).contains(EventType.DEVICE_CHANGE);
    }

    @Test
    void unknownRoamingKeepsTheLastKnownValue() {
        String imsi = "001010000000045";
        see(imsi, "999911000045", imei(SPARK, 45), T0, ObservationContext.newBuilder().setRoaming(true).setVisitedPlmn("64110").build());
        see(imsi, null, imei(SPARK, 45), T0 + H);           // MAP copy without roaming information
        assertThat(lastState().getRoaming()).isTrue();
        see(imsi, null, imei(SPARK, 45), T0 + 2 * H, ObservationContext.newBuilder().setRoaming(false).build());
        assertThat(lastState().getRoaming()).isFalse();
    }

    @Test
    void replayedChangesCarryTheSameId() {
        assertThat(com.devicelens.detector.topology.SubscriberProcessor.changeId("lab", "1", 5L, com.devicelens.proto.v1.TripletChange.Field.IMEI, "x"))
                .isEqualTo(com.devicelens.detector.topology.SubscriberProcessor.changeId("lab", "1", 5L, com.devicelens.proto.v1.TripletChange.Field.IMEI, "x"));
    }

    @Test
    void idleRoamerStateExpiresButHomeSubscriberStays() {
        long old = System.currentTimeMillis() - 31 * D;
        see("234150000000001", null, imei(SPARK, 51), old, ObservationContext.newBuilder().setRoaming(true).setVisitedPlmn("00101").build());
        see("001010000000052", "999911000052", imei(SPARK, 52), old);
        driver.advanceWallClockTime(java.time.Duration.ofMinutes(6));
        org.apache.kafka.streams.state.KeyValueStore<String, SubscriberState> st =
                driver.getKeyValueStore("subscribers");
        assertThat(st.get("lab|234150000000001")).isNull();
        assertThat(st.get("lab|001010000000052")).isNotNull();
    }

    @Test
    void areaMovesAloneAreRateLimited() {
        String imsi = "001010000000061";
        java.util.function.Function<String, ObservationContext> at = a -> ObservationContext.newBuilder()
                .setLocation(com.devicelens.proto.v1.Location.newBuilder().setArea(a)).build();
        see(imsi, "999911000061", imei(SPARK, 61), T0, at.apply("A1"));
        state.readValuesToList();
        see(imsi, null, imei(SPARK, 61), T0 + 60_000, at.apply("A2"));
        see(imsi, null, imei(SPARK, 61), T0 + 120_000, at.apply("A3"));
        assertThat(state.readValuesToList()).isEmpty();                 // two moves within 15 minutes: no state emitted
        see(imsi, null, imei(SPARK, 61), T0 + 16 * 60_000, at.apply("A4"));
        assertThat(lastState().getLastLocation().getArea()).isEqualTo("A4");
    }

    @Test
    void deviceChangeCountIsRolling12Months() {
        String imsi = "001010000000071";
        see(imsi, "999911000071", imei(SPARK, 1000), T0);
        see(imsi, null, imei(A34, 2000), T0 + D);            // change 1
        see(imsi, null, imei(SPARK, 3000), T0 + 40 * D);     // change 2 (outside the 30-day baseline)
        assertThat(lastState().getDeviceChanges12M()).isEqualTo(2);
        see(imsi, null, imei(A34, 4000), T0 + 380 * D);      // change 3; change 1 is now older than a year
        SubscriberState after = lastState();
        assertThat(after.getDeviceChanges12M()).isEqualTo(2);
        assertThat(after.getDeviceChangeAtMsList()).containsExactly(T0 + 40 * D, T0 + 380 * D);
    }

    @Test
    void dualSimSlotSwapIsNotADeviceChange() {
        String imsi = "001010000000072";
        see(imsi, "999911000072", imei(A34, 500), T0);
        drain();
        see(imsi, null, imei(A34, 501), T0 + D);              // same handset, SIM moved to the other slot
        see(imsi, null, imei(A34, 500), T0 + 2 * D);          // and back
        assertThat(types(drain())).doesNotContain(EventType.DEVICE_CHANGE);
        assertThat(lastState().getDeviceChanges12M()).isZero();
        see(imsi, null, imei(A34, 900), T0 + 3 * D);          // same model, far serial: a different phone
        assertThat(types(drain())).contains(EventType.DEVICE_CHANGE);
    }
}
