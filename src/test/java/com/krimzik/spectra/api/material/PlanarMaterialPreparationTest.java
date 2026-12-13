package com.krimzik.spectra.api.material;

import com.krimzik.spectra.propagation.WaveMedium;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

class PlanarMaterialPreparationTest {
    private static final double SPEED = 299792458.0;

    private static FrequencyMaterialSectionSnapshot.LayerRuns layers(boolean slab) {
        var materials = List.of(FrequencyMaterialClassifier.AIR, FrequencyMaterialClassifier.STONE, FrequencyMaterialClassifier.GLASS);
        var cells = new FrequencyMaterialSectionSnapshot.Cell[materials.size()];
        for (int i = 0; i < cells.length; i++) {
            var material = materials.get(i);
            cells[i] = new FrequencyMaterialSectionSnapshot.Cell(i == 0 ? 0.01 : i == 1 ? 3.0 : 0.4, material, FrequencyMaterialRules.materialProfileIndex(material));
        }

        short[] voxels = new short[4096];
        for (int i = 0; i < voxels.length; i++) {
            int x = i & 15;
            voxels[i] = (short) (slab ? x < 5 || x >= 9 ? 0 : 1 : x % 3);
        }

        return FrequencyMaterialSectionSnapshot.LayerRuns.create(voxels, cells);
    }

    @Test
    void reusedPreparationMatchesFreshPreparationAcrossSignalAndMaterialChanges() {
        var resolver = new MinecraftWaveMediumResolver(new WaveMedium(SPEED, 1, 0), List.of());
        var reused = new MinecraftCombinedWavePath.PlanarWorkspace();
        var random = new Random(88);
        try {
            for (int revision = 0; revision < 20; revision++) {
                var curve = revision % 2 == 0 ? null : new FrequencyMaterialFrequencyCurve(new double[]{1e6, 1e8, 1e10}, new double[]{0.1, 1.5, 3.0});
                FrequencyMaterialRules.replaceMaterials(List.of(), Map.of(FrequencyMaterialClassifier.AIR, new FrequencyMaterialRules.Properties(0.01, null, 1.0, null, 1.0), FrequencyMaterialClassifier.STONE, new FrequencyMaterialRules.Properties(3.0, null, 4.0 + revision, curve, 0.6), FrequencyMaterialClassifier.GLASS, new FrequencyMaterialRules.Properties(0.4, null, 2.0, curve, 0.8)));
                var layouts = new FrequencyMaterialSectionSnapshot.LayerRuns[]{layers(true), layers(false)};
                for (int i = 0; i < 500; i++) {
                    var layers = layouts[random.nextInt(layouts.length)];
                    double frequency = i % 4 == 0 ? 915e6 : 1e6 + random.nextInt(1000000000);
                    double speed = i % 5 == 0 ? SPEED * 0.8 : SPEED;
                    boolean transmission = random.nextBoolean(), refraction = random.nextBoolean();
                    var fresh = new MinecraftCombinedWavePath.PlanarWorkspace();
                    assertTrue(fresh.prepare(layers, resolver, frequency, speed, refraction, transmission));
                    assertTrue(reused.prepare(layers, resolver, frequency, speed, refraction, transmission));
                    for (int j = 0; j < 16; j++) {
                        assertEquals(Double.doubleToLongBits(fresh.lossAt(j)), Double.doubleToLongBits(reused.lossAt(j)));
                        if (refraction) assertEquals(Double.doubleToLongBits(fresh.speedAt(j)), Double.doubleToLongBits(reused.speedAt(j)));
                        if (transmission && j > 0 && layers.lower[j] == j) assertEquals(Double.doubleToLongBits(fresh.transmissionAt(j)), Double.doubleToLongBits(reused.transmissionAt(j)));
                    }
                }
            }
        } finally {
            FrequencyMaterialRules.replaceOverrides(List.of());
        }
    }
}
