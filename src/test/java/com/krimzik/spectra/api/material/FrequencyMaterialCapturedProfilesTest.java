package com.krimzik.spectra.api.material;

import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class FrequencyMaterialCapturedProfilesTest {
    @Test
    void workerUsesCapturedProfilesEvenAfterDatapackRulesChange() {
        ResourceLocation material = ResourceLocation.parse("test:sample");
        double[] frequencies = {100.0, 1_000.0};
        var before = new FrequencyMaterialFrequencyCurve(frequencies, new double[]{2.0, 2.0});
        var after = new FrequencyMaterialFrequencyCurve(frequencies, new double[]{4.0, 4.0});

        try {
            FrequencyMaterialRules.replaceMaterials(List.of(), Map.of(material, new FrequencyMaterialRules.Properties(1.0, null, null, before)));
            FrequencyMaterialRules.FrequencyProfileSnapshot captured = FrequencyMaterialRules.captureFrequencyProfiles();
            int index = FrequencyMaterialRules.materialProfileIndex(material);
            assertTrue(index > 0);

            FrequencyMaterialRules.replaceMaterials(List.of(), Map.of(material, new FrequencyMaterialRules.Properties(1.0, null, null, after)));

            FrequencyMaterialRules.useCapturedFrequencyProfiles(captured);
            assertTrue(FrequencyMaterialRules.hasFrequencyProfiles());
            assertEquals(6.0, FrequencyMaterialRules.frequencyLossLookup(500.0).loss(index, 3.0), 1.0e-12);
            FrequencyMaterialRules.clearCapturedFrequencyProfiles();

            assertEquals(12.0, FrequencyMaterialRules.frequencyLossLookup(500.0).loss(index, 3.0), 1.0e-12);
        } finally {
            FrequencyMaterialRules.clearCapturedFrequencyProfiles();
            FrequencyMaterialRules.replaceOverrides(List.of());
        }
    }
}