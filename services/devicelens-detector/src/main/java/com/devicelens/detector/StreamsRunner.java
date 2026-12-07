package com.devicelens.detector;

import com.devicelens.detector.topology.DetectionTopology;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.binder.kafka.KafkaStreamsMetrics;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.streams.KafkaStreams;
import org.apache.kafka.streams.StreamsConfig;
import org.apache.kafka.streams.errors.LogAndContinueExceptionHandler;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.HealthIndicator;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.Properties;

/**
 * Runs the detection topology. Scale-out: more instances with the same application id share the
 * partitions; {@code num.standby.replicas} keeps warm copies of the state for fast failover.
 */
@Component
public class StreamsRunner implements SmartLifecycle, HealthIndicator {

    private static final Logger log = LoggerFactory.getLogger(StreamsRunner.class);

    private final Properties props = new Properties();
    private final MeterRegistry registry;
    private KafkaStreams streams;

    public StreamsRunner(@Value("${spring.kafka.bootstrap-servers}") String bootstrap,
                         @Value("${devicelens.detector.application-id:devicelens-detector}") String appId,
                         @Value("${devicelens.detector.state-dir:/tmp/devicelens-detector}") String stateDir,
                         @Value("${devicelens.detector.threads:2}") int threads,
                         @Value("${devicelens.detector.standby-replicas:0}") int standby,
                         @Value("${devicelens.detector.guarantee:at_least_once}") String guarantee,
                         @Value("${devicelens.detector.instance-id:}") String instanceId,
                         MeterRegistry registry) {
        this.registry = registry;
        props.put(StreamsConfig.APPLICATION_ID_CONFIG, appId);
        props.put(StreamsConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrap);
        props.put(StreamsConfig.STATE_DIR_CONFIG, stateDir);
        props.put(StreamsConfig.NUM_STREAM_THREADS_CONFIG, threads);
        props.put(StreamsConfig.NUM_STANDBY_REPLICAS_CONFIG, standby);
        props.put(StreamsConfig.PROCESSING_GUARANTEE_CONFIG, guarantee);
        props.put(StreamsConfig.STATESTORE_CACHE_MAX_BYTES_CONFIG, 32L * 1024 * 1024);
        props.put(StreamsConfig.COMMIT_INTERVAL_MS_CONFIG, 1000);
        props.put(StreamsConfig.DEFAULT_DESERIALIZATION_EXCEPTION_HANDLER_CLASS_CONFIG, LogAndContinueExceptionHandler.class);
        props.put(StreamsConfig.ROCKSDB_CONFIG_SETTER_CLASS_CONFIG, BoundedRocksDb.class);
        props.put(StreamsConfig.producerPrefix(ProducerConfig.COMPRESSION_TYPE_CONFIG), "lz4");
        props.put(StreamsConfig.producerPrefix(ProducerConfig.LINGER_MS_CONFIG), 10);
        props.put(StreamsConfig.consumerPrefix(ConsumerConfig.MAX_POLL_RECORDS_CONFIG), 2000);
        if (!instanceId.isBlank()) {
            props.put(StreamsConfig.consumerPrefix(ConsumerConfig.GROUP_INSTANCE_ID_CONFIG), instanceId);   // static membership
        }
    }

    @Override
    public void start() {
        streams = new KafkaStreams(DetectionTopology.build(), props);
        streams.setUncaughtExceptionHandler(e -> {
            log.error("Stream thread failed; replacing it", e);
            return org.apache.kafka.streams.errors.StreamsUncaughtExceptionHandler.StreamThreadExceptionResponse.REPLACE_THREAD;
        });
        new KafkaStreamsMetrics(streams).bindTo(registry);
        streams.start();
        log.info("Detection topology started");
    }

    @Override
    public void stop() {
        if (streams != null) {
            streams.close(Duration.ofSeconds(20));
        }
    }

    @Override
    public boolean isRunning() {
        return streams != null && streams.state().isRunningOrRebalancing();
    }

    @Override
    public int getPhase() {
        return Integer.MAX_VALUE - 100;   // start after topic provisioning, stop first
    }

    @Override
    public Health health() {
        if (streams == null) {
            return Health.down().withDetail("state", "not started").build();
        }
        KafkaStreams.State s = streams.state();
        return (s == KafkaStreams.State.RUNNING || s == KafkaStreams.State.REBALANCING ? Health.up() : Health.down())
                .withDetail("state", s.name()).build();
    }
}
