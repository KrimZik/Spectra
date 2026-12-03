package com.krimzik.spectra.api;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class FrequencyReceptionFreshnessTest {
    @Test
    void shipSamplesRemainValidAcrossOrdinaryMotionTicks() {
        for (long age = 0; age <= 4; age++) {
            assertTrue(FrequencyReceptionFreshness.shipSampleWithinAge(100, 100 + age));
        }
        assertFalse(FrequencyReceptionFreshness.shipSampleWithinAge(100, 105));
    }

    @Test
    void reversedAndOverflowingTickIntervalsAreRejected() {
        assertFalse(FrequencyReceptionFreshness.shipSampleWithinAge(100, 99));
        assertFalse(FrequencyReceptionFreshness.shipSampleWithinAge(Long.MIN_VALUE, Long.MAX_VALUE));
        assertTrue(FrequencyReceptionFreshness.shipSampleWithinAge(Long.MAX_VALUE - 4, Long.MAX_VALUE));
    }
}