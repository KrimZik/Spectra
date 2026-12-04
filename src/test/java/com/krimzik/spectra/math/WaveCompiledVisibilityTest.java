package com.krimzik.spectra.math;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

class WaveCompiledVisibilityTest {
    private record Arrival(List<WavePathSolver.Bounce> bounces, double amplitude, double delay, double phase) {}
    private record Reception(WavePathSolver.Result result, List<Arrival> arrivals) {}

    private static WavePathGeometry.Point p(double x, double y, double z) {
        return new WavePathGeometry.Point(x, y, z);
    }

    private static WavePathSolver.Surface tile(int axis, double offset, double u, double v, double coefficient, int sign) {
        return switch (axis) {
            case 0 -> new WavePathSolver.Surface(p(offset,u,v),p(sign,0,0),p(0,1,0),p(0,0,1),0.5,0.5,coefficient);
            case 1 -> new WavePathSolver.Surface(p(u,offset,v),p(0,sign,0),p(1,0,0),p(0,0,1),0.5,0.5,coefficient);
            default -> new WavePathSolver.Surface(p(u,v,offset),p(0,0,sign),p(1,0,0),p(0,1,0),0.5,0.5,coefficient);
        };
    }

    private static Reception evaluate(WavePathSolver.PreparedSurfaces geometry, WavePathGeometry.Point from, WavePathGeometry.Point to, int depth, int paths) {
        var arrivals = new ArrayList<Arrival>();
        WavePathSolver.CoordinateTransmission transmission = (x,y,z,a,b,c,d) -> 1.0;
        var result = WavePathSolver.evaluatePreparedWithBounces(from,to,123.456,300.0,1.0,0.32,paths,depth,geometry,transmission,0.005,from.distanceTo(to)/300.0, (bounces,amplitude,delay,phase) -> arrivals.add(new Arrival(List.copyOf(bounces),amplitude,delay,phase)));
        return new Reception(result,List.copyOf(arrivals));
    }

    private static List<List<WavePathSolver.Surface>> sparseGeometry() {
        var groups = new ArrayList<List<WavePathSolver.Surface>>();
        var random = new Random(5231L);
        for (int i = 0; i < 24; i++) {
            var group = new ArrayList<WavePathSolver.Surface>();
            var used = new HashSet<Integer>();
            while (used.size() < 16 + (i < 17 ? 1 : 0)) {
                int cell = random.nextInt(196);
                if (!used.add(cell)) continue;
                group.add(tile(i%3,(i/3+1)*(i%2==0?1:-1),cell%14-6.5,cell/14-6.5,i%5==0?-0.88:0.94,i%2==0?1:-1));
            }
            groups.add(group);
        }
        return groups;
    }

    private static WavePathSolver.PreparedSurfaces indexed(List<List<WavePathSolver.Surface>> groups) {
        return WavePathSolver.prepareSurfaces(groups.stream().flatMap(List::stream).toList());
    }

    private static WavePathSolver.PreparedSurfaces grouped(List<List<WavePathSolver.Surface>> groups) {
        return WavePathSolver.prepareSurfacesWithCoplanarGroups(WavePathSolver.prepareSurfaces(List.of()), groups);
    }

    @Test
    void sparseVisibilityPrunesTerminalCandidatesWithExactArrivals() {
        var groups = sparseGeometry();
        var compiled = indexed(groups);
        var reference = grouped(groups);
        assertEquals(24, compiled.planeCount());
        assertEquals(401, compiled.surfaceCount());
        assertEquals(24, compiled.sparseTilePlaneCount());
        var random = new Random(384L);
        var sources = new ArrayList<WavePathGeometry.Point>();
        var receivers = new ArrayList<WavePathGeometry.Point>();
        var expected = new ArrayList<Reception>();
        for (int i = 0; i < 96; i++) {
            var from = p(random.nextDouble()*4-2,random.nextDouble()*4-2,random.nextDouble()*4-2);
            var to = p(random.nextDouble()*4-2,random.nextDouble()*4-2,random.nextDouble()*4-2);
            sources.add(from);
            receivers.add(to);
            expected.add(evaluate(reference,from,to,3,8));
        }
        try (var cache = WavePathSolver.beginCacheProfiling()) {
            for (int i = 0; i < receivers.size(); i++) assertEquals(expected.get(i),evaluate(compiled,sources.get(i),receivers.get(i),3,8));
            assertTrue(cache.cardinalVisibilityPairs() > 0);
            assertTrue(cache.cardinalVisibilityPruned() > 0);
        }
    }

