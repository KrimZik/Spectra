package com.krimzik.spectra.api;

final class FrequencyReceptionFreshness {
    private static final long MAX_SHIP_SAMPLE_AGE_TICKS = 4L;

    private FrequencyReceptionFreshness() {}

    static boolean shipSampleWithinAge(long capturedTick, long currentTick) {
        if (currentTick < capturedTick) return false;
        long age = currentTick - capturedTick;
        return age >= 0L && age <= MAX_SHIP_SAMPLE_AGE_TICKS;
    }
}