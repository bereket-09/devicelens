package com.devicelens.eir;

import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.HealthIndicator;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/** Operator view of one gateway, a dry-run decision endpoint, and readiness (policy loaded). */
@RestController
public class EirController implements HealthIndicator {

    private final PolicyCache policy;
    private final Decider decider;
    private final EirProperties props;

    public EirController(PolicyCache policy, Decider decider, EirProperties props) {
        this.policy = policy;
        this.decider = decider;
        this.props = props;
    }

    /**
     * Warms the decision path before traffic arrives so the first real answers are not slowed by
     * class loading and JIT (which would trip the latency budget and fail open).
     */
    @org.springframework.context.event.EventListener(org.springframework.boot.context.event.ApplicationReadyEvent.class)
    public void warmUp() {
        long t0 = System.nanoTime();
        for (int i = 0; i < 20_000; i++) {
            policy.lookup(String.format("35%012d", i));
        }
        org.slf4j.LoggerFactory.getLogger(EirController.class).info("decision path warmed in {} ms", (System.nanoTime() - t0) / 1_000_000);
    }

    @GetMapping("/eir/state")
    public Map<String, Object> state() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", props.id());
        m.put("site", props.site());
        m.put("role", props.role());
        m.put("lists", props.lists());
        m.put("policyLoaded", policy.loaded());
        m.put("policySizes", policy.sizes());
        m.put("failOpen", decider.failOpen());
        return m;
    }

    /** What would this gateway answer for an IMEI (no traffic, not audited as an answer). */
    @GetMapping("/eir/decide")
    public Decider.Decision decide(@RequestParam String imei) {
        return decider.decide(imei.replaceAll("\\D", ""), null);
    }

    @Override
    public Health health() {
        return policy.loaded() ? Health.up().withDetail("policy", policy.sizes()).build()
                : Health.status("LOADING").withDetail("note", "answering white (fail-open) until the policy is loaded").build();
    }
}
