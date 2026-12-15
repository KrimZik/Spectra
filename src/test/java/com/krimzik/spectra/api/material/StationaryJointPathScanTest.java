package com.krimzik.spectra.api.material;

import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

class StationaryJointPathScanTest {
    private static final Vec3 SOURCE = new Vec3(314.5, 102.0, -440.5);
    private static final double FREQUENCY = 915e6, SPEED = 299792458.0;
    private static final StationaryJointPathCache.Paths EMPTY = StationaryJointPathCache.Paths.of(new double[0], 0);

    private static long counter(StationaryJointPathCache cache, String name) {
        return Long.parseLong(cache.summary().split(name + "=")[1].split(" ")[0]);
    }

    private static int shard(StationaryJointPathCache.Key key) {
        int hash = key.hashCode();
        return (hash ^ hash >>> 16) & 31;
    }

    private static ArrayList<StationaryJointPathCache.Key> keys(StationaryJointPathCache cache, Object scope, int count, int targetShard, long seed) {
        var result = new ArrayList<StationaryJointPathCache.Key>(count);
        var random = new Random(seed);
        var lookup = new StationaryJointPathCache.SingleLookup();
        while (result.size() < count) {
            var receiver = new Vec3(310.0 + random.nextDouble() * 8.0, 102.0 + random.nextDouble(), -440.0 + random.nextDouble() * 8.0);
            assertNull(cache.lookupDiffraction(lookup, scope, SOURCE, receiver, FREQUENCY, SPEED, 1.0, 0.0, true, 8, 3, 2));
            var key = lookup.takeMissedKey();
            assertNotNull(key);
            if (targetShard < 0 || shard(key) == targetShard) result.add(key);
        }
        return result;
    }

    private static int scan(StationaryJointPathCache cache, ArrayList<StationaryJointPathCache.Key> keys) {
        int hits = 0;
        for (var key : keys) {
            var paths = cache.get(key);
            if (paths == null) cache.putDiffraction(key, EMPTY);
            else {
                assertEquals(EMPTY, paths[0]);
                hits++;
            }
        }
        return hits;
    }

    @Test
    void oversizedEmptyScansRecoverReuseWithoutExpandingPairCapacity() {
        var cache = new StationaryJointPathCache(1024);
        var keys = keys(cache, new Object(), 32768, -1, 193L);
        assertEquals(0, scan(cache, keys));
        int hits = scan(cache, keys) + scan(cache, keys);
        assertTrue(hits > 0, cache.summary());
        assertTrue(counter(cache, "diffractionScanBypasses") > 0, cache.summary());
        assertTrue(counter(cache, "evictions") < keys.size() * 9L / 4L, cache.summary());
        assertTrue(counter(cache, "retainedPairs") <= 1024, cache.summary());
        assertEquals(0L, counter(cache, "retainedArrivalBytes"));
    }

    @Test
    void smallWorkingSetsAndChangedScopesKeepNormalAdmission() {
        var cache = new StationaryJointPathCache(1024);
        var scope = new Object();
        var normal = keys(cache, scope, 16, 0, 397L);
        assertEquals(0, scan(cache, normal));
        assertEquals(normal.size(), scan(cache, normal));
        assertEquals(0L, counter(cache, "diffractionScanBypasses"));
        var oversized = keys(cache, scope, 1024, 0, 193L);
        scan(cache, oversized);
        assertEquals(0L, counter(cache, "diffractionScanBypasses"));
        assertEquals(normal.size(), scan(cache, normal));
        cache.clear();
        oversized = keys(cache, scope, 1024, 0, 193L);
        scan(cache, oversized);
        assertTrue(counter(cache, "diffractionScanBypasses") > 0, cache.summary());
        var changed = keys(cache, scope, 8, 0, 731L);
        scan(cache, changed);
        scan(cache, changed);
        assertEquals(changed.size(), scan(cache, changed));
        var newScope = keys(cache, new Object(), 1, 0, 193L);
        cache.putDiffraction(newScope.getFirst(), EMPTY);
        assertNotNull(cache.get(newScope.getFirst()));
        cache.clear();
        cache.putDiffraction(newScope.getFirst(), EMPTY);
        assertNull(cache.get(newScope.getFirst()));
        var fresh = keys(cache, scope, 1, 0, 193L);
        long bypasses = counter(cache, "diffractionScanBypasses");
        cache.putDiffraction(fresh.getFirst(), EMPTY);
        assertNotNull(cache.get(fresh.getFirst()));
        assertEquals(bypasses, counter(cache, "diffractionScanBypasses"));
    }

    @Test
    void nonemptyAndFallbackResultsAreNeverRejectedByEmptyScanAdmission() {
        var cache = new StationaryJointPathCache(1024);
        var scope = new Object();
        var oversized = keys(cache, scope, 1024, 0, 193L);
        scan(cache, oversized);
        long bypasses = counter(cache, "diffractionScanBypasses");
        assertTrue(bypasses > 0);
        var results = keys(cache, scope, 2, 0, 397L);
        var positive = StationaryJointPathCache.Paths.of(new double[]{0.125, 4e-8, 0.25}, 1);
        var fallback = StationaryJointPathCache.Paths.ofDiffraction(new double[0], 0, true);
        cache.putDiffraction(results.get(0), positive);
        cache.putDiffraction(results.get(1), fallback);
        assertEquals(positive, cache.get(results.get(0))[0]);
        assertEquals(fallback, cache.get(results.get(1))[0]);
        assertEquals(bypasses, counter(cache, "diffractionScanBypasses"));
        var selection = new WaveArrivalSelection();
        selection.reset(8, FREQUENCY);
        cache.get(results.get(1))[0].restoreDiffraction(FREQUENCY, selection);
        assertTrue(selection.profileJointFallback);
    }
}
