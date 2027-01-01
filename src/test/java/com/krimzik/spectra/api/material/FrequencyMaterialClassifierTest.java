
package com.krimzik.spectra.api.material;

import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.TagKey;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.Fluids;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class FrequencyMaterialClassifierTest {
    private static final TagKey<Block> METAL = TagKey.create(Registries.BLOCK, ResourceLocation.parse("spectra:materials/metal"));

    @AfterEach
    void cleanup() {
        FrequencyMaterialRules.replaceOverrides(List.of());
    }

    @Test
    void vanillaMaterialsKeepExistingAttenuation() {
        assertEquals(3.0, FrequencyMaterialRules.decibelsPerMeter(Blocks.STONE.defaultBlockState()));
        assertEquals(6.0, FrequencyMaterialRules.decibelsPerMeter(Blocks.IRON_BLOCK.defaultBlockState()));
        assertEquals(0.4, FrequencyMaterialRules.decibelsPerMeter(Blocks.GLASS.defaultBlockState()));

        BlockState log = mock(BlockState.class);
        BlockState planks = mock(BlockState.class);
        BlockState leaves = mock(BlockState.class);

        when(log.getFluidState()).thenReturn(Fluids.EMPTY.defaultFluidState());
        when(planks.getFluidState()).thenReturn(Fluids.EMPTY.defaultFluidState());
        when(leaves.getFluidState()).thenReturn(Fluids.EMPTY.defaultFluidState());

        when(log.is(net.minecraft.tags.BlockTags.LOGS)).thenReturn(true);
        when(planks.is(net.minecraft.tags.BlockTags.PLANKS)).thenReturn(true);
        when(leaves.is(net.minecraft.tags.BlockTags.LEAVES)).thenReturn(true);

        assertEquals(1.5, FrequencyMaterialRules.decibelsPerMeter(log));
        assertEquals(1.0, FrequencyMaterialRules.decibelsPerMeter(planks));
        assertEquals(0.2, FrequencyMaterialRules.decibelsPerMeter(leaves));
    }

    @Test
    void vanillaWaterUsesMaterialDefinitionWithoutFluidTags() {
        var water = Blocks.WATER.defaultBlockState();
        var bubbleColumn = Blocks.BUBBLE_COLUMN.defaultBlockState();
        var waterlogged = Blocks.OAK_STAIRS.defaultBlockState().setValue(net.minecraft.world.level.block.state.properties.BlockStateProperties.WATERLOGGED, true);

        FrequencyMaterialRules.replaceMaterials(List.of(), java.util.Map.of(FrequencyMaterialClassifier.WATER, new FrequencyMaterialRules.Properties(2.0, null, null)));

        assertEquals(FrequencyMaterialClassifier.WATER, FrequencyMaterialClassifier.classify(water));
        assertEquals(FrequencyMaterialClassifier.WATER, FrequencyMaterialClassifier.classify(bubbleColumn));
        assertEquals(2.0, FrequencyMaterialRules.decibelsPerMeter(water));
        assertEquals(2.0, FrequencyMaterialRules.decibelsPerMeter(bubbleColumn));
        assertNotEquals(FrequencyMaterialClassifier.WATER, FrequencyMaterialClassifier.classify(waterlogged));
        assertNotEquals(FrequencyMaterialClassifier.WATER, FrequencyMaterialClassifier.classify(Blocks.LAVA.defaultBlockState()));

        FrequencyMaterialRules.replaceMaterials(List.of(), java.util.Map.of(FrequencyMaterialClassifier.WATER, new FrequencyMaterialRules.Properties(3.0, null, null)));
        assertEquals(3.0, FrequencyMaterialRules.decibelsPerMeter(water));
        assertEquals(3.0, FrequencyMaterialRules.decibelsPerMeter(bubbleColumn));

        FrequencyMaterialRules.replaceMaterials(List.of(new FrequencyMaterialRules.Rule(ResourceLocation.parse("minecraft:water"), null, FrequencyMaterialClassifier.GENERIC, null)), java.util.Map.of());
        assertEquals(FrequencyMaterialClassifier.GENERIC, FrequencyMaterialClassifier.classify(water));
        assertEquals(0.5, FrequencyMaterialRules.decibelsPerMeter(water));
    }

    @Test
    void unknownBlocksUseGenericFallback() {
        BlockState state = mock(BlockState.class);
        when(state.getFluidState()).thenReturn(Fluids.EMPTY.defaultFluidState());

        assertEquals(FrequencyMaterialClassifier.GENERIC, FrequencyMaterialClassifier.classify(state));
        assertEquals(0.5, FrequencyMaterialRules.decibelsPerMeter(state));
    }

    @Test
    void developmentEndpointBlocksDefaultToTheAirMedium() {
        assertEquals(FrequencyMaterialClassifier.AIR, FrequencyMaterialClassifier.genericMaterial(ResourceLocation.parse("spectra:dev_transmitter")));
        assertEquals(FrequencyMaterialClassifier.AIR, FrequencyMaterialClassifier.genericMaterial(ResourceLocation.parse("spectra:dev_receiver")));
        assertEquals(FrequencyMaterialClassifier.GENERIC, FrequencyMaterialClassifier.genericMaterial(ResourceLocation.parse("test:dev_transmitter")));
        assertEquals(FrequencyMaterialClassifier.GENERIC, FrequencyMaterialClassifier.genericMaterial(ResourceLocation.parse("spectra:other")));
        assertEquals(FrequencyMaterialClassifier.GENERIC, FrequencyMaterialClassifier.genericMaterial(null));
    }

    @Test
    void customMaterialTagsClassifyUnknownBlocks() {
        BlockState state = mock(BlockState.class);
        when(state.getFluidState()).thenReturn(Fluids.EMPTY.defaultFluidState());
        when(state.is(METAL)).thenReturn(true);

        assertEquals(FrequencyMaterialClassifier.METAL, FrequencyMaterialClassifier.classify(state));
        assertEquals(6.0, FrequencyMaterialRules.decibelsPerMeter(state));
    }

    @Test
    void materialReloadInvalidatesClassification() {
        BlockState state = Blocks.STONE.defaultBlockState();
        ResourceLocation custom = ResourceLocation.parse("test:custom_stone");

        FrequencyMaterialRules.replaceOverrides(List.of());

        assertEquals(FrequencyMaterialClassifier.STONE, FrequencyMaterialClassifier.classify(state));
        assertEquals(FrequencyMaterialClassifier.STONE, FrequencyMaterialClassifier.classify(state));

        FrequencyMaterialRules.replaceMaterials(List.of(new FrequencyMaterialRules.Rule(ResourceLocation.parse("minecraft:stone"), null, custom, null)), java.util.Map.of());

        assertEquals(custom, FrequencyMaterialClassifier.classify(state));
        assertEquals(custom, FrequencyMaterialClassifier.classify(state));

        FrequencyMaterialRules.replaceOverrides(List.of());

        assertEquals(FrequencyMaterialClassifier.STONE, FrequencyMaterialClassifier.classify(state));
    }
}
