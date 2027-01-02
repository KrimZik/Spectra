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

    @Test
    void movingBatchUsesLatestCaptureAndNeverCancelsInsideFreshnessWindow() {
        var expiry = new FrequencyReceptionFreshness.MotionExpiry(102);
        for (long tick = 99; tick <= 106; tick++) {
            assertFalse(expiry.stop(tick, 256));
            assertFalse(expiry.cancelled());
            assertEquals(0, expiry.skippedPairs());
        }
        assertTrue(expiry.stop(107, 256));
        assertTrue(expiry.cancelled());
        assertEquals(256, expiry.skippedPairs());
    }

    @Test
    void expiredMotionRemainsCancelledAfterClockReversal() {
        var expiry = new FrequencyReceptionFreshness.MotionExpiry(100);
        assertTrue(expiry.stop(105, 64));
        assertTrue(expiry.stop(100, 128));
        assertTrue(expiry.cancelled());
        assertEquals(192, expiry.skippedPairs());
    }

    @Test
    void expiredBatchSkipsRemainingWorkAcrossConcurrentParts() throws InterruptedException {
        var expiry = new FrequencyReceptionFreshness.MotionExpiry(100);
        var threads = new Thread[8];
        var failures = new java.util.concurrent.atomic.AtomicInteger();
        for (int i = 0; i < threads.length; i++) {
            final int remaining = 1024 - i * 64;
            threads[i] = Thread.startVirtualThread(() -> {
                if (!expiry.stop(105, remaining)) failures.incrementAndGet();
            });
        }
        for (var thread : threads) thread.join();
        assertEquals(0, failures.get());
        assertTrue(expiry.cancelled());
        assertEquals(6400, expiry.skippedPairs());
    }

    @Test
    void rapidTickExpiryAllowsOnlyOneExtraCapture() {
        assertTrue(FrequencyReceptionFreshness.retryDuringCatchUp(2, 2, 1353214, 1353219, 21_800_000L));
        assertFalse(FrequencyReceptionFreshness.shipSampleWithinAge(1353214, 1353219));
        assertFalse(FrequencyReceptionFreshness.retryDuringCatchUp(3, 2, 1353219, 1353224, 21_800_000L));
        assertFalse(FrequencyReceptionFreshness.retryDuringCatchUp(2, 2, 100, 104, 20_000_000L));
        assertFalse(FrequencyReceptionFreshness.retryDuringCatchUp(2, 2, 100, 105, 50_000_000L));
        assertFalse(FrequencyReceptionFreshness.retryDuringCatchUp(2, 2, 100, 105, 250_000_000L));
        assertFalse(FrequencyReceptionFreshness.retryDuringCatchUp(2, 2, 100, 105, -1L));
        assertFalse(FrequencyReceptionFreshness.retryDuringCatchUp(2, 2, 100, 99, 1L));
        assertFalse(FrequencyReceptionFreshness.retryDuringCatchUp(2, 2, Long.MIN_VALUE, Long.MAX_VALUE, 1L));
    }
}
