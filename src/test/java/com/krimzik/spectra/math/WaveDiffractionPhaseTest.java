package com.krimzik.spectra.math;

import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Locale;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class WaveDiffractionPhaseTest {
    private static final int CASES = 32768, REPEATS = 32, WARMUP = 10, SAMPLES = 9;
    private static volatile double checksum;

    private static double reference(double v) {
        int intervals = 16384;
        double step = 32.0 / intervals, inverse = 1.0 / (1.0 + v), slope = Math.PI / Math.sqrt(2.0) * (v / (1.0 + v));
        double real = 1.0, imaginary = 0.0;
        for (int i = 1; i <= intervals; i++) {
            double x = i * step, scaled = x * inverse, angle = slope * x;
            double factor = (i == intervals ? 1.0 : (i & 1) == 0 ? 2.0 : 4.0) * Math.exp(-Math.PI * 0.5 * scaled * scaled - angle);
            real += factor * Math.cos(angle);
            imaginary -= factor * Math.sin(angle);
        }

        return Math.atan2(imaginary, real);
    }

    @Test
    void matchesRotatedFresnelIntegral() {
        var random = new Random(111);
        double maximum = 0.0;
        for (int i = 0; i < 2048; i++) {
            double v = i < 1024 ? random.nextDouble() * 8.0 : Math.pow(10.0, -12.0 + random.nextDouble() * 24.0);
            double expected = reference(v), actual = WavePathGeometry.knifeEdgeShadowPhaseOffsetRadians(v);
            maximum = Math.max(maximum, Math.abs(expected - actual));
            assertEquals(expected, actual, 2.0e-11);
        }

        for (int i = 1; i < 32; i++) {
            double v = i / (32.0 - i);
            for (double sample : new double[]{Math.nextDown(v), v, Math.nextUp(v)}) assertEquals(reference(sample), WavePathGeometry.knifeEdgeShadowPhaseOffsetRadians(sample), 2.0e-11);
        }

        System.out.printf(Locale.ROOT, "[SPECTRA-DIFFRACTION-PHASE-REFERENCE] maxErrorRad=%.4g%n", maximum);
    }

    @Test
    void preservesGrazingAndDeepShadowLimits() {
        assertEquals(0.0, WavePathGeometry.knifeEdgeShadowPhaseOffsetRadians(0.0), 0.0);
        assertEquals(-Math.PI * 0.25, WavePathGeometry.knifeEdgeShadowPhaseOffsetRadians(Double.MAX_VALUE), 2.0e-14);
        assertThrows(IllegalArgumentException.class, () -> WavePathGeometry.knifeEdgeShadowPhaseOffsetRadians(-1.0));
        assertThrows(IllegalArgumentException.class, () -> WavePathGeometry.knifeEdgeShadowPhaseOffsetRadians(Double.NaN));
        assertThrows(IllegalArgumentException.class, () -> WavePathGeometry.knifeEdgeShadowPhaseOffsetRadians(Double.POSITIVE_INFINITY));
    }

    @Test
    void coherentArrivalDoesNotCountExcessPhaseTwice() {
        var random = new Random(214);
        var accumulator = new WaveMultipathMath.Accumulator();
        for (int i = 0; i < 128; i++) {
            double frequency = Math.pow(10.0, 5.0 + 6.0 * random.nextDouble()), v = random.nextDouble() * 8.0;
            double directDelay = 5.0e-9 + 1.0e-6 * random.nextDouble(), excessDelay = v * v / (4.0 * frequency), initial = random.nextDouble() * FrequencyMath.TWO_PI;
            double amplitude = WavePathGeometry.knifeEdgeAmplitudeFactor(v), offset = WavePathGeometry.knifeEdgeShadowPhaseOffsetRadians(v);
            double directPhase = FrequencyMath.phaseAtTime(frequency, 0.0, initial, directDelay);
            double diffractedPhase = directPhase + reference(v) - Math.PI * 0.5 * v * v;
            double real = Math.cos(directPhase) + amplitude * Math.cos(diffractedPhase), imaginary = Math.sin(directPhase) + amplitude * Math.sin(diffractedPhase);
            accumulator.reset();
            accumulator.add(1.0, frequency, directDelay, initial);
            accumulator.add(amplitude, frequency, directDelay + excessDelay, initial + offset);
            assertEquals(real, accumulator.real(), 2.0e-10);
            assertEquals(imaginary, accumulator.imaginary(), 2.0e-10);
            assertEquals(real * real + imaginary * imaginary, accumulator.power(), 4.0e-10);
        }
    }

    @Test
    void measureKnifeEdgePhase() {
        assumeTrue("1".equals(System.getenv("SPECTRA_DIFFRACTION_BENCH")), "Set SPECTRA_DIFFRACTION_BENCH=1 to measure diffraction mathematics");
        for (int mode = 0; mode < 3; mode++) {
            var random = new Random(188);
            var parameters = new double[CASES];
            for (int i = 0; i < CASES; i++) parameters[i] = mode == 0 ? random.nextDouble() * 2.0 : mode == 1 ? Math.pow(10.0, -2.0 + 6.0 * random.nextDouble()) : random.nextDouble() * 128.0;
            for (boolean combined : new boolean[]{false, true}) {
                var times = new double[SAMPLES];
                for (int i = -WARMUP; i < SAMPLES; i++) {
                    long start = System.nanoTime();
                    if (combined) scanCombined(parameters);
                    else scanPhase(parameters);
                    if (i >= 0) times[i] = (System.nanoTime() - start) / (double) (REPEATS * CASES);
                }

                Arrays.sort(times);
                System.out.printf(Locale.ROOT, "[SPECTRA-DIFFRACTION-PHASE] layout=%s combinedAmplitude=%s medianNs=%.3f maxSampleNs=%.3f under20Ns=%s%n", mode == 0 ? "transition" : mode == 1 ? "mixed" : "shadow", combined, times[SAMPLES / 2], times[SAMPLES - 1], times[SAMPLES / 2] < 20.0);
            }
        }
    }

    private static void scanPhase(double[] parameters) {
        double sum = 0.0;
        for (int round = 0; round < REPEATS; round++) for (double v : parameters) sum += WavePathGeometry.knifeEdgeShadowPhaseOffsetRadians(v);
        checksum = sum;
    }

    private static void scanCombined(double[] parameters) {
        double sum = 0.0;
        for (int round = 0; round < REPEATS; round++) for (double v : parameters) sum += WavePathGeometry.knifeEdgeShadowPhaseOffsetRadians(v) + WavePathGeometry.knifeEdgeAmplitudeFactor(v);
        checksum = sum;
    }
}