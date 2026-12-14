package com.krimzik.spectra.math;

import com.krimzik.spectra.math.WavePathGeometry.Point;
import org.junit.jupiter.api.Test;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

class WavePerpendicularDiffractionTest {
    private static Point point(int firstAxis, int secondAxis, double first, double second, double third) {
        double[] values = new double[3];
        values[firstAxis] = first;
        values[secondAxis] = second;
        values[3 - firstAxis - secondAxis] = third;
        return new Point(values[0], values[1], values[2]);
    }

    @Test
    void recoversKnownStationaryPointsInEveryAxisOrder() {
        var random = new Random(912);
        var positions = new double[2];
        var reversed = new double[2];
        double maximumError = 0.0;
        for (int i = 0; i < 30000; i++) {
            int firstAxis = i % 3, secondAxis = (firstAxis + 1 + (i / 3 % 2)) % 3;
            double x = random.nextDouble() * 20.0 - 10.0, y = random.nextDouble() * 20.0 - 10.0, z = i % 4 == 0 ? 0.0 : random.nextDouble() * 10.0 + 0.5;
            double distance = Math.sqrt(x * x + y * y + z * z);
            double ux = -x / distance, uy = y / distance;
            double transverse1 = Math.hypot(y, z) / distance, transverse2 = Math.hypot(x, z) / distance;
            double length1 = 0.1 + random.nextDouble() * 24.0, length3 = 0.1 + random.nextDouble() * 24.0;
            double angle1 = random.nextDouble() * Math.PI * 2.0, angle3 = random.nextDouble() * Math.PI * 2.0;
            var source = point(firstAxis, secondAxis, x - ux * length1, -transverse1 * Math.cos(angle1) * length1, -transverse1 * Math.sin(angle1) * length1);
            var receiver = point(firstAxis, secondAxis, transverse2 * Math.cos(angle3) * length3, y + uy * length3, z + transverse2 * Math.sin(angle3) * length3);
            var first = point(firstAxis, secondAxis, -12.0, 0.0, 0.0);
            var second = point(firstAxis, secondAxis, 0.0, -12.0, z);
            assertTrue(WavePathGeometry.perpendicularDiffractionPositions(source, receiver, first, firstAxis, 24.0, second, secondAxis, 24.0, positions));
            assertTrue(WavePathGeometry.perpendicularDiffractionPositions(receiver, source, second, secondAxis, 24.0, first, firstAxis, 24.0, reversed));
            maximumError = Math.max(maximumError, Math.max(Math.abs(positions[0] - x), Math.abs(positions[1] - y)));
            assertEquals(x, positions[0], 2.0e-8);
            assertEquals(y, positions[1], 2.0e-8);
            assertEquals(positions[0], reversed[1], 2.0e-8);
            assertEquals(positions[1], reversed[0], 2.0e-8);
        }
        System.out.printf(java.util.Locale.ROOT, "[SPECTRA-PERPENDICULAR-DIFFRACTION] cases=30000 maxPositionError=%.5g%n", maximumError);
    }

    @Test
    void rejectsIntersectingPathAndOutOfRangePointsWithoutChangingOutput() {
        var source = new Point(0.0, 2.0, 0.0);
        var receiver = new Point(2.0, 0.0, 0.0);
        var first = new Point(-5.0, 0.0, 0.0);
        var second = new Point(0.0, -5.0, 0.0);
        var positions = new double[]{17.0, 18.0};
        assertFalse(WavePathGeometry.perpendicularDiffractionPositions(source, receiver, first, 0, 10.0, second, 1, 10.0, positions));
        assertFalse(WavePathGeometry.perpendicularDiffractionPositions(source, receiver, first, 0, 10.0, second, 0, 10.0, positions));
        assertFalse(WavePathGeometry.perpendicularDiffractionPositions(source, receiver, new Point(2.0, 0.0, 0.0), 0, 2.0, new Point(0.0, -5.0, 2.0), 1, 10.0, positions));
        assertEquals(17.0, positions[0], 0.0);
        assertEquals(18.0, positions[1], 0.0);
        assertTrue(WavePathGeometry.perpendicularDiffractionPositions(source, receiver, first, 0, 10.0, new Point(0.0, -5.0, 2.0), 1, 10.0, positions));
        assertEquals(0.0, positions[0], 0.0);
        assertEquals(0.0, positions[1], 0.0);
    }
}
