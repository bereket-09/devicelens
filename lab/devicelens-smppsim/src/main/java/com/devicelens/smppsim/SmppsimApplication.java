package com.devicelens.smppsim;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/** Lab SMSC simulator (SMPP 3.4) with an inspection endpoint. */
@SpringBootApplication
@RestController
public class SmppsimApplication {

    private final SmscSimulator smsc;

    public SmppsimApplication(SmscSimulator smsc) {
        this.smsc = smsc;
    }

    public static void main(String[] args) {
        SpringApplication.run(SmppsimApplication.class, args);
    }

    @GetMapping("/smsc/messages")
    public List<SmscSimulator.Message> messages(@RequestParam(defaultValue = "50") int limit) {
        return smsc.recent(Math.min(limit, 500));
    }

    @GetMapping("/smsc/stats")
    public Map<String, Object> stats() {
        return smsc.stats();
    }
}
