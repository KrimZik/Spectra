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
        var surfaces = WavePathSolver.prepareSurfaces(List.of(new WavePathSolver.Surface(p(0, 0, 0), p(0, 1, 0), p(1, 0, 0), p(0, 0, 1), 8, 8, 0.8), new WavePathSolver.Surface(p(-4, 2, 0), p(1, 0, 0), p(0, 1, 0), p(0, 0, 1), 8, 8, -0.7), new WavePathSolver.Surface(p(4, 2, 0), p(-1, 0, 0), p(0, 1, 0), p(0, 0, 1), 8, 8, 0.6), new WavePathSolver.Surface(p(0, 5, 0), p(0, -1, 0), p(1, 0, 0), p(0, 0, 1), 8, 8, 0.8), new WavePathSolver.Surface(p(0, 2, 4), p(0, 0, -1), p(1, 0, 0), p(0, 1, 0), 8, 8, 0.7), new WavePathSolver.Surface(p(0, 2, -4), p(0, 0, 1), p(1, 0, 0), p(0, 1, 0), 8, 8, 0.5), new WavePathSolver.Surface(p(0, -3, 0), p(0, 1, 0), p(1, 0, 0), p(0, 0, 1), 8, 8, 0.4)));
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
                assertEquals(cap == 1 ? 11 : 17, lines.size());
                assertTrue(lines.subList(1, lines.size() - 1).stream().allMatch(line -> line.contains("pairs=6565") && line.contains("mismatches=0")));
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
                assertEquals(surfaces.planeCount() == 0 ? 14 : 17, lines.size());
                assertTrue(lines.subList(1, lines.size() - 1).stream().allMatch(line -> line.contains("mismatches=0")));
                assertTrue(lines.getLast().contains("zeroDirectLoss=true"));
            }
        }
    }

    @Test
    void sharedGeometryRefillsWithChangingSourceRows() {
        double q = Math.sqrt(0.5);
        var surfaces = WavePathSolver.prepareSurfaces(List.of(new WavePathSolver.Surface(p(0, 0, 0), p(0, 1, 0), p(1, 0, 0), p(0, 0, 1), 4, 4, 0.8), new WavePathSolver.Surface(p(0, 2, 0), p(1, 0, 0), p(0, 1, 0), p(0, 0, 1), 1, 1, 0.7), new WavePathSolver.Surface(p(3, 1, 3), p(q, 0, q), p(q, 0, -q), p(0, 1, 0), 8, 8, -0.6)));
        var receivers = points(65, 273L);
        var geometry = new WavePathSolver.ReceiverGeometry(surfaces, receivers);
        geometry.refresh();
        var reused = new WavePathSolver.PreparedBatch(geometry, 16);
        var sources = new WavePathSolver.BatchSource[16];
        var expected = new WavePathSolver.BatchOutput(sources.length * receivers.length);
        var actual = new WavePathSolver.BatchOutput(expected.paths.length);
        WavePathSolver.PathTransmission transmission = (a, b) -> a.x() > 1.0 && b.x() < 0.0 ? Double.NaN : 0.8;
        for (int frame = 0; frame < 20; frame++) {
            var positions = points(sources.length, 391L + frame);
            for (int i = 0; i < sources.length; i++) {
                var point = positions[i];
                sources[i] = new WavePathSolver.BatchSource(p(point.x() + (frame % 3 - 1) * 5, point.y(), point.z()), 400e6 + i * 10e6, 299_792_458.0, 0.5 + i * 0.1, i * 0.3);
            }
            var fresh = WavePathSolver.prepareRegionBatch(surfaces, sources, receivers);
            reused.refill(sources);
            assertTrue(java.util.Arrays.equals(fresh.receiverSides, reused.receiverSides));
            assertTrue(java.util.Arrays.equals(fresh.sourceSides, reused.sourceSides));
            assertTrue(java.util.Arrays.equals(fresh.mirrorX, reused.mirrorX));
            assertTrue(java.util.Arrays.equals(fresh.mirrorY, reused.mirrorY));
            assertTrue(java.util.Arrays.equals(fresh.mirrorZ, reused.mirrorZ));
            assertTrue(java.util.Arrays.deepEquals(fresh.regionPlanes, reused.regionPlanes));
            assertTrue(fresh.indexedPlaneChecks == reused.indexedPlaneChecks);
            var lists = reused.regionPlanes.clone();
            reused.refill(sources);
            for (int i = 0; i < lists.length; i++) assertTrue(lists[i] == reused.regionPlanes[i]);
            for (int cap : new int[]{1, 4, 8}) {
                long a = WavePathSolver.evaluateFusedRows(surfaces, sources, receivers, fresh, cap, transmission, false, expected);
                long b = WavePathSolver.evaluateFusedRows(surfaces, sources, receivers, reused, cap, transmission, false, actual);
                assertTrue(a == b);
                assertTrue(java.util.Arrays.equals(expected.paths, actual.paths));
                assertTrue(java.util.Arrays.equals(expected.amplitude, actual.amplitude));
                assertTrue(java.util.Arrays.equals(expected.phase, actual.phase));
                assertTrue(java.util.Arrays.equals(expected.power, actual.power));
            }
        }
    }

    @Test
    void regionalDominanceCertifiesAndRetriesWithoutChangingResults() {
        var faces = new ArrayList<WavePathSolver.Surface>();
        for (int x = 2; x < 14; x++) {
            faces.add(new WavePathSolver.Surface(p(x, 2, 0), p(1, 0, 0), p(0, 1, 0), p(0, 0, 1), 8, 8, x <= 4 ? 0.9 : 0.3));
        }
        double q = Math.sqrt(0.5);
        faces.add(new WavePathSolver.Surface(p(9, 2, 9), p(q, 0, q), p(q, 0, -q), p(0, 1, 0), 8, 8, -0.2));
        var surfaces = WavePathSolver.prepareSurfaces(faces);
        var receivers = points(65, 513L);
        var geometry = new WavePathSolver.ReceiverGeometry(surfaces, receivers);
        geometry.refresh();
        var batch = new WavePathSolver.PreparedBatch(geometry, 16);
        var sources = new WavePathSolver.BatchSource[16];
        for (int i = 0; i < sources.length; i++) sources[i] = new WavePathSolver.BatchSource(p(0.01 * i, 2, 0), 915e6, 299_792_458.0, 1, 0);
        var reference = new WavePathSolver.BatchOutput(batch.pairCount());
        var optimized = new WavePathSolver.BatchOutput(batch.pairCount());
        for (int reject : new int[]{0, 1, 2}) {
            WavePathSolver.PathTransmission transmission = new WavePathSolver.PathTransmission() {
                public double factor(WavePathGeometry.Point a, WavePathGeometry.Point b) { return 1.0; }
                public double reflectedFactor(WavePathGeometry.Point a, double x, double y, double z, WavePathGeometry.Point b, double first, double second) {
                    return reject != 0 && x < 4.5 ? (reject == 1 ? Double.NaN : 0.0) : 1.0;
                }
            };
            batch.refill(sources);
            WavePathSolver.evaluateFusedRows(surfaces, sources, receivers, batch, 4, transmission, true, reference);
            WavePathSolver.evaluateFusedRows(surfaces, sources, receivers, batch, 4, transmission, true, optimized, true);
            assertTrue(batch.dominancePairs > 0);
            assertTrue(reject != 0 ? batch.dominanceRetries > 0 : batch.dominanceRetries == 0);
            if (reject == 0) assertTrue(batch.dominanceSavedChecks > 0);
            assertTrue(java.util.Arrays.equals(reference.paths, optimized.paths));
            assertTrue(java.util.Arrays.equals(reference.amplitude, optimized.amplitude));
            assertTrue(java.util.Arrays.equals(reference.phase, optimized.phase));
            assertTrue(java.util.Arrays.equals(reference.power, optimized.power));
            for (int i = 0; i < sources.length; i++) for (int j = 0; j < receivers.length; j++) {
                var source = sources[i];
                var result = WavePathSolver.evaluatePrepared(source.position(), receivers[j], source.frequencyHz(), source.propagationSpeed(), source.amplitude(), source.phaseRadians(), 4, surfaces, transmission);
                int slot = i * receivers.length + j;
                assertEquals(result.paths(), optimized.paths[slot]);
                assertTrue(Double.doubleToLongBits(result.amplitude()) == Double.doubleToLongBits(optimized.amplitude[slot]));
                assertTrue(Double.doubleToLongBits(result.phaseRadians()) == Double.doubleToLongBits(optimized.phase[slot]));
                assertTrue(Double.doubleToLongBits(result.power()) == Double.doubleToLongBits(optimized.power[slot]));
            }
        }
    }

    @Test
    void regionalDominancePreservesEqualScoreOrder() {
        var surfaces = WavePathSolver.prepareSurfaces(List.of(new WavePathSolver.Surface(p(0, 0, 2), p(0, 0, 1), p(1, 0, 0), p(0, 1, 0), 4, 4, -0.9), new WavePathSolver.Surface(p(-2, 0, 0), p(1, 0, 0), p(0, 1, 0), p(0, 0, 1), 4, 4, 0.9), new WavePathSolver.Surface(p(0, 0, -2), p(0, 0, 1), p(1, 0, 0), p(0, 1, 0), 4, 4, -0.9), new WavePathSolver.Surface(p(2, 0, 0), p(1, 0, 0), p(0, 1, 0), p(0, 0, 1), 4, 4, 0.9), new WavePathSolver.Surface(p(8, 0, 0), p(1, 0, 0), p(0, 1, 0), p(0, 0, 1), 4, 4, 0.2), new WavePathSolver.Surface(p(0, 0, 9), p(0, 0, 1), p(1, 0, 0), p(0, 1, 0), 4, 4, 0.2), new WavePathSolver.Surface(p(0, 8, 0), p(0, 1, 0), p(1, 0, 0), p(0, 0, 1), 4, 4, 0.2)));
        var origin = p(0, 0, 0);
        var receivers = new WavePathGeometry.Point[33];
        java.util.Arrays.fill(receivers, origin);
        var source = new WavePathSolver.BatchSource(origin, 915e6, 299_792_458.0, 1, 0);
        var sources = new WavePathSolver.BatchSource[]{source};
        var geometry = new WavePathSolver.ReceiverGeometry(surfaces, receivers);
        geometry.refresh();
        var batch = new WavePathSolver.PreparedBatch(geometry, 1);
        var output = new WavePathSolver.BatchOutput(receivers.length);
        batch.refill(sources);
        WavePathSolver.PathTransmission transmission = (a, b) -> 1.0;
        WavePathSolver.evaluateFusedRows(surfaces, sources, receivers, batch, 4, transmission, true, output, true);
        assertTrue(receivers.length == batch.dominancePairs);
        assertTrue(batch.dominanceRetries == 0);
        var result = WavePathSolver.evaluatePrepared(origin, origin, source.frequencyHz(), source.propagationSpeed(), 1, 0, 4, surfaces, transmission);
        for (int i = 0; i < receivers.length; i++) {
            assertEquals(result.paths(), output.paths[i]);
            assertTrue(Double.doubleToLongBits(result.amplitude()) == Double.doubleToLongBits(output.amplitude[i]));
            assertTrue(Double.doubleToLongBits(result.phaseRadians()) == Double.doubleToLongBits(output.phase[i]));
            assertTrue(Double.doubleToLongBits(result.power()) == Double.doubleToLongBits(output.power[i]));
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