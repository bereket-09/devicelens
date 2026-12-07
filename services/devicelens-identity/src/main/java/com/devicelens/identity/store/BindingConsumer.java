package com.devicelens.identity.store;

import com.devicelens.proto.v1.Binding;
import com.google.protobuf.InvalidProtocolBufferException;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/** Consumes {@code dmc.identity} (compacted; detector emits on change plus a daily refresh) in batches. */
@Component
public class BindingConsumer {

    private static final Logger log = LoggerFactory.getLogger(BindingConsumer.class);
    private final BindingStore store;

    public BindingConsumer(BindingStore store) {
        this.store = store;
    }

    @KafkaListener(topics = "${devicelens.topics.identity:dmc.identity}", groupId = "devicelens-identity-bindings", batch = "true",
            concurrency = "${devicelens.identity.consumers:3}")
    public void onBatch(List<ConsumerRecord<String, byte[]>> records) {
        List<Binding> batch = new ArrayList<>(records.size());
        for (ConsumerRecord<String, byte[]> r : records) {
            if (r.value() == null) {
                continue;
            }
            try {
                batch.add(Binding.parseFrom(r.value()));
            } catch (InvalidProtocolBufferException e) {
                log.warn("skipping undecodable binding at {}-{}@{}", r.topic(), r.partition(), r.offset());
            }
        }
        store.apply(batch);
    }
}
