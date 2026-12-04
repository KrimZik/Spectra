package com.krimzik.spectra.math;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

class WaveLargeGeometryReuseTest {
    private record Arrival(List<WavePathSolver.Bounce> bounces, double amplitude, double delay, double phase) {}
    private record Reception(WavePathSolver.Result result, List<Arrival> arrivals) {}

    private static WavePathGeometry.Point p(double x, double y, double z) {
        return new WavePathGeometry.Point(x, y, z);
    }

    private static List<WavePathSolver.Surface> geometry(boolean stable) {
        return geometry(stable, 24);
    }

    private static List<WavePathSolver.Surface> geometry(boolean stable, int planeCount) {
        var result = new ArrayList<WavePathSolver.Surface>();
        var random = new Random(24L);
        for (int i = 0; i < planeCount; i++) {
            double offset = (i / 3 + 1) * (i % 2 == 0 ? 1 : -1) * (stable && i >= 16 ? 8.0 : 1.2);
            double u = i == 0 ? 0.0 : 5.0 + random.nextDouble() * 5.0;
            double v = i == 0 ? 0.0 : 5.0 + random.nextDouble() * 5.0;
            double half = i == 0 ? 6.0 : 1.3;
            double coefficient = i % 7 == 0 ? -0.92 : 0.96;
            result.add(switch (i % 3) {
                case 0 -> new WavePathSolver.Surface(p(offset,u,v), p(1,0,0), p(0,1,0), p(0,0,1), half, half, coefficient);
                case 1 -> new WavePathSolver.Surface(p(u,offset,v), p(0,1,0), p(1,0,0), p(0,0,1), half, half, coefficient);
                default -> new WavePathSolver.Surface(p(u,v,offset), p(0,0,1), p(1,0,0), p(0,1,0), half, half, coefficient);
            });
        }
        return result;
    }

    private static Reception evaluate(WavePathSolver.PreparedSurfaces surfaces, WavePathGeometry.Point from, WavePathGeometry.Point to, int depth, int paths) {
        var arrivals = new ArrayList<Arrival>();
        WavePathSolver.CoordinateTransmission transmission = (x,y,z,a,b,c,d) -> 1.0;
        var result = WavePathSolver.evaluatePreparedWithBounces(from, to, 123.456, 300.0, 1.0, 0.32, paths, depth, surfaces, transmission, 0.005, from.distanceTo(to) / 300.0, (bounces, amplitude, delay, phase) -> arrivals.add(new Arrival(List.copyOf(bounces), amplitude, delay, phase)));
        return new Reception(result, List.copyOf(arrivals));
    }

    @Test
    void stableSelectedPlanesReuseCachesWithoutChangingArrivals() {
        var geometry = geometry(true);
        var coldA = WavePathSolver.prepareSurfaces(geometry);
        var coldB = WavePathSolver.prepareSurfaces(geometry);
        var warm = WavePathSolver.prepareSurfaces(geometry);
        assertEquals(24, warm.planeCount());
        assertTrue(warm.supportsImageReuse());
        var from = p(0.1, 0.2, 0.3);
        var receivers = new ArrayList<WavePathGeometry.Point>();
        var expected = new ArrayList<Reception>();
        var random = new Random(521L);
        for (int i = 0; i < 48; i++) {
            var to = p((random.nextDouble() - 0.5) * 0.2, (random.nextDouble() - 0.5) * 0.2, (random.nextDouble() - 0.5) * 0.2);
            receivers.add(to);
            expected.add(evaluate((i & 1) == 0 ? coldA : coldB, from, to, 3, 8));
        }
        assertTrue(expected.stream().anyMatch(r -> r.arrivals().stream().anyMatch(a -> !a.bounces().isEmpty())));
        try (var profile = WavePathSolver.beginSearchProfiling()) {
            for (int i = 0; i < receivers.size(); i++) assertEquals(expected.get(i), evaluate(warm, from, receivers.get(i), 3, 8));
            assertTrue(profile.summary().matches(".*largeSelectionHits=[1-9][0-9]* .*"));
        }
    }

    @Test
    void wideCacheSurvivesChangingSelectionAndSignedPlaneMask() {
        for (int planes : new int[]{17, 24, 32, 33, 16}) {
            var geometry = geometry(false, planes);
            var coldA = WavePathSolver.prepareSurfaces(geometry);
            var coldB = WavePathSolver.prepareSurfaces(geometry);
            var warm = WavePathSolver.prepareSurfaces(geometry);
            assertEquals(planes, warm.planeCount());
            var from = p(0.1, 0.2, 0.3);
            var random = new Random(521L);
            var receivers = new ArrayList<WavePathGeometry.Point>();
            var expected = new ArrayList<Reception>();
            for (int i = 0; i < 48; i++) {
                var to = p((random.nextDouble() - 0.5) * 7.0, (random.nextDouble() - 0.5) * 7.0, (random.nextDouble() - 0.5) * 7.0);
                receivers.add(to);
                expected.add(evaluate((i & 1) == 0 ? coldA : coldB, from, to, 3, 8));
            }
            try (var profile = WavePathSolver.beginCacheProfiling()) {
                for (int i = 0; i < receivers.size(); i++) assertEquals(expected.get(i), evaluate(warm, from, receivers.get(i), 3, 8));
                assertEquals(48L, profile.pairs());
                if (planes > 16 && planes <= 32) {
                    assertTrue(profile.wideCachePairs() > 0);
                    assertTrue(profile.imageHits() > 0);
                    if (planes >= 24) assertTrue(profile.wideSelectionChanges() > 0);
                } else assertEquals(0L, profile.wideCachePairs());
            }
        }
    }

