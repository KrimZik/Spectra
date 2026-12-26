package com.krimzik.spectra.math;

import com.krimzik.spectra.api.FrequencySignal;
import com.krimzik.spectra.api.RawWaveTrace;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class RawReflectionTraceTest {
    private static final FrequencySignal SIGNAL = new FrequencySignal(915e6, 1.0, 0.2, 3e8);

    private static WavePathGeometry.Point p(double x, double y, double z) { return new WavePathGeometry.Point(x, y, z); }

    private static WavePathSolver.PreparedSurfaces room() {
        return WavePathSolver.prepareSurfaces(List.of(new WavePathSolver.Surface(p(-4, 0, 0), p(1, 0, 0), p(0, 1, 0), p(0, 0, 1), 4, 4, -0.8), new WavePathSolver.Surface(p(4, 0, 0), p(-1, 0, 0), p(0, 1, 0), p(0, 0, 1), 4, 4, 0.85), new WavePathSolver.Surface(p(0, -4, 0), p(0, 1, 0), p(1, 0, 0), p(0, 0, 1), 4, 4, 0.7), new WavePathSolver.Surface(p(0, 4, 0), p(0, -1, 0), p(1, 0, 0), p(0, 0, 1), 4, 4, -0.9), new WavePathSolver.Surface(p(0, 0, -4), p(0, 0, 1), p(1, 0, 0), p(0, 1, 0), 4, 4, 0.75), new WavePathSolver.Surface(p(0, 0, 4), p(0, 0, -1), p(1, 0, 0), p(0, 1, 0), 4, 4, 0.9)));
    }

    private static RawWaveTrace trace() { return new RawWaveTrace(SIGNAL, 20, SIGNAL.frequencyHz(), 1000.0, 0.0); }

    @Test
    void rawGeometryMatchesNormallySelectedPathsWithoutChangingReception() {
        var surfaces = room();
        var from = p(-2, 1, 0);
        var to = p(2, -1, 1);
        var transmission = (WavePathSolver.CoordinateTransmission) (x, y, z, X, Y, Z, distance) -> 1.0;
        for (int depth = 1; depth <= 3; depth++) {
            var expected = new ArrayList<List<Vec3>>();
            var base = WavePathSolver.evaluatePreparedWithBounces(from, to, SIGNAL.frequencyHz(), SIGNAL.propagationSpeed(), 1.0, SIGNAL.phaseRadians(), 8, depth, surfaces, transmission, 0.1, 0.01, (bounces, amplitude, delay, phase) -> {
                if (!bounces.isEmpty()) expected.add(bounces.stream().map(bounce -> RawWaveTrace.vec(bounce.point())).toList());
            });
            assertFalse(expected.isEmpty());
            try (var raw = trace()) {
                var actual = WavePathSolver.evaluatePreparedWithBounces(from, to, SIGNAL.frequencyHz(), SIGNAL.propagationSpeed(), 1.0, SIGNAL.phaseRadians(), 8, depth, surfaces, transmission, 0.1, 0.01, raw.observeReflection(null, SIGNAL.frequencyHz()));
                assertEquals(base, actual);
                assertEquals(expected, raw.paths().stream().map(path -> path.points()).toList());
            }
        }
    }

    @Test
    void cachedGeometryIsReplayedAndWarmNumericEntriesAreUpgradedOnce() {
        var cache = new StationaryReflectionCache();
        var scope = new Object();
        var loss = new Object();
        var surfaces = room();
        var from = p(-1, 1, 0);
        var to = p(2, -1, 1);
        var other = p(2, 1, 1);
        var transmission = (WavePathSolver.CoordinateTransmission) (x, y, z, X, Y, Z, distance) -> 1.0;
        var warm = cache.resolve(scope, from, other, 1.0, 8, 3, loss, surfaces, () -> transmission).combine(SIGNAL.frequencyHz(), SIGNAL.propagationSpeed(), SIGNAL.phaseRadians(), 0.1, 0.01);
        List<com.krimzik.spectra.api.FrequencyEngine.VisualPath> paths;
        WavePathSolver.Result result;
        try (var raw = trace()) {
            var resolved = cache.resolve(scope, from, to, 1.0, 8, 3, loss, surfaces, () -> transmission);
            result = resolved.combine(SIGNAL.frequencyHz(), SIGNAL.propagationSpeed(), SIGNAL.phaseRadians(), 0.1, 0.01);
            paths = raw.paths();
            assertFalse(paths.isEmpty());
        }
        try (var raw = trace()) {
            var hit = cache.resolve(scope, from, to, 1.0, 8, 3, loss, surfaces, () -> { throw new AssertionError("Cache hit performed a new solve"); });
            assertEquals(result, hit.combine(SIGNAL.frequencyHz(), SIGNAL.propagationSpeed(), SIGNAL.phaseRadians(), 0.1, 0.01));
            assertEquals(paths, raw.paths());
        }
        List<com.krimzik.spectra.api.FrequencyEngine.VisualPath> upgraded;
        try (var raw = trace()) {
            var hit = cache.resolve(scope, from, other, 1.0, 8, 3, loss, surfaces, () -> transmission);
            assertEquals(warm, hit.combine(SIGNAL.frequencyHz(), SIGNAL.propagationSpeed(), SIGNAL.phaseRadians(), 0.1, 0.01));
            upgraded = raw.paths();
            assertFalse(upgraded.isEmpty());
        }
        try (var raw = trace()) {
            var hit = cache.resolve(scope, from, other, 1.0, 8, 3, loss, surfaces, () -> { throw new AssertionError("Upgraded cache triggered a solve"); });
            assertEquals(warm, hit.combine(SIGNAL.frequencyHz(), SIGNAL.propagationSpeed(), SIGNAL.phaseRadians(), 0.1, 0.01));
            assertEquals(upgraded, raw.paths());
        }
    }
}
