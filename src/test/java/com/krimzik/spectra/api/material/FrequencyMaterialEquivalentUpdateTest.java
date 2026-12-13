package com.krimzik.spectra.api.material;

import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class FrequencyMaterialEquivalentUpdateTest {
    @AfterEach
    void cleanup() {
        FrequencyMaterialRules.replaceOverrides(List.of());
    }

    @Test
    void equivalenceRequiresMaterialAndLossAndAirStatus() {
        var stone = Blocks.STONE.defaultBlockState();
        var deepslate = Blocks.DEEPSLATE.defaultBlockState();
        var glass = Blocks.GLASS.defaultBlockState();
        assertTrue(FrequencyMaterialRules.samePropagationMaterial(stone, stone));
        assertTrue(FrequencyMaterialRules.samePropagationMaterial(stone, deepslate));
        assertTrue(FrequencyMaterialRules.samePropagationMaterial(Blocks.AIR.defaultBlockState(), Blocks.CAVE_AIR.defaultBlockState()));
        assertFalse(FrequencyMaterialRules.samePropagationMaterial(stone, glass));
        assertFalse(FrequencyMaterialRules.samePropagationMaterial(null, stone));
        assertFalse(FrequencyMaterialRules.samePropagationMaterial(null, null));

        FrequencyMaterialRules.replaceOverrides(List.of(FrequencyMaterialRules.block(ResourceLocation.parse("minecraft:stone"), 8.0)));
        assertFalse(FrequencyMaterialRules.samePropagationMaterial(stone, deepslate));
        FrequencyMaterialRules.replaceOverrides(List.of(FrequencyMaterialRules.block(ResourceLocation.parse("minecraft:stone"), 0.4)));
        assertFalse(FrequencyMaterialRules.samePropagationMaterial(stone, glass));
        FrequencyMaterialRules.replaceMaterials(List.of(new FrequencyMaterialRules.Rule(ResourceLocation.parse("minecraft:stone"), null, FrequencyMaterialClassifier.AIR, 0.0)), Map.of());
        assertFalse(FrequencyMaterialRules.samePropagationMaterial(stone, Blocks.AIR.defaultBlockState()));
    }

    @Test
    void retainedSnapshotRemainsEquivalentAndRuleReloadStillInvalidatesIt() {
        var stone = Blocks.STONE.defaultBlockState();
        var deepslate = Blocks.DEEPSLATE.defaultBlockState();
        var states = new PalettedContainer<BlockState>(Block.BLOCK_STATE_REGISTRY, stone, PalettedContainer.Strategy.SECTION_STATES);
        var section = mock(LevelChunkSection.class);
        when(section.getStates()).thenReturn(states);
        var original = FrequencyMaterialSectionSnapshot.capture(section);
        states.set(3, 4, 5, deepslate);
        assertTrue(FrequencyMaterialRules.samePropagationMaterial(stone, deepslate));
        var updated = FrequencyMaterialSectionSnapshot.capture(section);
        assertEquals(original.cell(3, 4, 5), updated.cell(3, 4, 5));
        assertEquals(original.sectionMaterial(), updated.sectionMaterial());
        assertEquals(original.sectionLoss(), updated.sectionLoss(), 0.0);
        FrequencyMaterialRules.replaceOverrides(List.of(FrequencyMaterialRules.block(ResourceLocation.parse("minecraft:deepslate"), 8.0)));
        assertFalse(original.currentRules());
        assertFalse(FrequencyMaterialRules.samePropagationMaterial(stone, deepslate));
        var changed = FrequencyMaterialSectionSnapshot.capture(section);
        assertEquals(8.0, changed.cell(3, 4, 5).lossDbPerMeter(), 0.0);
    }
}
