package com.krimzik.spectra.api.material;

import com.krimzik.spectra.math.WavePathGeometry;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class WaveLosslessSnapshotTest {
    @Test
    void provenReflectionsMatchSnapshotTraversalAtAllSixFaces() {
        var snapshot = mock(FrequencyMaterialWorldSnapshot.class);
        var chunk = mock(FrequencyMaterialWorldSnapshot.Chunk.class);
        var section = mock(FrequencyMaterialSectionSnapshot.class);
        when(snapshot.enabled()).thenReturn(true);
        when(snapshot.minY()).thenReturn(0);
        when(snapshot.maxY()).thenReturn(256);
        when(snapshot.chunk(anyInt(), anyInt())).thenAnswer(invocation -> {
            if ((int) invocation.getArgument(0) == 0 && (int) invocation.getArgument(1) == 0) return chunk;
            throw new IllegalStateException("Not captured");
        });
        when(chunk.loaded()).thenReturn(true);
        when(chunk.section(4)).thenReturn(section);
        when(section.sectionLoss()).thenReturn(Double.NaN);
        when(section.sectionProfileIndex()).thenReturn(-1);
        short[] voxels = new short[4096], regions = new short[512];
        Arrays.fill(voxels, (short) 1);
        Arrays.fill(regions, (short) -1);
        for (int x = 4; x < 12; x++) for (int y = 4; y < 12; y++) for (int z = 4; z < 12; z++) {
            voxels[(y << 8) | (z << 4) | x] = 0;
        }
        var palette = new FrequencyMaterialSectionSnapshot.Cell[]{new FrequencyMaterialSectionSnapshot.Cell(0.0, FrequencyMaterialClassifier.AIR, 0), new FrequencyMaterialSectionSnapshot.Cell(6.0, FrequencyMaterialClassifier.METAL, 0)};
        var lookup = FrequencyMaterialRules.frequencyLossLookup(915e6);
        var random = new Random(983);
        for (boolean skipRegions : new boolean[]{false, true}) {
            for (int y = 0; y < 8; y++) for (int z = 0; z < 8; z++) for (int x = 0; x < 8; x++) {
                regions[(y << 6) | (z << 3) | x] = skipRegions ? (short) -1 : voxels[((y * 2) << 8) | ((z * 2) << 4) | (x * 2)];
            }
            var grid = new FrequencyMaterialSectionSnapshot.MaterialGrid(voxels, palette, regions);
            when(section.grid()).thenReturn(grid);
            when(section.cell(anyInt(), anyInt(), anyInt())).thenAnswer(invocation -> grid.cell(invocation.getArgument(0), invocation.getArgument(1), invocation.getArgument(2)));
            var region = WavePathMaterialBatchDiagnostic.reflectionRegion(snapshot, new WavePathGeometry.Point[]{p(5.5, 69.5, 5.5)}, new WavePathGeometry.Point[]{p(10.5, 74.5, 10.5)});
            assertNotNull(region);
            int accepted = 0;
            for (int axis = 0; axis < 3; axis++) for (int side = 0; side < 2; side++) {
                for (int i = 0; i < 1000; i++) {
                    var a = p(5 + 6 * random.nextDouble(), 69 + 6 * random.nextDouble(), 5 + 6 * random.nextDouble());
                    var b = p(5 + 6 * random.nextDouble(), 69 + 6 * random.nextDouble(), 5 + 6 * random.nextDouble());
                    double x = axis == 0 ? (side == 0 ? 4 : 12) : 4.1 + 7.8 * random.nextDouble();
                    double y = axis == 1 ? (side == 0 ? 68 : 76) : 68.1 + 7.8 * random.nextDouble();
                    double z = axis == 2 ? (side == 0 ? 4 : 12) : 4.1 + 7.8 * random.nextDouble();
                    if (!region.containsReflection(a, x, y, z, b)) continue;
                    accepted++;
                    double factor = FrequencyMaterialAttenuation.factorSnapshotWavePath(snapshot, a.x(), a.y(), a.z(), x, y, z, b.x(), b.y(), b.z(), lookup);
                    assertEquals(1.0, factor, 0.0);
                    var bounce = p(x, y, z);
                    assertTrue(region.containsSegment(a, bounce));
                    var accelerated = new SnapshotWaveTransmission(snapshot, 915e6, region);
                    var reference = new SnapshotWaveTransmission(snapshot, 915e6, null);
                    assertEquals(reference.factor(a, bounce, a.distanceTo(bounce)), accelerated.factor(a, bounce, a.distanceTo(bounce)), 0.0);
                    assertEquals(reference.factor(bounce, b, bounce.distanceTo(b)), accelerated.factor(bounce, b, bounce.distanceTo(b)), 0.0);
                }
            }
            assertTrue(accepted > 3000, "Proof never accelerates enough valid wall reflections: " + accepted);
        }
    }

    private static WavePathGeometry.Point p(double x, double y, double z) {
        return new WavePathGeometry.Point(x, y, z);
    }
}
