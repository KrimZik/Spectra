package com.krimzik.spectra.api.material;

import com.krimzik.spectra.api.motion.FrequencyMotionSnapshot;
import com.krimzik.spectra.math.WavePathGeometry;
import com.krimzik.spectra.math.WavePathSolver;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import static com.krimzik.spectra.api.material.MinecraftRefractedWorldPathTest.FREQUENCY;
import static com.krimzik.spectra.api.material.MinecraftRefractedWorldPathTest.SPEED;
import static org.junit.jupiter.api.Assertions.*;

class MinecraftJointReceiverBatchTest {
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

    static MinecraftJointWavePath.Geometry geometry(FrequencyMaterialWorldSnapshot snapshot) {
        return new MinecraftJointWavePath.Geometry(snapshot, null, new WaveMaterialGeometryCache.Bounds(0, 64, 0, 15, 79, 15), List.of());
    }

    static WavePathGeometry.Point point(double x, double y, double z) { return new WavePathGeometry.Point(x, y, z); }

    static WavePathSolver.Surface face(double x, double width) {
        return new WavePathSolver.Surface(point(x, 66.5, 7.0), point(1, 0, 0), point(0, 1, 0), point(0, 0, 1), 7.0, width, -0.5, false);
    }

    static List<WavePathSolver.Bounce> seeds(Vec3 a, Vec3 b, int bounces, boolean reverse) {
        if (bounces == 0) return List.of();
        double firstX = reverse ? 1.0 : 12.0, secondX = reverse ? 12.0 : 1.0;
        int firstIndex = reverse ? 1 : 0, secondIndex = reverse ? 0 : 1;
        double first = Math.abs(firstX - a.x);
        double unfolded = bounces == 1 ? first + Math.abs(firstX - b.x) : first + 11.0 + Math.abs(secondX - b.x);
        double t = first / unfolded;
        var bounce = new WavePathSolver.Bounce(firstIndex, point(firstX, Math.fma(b.y - a.y, t, a.y), Math.fma(b.z - a.z, t, a.z)));
        if (bounces == 1) return List.of(bounce);
        t = (first + 11.0) / unfolded;
        return List.of(bounce, new WavePathSolver.Bounce(secondIndex, point(secondX, Math.fma(b.y - a.y, t, a.y), Math.fma(b.z - a.z, t, a.z))));
    }

    static MinecraftJointWavePath.Result[] results(int size) {
        var result = new MinecraftJointWavePath.Result[size];
        for (int i = 0; i < size; i++) result[i] = new MinecraftJointWavePath.Result();
        return result;
    }

    private static void compare(MinecraftJointWavePath.Result expected, MinecraftJointWavePath.Result actual) {
        assertEquals(expected.valid(), actual.valid());
        if (!expected.valid()) return;
        assertEquals(expected.crossingCount(), actual.crossingCount());
        assertEquals(expected.distance(), actual.distance(), 1.0e-9);
        assertEquals(expected.delaySeconds(), actual.delaySeconds(), 1.0e-16);
        assertEquals(expected.attenuationDb(), actual.attenuationDb(), 1.0e-8);
        assertEquals(expected.transmittedEnergyFraction(), actual.transmittedEnergyFraction(), 1.0e-12);
        assertEquals(expected.reflectionCoefficient(), actual.reflectionCoefficient(), 1.0e-12);
        for (int i = 0; i < expected.crossingCount(); i++) {
            assertEquals(expected.reflection(i), actual.reflection(i));
            assertEquals(expected.x(i), actual.x(i), 1.0e-8);
            assertEquals(expected.y(i), actual.y(i), 1.0e-8);
            assertEquals(expected.z(i), actual.z(i), 1.0e-8);
        }
    }

