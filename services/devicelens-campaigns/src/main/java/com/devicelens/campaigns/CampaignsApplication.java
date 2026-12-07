package com.devicelens.campaigns;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

/** Campaign Engine: segments, one-off and triggered campaigns over SMS, OTA settings and webhooks. */
@SpringBootApplication
@EnableScheduling
public class CampaignsApplication {

    public static void main(String[] args) {
        SpringApplication.run(CampaignsApplication.class, args);
    }
}
