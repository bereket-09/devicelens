package com.devicelens.lab;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/** Lab traffic generator: synthetic population and network feeds for tests, demos and load runs. */
@SpringBootApplication
public class LabgenApplication {

    public static void main(String[] args) {
        SpringApplication.run(LabgenApplication.class, args);
    }
}
