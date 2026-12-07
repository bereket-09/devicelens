package com.devicelens.core;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CaseScoringTest {

    static final Instant T0 = Instant.parse("2026-11-10T10:00:00Z");

    static CaseScoring.Signal s(String type, int hoursAfter) {
        return new CaseScoring.Signal(type, "HIGH", T0.plusSeconds(hoursAfter * 3600L), type + hoursAfter);
    }

    @Test
    void aSingleSimSwapIsNotACase() {
        var r = CaseScoring.score(CaseScoring.DEFAULT, List.of(s("SIM_SWAP", 0)));
        assertEquals(40, r.score());
        assertFalse(r.opensCase());
    }

    @Test
    void simSwapThenNewPhoneWithinTheWindowIsACase() {
        var r = CaseScoring.score(CaseScoring.DEFAULT, List.of(s("SIM_SWAP", 0), s("DEVICE_CHANGE", 20)));
        assertEquals(40 + 15 + 30, r.score());
        assertTrue(r.opensCase());
        assertEquals("SIM_SWAP", r.leadType());
    }

    @Test
    void signalsOutsideTheWindowDoNotAddUp() {
        var r = CaseScoring.score(CaseScoring.DEFAULT, List.of(s("SIM_SWAP", 0), s("DEVICE_CHANGE", 24 * 5)));
        assertFalse(r.opensCase(), "a swap five days before a phone change is ordinary");
    }

    @Test
    void aBlockedDeviceIsACaseOnItsOwn() {
        assertTrue(CaseScoring.score(CaseScoring.DEFAULT, List.of(s("BLOCKED_DEVICE", 0))).opensCase());
    }

    @Test
    void repeatsAreCappedPerType() {
        List<CaseScoring.Signal> many = List.of(s("DEVICE_CHANGE", 1), s("DEVICE_CHANGE", 2), s("DEVICE_CHANGE", 3), s("DEVICE_CHANGE", 4), s("DEVICE_CHANGE", 5));
        assertEquals(15 + 7 + 7, CaseScoring.score(CaseScoring.DEFAULT, many).score(), "first in full, repeats at half, at most 3");
    }

    @Test
    void hoppingIsNotCountedTwiceThroughItsDeviceChanges() {
        var r = CaseScoring.score(CaseScoring.DEFAULT, List.of(s("DEVICE_CHANGE", 1), s("DEVICE_CHANGE", 2), s("DEVICE_CHANGE", 3), s("SIM_HOPPING", 3)));
        assertEquals(50, r.score());
        assertFalse(r.opensCase(), "a hopping SIM alone is watched, not a case");
    }

    @Test
    void threeSimSwapsInThreeDaysIsACase() {
        assertTrue(CaseScoring.score(CaseScoring.DEFAULT, List.of(s("SIM_SWAP", 0), s("SIM_SWAP", 20), s("SIM_SWAP", 40))).opensCase());
    }

    @Test
    void settingsComeFromTheRuleSetWithSafeFallbacks() {
        var c = CaseScoring.fromMap(Map.of("threshold", 30, "windowDays", 99, "points", Map.of("SIM_SWAP", 35)));
        assertEquals(30, c.threshold());
        assertEquals(30, c.windowDays(), "clamped");
        assertEquals(35, c.points().get("SIM_SWAP"));
        assertTrue(CaseScoring.score(c, List.of(s("SIM_SWAP", 0))).opensCase());
    }
}
