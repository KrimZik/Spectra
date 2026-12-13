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

    @Test
    void broadbandBreakpointsRespectCapturedProfilesAndFlatRegions() {
        ResourceLocation material = ResourceLocation.parse("test:band");
        var curve = new FrequencyMaterialFrequencyCurve(new double[]{100.0, 200.0, 400.0}, new double[]{1.0, 2.0, 1.0});
        try {
            FrequencyMaterialRules.replaceMaterials(List.of(), Map.of(material, new FrequencyMaterialRules.Properties(1.0, null, null, curve)));
            assertArrayEquals(new double[]{200.0}, FrequencyMaterialRules.frequencyBandBreakpoints(100.0, 400.0), 0.0);
            assertArrayEquals(new double[0], FrequencyMaterialRules.frequencyBandBreakpoints(110.0, 150.0), 0.0);
            assertNull(FrequencyMaterialRules.frequencyBandBreakpoints(0.0, 90.0));
            assertNull(FrequencyMaterialRules.frequencyBandBreakpoints(500.0, 600.0));
            var captured = FrequencyMaterialRules.captureFrequencyProfiles();
            FrequencyMaterialRules.replaceOverrides(List.of());
            assertNull(FrequencyMaterialRules.frequencyBandBreakpoints(100.0, 400.0));
            FrequencyMaterialRules.useCapturedFrequencyProfiles(captured);
            assertArrayEquals(new double[]{200.0}, FrequencyMaterialRules.frequencyBandBreakpoints(100.0, 400.0), 0.0);
        } finally {
            FrequencyMaterialRules.clearCapturedFrequencyProfiles();
            FrequencyMaterialRules.replaceOverrides(List.of());
        }
    }


    @Test
    void movingBandUsesScaledKnotsAndRestoresNestedScope() {
        var material = ResourceLocation.parse("test:moving");
        var curve = new FrequencyMaterialFrequencyCurve(new double[]{100, 200, 400}, new double[]{1, 3, 1});
        try {
            FrequencyMaterialRules.replaceMaterials(List.of(), Map.of(material, new FrequencyMaterialRules.Properties(1.0, null, null, curve)));
            try (var outer = FrequencyMaterialRules.beginMovingBand(50, 150)) {
                assertEquals(6.0, FrequencyMaterialRules.lossInMaterialFrame(material, 2.0, 100.0, 200.0), 0.0);
                assertArrayEquals(new double[]{100}, outer.breakpoints(), 0.0);
                try (var inner = FrequencyMaterialRules.beginMovingBand(100, 300)) {
                    assertEquals(2.0, FrequencyMaterialRules.lossInMaterialFrame(material, 2.0, 100.0, 50.0), 0.0);
                    assertArrayEquals(new double[]{200}, inner.breakpoints(), 0.0);
                }
                FrequencyMaterialRules.lossInMaterialFrame(material, 1.0, 100.0, 250.0);
                assertArrayEquals(new double[]{80, 100}, outer.breakpoints(), 0.0);
            }
            try (var flat = FrequencyMaterialRules.beginMovingBand(10, 20)) {
                FrequencyMaterialRules.lossInMaterialFrame(material, 1.0, 15.0, 30.0);
                assertNull(flat.breakpoints());
            }
        } finally {
            FrequencyMaterialRules.replaceOverrides(List.of());
        }
    }

}
