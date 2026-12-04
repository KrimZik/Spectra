package com.krimzik.spectra.math;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

class WaveReceiverGroupTest {
    private record Arrival(List<WavePathSolver.Bounce> bounces, double amplitude, double delay, double phase) {}
    private record Reception(WavePathSolver.Result result, List<Arrival> arrivals) {}

    private static WavePathGeometry.Point p(double x, double y, double z) {
        return new WavePathGeometry.Point(x, y, z);
    }

    private static WavePathSolver.Surface tile(int axis, double offset, double u, double v, double coefficient) {
        return switch (axis) {
            case 0 -> new WavePathSolver.Surface(p(offset,u,v),p(1,0,0),p(0,1,0),p(0,0,1),0.5,0.5,coefficient);
            case 1 -> new WavePathSolver.Surface(p(u,offset,v),p(0,-1,0),p(1,0,0),p(0,0,1),0.5,0.5,coefficient);
            default -> new WavePathSolver.Surface(p(u,v,offset),p(0,0,1),p(1,0,0),p(0,1,0),0.5,0.5,coefficient);
        };
    }

    private static WavePathSolver.PreparedSurfaces geometry(int planes, int sparse, long seed) {
        return geometry(planes, sparse, seed, 0.0);
    }

    private static WavePathSolver.PreparedSurfaces geometry(int planes, int sparse, long seed, double shift) {
        var random = new Random(seed);
        var surfaces = new ArrayList<WavePathSolver.Surface>();
        for (int i = 0; i < planes; i++) {
            int width = i < sparse ? 14 : 5;
            var cells = new HashSet<Integer>();
            while (cells.size() < 17) {
                int cell = random.nextInt(width * width);
                if (!cells.add(cell)) continue;
                surfaces.add(tile(i % 3, shift + (i / 3 + 1) * (i % 2 == 0 ? 1 : -1), shift + cell % width - width / 2 + 0.5, shift + cell / width - width / 2 + 0.5, i % 5 == 0 ? -0.88 : 0.94));
            }
        }
        return WavePathSolver.prepareSurfaces(surfaces);
    }

    private static WavePathGeometry.Point[] positions(int count, long seed) {
        var random = new Random(seed);
        var positions = new WavePathGeometry.Point[count];
        for (int i = 0; i < count; i++) positions[i] = p(random.nextDouble()*4-2, random.nextDouble()*0.8-0.4, random.nextDouble()*4-2);
        positions[0] = p(-0.0, 0, 0);
        if (count > 1) positions[1] = p(1, -1, 2);
        if (count > 2) positions[2] = p(Math.nextDown(1.0), Math.nextUp(-1.0), -2);
        return positions;
    }

    private static Reception receive(WavePathSolver.PreparedSurfaces geometry, WavePathGeometry.Point source, WavePathGeometry.Point receiver, int depth, int paths, double amplitude, double frequency) {
        var arrivals = new ArrayList<Arrival>();
        WavePathSolver.CoordinateTransmission transmission = (x,y,z,a,b,c,d) -> 1.0 / (1.0 + 0.0001 * d);
        var result = WavePathSolver.evaluatePreparedWithBounces(source, receiver, frequency, 300, amplitude, 0.32, paths, depth, geometry, transmission, 0.005, source.distanceTo(receiver)/300, (bounces, value, delay, phase) -> arrivals.add(new Arrival(List.copyOf(bounces), value, delay, phase)));
        return new Reception(result, List.copyOf(arrivals));
    }