    @Test
    void changingPlaneSelectionAndSourceCannotReuseWrongImages() {
        var geometry = geometry(false);
        var coldA = WavePathSolver.prepareSurfaces(geometry);
        var coldB = WavePathSolver.prepareSurfaces(geometry);
        var warm = WavePathSolver.prepareSurfaces(geometry);
        var random = new Random(182L);
        for (int depth = 2; depth <= 3; depth++) {
            for (int paths : new int[]{2, 4, 8}) {
                for (int tx = 0; tx < 3; tx++) {
                    var from = p(tx * 0.2, 0.2, 0.3);
                    var receivers = new ArrayList<WavePathGeometry.Point>();
                    var expected = new ArrayList<Reception>();
                    for (int i = 0; i < 24; i++) {
                        var to = p((random.nextDouble() - 0.5) * 7.0, (random.nextDouble() - 0.5) * 7.0, (random.nextDouble() - 0.5) * 7.0);
                        receivers.add(to);
                        expected.add(evaluate((i & 1) == 0 ? coldA : coldB, from, to, depth, paths));
                    }
                    for (int i = 0; i < receivers.size(); i++) assertEquals(expected.get(i), evaluate(warm, from, receivers.get(i), depth, paths));
                }
            }
        }
    }
    @Test
    void productionStageTimingDoesNotChangeReflectionResults() {
        var surfaces = new ArrayList<>(geometry(false));
        for (int i = -3; i < 4; i++) {
            for (int j = -3; j < 4; j++) {
                surfaces.add(new WavePathSolver.Surface(p(1.2, i + 0.5, j + 0.5), p(1,0,0), p(0,1,0), p(0,0,1), 0.5, 0.5, 0.92));
            }
        }
        var cold = WavePathSolver.prepareSurfaces(surfaces);
        var warm = WavePathSolver.prepareSurfaces(surfaces);
        var source = p(0.1, 0.2, 0.3);
        var receivers = new ArrayList<WavePathGeometry.Point>();
        var expected = new ArrayList<Reception>();
        var random = new Random(448L);
        for (int i = 0; i < 48; i++) {
            var receiver = p(random.nextDouble() * 4 - 2, random.nextDouble() * 4 - 2, random.nextDouble() * 4 - 2);
            receivers.add(receiver);
            expected.add(evaluate(cold, source, receiver, 3, 8));
        }
        try (var profile = WavePathSolver.beginSearchProfiling()) {
            for (int i = 0; i < receivers.size(); i++) assertEquals(expected.get(i), evaluate(warm, source, receivers.get(i), 3, 8));
            assertEquals(48L, profile.pairs());
            assertTrue(profile.prepareNanos() > 0L);
            assertTrue(profile.rankingNanos() > 0L);
            assertTrue(profile.singleNanos() > 0L);
            assertTrue(profile.searchNanos() >= profile.rankingNanos() + profile.geometryNanos() + profile.transmissionNanos() + profile.selectionNanos());
            assertTrue(profile.combineNanos() > 0L);
            assertTrue(profile.evaluated() > 0L);
        }
    }
    @Test
    void staticHalfspaceMasksPreserveArrivalsWithoutCardinalAcceleration() {
        var surfaces = geometry(false);
        var indexed = WavePathSolver.prepareSurfaces(surfaces);
        var unindexed = WavePathSolver.prepareSurfacesWithCoplanarGroups(WavePathSolver.prepareSurfaces(List.of()), surfaces.stream().map(List::of).toList());
        var random = new Random(934L);
        var transmitters = new ArrayList<WavePathGeometry.Point>();
        var receivers = new ArrayList<WavePathGeometry.Point>();
        var expected = new ArrayList<Reception>();
        for (int i = 0; i < 96; i++) {
            var from = p(random.nextDouble() - 0.5, random.nextDouble() - 0.5, random.nextDouble() - 0.5);
            var to = p(random.nextDouble() * 7 - 3.5, random.nextDouble() * 7 - 3.5, random.nextDouble() * 7 - 3.5);
            transmitters.add(from);
            receivers.add(to);
            expected.add(evaluate(unindexed, from, to, 3, 8));
        }
        try (var cache = WavePathSolver.beginCacheProfiling()) {
            for (int i = 0; i < receivers.size(); i++) {
                assertEquals(expected.get(i), evaluate(indexed, transmitters.get(i), receivers.get(i), 3, 8));
            }
            assertTrue(cache.staticSidePairs() > 0);
            assertTrue(cache.staticSidePruned() > 0);
        }
    }
}