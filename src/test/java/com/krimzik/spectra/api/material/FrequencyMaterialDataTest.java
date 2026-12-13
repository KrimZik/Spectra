package com.krimzik.spectra.api.material;

import com.krimzik.spectra.propagation.WaveMedium;
import com.google.gson.JsonParser;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.util.profiling.ProfilerFiller;
import net.minecraft.world.level.block.Blocks;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

class FrequencyMaterialDataTest {
    private final FrequencyMaterialData listener = new FrequencyMaterialData();
    private final ResourceManager resources = mock(ResourceManager.class);
    private final ProfilerFiller profiler = mock(ProfilerFiller.class);

    @AfterEach
    void cleanup() {
        FrequencyMaterialRules.replaceOverrides(List.of());
    }

    @Test
    void reloadReplacesPreviousRules() {
        listener.apply(
                Map.of(
                        ResourceLocation.parse("spectra:first"),
                        JsonParser.parseString("""
                                {"block":"minecraft:stone","db_loss":9.0}
                                """)
                ),
                resources,
                profiler
        );

        assertEquals(9.0, FrequencyMaterialRules.decibelsPerMeter(Blocks.STONE.defaultBlockState()), 0.0);

        listener.apply(
                Map.of(
                        ResourceLocation.parse("spectra:second"),
                        JsonParser.parseString("""
                                {"block":"minecraft:glass","db_loss":2.0}
                                """)
                ),
                resources,
                profiler
        );

        assertEquals(3.0, FrequencyMaterialRules.decibelsPerMeter(Blocks.STONE.defaultBlockState()), 0.0);
        assertEquals(2.0, FrequencyMaterialRules.decibelsPerMeter(Blocks.GLASS.defaultBlockState()), 0.0);
    }

    @Test
    void emptyReloadClearsOldRules() {
        listener.apply(
                Map.of(
                        ResourceLocation.parse("spectra:override"),
                        JsonParser.parseString("""
                                {"block":"minecraft:stone","db_loss":9.0}
                                """)
                ),
                resources,
                profiler
        );

        listener.apply(Map.of(), resources, profiler);

        assertEquals(3.0, FrequencyMaterialRules.decibelsPerMeter(Blocks.STONE.defaultBlockState()), 0.0);
    }

    @Test
    void invalidReloadDoesNotReplaceExistingRules() {
        listener.apply(
                Map.of(
                        ResourceLocation.parse("spectra:valid"),
                        JsonParser.parseString("""
                                {"block":"minecraft:stone","db_loss":9.0}
                                """)
                ),
                resources,
                profiler
        );

        assertThrows(IllegalArgumentException.class, () ->
                listener.apply(
                        Map.of(
                                ResourceLocation.parse("spectra:invalid"),
                                JsonParser.parseString("""
                                        {
                                          "block":"minecraft:stone",
                                          "tag":"minecraft:stone",
                                          "db_loss":5.0
                                        }
                                        """)
                        ),
                        resources,
                        profiler
                )
        );

        assertEquals(9.0, FrequencyMaterialRules.decibelsPerMeter(Blocks.STONE.defaultBlockState()), 0.0);
    }

    @Test
    void customMaterialPropertiesAreSharedAcrossBlocks() {
        listener.apply(
                Map.of(
                        ResourceLocation.parse("spectra:rubber_definition"),
                        JsonParser.parseString("""
                            {
                              "material": "mymod:rubber",
                              "db_loss": 2.5,
                              "speed_mps": 1200.0,
                              "impedance": 2.0
                            }
                            """),
                        ResourceLocation.parse("spectra:rubber_stone"),
                        JsonParser.parseString("""
                            {
                              "block": "minecraft:stone",
                              "material": "mymod:rubber"
                            }
                            """),
                        ResourceLocation.parse("spectra:rubber_glass"),
                        JsonParser.parseString("""
                            {
                              "block": "minecraft:glass",
                              "material": "mymod:rubber"
                            }
                            """)
                ),
                resources,
                profiler
        );

        ResourceLocation rubber = ResourceLocation.parse("mymod:rubber");

        assertEquals(rubber, FrequencyMaterialClassifier.classify(Blocks.STONE.defaultBlockState()));
        assertEquals(rubber, FrequencyMaterialClassifier.classify(Blocks.GLASS.defaultBlockState()));

        assertEquals(2.5, FrequencyMaterialRules.decibelsPerMeter(Blocks.STONE.defaultBlockState()));
        assertEquals(2.5, FrequencyMaterialRules.decibelsPerMeter(Blocks.GLASS.defaultBlockState()));

        var resolver = new MinecraftWaveMediumResolver(new WaveMedium(300.0, 1.0, 0.5), List.of());

        WaveMedium medium = resolver.resolve(Blocks.STONE.defaultBlockState(), 100.0);

        assertEquals(1200.0, medium.speedMetersPerSecond());
        assertEquals(2.0, medium.impedance());
        assertEquals(2.5, medium.lossDbPerMeter());
    }

