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
    void failedSharedCoverageSplitsIntoLoadedSourceRegions() {
        var rx = new Vec3(14.5, 8.5, 9.5);
        var nearby = new Vec3(14.5, 8.5, 8.5);
        var high = new Vec3(14.5, 100.5, 9.5);
        var far = new Vec3(214.5, 8.5, 109.5);
        var input = new FrequencySableReceptionSnapshot.BatchInput(rx, List.of(nearby, high, far, nearby), List.of());
        var session = new WaveReflectionCoverage.Session(-64, 320, b -> true);
        assertNull(session.select(input));
        var regions = session.split(input, b -> true);
        var recovered = new java.util.HashSet<Vec3>();
        for (var region : regions) {
            assertNotNull(region.bounds());
            assertTrue(region.bounds().cells() <= 262144);
            assertTrue(region.bounds().containsCell((int) Math.floor(rx.x), (int) Math.floor(rx.y), (int) Math.floor(rx.z)));
            for (var source : region.sources()) {
                assertTrue(recovered.add(source));
                assertTrue(region.bounds().containsCell((int) Math.floor(source.x), (int) Math.floor(source.y), (int) Math.floor(source.z)));
            }
        }
        assertEquals(java.util.Set.of(nearby, high, far), recovered);
    }

    @Test
    void unavailableSourceDoesNotDiscardOtherSources() {
        var rx = new Vec3(14.5, 8.5, 9.5);
        var nearby = new Vec3(14.5, 8.5, 8.5);
        var unloaded = new Vec3(110.5, 8.5, 9.5);
        var invalid = new Vec3(14.5, 400.5, 9.5);
        var input = new FrequencySableReceptionSnapshot.BatchInput(rx, List.of(nearby, unloaded, invalid), List.of());
        var session = new WaveReflectionCoverage.Session(-64, 320, b -> b.maxX() < 64);
        assertNull(session.select(input));
        var regions = session.split(input, b -> true);
        assertEquals(3, regions.size());
        for (var region : regions) {
            if (region.sources().contains(nearby)) assertEquals(new WaveMaterialGeometryCache.Bounds(10, 4, 4, 18, 12, 13), region.bounds());
            else assertNull(region.bounds());
        }
    }

    @Test
    void failedCaptureSplitsFurtherWithoutRetryingTheSharedRegion() {
        var rx = new Vec3(0, 64, 0);
        var left = new Vec3(-12, 64, 0);
        var center = new Vec3(-10, 64, 0);
        var right = new Vec3(12, 64, 0);
        var input = new FrequencySableReceptionSnapshot.BatchInput(rx, List.of(left, center, right), List.of());
        var session = new WaveReflectionCoverage.Session(-64, 320, b -> true);
        var shared = session.select(input);
        assertNotNull(shared);
        var attempted = new java.util.ArrayList<WaveMaterialGeometryCache.Bounds>();
        var regions = session.split(input, bounds -> {
            attempted.add(bounds);
            return bounds.minX() >= -14 || bounds.maxX() <= 4;
        });
        assertFalse(attempted.contains(shared));
        assertEquals(java.util.Set.of(left, center, right), new java.util.HashSet<>(regions.stream().flatMap(region -> region.sources().stream()).toList()));
        assertTrue(regions.stream().anyMatch(region -> region.sources().contains(right) && region.bounds() != null));
    }

    @Test
    void commonOverBudgetRegionIsPrunedBeforeCaptureAttempts() {
        var sources = new java.util.ArrayList<Vec3>();
        for (int i = 0; i < 1024; i++) sources.add(new Vec3(140.0 + i * 0.001, 140.0, 140.0));
        var input = new FrequencySableReceptionSnapshot.BatchInput(new Vec3(0, 0, 0), sources, List.of());
        var session = new WaveReflectionCoverage.Session(-64, 320, b -> true);
        assertNull(session.select(input));
        var attempts = new java.util.concurrent.atomic.AtomicInteger();
        var regions = session.split(input, bounds -> {
            attempts.incrementAndGet();
            return true;
        });
        assertEquals(0, attempts.get());
        assertEquals(1, regions.size());
        assertNull(regions.getFirst().bounds());
        assertEquals(sources, regions.getFirst().sources());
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