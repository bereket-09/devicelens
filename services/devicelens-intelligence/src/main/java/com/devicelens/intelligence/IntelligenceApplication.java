package com.devicelens.intelligence;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

/** Device Intelligence: catalog, read models, insights, cases, EIR lists and the Device Data API. */
@SpringBootApplication
@EnableScheduling
public class IntelligenceApplication {

    public static void main(String[] args) {
        SpringApplication.run(IntelligenceApplication.class, args);
    }
}