    @Test
    void planarScalarAndReceiverBatchesMatchIndependentPhysicalPaths() {
        var geometry = geometry(MinecraftRefractedWorldPathTest.slab());
        var resolver = MaterialWaveAccumulatorTest.resolver();
        var surfaces = WavePathSolver.prepareSurfaces(List.of(face(12, 8), face(1, 8)));
        var random = new Random(931);
        var work = new MinecraftJointWavePath();
        var reference = new MinecraftJointWavePath();
        var expected = new MinecraftJointWavePath.Result();
        var scalar = new MinecraftJointWavePath.Result();
        int proofs = 0, reused = 0;
        for (boolean reverse : new boolean[]{false, true}) for (int bounces = 1; bounces <= 2; bounces++) for (int group = 0; group < 4; group++) {
            var a = new Vec3(reverse ? 10.75 : 2.25, 66.5, 2.25);
            var receivers = new Vec3[129];
            var seeds = new ArrayList<List<WavePathSolver.Bounce>>(receivers.length);
            var outputs = results(receivers.length);
            for (int i = 0; i < receivers.length; i++) {
                double z = group % 2 == 0 ? 4.12673 + i * 0.021 : 3.125 + random.nextDouble() * 6.0;
                var b = new Vec3(reverse ? 10.25 : 2.75, group % 2 == 0 ? 66.5 : 66.125 + random.nextDouble() * 0.75, z);
                receivers[i] = b;
                seeds.add(seeds(a, b, bounces, reverse));
            }
            boolean boundaries = group < 2;
            assertEquals(receivers.length, work.evaluateReceivers(geometry, resolver, surfaces, a, receivers, seeds, FREQUENCY, SPEED, boundaries, outputs));
            for (int i = 0; i < receivers.length; i++) {
                assertTrue(reference.evaluateReference(geometry, resolver, surfaces, a, receivers[i], seeds.get(i), FREQUENCY, SPEED, boundaries, expected));
                compare(expected, outputs[i]);
                assertTrue(work.evaluate(geometry, resolver, surfaces, a, receivers[i], seeds.get(i), FREQUENCY, SPEED, boundaries, scalar));
                compare(expected, scalar);
                if (outputs[i].materialCollections() == 0) proofs++;
                if (outputs[i].planarTopologyReused()) reused++;
            }
        }
        assertTrue(proofs > 1950);
        assertTrue(reused > 1900);
    }

