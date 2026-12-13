package com.krimzik.spectra.api.material;

import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class FrequencyMaterialSectionCacheTest {
    @AfterEach
    void cleanup() {
        FrequencyMaterialRules.replaceOverrides(List.of());
    }

    @SuppressWarnings("unchecked")
    private static LevelChunkSection section(BlockState... paletteStates) {
        LevelChunkSection section = mock(LevelChunkSection.class);
        PalettedContainer<BlockState> palette = mock(PalettedContainer.class);

        when(section.getStates()).thenReturn(palette);

        doAnswer(call -> {
            Consumer<BlockState> consumer = call.getArgument(0);
            for (BlockState state : paletteStates) {
                consumer.accept(state);
            }
            return null;
        }).when(palette).getAll(any());

        return section;
    }

    @Test
    void equalMaterialCoefficientsProduceUniformSection() {
        LevelChunkSection section = section(Blocks.STONE.defaultBlockState(), Blocks.DEEPSLATE.defaultBlockState());

        FrequencyMaterialSectionCache cache = FrequencyMaterialSectionCache.create(section);

        assertNotNull(cache);
        assertEquals(3.0, cache.sectionLoss(), 0.0);
        assertEquals(3.0, cache.regionLoss(7, 3, 12), 0.0);

        verify(section, never()).getBlockState(anyInt(), anyInt(), anyInt());
    }

    @Test
    void mixedSectionOnlyFallsBackInsideMixedRegions() {
        LevelChunkSection section = section(Blocks.AIR.defaultBlockState(), Blocks.STONE.defaultBlockState());

        when(section.getBlockState(anyInt(), anyInt(), anyInt()))
                .thenAnswer(call -> {
                    int x = call.getArgument(0);
                    return x == 1 ? Blocks.STONE.defaultBlockState() : Blocks.AIR.defaultBlockState();
                });

        FrequencyMaterialSectionCache cache = FrequencyMaterialSectionCache.create(section);

        assertNotNull(cache);
        assertTrue(Double.isNaN(cache.sectionLoss()));
        assertTrue(Double.isNaN(cache.regionLoss(0, 0, 0)));
        assertEquals(0.0, cache.regionLoss(5, 0, 0), 0.0);
    }

    @Test
    void materialRuleChangesInvalidateOldSummaries() {
        LevelChunkSection section = section(Blocks.AIR.defaultBlockState());

        FrequencyMaterialSectionCache original = FrequencyMaterialSectionCache.create(section);

        assertNotNull(original);
        assertEquals(0.0, original.sectionLoss(), 0.0);

        FrequencyMaterialRules.replaceMaterials(List.of(), java.util.Map.of(FrequencyMaterialClassifier.AIR, new FrequencyMaterialRules.Properties(0.25, null, null)));

        assertFalse(original.current());

        FrequencyMaterialSectionCache updated = FrequencyMaterialSectionCache.create(section);

        assertNotNull(updated);
        assertTrue(updated.current());
        assertEquals(0.25, updated.sectionLoss(), 0.0);
    }

    @Test
    void equalAttenuationDoesNotHideDifferentMaterials() {
        FrequencyMaterialRules.replaceOverrides(List.of(FrequencyMaterialRules.block(ResourceLocation.parse("minecraft:glass"), 3.0)));
        LevelChunkSection section = section(Blocks.STONE.defaultBlockState(), Blocks.GLASS.defaultBlockState());

        when(section.getBlockState(anyInt(), anyInt(), anyInt()))
                .thenAnswer(call -> {
                    int x = call.getArgument(0);
                    return x == 1 ? Blocks.GLASS.defaultBlockState() : Blocks.STONE.defaultBlockState();
                });

        FrequencyMaterialSectionCache cache = FrequencyMaterialSectionCache.create(section);

        assertNotNull(cache);
        assertEquals(3.0, cache.sectionLoss(), 0.0);
        assertNull(cache.sectionMaterial());
        assertNull(cache.regionMaterial(0, 0, 0));
        assertEquals(FrequencyMaterialClassifier.STONE, cache.regionMaterial(5, 0, 0));
    }

    @Test
    void uniformMaterialSectionAvoidsRegionBlockReads() {
        LevelChunkSection section = section(Blocks.STONE.defaultBlockState(), Blocks.DEEPSLATE.defaultBlockState());

        FrequencyMaterialSectionCache cache = FrequencyMaterialSectionCache.create(section);

        assertNotNull(cache);
        assertEquals(FrequencyMaterialClassifier.STONE, cache.sectionMaterial());
        assertEquals(FrequencyMaterialClassifier.STONE, cache.regionMaterial(3, 5, 7));

        verify(section, never()).getBlockState(anyInt(), anyInt(), anyInt());
    }

    @Test
    void eightBlockRegionsRecognizeUniformOctants() {
        LevelChunkSection section = section(Blocks.AIR.defaultBlockState(), Blocks.STONE.defaultBlockState());
        when(section.getBlockState(anyInt(), anyInt(), anyInt())).thenAnswer(call -> (int) call.getArgument(0) < 8 ? Blocks.AIR.defaultBlockState() : Blocks.STONE.defaultBlockState());

        FrequencyMaterialSectionCache cache = FrequencyMaterialSectionCache.create(section);

        var air = cache.region8(2, 2, 2);
        var stone = cache.region8(10, 2, 2);

        assertNotNull(air);
        assertNotNull(stone);
        assertEquals(FrequencyMaterialClassifier.AIR, air.material());
        assertEquals(FrequencyMaterialClassifier.STONE, stone.material());
        assertEquals(0.0, air.loss(), 0.0);
        assertEquals(3.0, stone.loss(), 0.0);
        assertSame(air, cache.region8(7, 7, 7));
        assertSame(stone, cache.region8(15, 7, 7));
    }
}
