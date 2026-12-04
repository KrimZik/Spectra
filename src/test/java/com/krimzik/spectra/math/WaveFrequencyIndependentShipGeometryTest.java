package com.krimzik.spectra.math;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class WaveFrequencyIndependentShipGeometryTest {
    private static WavePathGeometry.Point p(double x, double y, double z) { return new WavePathGeometry.Point(x,y,z); }

    private static WavePathSolver.PreparedSurfaces scene(boolean distant, double shift) {
        var faces = new ArrayList<WavePathSolver.Surface>();
        for (int i = 0; i < 15; i++) {
            double angle = i * .74, c = Math.cos(angle), s = Math.sin(angle);
            double radius = distant ? 10 + i % 3 : 3 + i % 3;
            faces.add(new WavePathSolver.Surface(p(shift + radius*c, distant ? 60 : 0, radius*s), p(c,0,s),p(-s,0,c),p(0,1,0),distant ? .25 : 3,distant ? .25 : 4,.8,true));
        }
        return WavePathSolver.prepareSurfaces(faces);
    }

    private record Arrival(double amplitude, double distance, double phase) {}

    private static List<Arrival> solve(WavePathSolver.PreparedSurfaces geometry, WavePathGeometry.Point tx, WavePathGeometry.Point rx, double amplitude, int paths, int bounces, WavePathSolver.PathTransmission medium) {
        var result = new ArrayList<Arrival>();
        WavePathSolver.visitPreparedWithBounces(tx,rx,1,1,amplitude,0,paths,bounces,geometry,medium,0,0, (WavePathSolver.DepthArrivalConsumer)(depth,a,d,ph) -> { if (depth != 0) result.add(new Arrival(a,d,ph)); });
        return result;
    }

    private static List<Arrival> cached(StationaryReflectionCache.Paths paths) {
        var result = new ArrayList<Arrival>();
        paths.forEach(1,0,(a,d,ph)->result.add(new Arrival(a,d,ph)));
        return result;
    }

    @Test
    void emptyGeometrySkipsNewCarrierButNotNewEndpointOrGeometry() {
        var cache = new StationaryReflectionCache();
        var geometry = scene(true,0);
        var scope = new Object();
        var tx = p(.1,.3,.4); var rx = p(.7,.5,.8);
        assertEquals(0, solve(geometry,tx,rx,1,8,3,(a,b)->1).size());
        assertEquals(0, cache.resolve(scope,tx,rx,1,8,3,915,geometry,()->(a,b)->0).size());
        assertEquals(1, cache.stats().geometryEmptyRecorded());
        assertEquals(0, cache.resolve(scope,tx,rx,2,4,3,2400,geometry,()->{throw new AssertionError("Empty geometry traversed");}).size());
        assertEquals(1, cache.stats().geometryEmptyHits());
        var calls = new AtomicInteger();
        cache.resolve(scope,tx,p(.7,.5,.81),1,8,3,2400,geometry,()->{calls.incrementAndGet();return (a,b)->1;});
        var moved = scene(false,0);
        var expected = solve(moved,tx,rx,1,8,3,(a,b)->1);
        assertFalse(expected.isEmpty());
        assertEquals(expected,cached(cache.resolve(scope,tx,rx,1,8,3,5000,moved,()->{calls.incrementAndGet();return (a,b)->1;})));
        assertEquals(2,calls.get());
        cache.clear();
        assertEquals(0,cache.stats().geometryEntries());
    }

    @Test
    void attenuationAndAmplitudeRejectionCannotCertifyEmptyGeometry() {
        var cache = new StationaryReflectionCache();
        var geometry = scene(false,0);
        var scope = new Object(); var tx=p(.1,.3,.4); var rx=p(.7,.5,.8);
        assertEquals(0,cache.resolve(scope,tx,rx,1,8,3,915,geometry,()->(a,b)->0).size());
        assertEquals(0,cache.stats().geometryEmptyRecorded());
        assertEquals(0,cache.stats().geometryEntries());
        var expected=solve(geometry,tx,rx,1,8,3,(a,b)->1);
        assertFalse(expected.isEmpty());
        assertEquals(expected,cached(cache.resolve(scope,tx,rx,1,8,3,2400,geometry,()->(a,b)->1)));
        assertEquals(0,cache.stats().geometryEmptyHits());
        var tinyScope = new Object();
        cache.resolve(tinyScope,tx,rx,Double.MIN_VALUE,8,3,915,geometry,()->(a,b)->1);
        assertEquals(0,cache.stats().geometryEmptyRecorded());
        assertEquals(expected,cached(cache.resolve(tinyScope,tx,rx,1,8,3,2400,geometry,()->(a,b)->1)));
    }

    @Test
    void sparseRotatedPathsRemainEligibleAfterBlockedCarrier() {
        double c=Math.cos(.4),s=Math.sin(.4);
        var geometry = WavePathSolver.prepareSurfaces(List.of(new WavePathSolver.Surface(p(4*c,0,4*s),p(c,0,s),p(-s,0,c),p(0,1,0),4,4,.8), new WavePathSolver.Surface(p(0,60,0),p(0,1,0),p(1,0,0),p(0,0,1),.1,.1,.8)));
        var tx=p(.1,.3,.4); var rx=p(.7,.5,.8);
        var cache=new StationaryReflectionCache(); var scope=new Object();
        cache.resolve(scope,tx,rx,1,8,3,915,geometry,()->(a,b)->0);
        var expected=solve(geometry,tx,rx,1,8,3,(a,b)->1);
        assertFalse(expected.isEmpty());
        assertEquals(expected,cached(cache.resolve(scope,tx,rx,1,8,3,2400,geometry,()->(a,b)->1)));
        assertEquals(0,cache.stats().geometryEmptyHits());
    }

    @Test
    void rotatedTracesPreserveExactOrderedArrivalsAcrossLossAndPathLimits() {
        var cache = new StationaryReflectionCache();
        var random = new Random(63421);
        for (double shift : new double[]{0,9000000,-9000000}) for (boolean distant : new boolean[]{false,true}) {
            var geometry = scene(distant,shift); var scope = new Object();
            for(int i=0;i<96;i++) {
                var tx=p(shift+random.nextDouble(),random.nextDouble(),random.nextDouble());
                var rx=p(shift+random.nextDouble(),random.nextDouble(),random.nextDouble());
                for(int j=0;j<4;j++) {
                    double amplitude=j==1?.000031:1;
                    int paths=4+j;
                    double loss=j==0?0:j==1?.03:j==2?.25:1;
                    WavePathSolver.CoordinateTransmission medium=(x,y,z,X,Y,Z,d)->loss==0?0:1/(1+loss*Math.abs(d));
                    assertEquals(solve(geometry,tx,rx,amplitude,paths,3,medium), cached(cache.resolve(scope,tx,rx,amplitude,paths,3,j,geometry,()->medium)));
                }
            }
        }
        assertTrue(cache.stats().geometryEmptyHits()>0);
    }
}