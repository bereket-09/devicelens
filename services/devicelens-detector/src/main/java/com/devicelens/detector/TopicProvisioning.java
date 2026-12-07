package com.devicelens.detector;

import com.devicelens.core.Topics;
import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.core.KafkaAdmin;

/**
 * Creates the DeviceLens topics at startup (idempotent) from the contract in {@link Topics}.
 * Replication defaults to 1 for the lab; production sets DEVICELENS_TOPICS_REPLICAS=3.
 */
@Configuration
public class TopicProvisioning {

    @Bean
    public KafkaAdmin.NewTopics devicelensTopics(@Value("${devicelens.topics.replicas:1}") short replicas,
                                                 @Value("${devicelens.topics.partition-multiplier:1}") int multiplier) {
        return new KafkaAdmin.NewTopics(Topics.ALL.stream().map(spec -> {
            TopicBuilder b = TopicBuilder.name(spec.name())
                    .partitions(spec.partitions() * Math.max(1, multiplier))
                    .replicas(replicas)
                    .config("compression.type", "producer");
            if (spec.compacted()) {
                b.compact();
            } else if (spec.retention() != null) {
                b.config("retention.ms", Long.toString(spec.retention().toMillis()));
            }
            return b.build();
        }).toArray(NewTopic[]::new));
    }
}
