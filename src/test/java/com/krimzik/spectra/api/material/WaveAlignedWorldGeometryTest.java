package com.krimzik.spectra.api.material;

import com.krimzik.spectra.api.material.WaveMaterialGeometryCache.Bounds;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class WaveAlignedWorldGeometryTest {
    private static List<WaveMaterialGeometry.CellGrid> capture(List<Bounds> tiles, WaveMaterialGeometry.MaterialReader reader) {
        return tiles.stream().map(tile -> WaveMaterialGeometry.captureGrid(reader, tile)).toList();
    }

    private static void compare(Bounds bounds, WaveMaterialGeometry.MaterialReader reader) {
        var original = capture(bounds.tiles(), reader);
        var aligned = capture(bounds.alignedTiles(), reader);
        var expected = WaveMaterialGeometry.mergeTiles(original, bounds, 0);
        var actual = WaveMaterialGeometry.mergeAligned(aligned, bounds, 0);
        assertEquals(expected, actual);
        assertEquals(WaveMaterialGeometry.diffractionEdges(original), WaveMaterialGeometry.indexedEdges(aligned, bounds));
    }

    @Test
    void rotatingReceiverPreservesSurfaceAndEdgeOrder() {
        for (int i = 0; i < 3; i++) {
            var bounds = new Bounds(287 + i, 63, -605, 478, 69, -445 + i);
            compare(bounds, (x, y, z) -> y == 65 && Math.floorMod(x * 13 + z * 7, 5) == 0 ? FrequencyMaterialClassifier.STONE : FrequencyMaterialClassifier.AIR);
        }
    }

    @Test
    void sparseAndMissingMaterialsPreserveTileSeams() {
        var bounds = new Bounds(-62, -31, -62, 0, 31, 0);
        compare(bounds, (x, y, z) -> x == -31 && y == 0 && z == -31 ? FrequencyMaterialClassifier.METAL : FrequencyMaterialClassifier.AIR);
        compare(bounds, (x, y, z) -> x == -31 ? null : (y * 17 + x * 19 + z * 7) % 7 == 0 ? FrequencyMaterialClassifier.METAL : FrequencyMaterialClassifier.AIR);
    }

    @Test
    void singleLayerCapturesIncludeBothEnds() {
        compare(new Bounds(-255, 0, 0, 0, 0, 255), (x, y, z) -> (x & 1) == 0 ? FrequencyMaterialClassifier.AIR : FrequencyMaterialClassifier.STONE);
    }
}
