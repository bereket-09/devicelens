package com.devicelens.collector;

import com.devicelens.collector.core.CollectorProperties;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.scheduling.annotation.EnableScheduling;

/** Signal Collector: taps, mirrored copies and feeds through pluggable adapters; edge de-dup; publishes observations. */
@SpringBootApplication
@EnableScheduling
@EnableConfigurationProperties(CollectorProperties.class)
public class CollectorApplication {

    public static void main(String[] args) {
        SpringApplication.run(CollectorApplication.class, args);
    }
}
