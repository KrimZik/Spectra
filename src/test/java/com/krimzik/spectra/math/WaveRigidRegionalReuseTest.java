package com.krimzik.spectra.math;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

class WaveRigidRegionalReuseTest {
    private static WavePathGeometry.Point p(double x, double y, double z) { return new WavePathGeometry.Point(x,y,z); }

    private record Arrival(List<WavePathSolver.Bounce> bounces, double amplitude, double delay, double phase) {}
    private record Reception(WavePathSolver.Result result, List<Arrival> arrivals) {}

    private static Reception receive(WavePathSolver.PreparedSurfaces surfaces, WavePathGeometry.Point tx, WavePathGeometry.Point rx, int depth, int paths, double frequency, double loss) {
        var arrivals = new ArrayList<Arrival>();
        var result = WavePathSolver.evaluatePreparedWithBounces(tx,rx,frequency,299792458,1,.27,paths,depth,surfaces, (a,b)->loss,.01,tx.distanceTo(rx)/299792458, (bounces,a,d,ph)->arrivals.add(new Arrival(List.copyOf(bounces),a,d,ph)));
        return new Reception(result,List.copyOf(arrivals));
    }

    private static List<List<WavePathSolver.Surface>> geometry(double height) {
        var groups = new ArrayList<List<WavePathSolver.Surface>>();
        for (int i = 0; i < 15; i++) {
            double angle = i*.74, c = Math.cos(angle), s = Math.sin(angle), radius = 3+i%3;
            var group = new ArrayList<WavePathSolver.Surface>();
            for (int j = 0; j < 6; j++) {
                double u = (j%3-1)*.7, v = (j/3)*.7;
                group.add(new WavePathSolver.Surface(p(radius*c-u*s,height+v,radius*s+u*c),p(c,0,s),p(-s,0,c),p(0,1,0),.35,.35,.8,true));
            }
            groups.add(group);
        }
        return groups;
    }

    private static WavePathSolver.PreparedSurfaces prepared(List<List<WavePathSolver.Surface>> groups) {
        return WavePathSolver.prepareSurfacesWithCoplanarGroups(WavePathSolver.prepareSurfaces(List.of()),groups);
    }

    @Test
    void regionalEmptySearchPreservesDirectResultAndInvalidatesOnChangedGeometry() {
        var geometry = prepared(geometry(8));
        var random = new Random(781);
        var tx = new WavePathGeometry.Point[8]; var rx = new WavePathGeometry.Point[32];
        for (int i = 0; i < tx.length; i++) tx[i]=p(.1+random.nextDouble()*1.5,.1+random.nextDouble()*.7,.1+random.nextDouble()*1.5);
        for (int i = 0; i < rx.length; i++) rx[i]=p(.1+random.nextDouble()*1.5,.1+random.nextDouble()*.7,.1+random.nextDouble()*1.5);
        try (var profile = WavePathSolver.beginCacheProfiling()) {
            for (var t : tx) for (var r : rx) {
                var actual = receive(geometry,t,r,3,8,915e6,1);
                assertEquals(1,actual.result().paths());
                assertEquals(1,actual.arrivals().size());
                assertTrue(actual.arrivals().getFirst().bounces().isEmpty());
            }
            assertTrue(profile.regionalEmptyHits()>0);
        }
        var moved = prepared(geometry(0));
        boolean reflected = false;
        for (var t : tx) for (var r : rx) {
            var result = receive(moved,t,r,3,8,2.4e9,1);
            reflected |= result.arrivals().size()>1;
        }
        assertTrue(reflected);
    }

    private static WavePathGeometry.Point rotated(WavePathGeometry.Point p, double c, double s) {
        return p(c*p.x()+s*p.z(),p.y(),-s*p.x()+c*p.z());
    }

    private static List<List<WavePathSolver.Surface>> transform(List<List<WavePathSolver.Surface>> groups, double angle, double shift) {
        double c = Math.cos(angle), s = Math.sin(angle);
        return groups.stream().map(group -> group.stream().map(face -> {
            var center = rotated(face.center(),c,s);
            return new WavePathSolver.Surface(p(center.x()+shift,center.y(),center.z()),rotated(face.normal(),c,s),rotated(face.axisU(),c,s),rotated(face.axisV(),c,s),face.halfWidth(),face.halfHeight(),face.reflectionCoefficient(),face.materialInterface());
        }).toList()).toList();
    }

    @Test
    void localRejectionCandidatesRemainExactAcrossPosesAndMixedGeometry() {
        var local = geometry(0);
        var proof = WavePathSolver.compileRigidVisibility(local);
        assertNotNull(proof);
        var partial = WavePathSolver.compileRigidVisibility(local.subList(5,15));
        assertNotNull(partial);
        var random = new Random(919);
        long pruned = 0;
        for (double shift : new double[]{0,9e6,-9e6}) for (int frame=0;frame<4;frame++) {
            var groups = transform(local,.17*frame,shift);
            var base = WavePathSolver.prepareSurfaces(List.of());
            var expected = prepared(groups);
            var a = WavePathSolver.prepareCoplanarGroups(groups.subList(0,5),0);
            var b = WavePathSolver.prepareCoplanarGroups(groups.subList(5,15),a.endIndex(),partial);
            var mixed = WavePathSolver.combinePreparedCoplanarGroups(base,List.of(a,b));
            var rigid = WavePathSolver.combinePreparedCoplanarGroups(base,List.of(WavePathSolver.prepareCoplanarGroups(groups,0,proof)));
            var tx = new WavePathGeometry.Point[4]; var rx = new WavePathGeometry.Point[8];
            for (int i=0;i<tx.length;i++) tx[i]=p(shift+random.nextDouble()*2,random.nextDouble(),random.nextDouble()*2);
            for (int i=0;i<rx.length;i++) rx[i]=p(shift+random.nextDouble()*2,random.nextDouble(),random.nextDouble()*2);
            var reference = new ArrayList<Reception>();
            for (int i=0;i<tx.length;i++) for (int j=0;j<rx.length;j++) reference.add(receive(expected,tx[i],rx[j],j%3==0?2:3, j%2==0?4:8, i%2==0?915e6:2.4e9,j%5==0?0:1));
            for (var actual : List.of(rigid,mixed)) try (var profile=WavePathSolver.beginCacheProfiling()) {
                int at=0;
                for (int i=0;i<tx.length;i++) for (int j=0;j<rx.length;j++)
                    assertEquals(reference.get(at++),receive(actual,tx[i],rx[j],j%3==0?2:3,j%2==0?4:8,i%2==0?915e6:2.4e9,j%5==0?0:1));
                pruned+=profile.rigidPrefixPruned();
            }
        }
        assertTrue(pruned>0);
    }
}