package com.krimzik.spectra.api.material;

import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class WaveAdaptiveTraversalTest {
    private static final double FREQUENCY = 915_000_000.0;

    private static FrequencyMaterialWorldSnapshot mixedSnapshot() {
        var snapshot = mock(FrequencyMaterialWorldSnapshot.class);
        var chunk = mock(FrequencyMaterialWorldSnapshot.Chunk.class);
        var section = mock(FrequencyMaterialSectionSnapshot.class);
        var palette = new FrequencyMaterialSectionSnapshot.Cell[]{
                new FrequencyMaterialSectionSnapshot.Cell(0.25, FrequencyMaterialClassifier.AIR, 0),
                new FrequencyMaterialSectionSnapshot.Cell(6.0, FrequencyMaterialClassifier.METAL, 0)
        };
        short[] voxels = new short[4096];
        short[] regions = new short[512];
        Arrays.fill(regions, (short) -2);
        for (int y = 0; y < 16; y++) {
            for (int z = 0; z < 16; z++) {
                for (int x = 0; x < 16; x++) {
                    voxels[(y << 8) | (z << 4) | x] = (short) (x < 8 ? 0 : (x + y + z) & 1);
                }
            }
        }
        for (int y = 0; y < 8; y++) {
            for (int z = 0; z < 8; z++) {
                for (int x = 0; x < 4; x++) {
                    regions[(y << 6) | (z << 3) | x] = 0x2000;
                }
            }
        }
        var grid = new FrequencyMaterialSectionSnapshot.MaterialGrid(voxels, palette, regions);
        when(snapshot.enabled()).thenReturn(true);
        when(snapshot.minY()).thenReturn(0);
        when(snapshot.maxY()).thenReturn(256);
        when(snapshot.chunk(0, 0)).thenReturn(chunk);
        when(snapshot.chunk(-1, -1)).thenReturn(chunk);
        when(chunk.loaded()).thenReturn(true);
        when(chunk.section(4)).thenReturn(section);
        when(section.sectionLoss()).thenReturn(Double.NaN);
        when(section.sectionProfileIndex()).thenReturn(-1);
        when(section.grid()).thenReturn(grid);
        return snapshot;
    }

    private static double loss(FrequencyMaterialWorldSnapshot snapshot, double[] p, boolean adaptive) {
        return FrequencyMaterialAttenuation.snapshotWaveLossDb(snapshot, p[0], p[1], p[2], p[3], p[4], p[5],
                Double.NaN, FrequencyMaterialRules.frequencyLossLookup(FREQUENCY), adaptive);
    }

    @Test
    void shortMixedPathsMatchRegionTraversal() {
        var snapshot = mixedSnapshot();
        Random random = new Random(51672L);
        for (int i = 0; i < 512; i++) {
            double offset = (i & 1) == 0 ? 0.0 : -16.0;
            double x = offset + 3.5 + random.nextDouble() * 8.0;
            double y = 67.5 + random.nextDouble() * 8.0;
            double z = offset + 3.5 + random.nextDouble() * 8.0;
            double[] p = {x, y, z, x + random.nextDouble() * 6.0 - 3.0,
                    y + random.nextDouble() * 6.0 - 3.0, z + random.nextDouble() * 6.0 - 3.0};
            double expected = loss(snapshot, p, false);
            assertTrue(Double.isFinite(expected), Arrays.toString(p));
            assertEquals(expected, loss(snapshot, p, true), 1.0e-9, Arrays.toString(p));
        }
    }

    @Test
    void shortPathBypassesRegionsButLongPathRetainsThem() {
        var snapshot = mixedSnapshot();
        double[] shortPath = {9.5, 66.5, 4.5, 13.5, 66.5, 4.5};
        double[] longPath = {0.5, 66.5, 4.5, 15.5, 66.5, 4.5};
        double shortExpected = loss(snapshot, shortPath, false);
        double longExpected = loss(snapshot, longPath, false);
        var stats = FrequencyMaterialAttenuation.beginTraversalStats();
        try {
            assertEquals(shortExpected, loss(snapshot, shortPath, true), 1.0e-12);
            assertTrue(stats.adaptiveRegionBypasses > 0);
            assertEquals(0L, stats.twoBlockChecks);
        } finally {
            FrequencyMaterialAttenuation.endTraversalStats();
        }
        stats = FrequencyMaterialAttenuation.beginTraversalStats();
        try {
            assertEquals(longExpected, loss(snapshot, longPath, true), 1.0e-12);
            assertEquals(0L, stats.adaptiveRegionBypasses);
            assertTrue(stats.twoBlockChecks > 0);
        } finally {
            FrequencyMaterialAttenuation.endTraversalStats();
        }
    }

    @Test
    void adaptivePathRejectsUnloadedOrUncapturedChunks() {
        var snapshot = mixedSnapshot();
        var unloaded = mock(FrequencyMaterialWorldSnapshot.Chunk.class);
        when(snapshot.chunk(1, 0)).thenReturn(unloaded);
        double[] p = {15.5, 66.5, 4.5, 17.5, 66.5, 4.5};
        assertTrue(Double.isNaN(loss(snapshot, p, true)));
        when(snapshot.chunk(1, 0)).thenThrow(new IllegalStateException("Material chunk was not captured"));
        assertTrue(Double.isNaN(loss(snapshot, p, true)));
    }

    @Test
    void adaptiveReflectionPreservesCombinedLoss() {
        var snapshot = mixedSnapshot();
        var lookup = FrequencyMaterialRules.frequencyLossLookup(FREQUENCY);
        double expected = FrequencyMaterialAttenuation.factorSnapshotWavePath(snapshot, 6.5, 66.5, 4.5, 9.5, 66.5, 8.5, 13.5, 66.5, 8.5, 5.0, 4.0, lookup);
        double actual = FrequencyMaterialAttenuation.factorSnapshotWavePath(snapshot, 6.5, 66.5, 4.5, 9.5, 66.5, 8.5, 13.5, 66.5, 8.5, 5.0, 4.0, lookup, true);
        assertEquals(expected, actual, 1.0e-12);
    }
}
