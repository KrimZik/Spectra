package com.krimzik.spectra.api.material;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class StructureMaterialSnapshotTest {
    @AfterEach
    void cleanup() {
        FrequencyMaterialRules.replaceOverrides(List.of());
    }

    @Test
    void sparseSectionsPreserveNegativeCoordinatesAndKnownAir() {
        var blocks = Map.of(new BlockPos(-1, -17, 16), Blocks.STONE.defaultBlockState(), new BlockPos(32, 64, -33), Blocks.GLASS.defaultBlockState());
        var captured = StructureMaterialSnapshot.captureComplete(blocks, Function.identity(), 12L);
        assertEquals(2, captured.sectionCount());
        assertEquals(12L, captured.geometryRevision());
        assertEquals(FrequencyMaterialClassifier.STONE, captured.material(-1, -17, 16));
        assertEquals(FrequencyMaterialClassifier.GLASS, captured.material(32, 64, -33));
        assertEquals(FrequencyMaterialClassifier.AIR, captured.material(-2, -17, 16));
        assertEquals(FrequencyMaterialClassifier.AIR, captured.material(0, 0, 0));
        assertEquals(FrequencyMaterialClassifier.AIR, captured.material(Integer.MAX_VALUE, 64, -33));
        assertThrows(IllegalArgumentException.class, () -> StructureMaterialSnapshot.captureComplete(Map.of(new BlockPos(Integer.MAX_VALUE, 0, 0), Blocks.STONE.defaultBlockState()), Function.identity(), 0L));
    }

    @Test
    void localCaptureReusesIdenticalSectionGridAndRegionalProofs() {
        var blocks = new HashMap<BlockPos, BlockState>();
        var palette = new PalettedContainer<>(Block.BLOCK_STATE_REGISTRY, Blocks.AIR.defaultBlockState(), PalettedContainer.Strategy.SECTION_STATES);
        for (int y = 0; y < 16; y++) for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) {
            var state = x < 8 ? Blocks.STONE.defaultBlockState() : x < 12 ? Blocks.GLASS.defaultBlockState() : Blocks.AIR.defaultBlockState();
            palette.set(x, y, z, state);
            if (!state.isAir()) blocks.put(new BlockPos(x, y, z), state);
        }
        var section = mock(LevelChunkSection.class);
        when(section.getStates()).thenReturn(palette);
        var world = FrequencyMaterialSectionSnapshot.capture(section);
        var local = StructureMaterialSnapshot.captureComplete(blocks, Function.identity(), 0L).section(0, 0, 0);
        var expected = world.grid();
        var actual = local.grid();
        for (int y = 0; y < 16; y++) for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) {
            assertEquals(expected.cell(x, y, z), actual.cell(x, y, z));
            assertEquals(expected.region(x, y, z), actual.region(x, y, z));
        }
        assertEquals(expected.supportsAirLegProof(), actual.supportsAirLegProof());
        assertEquals(expected.layers().axis, actual.layers().axis);
        assertArrayEquals(expected.layers().cells, actual.layers().cells);
    }

    @Test
    void capturedStateIsIndependentOfSourceEditsAndWorkerSafe() throws Exception {
        var blocks = new HashMap<BlockPos, BlockState>();
        var pos = new BlockPos(1, 2, 3);
        blocks.put(pos, Blocks.STONE.defaultBlockState());
        var old = StructureMaterialSnapshot.captureComplete(blocks, Function.identity(), 1L);
        blocks.put(pos, Blocks.GLASS.defaultBlockState());
        var updated = StructureMaterialSnapshot.captureComplete(blocks, Function.identity(), 2L);
        assertEquals(FrequencyMaterialClassifier.STONE, CompletableFuture.supplyAsync(() -> old.section(0, 0, 0).grid().cell(1, 2, 3).material()).get());
        assertEquals(FrequencyMaterialClassifier.GLASS, updated.material(1, 2, 3));
        assertNotSame(old.section(0, 0, 0), updated.section(0, 0, 0));
    }

    @Test
    void geometryUsesExistingInterfaceExtractionWithPaddedAir() {
        var captured = StructureMaterialSnapshot.captureComplete(Map.of(BlockPos.ZERO, Blocks.IRON_BLOCK.defaultBlockState()), Function.identity(), 1L);
        var geometry = captured.geometry(-1, -1, -1, 1, 1, 1);
        assertEquals(27, geometry.cells());
        assertEquals(0, geometry.missingCells());
        assertEquals(6, geometry.interfaces().size());
        for (var face : geometry.interfaces()) {
            assertTrue(face.negative().equals(FrequencyMaterialClassifier.METAL) || face.positive().equals(FrequencyMaterialClassifier.METAL));
            assertTrue(face.negative().equals(FrequencyMaterialClassifier.AIR) || face.positive().equals(FrequencyMaterialClassifier.AIR));
        }
    }

    @Test
    void materialRuleReloadInvalidatesCaptureIncludingAbsentAir() {
        var old = StructureMaterialSnapshot.captureComplete(Map.<BlockPos, BlockState>of(), Function.identity(), 1L);
        assertTrue(old.currentRules());
        double oldLoss = old.cell(0, 0, 0).lossDbPerMeter();
        FrequencyMaterialRules.replaceMaterials(List.of(), Map.of(FrequencyMaterialClassifier.AIR, new FrequencyMaterialRules.Properties(0.75, null, null)));
        assertFalse(old.currentRules());
        assertEquals(oldLoss, old.cell(0, 0, 0).lossDbPerMeter(), 0.0);
        var updated = StructureMaterialSnapshot.captureComplete(Map.<BlockPos, BlockState>of(), Function.identity(), 1L);
        assertTrue(updated.currentRules());
        assertEquals(0.75, updated.cell(0, 0, 0).lossDbPerMeter(), 0.0);
    }
}
