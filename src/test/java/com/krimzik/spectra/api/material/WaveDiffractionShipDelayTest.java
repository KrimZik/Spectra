package com.krimzik.spectra.api.material;

import com.krimzik.spectra.api.motion.FrequencyMotionSnapshot;
import com.krimzik.spectra.math.WaveCapturedPathTiming;
import com.krimzik.spectra.math.WavePathGeometry;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Locale;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class WaveDiffractionShipDelayTest {
    private static volatile double checksum;

    private record Input(double speed, FrequencyMotionSnapshot source, FrequencyMotionSnapshot receiver, WavePathGeometry.Point edge, WavePathGeometry.Point velocity) {
        double previous() {
            double age = WaveCapturedPathTiming.previousEventAge(0.0, speed, receiver.x() - edge.x(), receiver.y() - edge.y(), receiver.z() - edge.z(), velocity.x(), velocity.y(), velocity.z(), receiver.vx(), receiver.vy(), receiver.vz());
            return WaveCapturedPathTiming.previousEventAge(age, speed, edge.x() - source.x(), edge.y() - source.y(), edge.z() - source.z(), source.vx(), source.vy(), source.vz(), velocity.x(), velocity.y(), velocity.z());
        }

        double optimized() {
            return WaveDiffractionPaths.movingEdgeDelay(speed, source, receiver, edge, velocity);
        }
    }

    private static FrequencyMotionSnapshot motion(Random random, double x, double y, double z) {
        return new FrequencyMotionSnapshot(x, y, z, random.nextDouble() * 100.0 - 50.0, random.nextDouble() * 100.0 - 50.0, random.nextDouble() * 100.0 - 50.0);
    }

    @Test
    void distanceSpaceTimingMatchesExistingTwoLegEquation() {
        var random = new Random(172);
        for (int i = 0; i < 300000; i++) {
            double speed = i % 3 == 0 ? 299792458.0 : i % 3 == 1 ? 343.0 : Math.scalb(1.0 + random.nextDouble(), random.nextInt(1801) - 900);
            double scale = i % 4 == 0 ? Math.scalb(1.0 + random.nextDouble(), random.nextInt(1801) - 900) : 100.0;
            double[] d = new double[6], v = new double[9];
            for (int j = 0; j < d.length; j++) d[j] = (random.nextDouble() - 0.5) * scale;
            for (int j = 0; j < v.length; j++) v[j] = (random.nextDouble() - 0.5) * speed * (i % 5 == 0 ? 3.0 : 0.4);
            if (i % 17 == 0) d[3] = d[4] = d[5] = 0.0;
            if (i % 19 == 0) d[0] = d[1] = d[2] = 0.0;
            if (i % 23 == 0) v[0] = Math.nextDown(speed);
            if (i % 29 == 0) v[3] = Double.NaN;
            double age = WaveCapturedPathTiming.previousEventAge(0.0, speed, d[0], d[1], d[2], v[3], v[4], v[5], v[6], v[7], v[8]);
            double expected = WaveCapturedPathTiming.previousEventAge(age, speed, d[3], d[4], d[5], v[0], v[1], v[2], v[3], v[4], v[5]);
            double actual = WaveCapturedPathTiming.twoLegEventAge(speed, d[0], d[1], d[2], d[3], d[4], d[5], v[0], v[1], v[2], v[3], v[4], v[5], v[6], v[7], v[8]);
            if (Double.isNaN(expected)) assertTrue(Double.isNaN(actual));
            else assertEquals(expected, actual, Math.max(16.0 * Math.ulp(expected), Math.abs(expected) * 1.0e-14));
        }
    }

    @Test
    void degenerateSecondLegUsesOriginalTiming() {
        double speed = 343.0;
        double age = WaveCapturedPathTiming.previousEventAge(0.0, speed, 10.0, 2.0, 3.0, 10.0, 0.0, 0.0, 5.0, 0.0, 0.0);
        for (int i = -16; i <= 16; i++) {
            double dx = -10.0 * age + i * Math.ulp(10.0 * age);
            double expected = WaveCapturedPathTiming.previousEventAge(age, speed, dx, 0.0, 0.0, 20.0, 0.0, 0.0, 10.0, 0.0, 0.0);
            double actual = WaveCapturedPathTiming.twoLegEventAge(speed, 10.0, 2.0, 3.0, dx, 0.0, 0.0, 20.0, 0.0, 0.0, 10.0, 0.0, 0.0, 5.0, 0.0, 0.0);
            if (Double.isNaN(expected)) assertTrue(Double.isNaN(actual));
            else assertEquals(expected, actual, 0.0);
        }
    }

    @Test
    void measureTwoLegDelay() {
        assumeTrue("1".equals(System.getenv("SPECTRA_DIFFRACTION_BENCH")), "Set SPECTRA_DIFFRACTION_BENCH=1 to measure diffraction mathematics");
        var random = new Random(177);
        var inputs = new Input[4096];
        for (int layout = 0; layout < 3; layout++) {
            double speed = layout == 1 ? 343.0 : 299792458.0;
            for (int i = 0; i < inputs.length; i++) {
                var source = motion(random, 3.0, -1.0, 4.0);
                var receiver = layout == 2 ? motion(random, random.nextDouble() * 50.0 - 25.0, random.nextDouble() * 50.0 - 25.0, random.nextDouble() * 50.0 - 25.0) : motion(random, -1.0, 3.0, 4.0);
                var edge = new WavePathGeometry.Point(0.0, 0.0, 4.0);
                var velocity = new WavePathGeometry.Point(random.nextDouble() * 100.0 - 50.0, random.nextDouble() * 100.0 - 50.0, random.nextDouble() * 100.0 - 50.0);
                inputs[i] = new Input(speed, source, receiver, edge, velocity);
                double expected = inputs[i].previous();
                assertEquals(expected, inputs[i].optimized(), Math.abs(expected) * 1.0e-14);
            }
            double[] before = new double[9], after = new double[9];
            for (int sample = -10; sample < 9; sample++) for (int pass = 0; pass < 2; pass++) {
                boolean optimized = ((sample + pass) & 1) == 0;
                double sum = 0.0;
                long start = System.nanoTime();
                if (optimized) for (int repeat = 0; repeat < 64; repeat++) for (var input : inputs) sum += input.optimized();
                else for (int repeat = 0; repeat < 64; repeat++) for (var input : inputs) sum += input.previous();
                double elapsed = (System.nanoTime() - start) / (64.0 * inputs.length);
                checksum = sum;
                if (sample >= 0) (optimized ? after : before)[sample] = elapsed;
            }
            Arrays.sort(before);
            Arrays.sort(after);
            System.out.printf(Locale.ROOT, "[SPECTRA-DIFFRACTION-SHIP-DELAY-COMPARE] layout=%d previousNs=%.3f optimizedNs=%.3f speedup=%.3f maxSampleNs=%.3f under20Ns=%b%n", layout, before[4], after[4], before[4] / after[4], after[8], after[4] <= 20.0);
        }
    }
}
