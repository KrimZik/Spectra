package com.krimzik.spectra.math;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

class WaveRegionalVisibilityTest {
    private record Arrival(List<WavePathSolver.Bounce> bounces, double amplitude, double delay, double phase) {}
    private record Reception(WavePathSolver.Result result, List<Arrival> arrivals) {}

    private static WavePathGeometry.Point p(double x, double y, double z) {
        return new WavePathGeometry.Point(x, y, z);
    }

    private static WavePathSolver.PreparedSurfaces geometry(double shift, double distance, double angle) {
        var groups = new ArrayList<List<WavePathSolver.Surface>>();
        for (int i = 0; i < 15; i++) {
            double theta = i * .75, a = i < 7 ? 0.0 : theta + angle;
            double co = Math.cos(a), si = Math.sin(a);
            var n = p(co, 0, si);
            var u = p(-si, 0, co);
            var v = p(0, 1, 0);
            double cx = shift + Math.cos(theta) * (distance + i % 3), cz = Math.sin(theta) * (distance + i % 3);
            if (i < 3) { n = p(0, 1, 0); u = p(1, 0, 0); v = p(0, 0, 1); cx = shift; cz = 0; }
            var group = new ArrayList<WavePathSolver.Surface>();
            for (int j = 0; j < 3; j++) for (int k = 0; k < 3; k++) {
                if ((j + k + i) % 3 == 0) continue;
                double d = (j - 1) * .6, e = (k - 1) * .6;
                group.add(new WavePathSolver.Surface(p(cx + d*u.x() + e*v.x(), (i < 3 ? i*2 - 2 : 1) + d*u.y() + e*v.y(), cz + d*u.z() + e*v.z()), n, u, v, .3, .3, i % 3 == 0 ? -.8 : .8, true));
            }
            groups.add(group);
        }
        return WavePathSolver.prepareSurfacesWithCoplanarGroups(WavePathSolver.prepareSurfaces(List.of()), groups);
    }

    private static Reception receive(WavePathSolver.PreparedSurfaces geometry, WavePathGeometry.Point tx, WavePathGeometry.Point rx, int depth, int paths, double power, double frequency) {
        var arrivals = new ArrayList<Arrival>();
        var result = WavePathSolver.evaluatePreparedWithBounces(tx, rx, frequency, 299792458, power, .3, paths, depth, geometry, (a,b) -> .8, .01, tx.distanceTo(rx)/299792458, (bounces, amplitude, delay, phase) -> arrivals.add(new Arrival(List.copyOf(bounces), amplitude, delay, phase)));
        return new Reception(result, List.copyOf(arrivals));
    }

    @Test
    void movingEndpointsReuseConservativeRegionalMasksWithoutChangingArrivals() {
        long pruned = 0, hits = 0;
        for (double shift : new double[]{0.0, 9e6, -9e6}) {
            var geometry = geometry(shift, 3, 0);
            var random = new Random(128);
            var receivers = new WavePathGeometry.Point[64];
            for (int i = 0; i < receivers.length; i++) receivers[i] = p(shift + random.nextDouble()*1.8, .1 + random.nextDouble()*.8, random.nextDouble()*1.8);
            var transmitters = new WavePathGeometry.Point[8];
            for (int i = 0; i < transmitters.length; i++) transmitters[i] = p(shift + random.nextDouble()*1.8, .1 + random.nextDouble()*.8, random.nextDouble()*1.8);
            var expected = new ArrayList<Reception>();
            for (int i = 0; i < transmitters.length; i++) for (int j = 0; j < receivers.length; j++) {
                receive(geometry, p(shift - 3, .5, -3), receivers[j], 3, 8, 1, 915e6);
                expected.add(receive(geometry, transmitters[i], receivers[j], j % 19 == 0 ? 2 : 3, j % 17 == 0 ? 4 : 8, i % 2 == 0 ? .5 : 1.5, i % 2 == 0 ? 915e6 : 2.4e9));
            }
            int at = 0;
            try (var profile = WavePathSolver.beginCacheProfiling()) {
                for (int i = 0; i < transmitters.length; i++) for (int j = 0; j < receivers.length; j++)
                    assertEquals(expected.get(at++), receive(geometry, transmitters[i], receivers[j], j % 19 == 0 ? 2 : 3, j % 17 == 0 ? 4 : 8, i % 2 == 0 ? .5 : 1.5, i % 2 == 0 ? 915e6 : 2.4e9));
                pruned += profile.regionalPruned();
                hits += profile.regionalHits();
            }
            var changed = geometry(shift, 4, .17);
            for (int i = 0; i < 16; i++) {
                var rx = p(shift + 2.0 + (i % 2 == 0 ? 1e-9 : -1e-9), .5, i*.11);
                assertEquals(receive(geometry(shift, 4, .17), transmitters[0], rx, 3, 8, 1, 915e6), receive(changed, transmitters[0], rx, 3, 8, 1, 915e6));
            }
        }
        assertTrue(pruned > 0);
        assertTrue(hits > 0);
    }

    @Test
    void clusteredRegionPrefixesPreserveExactArrivalsAcrossCellBoundariesAndPoseChanges() {
        var random = new Random(721);
        long pruned = 0, reflected = 0;
        for (double shift : new double[]{0.0, 9e6, -9e6}) {
            for (double angle : new double[]{0.0, .31}) {
                var coldA = geometry(shift, 3, angle);
                var coldB = geometry(shift, 3, angle);
                var shared = geometry(shift, 3, angle);
                var tx = new WavePathGeometry.Point[6];
                var rx = new WavePathGeometry.Point[48];
                for (int i = 0; i < tx.length; i++) tx[i] = p(shift + .5 + (random.nextDouble() - .5) * .18, .5 + (random.nextDouble() - .5) * .18, .5 + (random.nextDouble() - .5) * .18);
                for (int i = 0; i < rx.length; i++) {
                    double center = i < 24 ? 2.0 : i < 40 ? 2.25 : 1.875;
                    double delta = i < 40 ? (random.nextDouble() - .5) * .18 : (i % 2 == 0 ? 1e-9 : -1e-9);
                    rx[i] = p(shift + center + delta, .5 + (random.nextDouble() - .5) * .18, .5 + (random.nextDouble() - .5) * .18);
                }
                var expected = new ArrayList<Reception>();
                int at = 0;
                for (var from : tx) for (int i = 0; i < rx.length; i++) {
                    int depth = i % 23 == 0 ? 2 : 3, paths = i % 11 == 0 ? 4 : 8;
                    double power = i % 5 == 0 ? .5 : 1.5;
                    var result = receive((at++ & 1) == 0 ? coldA : coldB, from, rx[i], depth, paths, power, 915e6);
                    expected.add(result);
                    reflected += result.arrivals().size() - 1;
                }
                at = 0;
                try (var profile = WavePathSolver.beginCacheProfiling()) {
                    for (var from : tx) for (int i = 0; i < rx.length; i++) {
                        int depth = i % 23 == 0 ? 2 : 3, paths = i % 11 == 0 ? 4 : 8;
                        double power = i % 5 == 0 ? .5 : 1.5;
                        assertEquals(expected.get(at++), receive(shared, from, rx[i], depth, paths, power, 915e6));
                    }
                    pruned += profile.regionalPruned();
                }
            }
        }
        assertTrue(pruned > 0);
        assertTrue(reflected > 0);
    }
}
