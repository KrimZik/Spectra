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
}
