package com.krimzik.spectra.api.material;

import com.krimzik.spectra.api.material.WaveMaterialGeometryCache.Bounds;
import com.krimzik.spectra.api.material.WaveReceptionReflection.Ship;
import com.krimzik.spectra.api.motion.StructureCoordinateFrame;
import com.krimzik.spectra.api.motion.StructureMotionField;
import com.krimzik.spectra.math.WavePathGeometry.Point;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.state.BlockState;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.*;

class StructureGeometryProviderTest {
    private static final Bounds REGION = new Bounds(0, 65, 0, 15, 78, 15);
    private static final Point ZERO = new Point(0, 0, 0);
    private static final StructureMotionField STILL = new StructureMotionField(ZERO, ZERO, ZERO, ZERO, ZERO);

    private static StructureCoordinateFrame frame(double x) {
        return new StructureCoordinateFrame(ZERO, new Point(x, 0, 0), new Point(1, 0, 0), new Point(0, 1, 0), new Point(0, 0, 1));
    }

    private static final class Source implements StructureGeometryProvider<Object> {
        private final Object owner = new Object();
        private List<Object> visible = List.of(owner);
        private Bounds local = REGION;
        private double x;
        private int captures;

        public Object owner(Object source) { return source; }
        public Bounds bounds(Object source) { return local; }
        public List<?> candidates(ServerLevel level, Bounds bounds) { return visible; }
        public boolean intersects(Object source, Bounds bounds) { return true; }
        public boolean currentGeometry(Ship ship, WaveMaterialGeometryCache cache) { return ship.bounds().equals(local) && cache.current(ship.geometry()); }
        public boolean currentPose(ServerLevel level, Object source, Ship ship, boolean stationary) { return WaveMaterialGeometry.samePose(ship.pose(), StructureWaveFrame.pose(frame(x))); }

        public Ship capture(ServerLevel level, Object source, Bounds bounds, WaveMaterialGeometryCache cache, MinecraftWaveMediumResolver resolver, FrequencyMaterialWorldSnapshot shared, boolean motion, FrequencyMaterialCaptureProfile profile) {
            captures++;
            return new Ship(source, StructureWaveFrame.pose(frame(x)), bounds, cache.captureShip(level, bounds, resolver, shared), motion ? STILL : null);
        }
    }

    @Test
    void spatialRegistrationTracksPoseRemovalAndShutdown() {
        var level = MinecraftRefractedWorldPathTest.materialLevel(false, -1, -1, -1, -1, false, false);
        var source = new Source();
        var cache = new WaveMaterialGeometryCache();
        var resolver = MaterialWaveAccumulatorTest.resolver();
        WaveReceptionReflection.Capture captured;
        try (var registry = new StructureProviderRegistry(level, "test:spatial", source)) {
            assertThrows(IllegalArgumentException.class, () -> registry.registerProvider("test:spatial"));
            captured = registry.captureGeometry(cache, REGION, resolver, true, null);
            assertTrue(captured.current(cache));
            assertTrue(captured.stationaryDependenciesCurrent(level));
            source.x = 2;
            assertTrue(captured.current(cache));
            assertFalse(captured.stationaryDependenciesCurrent(level));
            source.x = 0;
            source.visible = List.of();
            assertFalse(captured.stationaryDependenciesCurrent(level));
            source.visible = List.of(source.owner);
            assertTrue(captured.stationaryDependenciesCurrent(level));
        }
        assertFalse(captured.current(cache));
        assertFalse(captured.stationaryDependenciesCurrent(level));
    }

    @Test
    void mixedCaptureRejectsDuplicateOwnersAndStaleSessions() {
        var level = MinecraftRefractedWorldPathTest.materialLevel(false, -1, -1, -1, -1, false, false);
        var source = new Source();
        var cache = new WaveMaterialGeometryCache();
        var resolver = MaterialWaveAccumulatorTest.resolver();
        try (var registry = new StructureProviderRegistry(level, "test:spatial", source); var provider = registry.registerProvider("test:published")) {
            var structure = provider.register(new Object(), Map.<BlockPos, BlockState>of(), Function.identity(), 1L, REGION, frame(0), STILL);
            try (var session = registry.captureSession(16, true)) {
                var captured = session.capture(cache, REGION, resolver, null);
                assertEquals(1, source.captures);
                assertTrue(captured.stationaryDependenciesCurrent(level));
                structure.publishPose(frame(1), STILL);
                assertFalse(captured.stationaryDependenciesCurrent(level));
                assertThrows(IllegalStateException.class, () -> session.capture(cache, REGION, resolver, null));
                structure.close();
                assertFalse(captured.current(cache));
            }
            provider.register(source.owner, Map.<BlockPos, BlockState>of(), Function.identity(), 1L, REGION, frame(0), STILL);
            assertThrows(IllegalArgumentException.class, () -> registry.capture(cache, REGION, resolver, null));
        }
    }

    @Test
    void combinedBudgetRejectsIncompleteGeometryBeforeSpatialCapture() {
        var level = MinecraftRefractedWorldPathTest.materialLevel(false, -1, -1, -1, -1, false, false);
        var source = new Source();
        var cache = new WaveMaterialGeometryCache();
        var resolver = MaterialWaveAccumulatorTest.resolver();
        try (var registry = new StructureProviderRegistry(level, "test:spatial", source); var provider = registry.registerProvider("test:published")) {
            provider.register(new Object(), Map.<BlockPos, BlockState>of(), Function.identity(), 1L, REGION, frame(0), STILL);
            source.local = new Bounds(0, 0, 0, 61, 61, 61);
            assertEquals(0L, StructureGeometryCapture.reserve(262144L, source.local));
            assertNull(registry.capture(cache, REGION, resolver, null));
            source.local = null;
            assertNull(registry.capture(cache, REGION, resolver, null));
            assertEquals(0, source.captures);
        }
    }
}
