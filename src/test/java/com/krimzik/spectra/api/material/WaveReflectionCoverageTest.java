package com.krimzik.spectra.api.material;

import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class WaveReflectionCoverageTest {
    private static List<FrequencySableReceptionSnapshot.BatchInput> endpoints(Vec3 receiver, Vec3 emitter) {
        return List.of(new FrequencySableReceptionSnapshot.BatchInput(receiver, List.of(emitter), List.of()));
    }

    private static WaveMaterialGeometryCache.Bounds select(List<FrequencySableReceptionSnapshot.BatchInput> inputs, java.util.function.Predicate<WaveMaterialGeometryCache.Bounds> available) {
        return WaveReflectionCoverage.select(inputs, -64, 320, available);
    }

    @Test
    void clipsPaddingToWorldBuildHeightWithoutExcludingEndpoints() {
        var low = select(endpoints(new Vec3(0, -63, 0), new Vec3(4, -64, 0)), b -> true);
        assertEquals(-64, low.minY());
        var high = select(endpoints(new Vec3(0, 319, 0), new Vec3(4, 318, 0)), b -> true);
        assertEquals(319, high.maxY());
        assertNull(select(endpoints(new Vec3(0, 320, 0), new Vec3(4, 318, 0)), b -> true));
    }

    @Test
    void nearbyEndpointsRetainSmallCoverage() {
        var bounds = select(endpoints(new Vec3(14.5, 8.5, 8.5), new Vec3(14.5, 8.5, 9.5)), b -> true);
        assertEquals(new WaveMaterialGeometryCache.Bounds(10, 4, 4, 18, 12, 13), bounds);
    }

    @Test
    void longerPathsUseLargerTiledCoverage() {
        var bounds = select(endpoints(new Vec3(0, 64, 0), new Vec3(128, 64, 0)), b -> true);
        assertEquals(new WaveMaterialGeometryCache.Bounds(-16, 48, -16, 144, 80, 16), bounds);
        assertTrue(bounds.cells() > 32768);
        assertTrue(bounds.cells() <= 262144);
        assertTrue(bounds.tiles().size() > 1);
    }

    @Test
    void shrinksWhenPreferredCoverageIsUnavailable() {
        var bounds = select(endpoints(new Vec3(0, 64, 0), new Vec3(64, 64, 0)), b -> b.minZ() >= -4);
        assertEquals(new WaveMaterialGeometryCache.Bounds(-4, 60, -4, 68, 68, 4), bounds);
    }

    @Test
    void coverageCannotExcludeEitherEndpointOrExceedBudget() {
        var bounds = select(endpoints(new Vec3(0, 0, 0), new Vec3(63, 63, 63)), b -> true);
        assertEquals(new WaveMaterialGeometryCache.Bounds(0, 0, 0, 63, 63, 63), bounds);
        assertNull(select(endpoints(new Vec3(0, 0, 0), new Vec3(64, 64, 64)), b -> true));
        assertNull(select(endpoints(new Vec3(0, 64, 0), new Vec3(10, 64, 0)), b -> false));
        assertNull(select(List.of(), b -> true));
        assertNull(select(List.of(new FrequencySableReceptionSnapshot.BatchInput(new Vec3(0, 0, 0), List.of(), List.of())), b -> true));
    }

    @Test
    void sessionPreservesPerReceiverCoverageAndCachesAvailability() {
        var points = List.of(new Vec3(0.5, 64.5, 0.5), new Vec3(10.5, 66.5, 10.5));
        var calls = new java.util.concurrent.atomic.AtomicInteger();
        java.util.function.Predicate<WaveMaterialGeometryCache.Bounds> available = b -> b.minZ() >= -4;
        var session = new WaveReflectionCoverage.Session(-64, 320, b -> {
            calls.incrementAndGet();
            return available.test(b);
        });
        for (int i = 0; i < 100; i++) {
            var input = new FrequencySableReceptionSnapshot.BatchInput(new Vec3(i * 0.25, 64.5, 1.5), points, List.of());
            var expected = select(List.of(input), available);
            assertEquals(expected, session.select(input));
            int before = calls.get();
            assertEquals(expected, session.select(input));
            assertEquals(before, calls.get());
        }
        var unavailable = new FrequencySableReceptionSnapshot.BatchInput(new Vec3(0, 320, 0), points, List.of());
        assertNull(session.select(unavailable));
    }
}