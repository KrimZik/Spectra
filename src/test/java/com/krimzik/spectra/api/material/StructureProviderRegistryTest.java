package com.krimzik.spectra.api.material;

import com.krimzik.spectra.api.motion.StructureCoordinateFrame;
import com.krimzik.spectra.api.motion.StructureMotionField;
import com.krimzik.spectra.math.WavePathGeometry.Point;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

class StructureProviderRegistryTest {
    private static final Point ZERO = new Point(0, 0, 0), X = new Point(1, 0, 0), Y = new Point(0, 1, 0), Z = new Point(0, 0, 1);
    private static final StructureMotionField STILL = new StructureMotionField(ZERO, ZERO, ZERO, ZERO, ZERO);
    private static final StructureMotionField MOVING = new StructureMotionField(ZERO, X, ZERO, ZERO, ZERO);
    private static final WaveMaterialGeometryCache.Bounds LOCAL = new WaveMaterialGeometryCache.Bounds(0, 0, 0, 2, 2, 2);
    private static final WaveMaterialGeometryCache.Bounds REGION = new WaveMaterialGeometryCache.Bounds(0, 65, 0, 15, 78, 15);
    private static final WaveMaterialGeometryCache.Bounds REMOTE = new WaveMaterialGeometryCache.Bounds(100, 65, 100, 115, 78, 115);

    private static StructureCoordinateFrame frame(double x, double z) {
        return new StructureCoordinateFrame(ZERO, new Point(x, 65, z), X, Y, Z);
    }

    private static Map<BlockPos, BlockState> materials() {
        return Map.of(new BlockPos(0, 0, 0), Blocks.STONE.defaultBlockState());
    }

    private static StructureProviderRegistry.Structure register(StructureProviderRegistry.Provider provider, Object owner, double x, double z) {
        return provider.register(owner, materials(), Function.identity(), 1L, LOCAL, frame(x, z), STILL);
    }

    @Test
    void emptyScopesDetectEntryAndRemovalWithoutManualPublication() {
        var level = mock(ServerLevel.class);
        try (var registry = new StructureProviderRegistry(level); var provider = registry.registerProvider("create")) {
            var empty = registry.snapshot(REGION);
            var structure = register(provider, new Object(), 100, 100);
            assertTrue(empty.currentGeometry());
            assertTrue(empty.latest());
            structure.publishPose(frame(1, 1), MOVING);
            assertFalse(empty.currentGeometry());
            var present = registry.snapshot(REGION);
            assertEquals(1, present.structures().size());
            assertTrue(present.currentGeometry());
            structure.close();
            assertFalse(present.currentGeometry());
            assertFalse(registry.hasStructures());
        }
    }

    @Test
    void movementPreservesCoverageAndUnrelatedScopes() {
        var level = mock(ServerLevel.class);
        try (var registry = new StructureProviderRegistry(level); var provider = registry.registerProvider("create")) {
            var structure = register(provider, new Object(), 1, 1);
            var initial = registry.snapshot(REGION);
            var remote = registry.snapshot(REMOTE);
            structure.publishPose(frame(2, 2), MOVING);
            assertTrue(initial.currentGeometry());
            assertFalse(initial.currentPose(level, false));
            var moved = registry.snapshot(REGION);
            assertSame(initial.structures().getFirst().coverage(), moved.structures().getFirst().coverage());
            assertTrue(remote.currentGeometry());
            assertTrue(remote.currentPose(level, true));
            structure.publishPose(frame(2, 2), STILL);
            var stationary = registry.snapshot(REGION);
            structure.publishPose(frame(2, 2), MOVING);
            assertTrue(stationary.currentGeometry());
            assertFalse(stationary.currentPose(level, true));
        }
    }

    @Test
    void distinctProvidersCannotPublishTheSameMaterialOwner() {
        try (var registry = new StructureProviderRegistry(mock(ServerLevel.class)); var create = registry.registerProvider("create"); var physics = registry.registerProvider("physics")) {
            var owner = new Object();
            var a = register(create, owner, 1, 1);
            assertThrows(IllegalArgumentException.class, () -> register(physics, owner, 1, 1));
            assertThrows(IllegalArgumentException.class, () -> registry.registerProvider("create"));
            var before = registry.snapshot(REGION);
            a.close();
            var b = register(physics, owner, 1, 1);
            assertFalse(before.currentGeometry());
            a.close();
            assertTrue(registry.hasStructures());
            assertThrows(IllegalStateException.class, () -> a.publishPose(frame(2, 2), MOVING));
            b.close();
            assertFalse(registry.hasStructures());
        }
    }

