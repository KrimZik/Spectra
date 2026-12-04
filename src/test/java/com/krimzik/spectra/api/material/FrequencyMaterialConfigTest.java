package com.krimzik.spectra.api.material;

import net.neoforged.neoforge.common.ModConfigSpec;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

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
        ModConfigSpec.ValueSpec paths = FrequencyMaterialConfig.SPEC.getSpec().get(List.of("waves", "multipathing", "maxPropagationPaths"));
        assertFalse(paths.test(1));
        assertTrue(paths.test(2));
        assertTrue(paths.test(8));
        assertFalse(paths.test(9));

        ModConfigSpec.ValueSpec bounces = FrequencyMaterialConfig.SPEC.getSpec().get(List.of("waves", "reflection", "maxReflectionBounces"));
        assertFalse(bounces.test(0));
        assertTrue(bounces.test(1));
        assertTrue(bounces.test(2));
        assertTrue(bounces.test(3));
        assertFalse(bounces.test(4));
    }
}
