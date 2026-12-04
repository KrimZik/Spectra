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

    @Test
    void reflectionLossKeysMatchOnlyEquivalentCapturedLossProfiles() {
        ResourceLocation material = ResourceLocation.parse("test:sample");
        var flat = new FrequencyMaterialFrequencyCurve(new double[]{100, 1000}, new double[]{2, 2});
        var changing = new FrequencyMaterialFrequencyCurve(new double[]{100, 1000}, new double[]{2, 4});
        try {
            FrequencyMaterialRules.replaceMaterials(List.of(), Map.of(material, new FrequencyMaterialRules.Properties(1.0, null, null, flat)));
            Object low = FrequencyMaterialRules.reflectionLossKey(100, true);
            assertEquals(low, FrequencyMaterialRules.reflectionLossKey(1000, true));
            assertEquals(low.hashCode(), FrequencyMaterialRules.reflectionLossKey(500, true).hashCode());
            var captured = FrequencyMaterialRules.captureFrequencyProfiles();
            FrequencyMaterialRules.replaceMaterials(List.of(), Map.of(material, new FrequencyMaterialRules.Properties(1.0, null, null, changing)));
            assertNotEquals(FrequencyMaterialRules.reflectionLossKey(100, true), FrequencyMaterialRules.reflectionLossKey(1000, true));
            assertNotEquals(low, FrequencyMaterialRules.reflectionLossKey(100, true));
            assertEquals(FrequencyMaterialRules.reflectionLossKey(100, false), FrequencyMaterialRules.reflectionLossKey(1000, false));
            FrequencyMaterialRules.useCapturedFrequencyProfiles(captured);
            assertEquals(low, FrequencyMaterialRules.reflectionLossKey(1000, true));
        } finally {
            FrequencyMaterialRules.clearCapturedFrequencyProfiles();
            FrequencyMaterialRules.replaceOverrides(List.of());
        }
    }
}
