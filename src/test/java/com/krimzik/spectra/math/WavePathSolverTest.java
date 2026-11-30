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
    void directOnlyDoesNotEvaluateAlternativePaths() {
        AtomicInteger calls = new AtomicInteger();
        var result = WavePathSolver.evaluate(p(-3, 3, 0), p(3, 3, 0), 100.0, 300.0, 6.0, 0.0, 1,
                List.of(floor(1.0)), (a, b) -> { calls.incrementAndGet(); return 1.0; });
        assertEquals(1, calls.get());
        assertEquals(1, result.paths());
        assertEquals(1.0, result.amplitude(), 1e-12);
    }

    @Test
    void oneReflectionCombinesCoherently() {
        var result = WavePathSolver.evaluate(p(-3, 3, 0), p(3, 3, 0), 100.0, 300.0, 6.0, 0.0, 2,
                List.of(floor(1.0)), (a, b) -> 1.0);
        assertEquals(2, result.paths());
        double bounceDistance = Math.sqrt(72.0);
        double reflectedAmplitude = 6.0 / bounceDistance;
        double difference = 2.0 * Math.PI * 100.0 * (bounceDistance - 6.0) / 300.0;
        assertEquals(Math.sqrt(1.0 + reflectedAmplitude * reflectedAmplitude
                + 2.0 * reflectedAmplitude * Math.cos(difference)), result.amplitude(), 1e-12);
    }

    @Test
    void negativeReflectionCoefficientReversesPhase() {
        var positive = WavePathSolver.evaluate(p(-3, 3, 0), p(3, 3, 0), 100.0, 300.0, 6.0, 0.0, 2,
                List.of(floor(1.0)), (a, b) -> 1.0);
        var negative = WavePathSolver.evaluate(p(-3, 3, 0), p(3, 3, 0), 100.0, 300.0, 6.0, 0.0, 2,
                List.of(floor(-1.0)), (a, b) -> 1.0);
        assertTrue(Math.abs(positive.power() - negative.power()) > 0.1);
    }

    @Test
    void patchClippingRejectsReflectionOutsideSurface() {
        var small = new WavePathSolver.Surface(p(0, 0, 0), p(0, 1, 0), p(1, 0, 0), p(0, 0, 1), 0.5, 0.5, 1.0);
        var result = WavePathSolver.evaluate(p(-3, 3, 4), p(3, 3, 4), 100.0, 300.0, 6.0, 0.0, 2,
                List.of(small), (a, b) -> 1.0);
        assertEquals(1, result.paths());
    }

    @Test
    void neverExceedsConfiguredPathCap() {
        var surfaces = List.of(floor(1.0), floor(0.9), floor(0.8));
        var result = WavePathSolver.evaluate(p(-3, 3, 0), p(3, 3, 0), 100.0, 300.0, 6.0, 0.0, 2,
                surfaces, (a, b) -> 1.0);
        assertEquals(2, result.paths());
    }

    @Test
    void missingMaterialDataDoesNotInventAReflectedPath() {
        var result = WavePathSolver.evaluate(p(-3, 3, 0), p(3, 3, 0), 100.0, 300.0, 6.0, 0.0, 2,
                List.of(floor(1.0)), (a, b) -> a.y() != b.y() ? Double.NaN : 1.0);
        assertEquals(1, result.paths());
    }
    @Test
    void sampledTelemetryDoesNotChangeWaveResult() {
        var before = WavePathSolver.evaluate(p(-3, 3, 0), p(3, 3, 0), 100.0, 300.0, 6.0, 0.0, 2,
                List.of(floor(1.0)), (a, b) -> 1.0);
        WavePathSolver.beginProfiling();
        var after = WavePathSolver.evaluate(p(-3, 3, 0), p(3, 3, 0), 100.0, 300.0, 6.0, 0.0, 2,
                List.of(floor(1.0)), (a, b) -> 1.0);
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
        var withRejected = WavePathSolver.evaluate(p(-3, 3, 0), p(3, 3, 0), 100.0, 300.0, 6.0, 0.0, 2,
                List.of(extra, rejected, valid), filter);
        var withoutRejected = WavePathSolver.evaluate(p(-3, 3, 0), p(3, 3, 0), 100.0, 300.0, 6.0, 0.0, 2,
                List.of(extra, valid), filter);
        assertEquals(2, withRejected.paths());
        assertEquals(withoutRejected.amplitude(), withRejected.amplitude(), 1e-12);
        assertEquals(withoutRejected.phaseRadians(), withRejected.phaseRadians(), 1e-12);
    }

    @Test
    void selectBestReflectionsWithoutEvaluatingAllMaterialPaths() {
        var surfaces = List.of(
                new WavePathSolver.Surface(p(0, -2, 0), p(0, 1, 0), p(1, 0, 0), p(0, 0, 1), 20, 20, 0.3),
                new WavePathSolver.Surface(p(0, 0, 0), p(0, 1, 0), p(1, 0, 0), p(0, 0, 1), 20, 20, 1.0),
                new WavePathSolver.Surface(p(0, -1, 0), p(0, 1, 0), p(1, 0, 0), p(0, 0, 1), 20, 20, 0.7));
        AtomicInteger calls = new AtomicInteger();
        var result = WavePathSolver.evaluate(p(-3, 3, 0), p(3, 3, 0), 100.0, 300.0, 6.0, 0.0, 2,
                surfaces, (a, b) -> { calls.incrementAndGet(); return 1.0; });
        assertEquals(2, result.paths());
        assertEquals(3, calls.get());
        var expected = WavePathSolver.evaluate(p(-3, 3, 0), p(3, 3, 0), 100.0, 300.0, 6.0, 0.0, 2,
                List.of(surfaces.get(1)), (a, b) -> 1.0);
        assertEquals(expected.amplitude(), result.amplitude(), 1e-12);
    }

}
