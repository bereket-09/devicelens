package com.devicelens.eir;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.scheduling.annotation.EnableScheduling;

/** EIR Gateway: inline equipment checks (S13 ECR, MAP CheckIMEI) from a local policy; fails open. */
@SpringBootApplication
@EnableScheduling
@EnableConfigurationProperties(EirProperties.class)
public class EirApplication {

    public static void main(String[] args) {
        SpringApplication.run(EirApplication.class, args);
    }
}
