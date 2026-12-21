package com.krimzik.spectra.api.material;

import com.krimzik.spectra.api.motion.StructureCoordinateFrame;
import com.krimzik.spectra.api.motion.StructureMotionField;
import com.krimzik.spectra.math.MaterialAttenuationMath;
import com.krimzik.spectra.math.WavePathGeometry.Point;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class StructureDirectReceptionTest {
    private static final Point ZERO = new Point(0, 0, 0), X = new Point(1, 0, 0), Y = new Point(0, 1, 0), Z = new Point(0, 0, 1);
    private static final StructureMotionField STILL = new StructureMotionField(ZERO, ZERO, ZERO, ZERO, ZERO);
    private static final StructureMotionField MOVING = new StructureMotionField(ZERO, X, ZERO, ZERO, ZERO);
    private static final WaveMaterialGeometryCache.Bounds LOCAL = new WaveMaterialGeometryCache.Bounds(0, 0, 0, 0, 0, 0);
    private static final Vec3 START = new Vec3(0.5, 65.5, 0.5), END = new Vec3(12.5, 65.5, 0.5);
    private static final double FREQUENCY = 915000000.0;
    private boolean enabled;

    @BeforeEach
    void setup() {
        enabled = FrequencyMaterialAttenuation.enabled();
        FrequencyMaterialAttenuation.setEnabled(true);
        FrequencyMaterialRules.replaceMaterials(List.of(), Map.of(FrequencyMaterialClassifier.AIR, new FrequencyMaterialRules.Properties(0.25, null, null)));
    }

    @AfterEach
    void cleanup() {
        FrequencyMaterialAttenuation.setEnabled(enabled);
        FrequencyMaterialRules.replaceOverrides(List.of());
    }

    private static ServerLevel level(boolean slab) {
        var level = MinecraftRefractedWorldPathTest.materialLevel(slab, -1, -1, -1, -1, false, false);
        var source = level.getChunkSource();
        for (int x = -1; x <= 0; x++) for (int z = -1; z <= 0; z++) {
            if (x == 0 && z == 0) continue;
            var chunk = mock(LevelChunk.class);
            when(chunk.getSections()).thenReturn(new LevelChunkSection[24]);
            when(source.getChunkNow(x, z)).thenReturn(chunk);
        }
        return level;
    }
    private static FrequencySableReceptionSnapshot direct(ServerLevel level) { return FrequencySableReceptionSnapshot.capture(level, END, List.of(START), List.of()); }
    private static StructureCoordinateFrame frame(double x, double z, double scale) { return new StructureCoordinateFrame(ZERO, new Point(x, 65, z), new Point(scale, 0, 0), Y, Z); }
    private static Map<BlockPos, BlockState> stone() { return Map.of(BlockPos.ZERO, Blocks.STONE.defaultBlockState()); }
    private static StructureProviderRegistry.Structure register(StructureProviderRegistry.Provider provider, double x, double z, double scale) { return provider.register(new Object(), stone(), Function.identity(), 1L, LOCAL, frame(x, z, scale), STILL); }

    @Test
    void scaledDirectLossMatchesTheExistingWorldAndBoundaryPath() {
        var level = level(false);
        var snapshot = direct(level);
        var reference = direct(level(true));
        var wave = MinecraftRefractedWorldPathTest.wave();
        try (var registry = new StructureProviderRegistry(level); var provider = registry.registerProvider("create")) {
            register(provider, 4, 0, 4);
            var captured = registry.captureDirect(snapshot);
            assertTrue(captured.hasCapturedStructures());
            double expected = MaterialAttenuationMath.amplitudeFactor(8.0 * 0.25 + 4.0 * 3.0);
            assertEquals(expected, captured.factor(0, FREQUENCY, false, wave, 12.0), 1.0e-12);
            assertEquals(reference.factor(0, FREQUENCY, false, wave, 12.0), captured.factor(0, FREQUENCY, false, wave, 12.0), 1.0e-12);
            assertEquals(reference.factor(0, FREQUENCY, true, wave, 12.0), captured.factor(0, FREQUENCY, true, wave, 12.0), 1.0e-12);
            assertTrue(captured.capturedStateStillCurrent());
        }
    }

    @Test
    void attenuationOnlyPreservesExplicitLossOnAirClassifiedBlocks() {
        FrequencyMaterialRules.replaceMaterials(List.of(new FrequencyMaterialRules.Rule(ResourceLocation.parse("minecraft:stone"), null, FrequencyMaterialClassifier.AIR, 3.0)), Map.of(FrequencyMaterialClassifier.AIR, new FrequencyMaterialRules.Properties(0.25, null, null)));
        var level = level(false);
        var snapshot = direct(level);
        var wave = MinecraftRefractedWorldPathTest.wave();
        try (var registry = new StructureProviderRegistry(level); var provider = registry.registerProvider("create")) {
            register(provider, 4, 0, 4);
            var captured = registry.captureDirect(snapshot);
            double expected = MaterialAttenuationMath.amplitudeFactor(8.0 * 0.25 + 4.0 * 3.0);
            assertEquals(expected, CompletableFuture.supplyAsync(() -> captured.factor(0, FREQUENCY, false, wave, 12.0)).join(), 1.0e-12);
            assertEquals(snapshot.factor(0, FREQUENCY, true, wave, 12.0), captured.factor(0, FREQUENCY, true, wave, 12.0), 0.0);
            FrequencyMaterialRules.replaceOverrides(List.of());
            assertFalse(captured.capturedStateStillCurrent());
        }
    }

    @Test
    void emptyRegionAndNonintersectingMaterialPreserveTheBaseFactor() {
        var level = level(false);
        var snapshot = direct(level);
        var wave = MinecraftRefractedWorldPathTest.wave();
        try (var registry = new StructureProviderRegistry(level); var provider = registry.registerProvider("create")) {
            var empty = registry.captureDirect(snapshot);
            assertFalse(empty.hasCapturedStructures());
            assertEquals(snapshot.factor(0, FREQUENCY, false, wave, 12.0), empty.factor(0, FREQUENCY, false, wave, 12.0), 0.0);
            assertEquals(snapshot.factor(0, FREQUENCY, true, wave, 12.0), empty.factor(0, FREQUENCY, true, wave, 12.0), 0.0);
            var structure = register(provider, 4, 20, 1);
            assertTrue(empty.capturedStateStillCurrent());
            structure.publishPose(frame(4, 0, 1), MOVING);
            assertFalse(empty.capturedStateStillCurrent());
        }
    }

    @Test
    void poseChangesReuseMaterialsButInvalidateStationaryRevalidation() {
        var level = level(false);
        var snapshot = direct(level);
        var wave = MinecraftRefractedWorldPathTest.wave();
        try (var registry = new StructureProviderRegistry(level); var provider = registry.registerProvider("create")) {
            var structure = register(provider, 4, 0, 1);
            var before = registry.captureDirect(snapshot);
            double factor = before.factor(0, FREQUENCY, false, wave, 12.0);
            assertTrue(before.stationaryDependenciesCurrent(List.of()));
            structure.publishPose(frame(6, 0, 1), MOVING);
            assertTrue(before.capturedStateStillCurrent());
            assertFalse(before.stationaryDependenciesCurrent(List.of()));
            assertFalse(before.currentOnServer(List.of()));
            assertEquals(factor, before.factor(0, FREQUENCY, false, wave, 12.0), 0.0);
            var moved = registry.captureDirect(snapshot);
            assertTrue(moved.currentOnServer(List.of()));
            structure.publishMaterials(stone(), Function.identity(), 2L, LOCAL);
            assertFalse(moved.capturedStateStillCurrent());
            var replaced = registry.captureDirect(snapshot);
            structure.close();
            assertFalse(replaced.capturedStateStillCurrent());
        }
    }

    @Test
    void sessionSharesIdenticalRegionsAndRejectsOtherLevels() {
        var level = level(false);
        var snapshot = direct(level);
        try (var registry = new StructureProviderRegistry(level); var provider = registry.registerProvider("create")) {
            register(provider, 4, 0, 1);
            var captures = registry.captureDirectBatch(List.of(snapshot, snapshot));
            assertTrue(captures.getFirst().samePropagationInputs(captures.getLast()));
            assertTrue(captures.getFirst().capturedStateStillCurrent());
            assertThrows(IllegalArgumentException.class, () -> registry.captureDirect(direct(level(false))));
        }
    }

    @Test
    void unloadedPaddingInvalidatesStrictDirectReceptionFreshness() {
        var level = level(false);
        var source = level.getChunkSource();
        var padding = source.getChunkNow(-1, -1);
        assertNotNull(padding);
        try (var registry = new StructureProviderRegistry(level)) {
            var loaded = registry.captureDirect(direct(level));
            assertTrue(loaded.capturedStateStillCurrent());
            when(source.getChunkNow(-1, -1)).thenReturn(null);
            assertFalse(loaded.capturedStateStillCurrent());
            var missing = registry.captureDirect(direct(level));
            assertFalse(missing.capturedStateStillCurrent());
            when(source.getChunkNow(-1, -1)).thenReturn(padding);
            assertFalse(missing.capturedStateStillCurrent());
            assertTrue(registry.captureDirect(direct(level)).capturedStateStillCurrent());
        }
    }

    @Test
    void oversizedDirectRegionsRemainDiscoverableAndFreshnessChecked() {
        var level = level(false);
        var region = StructureDirectRegion.of(new Vec3(-128, 65, -128), List.of(new Vec3(128, 128, 128)));
        assertTrue(region.geometryBounds() == null);
        try (var registry = new StructureProviderRegistry(level); var provider = registry.registerProvider("create")) {
            var empty = new StructureWaveScope(level, region, registry).captureRegistered(registry.intersectingDirect(region));
            assertTrue(empty.currentGeometry());
            var structure = register(provider, 400, 400, 1);
            assertTrue(empty.currentGeometry());
            structure.publishPose(frame(0, 0, 1), MOVING);
            assertFalse(empty.currentGeometry());
            var present = new StructureWaveScope(level, region, registry).captureRegistered(registry.intersectingDirect(region));
            assertEquals(1, present.structures().size());
            structure.close();
            assertFalse(present.currentGeometry());
        }
    }

    @Test
    void registeredSnapshotUsesSameDirectFactorsAndCannotBeWrappedTwice() {
        var level = level(false);
        var nativeSnapshot = direct(level);
        var wave = MinecraftRefractedWorldPathTest.wave();
        try (var registry = new StructureProviderRegistry(level); var provider = registry.registerProvider("create")) {
            assertSame(nativeSnapshot, registry.captureReception(nativeSnapshot));
            register(provider, 4, 0, 4);
            var reference = registry.captureDirect(nativeSnapshot);
            var captured = registry.captureReception(nativeSnapshot);
            assertTrue(captured.hasRegisteredStructureCapture());
            assertTrue(captured.hasCapturedShips());
            assertTrue(captured.hasMaterialShipDependencies());
            assertTrue(captured.hasShipIntersections(0));
            for (boolean reflection : new boolean[]{false, true}) {
                double factor = reference.factor(0, FREQUENCY, reflection, wave, 12.0);
                assertEquals(factor, captured.factor(0, FREQUENCY, reflection, wave, 12.0), 0.0);
                assertEquals(factor, captured.factor(0, FREQUENCY, reflection, wave), 0.0);
                assertEquals(factor, captured.sampleFactor(0, FREQUENCY, reflection, wave, 12.0).factor(), 0.0);
                assertEquals(factor, CompletableFuture.supplyAsync(() -> captured.factor(0, FREQUENCY, reflection, wave, 12.0)).join(), 0.0);
            }
            assertNull(captured.prepareStraightBandFactor(0, 32.0, FREQUENCY, 1.0));
            assertFalse(nativeSnapshot.samePropagationInputs(captured));
            assertFalse(captured.samePropagationInputs(nativeSnapshot));
            assertThrows(IllegalArgumentException.class, () -> registry.captureReception(captured));
            assertThrows(IllegalArgumentException.class, () -> registry.captureDirect(captured));
            assertThrows(IllegalArgumentException.class, () -> registry.captureReceptionBatch(List.of(captured)));
        }
    }

    @Test
    void sharedEngineSnapshotsKeepScopeAndRejectNewRegionalPopulation() {
        var level = level(false);
        var nativeSnapshot = direct(level);
        try (var registry = new StructureProviderRegistry(level); var provider = registry.registerProvider("create")) {
            var distant = register(provider, 4, 20, 1);
            assertFalse(registry.hasStructuresNear(END, 12.0));
            assertTrue(registry.hasStructuresNear(END, 30.0));
            var batch = registry.captureReceptionBatch(List.of(nativeSnapshot, nativeSnapshot));
            var first = batch.getFirst();
            var second = batch.getLast();
            assertTrue(first.hasRegisteredStructureCapture());
            assertFalse(first.hasCapturedShips());
            assertTrue(first.samePropagationInputs(second));
            assertTrue(first.capturedStateStillCurrent());
            assertTrue(first.stationaryShipDependenciesCurrent(List.of()));
            distant.publishPose(frame(4, 0, 1), MOVING);
            assertFalse(first.capturedStateStillCurrent());
            assertFalse(second.capturedStateStillCurrent());
            var fresh = registry.captureReception(nativeSnapshot);
            assertTrue(fresh.hasCapturedShips());
            assertFalse(fresh.samePropagationInputs(first));
            distant.close();
            assertFalse(fresh.capturedStateStillCurrent());
            assertSame(nativeSnapshot, registry.captureReception(nativeSnapshot));
        }
    }

    @Test
    void registeredSnapshotPreservesBoundedMotionAndRejectsMaterialReplacement() {
        var level = level(false);
        var nativeSnapshot = direct(level);
        try (var registry = new StructureProviderRegistry(level); var provider = registry.registerProvider("create")) {
            var structure = register(provider, 4, 0, 1);
            var captured = registry.captureReception(nativeSnapshot);
            assertTrue(captured.stationaryShipDependenciesCurrent(List.of()));
            structure.publishPose(frame(6, 0, 1), MOVING);
            assertTrue(captured.capturedStateStillCurrent());
            assertFalse(captured.stationaryShipDependenciesCurrent(List.of()));
            assertFalse(captured.currentOnServer(List.of()));
            var moved = registry.captureReception(nativeSnapshot);
            assertTrue(moved.currentOnServer(List.of()));
            structure.publishMaterials(stone(), Function.identity(), 2L, LOCAL);
            assertFalse(moved.capturedStateStillCurrent());
        }
    }
}
