package com.krimzik.spectra.math;

import org.junit.jupiter.api.Test;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import static org.junit.jupiter.api.Assertions.*;

class WaveBeamReuseTest {
    private static WavePathGeometry.Point p(double x, double y, double z) { return new WavePathGeometry.Point(x, y, z); }

    private static List<WavePathSolver.Surface> room(double shift, boolean rotated) {
        var surfaces = new ArrayList<WavePathSolver.Surface>();
        for (int a = 0; a < 3; a++) for (int k = -2; k <= 2; k++) {
            if (a == 1 && k == 0) continue;
            double offset = a == 1 ? k + 1 : k < 0 ? k - 1 : k + 1;
            for (int u = -2; u < 2; u++) for (int v = -2; v < 2; v++) {
                if ((u == 0 && v == 0) || (u == 1 && v == -2) || (a != 1 && (v < 0 || v >= 2))) continue;
                var center = a == 0 ? p(offset + shift, v + 0.5, u + 0.5) : a == 1 ? p(u + 0.5 + shift, offset, v + 0.5) : p(u + 0.5 + shift, v + 0.5, offset);
                surfaces.add(new WavePathSolver.Surface(center, a == 0 ? p(1, 0, 0) : a == 1 ? p(0, 1, 0) : p(0, 0, 1), a == 0 ? p(0, 1, 0) : p(1, 0, 0), a == 2 ? p(0, 1, 0) : p(0, 0, 1), 0.5, 0.5, 0.8, true));
            }
        }
        if (rotated) {
            double r = Math.sqrt(0.5);
            surfaces.add(new WavePathSolver.Surface(p(shift + 2, 1, 2), p(r, r, 0), p(-r, r, 0), p(0, 0, 1), 2, 2, 0.7));
        }
        return surfaces;
    }

    private record Arrival(List<WavePathSolver.Bounce> bounces, double amplitude, double delay, double phase) {}
    private record Evaluation(WavePathSolver.Result result, List<Arrival> arrivals, List<List<WavePathSolver.Bounce>> filtered) {}

    private static Evaluation evaluate(WavePathSolver.PreparedSurfaces prepared, WavePathGeometry.Point tx, WavePathGeometry.Point rx, int depth, int paths, boolean filter) {
        return evaluate(prepared, tx, rx, depth, paths, filter, (a, b) -> 0.5);
    }

    private static Evaluation evaluate(WavePathSolver.PreparedSurfaces prepared, WavePathGeometry.Point tx, WavePathGeometry.Point rx, int depth, int paths, boolean filter, WavePathSolver.PathTransmission transmission) {
        var arrivals = new ArrayList<Arrival>();
        var filtered = new ArrayList<List<WavePathSolver.Bounce>>();
        double distance = tx.distanceTo(rx);
        var result = WavePathSolver.evaluatePreparedWithBounces(tx, rx, 915000127, 299792458, 1, 0.3, paths, depth, prepared,
                transmission, 1.0 / Math.max(1.0, distance), distance / 299792458, new WavePathSolver.PathArrivalConsumer() {
                    @Override
                    public boolean include(List<WavePathSolver.Bounce> bounces) {
                        filtered.add(List.copyOf(bounces));
                        return !filter || bounces.size() != 2;
                    }

                    @Override
                    public void accept(List<WavePathSolver.Bounce> bounces, double amplitude, double delay, double phase) {
                        arrivals.add(new Arrival(bounces, amplitude, delay, phase));
                    }
                });
        return new Evaluation(result, List.copyOf(arrivals), List.copyOf(filtered));
    }

    private static long count(String summary, String key) {
        int start = summary.indexOf(key + "=") + key.length() + 1;
        return Long.parseLong(summary.substring(start, summary.indexOf(' ', start)));
    }

