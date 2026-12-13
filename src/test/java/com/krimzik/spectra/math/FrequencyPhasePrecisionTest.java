package com.krimzik.spectra.math;

import org.junit.jupiter.api.Test;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

class FrequencyPhasePrecisionTest {
    @Test
    void phaseReductionMatchesFloatingPointRemainder() {
        var random = new Random(289419);
        for (int i = 0; i < 100000; i++) {
            double frequency = i % 2 == 0 ? 1.0 + random.nextDouble() * 1.0e9 : Math.abs(finite(random));
            double duration = i % 2 == 0 ? random.nextDouble() * 1.0e-6 : Math.abs(finite(random));
            double time = i % 2 == 0 ? (random.nextDouble() - 0.5) * 1.0e6 : finite(random);
            double phase = i % 2 == 0 ? (random.nextDouble() - 0.5) * FrequencyMath.TWO_PI : finite(random);
            if (frequency == 0.0) frequency = Double.MIN_VALUE;
            if (Double.isFinite(frequency * duration)) {
                assertExact(referenceAdvance(frequency, duration), FrequencyMath.phaseAdvanceRadians(frequency, duration));
                if (Double.isFinite(frequency * time)) assertExact(referencePhase(frequency, time, phase, duration), FrequencyMath.phaseAtTime(frequency, time, phase, duration));
                assertExact(referencePhase(frequency, 0.0, phase, duration), FrequencyMath.phaseAtTime(frequency, 0.0, phase, duration));
            }
        }
    }

    @Test
    void cycleBoundariesAndSignedZeroRemainExact() {
        double[] frequencies = {Double.MIN_VALUE, 1.0, 915000007.25, 0x1.0p52, Math.nextDown(0x1.0p52), Math.nextUp(0x1.0p52), Double.MAX_VALUE};
        double[] durations = {0.0, Double.MIN_VALUE, Math.nextDown(1.0), 1.0, Math.nextUp(1.0), 0x1.0p52, Math.nextDown(0x1.0p52), Math.nextUp(0x1.0p52)};
        for (double frequency : frequencies) {
            for (double duration : durations) {
                if (!Double.isFinite(frequency * duration)) continue;
                assertExact(referenceAdvance(frequency, duration), FrequencyMath.phaseAdvanceRadians(frequency, duration));
                for (double phase : new double[]{-0.0, 0.0, -FrequencyMath.TWO_PI, FrequencyMath.TWO_PI, Math.nextDown(FrequencyMath.TWO_PI), Math.nextUp(FrequencyMath.TWO_PI)}) {
                    assertExact(referencePhase(frequency, -duration, phase, duration), FrequencyMath.phaseAtTime(frequency, -duration, phase, duration));
                    assertExact(referencePhase(frequency, duration, phase, duration), FrequencyMath.phaseAtTime(frequency, duration, phase, duration));
                }
            }
        }
    }

    @Test
    void overflowingPhaseProductStillRejected() {
        assertThrows(IllegalArgumentException.class, () -> FrequencyMath.phaseAdvanceRadians(Double.MAX_VALUE, 2.0));
        assertThrows(IllegalArgumentException.class, () -> FrequencyMath.phaseAtTime(Double.MAX_VALUE, -2.0, 0.0, 0.0));
        assertThrows(IllegalArgumentException.class, () -> FrequencyMath.phaseAtTime(Double.MAX_VALUE, 0.0, 0.0, 2.0));
    }

    private static double finite(Random random) {
        return Double.longBitsToDouble(random.nextLong() & 0xffefffffffffffffL);
    }

    private static double referenceAdvance(double frequency, double duration) {
        return frequency == 0.0 || duration == 0.0 ? 0.0 : fraction(frequency, duration) * FrequencyMath.TWO_PI;
    }

    private static double referencePhase(double frequency, double time, double phase, double duration) {
        double cycles = fraction(frequency, time) - (duration == 0.0 ? 0.0 : fraction(frequency, duration)) + wrap((phase % FrequencyMath.TWO_PI) / FrequencyMath.TWO_PI);
        return wrap(cycles) * FrequencyMath.TWO_PI;
    }

    private static double fraction(double a, double b) {
        double product = a * b;
        double error = Math.fma(a, b, -product);
        return wrap((product % 1.0) + (error % 1.0));
    }

    private static double wrap(double value) {
        return value - Math.floor(value);
    }

    private static void assertExact(double expected, double actual) {
        assertEquals(Double.doubleToRawLongBits(expected), Double.doubleToRawLongBits(actual));
    }
}
