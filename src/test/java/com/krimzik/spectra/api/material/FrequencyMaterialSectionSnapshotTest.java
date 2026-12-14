package com.krimzik.spectra.api.material;

import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class FrequencyMaterialSectionSnapshotTest {
    @AfterEach
    void cleanup() {
        FrequencyMaterialRules.replaceOverrides(List.of());
    }

    private static PalettedContainer<BlockState> states() {
        return new PalettedContainer<>(Block.BLOCK_STATE_REGISTRY, Blocks.AIR.defaultBlockState(), PalettedContainer.Strategy.SECTION_STATES);
    }

    @Test
    void uniformPaletteShortcutPreservesSnapshotAndReportsCapture() {
        var states = new PalettedContainer<>(Block.BLOCK_STATE_REGISTRY, Blocks.STONE.defaultBlockState(), PalettedContainer.Strategy.SECTION_STATES);
        var section = mock(LevelChunkSection.class);
        when(section.getStates()).thenReturn(states);
        FrequencyMaterialSectionSnapshot original;
        var profile = FrequencyMaterialCaptureProfile.begin();
        try (profile) {
            original = FrequencyMaterialSectionSnapshot.capture(section);
            assertEquals(1, profile.freshSnapshots);
            assertEquals(1, profile.uniformSnapshots);
            assertEquals(1, profile.classifiedStates);
        }
        assertNull(FrequencyMaterialCaptureProfile.current());
        assertEquals(3.0, original.sectionLoss(), 0.0);
        assertEquals(FrequencyMaterialClassifier.STONE, original.sectionMaterial());
        states.set(7, 8, 9, Blocks.GLASS.defaultBlockState());
        var mixedProfile = FrequencyMaterialCaptureProfile.begin();
        try (mixedProfile) {
            var mixed = FrequencyMaterialSectionSnapshot.capture(section);
            assertEquals(0, mixedProfile.uniformSnapshots);
            assertEquals(2, mixedProfile.classifiedStates);
            assertTrue(Double.isNaN(mixed.sectionLoss()));
            assertEquals(0.4, mixed.cell(7, 8, 9).lossDbPerMeter(), 0.0);
        }
        states.set(7, 8, 9, Blocks.STONE.defaultBlockState());
        var restored = FrequencyMaterialSectionSnapshot.capture(section);
        assertEquals(3.0, restored.sectionLoss(), 0.0);
        assertEquals(FrequencyMaterialClassifier.STONE, restored.sectionMaterial());
        for (int y = 0; y < 16; y++) {
            for (int z = 0; z < 16; z++) {
                for (int x = 0; x < 16; x++) {
                    assertEquals(original.cell(x, y, z), restored.cell(x, y, z));
                }
            }
        }
        assertNull(FrequencyMaterialCaptureProfile.current());
    }

    @Test
    void uniformGridAndIncrementalRefreshPreserveCapturedCells() throws Exception {
        var states = new PalettedContainer<>(Block.BLOCK_STATE_REGISTRY, Blocks.STONE.defaultBlockState(), PalettedContainer.Strategy.SECTION_STATES);
        var section = mock(LevelChunkSection.class);
        when(section.getStates()).thenReturn(states);
        var original = FrequencyMaterialSectionSnapshot.capture(section);
        var grid = CompletableFuture.supplyAsync(original::grid).get();
        for (int i = 0; i < 4096; i++) {
            int x = i & 15, y = i >> 8, z = (i >> 4) & 15;
            assertEquals(original.cell(x, y, z), grid.cell(x, y, z));
            assertEquals(0x2000, grid.region(x, y, z));
        }
        states.set(4, 5, 6, Blocks.GLASS.defaultBlockState());
        var changed = new java.util.BitSet(4096);
        changed.set((5 << 8) | (6 << 4) | 4);
        var refreshed = FrequencyMaterialSectionSnapshot.refresh(section, original, changed);
        var updated = CompletableFuture.supplyAsync(refreshed::grid).get();
        assertEquals(FrequencyMaterialClassifier.GLASS, updated.cell(4, 5, 6).material());
        assertEquals(FrequencyMaterialClassifier.STONE, grid.cell(4, 5, 6).material());
        assertEquals(FrequencyMaterialClassifier.STONE, updated.cell(4, 5, 7).material());
    }

    @Test
    void sourceChangesDoNotModifyExistingSnapshot() {
        PalettedContainer<BlockState> states = states();
        states.set(1, 2, 3, Blocks.STONE.defaultBlockState());

        LevelChunkSection section = mock(LevelChunkSection.class);
        when(section.getStates()).thenReturn(states);

        FrequencyMaterialSectionSnapshot original = FrequencyMaterialSectionSnapshot.capture(section);

        assertEquals(3.0, original.cell(1, 2, 3).lossDbPerMeter(), 0.0);
        assertEquals(FrequencyMaterialClassifier.STONE, original.cell(1, 2, 3).material());

        states.set(1, 2, 3, Blocks.GLASS.defaultBlockState());

        assertEquals(3.0, original.cell(1, 2, 3).lossDbPerMeter(), 0.0);
        assertEquals(FrequencyMaterialClassifier.STONE, original.cell(1, 2, 3).material());

        FrequencyMaterialSectionSnapshot updated = FrequencyMaterialSectionSnapshot.capture(section);

        assertEquals(0.4, updated.cell(1, 2, 3).lossDbPerMeter(), 0.0);
        assertEquals(FrequencyMaterialClassifier.GLASS, updated.cell(1, 2, 3).material());
    }

    @Test
    void materialRuleChangesInvalidateSnapshotRevision() {
        LevelChunkSection section = mock(LevelChunkSection.class);
        when(section.getStates()).thenReturn(states());

        FrequencyMaterialSectionSnapshot original = FrequencyMaterialSectionSnapshot.capture(section);

        assertTrue(original.currentRules());
        assertEquals(0.0, original.cell(0, 0, 0).lossDbPerMeter(), 0.0);

        FrequencyMaterialRules.replaceMaterials(List.of(), java.util.Map.of(FrequencyMaterialClassifier.AIR, new FrequencyMaterialRules.Properties(0.75, null, null)));

        assertFalse(original.currentRules());
        assertEquals(0.0, original.cell(0, 0, 0).lossDbPerMeter(), 0.0);

        FrequencyMaterialSectionSnapshot updated = FrequencyMaterialSectionSnapshot.capture(section);

        assertTrue(updated.currentRules());
        assertEquals(0.75, updated.cell(0, 0, 0).lossDbPerMeter(), 0.0);
    }

    @Test
    void snapshotCanBeReadFromWorkerThread() throws Exception {
        PalettedContainer<BlockState> states = states();
        states.set(4, 5, 6, Blocks.IRON_BLOCK.defaultBlockState());

        LevelChunkSection section = mock(LevelChunkSection.class);
        when(section.getStates()).thenReturn(states);

        FrequencyMaterialSectionSnapshot snapshot = FrequencyMaterialSectionSnapshot.capture(section);

        var result = CompletableFuture.supplyAsync(() -> snapshot.cell(4, 5, 6));

        assertEquals(6.0, result.get().lossDbPerMeter(), 0.0);
        assertEquals(FrequencyMaterialClassifier.METAL, result.get().material());
    }

    @Test
    void compiledRegionsMatchOriginalMaterialUniformity() {
        PalettedContainer<BlockState> states = states();

        for (int y = 0; y < 16; y++) {
            for (int z = 0; z < 16; z++) {
                for (int x = 0; x < 16; x++) {
                    BlockState state = Blocks.AIR.defaultBlockState();

                    if (x < 8) {
                        state = Blocks.STONE.defaultBlockState();
                    }

                    if (x < 4 && z < 4) {
                        state = Blocks.IRON_BLOCK.defaultBlockState();
                    }

                    if (x < 2 && z < 2) {
                        state = Blocks.GLASS.defaultBlockState();
                    }

                    states.set(x, y, z, state);
                }
            }
        }

        states.set(0, 0, 0, Blocks.DIRT.defaultBlockState());

        LevelChunkSection section = mock(LevelChunkSection.class);
        when(section.getStates()).thenReturn(states);

        FrequencyMaterialSectionSnapshot snapshot = FrequencyMaterialSectionSnapshot.capture(section);
        FrequencyMaterialSectionSnapshot.Cell[] expected = new FrequencyMaterialSectionSnapshot.Cell[4096];

        for (int y = 0; y < 16; y++) {
            for (int z = 0; z < 16; z++) {
                for (int x = 0; x < 16; x++) {
                    expected[(y << 8) | (z << 4) | x] = snapshot.cell(x, y, z);
                }
            }
        }

        FrequencyMaterialSectionSnapshot.MaterialGrid grid = snapshot.grid();

        for (int y = 0; y < 16; y++) {
            for (int z = 0; z < 16; z++) {
                for (int x = 0; x < 16; x++) {
                    int index = (y << 8) | (z << 4) | x;
                    int expectedShift = -1;

                    for (int shift = 3; shift >= 1; shift--) {
                        int size = 1 << shift;
                        int baseX = x & ~(size - 1);
                        int baseY = y & ~(size - 1);
                        int baseZ = z & ~(size - 1);

                        boolean uniform = true;

                        for (int yy = baseY; yy < baseY + size && uniform; yy++) {
                            for (int zz = baseZ; zz < baseZ + size && uniform; zz++) {
                                for (int xx = baseX; xx < baseX + size; xx++) {
                                    int other = (yy << 8) | (zz << 4) | xx;

                                    if (!expected[index].equals(expected[other])) {
                                        uniform = false;
                                        break;
                                    }
                                }
                            }
                        }

                        if (uniform) {
                            expectedShift = shift;
                            break;
                        }
                    }

                    int packed = grid.region(x, y, z);
                    int actualShift = packed < 0 ? -1 : 1 + (packed >>> 12);

                    assertEquals(expectedShift, actualShift);

                    if (packed >= 0) {
                        assertEquals(expected[index], grid.paletteCell(packed & 0x0FFF));
                    }
                }
            }
        }
    }
}