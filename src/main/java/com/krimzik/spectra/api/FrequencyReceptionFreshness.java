package com.krimzik.spectra.api;

final class FrequencyReceptionFreshness {
    private static final long MAX_SHIP_SAMPLE_AGE_TICKS = 4L;

    private static final long CATCH_UP_WINDOW_NANOS = 50_000_000L;

    static boolean retryDuringCatchUp(int retries, int limit, long capturedTick, long currentTick, long elapsedNanos) {
        return retries == limit && elapsedNanos >= 0L && elapsedNanos < CATCH_UP_WINDOW_NANOS && currentTick > capturedTick && currentTick - capturedTick > MAX_SHIP_SAMPLE_AGE_TICKS;
    }

    private FrequencyReceptionFreshness() {}

    static final class MotionExpiry {
        private final long latestCaptureTick;
        private final java.util.concurrent.atomic.AtomicInteger skippedPairs = new java.util.concurrent.atomic.AtomicInteger();
        private volatile boolean cancelled;

        MotionExpiry(long latestCaptureTick) {
            this.latestCaptureTick = latestCaptureTick;
        }

        boolean stop(long observedTick, int remainingPairs) {
            if (!cancelled) {
                if (observedTick < latestCaptureTick || shipSampleWithinAge(latestCaptureTick, observedTick)) return false;
                cancelled = true;
            }
            skippedPairs.addAndGet(remainingPairs);
            return true;
        }

        boolean cancelled() { return cancelled; }
        int skippedPairs() { return skippedPairs.get(); }
    }

    static boolean shipSampleWithinAge(long capturedTick, long currentTick) {
        if (currentTick < capturedTick) return false;
        long age = currentTick - capturedTick;
        return age >= 0L && age <= MAX_SHIP_SAMPLE_AGE_TICKS;
    }
}