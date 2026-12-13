package com.krimzik.spectra.api.material;

import com.krimzik.spectra.propagation.WaveBoundaryAccumulator;
import com.krimzik.spectra.propagation.WaveMedium;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

class MaterialWaveAccumulatorTest {
    private static final ResourceLocation AIR = FrequencyMaterialClassifier.AIR, STONE = FrequencyMaterialClassifier.STONE, METAL = FrequencyMaterialClassifier.METAL;
    private static final FrequencyMaterialFrequencyCurve CURVE = new FrequencyMaterialFrequencyCurve(new double[]{1.0e6, 1.0e9}, new double[]{0.5, 3.0});
    private static final FrequencyMaterialFrequencyCurve OTHER = new FrequencyMaterialFrequencyCurve(new double[]{1.0e6, 1.0e9}, new double[]{2.0, 0.25});

    @AfterEach
    void cleanup() {
        FrequencyMaterialRules.clearCapturedFrequencyProfiles();
        FrequencyMaterialRules.replaceOverrides(List.of());
    }

    static MinecraftWaveMediumResolver resolver() {
        return new MinecraftWaveMediumResolver(new WaveMedium(343.0, 1.0, 0.0), Map.of(STONE, new WaveMedium(3000.0, 3.0, 0.0), METAL, new WaveMedium(5000.0, 7.0, 0.0)), List.of());
    }

    @Test
    void sharedAccumulationMatchesIndependentLossAndEnergyAcrossModes() {
        FrequencyMaterialRules.replaceMaterials(List.of(), Map.of(STONE, new FrequencyMaterialRules.Properties(null, null, null, CURVE), METAL, new FrequencyMaterialRules.Properties(null, null, null, OTHER)));
        var resolver = resolver();
        var full = new MaterialWaveAccumulator();
        var lossOnly = new MaterialLossAccumulator();
        var reference = new WaveBoundaryAccumulator();
        var random = new Random(1478193L);
        ResourceLocation[] materials = {AIR, STONE, METAL, ResourceLocation.parse("test:unconfigured"), STONE};
        for (int i = 0; i < 2000; i++) {
            double frequency = i % 3 == 0 ? 1.0e6 : i % 3 == 1 ? 1.0e9 : 47.0e6;
            double distance = 0.25 + random.nextDouble() * 48.0;
            boolean attenuation = (i & 1) == 0, boundary = (i & 2) == 0, reflected = (i & 4) == 0;
            int count = 1 + random.nextInt(16);
            full.begin(boundary ? resolver : null, frequency, distance, attenuation, boundary, reflected);
            lossOnly.beginLossOnly(FrequencyMaterialRules.frequencyLossLookup(frequency), distance);
            reference.reset();
            double loss = 0.0, from = 0.0;
            ResourceLocation previous = null;
            for (int segment = 0; segment < count; segment++) {
                ResourceLocation material = materials[random.nextInt(materials.length)];
                double to = (segment + 1.0) / count, base = random.nextDouble() * 8.0;
                if (segment % 5 == 0) base = 0.0;
                double coefficient = base * (material.equals(STONE) ? CURVE.multiplier(frequency) : material.equals(METAL) ? OTHER.multiplier(frequency) : 1.0);
                loss = Math.fma(coefficient, distance * (to - from), loss);
                if (previous != null && !previous.equals(material)) reference.crossNormal(resolver.resolveMaterial(previous, frequency), resolver.resolveMaterial(material, frequency), boundary);
                full.acceptWithLoss(material, from, to, 0, base);
                lossOnly.acceptWithLoss(material, from, to, 0, base);
                previous = material;
                from = to;
            }
            assertEquals(loss, lossOnly.lossDb(), 1.0e-12);
            assertEquals(reference.boundaryCount(), full.boundaries.boundaryCount());
            assertEquals(reference.transmittedEnergyFraction(), full.boundaries.transmittedEnergyFraction(), 0.0);
            assertEquals(reflected ? reference.reflectedEnergyFraction() : 0.0, full.boundaries.reflectedEnergyFraction(), 0.0);
            assertEquals((attenuation ? FrequencyMaterialRules.amplitudeFactor(loss) : 1.0) * reference.directAmplitudeFactor(), full.factor(), 1.0e-14);
            full.end();
            lossOnly.end();
        }
    }

    @Test
    void namedCoefficientsPreservePerBlockLossAndInvalidateAcrossFrequencyAndCapturedProfiles() {
        FrequencyMaterialRules.replaceMaterials(List.of(), Map.of(STONE, new FrequencyMaterialRules.Properties(null, null, null, CURVE)));
        var captured = FrequencyMaterialRules.captureFrequencyProfiles();
        var lookup = FrequencyMaterialRules.frequencyLossLookup(1.0e6);
        assertEquals(1.0, lookup.loss(STONE, 2.0), 0.0);
        assertEquals(7.0, lookup.loss(METAL, 7.0), 0.0);
        assertEquals(2.0, lookup.loss(STONE, 4.0), 0.0);
        lookup = FrequencyMaterialRules.frequencyLossLookup(1.0e9);
        assertEquals(12.0, lookup.loss(STONE, 4.0), 0.0);
        FrequencyMaterialRules.replaceMaterials(List.of(), Map.of(STONE, new FrequencyMaterialRules.Properties(null, null, null, OTHER)));
        lookup = FrequencyMaterialRules.frequencyLossLookup(1.0e9);
        assertEquals(1.0, lookup.loss(STONE, 4.0), 0.0);
        FrequencyMaterialRules.useCapturedFrequencyProfiles(captured);
        lookup = FrequencyMaterialRules.frequencyLossLookup(1.0e9);
        assertEquals(12.0, lookup.loss(STONE, 4.0), 0.0);
        FrequencyMaterialRules.clearCapturedFrequencyProfiles();
        assertEquals(1.0, FrequencyMaterialRules.frequencyLossLookup(1.0e9).loss(STONE, 4.0), 0.0);
    }