    @Test
    void sparseTileLookupPreservesBoundariesAndGeometryReplacement() {
        var first = new ArrayList<WavePathSolver.Surface>();
        var second = new ArrayList<WavePathSolver.Surface>();
        for (int u : new int[]{-4,-1,0,3}) {
            for (int v : new int[]{-4,-1,0,3}) {
                first.add(tile(0,-2,u+0.5,v+0.5,0.9,-1));
                second.add(tile(0,2,u+0.5,v+0.5,-0.85,1));
            }
        }
        var original = List.<List<WavePathSolver.Surface>>of(first,second);
        var changedFirst = new ArrayList<>(first);
        changedFirst.set(5,tile(0,-2,-0.5,-0.5,0.3,-1));
        var changed = List.<List<WavePathSolver.Surface>>of(changedFirst,second);
        var a = indexed(original);
        var b = indexed(changed);
        var referenceA = grouped(original);
        var referenceB = grouped(changed);
        assertEquals(2,a.sparseTilePlaneCount());
        assertEquals(2,b.sparseTilePlaneCount());
        for (double u : new double[]{-4,-1,-0.0,0.0,1,3,4}) {
            for (double v : new double[]{-4,-1,-0.0,0.0,1,3,4}) {
                var from = p(-0.5,u,v);
                var to = p(0.5,u,v);
                assertEquals(evaluate(referenceA,from,to,3,8),evaluate(a,from,to,3,8));
                assertEquals(evaluate(referenceB,from,to,3,8),evaluate(b,from,to,3,8));
            }
        }
    }

    @Test
    void compiledPrefixesPreserveExactArrivalsAcrossReceiverRegionsAndGeometryReplacement() {
        var groups = sparseGeometry();
        for (int i = 12; i < 24; i++) {
            var dense = new ArrayList<WavePathSolver.Surface>();
            for (int u = -2; u < 2; u++) {
                for (int v = -2; v < 2; v++) {
                    dense.add(tile(i%3,(i/3+1)*(i%2==0?1:-1),u+0.5,v+0.5,0.94,i%2==0?1:-1));
                }
            }
            groups.set(i,dense);
        }
        var first = indexed(groups);
        var changed = new ArrayList<>(groups);
        var changedPlane = new ArrayList<>(groups.getFirst());
        changedPlane.removeFirst();
        changed.set(0,changedPlane);
        var second = indexed(changed);
        assertEquals(24, first.planeCount());
        assertEquals(12, first.sparseTilePlaneCount());
        var random = new Random(521L);
        long plans = 0, pruned = 0, wide = 0;
        for (var geometry : List.of(first,second,first)) {
            var coldA = indexed(geometry == second ? changed : groups);
            var coldB = indexed(geometry == second ? changed : groups);
            var source = p(0.18,-0.23,0.35);
            var receivers = new ArrayList<WavePathGeometry.Point>();
            var expected = new ArrayList<Reception>();
            for (int i = 0; i < 96; i++) {
                var receiver = i < 80 ? p(random.nextDouble()*4-2,random.nextDouble()*0.8-0.4,random.nextDouble()*4-2)
                        : p((i%4)-2, i%2==0 ? -0.0 : 0.0, (i%5)-2 + (i%2==0 ? 1e-10 : -1e-10));
                receivers.add(receiver);
                expected.add(evaluate((i&1)==0 ? coldA : coldB,source,receiver,3,8));
            }
            try (var cache = WavePathSolver.beginCacheProfiling()) {
                for (int i = 0; i < receivers.size(); i++) assertEquals(expected.get(i),evaluate(geometry,source,receivers.get(i),3,8));
                plans += cache.compiledPrefixPlans();
                pruned += cache.compiledPrefixPruned();
                wide += cache.wideCachePairs();
            }
        }

        assertTrue(plans > 0);
        assertTrue(pruned > 0);
        assertTrue(wide > 0);
    }
}