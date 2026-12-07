package com.devicelens.detector.topology;

import com.devicelens.core.ProtoSerde;
import com.devicelens.core.Topics;
import com.devicelens.proto.v1.Binding;
import com.devicelens.proto.v1.DeviceEvent;
import com.devicelens.proto.v1.ImeiState;
import com.devicelens.proto.v1.MsisdnState;
import com.devicelens.proto.v1.Observation;
import com.devicelens.proto.v1.PairSighting;
import com.devicelens.proto.v1.SubscriberState;
import com.devicelens.proto.v1.TripletChange;
import com.google.protobuf.MessageLite;
import org.apache.kafka.common.serialization.Serde;
import org.apache.kafka.common.serialization.Serdes;
import org.apache.kafka.common.serialization.Serializer;
import org.apache.kafka.streams.Topology;
import org.apache.kafka.streams.processor.api.Processor;
import org.apache.kafka.streams.processor.api.ProcessorContext;
import org.apache.kafka.streams.processor.api.ProcessorSupplier;
import org.apache.kafka.streams.processor.api.Record;
import org.apache.kafka.streams.state.KeyValueStore;
import org.apache.kafka.streams.state.Stores;

/**
 * The Detection Engine topology.
 *
 * <pre>
 * dmc.obs.raw ─► subscriber (IMSI state) ─┬─► dmc.events / dmc.changes / dmc.state / dmc.identity
 *                                         ├─► dmc.internal.imei-sightings   ─► imei-view   ─► dmc.events
 *                                         └─► dmc.internal.msisdn-sightings ─► msisdn-view ─► dmc.events
 * global stores: dmc.rules, dmc.catalog, dmc.eir.policy
 * </pre>
 */
public final class DetectionTopology {

    private DetectionTopology() {
    }

    public static Topology build() {
        Topology t = new Topology();
        Serde<String> str = Serdes.String();

        // Global stores: rules (JSON), catalog (JSON), EIR policy (Protobuf bytes).
        addGlobal(t, Lookups.RULES_STORE, Topics.RULES.name(), Serdes.String());
        addGlobal(t, Lookups.CATALOG_STORE, Topics.CATALOG.name(), Serdes.String());
        addGlobal(t, Lookups.POLICY_STORE, Topics.EIR_POLICY.name(), Serdes.ByteArray());

        t.addSource(TopologyNames.SRC_OBS, str.deserializer(), ProtoSerde.of(Observation.parser()).deserializer(), Topics.OBS_RAW.name());
        t.addProcessor(TopologyNames.P_SUBSCRIBER, SubscriberProcessor::new, TopologyNames.SRC_OBS);
        t.addStateStore(Stores.keyValueStoreBuilder(Stores.persistentKeyValueStore(SubscriberProcessor.STORE),
                str, ProtoSerde.of(SubscriberState.parser())), TopologyNames.P_SUBSCRIBER);

        t.addSource(TopologyNames.SRC_IMEI, str.deserializer(), ProtoSerde.of(PairSighting.parser()).deserializer(), Topics.IMEI_SIGHTINGS.name());
        t.addProcessor(TopologyNames.P_IMEI, ImeiProcessor::new, TopologyNames.SRC_IMEI);
        t.addStateStore(Stores.keyValueStoreBuilder(Stores.persistentKeyValueStore(ImeiProcessor.STORE),
                str, ProtoSerde.of(ImeiState.parser())), TopologyNames.P_IMEI);

        t.addSource(TopologyNames.SRC_MSISDN, str.deserializer(), ProtoSerde.of(PairSighting.parser()).deserializer(), Topics.MSISDN_SIGHTINGS.name());
        t.addProcessor(TopologyNames.P_MSISDN, MsisdnProcessor::new, TopologyNames.SRC_MSISDN);
        t.addStateStore(Stores.keyValueStoreBuilder(Stores.persistentKeyValueStore(MsisdnProcessor.STORE),
                str, ProtoSerde.of(MsisdnState.parser())), TopologyNames.P_MSISDN);

        // Global stores need no wiring: every processor can read them.

        Serializer<Object> any = (topic, data) -> data == null ? null : ((MessageLite) data).toByteArray();
        t.addSink(TopologyNames.SINK_EVENTS, Topics.EVENTS.name(), str.serializer(), any,
                TopologyNames.P_SUBSCRIBER, TopologyNames.P_IMEI, TopologyNames.P_MSISDN);
        t.addSink(TopologyNames.SINK_CHANGES, Topics.CHANGES.name(), str.serializer(), any, TopologyNames.P_SUBSCRIBER);
        t.addSink(TopologyNames.SINK_STATE, Topics.STATE.name(), str.serializer(), any, TopologyNames.P_SUBSCRIBER);
        t.addSink(TopologyNames.SINK_IDENTITY, Topics.IDENTITY.name(), str.serializer(), any, TopologyNames.P_SUBSCRIBER);
        t.addSink(TopologyNames.SINK_IMEI_SIGHTINGS, Topics.IMEI_SIGHTINGS.name(), str.serializer(), any, TopologyNames.P_SUBSCRIBER);
        t.addSink(TopologyNames.SINK_MSISDN_SIGHTINGS, Topics.MSISDN_SIGHTINGS.name(), str.serializer(), any, TopologyNames.P_SUBSCRIBER);
        return t;
    }

    private static <V> void addGlobal(Topology t, String storeName, String topic, Serde<V> valueSerde) {
        ProcessorSupplier<String, V, Void, Void> updater = () -> new Processor<>() {
            private KeyValueStore<String, V> store;

            @Override
            public void init(ProcessorContext<Void, Void> context) {
                store = context.getStateStore(storeName);
            }

            @Override
            public void process(Record<String, V> r) {
                if (r.key() == null) {
                    return;
                }
                if (r.value() == null) {
                    store.delete(r.key());
                } else {
                    store.put(r.key(), r.value());
                }
            }
        };
        t.addGlobalStore(Stores.keyValueStoreBuilder(Stores.persistentKeyValueStore(storeName), Serdes.String(), valueSerde)
                        .withLoggingDisabled(),
                storeName + "-source", Serdes.String().deserializer(), valueSerde.deserializer(), topic,
                storeName + "-updater", updater);
    }

    // Referenced to keep the Protobuf types of the sinks explicit for readers.
    @SuppressWarnings("unused")
    private static final Class<?>[] SINK_TYPES = {DeviceEvent.class, TripletChange.class, SubscriberState.class, Binding.class};
}
