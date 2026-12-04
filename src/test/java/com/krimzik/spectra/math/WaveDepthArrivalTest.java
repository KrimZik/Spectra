package com.krimzik.spectra.math;

import org.junit.jupiter.api.Test;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import static org.junit.jupiter.api.Assertions.*;

class WaveDepthArrivalTest {
    private record Arrival(int depth, double amplitude, double delay, double phase) {}
    private record Evaluation(WavePathSolver.Result result, List<Integer> included, List<Arrival> arrivals) {}

    private static WavePathGeometry.Point p(double x, double y, double z) { return new WavePathGeometry.Point(x, y, z); }

    private static WavePathSolver.PreparedSurfaces room(boolean rotated) {
        var surfaces = new ArrayList<WavePathSolver.Surface>();
        for (int axis = 0; axis < 3; axis++) for (int k = -2; k <= 2; k++) {
            double offset = k * 2.0;
            if (axis == 1 && k == 0) continue;
            for (int u = -2; u < 2; u++) for (int v = -2; v < 2; v++) {
                if (u == 0 && v == 0) continue;
                surfaces.add(new WavePathSolver.Surface(axis == 0 ? p(offset, u + .5, v + .5) : axis == 1 ? p(u + .5, offset, v + .5) : p(u + .5, v + .5, offset), axis == 0 ? p(1, 0, 0) : axis == 1 ? p(0, 1, 0) : p(0, 0, 1), axis == 0 ? p(0, 1, 0) : p(1, 0, 0), axis == 2 ? p(0, 1, 0) : p(0, 0, 1), .5, .5, .8, true));
            }
        }
        if (rotated) {
            double r = Math.sqrt(.5);
            surfaces.add(new WavePathSolver.Surface(p(1, 2, 1), p(r, r, 0), p(-r, r, 0), p(0, 0, 1), 2, 2, .7));
        }
        return WavePathSolver.prepareSurfaces(surfaces);
    }

    private static Evaluation evaluate(WavePathSolver.PreparedSurfaces prepared, WavePathGeometry.Point tx, WavePathGeometry.Point rx, int depth, int paths, int excluded, boolean scalar, boolean visit, WavePathSolver.PathTransmission transmission) {
        var included = new ArrayList<Integer>();
        var arrivals = new ArrayList<Arrival>();
        WavePathSolver.PathArrivalConsumer consumer = scalar ? new WavePathSolver.DepthArrivalConsumer() {
            @Override public boolean includeDepth(int d) { included.add(d); return d != excluded; }
            @Override public void acceptDepth(int d, double a, double delay, double phase) { arrivals.add(new Arrival(d, a, delay, phase)); }
        } : new WavePathSolver.PathArrivalConsumer() {
            @Override public boolean include(List<WavePathSolver.Bounce> bounces) { included.add(bounces.size()); return bounces.size() != excluded; }
            @Override public void accept(List<WavePathSolver.Bounce> bounces, double a, double delay, double phase) { arrivals.add(new Arrival(bounces.size(), a, delay, phase)); }
        };
        double distance = tx.distanceTo(rx), amplitude = 1 / Math.max(1, distance);
        WavePathSolver.Result result = null;
        if (visit) WavePathSolver.visitPreparedWithBounces(tx, rx, 915000127, 299792458, 1, .3, paths, depth, prepared, transmission, amplitude, distance / 299792458, consumer);
        else result = WavePathSolver.evaluatePreparedWithBounces(tx, rx, 915000127, 299792458, 1, .3, paths, depth, prepared, transmission, amplitude, distance / 299792458, consumer);
        return new Evaluation(result, included, arrivals);
    }

    @Test
    void scalarConsumersPreserveFilteringAndDeliveryAcrossDepths() {
        var random = new Random(5231);
        WavePathSolver.CoordinateTransmission primitive = (fx, fy, fz, tx, ty, tz, d) -> .8;
        for (boolean rotated : new boolean[]{false, true}) {
            var a = room(rotated);
            var b = room(rotated);
            var tx = p(-.2, .5, .3);
            for (int i = 0; i < 72; i++) {
                var rx = p(random.nextDouble() * 3 - 1.5, random.nextDouble() + .2, random.nextDouble() * 3 - 1.5);
                int depth = i % 3 + 1, paths = i % 8 + 1, excluded = i % 4;
                boolean visit = i % 2 == 0;
                WavePathSolver.PathTransmission transmission = i % 5 == 0 ? (f, t) -> .8 : primitive;
                assertEquals(evaluate(a, tx, rx, depth, paths, excluded, false, visit, transmission), evaluate(b, tx, rx, depth, paths, excluded, true, visit, transmission));
            }
        }
    }

    @Test
    void depthOnlyCallbackCanNestSolvesWithoutOverwritingRetainedArrivals() {
        var prepared = room(false);
        var tx = p(-.2, .5, .3);
        var rx = p(.9, .4, 1.2);
        WavePathSolver.CoordinateTransmission transmission = (fx, fy, fz, x, y, z, d) -> .8;
        var expected = evaluate(prepared, tx, rx, 3, 8, -1, true, false, transmission);
        var received = new ArrayList<Arrival>();
        var consumer = (WavePathSolver.DepthArrivalConsumer) (depth, a, delay, phase) -> {
            evaluate(prepared, tx, p(1.3, .4, -.8), 2, 4, -1, true, false, transmission);
            received.add(new Arrival(depth, a, delay, phase));
        };
        double distance = tx.distanceTo(rx);
        var result = WavePathSolver.evaluatePreparedWithBounces(tx, rx, 915000127, 299792458, 1, .3, 8, 3, prepared, transmission, 1 / Math.max(1, distance), distance / 299792458, consumer);
        assertEquals(expected.result(), result);
        assertEquals(expected.arrivals(), received);
    }
}