    @Test
    void incompatibleReceiversAndInvalidGeometryFallBackWithoutStaleOutput() {
        var geometry = geometry(MinecraftRefractedWorldPathTest.slab());
        var resolver = MaterialWaveAccumulatorTest.resolver();
        var surfaces = WavePathSolver.prepareSurfaces(List.of(face(12, 2.0), face(1, 8)));
        var a = new Vec3(2.25, 66.5, 5.25);
        var receivers = new Vec3[]{new Vec3(2.75, 66.5, 6.25), new Vec3(2.75, 66.5, 13.0), new Vec3(5.25, 66.5, 6.25), new Vec3(2.75, 66.5, 6.25), new Vec3(20, 66.5, 5.25), new Vec3(2.75, 66.5, 6.25)};
        var seeds = new ArrayList<List<WavePathSolver.Bounce>>();
        for (int i = 0; i < receivers.length; i++) seeds.add(seeds(a, receivers[i], i == 3 ? 0 : 1, false));
        var work = new MinecraftJointWavePath();
        var reference = new MinecraftJointWavePath();
        var expected = new MinecraftJointWavePath.Result();
        var outputs = results(receivers.length);
        int count = work.evaluateReceivers(geometry, resolver, surfaces, a, receivers, seeds, FREQUENCY, SPEED, true, outputs);
        int expectedCount = 0;
        for (int i = 0; i < receivers.length; i++) {
            if (reference.evaluateReference(geometry, resolver, surfaces, a, receivers[i], seeds.get(i), FREQUENCY, SPEED, true, expected)) expectedCount++;
            compare(expected, outputs[i]);
        }
        assertEquals(expectedCount, count);
        assertFalse(outputs[4].valid());
        assertTrue(outputs[5].valid());
        MinecraftRefractedWorldPathTest.configure(0.65, null);
        assertEquals(0, work.evaluateReceivers(geometry, resolver, surfaces, a, receivers, seeds, FREQUENCY, SPEED, true, outputs));
        for (var output : outputs) assertFalse(output.valid());
        geometry = geometry(MinecraftRefractedWorldPathTest.slab());
        assertTrue(work.evaluateReceivers(geometry, resolver, surfaces, a, receivers, seeds, FREQUENCY, SPEED, false, outputs) > 0);
        for (int i = 0; i < receivers.length; i++) {
            reference.evaluateReference(geometry, resolver, surfaces, a, receivers[i], seeds.get(i), FREQUENCY, SPEED, false, expected);
            compare(expected, outputs[i]);
            if (outputs[i].valid()) assertEquals(1.0, outputs[i].transmittedEnergyFraction(), 0.0);
        }
    }
    @Test
    void cachedWorldPhysicsBatchesPreserveObliqueEnergyPhaseAndMovingEndpoints() {
        var resolver = MaterialWaveAccumulatorTest.resolver();
        var bounds = new WaveMaterialGeometryCache.Bounds(0, 64, 0, 15, 79, 15);
        var cache = new WaveMaterialGeometryCache();
        var entry = cache.captureReflection(MinecraftRefractedWorldPathTest.materialLevel(true, -1, -1, -1, -1, false, false), bounds, resolver);
        var geometry = new MinecraftJointWavePath.Geometry(entry.snapshot(), entry, bounds, List.of());
        var surfaces = WavePathSolver.prepareSurfaces(List.of(face(12, 8), face(1, 8)));
        var source = new Vec3(2.25, 66.5, 2.25);
        var tx = new FrequencyMotionSnapshot(source.x, source.y, source.z, 15, 1, -2);
        var receivers = new Vec3[128];
        var motions = new FrequencyMotionSnapshot[receivers.length];
        var seeds = new ArrayList<List<WavePathSolver.Bounce>>(receivers.length);
        var work = new MinecraftJointWavePath();
        var reference = new MinecraftJointWavePath();
        var expected = new MinecraftJointWavePath.Result();
        var outputs = results(receivers.length);
        for (int depth = 1; depth <= 2; depth++) {
            seeds.clear();
            for (int i = 0; i < receivers.length; i++) {
                var receiver = receivers[i] = new Vec3(2.75, 66.5, 4.25173 + i * 0.01);
                motions[i] = new FrequencyMotionSnapshot(receiver.x, receiver.y, receiver.z, -10, 2, i * 0.01);
                seeds.add(seeds(source, receiver, depth, false));
            }
            assertEquals(receivers.length, work.evaluateReceivers(geometry, resolver, surfaces, source, receivers, seeds, FREQUENCY, SPEED, true, 3, true, tx, motions, outputs));
            for (int i = 0; i < receivers.length; i++) {
                assertTrue(reference.evaluatePhysicsReference(geometry, resolver, surfaces, source, receivers[i], seeds.get(i), FREQUENCY, SPEED, true, tx, motions[i], expected));
                compare(expected, outputs[i]);
                assertEquals(expected.reflectionPhaseRadians(), outputs[i].reflectionPhaseRadians(), 1.0e-12);
                assertEquals(expected.reflectionMagnitude(), outputs[i].reflectionMagnitude(), 1.0e-12);
                assertEquals(expected.receivedFrequencyHz(), outputs[i].receivedFrequencyHz(), 1.0e-4);
            }
        }
        motions[10] = null;
        assertEquals(receivers.length - 1, work.evaluateReceivers(geometry, resolver, surfaces, source, receivers, seeds, FREQUENCY, SPEED, true, 3, true, tx, motions, outputs));
        assertFalse(outputs[10].valid());
        assertTrue(outputs[11].valid());
        assertEquals(0, work.evaluateReceivers(geometry, resolver, surfaces, source, receivers, seeds, FREQUENCY, SPEED, true, 1, true, tx, motions, outputs));
        for (var output : outputs) assertFalse(output.valid());
    }