    @Test
    void groupedMasksPreserveExactOrderedArrivalsAcrossSourceAndGeometryChanges() {
        var first = geometry(24, 24, 5231);
        var second = geometry(32, 32, 5232);
        var third = geometry(24, 12, 5233);
        assertTrue(first.supportsReceiverMasks());
        assertTrue(second.supportsReceiverMasks());
        var positions = positions(64, 201);
        var sources = positions(4, 191);
        var geometries = List.of(first, second, third, first);
        var expected = new ArrayList<Reception>();
        for (int g = 0; g < geometries.size(); g++) for (int i = 0; i < sources.length; i++) for (int row = 0; row < positions.length; row++) {
            expected.add(receive(geometries.get(g), sources[i], positions[row], 3, 8, 1 + row * 0.01, 123.456 + row));
        }
        int index = 0;
        try (var profile = WavePathSolver.beginCacheProfiling(); var group = WavePathSolver.beginReceiverGroup(positions)) {
            for (int g = 0; g < geometries.size(); g++) for (int i = 0; i < sources.length; i++) for (int row = 0; row < positions.length; row++) {
                group.select(row);
                assertEquals(expected.get(index++), receive(geometries.get(g), sources[i], positions[row], 3, 8, 1 + row * 0.01, 123.456 + row));
            }
            assertTrue(profile.groupPairs() > 0);
            assertTrue(profile.groupPlans() > 0);
            assertTrue(profile.groupRejected() > 0);
            assertTrue(profile.groupReceiverTests() > 0);
        }
    }

    @Test
    void groupSizesAndMismatchedPositionsDoNotChangeResults() {
        var geometry = geometry(24, 24, 5231);
        var source = p(0.1, 0.2, -0.3);
        for (int count : new int[]{1, 15, 16, 31, 64}) {
            var positions = positions(count, 77);
            var expected = new ArrayList<Reception>();
            for (int row = 0; row < count; row++) {
                var receiver = row % 7 == 0 ? p(positions[row].x()+0.01, positions[row].y(), positions[row].z()) : positions[row];
                expected.add(receive(geometry, source, receiver, 3, 8, 1, 123.456));
            }
            try (var group = WavePathSolver.beginReceiverGroup(positions)) {
                for (int row = 0; row < count; row++) {
                    group.select(row);
                    var receiver = row % 7 == 0 ? p(positions[row].x()+0.01, positions[row].y(), positions[row].z()) : positions[row];
                    assertEquals(expected.get(row), receive(geometry, source, receiver, 3, 8, 1, 123.456));
                }
                for (int row = count - 1; row >= 0; row--) {
                    group.select(row);
                    var receiver = row % 7 == 0 ? p(positions[row].x()+0.01, positions[row].y(), positions[row].z()) : positions[row];
                    assertEquals(expected.get(row), receive(geometry, source, receiver, 3, 8, 1, 123.456));
                }
            }
        }
    }

    @Test
    void groupDoesNotChangeSmallerPathLimitsOrShallowerSearches() {
        var geometry = geometry(24, 24, 5231);
        var source = p(-1.4, 0.2, 0.3);
        var positions = positions(32, 84);
        for (int depth : new int[]{1, 2, 3}) for (int paths : new int[]{2, 4, 8}) {
            var expected = new ArrayList<Reception>();
            for (var receiver : positions) expected.add(receive(geometry, source, receiver, depth, paths, 1, 123.456));
            try (var group = WavePathSolver.beginReceiverGroup(positions)) {
                for (int row = 0; row < positions.length; row++) {
                    group.select(row);
                    assertEquals(expected.get(row), receive(geometry, source, positions[row], depth, paths, 1, 123.456));
                }
            }
        }
    }

