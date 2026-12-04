package com.krimzik.spectra.math;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

class WaveMultiBounceDistanceBoundTest {
    private record Arrival(List<WavePathSolver.Bounce> bounces, double amplitude, double delay, double phase) {}

    private static WavePathGeometry.Point p(double x, double y, double z) {
        return new WavePathGeometry.Point(x, y, z);
    }

    private static List<WavePathSolver.Surface> scene(double origin, int count, boolean finite, Random random) {
        var surfaces = new ArrayList<WavePathSolver.Surface>();
        for (int i = 0; i < count; i++) {
            int axis = i % 3;
            double offset = origin + (i / 3 - count / 6) * 3.0 + axis * 0.125;
            double sign = i % 2 == 0 ? 1 : -1;
            surfaces.add(new WavePathSolver.Surface(p(axis == 0 ? offset : origin, axis == 1 ? offset : origin, axis == 2 ? offset : origin), p(axis == 0 ? sign : 0, axis == 1 ? sign : 0, axis == 2 ? sign : 0), axis == 0 ? p(0, 1, 0) : p(1, 0, 0), axis == 2 ? p(0, 1, 0) : p(0, 0, 1), finite ? 2.25 + random.nextDouble() * 6 : 20.25, finite ? 2.25 + random.nextDouble() * 6 : 20.25, sign * (0.3 + random.nextDouble() * 0.7), i % 4 != 0));
        }
        return surfaces;
    }

    private static WavePathSolver.Result evaluate(WavePathSolver.PreparedSurfaces surfaces, WavePathGeometry.Point tx, WavePathGeometry.Point rx, int maxPaths, int depth, int mode, List<Arrival> arrivals, List<List<WavePathSolver.Bounce>> included) {
        double distance = tx.distanceTo(rx);
        return WavePathSolver.evaluatePreparedWithBounces(tx, rx, 915000127, 299792458, 1, 0.3, maxPaths, depth, surfaces,
                (a, b) -> mode == 0 ? 1.0 : mode == 1 ? Math.exp(-0.02 * a.distanceTo(b)) : a.distanceTo(b) > 12 ? Double.NaN : 0.95,
                mode == 2 ? Double.NaN : 1 / Math.max(1.0, distance), distance / 299792458,
                new WavePathSolver.PathArrivalConsumer() {
                    @Override
                    public boolean include(List<WavePathSolver.Bounce> bounces) {
                        included.add(bounces);
                        return mode != 2 || bounces.size() >= 2;
                    }

                    @Override
                    public void accept(List<WavePathSolver.Bounce> bounces, double amplitude, double delay, double phase) {
                        arrivals.add(new Arrival(bounces, amplitude, delay, phase));
                    }
                });
    }

    private static void verify(double origin, int count, boolean finite, int trials) {
        var random = new Random(5125 + count);
        var surfaces = scene(origin, count, finite, random);
        var cardinal = WavePathSolver.prepareSurfaces(surfaces);
        var general = WavePathSolver.prepareSurfacesWithCoplanarGroups(WavePathSolver.prepareSurfaces(List.of()), surfaces.stream().map(List::of).toList());
        for (int i = 0; i < trials; i++) {
            var tx = p(origin + random.nextDouble() * 8 - 4, origin + random.nextDouble() * 8 - 4, origin + random.nextDouble() * 8 - 4);
            var rx = p(origin + random.nextDouble() * 8 - 4, origin + random.nextDouble() * 8 - 4, origin + random.nextDouble() * 8 - 4);
            int paths = 2 + i % 7, depth = i % 4 == 0 ? 2 : 3, mode = i % 3;
            var actual = new ArrayList<Arrival>(); var expected = new ArrayList<Arrival>();
            var actualIncluded = new ArrayList<List<WavePathSolver.Bounce>>(); var expectedIncluded = new ArrayList<List<WavePathSolver.Bounce>>();
            assertEquals(evaluate(general, tx, rx, paths, depth, mode, expected, expectedIncluded), evaluate(cardinal, tx, rx, paths, depth, mode, actual, actualIncluded));
            assertEquals(expected, actual);
            assertEquals(expectedIncluded, actualIncluded);
        }
    }

    @Test
    void distanceBoundMatchesUnprunedSearchInDenseScene() {
        verify(0, 14, false, 144);
    }

    @Test
    void distanceBoundMatchesFinitePatchesAndPlaneSelectionLimit() {
        verify(0, 21, true, 144);
    }

    @Test
    void largeWorldCoordinatesAndFallbackMatchUnprunedSearch() {
        verify(29_999_900, 14, true, 96);
        verify(-100_000_100, 14, true, 96);
    }
}