    private static void compare(double shift, boolean rotated, boolean expectPruning) {
        var faces = room(shift, rotated);
        var shared = WavePathSolver.prepareSurfaces(faces);
        var tx = p(shift - 0.2, 0.5, 0.3);
        var random = new Random(923);
        var receivers = new ArrayList<WavePathGeometry.Point>();
        var expected = new ArrayList<Evaluation>();
        for (int i = 0; i < 40; i++) {
            var rx = p(shift + random.nextDouble() * 1.8, 0.1 + random.nextDouble() * 0.8, random.nextDouble() * 1.8);
            receivers.add(rx);
            expected.add(evaluate(WavePathSolver.prepareSurfaces(faces), tx, rx, i % 9 == 0 ? 2 : 3, i % 11 == 0 ? 4 : 8, i % 7 == 0));
        }
        try (var profile = WavePathSolver.beginSearchProfiling()) {
            for (int i = 0; i < receivers.size(); i++) assertEquals(expected.get(i), evaluate(shared, tx, receivers.get(i), i % 9 == 0 ? 2 : 3, i % 11 == 0 ? 4 : 8, i % 7 == 0));
            assertEquals(expectPruning, count(profile.summary(), "beamRejected") > 0);
            assertEquals(expectPruning, count(profile.summary(), "regionPlans") > 0);
        }
        var moved = p(tx.x() + 0.1, tx.y(), tx.z());
        for (var rx : receivers.subList(0, 3)) assertEquals(evaluate(WavePathSolver.prepareSurfaces(faces), moved, rx, 3, 8, false), evaluate(shared, moved, rx, 3, 8, false));
    }

    @Test
    void finiteBeamsPreserveExactArrivalsAndFilterOrder() { compare(0, false, true); }

    @Test
    void rotatedSurfacesPreserveExactArrivalsWithBeamPruning() { compare(0, true, true); }

    @Test
    void largeCoordinatesRetainGeneralSearch() { compare(10000010, false, false); }
    @Test
    void orderedMasksPreserveResultsAcrossRegionBoundariesAndChangingPathLimits() {
        var faces = room(0, false);
        var prepared = WavePathSolver.prepareSurfaces(faces);
        var tx = p(-0.2, 0.5, 0.3);
        for (int i = 0; i < 48; i++) {
            double x = (i % 8 - 4) * 2.0 + (i % 2 == 0 ? 1e-9 : -1e-9);
            double z = (i / 8 - 3) * 2.0;
            var rx = p(x, 0.5, z);
            int depth = i % 5 == 0 ? 2 : 3;
            int paths = 2 + 2 * (i % 4);
            assertEquals(evaluate(WavePathSolver.prepareSurfaces(faces), tx, rx, depth, paths, i % 3 == 0), evaluate(prepared, tx, rx, depth, paths, i % 3 == 0));
        }
    }

    @Test
    void multiBounceFilterReceivesImmutableRetainedPaths() {
        var faces = room(0, false);
        var tx = p(-0.2, 0.5, 0.3);
        var rx = p(0.8, 0.5, 0.8);
        int[] visited = {0};
        WavePathSolver.evaluatePreparedWithBounces(tx, rx, 915e6, 299792458, 1, 0.3, 8, 3,
                WavePathSolver.prepareSurfaces(faces), (a, b) -> 0.5, 1.0, tx.distanceTo(rx) / 299792458,
                new WavePathSolver.PathArrivalConsumer() {
                    @Override
                    public boolean include(List<WavePathSolver.Bounce> bounces) {
                        if (bounces.size() > 1) {
                            visited[0]++;
                            assertThrows(UnsupportedOperationException.class, () -> bounces.remove(0));
                        }
                        return true;
                    }

                    @Override
                    public void accept(List<WavePathSolver.Bounce> bounces, double amplitude, double delay, double phase) {}
                });
        assertTrue(visited[0] > 0);
    }
    @Test
    void terminalSideMasksPreserveOnPlaneAndNearPlaneReceivers() {
        var faces = room(0, false);
        var shared = WavePathSolver.prepareSurfaces(faces);
        var tx = p(-0.2, 0.5, 0.3);
        var receivers = new ArrayList<WavePathGeometry.Point>();
        var depths = new ArrayList<Integer>();
        var expected = new ArrayList<Evaluation>();
        for (int repeat = 0; repeat < 4; repeat++) for (double x : new double[]{-3, -2, 1, 2, 3}) for (double epsilon : new double[]{-1e-10, 0, 1e-10}) {
            var rx = p(x + epsilon, 0.5, 0.8);
            int depth = repeat % 2 + 2;
            receivers.add(rx);
            depths.add(depth);
            expected.add(evaluate(WavePathSolver.prepareSurfaces(faces), tx, rx, depth, 8, false));
        }
        try (var profile = WavePathSolver.beginSearchProfiling()) {
            for (int i = 0; i < receivers.size(); i++) assertEquals(expected.get(i), evaluate(shared, tx, receivers.get(i), depths.get(i), 8, false));
            assertTrue(count(profile.summary(), "terminalSideRejected") > 0);
        }
    }