    @Test
    void hierarchyMatchesFlatMasksAtLargeCoordinatesAndReportsRegionWork() {
        for (double shift : new double[]{0.0, 9_000_000.0, -9_000_000.0}) {
            var geometry = geometry(24, 24, 5231, shift);
            var positions = positions(64, 201);
            var sources = positions(3, 191);
            for (int row = 0; row < positions.length; row++) {
                var r = positions[row];
                positions[row] = p(r.x()+shift, r.y()+shift, r.z()+shift);
            }
            for (int i = 0; i < sources.length; i++) {
                var t = sources[i];
                sources[i] = p(t.x()+shift, t.y()+shift, t.z()+shift);
            }
            var expected = new ArrayList<Reception>();
            long flatTests;
            try (var profile = WavePathSolver.beginCacheProfiling(); var group = WavePathSolver.beginReceiverGroup(positions, false)) {
                for (var source : sources) for (int row = 0; row < positions.length; row++) {
                    group.select(row);
                    expected.add(receive(geometry, source, positions[row], 3, 8, 1, 123.456));
                }
                flatTests = profile.groupReceiverTests();
                assertEquals(0L, profile.groupRegionTests());
            }
            try (var profile = WavePathSolver.beginCacheProfiling(); var group = WavePathSolver.beginReceiverGroup(positions)) {
                int i = 0;
                for (var source : sources) for (int row = 0; row < positions.length; row++) {
                    group.select(row);
                    assertEquals(expected.get(i++), receive(geometry, source, positions[row], 3, 8, 1, 123.456));
                }
                if (shift == 0.0) {
                    assertTrue(profile.groupRegionTests() > 0);
                    assertTrue(profile.groupRegionRejected() > 0);
                    assertTrue(profile.groupReceiverTests() < flatTests);
                }
            }
        }
    }

    @Test
    void geometryReusePreservesExactFrequencySpecificSelectionAndUnknownCandidates() {
        for (int sparse : new int[]{12, 24}) {
            var geometry = geometry(24, sparse, 5231);
            assertTrue(geometry.supportsReceiverMasks());
            var receivers = positions(32, 201);
            var sources = positions(3, 191);
            var cache = new StationaryReflectionCache();
            var scope = new Object();
            WavePathSolver.CoordinateTransmission[] media = {
                    (x,y,z,X,Y,Z,d) -> 1.0 / (1.0 + 0.001 * d),
                    (x,y,z,X,Y,Z,d) -> 1.0 / (1.0 + 0.25 * d * (1.0 + Math.abs(Y-y))),
                    (x,y,z,X,Y,Z,d) -> 1.0,
                    (x,y,z,X,Y,Z,d) -> Math.abs(X-x) > 1.0 ? 0.0 : 1.0
            };
            for (int f = 0; f < media.length; f++) {
                var medium = media[f];
                double frequency = 915e6 + f * 1.2e9;
                int maxPaths = f == 2 ? 4 : 8;
                double amplitude = f == 3 ? 0.03 : 1.0;
                var expected = new ArrayList<WavePathSolver.Result>();
                for (var tx : sources) for (var rx : receivers) {
                    expected.add(WavePathSolver.evaluatePreparedWithBounces(tx, rx, frequency, 299792458, amplitude, -0.32, maxPaths, 3, geometry, medium, 0.005, tx.distanceTo(rx)/299792458, null));
                }
                int index = 0;
                try (var group = WavePathSolver.beginReceiverGroup(receivers)) {
                    for (var tx : sources) for (int row = 0; row < receivers.length; row++) {
                        var rx = receivers[row];
                        group.select(row);
                        var actual = cache.resolve(scope, tx, rx, amplitude, maxPaths, 3, f, geometry, () -> medium);
                        assertEquals(expected.get(index++), actual.combine(frequency, 299792458, -0.32, 0.005, tx.distanceTo(rx)/299792458));
                    }
                }
            }
            var stats = cache.stats();
            assertEquals(96, stats.geometryEntries());
            assertEquals(288L, stats.geometryHits());
            assertTrue(stats.geometryRejected() > 0);
            assertTrue(stats.geometryReused() > 0);
            cache.clear();
            assertEquals(0, cache.stats().geometryEntries());
            var next = geometry(24, sparse, 5232);
            var tx = sources[0]; var rx = receivers[0];
            var actual = cache.resolve(new Object(), tx, rx, 1, 8, 3, 0, next, () -> media[0]);
            assertEquals(WavePathSolver.evaluatePreparedWithBounces(tx, rx, 915e6, 299792458, 1, -0.32, 8, 3, next, media[0], 0.005, tx.distanceTo(rx)/299792458, null), actual.combine(915e6, 299792458, -0.32, 0.005, tx.distanceTo(rx)/299792458));
            assertEquals(1, cache.stats().geometryEntries());
        }
    }
}