    @Test
    void missingMaterialPropertiesUseDefaults() {
        listener.apply(
                Map.of(
                        ResourceLocation.parse("spectra:unknown_material"),
                        JsonParser.parseString("""
                            {
                              "block": "minecraft:glass",
                              "material": "mymod:unknown"
                            }
                            """)
                ),
                resources,
                profiler
        );

        assertEquals(ResourceLocation.parse("mymod:unknown"), FrequencyMaterialClassifier.classify(Blocks.GLASS.defaultBlockState()));

        assertEquals(0.5, FrequencyMaterialRules.decibelsPerMeter(Blocks.GLASS.defaultBlockState()));

        WaveMedium fallback = new WaveMedium(300.0, 1.0, 0.75);
        var resolver = new MinecraftWaveMediumResolver(fallback, List.of());

        assertSame(fallback, resolver.resolve(Blocks.GLASS.defaultBlockState(), 100.0));
    }

    @Test
    void explicitAttenuationOverridesCustomMaterialDefault() {
        listener.apply(
                Map.of(
                        ResourceLocation.parse("spectra:rubber"),
                        JsonParser.parseString("""
                            {
                              "block": "minecraft:stone",
                              "material": "mymod:rubber",
                              "db_loss": 2.5
                            }
                            """),
                        ResourceLocation.parse("spectra:stone_override"),
                        JsonParser.parseString("""
                            {
                              "block": "minecraft:stone",
                              "db_loss": 9.0
                            }
                            """)
                ),
                resources,
                profiler
        );

        assertEquals(ResourceLocation.parse("mymod:rubber"), FrequencyMaterialClassifier.classify(Blocks.STONE.defaultBlockState()));

        assertEquals(9.0, FrequencyMaterialRules.decibelsPerMeter(Blocks.STONE.defaultBlockState()));
    }

    @Test
    void conflictingMaterialDefinitionsDoNotReplaceActiveRules() {
        listener.apply(
                Map.of(
                        ResourceLocation.parse("spectra:valid"),
                        JsonParser.parseString("""
                            {
                              "block": "minecraft:stone",
                              "db_loss": 7.0
                            }
                            """)
                ),
                resources,
                profiler
        );

        assertThrows(IllegalArgumentException.class, () ->
                listener.apply(
                        Map.of(
                                ResourceLocation.parse("spectra:first"),
                                JsonParser.parseString("""
                                    {
                                      "material": "mymod:rubber",
                                      "db_loss": 2.5
                                    }
                                    """),
                                ResourceLocation.parse("spectra:second"),
                                JsonParser.parseString("""
                                    {
                                      "material": "mymod:rubber",
                                      "db_loss": 4.0
                                    }
                                    """)
                        ),
                        resources,
                        profiler
                )
        );

        assertEquals(7.0, FrequencyMaterialRules.decibelsPerMeter(Blocks.STONE.defaultBlockState()));
    }

    @Test
    void frequencyScalingPreservesBaseMaterialLoss() {
        listener.apply(
                Map.of(
                        ResourceLocation.parse("spectra:stone"),
                        JsonParser.parseString("""
                            {
                              "material": "spectra:stone",
                              "frequency_scaling": [
                                {"hz": 100000000, "multiplier": 0.5},
                                {"hz": 1000000000, "multiplier": 1.0},
                                {"hz": 10000000000, "multiplier": 2.0}
                              ]
                            }
                            """)
                ),
                resources,
                profiler
        );

        var properties = FrequencyMaterialRules.properties(FrequencyMaterialClassifier.STONE);
        assertNotNull(properties);
        assertNotNull(properties.frequencyScaling());

        var curve = properties.frequencyScaling();

        assertEquals(0.5, curve.multiplier(100_000_000.0), 1.0e-12);
        assertEquals(1.0, curve.multiplier(1_000_000_000.0), 1.0e-12);
        assertEquals(2.0, curve.multiplier(10_000_000_000.0), 1.0e-12);

        assertEquals(0.75, curve.multiplier(Math.sqrt(100_000_000.0 * 1_000_000_000.0)), 1.0e-12);

        assertEquals(0.5, curve.multiplier(1_000_000.0), 1.0e-12);
        assertEquals(2.0, curve.multiplier(100_000_000_000.0), 1.0e-12);

        assertEquals(3.0, FrequencyMaterialRules.decibelsPerMeter(Blocks.STONE.defaultBlockState()), 0.0);

        listener.apply(Map.of(), resources, profiler);

        assertNull(FrequencyMaterialRules.properties(FrequencyMaterialClassifier.STONE));
    }

