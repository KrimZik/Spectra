package com.krimzik.spectra.api.material;

import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class StationaryJointPathPressureTest {
    private static final int WORKERS = 6;
    private static final Vec3 SOURCE = new Vec3(1.5, 64.0, 2.5);
    private static StationaryJointPathCache.Paths[] group() {
        var paths = new StationaryJointPathCache.Paths[4];
        var values = new double[24];
        for (int i = 0; i < 8; i++) {
            values[i * 3] = 0.125;
            values[i * 3 + 1] = (i + 1) * 1.0e-8;
        }
        for (int i = 0; i < paths.length; i++) paths[i] = new StationaryJointPathCache.Paths(values, 8);
        return paths;
    }

    private static StationaryJointPathCache.Key key(StationaryJointPathCache cache, Object scope, int index) {
        var receivers = List.of(new Vec3(index, 64, 2), new Vec3(index, 64, 3), new Vec3(index, 65, 2), new Vec3(index, 65, 3));
        return cache.key(scope, SOURCE, receivers, 915e6, 299792458.0, 1.0, true, 8, 3, StationaryJointPathCache.Route.GROUPED_BATCH);
    }

    @Test
    void protectedPathsAndPayloadRemainBoundedDuringConcurrentScanPressure() throws Exception {
        var cache = new StationaryJointPathCache();
        var scope = new Object();
        var hot = new StationaryJointPathCache.Key[1024];
        for (int i = 0; i < hot.length; i++) {
            hot[i] = key(cache, scope, -i - 1);
            cache.put(hot[i], group());
            assertTrue(cache.get(hot[i]) != null);
        }

        try (var workers = Executors.newFixedThreadPool(WORKERS)) {
            var tasks = new ArrayList<java.util.concurrent.Future<?>>();
            for (int worker = 0; worker < WORKERS; worker++) {
                int lane = worker;
                tasks.add(workers.submit(() -> {
                    for (int i = 0; i < 16_384; i++) {
                        cache.put(key(cache, scope, lane * 16_384 + i), group());
                        if ((i & 63) == 0) assertTrue(cache.get(hot[(i / 64 + lane * 173) % hot.length]) != null);
                    }
                }));
            }
            for (var task : tasks) task.get(30, TimeUnit.SECONDS);
        }

        for (var key : hot) assertTrue(cache.get(key) != null);
        String summary = cache.summary();
        assertTrue(summary.contains("retainedPairs=65536 capacity=65536"), summary);
        assertTrue(summary.contains("protectedPairs=4096"), summary);
        assertTrue(summary.contains("retainedArrivalBytes=12582912 maxArrivalBytes=12582912"), summary);
        cache.clear();
        assertTrue(cache.summary().contains("retainedPairs=0 capacity=65536 protectedPairs=0"), cache.summary());
        assertTrue(cache.summary().contains("retainedArrivalBytes=0"), cache.summary());
    }

    @Test
    void lateWorkerResultsCannotRepopulateRetiredGeneration() throws Exception {
        var cache = new StationaryJointPathCache();
        var scope = new Object();
        var ready = new CountDownLatch(WORKERS);
        var release = new CountDownLatch(1);
        var keys = new StationaryJointPathCache.Key[WORKERS];
        try (var workers = Executors.newFixedThreadPool(WORKERS)) {
            var tasks = new ArrayList<java.util.concurrent.Future<?>>();
            for (int i = 0; i < WORKERS; i++) {
                int lane = i;
                keys[i] = key(cache, scope, lane);
                cache.put(keys[i], group());
                tasks.add(workers.submit(() -> {
                    ready.countDown();
                    try {
                        assertTrue(release.await(5, TimeUnit.SECONDS));
                    } catch (InterruptedException exception) {
                        throw new AssertionError(exception);
                    }
                    cache.put(keys[lane], group());
                    assertNull(cache.get(keys[lane]));
                }));
            }
            try {
                assertTrue(ready.await(5, TimeUnit.SECONDS));
                cache.clear();
            } finally {
                release.countDown();
            }
            for (var task : tasks) task.get(5, TimeUnit.SECONDS);
        }

        assertTrue(cache.summary().contains("retainedPairs=0 capacity=65536"));
        var current = key(cache, scope, 0);
        cache.put(current, group());
        assertTrue(cache.get(current) != null);
    }

    @Test
    void retiredGeometryScopesAreBoundedAndNotReusedAfterRemoval() {
        var scopes = new JointPathScopeIndex<Integer>(64);
        var dependency = new Object();
        var stamp = new JointPathScopeIndex.Stamp(new long[]{1L}, List.of(dependency));
        Object first = scopes.resolve(0, stamp);
        for (int i = 1; i <= 256; i++) scopes.resolve(i, stamp);
        assertTrue(scopes.summary().contains("retainedScopes=64 scopeCapacity=64"));
        assertNotSame(first, scopes.resolve(0, stamp));
        var current = scopes.resolve(0, stamp);
        scopes.removeIf(key -> key == 0);
        assertNotSame(current, scopes.resolve(0, stamp));
        scopes.clear();
        assertTrue(scopes.summary().contains("retainedScopes=0 scopeCapacity=64"));
        java.lang.ref.Reference.reachabilityFence(dependency);
    }
}
