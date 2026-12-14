package com.krimzik.spectra.math;

import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Locale;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class WaveDiffractionAmplitudeTest {
    private static final int CASES = 16384, REPEATS = 16, WARMUP = 8, SAMPLES = 9;
    private static volatile double checksum;

    private record Input(double wavelength, double first, double second, double height) {}

    private static Input[] inputs(int count, int mode) {
        var random = new Random(455);
        var inputs = new Input[count];
        for (int i = 0; i < count; i++) {
            double wavelength = Math.pow(10.0, -3.0 + 6.0 * random.nextDouble());
            double first = 0.01 + 256.0 * random.nextDouble(), second = 0.01 + 256.0 * random.nextDouble();
            double height = (mode == 0 ? random.nextDouble() : mode == 1 ? -random.nextDouble() : random.nextDouble() - 0.5) * 32.0;
            inputs[i] = new Input(wavelength, first, second, height);
        }

        return inputs;
    }

    private static double previous(Input input) {
        return MaterialAttenuationMath.amplitudeFactor(WavePathGeometry.knifeEdgeLossDb(input.wavelength(), input.first(), input.second(), input.height()));
    }

    private static double optimized(Input input) {
        return WavePathGeometry.knifeEdgeAmplitudeFactor(input.wavelength(), input.first(), input.second(), input.height());
    }

    @Test
    void matchesExistingLossToAmplitudeConversion() {
        for (int mode = 0; mode < 3; mode++) for (var input : inputs(100000, mode)) {
            double expected = previous(input), actual = optimized(input);
            assertEquals(expected, actual, expected * 5.0e-15);
            assertTrue(actual > 0.0 && actual <= 1.0);
        }
    }

    @Test
    void preservesClearanceCutoffAndGrazingLoss() {
        for (double parameter : new double[]{-2.0, -0.780000001, -0.78, -0.779999999, -0.6, 0.0, 1.0, 10.0, 1000.0}) {
            double height = parameter / Math.sqrt(0.4);
            var input = new Input(1.0, 10.0, 10.0, height);
            assertEquals(previous(input), optimized(input), 5.0e-15);
        }

        assertEquals(1.0, optimized(new Input(1.0, 10.0, 10.0, -4.0)), 0.0);
        assertEquals(MaterialAttenuationMath.amplitudeFactor(WavePathGeometry.knifeEdgeLossDb(1.0, 10.0, 10.0, 0.0)), optimized(new Input(1.0, 10.0, 10.0, 0.0)), 1.0e-15);
    }

    @Test
    void preservesInvalidInputHandling() {
        assertThrows(IllegalArgumentException.class, () -> optimized(new Input(0.0, 1.0, 1.0, 1.0)));
        assertThrows(IllegalArgumentException.class, () -> optimized(new Input(1.0, 0.0, 1.0, 1.0)));
        assertThrows(IllegalArgumentException.class, () -> optimized(new Input(1.0, 1.0, -1.0, 1.0)));
        assertThrows(IllegalArgumentException.class, () -> optimized(new Input(1.0, 1.0, 1.0, Double.NaN)));
        assertThrows(IllegalArgumentException.class, () -> optimized(new Input(Double.MIN_VALUE, 1.0, 1.0, 1.0)));
    }

    @Test
    void measureKnifeEdgeAmplitude() {
        assumeTrue("1".equals(System.getenv("SPECTRA_DIFFRACTION_BENCH")), "Set SPECTRA_DIFFRACTION_BENCH=1 to measure diffraction mathematics");
        for (int mode = 0; mode < 3; mode++) {
            var inputs = inputs(CASES, mode);
            var oldTimes = new double[SAMPLES];
            var newTimes = new double[SAMPLES];
            for (int i = -WARMUP; i < SAMPLES; i++) for (int order = 0; order < 2; order++) {
                boolean fast = ((i + order) & 1) == 0;
                long start = System.nanoTime();
                scan(inputs, fast);
                double ns = (System.nanoTime() - start) / (double) (REPEATS * CASES);
                if (i >= 0) (fast ? newTimes : oldTimes)[i] = ns;
            }

            Arrays.sort(oldTimes);
            Arrays.sort(newTimes);
            double previous = oldTimes[SAMPLES / 2], optimized = newTimes[SAMPLES / 2];
            System.out.printf(Locale.ROOT, "[SPECTRA-DIFFRACTION-AMPLITUDE] layout=%s previousNs=%.3f optimizedNs=%.3f speedup=%.3f maxSampleNs=%.3f under20Ns=%s%n", mode == 0 ? "obstructed" : mode == 1 ? "clearance" : "mixed", previous, optimized, previous / optimized, newTimes[SAMPLES - 1], optimized < 20.0);
        }
    }

    private static void scan(Input[] inputs, boolean fast) {
        double sum = 0.0;
        for (int round = 0; round < REPEATS; round++) for (var input : inputs) sum += fast ? optimized(input) : previous(input);
        checksum = sum;
    }
}