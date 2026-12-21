package com.krimzik.spectra.api.material;

import com.krimzik.spectra.api.motion.StructureCoordinateFrame;
import com.krimzik.spectra.api.motion.StructureMotionField;
import com.krimzik.spectra.math.WavePathGeometry.Point;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

class StructureCaptureSessionTest {
    private static final Point ZERO = new Point(0, 0, 0), X = new Point(1, 0, 0), Y = new Point(0, 1, 0), Z = new Point(0, 0, 1);
    private static final StructureMotionField STILL = new StructureMotionField(ZERO, ZERO, ZERO, ZERO, ZERO);
    private static final Map<BlockPos, BlockState> MATERIALS = Map.of(new BlockPos(0, 0, 0), Blocks.STONE.defaultBlockState());
    private static final WaveMaterialGeometryCache.Bounds LOCAL = new WaveMaterialGeometryCache.Bounds(0, 0, 0, 2, 2, 2);
    private static final WaveMaterialGeometryCache.Bounds REGION = new WaveMaterialGeometryCache.Bounds(-16, 60, -16, 15, 80, 15);

    private static StructureCoordinateFrame frame(double x, double z, double scale) {
        return new StructureCoordinateFrame(ZERO, new Point(x, 65, z), new Point(scale, 0, 0), new Point(0, scale, 0), new Point(0, 0, scale));
    }

    private static StructureProviderRegistry.Structure register(StructureProviderRegistry.Provider provider, double x, double z, double scale) {
        return provider.register(new Object(), MATERIALS, Function.identity(), 1, LOCAL, frame(x, z, scale), STILL);
    }

    @Test
    void indexedSessionsMatchLinearDiscoveryAcrossRevisionsAndAxes() {
        try (var registry = new StructureProviderRegistry(mock(ServerLevel.class)); var provider = registry.registerProvider("test")) {
            var random = new Random(181731);
            var registered = new ArrayList<StructureProviderRegistry.Structure>();
            for (int i = 0; i < 384; i++) registered.add(register(provider, random.nextInt(2048) - 1024, random.nextInt(4096) - 2048, i % 40 == 0 ? 80 : 1 + i % 4));
            for (int round = 0; round < 10; round++) {
                try (var session = registry.captureSession(120, false)) {
                    for (int i = 0; i < 120; i++) {
                        int x = random.nextInt(2048) - 1024, z = random.nextInt(4096) - 2048;
                        int size = i % 7 == 0 ? 95 : 31;
                        var bounds = new WaveMaterialGeometryCache.Bounds(x, 60, z, x + size, 80, z + size);
                        assertEquals(registry.intersecting(bounds), session.snapshot(bounds).structures());
                    }
                    registered.get(round).publishPose(frame(0, 0, 1), STILL);
                    assertThrows(IllegalStateException.class, () -> session.snapshot(REGION));
                }
                registered.removeLast().close();
                registered.add(register(provider, random.nextInt(2048) - 1024, random.nextInt(4096) - 2048, 1));
            }
        }
    }

    @Test
    void sharedRegionsAndEvictionPreserveOutstandingScope() {
        try (var registry = new StructureProviderRegistry(mock(ServerLevel.class)); var provider = registry.registerProvider("test")) {
            var local = register(provider, 0, 0, 1);
            StructureWaveScope.Snapshot initial;
            try (var session = registry.captureSession(64, true)) {
                initial = session.snapshot(REGION);
                assertSame(initial, session.snapshot(REGION));
                for (int i = 0; i < 64; i++) session.snapshot(new WaveMaterialGeometryCache.Bounds(100 + i * 32, 65, 100, 115 + i * 32, 70, 115));
                assertNotSame(initial, session.snapshot(REGION));
                assertTrue(initial.currentGeometry());
                assertTrue(initial.latest());
            }
            assertTrue(initial.currentGeometry());
            local.publishPose(frame(1, 0, 1), STILL);
            assertTrue(initial.currentGeometry());
            assertFalse(initial.currentPose(false));
            local.close();
            assertFalse(initial.currentGeometry());
        }
    }

    @Test
    void denseWideAndOversizedQueriesPreserveRegistrationOrder() {
        try (var registry = new StructureProviderRegistry(mock(ServerLevel.class)); var provider = registry.registerProvider("test")) {
            for (int i = 0; i < 300; i++) register(provider, i % 3, i % 5, 1);
            register(provider, -250, -250, 100);
            register(provider, 1.0e14, 0, 100);
            register(provider, -19, 0, 1);
            register(provider, 16, 0, 1);
            try (var session = registry.captureSession(64, true)) {
                assertEquals(registry.intersecting(REGION), session.snapshot(REGION).structures());
                var broad = new WaveMaterialGeometryCache.Bounds(-100000, 65, 0, 100000, 65, 0);
                assertEquals(registry.intersecting(broad), session.snapshot(broad).structures());
            }
        }
    }

    @Test
    void emptyScopeDetectsNewEntrantsAndSessionCannotBeReused() {
        try (var registry = new StructureProviderRegistry(mock(ServerLevel.class)); var provider = registry.registerProvider("test")) {
            try (var session = registry.captureSession(32, true)) {
                var empty = session.snapshot(REGION);
                assertTrue(empty.structures().isEmpty());
                register(provider, 0, 0, 1);
                assertFalse(empty.currentGeometry());
                assertThrows(IllegalStateException.class, () -> session.snapshot(REGION));
            }
            var session = registry.captureSession(1, false);
            assertEquals(1, session.snapshot(REGION).structures().size());
            session.close();
            assertThrows(IllegalStateException.class, () -> session.snapshot(REGION));
        }
    }

    @Test
    void sessionCaptureFeedsExistingSolverAndSurvivesSessionClosure() {
        var cache = new WaveMaterialGeometryCache();
        var resolver = MaterialWaveAccumulatorTest.resolver();
        var level = MinecraftRefractedWorldPathTest.materialLevel(false, -1, -1, -1, -1, false, false);
        try (var registry = new StructureProviderRegistry(level); var provider = registry.registerProvider("test")) {
            var structure = register(provider, 1, 1, 1);
            WaveReceptionReflection.Capture capture;
            var bounds = new WaveMaterialGeometryCache.Bounds(0, 65, 0, 15, 78, 15);
            try (var session = registry.captureSession(4, true)) {
                capture = session.capture(cache, bounds, resolver, null);
                assertNotNull(capture);
                assertTrue(capture.hasCapturedShips());
                assertNotNull(capture.preparedSurfaces());
            }
            assertTrue(capture.current(cache));
            structure.close();
            assertFalse(capture.current(cache));
        }
    }

    @Test
    void cachedRegionsRejectMaterialRuleReload() {
        try (var registry = new StructureProviderRegistry(mock(ServerLevel.class)); var provider = registry.registerProvider("test")) {
            register(provider, 0, 0, 1);
            try (var session = registry.captureSession(32, true)) {
                var before = session.snapshot(REGION);
                FrequencyMaterialRules.replaceOverrides(List.of());
                assertFalse(before.currentGeometry());
                assertThrows(IllegalStateException.class, () -> session.snapshot(REGION));
            } finally {
                FrequencyMaterialRules.replaceOverrides(List.of());
            }
        }
    }
}
