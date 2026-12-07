package com.devicelens.intelligence;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.listener.CommonErrorHandler;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.util.backoff.ExponentialBackOff;

/**
 * A store outage must not lose data: a failing batch is retried with exponential backoff (1 s doubling
 * to 1 min) for up to an hour while the partition waits, so lag grows and alerts fire instead of the
 * batch being skipped. Undecodable records are skipped inside the listeners, so they never block.
 */
@Configuration
public class KafkaErrorHandling {

    private static final Logger log = LoggerFactory.getLogger(KafkaErrorHandling.class);

    @Bean
    public CommonErrorHandler kafkaErrorHandler() {
        ExponentialBackOff backOff = new ExponentialBackOff(1000, 2.0);
        backOff.setMaxInterval(60_000);
        backOff.setMaxElapsedTime(3_600_000);
        DefaultErrorHandler h = new DefaultErrorHandler((record, ex) ->
                log.error("giving up on {}-{}@{} after an hour of retries: {}", record.topic(), record.partition(), record.offset(), ex.toString()), backOff);
        h.setLogLevel(org.springframework.kafka.KafkaException.Level.WARN);
        return h;
    }
}
