package com.krimzik.spectra.api.material;

import com.krimzik.spectra.api.motion.FrequencyMotionSnapshot;
import com.krimzik.spectra.math.FrequencyDoppler;
import com.krimzik.spectra.math.FrequencyMath;
import com.krimzik.spectra.math.FrequencyRetardedDoppler;
import com.krimzik.spectra.math.MaterialAttenuationMath;
import com.krimzik.spectra.math.WavePathSolver;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Random;

import static com.krimzik.spectra.api.material.MinecraftJointReceiverBatchTest.*;
import static com.krimzik.spectra.api.material.MinecraftRefractedWorldPathTest.FREQUENCY;
import static com.krimzik.spectra.api.material.MinecraftRefractedWorldPathTest.SPEED;
import static org.junit.jupiter.api.Assertions.*;

class MinecraftJointSimplePathTest {
    private boolean enabled;

    @BeforeEach
    void setup() {
        enabled = FrequencyMaterialAttenuation.enabled();

        FrequencyMaterialAttenuation.setEnabled(true);
        FrequencyMaterialRules.replaceOverrides(List.of());
        MinecraftRefractedWorldPathTest.configure(0.5, null);
    }

    @AfterEach
    void cleanup() {
        FrequencyMaterialAttenuation.setEnabled(enabled);
        FrequencyMaterialRules.replaceOverrides(List.of());
    }

    @Test
    void uniformReflectionsMatchGeneralPathsAndPreserveMixedWorkspace() {
        var air = geometry(MinecraftRefractedWorldPathTest.snapshot(false, -1, -1, -1, -1));
        var slab = geometry(MinecraftRefractedWorldPathTest.slab());
        var resolver = MaterialWaveAccumulatorTest.resolver();
        var surfaces = WavePathSolver.prepareSurfaces(List.of(face(12, 8), face(1, 8)));
        var work = new MinecraftJointWavePath();
        var reference = new MinecraftJointWavePath();
        var result = new MinecraftJointWavePath.Result();
        var expected = new MinecraftJointWavePath.Result();
        var random = new Random(4192);
        for (int i = 0; i < 512; i++) {
            boolean reverse = (i & 1) != 0;
            int depth = 1 + (i >> 1 & 1);
            var a = new Vec3(reverse ? 10.75 : 2.25, 66.125 + random.nextDouble() * 0.6, 2.125 + random.nextDouble());
            var b = new Vec3(reverse ? 10.25 : 2.75, 66.125 + random.nextDouble() * 0.6, 4.125 + random.nextDouble() * 3.0);
            var candidates = seeds(a, b, depth, reverse);
            assertTrue(work.evaluate(air, resolver, surfaces, a, b, candidates, FREQUENCY, SPEED, true, result));
            assertTrue(reference.evaluateReference(air, resolver, surfaces, a, b, candidates, FREQUENCY, SPEED, true, expected));
            compare(expected, result);
            assertEquals(0, result.materialCollections());
            assertEquals(depth + 1, result.provenLegs());
            assertTrue(work.evaluate(slab, resolver, surfaces, a, b, candidates, FREQUENCY, SPEED, true, result));
            assertTrue(reference.evaluateReference(slab, resolver, surfaces, a, b, candidates, FREQUENCY, SPEED, true, expected));
            compare(expected, result);
        }
    }