    @Test
    void boundaryPreparationInvalidatesOnResolverAndMaterialReload() {
        var accumulator = new MaterialWaveAccumulator();
        var resolver = resolver();
        double frequency = 915.0e6;
        FrequencyMaterialRules.replaceMaterials(List.of(), Map.of(STONE, new FrequencyMaterialRules.Properties(null, null, 3.0)));
        accumulator.beginBoundaries(resolver, frequency, true, false);
        accumulator.transition(AIR);
        accumulator.transition(STONE);
        accumulator.transition(AIR);
        assertEquals(0.5625, accumulator.boundaries.transmittedEnergyFraction(), 0.0);
        assertEquals(2, accumulator.boundaries.boundaryCount());
        accumulator.end();
        FrequencyMaterialRules.replaceMaterials(List.of(), Map.of(STONE, new FrequencyMaterialRules.Properties(null, null, 1.0)));
        accumulator.beginBoundaries(resolver, frequency, true, true);
        accumulator.transition(AIR);
        accumulator.transition(STONE);
        assertEquals(1.0, accumulator.boundaries.transmittedEnergyFraction(), 0.0);
        assertEquals(0.0, accumulator.boundaries.reflectedEnergyFraction(), 0.0);
        accumulator.end();
        FrequencyMaterialRules.replaceOverrides(List.of());
        var different = new MinecraftWaveMediumResolver(new WaveMedium(343.0, 2.0, 0.0), List.of());
        accumulator.beginBoundaries(different, frequency, true, false);
        accumulator.transition(AIR);
        accumulator.transition(STONE);
        assertEquals(1.0, accumulator.boundaries.transmittedEnergyFraction(), 0.0);
        accumulator.end();
        accumulator.beginBoundaries(null, frequency, false, false);
        accumulator.transition(AIR);
        accumulator.transition(STONE);
        accumulator.transition(ResourceLocation.parse(STONE.toString()));
        assertEquals(1, accumulator.boundaries.boundaryCount());
        assertEquals(1.0, accumulator.boundaries.transmittedEnergyFraction(), 0.0);
        accumulator.end();
    }
    @Test
    void alternatingWorldAndCombinedConsumersPreserveBoundaryAndCaptureState() {
        boolean enabled = FrequencyMaterialAttenuation.enabled();

        try {
            FrequencyMaterialAttenuation.setEnabled(true);
            FrequencyMaterialRules.replaceOverrides(List.of());
            MinecraftRefractedWorldPathTest.configure(0.5, null);
            var snapshot = MinecraftRefractedWorldPathTest.snapshot(true, 4, 15, -1, -1);
            var wave = MinecraftRefractedWorldPathTest.wave();
            var candidate = new MinecraftRefractionCandidate();
            var start = new Vec3(0.5, 66.5, 1.5);
            var end = new Vec3(12.5, 66.5, 11.5);
            double distance = start.distanceTo(end), frequency = 915.0e6, speed = 299792458.0;
            double reference = wave.factorSnapshot(snapshot, start, end, frequency, distance);
            assertTrue(Double.isFinite(reference));
            for (int i = 0; i < 32; i++) {
                assertEquals(reference, wave.factorSnapshotWithRefractionCandidate(snapshot, start, end, frequency, distance, speed, candidate), 1.0e-12);
                assertTrue(candidate.chain().complete());
                assertEquals(2, candidate.chain().boundaryCount());
                var workspace = CapturedMaterialTraversal.acquire(true);
                try {
                    assertTrue(workspace.collectWorld(snapshot, start, end));
                    assertEquals(reference, wave.factorSnapshotCombined(workspace.overlay, distance, frequency, true), 1.0e-12);
                    assertEquals(reference, wave.factorSnapshotCombinedWithRefractionCandidate(workspace.overlay, start, end, frequency, speed, true, candidate), 1.0e-12);
                    assertTrue(candidate.chain().complete());
                    assertEquals(2, candidate.chain().boundaryCount());
                    assertEquals(0.75, wave.factorSnapshotCombined(workspace.overlay, distance, frequency, false), 1.0e-14);
                } finally {
                    workspace.release();
                }
                assertEquals(reference, wave.factorSnapshot(snapshot, start, end, frequency, distance), 1.0e-12);
            }
        } finally {
            FrequencyMaterialAttenuation.setEnabled(enabled);
            FrequencyMaterialRules.replaceOverrides(List.of());
        }
    }

}
