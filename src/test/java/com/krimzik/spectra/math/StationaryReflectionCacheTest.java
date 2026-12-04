package com.krimzik.spectra.math;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class StationaryReflectionCacheTest {
    private static WavePathGeometry.Point p(double x, double y, double z) { return new WavePathGeometry.Point(x, y, z); }

    private static WavePathSolver.PreparedSurfaces room() {
        return WavePathSolver.prepareSurfaces(List.of(new WavePathSolver.Surface(p(-4, 0, 0), p(1, 0, 0), p(0, 1, 0), p(0, 0, 1), 4, 4, -0.8), new WavePathSolver.Surface(p(4, 0, 0), p(-1, 0, 0), p(0, 1, 0), p(0, 0, 1), 4, 4, 0.85), new WavePathSolver.Surface(p(0, -4, 0), p(0, 1, 0), p(1, 0, 0), p(0, 0, 1), 4, 4, 0.7), new WavePathSolver.Surface(p(0, 4, 0), p(0, -1, 0), p(1, 0, 0), p(0, 0, 1), 4, 4, -0.9), new WavePathSolver.Surface(p(0, 0, -4), p(0, 0, 1), p(1, 0, 0), p(0, 1, 0), 4, 4, 0.75), new WavePathSolver.Surface(p(0, 0, 4), p(0, 0, -1), p(1, 0, 0), p(0, 1, 0), 4, 4, 0.9)));
    }

    private record Arrival(double amplitude, double delay, double phase) {}

    @Test
    void cachedPathsPreserveExactArrivalOrderPhaseAndCombinationAcrossCarriers() {
        var geometry = room();
        var cache = new StationaryReflectionCache();
        var scope = new Object();
        var loss = new Object();
        var rng = new Random(922);
        WavePathSolver.CoordinateTransmission transmission = (x,y,z,X,Y,Z,d) -> 1.0 / (1.0 + 0.08 * (Double.isNaN(d) ? p(x,y,z).distanceTo(p(X,Y,Z)) : d));
        for (int depth = 1; depth <= 3; depth++) for (int i = 0; i < 128; i++) {
            var tx = p(rng.nextDouble()*5-2.5, rng.nextDouble()*5-2.5, rng.nextDouble()*5-2.5);
            var rx = p(rng.nextDouble()*5-2.5, rng.nextDouble()*5-2.5, rng.nextDouble()*5-2.5);
            double amplitude = i % 2 == 0 ? 1.0 : 0.00321;
            int limit = 2 + i % 7;
            var cached = cache.resolve(scope, tx, rx, amplitude, limit, depth, loss, geometry, () -> transmission);
            for (int j = 0; j < 3; j++) {
                double frequency = new double[]{915e6, 2.4e9, 123.456}[j];
                double speed = new double[]{299792458.0, 343.0, 79.3}[j];
                double phase = new double[]{-0.0, -0.93, Math.PI}[j];
                double direct = i % 3 == 0 ? 0.0 : i % 3 == 1 ? 0.0123 : Double.NaN;
                double delay = tx.distanceTo(rx) / speed;
                var expected = new ArrayList<Arrival>();
                var actual = new ArrayList<Arrival>();
                var result = WavePathSolver.evaluatePreparedWithBounces(tx, rx, frequency, speed, amplitude, phase, limit, depth, geometry, transmission, direct, delay, (WavePathSolver.DepthArrivalConsumer) (d, a, t, ph) -> { if (d != 0) expected.add(new Arrival(a, t, ph)); });
                var hit = cache.resolve(scope, tx, rx, amplitude, limit, depth, loss, geometry, () -> { throw new AssertionError("Unexpected search"); });
                assertTrue(cached == hit);
                hit.forEach(speed, phase, (a,t,ph) -> actual.add(new Arrival(a,t,ph)));
                assertEquals(expected, actual);
                assertEquals(result, hit.combine(frequency, speed, phase, direct, delay));
            }
        }
        assertEquals(384L, cache.stats().misses());
        assertEquals(1152L, cache.stats().hits());
    }

    @Test
    void changesInSelectionDependenciesRequireNewSearch() {
        var cache = new StationaryReflectionCache();
        var geometry = room();
        var scope = new Object();
        var loss = new Object();
        var tx = p(0,0,0); var rx = p(1,1,1);
        var calls = new AtomicInteger();
        java.util.function.Supplier<WavePathSolver.PathTransmission> transmission = () -> { calls.incrementAndGet(); return (a,b) -> 1.0; };
        cache.resolve(scope, tx, rx, 1, 8, 3, loss, geometry, transmission);
        cache.resolve(scope, tx, rx, 1, 8, 3, loss, geometry, transmission);
        cache.resolve(scope, tx, p(1.0000000000000002,1,1), 1, 8, 3, loss, geometry, transmission);
        cache.resolve(scope, p(-0.0,0,0), rx, 1, 8, 3, loss, geometry, transmission);
        cache.resolve(scope, tx, rx, 0.5, 8, 3, loss, geometry, transmission);
        cache.resolve(scope, tx, rx, 1, 4, 3, loss, geometry, transmission);
        cache.resolve(scope, tx, rx, 1, 8, 2, loss, geometry, transmission);
        cache.resolve(scope, tx, rx, 1, 8, 3, new Object(), geometry, transmission);
        cache.resolve(new Object(), tx, rx, 1, 8, 3, loss, geometry, transmission);
        assertEquals(8, calls.get());
        assertEquals(1L, cache.stats().hits());
        cache.clear();
        assertEquals(0, cache.stats().entries());
        cache.resolve(scope, tx, rx, 1, 8, 3, loss, geometry, transmission);
        assertEquals(9, calls.get());
    }

    @Test
    void concurrentCacheRemainsBoundedAndCachesEmptyResults() throws Exception {
        var cache = new StationaryReflectionCache(32768);
        var empty = WavePathSolver.prepareSurfaces(List.of());
        var scope = new Object(); var loss = new Object(); var rx = p(0,0,0);
        try (var executor = Executors.newFixedThreadPool(6)) {
            var jobs = new ArrayList<java.util.concurrent.Callable<Void>>();
            for (int j = 0; j < 6; j++) {
                int thread = j;
                jobs.add(() -> {
                    for (int i = 0; i < 7000; i++)
                        assertEquals(0, cache.resolve(scope, p(i+thread*7000,0,0), rx, 1, 8, 3, loss, empty, () -> (a,b)->1).size());
                    return null;
                });
            }
            for (var future : executor.invokeAll(jobs)) future.get();
        }
        var stats = cache.stats();
        assertEquals(42000L, stats.misses());
        assertTrue(stats.entries() <= 32768);
        assertTrue(stats.evictions() + stats.bypasses() > 0);
        var last = p(999999,0,0);
        cache.resolve(scope, last, rx, 1, 8, 3, loss, empty, () -> (a,b)->1);
        cache.resolve(scope, last, rx, 1, 8, 3, loss, empty, () -> (a,b)->1);
        assertEquals(0, cache.resolve(scope, last, rx, 1, 8, 3, loss, empty, () -> { throw new AssertionError("Empty path cache missed"); }).size());
    }

    @Test
    void sharedCapacityHoldsTwoCompleteCarrierPopulationsWithoutEviction() {
        var cache = new StationaryReflectionCache();
        var empty = WavePathSolver.prepareSurfaces(List.of());
        var scope = new Object(); var firstLoss = new Object(); var secondLoss = new Object();
        var random = new Random(9123);
        var tx = new ArrayList<WavePathGeometry.Point>();
        var rx = new ArrayList<WavePathGeometry.Point>();
        for (int i = 0; i < 128; i++) {
            tx.add(p(random.nextDouble(), random.nextDouble(), random.nextDouble()));
            rx.add(p(random.nextDouble(), random.nextDouble(), random.nextDouble()));
        }
        for (var loss : List.of(firstLoss, secondLoss)) for (var a : tx) for (var b : rx)
            cache.resolve(scope, a, b, 1, 8, 3, loss, empty, () -> (x,y)->1);
        assertEquals(32768, cache.stats().entries());
        assertEquals(0L, cache.stats().evictions());
        assertEquals(0L, cache.stats().bypasses());
        for (var a : tx) for (var b : rx)
            cache.resolve(scope, a, b, 1, 8, 3, firstLoss, empty, () -> { throw new AssertionError("First carrier evicted"); });
        assertEquals(16384L, cache.stats().hits());
        assertTrue(cache.stats().protectedEntries() > 16000);
        cache.clear();
        assertEquals(0, cache.stats().entries());
        for (var a : tx) for (var b : rx)
            cache.resolve(scope, a, b, 1, 8, 3, firstLoss, empty, () -> (x,y)->1);
        assertEquals(16384, cache.stats().entries());
    }

    @Test
    void oneTimeRelocationsDoNotEvictRepeatedPairsAndNewRepeatedPairsCanEnter() {
        var cache = new StationaryReflectionCache(32768);
        var empty = WavePathSolver.prepareSurfaces(List.of());
        var scope = new Object(); var loss = new Object(); var rx = p(0,0,0);
        var random = new Random(63821);
        var hot = new ArrayList<WavePathGeometry.Point>();
        for (int i = 0; i < 32768; i++) {
            var tx = p(random.nextDouble(), random.nextDouble(), random.nextDouble());
            cache.resolve(scope, tx, rx, 1, 8, 3, loss, empty, () -> (x,y)->1);
            if (i < 4096) hot.add(tx);
        }
        for (var tx : hot) cache.resolve(scope, tx, rx, 1, 8, 3, loss, empty, () -> { throw new AssertionError("Missing initial entry"); });
        var before = cache.stats();
        for (int i = 0; i < 16384; i++) {
            var tx = p(random.nextDouble()+10, random.nextDouble(), random.nextDouble());
            cache.resolve(scope, tx, rx, 1, 8, 3, loss, empty, () -> (x,y)->1);
        }
        var churn = cache.stats().since(before);
        assertEquals(32768, churn.entries());
        assertTrue(churn.bypasses() >= 16370);
        for (var tx : hot) cache.resolve(scope, tx, rx, 1, 8, 3, loss, empty, () -> { throw new AssertionError("Hot entry evicted by churn"); });
        var next = p(-3.123, -4.567, 9.876);
        var calls = new AtomicInteger();
        for (int i = 0; i < 3; i++) cache.resolve(scope, next, rx, 1, 8, 3, loss, empty, () -> { calls.incrementAndGet(); return (x,y)->1; });
        assertEquals(2, calls.get());
        assertEquals(32768, cache.stats().entries());
    }

    @Test
    void clearingDoesNotAdmitAnInFlightOldGeneration() throws Exception {
        var cache = new StationaryReflectionCache();
        var empty = WavePathSolver.prepareSurfaces(List.of());
        var scope = new Object(); var loss = new Object();
        var entered = new java.util.concurrent.CountDownLatch(1);
        var release = new java.util.concurrent.CountDownLatch(1);
        try (var executor = Executors.newSingleThreadExecutor()) {
            var future = executor.submit(() -> cache.resolve(scope, p(1,2,3), p(0,0,0), 1, 8, 3, loss, empty, () -> {
                entered.countDown();
                try { release.await(); } catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new AssertionError(e); }
                return (a,b)->1;
            }));
            try {
                assertTrue(entered.await(5, java.util.concurrent.TimeUnit.SECONDS));
                cache.clear();
            } finally {
                release.countDown();
            }
            assertEquals(0, future.get(5, java.util.concurrent.TimeUnit.SECONDS).size());
            assertEquals(0, cache.stats().entries());
        }
    }
    @Test
    void expandedCacheHoldsEightCarrierPopulationsWithoutPromotionChurn() {
        var cache = new StationaryReflectionCache();
        var empty = WavePathSolver.prepareSurfaces(List.of());
        var scope = new Object();
        var random = new Random(712);
        var tx = new ArrayList<WavePathGeometry.Point>();
        var rx = new ArrayList<WavePathGeometry.Point>();
        for (int i=0;i<128;i++) {
            tx.add(p(random.nextDouble(),random.nextDouble(),random.nextDouble()));
            rx.add(p(random.nextDouble(),random.nextDouble(),random.nextDouble()));
        }
        for (int carrier=0;carrier<8;carrier++) for(var a:tx) for(var b:rx)
            cache.resolve(scope,a,b,1,8,3,carrier,empty,()->(x,y)->1);
        assertEquals(131072,cache.stats().entries());
        for (int pass=0;pass<2;pass++) for (int carrier=0;carrier<8;carrier++) for(var a:tx) for(var b:rx)
            cache.resolve(scope,a,b,1,8,3,carrier,empty,()->{throw new AssertionError("Complete cache missed");});
        assertEquals(131072L,cache.stats().promotions());
        assertEquals(131072,cache.stats().protectedEntries());
        assertEquals(0L,cache.stats().evictions());
        assertEquals(0L,cache.stats().bypasses());
    }
}