    @Test
    void completePlanarCaptureAndPartialCoveragePreserveFiniteValidation() {
        var resolver = MaterialWaveAccumulatorTest.resolver();
        var bounds = new WaveMaterialGeometryCache.Bounds(0, 64, 0, 15, 79, 15);
        var partial = new WaveMaterialGeometryCache.Bounds(0, 64, 2, 15, 79, 11);
        var level = MinecraftRefractedWorldPathTest.materialLevel(true, -1, -1, -1, -1, false, false);
        var cache = new WaveMaterialGeometryCache();
        var fullEntry = cache.captureReflection(level, bounds, resolver);
        var partialEntry = cache.captureReflection(level, partial, resolver);
        fullEntry.prepare();
        partialEntry.prepare();
        assertEquals(bounds, fullEntry.planarProofBounds(fullEntry.snapshot()));
        assertEquals(partial, partialEntry.planarProofBounds(partialEntry.snapshot()));
        assertNull(fullEntry.planarProofBounds(MinecraftRefractedWorldPathTest.slab()));
        var surfaces = WavePathSolver.prepareSurfaces(List.of(face(12, 8), face(1, 8)));
        var work = new MinecraftJointWavePath();
        var reference = new MinecraftJointWavePath();
        var expected = new MinecraftJointWavePath.Result();
        var actual = new MinecraftJointWavePath.Result();
        var source = new Vec3(2.25, 66.5, 2.25);
        for (var entry : List.of(fullEntry, partialEntry, fullEntry)) {
            var geometry = new MinecraftJointWavePath.Geometry(entry.snapshot(), entry, bounds, List.of());
            for (int depth = 1; depth <= 2; depth++) for (int i = 0; i < 16; i++) {
                var receiver = new Vec3(2.75, 66.5, 3.125 + i * 0.231);
                var bounces = seeds(source, receiver, depth, false);
                assertTrue(reference.evaluateReference(geometry, resolver, surfaces, source, receiver, bounces, FREQUENCY, SPEED, true, expected));
                assertTrue(work.evaluate(geometry, resolver, surfaces, source, receiver, bounces, FREQUENCY, SPEED, true, actual));
                compare(expected, actual);
            }
        }
        MinecraftRefractedWorldPathTest.configure(0.7, null);
        assertNull(fullEntry.planarProofBounds(fullEntry.snapshot()));
        assertNull(partialEntry.planarProofBounds(partialEntry.snapshot()));
    }

    @Test
    void stationarySpectralBatchPreservesIndividualPhysicalArrivals() {
        var geometry = geometry(MinecraftRefractedWorldPathTest.slab());
        var resolver = MaterialWaveAccumulatorTest.resolver();
        var surfaces = WavePathSolver.prepareSurfaces(List.of(face(12, 8), face(1, 8)));
        var source = new Vec3(2.25, 66.5, 2.25);
        int size = MinecraftJointWavePath.RECEPTION_BATCH_SIZE;
        var receivers = new Vec3[size];
        var selections = new WaveArrivalSelection[size];
        var complete = new boolean[size];
        var work = new MinecraftJointWavePath();
        var reference = new MinecraftJointWavePath();
        int solved = 0;
        for (int depth : new int[]{1, 2, 3}) for (int limit : new int[]{2, 4, 8}) {
            for (int i = 0; i < size; i++) {
                receivers[i] = new Vec3(2.75, 66.5, 4.12673 + i * 0.021);
                if (selections[i] == null) selections[i] = new WaveArrivalSelection();
                selections[i].reset(limit, FREQUENCY);
            }
            work.visitStationarySpectralBatch(geometry, resolver, surfaces, source, receivers, FREQUENCY, SPEED, 0.7, 0.3, limit, depth, null, 0, selections, complete);
            for (int i = 0; i < size; i++) {
                var expected = new WaveArrivalSelection();
                expected.reset(limit, FREQUENCY);
                boolean valid = reference.visitSpectralCandidates(geometry, resolver, surfaces, source, receivers[i], FREQUENCY, SPEED, 0.7, 0.3, limit, depth, null, null, false, MinecraftJointWavePath.ALL_FREQUENCIES, expected::acceptSpectral);
                assertEquals(valid, complete[i]);
                if (!valid) continue;
                solved++;
                var a = expected.combine(FREQUENCY, 0.01, 1.0e-8, 0.3);
                var b = selections[i].combine(FREQUENCY, 0.01, 1.0e-8, 0.3);
                assertEquals(a.paths(), b.paths());
                assertEquals(a.amplitude(), b.amplitude(), 1.0e-10);
                assertEquals(a.power(), b.power(), 1.0e-10);
                assertEquals(0.0, Math.IEEEremainder(a.phaseRadians() - b.phaseRadians(), 2.0 * Math.PI), 1.0e-8);
            }
        }
        assertTrue(solved >= size);
        selections[0] = null;
        for (int i = 1; i < size; i++) selections[i].reset(4, FREQUENCY);
        work.visitStationarySpectralBatch(geometry, resolver, surfaces, source, receivers, FREQUENCY, SPEED, 0.7, 0.3, 4, 1, null, 0, selections, complete);
        assertFalse(complete[0]);
    }

}
