package com.krimzik.spectra.math;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WavePathMaterialBatchBenchmarkTest {
    @Test
    void tiledBenchmarkMatchesIndividualSolver() throws Exception {
        var surfaces = WavePathSolver.prepareSurfaces(List.of(
                new WavePathSolver.Surface(p(0, 0, 0), p(0, 1, 0), p(1, 0, 0), p(0, 0, 1), 8, 8, 0.8),
                new WavePathSolver.Surface(p(-4, 2, 0), p(1, 0, 0), p(0, 1, 0), p(0, 0, 1), 8, 8, -0.7),
                new WavePathSolver.Surface(p(4, 2, 0), p(-1, 0, 0), p(0, 1, 0), p(0, 0, 1), 8, 8, 0.6),
                new WavePathSolver.Surface(p(0, 5, 0), p(0, -1, 0), p(1, 0, 0), p(0, 0, 1), 8, 8, 0.8),
                new WavePathSolver.Surface(p(0, 2, 4), p(0, 0, -1), p(1, 0, 0), p(0, 1, 0), 8, 8, 0.7),
                new WavePathSolver.Surface(p(0, 2, -4), p(0, 0, 1), p(1, 0, 0), p(0, 1, 0), 8, 8, 0.5),
                new WavePathSolver.Surface(p(0, -3, 0), p(0, 1, 0), p(1, 0, 0), p(0, 0, 1), 8, 8, 0.4)));
        var tx = points(101, 193L);
        var rx = points(65, 397L);
        for (int workers : new int[]{1, 6}) {
            for (int cap : new int[]{1, 4, 8}) {
                var lines = new ArrayList<String>();
                WavePathMaterialBatchBenchmark.run(surfaces, tx, rx, 915e6, 299_792_458.0, cap, workers, () -> new WavePathSolver.PathTransmission() {
                    private final Thread owner = Thread.currentThread();

                    public double factor(WavePathGeometry.Point from, WavePathGeometry.Point to) {
                        if (Thread.currentThread() != owner) throw new IllegalStateException("Shared mutable transmission");
                        return from.x() > 0.7 && to.x() < -0.7 ? Double.NaN : Math.exp(-0.1 * from.distanceTo(to));
                    }

                    public double reflectedFactor(WavePathGeometry.Point from, double x, double y, double z, WavePathGeometry.Point to, double first, double second) {
                        if (Thread.currentThread() != owner) throw new IllegalStateException("Shared mutable transmission");
                        return x < -3.0 ? Double.NaN : Math.exp(-0.1 * (first + second));
                    }
                }, lines::add);
                assertEquals(11, lines.size());
                assertTrue(lines.subList(1, 10).stream().allMatch(line -> line.contains("pairs=6565") && line.contains("mismatches=0")));
                assertTrue(lines.getLast().contains("SUMMARY pairs=6565"));
            }
        }
    }

    @Test
    void directOnlyAndProvenZeroLossMatchReference() throws Exception {
        var tx = points(101, 193L);
        var rx = points(65, 397L);
        for (int size : new int[]{13, 101}) {
            var sources = java.util.Arrays.copyOf(tx, size);
            for (var surfaces : List.of(WavePathSolver.prepareSurfaces(List.of()), WavePathSolver.prepareSurfaces(List.of(new WavePathSolver.Surface(p(0, 0, 0), p(0, 1, 0), p(1, 0, 0), p(0, 0, 1), 8, 8, -0.8))))) {
                var lines = new ArrayList<String>();
                WavePathMaterialBatchBenchmark.run(surfaces, sources, rx, 915e6, 299_792_458.0, 4, 6, () -> (from, to) -> 1.0, true, lines::add);
                assertEquals(14, lines.size());
                assertTrue(lines.subList(1, 13).stream().allMatch(line -> line.contains("mismatches=0")));
                assertTrue(lines.getLast().contains("zeroDirectLoss=true"));
            }
        }
    }

    private static WavePathGeometry.Point[] points(int size, long seed) {
        var random = new Random(seed);
        var points = new WavePathGeometry.Point[size];
        for (int i = 0; i < size; i++) points[i] = p(random.nextDouble() * 2 - 1, 1 + random.nextDouble(), random.nextDouble() * 2 - 1);
        return points;
    }

    private static WavePathGeometry.Point p(double x, double y, double z) {
        return new WavePathGeometry.Point(x, y, z);
    }
}