package com.krimzik.spectra.api;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class FrequencyStructureProviderLifecycleTest extends FrequencyEngineFixture {
    @Test
    void lazyRegistryClosesWithItsEngineAndCannotAffectReplacement() {
        var registry = engine.structureProviders();
        assertSame(registry, engine.structureProviders());
        var provider = registry.registerProvider("create");
        engine.shutdown();
        engine.shutdown();
        assertThrows(IllegalStateException.class, engine::structureProviders);
        assertThrows(IllegalStateException.class, () -> registry.registerProvider("other"));
        var replacement = new FrequencyEngine(level);
        try {
            var next = replacement.structureProviders();
            assertNotSame(registry, next);
            var nextProvider = next.registerProvider("create");
            provider.close();
            assertThrows(IllegalArgumentException.class, () -> next.registerProvider("create"));
            nextProvider.close();
        } finally {
            replacement.shutdown();
        }
    }
}