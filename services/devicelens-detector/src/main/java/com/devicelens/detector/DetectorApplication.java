package com.devicelens.detector;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/** Detection Engine: Normalises observations, resolves identity, applies detection rules, keeps current state. */
@SpringBootApplication
public class DetectorApplication {

    public static void main(String[] args) {
        SpringApplication.run(DetectorApplication.class, args);
    }
}
