package com.krimzik.spectra.math;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

class WaveRejectedSearchTest {
    private static final WavePathGeometry.Point X = new WavePathGeometry.Point(1, 0, 0), Y = new WavePathGeometry.Point(0, 1, 0), Z = new WavePathGeometry.Point(0, 0, 1);
    private static final WavePathSolver.PreparedSurfaces SURFACES = WavePathSolver.prepareSurfaces(List.of(new WavePathSolver.Surface(new WavePathGeometry.Point(0, 10, 10), X, Y, Z, 10, 10, 0.8), new WavePathSolver.Surface(new WavePathGeometry.Point(20, 10, 10), X, Y, Z, 10, 10, 0.8), new WavePathSolver.Surface(new WavePathGeometry.Point(10, 0, 10), Y, X, Z, 10, 10, 0.8), new WavePathSolver.Surface(new WavePathGeometry.Point(10, 20, 10), Y, X, Z, 10, 10, 0.8), new WavePathSolver.Surface(new WavePathGeometry.Point(10, 10, 0), Z, X, Y, 10, 10, 0.8), new WavePathSolver.Surface(new WavePathGeometry.Point(10, 10, 20), Z, X, Y, 10, 10, 0.8)));
    private static final WavePathSolver.CoordinateTransmission TRANSMISSION = (ax, ay, az, bx, by, bz, distance) -> 1.0;

    private record Arrival(List<WavePathSolver.Bounce> bounces, double amplitude, double delay, double phase) {}

    private static final class Consumer implements WavePathSolver.AbortablePathArrivalConsumer {
        final boolean abort;
        final int failAt;
        final List<Arrival> arrivals = new ArrayList<>();
        int checks;
        boolean rejected;

        Consumer(boolean abort, int failAt) {
            this.abort = abort;
            this.failAt = failAt;
        }

        @Override
        public boolean include(List<WavePathSolver.Bounce> bounces) {
            if (++checks == failAt) rejected = true;
            return !rejected;
        }

        @Override
        public boolean abortSearch() { return abort && rejected; }

        @Override
        public void accept(List<WavePathSolver.Bounce> bounces, double amplitude, double delay, double phase) {
            if (!rejected) arrivals.add(new Arrival(bounces, amplitude, delay, phase));
        }
    }

    private static Consumer visit(WavePathGeometry.Point tx, WavePathGeometry.Point rx, boolean abort, int failAt, int depth, int paths) {
        var consumer = new Consumer(abort, failAt);
        WavePathSolver.visitPreparedWithBounces(tx, rx, 915000000, 299792458, 1, 0.3, paths, depth, SURFACES, TRANSMISSION, 0, 0, consumer);
        return consumer;
    }

    @Test
    void irreversibleRejectionStopsCandidateSearch() {
        var tx = new WavePathGeometry.Point(5, 6, 7);
        var rx = new WavePathGeometry.Point(13, 12, 11);
        for (int failAt : new int[]{1, 2, 4}) {
            var original = visit(tx, rx, false, failAt, 3, 8);
            var stopped = visit(tx, rx, true, failAt, 3, 8);
            assertTrue(original.rejected);
            assertTrue(stopped.rejected);
            assertTrue(original.checks > stopped.checks);
            assertEquals(failAt, stopped.checks);
            assertEquals(original.arrivals, stopped.arrivals);
        }
    }

    @Test
    void continuedAndAbortedSearchesPreserveSubsequentArrivals() {
        var random = new Random(197032L);
        for (int i = 0; i < 1024; i++) {
            var tx = new WavePathGeometry.Point(2 + random.nextDouble() * 16, 2 + random.nextDouble() * 16, 2 + random.nextDouble() * 16);
            var rx = new WavePathGeometry.Point(2 + random.nextDouble() * 16, 2 + random.nextDouble() * 16, 2 + random.nextDouble() * 16);
            int depth = 2 + i % 2, paths = 2 + i % 7;
            var expected = visit(tx, rx, false, 0, depth, paths);
            var original = visit(tx, rx, false, 1 + i % 8, depth, paths);
            var stopped = visit(tx, rx, true, 1 + i % 8, depth, paths);
            assertEquals(original.rejected, stopped.rejected);
            assertEquals(original.arrivals, stopped.arrivals);
            assertTrue(stopped.checks <= original.checks);
            assertEquals(expected.arrivals, visit(tx, rx, true, 0, depth, paths).arrivals);
        }
    }
}