    @Test
    void invalidSeedsAndFiniteFacesCannotExposePreviousReflection() {
        var air = geometry(MinecraftRefractedWorldPathTest.snapshot(false, -1, -1, -1, -1));
        var resolver = MaterialWaveAccumulatorTest.resolver();
        var work = new MinecraftJointWavePath();
        var reference = new MinecraftJointWavePath();
        var result = new MinecraftJointWavePath.Result();
        var expected = new MinecraftJointWavePath.Result();
        var a = new Vec3(2.25, 66.5, 2.25);
        var b = new Vec3(2.75, 66.5, 5.25);
        var surfaces = WavePathSolver.prepareSurfaces(List.of(face(12, 8)));
        var candidates = seeds(a, b, 1, false);
        assertTrue(work.evaluate(air, resolver, surfaces, a, b, candidates, FREQUENCY, SPEED, true, result));
        var narrow = WavePathSolver.prepareSurfaces(List.of(face(12, 0.01)));
        var wrong = List.of(new WavePathSolver.Bounce(0, point(12, 66.5, 7.0)));
        assertFalse(reference.evaluateReference(air, resolver, narrow, a, b, wrong, FREQUENCY, SPEED, true, expected));
        assertFalse(work.evaluate(air, resolver, narrow, a, b, wrong, FREQUENCY, SPEED, true, result));
        assertFalse(result.valid());
        assertEquals(0, result.crossingCount());
        assertTrue(work.evaluate(air, resolver, surfaces, a, b, candidates, FREQUENCY, SPEED, true, result));
        assertFalse(work.evaluate(air, resolver, surfaces, a, b, List.of(new WavePathSolver.Bounce(99, candidates.getFirst().point())), FREQUENCY, SPEED, true, result));
        assertFalse(result.valid());
    }

    @Test
    void phaseRemainsAccurateWhenRequestedAndClearsWithResult() {
        var result = new MinecraftRefractedWavePath.Result();
        assertTrue(Double.isNaN(result.phaseRadians()));
        assertTrue(result.complete(0, 12.0, 12.0 / SPEED, 0.5, 0.75, 0, FREQUENCY));
        assertEquals(FrequencyMath.phaseAtTime(FREQUENCY, 0.0, 0.0, 12.0 / SPEED), result.phaseRadians(), 0.0);
        assertTrue(result.complete(0, 8.0, 8.0 / SPEED, 1.0, 1.0, 0, FREQUENCY * 2.0));
        assertEquals(FrequencyMath.phaseAtTime(FREQUENCY * 2.0, 0.0, 0.0, 8.0 / SPEED), result.phaseRadians(), 0.0);
        result.clear();
        assertTrue(Double.isNaN(result.phaseRadians()));
    }

    @Test
    void cachedUniformSectionPreservesBoundaryAndFallbackSemantics() {
        var snapshot = MinecraftRefractedWorldPathTest.snapshot(false, -1, -1, -1, -1);
        var cached = geometry(snapshot);
        var uncached = new MinecraftJointWavePath.Geometry(snapshot, null, new WaveMaterialGeometryCache.Bounds(0, 64, 0, 16, 79, 15), List.of());
        var resolver = MaterialWaveAccumulatorTest.resolver();
        var work = new MinecraftJointWavePath();
        var reference = new MinecraftJointWavePath();
        var actual = new MinecraftJointWavePath.Result();
        var expected = new MinecraftJointWavePath.Result();
        var a = new Vec3(2.25, 66.5, 2.25);
        for (double x : new double[]{0.0, 2.25, 7.5, 15.0, Math.nextDown(16.0), 16.0}) {
            var b = new Vec3(x, 66.75, 4.25);
            boolean accepted = reference.evaluate(uncached, resolver, null, a, b, List.of(), FREQUENCY, SPEED, true, expected);
            assertEquals(accepted, work.evaluate(cached, resolver, null, a, b, List.of(), FREQUENCY, SPEED, true, actual));
            if (accepted) compare(expected, actual);
            else assertFalse(actual.valid());
        }
        assertFalse(work.evaluate(cached, resolver, null, a, a, List.of(), FREQUENCY, SPEED, true, actual));
        assertFalse(actual.valid());
        assertEquals(0, actual.crossingCount());
    }

