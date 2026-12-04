package com.krimzik.spectra.math;

import org.junit.jupiter.api.Test;
import java.util.ArrayList;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class WavePreparedCoplanarGroupsTest {
    private record Arrival(List<WavePathSolver.Bounce> bounces, double amplitude, double delay, double phase) {}
    private record Reception(WavePathSolver.Result result, List<Arrival> arrivals) {}

    private static WavePathGeometry.Point p(double x, double y, double z) { return new WavePathGeometry.Point(x, y, z); }

    private static WavePathSolver.Surface face(double x, double z, double angle, double coefficient) {
        double c = Math.cos(angle), s = Math.sin(angle);
        return new WavePathSolver.Surface(p(x, 0, z), p(c, 0, s), p(-s, 0, c), p(0, 1, 0), 5, 5, coefficient, true);
    }

    private static Reception receive(WavePathSolver.PreparedSurfaces geometry, WavePathGeometry.Point tx, WavePathGeometry.Point rx) {
        var arrivals = new ArrayList<Arrival>();
        var result = WavePathSolver.evaluatePreparedWithBounces(tx, rx, 915000127, 299792458, 1, .3, 8, 3, geometry, (a,b) -> .8,
                .01, tx.distanceTo(rx)/299792458, (b,a,d,phase) -> arrivals.add(new Arrival(List.copyOf(b),a,d,phase)));
        return new Reception(result, List.copyOf(arrivals));
    }

    @Test
    void preparedShipGroupsPreserveSurfaceIndicesAndArrivalsAcrossOtherShipMotion() {
        var world = WavePathSolver.prepareSurfaces(List.of(face(-6,0,0,.8)));
        var first = List.of(List.of(face(5,0,.2,.6)), List.of(face(0,0,0,0)));
        var fixed = WavePathSolver.prepareCoplanarGroups(first, world.surfaceCount());
        assertEquals(3, fixed.endIndex());
        for (int i=0; i<12; i++) {
            var second = List.of(List.of(face(0,5+i*.1,1.4+i*.03,.9)), List.of(face(0,-5,-1.3,.7)));
            var changed = WavePathSolver.prepareCoplanarGroups(second, fixed.endIndex());
            var reused = WavePathSolver.combinePreparedCoplanarGroups(world, List.of(fixed,changed));
            var all = new ArrayList<>(first);
            all.addAll(second);
            var fresh = WavePathSolver.prepareSurfacesWithCoplanarGroups(world, all);
            assertEquals(5, reused.surfaceCount());
            assertEquals(fresh.planeCount(), reused.planeCount());
            for (int j=0; j<16; j++) {
                var tx=p(1,.1,j*.05); var rx=p(-1,.5,1+j*.1);
                assertEquals(receive(fresh,tx,rx), receive(reused,tx,rx));
            }
        }
        assertThrows(IllegalArgumentException.class, () -> WavePathSolver.combinePreparedCoplanarGroups(world,List.of(WavePathSolver.prepareCoplanarGroups(first,0))));
    }
}