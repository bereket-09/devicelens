package com.devicelens.eir;

import com.devicelens.proto.v1.EirPolicyEntry.ListType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Turns a list hit into the answer, honouring role, per-list kill switches and safety. Any doubt
 * answers white (fail open): stale or unloaded policy, global kill switch, slow decision, error.
 * Equipment status codes are the same in MAP (TS 29.002) and S13 (TS 29.272): 0 white, 1 black, 2 grey.
 */
@Component
public class Decider {

    private static final Logger audit = LoggerFactory.getLogger("eir.audit");

    public record Decision(int status, String listed, String reason, boolean failOpen, boolean shadow) {
    }

    public static final int WHITE = 0, BLACK = 1, GREY = 2;

    private final PolicyCache policy;
    private final EirProperties props;

    public Decider(PolicyCache policy, EirProperties props) {
        this.policy = policy;
        this.props = props;
    }

    public boolean failOpen() {
        return props.safety().killSwitch() || !policy.loaded()
                || System.currentTimeMillis() - policy.lastPollMs() > props.safety().maxPolicyAgeSeconds() * 1000L;
    }

    public Decision decide(String imei14, String imsi) {
        long t0 = System.nanoTime();
        try {
            if (imei14 == null || imei14.length() < 14) {
                return new Decision(WHITE, "NONE", "no IMEI", false, false);
            }
            if (failOpen()) {
                return new Decision(WHITE, "NONE", "fail-open: policy not ready or kill switch", true, false);
            }
            PolicyCache.Entry e = policy.lookup(imei14.substring(0, 14));
            if (e == null || e.list() == ListType.WHITE) {
                return new Decision(WHITE, e == null ? "NONE" : "WHITE", e == null ? "" : e.reason(), false, false);
            }
            boolean listOn = e.list() == ListType.BLACK ? props.lists().black() : props.lists().grey();
            int listed = e.list() == ListType.BLACK ? BLACK : GREY;
            int answer = switch (props.role()) {
                case OBSERVER -> WHITE;
                case PRE_FILTER -> GREY;
                case FULL -> listed;
            };
            boolean shadow = !listOn || props.role() == EirProperties.Role.OBSERVER;
            if (shadow) {
                answer = WHITE;
            }
            if ((System.nanoTime() - t0) / 1000 > props.safety().latencyBudgetMicros()) {
                return new Decision(WHITE, e.list().name(), "fail-open: latency budget", true, shadow);
            }
            Decision d = new Decision(answer, e.list().name(), e.reason(), false, shadow);
            audit.info("imei={} imsi={} listed={} answer={} role={} shadow={} reason={}", imei14, imsi, e.list(), answer, props.role(), shadow, e.reason());
            return d;
        } catch (RuntimeException ex) {
            return new Decision(WHITE, "NONE", "fail-open: " + ex.getClass().getSimpleName(), true, false);
        }
    }
}