    @Test
    void invalidFrequencyScalingDoesNotReplaceMaterialRules() {
        listener.apply(
                Map.of(
                        ResourceLocation.parse("spectra:valid"),
                        JsonParser.parseString("""
                            {
                              "material": "spectra:stone",
                              "frequency_scaling": [
                                {"hz": 100000000, "multiplier": 0.5},
                                {"hz": 1000000000, "multiplier": 1.0}
                              ]
                            }
                            """)
                ),
                resources,
                profiler
        );

        assertThrows(IllegalArgumentException.class, () ->
                listener.apply(
                        Map.of(
                                ResourceLocation.parse("spectra:invalid"),
                                JsonParser.parseString("""
                                    {
                                      "material": "spectra:stone",
                                      "frequency_scaling": [
                                        {"hz": 1000000000, "multiplier": 1.0},
                                        {"hz": 100000000, "multiplier": 0.5}
                                      ]
                                    }
                                    """)
                        ),
                        resources,
                        profiler
                )
        );

        var properties = FrequencyMaterialRules.properties(FrequencyMaterialClassifier.STONE);

        assertNotNull(properties);
        assertNotNull(properties.frequencyScaling());
        assertEquals(1.0, properties.frequencyScaling().multiplier(1_000_000_000.0), 1.0e-12);
    }

    @Test
    void bundledMaterialDefinitionsPreserveExistingBalance() throws Exception {
        String[] names = {"air", "water", "wool", "foliage", "logs", "wood", "glass", "stone", "metal", "generic"};
        double[] speed = {1.0, 0.2, 0.9, 0.9, 0.65, 0.7, 0.45, 0.5, 1.0, 1.0};
        double[] loss = {0.0, 0.5, 4.0, 0.2, 1.5, 1.0, 0.4, 3.0, 6.0, 0.5};
        double[] impedance = {1.0, 1.0, 1.0, 1.0, 1.0, 1.0, 1.0, 3.0, 6.0, 1.0};
        var definitions = new HashMap<ResourceLocation, com.google.gson.JsonElement>();
        for (String name : names) {
            try (var input = getClass().getResourceAsStream("/data/spectra/spectra/materials/" + name + ".json")) {
                assertNotNull(input, name);
                definitions.put(ResourceLocation.parse("spectra:" + name), JsonParser.parseReader(new InputStreamReader(input, StandardCharsets.UTF_8)));
            }
        }

        listener.apply(definitions, resources, profiler);
        var speeds = FrequencyMaterialRules.captureRefractionSpeeds();
        assertTrue(speeds.configured());
        for (int i = 0; i < names.length; i++) {
            var material = ResourceLocation.parse("spectra:" + names[i]);
            var properties = FrequencyMaterialRules.properties(material);
            assertNotNull(properties);
            assertEquals(speed[i] * 1000.0, speeds.speed(material, 1000.0), 1.0e-12);
            assertEquals(impedance[i], properties.impedance().doubleValue());
            assertEquals(loss[i], properties.decibelsPerMeter().doubleValue());
            if (i > 0) assertEquals(1.0, properties.frequencyScaling().multiplier(1_000_000_000.0));
        }

        assertTrue(FrequencyMaterialRules.canSkipAirSections());
        assertEquals(0.0, FrequencyMaterialRules.airLossDbPerMeter());
        assertEquals(0.5, FrequencyMaterialRules.waterLossDbPerMeter());
        long revision = FrequencyMaterialRules.revision();
        definitions.get(ResourceLocation.parse("spectra:air")).getAsJsonObject().addProperty("db_loss", 0.25);
        definitions.get(ResourceLocation.parse("spectra:water")).getAsJsonObject().addProperty("db_loss", 2.0);
        listener.apply(definitions, resources, profiler);
        assertTrue(FrequencyMaterialRules.revision() > revision);
        assertTrue(FrequencyMaterialRules.canSkipAirSections());
        assertEquals(0.25, FrequencyMaterialRules.airLossDbPerMeter());
        assertEquals(2.0, FrequencyMaterialRules.decibelsPerMeter(Blocks.WATER.defaultBlockState()));
        assertEquals(0.25, FrequencyMaterialRules.decibelsPerMeter(Blocks.AIR.defaultBlockState()));
        assertEquals(2.0, FrequencyMaterialRules.waterLossDbPerMeter());
        assertEquals(3.0, FrequencyMaterialRules.decibelsPerMeter(Blocks.STONE.defaultBlockState()));
        assertEquals(4.0, FrequencyMaterialRules.properties(FrequencyMaterialClassifier.WATER).frequencyScaling().multiplier(100_000_000_000.0));
        definitions.put(ResourceLocation.parse("spectra:air_override"), JsonParser.parseString("{\"block\":\"minecraft:cave_air\",\"db_loss\":3.0}"));
        listener.apply(definitions, resources, profiler);
        assertFalse(FrequencyMaterialRules.canSkipAirSections());
        assertEquals(3.0, FrequencyMaterialRules.decibelsPerMeter(Blocks.CAVE_AIR.defaultBlockState()));
        assertEquals(0.25, FrequencyMaterialRules.airLossDbPerMeter());
        listener.apply(Map.of(), resources, profiler);
        assertEquals(0.0, FrequencyMaterialRules.airLossDbPerMeter());
        assertEquals(0.5, FrequencyMaterialRules.waterLossDbPerMeter());
    }
}
