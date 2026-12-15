package com.krimzik.spectra.api.material;

import com.krimzik.spectra.math.WaveMultipathMath;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class StationaryJointPathCacheTest {
    private static final Vec3 TX = new Vec3(1.5, 64.0, 2.5), RX = new Vec3(9.5, 65.0, 3.5);
    private static final double FREQUENCY = 915e6, SPEED = 299792458.0;

    private static StationaryJointPathCache.Key key(StationaryJointPathCache cache, Object scope, Vec3 receiver) {
        return cache.key(scope, TX, List.of(receiver), FREQUENCY, SPEED, 1.0, true, 8, 3, StationaryJointPathCache.Route.SCALAR);
    }

    private static StationaryJointPathCache.Paths[] paths() {
        return new StationaryJointPathCache.Paths[]{new StationaryJointPathCache.Paths(new double[]{0.1, 4e-8, Math.PI, 0.2, 5e-8, 0.0}, 2)};
    }

    @Test
    void exactInputsAndScopeAreRequired() {
        var cache = new StationaryJointPathCache();
        var scope = new Object();
        var key = key(cache, scope, RX);
        cache.put(key, paths());
        assertNotNull(cache.get(key(cache, scope, new Vec3(RX.x, RX.y, RX.z))));
        assertNull(cache.get(key(cache, scope, new Vec3(Math.nextUp(RX.x), RX.y, RX.z))));
        assertNull(cache.get(key(cache, new Object(), RX)));
        assertNull(cache.get(cache.key(scope, TX, List.of(RX), FREQUENCY + 1.0, SPEED, 1.0, true, 8, 3, StationaryJointPathCache.Route.SCALAR)));
        assertNull(cache.get(cache.key(scope, TX, List.of(RX), FREQUENCY, SPEED - 1.0, 1.0, true, 8, 3, StationaryJointPathCache.Route.SCALAR)));
        assertNull(cache.get(cache.key(scope, TX, List.of(RX), FREQUENCY, SPEED, 2.0, true, 8, 3, StationaryJointPathCache.Route.SCALAR)));
        assertNull(cache.get(cache.key(scope, TX, List.of(RX), FREQUENCY, SPEED, 1.0, false, 8, 3, StationaryJointPathCache.Route.SCALAR)));
        assertNull(cache.get(cache.key(scope, TX, List.of(RX), FREQUENCY, SPEED, 1.0, true, 4, 3, StationaryJointPathCache.Route.SCALAR)));
        assertNull(cache.get(cache.key(scope, TX, List.of(RX), FREQUENCY, SPEED, 1.0, true, 8, 2, StationaryJointPathCache.Route.SCALAR)));
        assertNull(cache.get(cache.key(scope, TX, List.of(RX), FREQUENCY, SPEED, 1.0, true, 8, 3, StationaryJointPathCache.Route.BATCH)));
        cache.setEnabled(false);
        assertNull(cache.get(key));
        assertNull(key(cache, scope, RX));
        cache.setEnabled(true);
        cache.clear();
        cache.put(key, paths());
        assertNull(cache.get(key(cache, scope, RX)));
    }

    @Test
    void replayPreservesOrderedComplexSumExactly() {
        var cache = new StationaryJointPathCache();
        var scope = new Object();
        var key = key(cache, scope, RX);
        var paths = paths();
        cache.put(key, paths);
        paths[0] = null;
        var actual = new WaveMultipathMath.Accumulator();
        var expected = new WaveMultipathMath.Accumulator();
        for (int i = 0; i < 1000; i++) {
            double phase = i * 0.17;
            double direct = i % 3 == 0 ? 0.0 : i * 0.0001;
            actual.reset();
            expected.reset();
            actual.add(direct, FREQUENCY, 3e-8, phase);
            expected.add(direct, FREQUENCY, 3e-8, phase);
            expected.add(0.1, FREQUENCY, 4e-8, phase + Math.PI);
            expected.add(0.2, FREQUENCY, 5e-8, phase + 0.0);
            cache.get(key)[0].addTo(actual, FREQUENCY, phase);
            assertEquals(expected.result(), actual.result());
            actual.reset();
            actual.add(direct, FREQUENCY, 3e-8, phase);
            cache.get(key)[0].visit(FREQUENCY, phase, (frequency, amplitude, delay, offset) -> actual.add(amplitude, frequency, delay, offset));
            assertEquals(expected.result(), actual.result());
        }
    }

    @Test
    void capacityCountsPairsAndEvictsOldEntries() {
        var cache = new StationaryJointPathCache(32);
        var scope = new Object();
        for (int i = 0; i < 1000; i++) cache.put(key(cache, scope, new Vec3(i, 64, 2)), paths());
        assertTrue(cache.summary().contains("retainedPairs=32 capacity=32"), cache.summary());
        assertNotNull(cache.get(key(cache, scope, new Vec3(999, 64, 2))));
        cache.clear();
        assertTrue(cache.summary().contains("retainedPairs=0 capacity=32"), cache.summary());
    }
    private static int shard(StationaryJointPathCache.Key key) {
        int hash = key.hashCode();
        return (hash ^ hash >>> 16) & 31;
    }

    @Test
    void repeatedPathsSurviveOneOffScanInSameShard() {
        var cache = new StationaryJointPathCache(128);
        var scope = new Object();
        var hot = key(cache, scope, RX);
        cache.put(hot, paths());
        assertNotNull(cache.get(hot));
        int inserted = 0;
        for (int i = 0; inserted < 128; i++) {
            var cold = key(cache, scope, new Vec3(i + 100, 64, 2));
            if (shard(cold) != shard(hot)) continue;
            cache.put(cold, paths());
            inserted++;
        }

        assertNotNull(cache.get(hot));
        assertTrue(cache.summary().contains("retainedPairs=4 capacity=128 protectedPairs=1"), cache.summary());
        assertTrue(cache.summary().contains("retainedArrivalBytes=192"), cache.summary());
    }

    @Test
    void groupedPairsArePromotedDemotedAndEvictedTogether() {
        var cache = new StationaryJointPathCache(128);
        var scope = new Object();
        var first = cache.key(scope, TX, List.of(RX, TX), FREQUENCY, SPEED, 1.0, true, 8, 3, StationaryJointPathCache.Route.BATCH);
        var group = new StationaryJointPathCache.Paths[]{paths()[0], paths()[0]};
        cache.put(first, group);
        assertNotNull(cache.get(first));
        assertTrue(cache.summary().contains("protectedPairs=2"));
        StationaryJointPathCache.Key second = null;
        for (int i = 0; second == null; i++) {
            var candidate = cache.key(scope, TX, List.of(new Vec3(i, 64, 2), RX), FREQUENCY, SPEED, 1.0, true, 8, 3, StationaryJointPathCache.Route.BATCH);
            if (shard(candidate) == shard(first) && !candidate.equals(first)) second = candidate;
        }

        cache.put(second, group);
        assertNotNull(cache.get(second));
        assertTrue(cache.summary().contains("retainedPairs=4 capacity=128 protectedPairs=2"));
        for (int i = 0; ; i++) {
            var cold = key(cache, scope, new Vec3(i + 100, 64, 2));
            if (shard(cold) != shard(first)) continue;
            cache.put(cold, paths());
            break;
        }

        assertNull(cache.get(first));
        assertEquals(2, cache.get(second).length);
        assertTrue(cache.summary().contains("retainedPairs=3 capacity=128 protectedPairs=2"));
        assertTrue(cache.summary().contains("retainedArrivalBytes=144"));
    }

    @Test
    void payloadAccountingAndEmptyGroupsRemainBounded() {
        var cache = new StationaryJointPathCache(128);
        var scope = new Object();
        var emptyKey = cache.key(scope, TX, List.of(), FREQUENCY, SPEED, 1.0, true, 8, 3, StationaryJointPathCache.Route.BATCH);
        cache.put(emptyKey, new StationaryJointPathCache.Paths[0]);
        assertNull(cache.get(emptyKey));
        var key = key(cache, scope, RX);
        cache.put(key, new StationaryJointPathCache.Paths[]{new StationaryJointPathCache.Paths(new double[27], 9)});
        assertNull(cache.get(key));
        var empty = StationaryJointPathCache.Paths.of(new double[0], 0);
        assertTrue(empty == StationaryJointPathCache.Paths.of(new double[24], 0));
        cache.put(key, new StationaryJointPathCache.Paths[]{empty});
        assertNotNull(cache.get(key));
        assertTrue(cache.summary().contains("retainedPairs=1 capacity=128 protectedPairs=1"));
        assertTrue(cache.summary().contains("retainedArrivalBytes=0 maxArrivalBytes=24576"));
        cache.clear();
        cache.put(key, paths());
        assertNull(cache.get(key));
        assertTrue(cache.summary().contains("retainedPairs=0 capacity=128 protectedPairs=0"));
        assertTrue(cache.summary().contains("retainedArrivalBytes=0"));
    }
    private static StationaryJointPathCache.Key spectralKey(StationaryJointPathCache cache, Object scope, Vec3 receiver) {
        return cache.key(scope, TX, List.of(receiver), FREQUENCY, SPEED, 1.0, true, 8, 3, StationaryJointPathCache.Route.SPECTRAL);
    }

    @Test
    void repeatedSlabRejectionsAreDistinctFromEmptyArrivalsAndInvalidateExactly() {
        var cache = new StationaryJointPathCache();
        var scope = new Object();
        var key = spectralKey(cache, scope, RX);
        cache.putSlabRejection(key);
        assertNull(cache.get(key));
        cache.putSlabRejection(spectralKey(cache, scope, RX));
        assertTrue(StationaryJointPathCache.slabRejected(cache.get(spectralKey(cache, scope, RX))));
        assertNull(cache.get(spectralKey(cache, scope, new Vec3(Math.nextUp(RX.x), RX.y, RX.z))));
        assertNull(cache.get(spectralKey(cache, new Object(), RX)));
        assertNull(cache.get(cache.key(scope, TX, List.of(RX), FREQUENCY + 1.0, SPEED, 1.0, true, 8, 3, StationaryJointPathCache.Route.SPECTRAL)));
        assertNull(cache.get(key(cache, scope, RX)));
        var emptyKey = spectralKey(cache, scope, TX);
        cache.put(emptyKey, new StationaryJointPathCache.Paths[]{StationaryJointPathCache.Paths.of(new double[0], 0)});
        assertFalse(StationaryJointPathCache.slabRejected(cache.get(emptyKey)));
        assertTrue(cache.summary().contains("slabRejectionHits=1 slabRejectionsRecorded=1"), cache.summary());
        cache.setEnabled(false);
        assertNull(cache.get(key));
        cache.setEnabled(true);
        cache.clear();
        cache.putSlabRejection(key);
        cache.putSlabRejection(key);
        assertNull(cache.get(spectralKey(cache, scope, RX)));
    }

    @Test
    void slabRejectionAdmissionCannotEvictOrPromoteSuccessfulPaths() {
        var cache = new StationaryJointPathCache(32);
        var scope = new Object();
        var hot = spectralKey(cache, scope, RX);
        cache.put(hot, paths());
        for (int i = 0, count = 0; count < 64; i++) {
            var cold = spectralKey(cache, scope, new Vec3(i + 100, 64, 2));
            if (shard(cold) != shard(hot)) continue;
            cache.putSlabRejection(cold);
            cache.putSlabRejection(cold);
            assertNull(cache.get(cold));
            count++;
        }
        assertNotNull(cache.get(hot));
        assertFalse(StationaryJointPathCache.slabRejected(cache.get(hot)));
        cache.clear();
        hot = spectralKey(cache, scope, RX);
        cache.putSlabRejection(hot);
        cache.putSlabRejection(hot);
        for (int i = 0; i < 8; i++) assertTrue(StationaryJointPathCache.slabRejected(cache.get(hot)));
        assertTrue(cache.summary().contains("protectedPairs=0"), cache.summary());
        for (int i = 0; ; i++) {
            var next = spectralKey(cache, scope, new Vec3(i + 100, 64, 2));
            if (shard(next) != shard(hot)) continue;
            cache.put(next, paths());
            assertNotNull(cache.get(next));
            assertNull(cache.get(hot));
            break;
        }
    }

    private record ReferenceKey(Object generation, Object scope, Vec3 source, List<Vec3> receivers, double frequency, double speed, double amplitude, boolean boundaryTransmission, int maxPaths, int maxBounces, StationaryJointPathCache.Route route) {}

    @Test
    void cachedHashPreservesRecordSemantics() {
        var cache = new StationaryJointPathCache();
        var scope = new Object();
        double[] values = {0.0, -0.0, Double.NaN, Double.longBitsToDouble(0x7ff8000000000001L), FREQUENCY, Double.POSITIVE_INFINITY};
        for (double a : values) {
            var first = cache.key(scope, TX, List.of(RX), a, SPEED, 1.0, true, 8, 3, StationaryJointPathCache.Route.SCALAR);
            var reference = new ReferenceKey(first.generation(), scope, TX, List.of(RX), a, SPEED, 1.0, true, 8, 3, StationaryJointPathCache.Route.SCALAR);
            assertEquals(reference.hashCode(), first.hashCode());
            for (double b : values) {
                var second = cache.key(scope, TX, List.of(RX), b, SPEED, 1.0, true, 8, 3, StationaryJointPathCache.Route.SCALAR);
                assertEquals(Double.compare(a, b) == 0, first.equals(second));
            }
        }
    }

    @Test
    void singleLookupPreservesExactKeysAndDoesNotRetainTheProbe() {
        var cache = new StationaryJointPathCache();
        var scope = new Object();
        var lookup = new StationaryJointPathCache.SingleLookup();
        var route = StationaryJointPathCache.Route.SPECTRAL;
        assertNull(cache.lookupSingle(lookup, scope, TX, RX, FREQUENCY, SPEED, 1.0, true, 8, 3, route));
        var missed = lookup.takeMissedKey();
        assertEquals(spectralKey(cache, scope, RX), missed);
        assertNull(lookup.takeMissedKey());
        cache.putSlabRejection(missed);
        assertNull(cache.lookupSingle(lookup, scope, TX, RX, FREQUENCY, SPEED, 1.0, true, 8, 3, route));
        cache.putSlabRejection(lookup.takeMissedKey());
        assertTrue(StationaryJointPathCache.slabRejected(cache.lookupSingle(lookup, scope, TX, RX, FREQUENCY, SPEED, 1.0, true, 8, 3, route)));
        assertNull(lookup.takeMissedKey());
        assertNull(cache.lookupSingle(lookup, scope, TX, RX, FREQUENCY + 1.0, SPEED, 1.0, true, 8, 3, route));
        var different = lookup.takeMissedKey();
        assertFalse(missed.equals(different));
        assertEquals(spectralKey(cache, scope, RX), missed);
        cache.clear();
        cache.putSlabRejection(missed);
        cache.putSlabRejection(missed);
        assertNull(cache.lookupSingle(lookup, scope, TX, RX, FREQUENCY, SPEED, 1.0, true, 8, 3, route));
        assertFalse(missed.equals(lookup.takeMissedKey()));
        cache.setEnabled(false);
        assertNull(cache.lookupSingle(lookup, scope, TX, RX, FREQUENCY, SPEED, 1.0, true, 8, 3, route));
        assertNull(lookup.takeMissedKey());
    }

    @Test
    void singleLookupPromotesAnIndependentKeyAndPreservesSingletonGroups() {
        var cache = new StationaryJointPathCache();
        var scope = new Object();
        var lookup = new StationaryJointPathCache.SingleLookup();
        for (var route : StationaryJointPathCache.Route.values()) {
            if (route == StationaryJointPathCache.Route.PARTIAL_DIFFRACTION) continue;
            var key = cache.key(scope, TX, List.of(RX), FREQUENCY, SPEED, 1.0, true, 8, 3, route);
            assertNull(cache.lookupSingle(lookup, scope, TX, RX, FREQUENCY, SPEED, 1.0, true, 8, 3, route));
            var missed = lookup.takeMissedKey();
            assertEquals(key, missed);
            cache.put(missed, paths());
            var first = cache.lookupSingle(lookup, scope, TX, RX, FREQUENCY, SPEED, 1.0, true, 8, 3, route);
            assertNotNull(first);
            assertNull(lookup.takeMissedKey());
            assertNull(cache.lookupSingle(lookup, scope, TX, TX, FREQUENCY, SPEED, 1.0, true, 8, 3, route));
            assertNotNull(lookup.takeMissedKey());
            assertTrue(first == cache.get(key));
            assertTrue(first == cache.lookupSingle(lookup, scope, TX, RX, FREQUENCY, SPEED, 1.0, true, 8, 3, route));
            assertNull(lookup.takeMissedKey());
        }
        assertTrue(cache.summary().contains("protectedPairs=" + (StationaryJointPathCache.Route.values().length - 1)), cache.summary());
    }
    @Test
    void stationaryDiffractionReusesCompleteArrivalsWithExactParameters() {
        var cache = new StationaryJointPathCache();
        var scope = new Object();
        var lookup = new StationaryJointPathCache.SingleLookup();
        var selection = new WaveArrivalSelection();
        var reference = new java.util.ArrayList<java.util.List<Double>>();
        selection.reset(8, FREQUENCY);
        selection.accept(0.4, 2e-8, -0.0);
        selection.accept(0.3, 4e-8, Math.PI + 0.3);
        selection.forEachSpectral((f, a, d, p) -> reference.add(List.of(f, a, d, p)));
        assertNull(cache.lookupDiffraction(lookup, scope, TX, RX, FREQUENCY, SPEED, 1.0, 0.3, true, 8, 3, 6));
        var key = lookup.takeMissedKey();
        cache.put(key, new StationaryJointPathCache.Paths[]{selection.stationaryPaths(FREQUENCY)});
        for (int i = 0; i < 1024; i++) {
            var replay = cache.lookupDiffraction(lookup, scope, TX, RX, FREQUENCY, SPEED, 1.0, 0.3, true, 8, 3, 6);
            assertNotNull(replay);
            assertNull(lookup.takeMissedKey());
            selection.reset(8, FREQUENCY);
            replay[0].replay(FREQUENCY, selection);
            var actual = new java.util.ArrayList<java.util.List<Double>>();
            selection.forEachSpectral((f, a, d, p) -> actual.add(List.of(f, a, d, p)));
            assertEquals(reference, actual);
        }
        assertNull(cache.lookupDiffraction(lookup, scope, TX, RX, FREQUENCY, SPEED, 1.0, Math.nextUp(0.3), true, 8, 3, 6));
        assertNull(cache.lookupDiffraction(lookup, scope, TX, RX, FREQUENCY, SPEED, 1.0, 0.3, true, 8, 3, 5));
        assertNull(cache.lookupDiffraction(lookup, scope, TX, RX, FREQUENCY, SPEED, 1.0, 0.3, true, 8, 3, 2));
        assertNull(cache.lookupDiffraction(lookup, scope, TX, RX, FREQUENCY, SPEED, 1.0, 0.3, false, 8, 3, 6));
        assertNull(cache.lookupDiffraction(lookup, scope, TX, RX, FREQUENCY, SPEED, 1.0, 0.3, true, 8, 1, 6));
        assertNull(cache.lookupDiffraction(lookup, scope, TX, RX, FREQUENCY, SPEED, 1.0, 0.3, true, 4, 3, 6));
        assertNull(cache.lookupDiffraction(lookup, new Object(), TX, RX, FREQUENCY, SPEED, 1.0, 0.3, true, 8, 3, 6));
        assertNull(cache.lookupSingle(lookup, scope, TX, RX, FREQUENCY, SPEED, 1.0, true, 8, 3, StationaryJointPathCache.Route.SPECTRAL));
        cache.clear();
        cache.put(key, paths());
        assertNull(cache.lookupDiffraction(lookup, scope, TX, RX, FREQUENCY, SPEED, 1.0, 0.3, true, 8, 3, 6));
    }
}
