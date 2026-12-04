package com.krimzik.spectra.math;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

class WaveRotatedBeamTest {
    private record Arrival(List<WavePathSolver.Bounce> bounces, double amplitude, double delay, double phase) {}
    private record Reception(WavePathSolver.Result result, List<Arrival> arrivals) {}

    private static WavePathGeometry.Point p(double x, double y, double z) {
        return new WavePathGeometry.Point(x, y, z);
    }

    private static WavePathGeometry.Point rotate(WavePathGeometry.Point point, double angle) {
        double c = Math.cos(angle), s = Math.sin(angle);
        return p(c * point.x() + s * point.z(), point.y(), -s * point.x() + c * point.z());
    }

    private static WavePathSolver.Surface face(int axis, double offset, double u, double v, double coefficient) {
        return switch (axis) {
            case 0 -> new WavePathSolver.Surface(p(offset, u, v), p(1,0,0), p(0,1,0), p(0,0,1), .5,.5,coefficient);
            case 1 -> new WavePathSolver.Surface(p(u,offset,v), p(0,1,0), p(1,0,0), p(0,0,1), .5,.5,coefficient);
            default -> new WavePathSolver.Surface(p(u,v,offset), p(0,0,1), p(1,0,0), p(0,1,0), .5,.5,coefficient);
        };
    }

    private static WavePathSolver.PreparedSurfaces geometry(int rotated, double angle, double shift, boolean distant) {
        var world = new ArrayList<WavePathSolver.Surface>();
        var ships = new ArrayList<List<WavePathSolver.Surface>>();
        var random = new Random(717);
        for (int i = 0; i < 15; i++) {
            var group = new ArrayList<WavePathSolver.Surface>();
            for (int j = 0; j < 5; j++) {
                var f = face(i % 3, (i / 3 + 1) * (i % 2 == 0 ? 1 : -1), random.nextInt(10)-4.5, random.nextInt(10)-4.5, i % 3 == 0 ? -.8 : .9);
                boolean ship = i < rotated;
                double theta = ship ? angle : 0;
                var center = rotate(f.center(), theta);
                double off = shift + (ship && distant ? 25 : 0);
                var transformed = new WavePathSolver.Surface(p(center.x()+off,center.y()+off,center.z()+off), rotate(f.normal(),theta), rotate(f.axisU(),theta), rotate(f.axisV(),theta), f.halfWidth(), f.halfHeight(), f.reflectionCoefficient());
                if (ship) group.add(transformed); else world.add(transformed);
            }
            if (!group.isEmpty()) ships.add(group);
        }
        return WavePathSolver.prepareSurfacesWithCoplanarGroups(WavePathSolver.prepareSurfaces(world), ships);
    }

    private static Reception receive(WavePathSolver.PreparedSurfaces geometry, WavePathGeometry.Point tx, WavePathGeometry.Point rx) {
        var arrivals = new ArrayList<Arrival>();
        WavePathSolver.CoordinateTransmission medium = (x,y,z,a,b,c,d) -> 1.0 / (1.0 + .001*d);
        var result = WavePathSolver.evaluatePreparedWithBounces(tx,rx,915e6,299792458,1,.23,8,3,geometry,medium,.005,tx.distanceTo(rx)/299792458, (bounces, amplitude, delay, phase) -> arrivals.add(new Arrival(List.copyOf(bounces), amplitude, delay, phase)));
        return new Reception(result, List.copyOf(arrivals));
    }

    @Test
    void repeatedSourceBeamPruningPreservesOrderedArrivalsForMixedAndRotatedPlanes() {
        for (double shift : new double[]{0,9e6,-9e6}) for (int rotated : new int[]{1,7,15}) for (boolean distant : new boolean[]{false,true}) {
            var geometry = geometry(rotated, .63, shift, distant);
            var tx = p(shift+.13,shift+.27,shift-.11);
            var other = p(shift+.27,shift-.13,shift+.11);
            var random = new Random(197);
            var receivers = new WavePathGeometry.Point[32];
            var expected = new ArrayList<Reception>();
            long baseline;
            try (var profile = WavePathSolver.beginCacheProfiling()) {
                for (int i = 0; i < receivers.length; i++) {
                    var rx = p(shift+random.nextDouble()*4-2,shift+random.nextDouble()*4-2,shift+random.nextDouble()*4-2);
                    receivers[i] = rx;
                    receive(geometry,other,rx);
                    expected.add(receive(geometry,tx,rx));
                }
                baseline = profile.evaluations();
                assertEquals(0L, profile.beamReusePairs());
            }
            try (var profile = WavePathSolver.beginCacheProfiling()) {
                for (int i = 0; i < receivers.length; i++) assertEquals(expected.get(i), receive(geometry,tx,receivers[i]));
                assertTrue(profile.beamReusePairs() > 0);
                assertTrue(profile.evaluations() < baseline);
            }
        }
    }
}