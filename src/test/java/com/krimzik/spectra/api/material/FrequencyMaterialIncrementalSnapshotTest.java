package com.krimzik.spectra.api.material;

import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.BitSet;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class FrequencyMaterialIncrementalSnapshotTest {
    @AfterEach
    void cleanup() {
        FrequencyMaterialRules.replaceOverrides(List.of());
    }

    private static PalettedContainer<BlockState> states() {
        return new PalettedContainer<>(Block.BLOCK_STATE_REGISTRY, Blocks.STONE.defaultBlockState(), PalettedContainer.Strategy.SECTION_STATES);
    }

    private static void compareLayers(FrequencyMaterialSectionSnapshot.LayerRuns expected, FrequencyMaterialSectionSnapshot.LayerRuns actual) {
        if (expected == null || actual == null) {
            assertSame(expected, actual);
            return;
        }

        assertEquals(expected.axis, actual.axis);
        assertEquals(expected.minX, actual.minX);
        assertEquals(expected.minY, actual.minY);
        assertEquals(expected.minZ, actual.minZ);
        assertEquals(expected.maxX, actual.maxX);
        assertEquals(expected.maxY, actual.maxY);
        assertEquals(expected.maxZ, actual.maxZ);
        assertArrayEquals(expected.cells, actual.cells);
        assertArrayEquals(expected.lower, actual.lower);
        assertArrayEquals(expected.upper, actual.upper);
    }

    private static void compare(FrequencyMaterialSectionSnapshot expected, FrequencyMaterialSectionSnapshot actual) {
        assertEquals(expected.sectionLoss(), actual.sectionLoss());
        assertEquals(expected.sectionMaterial(), actual.sectionMaterial());
        assertEquals(expected.sectionProfileIndex(), actual.sectionProfileIndex());
        assertEquals(expected.uniformCell(), actual.uniformCell());
        var a = expected.grid();
        var b = actual.grid();
        for (int i = 0; i < 4096; i++) {
            int x = i & 15, y = i >> 8, z = (i >> 4) & 15;
            assertEquals(a.cell(x, y, z), b.cell(x, y, z));
            int ar = a.region(x, y, z), br = b.region(x, y, z);
            if (ar < 0) {
                assertEquals(ar, br);
            } else {
                assertTrue(br >= 0);
                assertEquals(ar & 0x3000, br & 0x3000);
                assertEquals(a.paletteCell(ar & 0xfff), b.paletteCell(br & 0xfff));
            }
        }

        compareLayers(a.layers(), b.layers());
        for (int axis : new int[]{1, 2, 4}) for (int quadrant = 0; quadrant < 4; quadrant++) compareLayers(a.localLayers(axis, quadrant), b.localLayers(axis, quadrant));
    }

    @Test
    void sparseAndDenseEditsMatchFullRebuildWithoutChangingPriorSnapshots() {
        var states = states();
        var section = mock(LevelChunkSection.class);
        when(section.getStates()).thenReturn(states);
        BlockState[] materials = {Blocks.STONE.defaultBlockState(), Blocks.DEEPSLATE.defaultBlockState(), Blocks.GLASS.defaultBlockState(), Blocks.IRON_BLOCK.defaultBlockState(), Blocks.AIR.defaultBlockState()};
        Random random = new Random(583);
        for (int layout = 0; layout < 3; layout++) {
            for (int i = 0; i < 4096; i++) states.set(i & 15, i >> 8, (i >> 4) & 15, layout == 0 ? materials[0] : layout == 1 && (i >> 8) % 3 == 0 || layout == 2 && i % 13 == 0 ? materials[2] : materials[0]);
            var snapshot = FrequencyMaterialSectionSnapshot.capture(section);
            for (int batch = 0; batch < 100; batch++) {
                var previous = snapshot;
                var previousGrid = previous.grid();
                var oldCell = previousGrid.cell(0, 0, 0);
                for (int axis : new int[]{1, 2, 4}) for (int quadrant = 0; quadrant < 4; quadrant++) previousGrid.localLayers(axis, quadrant);
                BitSet changes = new BitSet();
                int count = 1 + random.nextInt(40);
                for (int edit = 0; edit < count; edit++) {
                    int index = random.nextInt(4096);
                    changes.set(index);
                    states.set(index & 15, index >> 8, (index >> 4) & 15, materials[random.nextInt(materials.length)]);
                }

                snapshot = FrequencyMaterialSectionSnapshot.refresh(section, previous, changes);
                compare(FrequencyMaterialSectionSnapshot.capture(section), snapshot);
                assertEquals(oldCell, previousGrid.cell(0, 0, 0));
                if (changes.cardinality() <= FrequencyMaterialSectionSnapshot.MAX_INCREMENTAL_CHANGES) {
                    for (int i = 0; i < 4096; i++) assertEquals(!changes.get(i), snapshot.unchangedFrom(previous, i & 15, i >> 8, (i >> 4) & 15));
                }
            }
        }
    }

    @Test
    void unaffectedLayerQuadrantsRetainTheirPreparedRuns() {
        var states = states();
        var section = mock(LevelChunkSection.class);
        when(section.getStates()).thenReturn(states);
        for (int y = 0; y < 16; y++) for (int z = 0; z < 16; z++) for (int x = 8; x < 16; x++) states.set(x, y, z, Blocks.GLASS.defaultBlockState());
        var first = FrequencyMaterialSectionSnapshot.capture(section);
        var old = first.grid();
        var unchanged = old.localLayers(1, 0);
        var affected = old.localLayers(1, 3);
        assertNotNull(unchanged);
        assertNotNull(affected);
        states.set(15, 15, 15, Blocks.IRON_BLOCK.defaultBlockState());
        BitSet changes = new BitSet();
        changes.set(4095);
        var next = FrequencyMaterialSectionSnapshot.refresh(section, first, changes);
        var updated = next.grid();
        assertSame(unchanged, updated.localLayers(1, 0));
        assertNull(updated.localLayers(1, 3));
        assertSame(affected, old.localLayers(1, 3));
        assertEquals(FrequencyMaterialClassifier.GLASS, old.cell(15, 15, 15).material());
        compare(FrequencyMaterialSectionSnapshot.capture(section), next);
    }

    @Test
    void ruleReloadAndUnbuiltGridUseSafeFallback() {
        var states = states();
        var section = mock(LevelChunkSection.class);
        when(section.getStates()).thenReturn(states);
        var original = FrequencyMaterialSectionSnapshot.capture(section);
        states.set(1, 2, 3, Blocks.GLASS.defaultBlockState());
        BitSet changes = new BitSet();
        changes.set((2 << 8) | (3 << 4) | 1);
        var next = FrequencyMaterialSectionSnapshot.refresh(section, original, changes);
        compare(FrequencyMaterialSectionSnapshot.capture(section), next);
        assertTrue(next.unchangedFrom(original, 0, 0, 0));
        assertFalse(next.unchangedFrom(original, 1, 2, 3));
        FrequencyMaterialRules.replaceOverrides(List.of(FrequencyMaterialRules.block(ResourceLocation.parse("minecraft:stone"), 8.0)));
        var reloaded = FrequencyMaterialSectionSnapshot.refresh(section, next, changes);
        assertFalse(reloaded.unchangedFrom(next, 0, 0, 0));
        assertFalse(next.currentRules());
        compare(FrequencyMaterialSectionSnapshot.capture(section), reloaded);
    }
}