    @Test
    void uniformKernelPreservesLossDopplerAndMaterialReload() {
        FrequencyMaterialRules.replaceMaterials(List.of(), Map.of(FrequencyMaterialClassifier.AIR, new FrequencyMaterialRules.Properties(0.2, null, null, null, 0.5)));
        var cached = geometry(MinecraftRefractedWorldPathTest.snapshot(false, -1, -1, -1, -1));
        var resolver = MaterialWaveAccumulatorTest.resolver();
        var work = new MinecraftJointWavePath();
        var result = new MinecraftJointWavePath.Result();
        var a = new Vec3(2.25, 66.5, 2.25);
        var b = new Vec3(13.5, 67.25, 5.25);
        var tx = new FrequencyMotionSnapshot(a.x, a.y, a.z, 17.0, 0.0, 1.0);
        var rx = new FrequencyMotionSnapshot(b.x, b.y, b.z, -13.0, 0.0, 0.0);
        double distance = MaterialAttenuationMath.distanceMeters(b.x - a.x, b.y - a.y, b.z - a.z);
        assertTrue(work.evaluatePhysics(cached, resolver, null, a, b, List.of(), FREQUENCY, SPEED, true, tx, rx, result));
        assertEquals(distance, result.distance(), 1.0e-12);
        double expectedDelay = FrequencyRetardedDoppler.calculate(FREQUENCY, SPEED * 0.5, tx, rx, 0.0, 0.0, 0.0).travelTimeSeconds();
        assertEquals(expectedDelay, result.delaySeconds(), 1.0e-18);
        assertEquals(distance * 0.2, result.attenuationDb(), 1.0e-12);
        assertEquals(FrequencyDoppler.receivedFrequencyHz(FREQUENCY, SPEED * 0.5, tx, rx), result.receivedFrequencyHz(), 1.0e-6);
        assertEquals(0, result.crossingCount());
        assertEquals(0, result.materialCollections());
        assertEquals(1, result.provenLegs());
        assertTrue(work.evaluate(cached, resolver, null, a, b, List.of(), FREQUENCY, SPEED, true, result));
        assertTrue(Double.isNaN(result.receivedFrequencyHz()));
        assertEquals(distance / (SPEED * 0.5), result.delaySeconds(), 1.0e-18);
        FrequencyMaterialRules.replaceOverrides(List.of());
        FrequencyMaterialRules.replaceMaterials(List.of(), Map.of(FrequencyMaterialClassifier.AIR, new FrequencyMaterialRules.Properties(null, null, null, null, 0.25)));
        assertFalse(work.evaluate(cached, resolver, null, a, b, List.of(), FREQUENCY, SPEED, true, result));
        assertFalse(result.valid());
        var updated = geometry(MinecraftRefractedWorldPathTest.snapshot(false, -1, -1, -1, -1));
        assertTrue(work.evaluate(updated, resolver, null, a, b, List.of(), FREQUENCY, SPEED, true, result));
        assertEquals(distance / (SPEED * 0.25), result.delaySeconds(), 1.0e-18);
        assertEquals(0.0, result.attenuationDb(), 0.0);
        assertEquals(2.0 / distance, result.amplitude(2.0), 1.0e-15);
    }

    private static void compare(MinecraftJointWavePath.Result expected, MinecraftJointWavePath.Result result) {
        assertEquals(expected.crossingCount(), result.crossingCount());
        assertEquals(expected.distance(), result.distance(), 1.0e-9);
        assertEquals(expected.delaySeconds(), result.delaySeconds(), 1.0e-16);
        assertEquals(expected.attenuationDb(), result.attenuationDb(), 1.0e-8);
        assertEquals(expected.transmittedEnergyFraction(), result.transmittedEnergyFraction(), 1.0e-12);
        assertEquals(expected.reflectionCoefficient(), result.reflectionCoefficient(), 1.0e-12);
        for (int i = 0; i < result.crossingCount(); i++) {
            assertEquals(expected.reflection(i), result.reflection(i));
            assertEquals(expected.x(i), result.x(i), 1.0e-8);
            assertEquals(expected.y(i), result.y(i), 1.0e-8);
            assertEquals(expected.z(i), result.z(i), 1.0e-8);
        }
    }
}
