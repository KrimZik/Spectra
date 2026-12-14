package com.krimzik.spectra.math;

import org.junit.jupiter.api.Test;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

class WaveDiffractionPointTest {
    private static WavePathGeometry.Point point(double x, double y, double z) {
        return new WavePathGeometry.Point(x, y, z);
    }

    @Test
    void findsStationaryLengthAlongFiniteEdge() {
        var p = WavePathGeometry.diffractionPoint(point(-2, 1, 0), point(4, 7, 0), point(0, 0, 0), point(0, 10, 0));
        assertNotNull(p);
        assertEquals(0, p.x(), 0);
        assertEquals(3, p.y(), 1e-12);
        assertEquals(0, p.z(), 0);
    }

    @Test
    void rejectsEndpointAndDegenerateSolutions() {
        assertNull(WavePathGeometry.diffractionPoint(point(-2, -1, 0), point(4, -7, 0), point(0, 0, 0), point(0, 10, 0)));
        assertNull(WavePathGeometry.diffractionPoint(point(0, 2, 0), point(4, 7, 0), point(0, 0, 0), point(0, 10, 0)));
        assertNull(WavePathGeometry.diffractionPoint(point(-2, 1, 0), point(4, 7, 0), point(0, 0, 0), point(0, 0, 0)));
    }

    @Test
    void blockEdgeSpecializationMatchesGeneralSolver() {
        var random = new Random(711);
        for (int i = 0; i < 250000; i++) {
            int x = random.nextInt(60000001) - 30000000, y = random.nextInt(384) - 64, z = random.nextInt(60000001) - 30000000;
            int axis = random.nextInt(3), length = 1 + random.nextInt(256);
            var start = point(x, y, z);
            var end = point(x + (axis == 0 ? length : 0), y + (axis == 1 ? length : 0), z + (axis == 2 ? length : 0));
            var source = point(x + (random.nextDouble() - 0.5) * length * 3, y + (random.nextDouble() - 0.5) * length * 3, z + (random.nextDouble() - 0.5) * length * 3);
            var receiver = point(x + (random.nextDouble() - 0.5) * length * 3, y + (random.nextDouble() - 0.5) * length * 3, z + (random.nextDouble() - 0.5) * length * 3);
            if (i % 100 == 0) source = start;
            if (i % 101 == 0) receiver = end;
            assertEquals(WavePathGeometry.diffractionPoint(source, receiver, start, end), WavePathGeometry.diffractionPoint(source, receiver, x, y, z, axis, length));
        }
    }

    @Test
    void satisfiesStationaryConditionOnRotatedEdges() {
        var random = new Random(155);
        for (int run = 0; run < 10000; run++) {
            double angle = random.nextDouble() * Math.PI * 2.0;
            double ux = Math.cos(angle), uy = Math.sin(angle);
            double a = 1 + random.nextDouble() * 8, b = 1 + random.nextDouble() * 8;
            double ra = 0.25 + random.nextDouble() * 12, rb = 0.25 + random.nextDouble() * 12;
            var start = point(-13, 5, -7);
            var end = point(start.x() + 10 * ux, start.y() + 10 * uy, start.z());
            var tx = point(start.x() + a * ux - ra * uy, start.y() + a * uy + ra * ux, start.z());
            var rx = point(start.x() + b * ux + rb * uy, start.y() + b * uy - rb * ux, start.z());
            var p = WavePathGeometry.diffractionPoint(tx, rx, start, end);
            assertNotNull(p);
            double t = (p.x() - start.x()) * ux + (p.y() - start.y()) * uy;
            assertEquals((a * rb + b * ra) / (ra + rb), t, 1e-10);
            assertEquals((t - a) / p.distanceTo(tx), (b - t) / p.distanceTo(rx), 1e-10);
            var reverse = WavePathGeometry.diffractionPoint(rx, tx, end, start);
            assertNotNull(reverse);
            assertEquals(0, p.distanceTo(reverse), 1e-10);
        }
    }
}