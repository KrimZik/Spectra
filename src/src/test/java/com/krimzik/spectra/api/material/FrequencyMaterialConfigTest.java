package com.krimzik.spectra.api.material;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class FrequencyMaterialConfigTest {
    @Test
    void reflectionAndMultipathingLimitPropagationPaths() {
        assertEquals(4, FrequencyMaterialConfig.effectiveMaxPropagationPaths(true, 1, true, 4));
        assertEquals(8, FrequencyMaterialConfig.effectiveMaxPropagationPaths(true, 1, true, 8));
        assertEquals(1, FrequencyMaterialConfig.effectiveMaxPropagationPaths(true, 1, true, 1));
        assertEquals(1, FrequencyMaterialConfig.effectiveMaxPropagationPaths(false, 1, true, 4));
        assertEquals(1, FrequencyMaterialConfig.effectiveMaxPropagationPaths(true, 0, true, 4));
        assertEquals(1, FrequencyMaterialConfig.effectiveMaxPropagationPaths(true, 1, false, 4));
    }
}
