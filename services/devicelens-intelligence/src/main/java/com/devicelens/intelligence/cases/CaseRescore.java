package com.devicelens.intelligence.cases;

import com.devicelens.intelligence.ch.ClickHouse;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * Once, after start-up: re-evaluate cases opened under the old one-event-one-case behaviour (see
 * {@link CaseService#rescoreLegacy}). Waits a little so the rule set (and its scoring settings) has been read.
 */
@Component
public class CaseRescore {

    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(CaseRescore.class);

    private final CaseService cases;
    private final ClickHouse ch;

    public CaseRescore(CaseService cases, ClickHouse ch) {
        this.cases = cases;
        this.ch = ch;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void start() {
        Thread.ofVirtual().name("case-rescore").start(() -> {
            try {
                Thread.sleep(20_000);
                cases.rescoreLegacy(ch);
            } catch (Exception e) {
                log.warn("case rescoring did not run: {}", e.getMessage());
            }
        });
    }
}
