package com.krimzik.spectra.math;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class WaveMultiBounceTest {
    private static final WavePathGeometry.Point TX = p(0, 2, 0);
    private static final WavePathGeometry.Point RX = p(8, 3, 0);

    private record Arrival(List<WavePathSolver.Bounce> bounces, double amplitude, double delay, double phase) {}

    private static WavePathGeometry.Point p(double x, double y, double z) {
        return new WavePathGeometry.Point(x, y, z);
    }

    private static WavePathSolver.Surface wall(double y, double coefficient) {
        return new WavePathSolver.Surface(p(4, y, 0), p(0, 1, 0), p(1, 0, 0), p(0, 0, 1), 20, 20, coefficient);
    }

    private static WavePathSolver.Result evaluate(int bounces, int paths, WavePathSolver.PathTransmission transmission, List<Arrival> arrivals) {
        return WavePathSolver.evaluatePreparedWithBounces(TX, RX, 100, 300, 6, 0.3, paths, bounces, WavePathSolver.prepareSurfaces(List.of(wall(0, -0.5), wall(5, 0.75))), transmission, 6 / TX.distanceTo(RX), TX.distanceTo(RX) / 300, (points, amplitude, delay, phase) -> arrivals.add(new Arrival(points, amplitude, delay, phase)));
    }

    @Test
    void parallelWallsProduceTwoAndThreeBouncePaths() {
        for (int depth = 1; depth <= 3; depth++) {
            var arrivals = new ArrayList<Arrival>();
            var result = evaluate(depth, 8, (a, b) -> 1.0, arrivals);
            assertEquals(1 + 2 * depth, result.paths());
            assertEquals(result.paths(), arrivals.size());
            for (int count = 1; count <= depth; count++) {
                int expected = count;
                assertEquals(2L, arrivals.stream().filter(a -> a.bounces().size() == expected).count());
            }
        }
    }

    @Test
    void pathsAccumulateEveryLegLossAndReflectionCoefficient() {
        var arrivals = new ArrayList<Arrival>();
        var result = evaluate(3, 8, (a, b) -> 0.8, arrivals);
        var combined = new WaveMultipathMath.Accumulator();
        for (var arrival : arrivals) {
            double distance = 0.0, coefficient = 1.0;
            var previous = TX;
            for (var bounce : arrival.bounces()) {
                distance += previous.distanceTo(bounce.point());
                coefficient *= bounce.surfaceIndex() == 0 ? -0.5 : 0.75;
                previous = bounce.point();
            }
            distance += previous.distanceTo(RX);
            assertEquals(distance / 300, arrival.delay(), 1e-12);
            double expected = 6 * Math.abs(coefficient) / distance;
            if (!arrival.bounces().isEmpty()) expected *= Math.pow(0.8, arrival.bounces().size() + 1);
            assertEquals(expected, arrival.amplitude(), 1e-12);
            assertEquals(0.3 + (coefficient < 0 ? Math.PI : 0), arrival.phase(), 1e-12);
            combined.add(expected, 100, arrival.delay(), arrival.phase());
        }
        assertEquals(combined.amplitude(), result.amplitude(), 1e-12);
    }

    @Test
    void totalPathLimitStillIncludesDirectPath() {
        var arrivals = new ArrayList<Arrival>();
        assertEquals(2, evaluate(3, 2, (a, b) -> 1, arrivals).paths());
        assertEquals(2, arrivals.size());
        assertTrue(arrivals.getFirst().bounces().isEmpty());
        arrivals.clear();
        assertEquals(1, evaluate(3, 1, (a, b) -> { throw new AssertionError("Unexpected reflected segment"); }, arrivals).paths());
    }

    @Test
    void unavailableIntermediateSegmentRejectsMultiBouncePath() {
        var arrivals = new ArrayList<Arrival>();
        var result = evaluate(3, 8, (a, b) -> Math.abs(a.y() - b.y()) >= 5 - 1e-9 ? Double.NaN : 1.0, arrivals);
        assertEquals(3, result.paths());
        assertTrue(arrivals.stream().allMatch(a -> a.bounces().size() <= 1));
    }

    @Test
    void spectralRejectionLeavesRoomForLongerPaths() {
        var arrivals = new ArrayList<Arrival>();
        var result = WavePathSolver.evaluatePreparedWithBounces(TX, RX, 100, 300, 6, 0, 2, 3,
                WavePathSolver.prepareSurfaces(List.of(wall(0, 1), wall(5, 1))), (a, b) -> 1, 0, 0,
                new WavePathSolver.PathArrivalConsumer() {
                    @Override
                    public boolean include(List<WavePathSolver.Bounce> bounces) {
                        return bounces.size() == 2;
                    }

                    @Override
                    public void accept(List<WavePathSolver.Bounce> bounces, double amplitude, double delay, double phase) {
                        arrivals.add(new Arrival(bounces, amplitude, delay, phase));
                    }
                });
        assertEquals(1, result.paths());
        assertEquals(2, arrivals.getFirst().bounces().size());
        assertEquals(Math.sqrt(145) / 300, arrivals.getFirst().delay(), 1e-12);
    }

    @Test
    void oneBounceUsesExistingSolverExactly() {
        var surfaces = WavePathSolver.prepareSurfaces(List.of(wall(0, -0.5), wall(5, 0.75)));
        var direct = 6 / TX.distanceTo(RX);
        var delay = TX.distanceTo(RX) / 300;
        var old = WavePathSolver.evaluatePreparedWithDirectArrival(TX, RX, 100, 300, 6, 0.3, 4, surfaces, (a, b) -> 0.8, direct, delay);
        var updated = WavePathSolver.evaluatePreparedWithBounces(TX, RX, 100, 300, 6, 0.3, 4, 1, surfaces, (a, b) -> 0.8, direct, delay, null);
        assertEquals(old, updated);
    }

    @Test
    void cornerReflectionUsesBothFiniteFacesInOrder() {
        var source = p(2, 1, 0);
        var receiver = p(1, 3, 0);
        var bottom = new WavePathSolver.Surface(p(2, 0, 0), p(0, 1, 0), p(1, 0, 0), p(0, 0, 1), 2, 2, 1);
        var left = new WavePathSolver.Surface(p(0, 2, 0), p(1, 0, 0), p(0, 1, 0), p(0, 0, 1), 2, 2, 1);
        var arrivals = new ArrayList<Arrival>();
        WavePathSolver.evaluatePreparedWithBounces(source, receiver, 100, 300, 6, 0, 8, 2, WavePathSolver.prepareSurfaces(List.of(bottom, left)), (a, b) -> 1, 0, 0, (bounces, amplitude, delay, phase) -> arrivals.add(new Arrival(bounces, amplitude, delay, phase)));
        var doubleBounce = arrivals.stream().filter(a -> a.bounces().size() == 2).toList();
        assertEquals(1, doubleBounce.size());
        var path = doubleBounce.getFirst();
        assertEquals(0, path.bounces().getFirst().surfaceIndex());
        assertEquals(1, path.bounces().getLast().surfaceIndex());
        assertEquals(1.25, path.bounces().getFirst().point().x(), 1e-12);
        assertEquals(5.0 / 3, path.bounces().getLast().point().y(), 1e-12);
        assertEquals(5.0 / 300, path.delay(), 1e-12);
    }
}