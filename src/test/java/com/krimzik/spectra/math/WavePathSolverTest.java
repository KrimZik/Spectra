package com.krimzik.spectra.math;

import org.junit.jupiter.api.Test;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class WavePathSolverTest {
    private static WavePathGeometry.Point p(double x, double y, double z) {
        return new WavePathGeometry.Point(x, y, z);
    }

    private static WavePathSolver.Surface floor(double coefficient) {
        return new WavePathSolver.Surface(p(0, 0, 0), p(0, 1, 0), p(1, 0, 0), p(0, 0, 1), 20, 20, coefficient);
    }

    @Test
    void packedSelectedPathsMatchIndependentSearchAtEveryDepth() {
        record Arrival(List<WavePathSolver.Bounce> bounces, double amplitude, double delay, double phase) {}
        var surfaces = new java.util.ArrayList<WavePathSolver.Surface>();
        for (double x : new double[]{0.0, 16.0}) for (int y = 0; y < 16; y++) for (int z = 0; z < 16; z++) surfaces.add(new WavePathSolver.Surface(p(x, y + 0.5, z + 0.5), p(1, 0, 0), p(0, 1, 0), p(0, 0, 1), 0.5, 0.5, -0.7));
        surfaces.add(new WavePathSolver.Surface(p(8, 8, 0), p(0, 0, 1), p(1, 0, 0), p(0, 1, 0), 8, 8, 0.65));
        var prepared = WavePathSolver.prepareSurfaces(surfaces);
        var actual = new java.util.ArrayList<Arrival>();
        var collector = new WavePathSolver.SelectedPathArrivalConsumer() {
            @Override
            public void accept(List<WavePathSolver.Bounce> bounces, double amplitude, double delay, double phase) {
                if (!bounces.isEmpty()) actual.add(new Arrival(List.copyOf(bounces), amplitude, delay, phase));
            }

            @Override
            public void acceptSingle(int index, double x, double y, double z, double amplitude, double delay, double phase) {
                if (index >= 0) accept(List.of(new WavePathSolver.Bounce(index, p(x, y, z))), amplitude, delay, phase);
            }

            @Override
            public void acceptSelected(int depth, int[] indices, double[] coordinates, int offset, double amplitude, double delay, double phase) {
                var bounces = new java.util.ArrayList<WavePathSolver.Bounce>(depth);
                for (int i = 0; i < depth; i++) {
                    int k = offset + i;
                    var point = p(coordinates[k * 3], coordinates[k * 3 + 1], coordinates[k * 3 + 2]);
                    var bounce = new WavePathSolver.Bounce(indices[k], point);
                    assertEquals(prepared.jointPlaneIndex(bounce), prepared.jointPlaneIndex(indices[k], point.x(), point.y(), point.z(), true));
                    bounces.add(bounce);
                }
                accept(bounces, amplitude, delay, phase);
            }
        };
        var random = new java.util.Random(134);
        for (int i = 0; i < 128; i++) {
            var source = p(1 + random.nextDouble() * 14, 1 + random.nextDouble() * 14, 1 + random.nextDouble() * 14);
            var receiver = p(1 + random.nextDouble() * 14, 1 + random.nextDouble() * 14, 1 + random.nextDouble() * 14);
            for (int depth = 1; depth <= 3; depth++) for (int limit : new int[]{2, 4, 8}) {
                var expected = new java.util.ArrayList<Arrival>();
                actual.clear();
                WavePathSolver.visitPreparedWithBounces(source, receiver, 915e6, 3e8, 1.0, 0.2, limit, depth, prepared, (a, b) -> 1.0, 0.0, 0.0, (bounces, amplitude, delay, phase) -> {
                    if (!bounces.isEmpty()) expected.add(new Arrival(List.copyOf(bounces), amplitude, delay, phase));
                });
                WavePathSolver.visitPreparedWithBounces(source, receiver, 915e6, 3e8, 1.0, 0.2, limit, depth, prepared, (WavePathSolver.CoordinateTransmission) (ax, ay, az, bx, by, bz, distance) -> 1.0, 0.0, 0.0, collector);
                assertEquals(expected, actual);
            }
        }
    }

    @Test
    void primitiveReceptionOutputMatchesScalarAndClearsRejectedLanes() {
        var accumulator = new WaveMultipathMath.Accumulator();
        var output = new WavePathSolver.BatchOutput(16);
        var random = new java.util.Random(781);
        for (int round = 0; round < 128; round++) {
            output.clear();
            for (int lane = 0; lane < output.size(); lane++) {
                if ((round + lane) % 3 == 0) continue;
                accumulator.reset();
                for (int j = 0; j < (round + lane) % 8; j++) accumulator.add(random.nextDouble(), 915.0e6, random.nextDouble() * 1.0e-7, random.nextDouble());
                var scalar = WavePathSolver.finishReception(accumulator);
                WavePathSolver.finishReception(accumulator, output, lane);
                assertEquals(scalar.paths(), output.pathsAt(lane));
                assertEquals(scalar.amplitude(), output.amplitudeAt(lane), 0.0);
                assertEquals(scalar.phaseRadians(), output.phaseAt(lane), 0.0);
                assertEquals(scalar.power(), output.powerAt(lane), 0.0);
            }
            for (int lane = 0; lane < output.size(); lane++) if ((round + lane) % 3 == 0) assertEquals(-1, output.pathsAt(lane));
        }
    }

    @Test
    void directOnlyDoesNotEvaluateAlternativePaths() {
        AtomicInteger calls = new AtomicInteger();
        var result = WavePathSolver.evaluate(p(-3, 3, 0), p(3, 3, 0), 100.0, 300.0, 6.0, 0.0, 1, List.of(floor(1.0)), (a, b) -> { calls.incrementAndGet(); return 1.0; });
        assertEquals(1, calls.get());
        assertEquals(1, result.paths());
        assertEquals(1.0, result.amplitude(), 1e-12);
    }

    @Test
    void oneReflectionCombinesCoherently() {
        var result = WavePathSolver.evaluate(p(-3, 3, 0), p(3, 3, 0), 100.0, 300.0, 6.0, 0.0, 2, List.of(floor(1.0)), (a, b) -> 1.0);
        assertEquals(2, result.paths());
        double bounceDistance = Math.sqrt(72.0);
        double reflectedAmplitude = 6.0 / bounceDistance;
        double difference = 2.0 * Math.PI * 100.0 * (bounceDistance - 6.0) / 300.0;
        assertEquals(Math.sqrt(1.0 + reflectedAmplitude * reflectedAmplitude + 2.0 * reflectedAmplitude * Math.cos(difference)), result.amplitude(), 1e-12);
    }

    @Test
    void negativeReflectionCoefficientReversesPhase() {
        var positive = WavePathSolver.evaluate(p(-3, 3, 0), p(3, 3, 0), 100.0, 300.0, 6.0, 0.0, 2, List.of(floor(1.0)), (a, b) -> 1.0);
        var negative = WavePathSolver.evaluate(p(-3, 3, 0), p(3, 3, 0), 100.0, 300.0, 6.0, 0.0, 2, List.of(floor(-1.0)), (a, b) -> 1.0);
        assertTrue(Math.abs(positive.power() - negative.power()) > 0.1);
    }

    @Test
    void patchClippingRejectsReflectionOutsideSurface() {
        var small = new WavePathSolver.Surface(p(0, 0, 0), p(0, 1, 0), p(1, 0, 0), p(0, 0, 1), 0.5, 0.5, 1.0);
        var result = WavePathSolver.evaluate(p(-3, 3, 4), p(3, 3, 4), 100.0, 300.0, 6.0, 0.0, 2, List.of(small), (a, b) -> 1.0);
        assertEquals(1, result.paths());
    }

    @Test
    void neverExceedsConfiguredPathCap() {
        var surfaces = List.of(floor(1.0), floor(0.9), floor(0.8));
        var result = WavePathSolver.evaluate(p(-3, 3, 0), p(3, 3, 0), 100.0, 300.0, 6.0, 0.0, 2, surfaces, (a, b) -> 1.0);
        assertEquals(2, result.paths());
    }

    @Test
    void missingMaterialDataDoesNotInventAReflectedPath() {
        var result = WavePathSolver.evaluate(p(-3, 3, 0), p(3, 3, 0), 100.0, 300.0, 6.0, 0.0, 2, List.of(floor(1.0)), (a, b) -> a.y() != b.y() ? Double.NaN : 1.0);
        assertEquals(1, result.paths());
    }
    @Test
    void sampledTelemetryDoesNotChangeWaveResult() {
        var before = WavePathSolver.evaluate(p(-3, 3, 0), p(3, 3, 0), 100.0, 300.0, 6.0, 0.0, 2, List.of(floor(1.0)), (a, b) -> 1.0);
        WavePathSolver.beginProfiling();
        var after = WavePathSolver.evaluate(p(-3, 3, 0), p(3, 3, 0), 100.0, 300.0, 6.0, 0.0, 2, List.of(floor(1.0)), (a, b) -> 1.0);
        String summary = WavePathSolver.endProfiling();
        assertEquals(before.amplitude(), after.amplitude(), 1.0e-12);
        assertEquals(before.phaseRadians(), after.phaseRadians(), 1.0e-12);
        assertEquals(before.paths(), after.paths());
        assertTrue(summary.contains("calls=1"));
        assertTrue(summary.contains("reflectedPaths=1"));
    }

    @Test
    void invalidBestReflectionFallsBackToNextSurface() {
        var rejected = new WavePathSolver.Surface(p(0, 0, 0), p(0, 1, 0), p(1, 0, 0), p(0, 0, 1), 20, 20, 1.0);
        var valid = new WavePathSolver.Surface(p(0, -1, 0), p(0, 1, 0), p(1, 0, 0), p(0, 0, 1), 20, 20, 0.8);
        var extra = new WavePathSolver.Surface(p(0, -2, 0), p(0, 1, 0), p(1, 0, 0), p(0, 0, 1), 20, 20, 0.6);
        WavePathSolver.PathTransmission filter = (a, b) -> a.y() == 0.0 || b.y() == 0.0 ? Double.NaN : 1.0;
        var withRejected = WavePathSolver.evaluate(p(-3, 3, 0), p(3, 3, 0), 100.0, 300.0, 6.0, 0.0, 2, List.of(extra, rejected, valid), filter);
        var withoutRejected = WavePathSolver.evaluate(p(-3, 3, 0), p(3, 3, 0), 100.0, 300.0, 6.0, 0.0, 2, List.of(extra, valid), filter);
        assertEquals(2, withRejected.paths());
        assertEquals(withoutRejected.amplitude(), withRejected.amplitude(), 1e-12);
        assertEquals(withoutRejected.phaseRadians(), withRejected.phaseRadians(), 1e-12);
    }

    @Test
    void selectBestReflectionsWithoutEvaluatingAllMaterialPaths() {
        var surfaces = List.of(new WavePathSolver.Surface(p(0, -2, 0), p(0, 1, 0), p(1, 0, 0), p(0, 0, 1), 20, 20, 0.3), new WavePathSolver.Surface(p(0, 0, 0), p(0, 1, 0), p(1, 0, 0), p(0, 0, 1), 20, 20, 1.0), new WavePathSolver.Surface(p(0, -1, 0), p(0, 1, 0), p(1, 0, 0), p(0, 0, 1), 20, 20, 0.7));
        AtomicInteger calls = new AtomicInteger();
        var result = WavePathSolver.evaluate(p(-3, 3, 0), p(3, 3, 0), 100.0, 300.0, 6.0, 0.0, 2, surfaces, (a, b) -> { calls.incrementAndGet(); return 1.0; });
        assertEquals(2, result.paths());
        assertEquals(3, calls.get());
        var expected = WavePathSolver.evaluate(p(-3, 3, 0), p(3, 3, 0), 100.0, 300.0, 6.0, 0.0, 2, List.of(surfaces.get(1)), (a, b) -> 1.0);
        assertEquals(expected.amplitude(), result.amplitude(), 1e-12);
    }

    @Test
    void nestedTransmissionEvaluationDoesNotOverwriteOuterCandidates() {
        var surfaces = List.of(new WavePathSolver.Surface(p(0, 0, 0), p(0, 1, 0), p(1, 0, 0), p(0, 0, 1), 20, 20, 1.0), new WavePathSolver.Surface(p(0, -1, 0), p(0, 1, 0), p(1, 0, 0), p(0, 0, 1), 20, 20, 0.7));
        var baseline = WavePathSolver.evaluate(p(-3, 3, 0), p(3, 3, 0), 100.0, 300.0, 6.0, 0.0, 3, surfaces, (a, b) -> 1.0);
        AtomicInteger calls = new AtomicInteger();
        var nested = WavePathSolver.evaluate(p(-3, 3, 0), p(3, 3, 0), 100.0, 300.0, 6.0, 0.0, 3, surfaces, (a, b) -> {
            if (calls.getAndIncrement() == 1) {
                var inner = WavePathSolver.evaluate(p(-1, 2, 0), p(1, 2, 0), 100.0, 300.0, 1.0, 0.0, 3, surfaces, (c, d) -> 1.0);
                assertTrue(inner.paths() > 1);
            }
            return 1.0;
        });
        assertEquals(baseline.paths(), nested.paths());
        assertEquals(baseline.amplitude(), nested.amplitude(), 1.0e-12);
        assertEquals(baseline.power(), nested.power(), 1.0e-12);
        assertEquals(baseline.phaseRadians(), nested.phaseRadians(), 1.0e-12);
    }

    @Test
    void repeatedCallsKeepPathSelectionStable() {
        var surfaces = List.of(new WavePathSolver.Surface(p(0, 0, 0), p(0, 1, 0), p(1, 0, 0), p(0, 0, 1), 20, 20, 1.0), new WavePathSolver.Surface(p(0, -1, 0), p(0, 1, 0), p(1, 0, 0), p(0, 0, 1), 20, 20, 0.7));
        var expected = WavePathSolver.evaluate(p(-3, 3, 0), p(3, 3, 0), 100.0, 300.0, 6.0, 0.0, 3, surfaces, (a, b) -> 1.0);
        for (int i = 0; i < 100; i++) {
            var result = WavePathSolver.evaluate(p(-3, 3, 0), p(3, 3, 0), 100.0, 300.0, 6.0, 0.0, 3, surfaces, (a, b) -> 1.0);
            assertEquals(expected.paths(), result.paths());
            assertEquals(expected.amplitude(), result.amplitude(), 1.0e-12);
            assertEquals(expected.phaseRadians(), result.phaseRadians(), 1.0e-12);
        }
    }

    private static WavePathSolver.Surface tile(int x, int z, double coefficient) {
        return new WavePathSolver.Surface(p(x + 0.5, 0, z + 0.5), p(0, 1, 0), p(1, 0, 0), p(0, 0, 1), 0.5, 0.5, coefficient);
    }

    @Test
    void sharedPlaneUsesOneGeometryCalculationAndOneReflectionAtSeam() {
        var surfaces = new java.util.ArrayList<WavePathSolver.Surface>();
        for (int x = -4; x <= 4; x++) {
            for (int z = -4; z <= 4; z++) surfaces.add(tile(x, z, 0.8));
        }
        var prepared = WavePathSolver.prepareSurfaces(surfaces);
        assertEquals(81, prepared.surfaceCount());
        assertEquals(1, prepared.planeCount());
        surfaces.clear();
        AtomicInteger calls = new AtomicInteger();
        WavePathSolver.beginProfiling(1);
        WavePathSolver.Result result;
        String summary;
        try {
            result = WavePathSolver.evaluatePrepared(p(-3, 3, 0), p(3, 3, 0), 100, 300, 6, 0, 8, prepared, (a, b) -> { calls.incrementAndGet(); return 1.0; });
        } finally {
            summary = WavePathSolver.endProfiling();
        }
        var expected = WavePathSolver.evaluate(p(-3, 3, 0), p(3, 3, 0), 100, 300, 6, 0, 8, List.of(floor(0.8)), (a, b) -> 1.0);
        assertEquals(2, result.paths());
        assertEquals(3, calls.get());
        assertEquals(expected.amplitude(), result.amplitude(), 1e-12);
        assertTrue(summary.contains("planesChecked=1"));
        assertTrue(summary.contains("patchTests=4"));
    }

    @Test
    void planeIndexDoesNotFillMissingBlocks() {
        var prepared = WavePathSolver.prepareSurfaces(List.of(tile(-2, 0, 1), tile(0, 0, 1)));
        var result = WavePathSolver.evaluatePrepared(p(-3.5, 3, 0.5), p(2.5, 3, 0.5), 100, 300, 6, 0, 4, prepared, (a, b) -> 1.0);
        assertEquals(1, result.paths());
    }

    @Test
    void materialAtBouncePointControlsCoefficient() {
        var prepared = WavePathSolver.prepareSurfaces(List.of(tile(-1, 0, 0.2), tile(0, 0, -0.9)));
        for (double x : new double[]{-0.5, 0.0, 0.5}) {
            var from = p(x - 3, 3, 0.5);
            var to = p(x + 3, 3, 0.5);
            var result = WavePathSolver.evaluatePrepared(from, to, 100, 300, 6, 0, 4, prepared, (a, b) -> 1.0);
            var expected = WavePathSolver.evaluate(from, to, 100, 300, 6, 0, 4, List.of(floor(x < 0 ? 0.2 : -0.9)), (a, b) -> 1.0);
            assertEquals(2, result.paths());
            assertEquals(expected.amplitude(), result.amplitude(), 1e-12);
            assertEquals(expected.phaseRadians(), result.phaseRadians(), 1e-12);
        }
    }

    @Test
    void distinctPlanesStillProduceSeparateReflections() {
        var surfaces = List.of(floor(0.8), new WavePathSolver.Surface(p(0, -1, 0), p(0, -1, 0), p(1, 0, 0), p(0, 0, 1), 20, 20, 0.7));
        var prepared = WavePathSolver.prepareSurfaces(surfaces);
        assertEquals(2, prepared.planeCount());
        assertEquals(3, WavePathSolver.evaluatePrepared(p(-3, 3, 0), p(3, 3, 0), 100, 300, 6, 0, 4, prepared, (a, b) -> 1.0).paths());
    }

    @Test
    void oppositeNormalsAndNonTilePatchesSharePlaneWithoutDuplicatePaths() {
        var reversed = new WavePathSolver.Surface(p(0, 0, 0), p(0, -1, 0), p(1, 0, 0), p(0, 0, 1), 2, 2, 0.5);
        var prepared = WavePathSolver.prepareSurfaces(List.of(floor(0.8), reversed, tile(0, 0, 0.6)));
        assertEquals(1, prepared.planeCount());
        var result = WavePathSolver.evaluatePrepared(p(-3, 3, 0.5), p(3, 3, 0.5), 100, 300, 6, 0, 8, prepared, (a, b) -> 1.0);
        var expected = WavePathSolver.evaluate(p(-3, 3, 0.5), p(3, 3, 0.5), 100, 300, 6, 0, 8, List.of(floor(0.8)), (a, b) -> 1.0);
        assertEquals(2, result.paths());
        assertEquals(expected.power(), result.power(), 1e-12);
    }

    @Test
    void verticalBlockFacesUseCorrectTileCoordinates() {
        for (int axis : new int[]{0, 2}) {
            var normal = axis == 0 ? p(1, 0, 0) : p(0, 0, 1);
            var u = axis == 0 ? p(0, 1, 0) : p(1, 0, 0);
            var v = axis == 0 ? p(0, 0, 1) : p(0, 1, 0);
            var center = axis == 0 ? p(0, -0.5, 0.5) : p(-0.5, 0.5, 0);
            var surface = new WavePathSolver.Surface(center, normal, u, v, 0.5, 0.5, 0.8);
            var from = axis == 0 ? p(3, -2, 0.5) : p(-2, 0.5, 3);
            var to = axis == 0 ? p(3, 1, 0.5) : p(1, 0.5, 3);
            var prepared = WavePathSolver.prepareSurfaces(List.of(surface));
            assertEquals(2, WavePathSolver.evaluatePrepared(from, to, 100, 300, 6, 0, 4, prepared, (a, b) -> 1.0).paths());
        }
    }
    @Test
    void combinedTransmissionMatchesSegmentFactorsAndReusesDirectDistance() {
        var from = p(-3, 3, 0);
        var to = p(3, 3, 0);
        var surfaces = WavePathSolver.prepareSurfaces(List.of(floor(0.8)));
        WavePathSolver.PathTransmission legacy = (a, b) -> a.y() == b.y() ? 0.7 : a.y() > b.y() ? 0.4 : 0.6;
        AtomicInteger combinedCalls = new AtomicInteger();
        AtomicInteger directCalls = new AtomicInteger();
        WavePathSolver.PathTransmission combined = new WavePathSolver.PathTransmission() {
            @Override
            public double factor(WavePathGeometry.Point a, WavePathGeometry.Point b) {
                throw new AssertionError("Unexpected individual segment evaluation");
            }

            @Override
            public double factor(WavePathGeometry.Point a, WavePathGeometry.Point b, double distance) {
                directCalls.incrementAndGet();
                assertEquals(a.distanceTo(b), distance, 0.0);
                return legacy.factor(a, b);
            }

            @Override
            public double reflectedFactor(WavePathGeometry.Point a, WavePathGeometry.Point bounce, WavePathGeometry.Point b) {
                combinedCalls.incrementAndGet();
                return legacy.factor(a, bounce) * legacy.factor(bounce, b);
            }
        };
        var expected = WavePathSolver.evaluatePrepared(from, to, 100.0, 300.0, 6.0, 0.0, 4, surfaces, legacy);
        var actual = WavePathSolver.evaluatePrepared(from, to, 100.0, 300.0, 6.0, 0.0, 4, surfaces, combined);
        assertEquals(expected.paths(), actual.paths());
        assertEquals(expected.amplitude(), actual.amplitude(), 1e-12);
        assertEquals(expected.phaseRadians(), actual.phaseRadians(), 1e-12);
        assertEquals(expected.power(), actual.power(), 1e-12);
        assertEquals(1, directCalls.get());
        assertEquals(1, combinedCalls.get());
    }

    @Test
    void combinedTransmissionRejectsInvalidLegEvenWhenProductWouldBeValid() {
        var result = WavePathSolver.evaluate(p(-3, 3, 0), p(3, 3, 0), 100.0, 300.0, 6.0, 0.0, 4, List.of(floor(0.8)), (a, b) -> a.y() == b.y() ? 1.0 : a.y() > b.y() ? 2.0 : 0.25);
        assertEquals(1, result.paths());
    }
    @Test
    void primitiveReflectionCallbackReceivesTheSameBounceWithoutPointDispatch() {
        var from = p(-3, 3, 0);
        var to = p(3, 3, 0);
        var surfaces = WavePathSolver.prepareSurfaces(List.of(floor(0.8)));
        AtomicInteger calls = new AtomicInteger();
        WavePathSolver.PathTransmission primitive = new WavePathSolver.PathTransmission() {
            @Override
            public double factor(WavePathGeometry.Point a, WavePathGeometry.Point b) {
                return 1.0;
            }

            @Override
            public double reflectedFactor(WavePathGeometry.Point a, WavePathGeometry.Point bounce, WavePathGeometry.Point b) {
                throw new AssertionError("Point callback was invoked");
            }

            @Override
            public double reflectedFactor(WavePathGeometry.Point a, double x, double y, double z, WavePathGeometry.Point b) {
                assertEquals(0.0, x, 1e-12);
                assertEquals(0.0, y, 1e-12);
                assertEquals(0.0, z, 1e-12);
                calls.incrementAndGet();
                return 0.5;
            }
        };
        var expected = WavePathSolver.evaluatePrepared(from, to, 100, 300, 1, 0, 4, surfaces, (a, b) -> a.y() == b.y() ? 1.0 : Math.sqrt(0.5));
        var actual = WavePathSolver.evaluatePrepared(from, to, 100, 300, 1, 0, 4, surfaces, primitive);
        assertEquals(expected.amplitude(), actual.amplitude(), 1e-12);
        assertEquals(expected.phaseRadians(), actual.phaseRadians(), 1e-12);
        assertEquals(expected.paths(), actual.paths());
        assertEquals(1, calls.get());
    }
    @Test
    void materialInterfaceReversesReflectionPhaseFromOppositeSide() {
        var surface = new WavePathSolver.Surface(p(0, 0, 0), p(0, 1, 0), p(1, 0, 0), p(0, 0, 1), 20, 20, 0.5, true);
        var prepared = WavePathSolver.prepareSurfaces(List.of(surface));
        var above = WavePathSolver.evaluatePrepared(p(-1, 1, 0), p(1, 1, 0), 1.0, 100.0, 1.0, 0.0, 2, prepared, (a, b) -> 1.0);
        var below = WavePathSolver.evaluatePrepared(p(-1, -1, 0), p(1, -1, 0), 1.0, 100.0, 1.0, 0.0, 2, prepared, (a, b) -> 1.0);
        assertEquals(2, above.paths());
        assertEquals(2, below.paths());
        assertTrue(below.amplitude() > above.amplitude());
    }
    @Test
    void cardinalReflectionReusesBothLegDistances() {
        var from = p(-3, 2, 0);
        var to = p(5, 6, 0);
        AtomicInteger calls = new AtomicInteger();
        var result = WavePathSolver.evaluate(from, to, 100, 300, 1, 0, 2, List.of(floor(0.8)),
                new WavePathSolver.PathTransmission() {
                    @Override
                    public double factor(WavePathGeometry.Point a, WavePathGeometry.Point b) {
                        return 1.0;
                    }

                    @Override
                    public double reflectedFactor(WavePathGeometry.Point a, double x, double y, double z, WavePathGeometry.Point b, double firstDistance, double secondDistance) {
                        var bounce = p(x, y, z);
                        assertEquals(a.distanceTo(bounce), firstDistance, 1e-12);
                        assertEquals(bounce.distanceTo(b), secondDistance, 1e-12);
                        assertEquals(Math.sqrt(128.0), firstDistance + secondDistance, 1e-12);
                        calls.incrementAndGet();
                        return 1.0;
                    }
                });
        assertEquals(2, result.paths());
        assertEquals(1, calls.get());
    }

    @Test
    void precomputedDirectArrivalMatchesOrdinarySolverWithoutRepeatingTraversal() {
        var tx = p(-3, 3, 0);
        var rx = p(3, 3, 0);
        var surfaces = WavePathSolver.prepareSurfaces(List.of(floor(-0.8)));
        AtomicInteger calls = new AtomicInteger();
        WavePathSolver.PathTransmission transmission = (a, b) -> {
            calls.incrementAndGet();
            return 0.75;
        };
        var baseline = WavePathSolver.evaluatePrepared(tx, rx, 100.0, 300.0, 6.0, 0.7, 4, surfaces, transmission);
        assertEquals(3, calls.get());
        calls.set(0);
        var reused = WavePathSolver.evaluatePreparedWithDirectArrival(tx, rx, 100.0, 300.0, 6.0, 0.7, 4, surfaces, transmission, 0.75, 6.0 / 300.0);
        assertEquals(2, calls.get());
        assertTrue(baseline.equals(reused));
    }

    @Test
    void precomputedDirectArrivalDoesNotQueryMaterialsInDirectOnlyMode() {
        var result = WavePathSolver.evaluatePreparedWithDirectArrival(p(0, 0, 0), p(3, 0, 0), 100.0, 300.0, 1.0, 0.7, 1, WavePathSolver.prepareSurfaces(List.of()), (a, b) -> { throw new AssertionError("Unexpected material traversal"); }, 0.2, 0.01);
        assertEquals(1, result.paths());
        assertEquals(0.2, result.amplitude(), 1e-12);
        assertEquals(0.7, result.phaseRadians(), 1e-12);
    }

    @Test
    void missingDirectArrivalCanStillReceiveReflection() {
        var tx = p(-3, 3, 0);
        var rx = p(3, 3, 0);
        var surfaces = WavePathSolver.prepareSurfaces(List.of(floor(0.8)));
        var baseline = WavePathSolver.evaluatePrepared(tx, rx, 100.0, 300.0, 6.0, 0.7, 4, surfaces, (a, b) -> a.equals(tx) && b.equals(rx) ? Double.NaN : 0.75);
        var reused = WavePathSolver.evaluatePreparedWithDirectArrival(tx, rx, 100.0, 300.0, 6.0, 0.7, 4, surfaces, (a, b) -> 0.75, Double.NaN, 0.02);
        assertEquals(1, reused.paths());
        assertTrue(baseline.equals(reused));
    }
    @Test
    void jointPlaneIndexPreservesFiniteTilesAndCoplanarGroups() {
        var surfaces = new java.util.ArrayList<WavePathSolver.Surface>();
        for (int x = 0; x < 2; x++) for (int y = 0; y < 4; y++) for (int z = 0; z < 4; z++) {
            surfaces.add(new WavePathSolver.Surface(p(x * 8, y + 0.5, z + 0.5), p(1, 0, 0), p(0, 1, 0), p(0, 0, 1), 0.5, 0.5, 0.5));
        }
        surfaces.add(new WavePathSolver.Surface(p(0, 0.5, 0.5), p(1, 0, 0), p(0, 1, 0), p(0, 0, 1), 0.5, 0.5, 0.1));
        surfaces.add(new WavePathSolver.Surface(p(4, 0.5, 0.5), p(1, 0, 0), p(0, 1, 0), p(0, 0, 1), 0.5, 0.5, 0.0));
        var prepared = WavePathSolver.prepareSurfaces(surfaces);
        for (int i = 0; i < 32; i++) assertEquals(i / 16, prepared.jointPlaneIndex(new WavePathSolver.Bounce(i, surfaces.get(i).center())));
        assertEquals(-1, prepared.jointPlaneIndex(new WavePathSolver.Bounce(32, surfaces.get(32).center())));
        assertEquals(-1, prepared.jointPlaneIndex(new WavePathSolver.Bounce(33, surfaces.get(33).center())));
        assertEquals(-1, prepared.jointPlaneIndex(new WavePathSolver.Bounce(0, p(0, 9, 9))));
        assertEquals(-1, prepared.jointPlaneIndex(new WavePathSolver.Bounce(0, p(8, 0.5, 0.5))));
        assertEquals(0, prepared.jointPlaneIndex(new WavePathSolver.Bounce(0, p(0, 1, 1))));
        assertEquals(-1, prepared.jointPlaneIndex(new WavePathSolver.Bounce(5, p(0, 1, 1))));
        var patch = new WavePathSolver.Surface(p(12, 2, 2), p(1, 0, 0), p(0, 1, 0), p(0, 0, 1), 2, 2, 0.5);
        var group = WavePathSolver.prepareCoplanarGroups(List.of(List.of(patch)), surfaces.size());
        var combined = WavePathSolver.combinePreparedCoplanarGroups(prepared, List.of(group));
        assertEquals(2, combined.jointPlaneIndex(new WavePathSolver.Bounce(surfaces.size(), patch.center())));
        assertEquals(-1, combined.jointPlaneIndex(new WavePathSolver.Bounce(surfaces.size(), p(12, 5, 5))));
        assertEquals(1, combined.jointPlaneIndex(new WavePathSolver.Bounce(16, surfaces.get(16).center())));
    }

}