package com.krimzik.spectra.api.material;

import com.krimzik.spectra.api.FrequencyEnvironmentalNoise;
import net.neoforged.neoforge.common.ModConfigSpec;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

class FrequencyMaterialConfigTest {
    @Test
    void reflectionAndMultipathingLimitPropagationPaths() {
        assertEquals(4, FrequencyMaterialConfig.effectiveMaxPropagationPaths(true, 1, true, 4));
        assertEquals(8, FrequencyMaterialConfig.effectiveMaxPropagationPaths(true, 1, true, 8));
        assertEquals(2, FrequencyMaterialConfig.effectiveMaxPropagationPaths(true, 1, true, 2));
        assertEquals(1, FrequencyMaterialConfig.effectiveMaxPropagationPaths(false, 1, true, 4));
        assertEquals(1, FrequencyMaterialConfig.effectiveMaxPropagationPaths(true, 1, false, 4));
    }

    @Test
    void enabledPropagationLimitsExcludeDisabledValues() {
        ModConfigSpec.ValueSpec paths = FrequencyMaterialConfig.SPEC.getSpec().get(List.of("multipathing", "maxPropagationPaths"));
        assertEquals(4, paths.getDefault());
        assertFalse(paths.test(1));
        assertTrue(paths.test(2));
        assertTrue(paths.test(8));
        assertFalse(paths.test(9));

        ModConfigSpec.ValueSpec bounces = FrequencyMaterialConfig.SPEC.getSpec().get(List.of("reflection", "maxReflectionBounces"));
        assertEquals(1, bounces.getDefault());
        assertFalse(bounces.test(0));
        assertTrue(bounces.test(1));
        assertTrue(bounces.test(2));
        assertTrue(bounces.test(3));
        assertFalse(bounces.test(4));
    }

    @Test
    void refractionAndNoiseHaveDedicatedGroups() {
        ModConfigSpec.ValueSpec refraction = FrequencyMaterialConfig.SPEC.getSpec().get(List.of("refraction", "refractionEnabled"));
        assertNotNull(refraction);
        assertTrue(refraction.test(true));
        assertTrue(refraction.test(false));
        assertNull(FrequencyMaterialConfig.SPEC.getSpec().get(List.of("waves")));
        ModConfigSpec.ValueSpec diffraction = FrequencyMaterialConfig.SPEC.getSpec().get(List.of("diffraction", "diffractionEnabled"));
        assertNotNull(diffraction);
        assertTrue(diffraction.test(true));
        assertTrue(diffraction.test(false));
        assertEquals(true, diffraction.getDefault());
        ModConfigSpec.ValueSpec edges = FrequencyMaterialConfig.SPEC.getSpec().get(List.of("diffraction", "maxDiffractionEdges"));
        assertNotNull(edges);
        assertEquals(2, edges.getDefault());
        assertFalse(edges.test(0));
        assertTrue(edges.test(1));
        assertTrue(edges.test(2));
        assertFalse(edges.test(3));
        assertNull(FrequencyMaterialConfig.SPEC.getSpec().get(List.of("refractionEnabled")));

        ModConfigSpec.ValueSpec noise = FrequencyMaterialConfig.SPEC.getSpec().get(List.of("reception", "environmentalNoise"));
        assertNotNull(noise);
        assertEquals(FrequencyEnvironmentalNoise.NORMAL, noise.getDefault());
        for (var preset : FrequencyEnvironmentalNoise.values()) assertTrue(noise.test(preset));
        assertFalse(noise.test("INVALID_PRESET"));
        assertEquals(Math.min(6, Math.max(1, Runtime.getRuntime().availableProcessors())), FrequencyMaterialConfig.workerThreads());
    }
}