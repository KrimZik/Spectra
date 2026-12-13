package com.krimzik.spectra.math;

import org.junit.jupiter.api.Test;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

class WaveSlabMetricsTest {
    @Test
    void reusedSlabLengthsMatchSolvedCrossingsAcrossAxesAndDirections() {
        var solver = new WaveParallelPathSolver();
        var path = new WaveParallelPathSolver.Path();
        var random = new Random(3127);
        for (int i = 0; i < 6000; i++) {
            int axis = 1 << i % 3;
            double direction = i % 2 == 0 ? 1.0 : -1.0;
            double normal = direction * (10.0 + random.nextDouble() * 4.0);
            double dx = axis == 1 ? normal : random.nextDouble() * 10.0;
            double dy = axis == 2 ? normal : random.nextDouble() * 10.0;
            double dz = axis == 4 ? normal : random.nextDouble() * 10.0;
            double innerSpeed = i % 4 < 2 ? 150.0 : 450.0;
            assertTrue(solver.solveCardinalSlabInto(0, 0, 0, dx, dy, dz, axis, direction * 3.0, direction * 7.0, 300.0, innerSpeed, path));
            var entry = new WavePathGeometry.Point(path.x(0), path.y(0), path.z(0));
            var exit = new WavePathGeometry.Point(path.x(1), path.y(1), path.z(1));
            double inner = entry.distanceTo(exit);
            double outer = entry.distanceTo(new WavePathGeometry.Point(0, 0, 0)) + exit.distanceTo(new WavePathGeometry.Point(dx, dy, dz));
            assertEquals(outer, path.slabOuterLength(), 1.0e-10);
            assertEquals(inner, path.slabInnerLength(), 1.0e-10);
            assertEquals(outer + inner, path.distance(), 1.0e-10);
            assertEquals(outer / 300.0 + inner / innerSpeed, path.delaySeconds(), 1.0e-12);
        }
        assertTrue(WaveParallelPathSolver.solveUniformInto(1, 2, 3, 300, path));
        assertTrue(Double.isNaN(path.slabOuterLength()));
        assertTrue(Double.isNaN(path.slabInnerLength()));
        assertFalse(solver.solveCardinalSlabInto(0, 0, 0, 10, 1, 1, 1, 8, 3, 300, 150, path));
        assertTrue(Double.isNaN(path.slabOuterLength()));
        assertTrue(Double.isNaN(path.slabInnerLength()));
    }
}