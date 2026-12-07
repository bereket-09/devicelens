package com.devicelens.core;

import com.google.protobuf.InvalidProtocolBufferException;
import com.google.protobuf.MessageLite;
import com.google.protobuf.Parser;
import org.apache.kafka.common.errors.SerializationException;
import org.apache.kafka.common.serialization.Deserializer;
import org.apache.kafka.common.serialization.Serde;
import org.apache.kafka.common.serialization.Serializer;

/** Kafka serde for any Protobuf message. Values on every DeviceLens topic are Protobuf (decision D-wire). */
public final class ProtoSerde<T extends MessageLite> implements Serde<T> {

    private final Parser<T> parser;

    public ProtoSerde(Parser<T> parser) {
        this.parser = parser;
    }

    public static <T extends MessageLite> ProtoSerde<T> of(Parser<T> parser) {
        return new ProtoSerde<>(parser);
    }

    @Override
    public Serializer<T> serializer() {
        return (topic, data) -> data == null ? null : data.toByteArray();
    }

    @Override
    public Deserializer<T> deserializer() {
        return (topic, bytes) -> {
            if (bytes == null) {
                return null;   // tombstone on compacted topics
            }
            try {
                return parser.parseFrom(bytes);
            } catch (InvalidProtocolBufferException e) {
                throw new SerializationException("Cannot parse Protobuf record on " + topic, e);
            }
        };
    }
}
