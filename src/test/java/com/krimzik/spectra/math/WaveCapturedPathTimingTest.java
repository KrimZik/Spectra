package com.krimzik.spectra.math;

import org.junit.jupiter.api.Test;

import java.util.Random;
import java.util.Arrays;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class WaveCapturedPathTimingTest {
    @Test
    void movingInteractionTimesSatisfyBackwardTravelEquation() {
        var random = new Random(19383);
        for (int i = 0; i < 10000; i++) {
            double speed = 1 + 1000 * random.nextDouble(), age = random.nextDouble();
            double dx = 1 + random.nextDouble() * 100, dy = random.nextDouble() * 100, dz = random.nextDouble() * 100;
            double ax = speed * (random.nextDouble() - 0.5), ay = speed * (random.nextDouble() - 0.5), az = speed * (random.nextDouble() - 0.5);
            double bx = speed * (random.nextDouble() - 0.5), by = speed * (random.nextDouble() - 0.5), bz = speed * (random.nextDouble() - 0.5);
            double previous = WaveCapturedPathTiming.previousEventAge(age, speed, dx, dy, dz, ax, ay, az, bx, by, bz);
            assertTrue(previous > age);
            double x = dx + ax * previous - bx * age, y = dy + ay * previous - by * age, z = dz + az * previous - bz * age;
            double distance = Math.hypot(Math.hypot(x, y), z);
            assertEquals(distance, speed * (previous - age), 1.0e-10 * Math.max(1.0, distance));
        }
    }

    @Test
    void stableApproachingAndRecedingRootsAndStationaryInterfaces() {
        assertEquals(1.25, WaveCapturedPathTiming.previousEventAge(0, 100, 100, 0, 0, 20, 0, 0, 0, 0, 0), 1e-12);
        assertEquals(100.0 / 120.0, WaveCapturedPathTiming.previousEventAge(0, 100, 100, 0, 0, -20, 0, 0, 0, 0, 0), 1e-12);
        assertEquals(1.5, WaveCapturedPathTiming.previousEventAge(0.5, 100, 100, 0, 0, 0, 0, 0, 0, 0, 0), 1e-12);
        assertTrue(Double.isNaN(WaveCapturedPathTiming.previousEventAge(0, 100, 100, 0, 0, 100, 0, 0, 0, 0, 0)));
    }
    private static double reference(double age, double speed, double dx, double dy, double dz, double ax, double ay, double az, double bx, double by, double bz) {
        if (!(age >= 0.0 && Double.isFinite(age) && speed > 0.0 && Double.isFinite(speed))) return Double.NaN;
        double ux = ax / speed, uy = ay / speed, uz = az / speed;
        double u2 = Math.fma(ux, ux, Math.fma(uy, uy, uz * uz));
        if (!(u2 < 1.0)) return Double.NaN;
        double x = Math.fma(ax - bx, age, dx) / speed, y = Math.fma(ay - by, age, dy) / speed, z = Math.fma(az - bz, age, dz) / speed;
        double r = Math.hypot(Math.hypot(x, y), z);
        double dot = Math.fma(x, ux, Math.fma(y, uy, z * uz));
        double root = Math.hypot(dot, Math.sqrt(1.0 - u2) * r);
        double time = dot < 0.0 ? r * (r / (root - dot)) : (root + dot) / (1.0 - u2);
        double result = age + time;
        return time > 0.0 && Double.isFinite(result) ? result : Double.NaN;
    }

    private record Input(double age, double speed, double dx, double dy, double dz, double ax, double ay, double az, double bx, double by, double bz) {
        double solve(boolean optimized) {
            return optimized ? WaveCapturedPathTiming.previousEventAge(age, speed, dx, dy, dz, ax, ay, az, bx, by, bz) : reference(age, speed, dx, dy, dz, ax, ay, az, bx, by, bz);
        }
    }

    @Test
    void squaredRootFastPathMatchesScaledReference() {
        var random = new Random(7431);
        for (int i = 0; i < 300000; i++) {
            double speed = Math.scalb(1.0 + random.nextDouble(), random.nextInt(1801) - 900);
            double scale = Math.scalb(1.0 + random.nextDouble(), random.nextInt(1801) - 900);
            double age = i % 3 == 0 ? 0.0 : Math.scalb(random.nextDouble(), random.nextInt(1801) - 900);
            double ax = (random.nextDouble() - 0.5) * speed, ay = (random.nextDouble() - 0.5) * speed, az = (random.nextDouble() - 0.5) * speed;
            if (i % 5 == 0) { ax = Math.copySign(Math.nextDown(speed), ax); ay = az = 0.0; }
            var input = new Input(age, speed, scale * (random.nextDouble() - 0.5), scale * (random.nextDouble() - 0.5), scale * (random.nextDouble() - 0.5), ax, ay, az, (random.nextDouble() - 0.5) * speed, (random.nextDouble() - 0.5) * speed, (random.nextDouble() - 0.5) * speed);
            double expected = input.solve(false), actual = input.solve(true);
            if (Double.isNaN(expected)) assertTrue(Double.isNaN(actual));
            else assertEquals(expected, actual, Math.max(16.0 * Math.ulp(expected), Math.abs(expected) * 1.0e-14));
        }
    }

    private static volatile double checksum;

    @Test
    void measureCapturedTiming() {
        assumeTrue("1".equals(System.getenv("SPECTRA_DIFFRACTION_BENCH")), "Set SPECTRA_DIFFRACTION_BENCH=1 to measure propagation timing");
        var random = new Random(177);
        var inputs = new Input[4096];
        for (int layout = 0; layout < 3; layout++) {
            for (int i = 0; i < inputs.length; i++) {
                double speed = layout == 2 ? 343.0 : 299792458.0;
                double ax = layout == 0 ? 0.0 : random.nextDouble() * 200 - 100, ay = layout == 0 ? 0.0 : random.nextDouble() * 200 - 100, az = layout == 0 ? 0.0 : random.nextDouble() * 200 - 100;
                inputs[i] = new Input(random.nextDouble() / speed, speed, 1 + random.nextDouble() * 50, random.nextDouble() * 50, random.nextDouble() * 50, ax, ay, az, random.nextDouble() * 200 - 100, random.nextDouble() * 200 - 100, random.nextDouble() * 200 - 100);
            }
            double[] before = new double[9], after = new double[9];
            for (int sample = -8; sample < 9; sample++) for (int pass = 0; pass < 2; pass++) {
                boolean optimized = ((sample + pass) & 1) == 0;
                double sum = 0.0;
                long start = System.nanoTime();
                for (int repeat = 0; repeat < 32; repeat++) for (var input : inputs) sum += input.solve(optimized);
                double elapsed = (System.nanoTime() - start) / (32.0 * inputs.length);
                checksum = sum;
                if (sample >= 0) (optimized ? after : before)[sample] = elapsed;
            }
            Arrays.sort(before);
            Arrays.sort(after);
            System.out.printf(Locale.ROOT, "[SPECTRA-CAPTURED-TIMING] layout=%d previousNs=%.3f optimizedNs=%.3f speedup=%.3f maxSampleNs=%.3f%n", layout, before[4], after[4], before[4] / after[4], after[8]);
        }
    }
}
