package com.krimzik.spectra.api.material;

import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class WavePartialDependencyBudgetTest {
    @Test
    void retainedTraceBytesRemainBoundedAcrossAdmissionAndEviction() {
        var cache = new StationaryJointPathCache();
        var lookup = new StationaryJointPathCache.SingleLookup();
        var scope = new Object();
        var source = new Vec3(0, 0, 0);
        var builder = new WaveDependencyBounds.Builder();
        builder.resetTrace();
        for (int i = 0; i < 16; i++) builder.includeSegment(0, i, 0, 1, i, 1);
        var dependency = builder.freeze(0);
        var paths = new StationaryJointPathCache.Paths[]{new StationaryJointPathCache.Paths(new double[]{0.1, 1e-7, 0.3}, 1, dependency)};
        for (int i = 0; i < 40000; i++) {
            var receiver = new Vec3(i + 1, 0, 0);
            cache.lookupPartialDiffraction(lookup, scope, source, receiver, 915e6, 299792458, 1, 0, 8, 1);
            cache.lookupPartialDiffraction(lookup, scope, source, receiver, 915e6, 299792458, 1, 0, 8, 1);
            var key = lookup.takeMissedKey();
            assertNotNull(key);
            cache.put(key, paths);
        }
        String summary = cache.summary();
        long retained = counter(summary, "partialDiffractionRetained"), bytes = counter(summary, "partialDependencyBytes"), maximum = counter(summary, "maxPartialDependencyBytes");
        assertEquals(retained * dependency.dependencyBytes(), bytes);
        assertTrue(bytes <= maximum);
        assertTrue(retained > 0);
        assertTrue(counter(summary, "evictions") > 0);
        cache.clear();
        assertEquals(0L, counter(cache.summary(), "partialDependencyBytes"));
    }

    @Test
    void partialLookupRetainsTwoHitAdmissionAndGenerationIsolation() {
        var cache = new StationaryJointPathCache();
        var lookup = new StationaryJointPathCache.SingleLookup();
        var scope = new Object();
        var source = new Vec3(0, 0, 0);
        var receiver = new Vec3(1, 2, 3);
        assertNull(cache.lookupPartialDiffraction(lookup, scope, source, receiver, 915e6, 299792458, 1, 0, 8, 1));
        assertNull(lookup.takeMissedKey());
        assertNull(cache.lookupPartialDiffraction(lookup, scope, source, receiver, 915e6, 299792458, 1, 0, 8, 1));
        var key = lookup.takeMissedKey();
        assertNotNull(key);
        var dependency = new WaveDependencyBounds(0, 0, 0, 1, 2, 3);
        var path = new StationaryJointPathCache.Paths(new double[]{0.1, 1e-7, 0.3}, 1, dependency);
        cache.put(key, new StationaryJointPathCache.Paths[]{path});
        for (int i = 0; i < 100; i++) {
            var result = cache.lookupPartialDiffraction(lookup, scope, source, receiver, 915e6, 299792458, 1, 0, 8, 1);
            assertNotNull(result);
            assertEquals(path, result[0]);
            assertNull(lookup.takeMissedKey());
        }
        assertEquals(100L, counter(cache.summary(), "partialDiffractionHits"));
        assertEquals(2L, counter(cache.summary(), "partialDiffractionMisses"));
        assertEquals(0L, counter(cache.summary(), "promotions"));
        cache.clear();
        cache.put(key, new StationaryJointPathCache.Paths[]{path});
        assertNull(cache.lookupPartialDiffraction(lookup, scope, source, receiver, 915e6, 299792458, 1, 0, 8, 1));
        assertNull(lookup.takeMissedKey());
        cache.setEnabled(false);
        assertNull(cache.lookupPartialDiffraction(lookup, scope, source, receiver, 915e6, 299792458, 1, 0, 8, 1));
        assertNull(lookup.takeMissedKey());
    }

    private static long counter(String summary, String name) {
        return Long.parseLong(summary.split(name + "=")[1].split(" ")[0]);
    }
}