    @Test
    void geometryReplacementAndRuleReloadInvalidateCapturedResults() {
        try (var registry = new StructureProviderRegistry(mock(ServerLevel.class)); var provider = registry.registerProvider("create")) {
            var structure = register(provider, new Object(), 1, 1);
            var initial = registry.snapshot(REGION);
            structure.publishMaterials(materials(), Function.identity(), 2L, LOCAL);
            assertFalse(initial.currentGeometry());
            var replaced = registry.snapshot(REGION);
            try {
                FrequencyMaterialRules.replaceOverrides(List.of());
                assertFalse(replaced.currentGeometry());
                assertThrows(IllegalStateException.class, () -> registry.snapshot(REGION));
                structure.publishMaterials(materials(), Function.identity(), 2L, LOCAL);
                assertTrue(registry.snapshot(REGION).currentGeometry());
                assertFalse(replaced.currentGeometry());
            } finally {
                FrequencyMaterialRules.replaceOverrides(List.of());
            }
        }
    }

    @Test
    void unchangedPublicationDoesNotAdvanceRegistryRevisionAndInvalidPublicationIsAtomic() {
        var level = mock(ServerLevel.class);
        try (var registry = new StructureProviderRegistry(level); var provider = registry.registerProvider("create")) {
            var structure = register(provider, new Object(), 1, 1);
            long revision = registry.revision();
            var initial = registry.snapshot(REGION);
            structure.publishPose(frame(1, 1), STILL);
            assertEquals(revision, registry.revision());
            var shear = new StructureCoordinateFrame(ZERO, new Point(1, 65, 1), X, new Point(0.5, 1, 0), Z);
            assertThrows(IllegalArgumentException.class, () -> structure.publishPose(shear, STILL));
            assertEquals(revision, registry.revision());
            assertTrue(initial.currentPose(level, true));
        }
    }

    @Test
    void providerAndRegistryClosureInvalidateCapturesAndRejectStaleHandles() {
        var registry = new StructureProviderRegistry(mock(ServerLevel.class));
        var provider = registry.registerProvider("create");
        var structure = register(provider, new Object(), 1, 1);
        var present = registry.snapshot(REGION);
        provider.close();
        assertFalse(present.currentGeometry());
        assertThrows(IllegalStateException.class, () -> structure.publishPose(frame(2, 2), MOVING));
        var empty = registry.snapshot(REGION);
        registry.close();
        registry.close();
        assertFalse(empty.currentGeometry());
        assertThrows(IllegalStateException.class, () -> registry.registerProvider("other"));
    }

    @Test
    void ownerThreadAndLevelAreEnforced() throws InterruptedException {
        var level = mock(ServerLevel.class);
        try (var registry = new StructureProviderRegistry(level); var provider = registry.registerProvider("create")) {
            var structure = register(provider, new Object(), 1, 1);
            var captured = registry.snapshot(REGION);
            assertFalse(captured.currentPose(mock(ServerLevel.class), true));
            var error = new AtomicReference<Throwable>();
            var thread = new Thread(() -> {
                try { structure.publishPose(frame(2, 2), MOVING); } catch (Throwable failure) { error.set(failure); }
            });
            thread.start();
            thread.join();
            assertTrue(error.get() instanceof IllegalStateException);
            assertTrue(captured.currentPose(level, true));
        }
    }

    @Test
    void oversizedPopulationIsRejectedRatherThanPartiallyCaptured() {
        var cache = new WaveMaterialGeometryCache();
        var resolver = MaterialWaveAccumulatorTest.resolver();
        var level = MinecraftRefractedWorldPathTest.materialLevel(false, -1, -1, -1, -1, false, false);
        try (var registry = new StructureProviderRegistry(level); var provider = registry.registerProvider("create")) {
            var large = new WaveMaterialGeometryCache.Bounds(0, 0, 0, 63, 63, 63);
            provider.register(new Object(), materials(), Function.identity(), 1L, large, frame(1, 1), STILL);
            assertTrue(registry.capture(cache, REGION, resolver, null) == null);
        }
    }

    @Test
    void registeredCaptureFeedsExistingSolverAndInvalidatesWhenPopulationChanges() {
        var cache = new WaveMaterialGeometryCache();
        var resolver = MaterialWaveAccumulatorTest.resolver();
        var level = MinecraftRefractedWorldPathTest.materialLevel(false, -1, -1, -1, -1, false, false);
        try (var registry = new StructureProviderRegistry(level); var provider = registry.registerProvider("create")) {
            var structure = register(provider, new Object(), 1, 1);
            var capture = registry.capture(cache, REGION, resolver, null);
            assertNotNull(capture);
            assertTrue(capture.hasCapturedShips());
            assertNotNull(capture.preparedSurfaces());
            assertTrue(capture.current(cache));
            structure.close();
            assertFalse(capture.current(cache));
        }
    }
}