    @Test
    void coordinateTransmissionPreservesExactLegsAndArrivals() {
        record Leg(WavePathGeometry.Point from, WavePathGeometry.Point to, double distance) {}
        var faces = room(0, false);
        var tx = p(-0.2, 0.5, 0.3);
        var rx = p(0.8, 0.6, 0.7);
        var oldLegs = new ArrayList<Leg>();
        var newLegs = new ArrayList<Leg>();
        for (int cap : new int[]{2, 4, 8}) for (int depth : new int[]{2, 3}) {
            oldLegs.clear(); newLegs.clear();
            var pointTransmission = new WavePathSolver.PathTransmission() {
                @Override public double factor(WavePathGeometry.Point a, WavePathGeometry.Point b) { throw new AssertionError("Expected supplied distance"); }
                @Override public double factor(WavePathGeometry.Point a, WavePathGeometry.Point b, double distance) {
                    oldLegs.add(new Leg(a, b, distance));
                    return distance > 5 ? 0.0 : 0.75;
                }
            };
            WavePathSolver.CoordinateTransmission coordinateTransmission = (ax, ay, az, bx, by, bz, distance) -> {
                newLegs.add(new Leg(p(ax, ay, az), p(bx, by, bz), distance));
                return distance > 5 ? 0.0 : 0.75;
            };
            assertEquals(evaluate(WavePathSolver.prepareSurfaces(faces), tx, rx, depth, cap, true, pointTransmission), evaluate(WavePathSolver.prepareSurfaces(faces), tx, rx, depth, cap, true, coordinateTransmission));
            assertEquals(oldLegs, newLegs);
            assertTrue(!newLegs.isEmpty());
        }
    }
    @Test
    void adaptiveTerminalChecksPreserveExactResultsAndRemainObservable() {
        var faces = room(0, false);
        var shared = WavePathSolver.prepareSurfaces(faces);
        var tx = p(-0.2, 0.5, 0.3);
        var receivers = new ArrayList<WavePathGeometry.Point>();
        var expected = new ArrayList<Evaluation>();
        var random = new Random(1193);
        for (int i = 0; i < 64; i++) {
            var rx = p(-1.9 + 3.8 * random.nextDouble(), 0.1 + 0.8 * random.nextDouble(), -1.9 + 3.8 * random.nextDouble());
            receivers.add(rx);
            expected.add(evaluate(WavePathSolver.prepareSurfaces(faces), tx, rx, 3, 8, i % 7 == 0));
        }
        try (var profile = WavePathSolver.beginSearchProfiling()) {
            for (int i = 0; i < receivers.size(); i++) assertEquals(expected.get(i), evaluate(shared, tx, receivers.get(i), 3, 8, i % 7 == 0));
            String summary = profile.summary();
            assertTrue(count(summary, "regionActivePairs") > 0);
            assertTrue(count(summary, "terminalFirstPairs") > 0);
            assertTrue(count(summary, "lazyTerminalChecks") > 0);
            assertTrue(count(summary, "lazyTerminalMisses") > 0);
            assertTrue(count(summary, "lazyTerminalMisses") <= count(summary, "lazyTerminalChecks"));
        }
        try (var profile = WavePathSolver.beginSearchProfiling()) {
            for (var rx : receivers.subList(0, 8)) assertEquals(evaluate(WavePathSolver.prepareSurfaces(faces), tx, rx, 3, 2, false), evaluate(shared, tx, rx, 3, 2, false));
            assertEquals(0L, count(profile.summary(), "terminalFirstPairs"));
            assertEquals(0L, count(profile.summary(), "lazyTerminalChecks"));
        }
    }
}