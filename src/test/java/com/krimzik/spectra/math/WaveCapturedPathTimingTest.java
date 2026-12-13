package com.krimzik.spectra.math;

import org.junit.jupiter.api.Test;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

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
}
