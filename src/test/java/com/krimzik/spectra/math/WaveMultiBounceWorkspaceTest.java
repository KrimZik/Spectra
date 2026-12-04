package com.krimzik.spectra.math;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.*;

class WaveMultiBounceWorkspaceTest {
    private static final WavePathGeometry.Point TX = new WavePathGeometry.Point(0, 2, 0);
    private static final WavePathGeometry.Point RX = new WavePathGeometry.Point(8, 3, 0);
    private static final WavePathSolver.PreparedSurfaces SURFACES = WavePathSolver.prepareSurfaces(List.of(wall(0, -0.5), wall(5, 0.75)));

    private static WavePathSolver.Surface wall(double y, double coefficient) {
        return new WavePathSolver.Surface(new WavePathGeometry.Point(4, y, 0), new WavePathGeometry.Point(0, 1, 0), new WavePathGeometry.Point(1, 0, 0), new WavePathGeometry.Point(0, 0, 1), 20, 20, coefficient);
    }

    private static WavePathSolver.Result evaluate(int depth, int paths, WavePathSolver.PathTransmission transmission, WavePathSolver.PathArrivalConsumer arrivals) {
        return WavePathSolver.evaluatePreparedWithBounces(TX, RX, 915000127, 299792458, 6, 0.3, paths, depth, SURFACES, transmission, 6 / TX.distanceTo(RX), TX.distanceTo(RX) / 299792458, arrivals);
    }

    @Test
    void workspaceReuseDoesNotChangeRetainedPaths() {
        var expected = evaluate(3, 8, (a, b) -> 0.8, null);
        var arrivals = new ArrayList<List<WavePathSolver.Bounce>>();
        assertEquals(expected, evaluate(3, 8, (a, b) -> 0.8, (b, a, d, p) -> arrivals.add(b)));
        var saved = arrivals.stream().map(List::copyOf).toList();
        for (int i = 0; i < 10; i++) {
            evaluate(2, 2, (a, b) -> 0.1, null);
            evaluate(3, 8, (a, b) -> Double.NaN, null);
            assertEquals(expected, evaluate(3, 8, (a, b) -> 0.8, null));
        }
        assertEquals(saved, arrivals);
        assertEquals(7, expected.paths());
    }

    @Test
    void nestedReceptionDuringTransmissionPreservesOuterSearch() {
        var expected = evaluate(3, 8, (a, b) -> 0.8, null);
        var actual = evaluate(3, 8, (a, b) -> {
            assertEquals(3, evaluate(2, 3, (c, d) -> 1.0, null).paths());
            return 0.8;
        }, null);
        assertEquals(expected, actual);
    }

    @Test
    void nestedReceptionDuringArrivalPreservesOuterSearch() {
        var expected = evaluate(3, 8, (a, b) -> 0.8, null);
        var actual = evaluate(3, 8, (a, b) -> 0.8, new WavePathSolver.PathArrivalConsumer() {
            @Override
            public boolean include(List<WavePathSolver.Bounce> bounces) {
                assertEquals(3, evaluate(2, 3, (a, b) -> 1.0, null).paths());
                return true;
            }

            @Override
            public void accept(List<WavePathSolver.Bounce> bounces, double amplitude, double delay, double phase) {
                assertEquals(3, evaluate(2, 3, (a, b) -> 1.0, null).paths());
            }
        });
        assertEquals(expected, actual);
    }

    @Test
    void callbackFailureDoesNotPoisonWorkspace() {
        var expected = evaluate(3, 8, (a, b) -> 0.8, null);
        assertThrows(IllegalStateException.class, () -> evaluate(3, 8, (a, b) -> { throw new IllegalStateException(); }, null));
        assertThrows(IllegalStateException.class, () -> evaluate(3, 8, (a, b) -> 0.8, (b, a, d, p) -> { throw new IllegalStateException(); }));
        assertEquals(expected, evaluate(3, 8, (a, b) -> 0.8, null));
    }

    @Test
    void workersHaveIndependentWorkspaces() throws Exception {
        var expected = evaluate(3, 8, (a, b) -> 0.8, null);
        try (var executor = Executors.newFixedThreadPool(6)) {
            var futures = new ArrayList<java.util.concurrent.Future<WavePathSolver.Result>>();
            for (int i = 0; i < 60; i++) futures.add(executor.submit(() -> {
                evaluate(2, 2, (a, b) -> 0.3, null);
                return evaluate(3, 8, (a, b) -> 0.8, null);
            }));
            for (var future : futures) assertEquals(expected, future.get());
        }
    }
}