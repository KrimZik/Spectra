package com.krimzik.spectra.api.material;

import com.krimzik.spectra.api.FrequencySignal;
import com.krimzik.spectra.math.WaveMultipathMath;
import com.krimzik.spectra.math.WavePathGeometry;
import com.krimzik.spectra.math.WavePathSolver;
import dev.ryanhcode.sable.companion.math.Pose3d;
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

class MinecraftJointWavePathTest {
    static final WaveMaterialGeometryCache.Bounds BOUNDS = new WaveMaterialGeometryCache.Bounds(0, 64, 0, 15, 79, 15);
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

    private static WavePathSolver.Result batchResult(WavePathSolver.BatchOutput outputs, int i) {
        int paths = outputs.pathsAt(i);
        return paths < 0 ? null : new WavePathSolver.Result(outputs.amplitudeAt(i), outputs.phaseAt(i), outputs.powerAt(i), paths);
    }

    static WavePathGeometry.Point point(double x, double y, double z) { return new WavePathGeometry.Point(x, y, z); }
    static WavePathGeometry.Point point(Vec3 v) { return point(v.x, v.y, v.z); }

    static WavePathSolver.Surface face(double x, double z, double halfWidth) {
        return new WavePathSolver.Surface(point(x, 66.5, z), point(1, 0, 0), point(0, 1, 0), point(0, 0, 1), 7.0, halfWidth, -0.5, false);
    }

    static List<WavePathSolver.Bounce> seed(Vec3 a, Vec3 b, WavePathSolver.Surface surface, int index) {
        return List.of(new WavePathSolver.Bounce(index, WavePathGeometry.reflectionPoint(point(a), point(b), surface.center(), surface.normal())));
    }

    static List<WavePathSolver.Bounce> twoSeeds(Vec3 a, Vec3 b) {
        double first = 12.0 - a.x, unfolded = first + 11.0 + b.x - 1.0;
        double firstFraction = first / unfolded, secondFraction = (first + 11.0) / unfolded;
        return List.of(new WavePathSolver.Bounce(0, point(12.0, Math.fma(b.y - a.y, firstFraction, a.y), Math.fma(b.z - a.z, firstFraction, a.z))), new WavePathSolver.Bounce(1, point(1.0, Math.fma(b.y - a.y, secondFraction, a.y), Math.fma(b.z - a.z, secondFraction, a.z))));
    }

    static MinecraftJointWavePath.Geometry geometry(FrequencyMaterialWorldSnapshot snapshot) {
        return new MinecraftJointWavePath.Geometry(snapshot, null, BOUNDS, List.of());
    }

    private static void metrics(MinecraftJointWavePath.Result result, Vec3 a, Vec3 b, int reflections) {
        double distance = 0.0, delay = 0.0, loss = 0.0, tangent = Double.NaN;
        Vec3 from = a;
        int bounces = 0;
        boolean inside = false;
        for (int i = 0; i <= result.crossingCount(); i++) {
            Vec3 to = i == result.crossingCount() ? b : new Vec3(result.x(i), result.y(i), result.z(i));
            double length = from.distanceTo(to), speed = inside ? 0.5 : 1.0;
            distance += length;
            delay += length / (speed * SPEED);
            if (inside) loss += 3.0 * length;
            double nextTangent = (to.z - from.z) / (length * speed);
            if (i != 0) assertEquals(tangent, nextTangent, 5.0e-10);
            tangent = nextTangent;
            if (i < result.crossingCount()) {
                if (result.reflection(i)) bounces++;
                else inside = !inside;
            }
            from = to;
        }
        assertEquals(reflections, bounces);
        assertEquals(distance, result.distance(), 1.0e-10);
        assertEquals(delay, result.delaySeconds(), 1.0e-17);
        assertEquals(loss, result.attenuationDb(), 1.0e-10);
        assertEquals(Math.pow(0.75, result.crossingCount() - bounces), result.transmittedEnergyFraction(), 1.0e-12);
        assertEquals(Math.pow(-0.5, bounces), result.reflectionCoefficient(), 1.0e-12);
    }

    @Test
    void stationarySpectralSelectionMatchesObjectSeedsAndKeepsNestedArrivals() {
        var geometry = geometry(MinecraftRefractedWorldPathTest.slab());
        var resolver = MaterialWaveAccumulatorTest.resolver();
        var prepared = WavePathSolver.prepareSurfaces(List.of(face(12, 7, 8), face(1, 7, 8)));
        var reference = new MinecraftJointWavePath();
        var work = new MinecraftJointWavePath();
        var random = new Random(1717);
        record Arrival(double frequency, double amplitude, double delay, double phase) {}
        var expected = new ArrayList<Arrival>();
        var actual = new ArrayList<Arrival>();
        int arrivals = 0;
        for (int i = 0; i < 32; i++) {
            var a = new Vec3(2.25 + random.nextDouble() * 0.25, 66.5, 2.25 + random.nextDouble() * 0.25);
            var b = new Vec3(2.75, 66.5, 5.75 + random.nextDouble() * 0.25);
            for (int bounces = 1; bounces <= 3; bounces++) for (int limit = 2; limit <= 8; limit++) {
                expected.clear();
                actual.clear();
                boolean complete = reference.visitSpectralCandidates(geometry, resolver, prepared, a, b, FREQUENCY, SPEED, 0.7, 0.3, limit, bounces, null, null, false, ignored -> true, (frequency, amplitude, delay, phase) -> expected.add(new Arrival(frequency, amplitude, delay, phase)));
                assertEquals(complete, work.visitSpectralCandidates(geometry, resolver, prepared, a, b, FREQUENCY, SPEED, 0.7, 0.3, limit, bounces, null, null, false, MinecraftJointWavePath.ALL_FREQUENCIES, (frequency, amplitude, delay, phase) -> actual.add(new Arrival(frequency, amplitude, delay, phase))));
                assertEquals(expected, actual);
                if (!complete) assertTrue(actual.isEmpty());
                arrivals += actual.size();
            }
        }
        assertTrue(arrivals > 0);

        var air = geometry(MinecraftRefractedWorldPathTest.snapshot(false, -1, -1, -1, -1));
        var a = new Vec3(2.25, 66.5, 2.25);
        var b = new Vec3(2.75, 66.5, 5.75);
        expected.clear();
        actual.clear();
        assertTrue(reference.visitSpectralCandidates(air, resolver, prepared, a, b, FREQUENCY, SPEED, 0.7, 0.3, 8, 1, null, null, false, ignored -> true, (frequency, amplitude, delay, phase) -> expected.add(new Arrival(frequency, amplitude, delay, phase))));
        assertTrue(expected.size() > 1);
        assertTrue(work.visitSpectralCandidates(air, resolver, prepared, a, b, FREQUENCY, SPEED, 0.7, 0.3, 8, 1, null, null, false, MinecraftJointWavePath.ALL_FREQUENCIES, (frequency, amplitude, delay, phase) -> {
            assertTrue(work.visitSpectralCandidates(air, resolver, prepared, b, a, FREQUENCY, SPEED, 0.5, 0.0, 2, 1, null, null, false, MinecraftJointWavePath.ALL_FREQUENCIES, (hz, strength, time, offset) -> {}));
            actual.add(new Arrival(frequency, amplitude, delay, phase));
        }));
        assertEquals(expected, actual);
    }

    @Test
    void mixedReflectionAndRefractionPreservePathMetricsInBothDirections() {
        var geometry = geometry(MinecraftRefractedWorldPathTest.slab());
        var resolver = MaterialWaveAccumulatorTest.resolver();
        var surface = face(12, 7, 8);
        var prepared = WavePathSolver.prepareSurfaces(List.of(surface));
        var work = new MinecraftJointWavePath();
        var result = new MinecraftJointWavePath.Result();
        var random = new Random(718);
        for (int i = 0; i < 256; i++) {
            var a = new Vec3(1 + random.nextDouble() * 2, 66.25 + random.nextDouble() * 0.25, 1.25 + random.nextDouble() * 2);
            var b = new Vec3(1 + random.nextDouble() * 2, 66.25 + random.nextDouble() * 0.25, 8.25 + random.nextDouble() * 2);
            assertTrue(work.evaluate(geometry, resolver, prepared, a, b, seed(a, b, surface, 0), FREQUENCY, SPEED, true, result));
            assertEquals(5, result.crossingCount());
            metrics(result, a, b, 1);
            double distance = result.distance(), loss = result.attenuationDb(), delay = result.delaySeconds();
            double[] z = new double[5];
            for (int j = 0; j < 5; j++) z[j] = result.z(j);
            assertTrue(work.evaluate(geometry, resolver, prepared, b, a, seed(b, a, surface, 0), FREQUENCY, SPEED, true, result));
            metrics(result, b, a, 1);
            assertEquals(distance, result.distance(), 1.0e-9);
            assertEquals(loss, result.attenuationDb(), 1.0e-9);
            assertEquals(delay, result.delaySeconds(), 1.0e-17);
            for (int j = 0; j < 5; j++) assertEquals(z[j], result.z(4 - j), 1.0e-8);
        }
    }

    @Test
    void multipleBouncesShareOneSolvedPathAndNormalIncidencePreservesMetrics() {
        var geometry = geometry(MinecraftRefractedWorldPathTest.slab());
        var resolver = MaterialWaveAccumulatorTest.resolver();
        var work = new MinecraftJointWavePath();
        var result = new MinecraftJointWavePath.Result();
        var first = face(12, 7, 8);
        var prepared = WavePathSolver.prepareSurfaces(List.of(first, face(1, 7, 8)));
        var a = new Vec3(2.25, 66.5, 2.25);
        var b = new Vec3(2.75, 66.5, 5.75);
        assertTrue(work.evaluate(geometry, resolver, prepared, a, b, twoSeeds(a, b), FREQUENCY, SPEED, true, result));
        assertEquals(6, result.crossingCount());
        metrics(result, a, b, 2);
        a = new Vec3(2, 66.5, 3.5);
        b = new Vec3(2, 66.5, 3.5);
        assertTrue(work.evaluate(geometry, resolver, prepared, a, b, seed(a, b, first, 0), FREQUENCY, SPEED, true, result));
        assertEquals(5, result.crossingCount());
        metrics(result, a, b, 1);
    }

    @Test
    void finiteFaceAndUnexpectedSpeedBoundaryRejectAndClearOutput() {
        var resolver = MaterialWaveAccumulatorTest.resolver();
        var work = new MinecraftJointWavePath();
        var result = new MinecraftJointWavePath.Result();
        var geometry = geometry(MinecraftRefractedWorldPathTest.slab());
        var surface = face(12, 7, 8);
        var a = new Vec3(1.5, 66.5, 2.25);
        var b = new Vec3(2.5, 66.5, 6.25);
        var bounces = seed(a, b, surface, 0);
        assertTrue(work.evaluate(geometry, resolver, WavePathSolver.prepareSurfaces(List.of(surface)), a, b, bounces, FREQUENCY, SPEED, true, result));
        var tiny = face(12, bounces.getFirst().point().z(), 0.002);
        assertFalse(work.evaluate(geometry, resolver, WavePathSolver.prepareSurfaces(List.of(tiny)), a, b, bounces, FREQUENCY, SPEED, true, result));
        assertFalse(result.valid());
        assertEquals(0, result.crossingCount());
        a = new Vec3(0.5, 66.5, 0.3);
        b = new Vec3(10.5, 66.5, 8.5);
        var hole = geometry(MinecraftRefractedWorldPathTest.snapshot(true, 4, 4, -1, -1));
        assertFalse(work.evaluate(hole, resolver, null, a, b, List.of(), FREQUENCY, SPEED, true, result));
        b = new Vec3(9.5, 66.5, 8.2);
        var obstacle = geometry(MinecraftRefractedWorldPathTest.snapshot(true, -1, -1, 1, 2));
        assertFalse(work.evaluate(obstacle, resolver, null, a, b, List.of(), FREQUENCY, SPEED, true, result));
        assertFalse(result.valid());
    }

    @Test
    void pureRefractionAndUniformPathsPreserveExistingResults() {
        var snapshot = MinecraftRefractedWorldPathTest.slab();
        var work = new MinecraftJointWavePath();
        var result = new MinecraftJointWavePath.Result();
        var a = new Vec3(1.5, 66.5, 2.25);
        var b = new Vec3(13.5, 67, 9.5);
        var resolver = MaterialWaveAccumulatorTest.resolver();
        var reference = new MinecraftRefractedWavePath.Result();
        assertTrue(MinecraftRefractedWorldPathTest.wave().evaluateRefractedWorld(snapshot, a, b, FREQUENCY, SPEED, true, reference));
        assertTrue(work.evaluate(geometry(snapshot), resolver, null, a, b, List.of(), FREQUENCY, SPEED, true, result));
        assertEquals(reference.crossingCount(), result.crossingCount());
        assertEquals(reference.distance(), result.distance(), 1.0e-10);
        assertEquals(reference.attenuationDb(), result.attenuationDb(), 1.0e-10);
        assertEquals(reference.delaySeconds(), result.delaySeconds(), 1.0e-17);
        assertEquals(reference.transmittedEnergyFraction(), result.transmittedEnergyFraction(), 1.0e-12);
        var air = geometry(MinecraftRefractedWorldPathTest.snapshot(false, -1, -1, -1, -1));
        assertTrue(work.evaluate(air, resolver, null, a, b, List.of(), FREQUENCY, SPEED, true, result));
        assertEquals(0, result.crossingCount());
        assertEquals(0, result.materialCollections());
        assertEquals(1, result.provenLegs());
        assertEquals(a.distanceTo(b), result.distance(), 1.0e-12);
    }

    @Test
    void existingReflectionSearchFeedsJointArrivalsAndPhase() {
        var geometry = geometry(MinecraftRefractedWorldPathTest.slab());
        var resolver = MaterialWaveAccumulatorTest.resolver();
        var surface = face(12, 7, 8);
        var prepared = WavePathSolver.prepareSurfaces(List.of(surface));
        var work = new MinecraftJointWavePath();
        var result = new MinecraftJointWavePath.Result();
        var a = new Vec3(1.5, 66.5, 2.25);
        var b = new Vec3(2.5, 66.5, 6.25);
        var expected = new WaveMultipathMath.Accumulator();
        assertTrue(work.evaluate(geometry, resolver, prepared, a, b, List.of(), FREQUENCY, SPEED, true, result));
        result.addTo(expected, 1.0, FREQUENCY, 0.2);
        assertTrue(work.evaluate(geometry, resolver, prepared, a, b, seed(a, b, surface, 0), FREQUENCY, SPEED, true, result));
        result.addTo(expected, 1.0, FREQUENCY, 0.2);
        var actual = work.evaluateCandidates(geometry, resolver, prepared, a, b, FREQUENCY, SPEED, 1.0, 0.2, true, 2, 1);
        assertNotNull(actual);
        assertEquals(2, actual.paths());
        assertEquals(expected.result().amplitude(), actual.amplitude(), 1.0e-12);
        assertEquals(expected.result().power(), actual.power(), 1.0e-12);
        assertEquals(expected.result().phaseRadians(), actual.phaseRadians(), 1.0e-10);
    }

    @Test
    void suppliedDirectArrivalIsCombinedExactlyOnceWithValidatedMixedReflection() {
        var geometry = geometry(MinecraftRefractedWorldPathTest.slab());
        var resolver = MaterialWaveAccumulatorTest.resolver();
        var surface = face(12, 7, 8);
        var prepared = WavePathSolver.prepareSurfaces(List.of(surface));
        var work = new MinecraftJointWavePath();
        var reflection = new MinecraftJointWavePath.Result();
        var a = new Vec3(1.5, 66.5, 2.25);
        var b = new Vec3(2.5, 66.5, 6.25);
        double amplitude = 0.37, delay = 6.73 / SPEED, phase = 0.2;
        assertTrue(work.evaluate(geometry, resolver, prepared, a, b, seed(a, b, surface, 0), FREQUENCY, SPEED, true, reflection));
        var expected = new WaveMultipathMath.Accumulator();
        for (int i = 0; i < 32; i++) {
            double direct = i % 2 == 0 ? amplitude : 0.0;
            expected.reset();
            expected.add(direct, FREQUENCY, delay, phase);
            reflection.addTo(expected, 1.0, FREQUENCY, phase);
            var actual = work.evaluateCandidatesWithDirect(geometry, resolver, prepared, a, b, FREQUENCY, SPEED, 1.0, phase, true, 2, 1, direct, delay);
            assertNotNull(actual);
            assertEquals(expected.result().paths(), actual.paths());
            assertEquals(expected.result().amplitude(), actual.amplitude(), 1.0e-12);
            assertEquals(expected.result().power(), actual.power(), 1.0e-12);
            assertEquals(expected.result().phaseRadians(), actual.phaseRadians(), 1.0e-10);
        }

        var directOnly = work.evaluateCandidatesWithDirect(geometry, resolver, prepared, a, b, FREQUENCY, SPEED, 1.0, phase, true, 1, 1, amplitude, delay);
        assertNotNull(directOnly);
        assertEquals(1, directOnly.paths());
        assertEquals(amplitude, directOnly.amplitude(), 1.0e-12);
        assertNull(work.evaluateCandidatesWithDirect(geometry, resolver, prepared, a, b, FREQUENCY, SPEED, 1.0, phase, true, 2, 1, amplitude, Double.NaN));
        var tiny = face(12, seed(a, b, surface, 0).getFirst().point().z(), 0.002);
        var unsupported = WavePathSolver.prepareSurfaces(List.of(tiny));
        assertNull(work.evaluateCandidatesWithDirect(geometry, resolver, unsupported, a, b, FREQUENCY, SPEED, 1.0, phase, true, 2, 1, amplitude, delay));
        var recovered = work.evaluateCandidatesWithDirect(geometry, resolver, prepared, a, b, FREQUENCY, SPEED, 1.0, phase, true, 2, 1, amplitude, delay);
        assertNotNull(recovered);
        assertEquals(2, recovered.paths());
    }

    private static void compareReception(WavePathSolver.Result expected, WavePathSolver.Result actual) {
        if (expected == null) {
            assertNull(actual);
            return;
        }

        assertNotNull(actual);
        assertEquals(expected.paths(), actual.paths());
        assertEquals(expected.amplitude(), actual.amplitude(), 1.0e-12);
        assertEquals(expected.power(), actual.power(), 1.0e-12);
        assertEquals(expected.phaseRadians(), actual.phaseRadians(), 1.0e-9);
    }

    @Test
    void discoveredReceiverBatchesReusePhysicalTopologyAndPreserveIndependentArrivals() {
        var geometry = geometry(MinecraftRefractedWorldPathTest.slab());
        var resolver = MaterialWaveAccumulatorTest.resolver();
        var prepared = WavePathSolver.prepareSurfaces(List.of(face(12, 7, 8)));
        var source = new Vec3(2.25, 66.5, 2.25);
        int size = MinecraftJointWavePath.RECEPTION_BATCH_SIZE;
        var receivers = new Vec3[size];
        var positions = new WavePathGeometry.Point[size];
        var outputs = new WavePathSolver.BatchOutput(size);
        var amplitudes = new double[size];
        var delays = new double[size];
        var scalar = new MinecraftJointWavePath();
        var batch = new MinecraftJointWavePath();
        for (int i = 0; i < size; i++) {
            receivers[i] = new Vec3(2.75, 66.5, 4.12673 + i * 0.021);
            positions[i] = point(receivers[i]);
            amplitudes[i] = i % 3 == 0 ? 0.0 : 0.37 + i * 0.001;
            delays[i] = (6.73 + i * 0.13) / SPEED;
        }

        assertTrue(batch.evaluateCandidatesWithDirectBatch(geometry, resolver, prepared, source, receivers, FREQUENCY, SPEED, 1.0, 0.2, true, 2, 1, amplitudes, delays, null, 0, outputs) > 0);
        for (int i = 0; i < size; i++) {
            var expected = scalar.evaluateCandidatesWithDirect(geometry, resolver, prepared, source, receivers[i], FREQUENCY, SPEED, 1.0, 0.2, true, 2, 1, amplitudes[i], delays[i]);
            assertNotNull(expected);
            compareReception(expected, batchResult(outputs, i));
        }

        prepared = WavePathSolver.prepareSurfaces(List.of(face(12, 7, 8), face(1, 7, 8)));
        for (int depth = 2; depth <= 3; depth++) {
            try (var group = WavePathSolver.beginReceiverGroup(positions)) {
                batch.evaluateCandidatesWithDirectBatch(geometry, resolver, prepared, source, receivers, FREQUENCY, SPEED, 1.0, 0.2, true, 8, depth, amplitudes, delays, group, 0, outputs);
            }

            for (int i = 0; i < size; i++) compareReception(scalar.evaluateCandidatesWithDirect(geometry, resolver, prepared, source, receivers[i], FREQUENCY, SPEED, 1.0, 0.2, true, 8, depth, amplitudes[i], delays[i]), batchResult(outputs, i));
        }

        delays[3] = Double.NaN;
        receivers[5] = new Vec3(20, 66.5, 5.5);
        prepared = WavePathSolver.prepareSurfaces(List.of(face(12, 7, 8)));
        batch.evaluateCandidatesWithDirectBatch(geometry, resolver, prepared, source, receivers, FREQUENCY, SPEED, 1.0, 0.2, true, 2, 1, amplitudes, delays, null, 0, outputs);
        for (int i = 0; i < size; i++) compareReception(scalar.evaluateCandidatesWithDirect(geometry, resolver, prepared, source, receivers[i], FREQUENCY, SPEED, 1.0, 0.2, true, 2, 1, amplitudes[i], delays[i]), batchResult(outputs, i));
        assertNull(batchResult(outputs, 3));
        assertNull(batchResult(outputs, 5));
        assertNotNull(batchResult(outputs, 6));
        MinecraftRefractedWorldPathTest.configure(0.65, null);
        assertEquals(0, batch.evaluateCandidatesWithDirectBatch(geometry, resolver, prepared, source, receivers, FREQUENCY, SPEED, 1.0, 0.2, true, 2, 1, amplitudes, delays, null, 0, outputs));
        for (int i = 0; i < size; i++) assertNull(batchResult(outputs, i));
    }

    @Test
    void stationaryJointCachePreservesScalarAndBatchArrivalsWithChangingPhaseAndDirectPath() {
        var geometry = geometry(MinecraftRefractedWorldPathTest.slab());
        var resolver = MaterialWaveAccumulatorTest.resolver();
        var surfaces = WavePathSolver.prepareSurfaces(List.of(face(12, 7, 8)));
        var source = new Vec3(2.25, 66.5, 2.25);
        int size = MinecraftJointWavePath.RECEPTION_BATCH_SIZE;
        var receivers = new Vec3[size];
        var amplitudes = new double[size];
        var delays = new double[size];
        var outputs = new WavePathSolver.BatchOutput(size);
        var reference = new WavePathSolver.BatchOutput(size);
        var cached = new MinecraftJointWavePath();
        var uncached = new MinecraftJointWavePath();
        var cache = new StationaryJointPathCache();
        var scope = new Object();
        for (int i = 0; i < size; i++) {
            receivers[i] = new Vec3(2.75, 66.5, 4.12673 + i * 0.021);
            amplitudes[i] = 0.37 + i * 0.001;
            delays[i] = (6.73 + i * 0.13) / SPEED;
        }

        for (int round = 0; round < 4; round++) {
            double phase = round * 0.37;
            for (int i = 0; i < size; i++) {
                amplitudes[i] = (round + i) % 3 == 0 ? 0.0 : 0.37 + i * 0.001 + round * 0.01;
                delays[i] += 0.1 / SPEED;
            }
            var expected = uncached.evaluateCandidatesWithDirect(geometry, resolver, surfaces, source, receivers[0], FREQUENCY, SPEED, 1.0, phase, true, 2, 1, amplitudes[0], delays[0]);
            var actual = cached.evaluateCandidates(geometry, resolver, surfaces, source, receivers[0], FREQUENCY, SPEED, 1.0, phase, true, 2, 1, amplitudes[0], delays[0], cache, scope);
            assertNotNull(expected);
            assertEquals(expected, actual);
            uncached.evaluateCandidatesWithDirectBatch(geometry, resolver, surfaces, source, receivers, FREQUENCY, SPEED, 1.0, phase, true, 2, 1, amplitudes, delays, null, 0, reference);
            cached.evaluateCandidatesWithDirectBatch(geometry, resolver, surfaces, source, receivers, FREQUENCY, SPEED, 1.0, phase, true, 2, 1, amplitudes, delays, null, 0, outputs, cache, scope);
            for (int i = 0; i < size; i++) {
                assertNotNull(batchResult(reference, i));
                assertEquals(batchResult(reference, i), batchResult(outputs, i));
            }
        }
        assertTrue(cache.summary().contains("hits=51 misses=17 "), cache.summary());
        MinecraftRefractedWorldPathTest.configure(0.65, null);
        assertNull(cached.evaluateCandidates(geometry, resolver, surfaces, source, receivers[0], FREQUENCY, SPEED, 1.0, 0.0, true, 2, 1, amplitudes[0], delays[0], cache, scope));
        cached.evaluateCandidatesWithDirectBatch(geometry, resolver, surfaces, source, receivers, FREQUENCY, SPEED, 1.0, 0.0, true, 2, 1, amplitudes, delays, null, 0, outputs, cache, scope);
        for (int i = 0; i < size; i++) assertNull(batchResult(outputs, i));
    }

    @Test
    void interleavedTopologiesReusePreparationWithoutChangingArrivalOrder() {
        var geometry = geometry(MinecraftRefractedWorldPathTest.slab());
        var resolver = MaterialWaveAccumulatorTest.resolver();
        var prepared = WavePathSolver.prepareSurfaces(List.of(face(12, 7, 8), face(1, 7, 8)));
        var source = new Vec3(2.25, 66.5, 2.25);
        int size = MinecraftJointWavePath.RECEPTION_BATCH_SIZE;
        var receivers = new Vec3[size];
        var outputs = new WavePathSolver.BatchOutput(size);
        var amplitudes = new double[size];
        var delays = new double[size];
        var batch = new MinecraftJointWavePath();
        var scalar = new MinecraftJointWavePath();
        for (int i = 0; i < size; i++) {
            receivers[i] = new Vec3(i % 2 == 0 ? 2.75 : 11.25, 66.5, 4.12673 + i * 0.021);
            amplitudes[i] = 0.31 + i * 0.001;
            delays[i] = (6.73 + i * 0.13) / SPEED;
        }

        for (int depth = 1; depth <= 3; depth++) {
            try (var profile = WavePathSolver.beginSearchProfiling()) {
                batch.evaluateCandidatesWithDirectBatch(geometry, resolver, prepared, source, receivers, FREQUENCY, SPEED, 1.0, 0.2, true, 3, depth, amplitudes, delays, null, 0, outputs);
                assertTrue(profile.jointTopologyGroups() > 0);
                assertTrue(profile.jointTopologyLanes() >= 2);
                assertTrue(profile.jointPhysicalNanos() > 0);
                if (depth == 1) assertEquals(0, profile.jointPhysicalInCombineNanos());
                else {
                    assertTrue(profile.jointPhysicalInCombineNanos() > 0);
                    assertTrue(profile.combineNanos() >= profile.jointPhysicalInCombineNanos());
                }
                long[] detail = profile.jointDetailTotals();
                assertEquals(1, detail[0]);
                assertTrue(detail[1] > 0);
                assertTrue(detail[2] > 0);
                assertTrue(detail[3] > 0);
                assertTrue(detail[5] > 0);
                assertTrue(detail[9] > 0);
                assertTrue(detail[10] >= detail[9]);
                assertTrue(detail[11] > 0);
                assertTrue(detail[12] > 0);
                assertTrue(detail[15] == 0 || detail[14] == detail[1]);
                assertEquals(20, detail.length);
            }

            try (var profile = WavePathSolver.beginSearchProfiling()) {
                for (int i = 0; i < size; i++) compareReception(scalar.evaluateCandidatesWithDirect(geometry, resolver, prepared, source, receivers[i], FREQUENCY, SPEED, 1.0, 0.2, true, 3, depth, amplitudes[i], delays[i]), batchResult(outputs, i));
                assertTrue(profile.jointScalarCandidates() > 0);
                assertTrue(profile.jointPhysicalNanos() > 0);
                long[] detail = profile.jointDetailTotals();
                assertEquals((profile.jointScalarCandidates() + 16) / 17, detail[0]);
                assertEquals(detail[0], detail[1]);
                assertTrue(detail[9] > 0);
                assertEquals(0, detail[11]);
                if (depth > 1) {
                    assertEquals(profile.jointPhysicalNanos(), profile.jointPhysicalInCombineNanos());
                    assertTrue(profile.combineNanos() >= profile.jointPhysicalInCombineNanos());
                }
            }
        }
    }

    @Test
    void jointLayerAdmissionPreservesSectionAndQuadrantBoundaries() {
        var whole = MinecraftRefractedWorldPathTest.slab();
        var local = MinecraftRefractedWorldPathTest.snapshot(true, -1, -1, 2, 12);
        var source = new Vec3(2.25, 66.5, 2.25);
        var receivers = new Vec3[MinecraftJointWavePath.RECEPTION_BATCH_SIZE];
        for (int i = 0; i < receivers.length; i++) receivers[i] = new Vec3(2.75, 66.5, 4.12673 + i * 0.021);
        assertNotNull(whole.jointLayerRuns(source, receivers));
        assertNotNull(local.jointLayerRuns(source, receivers));
        var random = new Random(86137L);
        double[] edges = {-1.0, Math.nextDown(0.0), 0.0, Math.nextUp(0.0), Math.nextDown(8.0), 8.0, Math.nextUp(8.0), Math.nextDown(16.0), 16.0, Double.NaN, Double.NEGATIVE_INFINITY, Double.POSITIVE_INFINITY, Integer.MIN_VALUE, Integer.MAX_VALUE};
        for (var snapshot : List.of(whole, local)) {
            for (int trial = 0; trial < 4096; trial++) {
                boolean localGroup = (trial & 1) == 0;
                double width = localGroup ? 8.0 : 16.0;
                var transmitter = new Vec3(random.nextDouble() * width, 64.0 + random.nextDouble() * width, random.nextDouble() * width);
                for (int i = 0; i < receivers.length; i++) receivers[i] = new Vec3(random.nextDouble() * width, 64.0 + random.nextDouble() * width, random.nextDouble() * width);
                int lane = trial % receivers.length;
                double edge = edges[(trial / receivers.length) % edges.length];
                var receiver = receivers[lane];
                if (trial % 5 == 0) receivers[lane] = new Vec3(edge, receiver.y, receiver.z);
                else if (trial % 5 == 1) receivers[lane] = new Vec3(receiver.x, 64.0 + edge, receiver.z);
                else if (trial % 5 == 2) receivers[lane] = new Vec3(receiver.x, receiver.y, edge);
                else if (trial % 5 == 3) transmitter = new Vec3(edge, transmitter.y, transmitter.z);
                assertSame(referenceJointLayerRuns(snapshot, transmitter, receivers), snapshot.jointLayerRuns(transmitter, receivers), "trial=" + trial);
            }
        }
    }

    private static FrequencyMaterialSectionSnapshot.LayerRuns referenceJointLayerRuns(FrequencyMaterialWorldSnapshot snapshot, Vec3 source, Vec3[] receivers) {
        var section = snapshot.sameSection(source.x, source.y, source.z, source.x, source.y, source.z);
        if (section == null || snapshot.uniformCell(section) != null || section.snapshot() == null) return null;
        for (var receiver : receivers) if (snapshot.sameSection(source.x, source.y, source.z, receiver.x, receiver.y, receiver.z) != section) return null;
        var grid = section.snapshot().grid();
        var whole = grid.layers();
        if (whole != null) return whole;
        int x = (int) Math.floor(source.x) & ~15, y = (int) Math.floor(source.y) & ~15, z = (int) Math.floor(source.z) & ~15;
        int sx = ((int) Math.floor(source.x) & 15) >>> 3, sy = ((int) Math.floor(source.y) & 15) >>> 3, sz = ((int) Math.floor(source.z) & 15) >>> 3;
        int shared = 7;
        for (var receiver : receivers) {
            if (((int) Math.floor(receiver.x) - x) >>> 3 != sx) shared &= ~1;
            if (((int) Math.floor(receiver.y) - y) >>> 3 != sy) shared &= ~2;
            if (((int) Math.floor(receiver.z) - z) >>> 3 != sz) shared &= ~4;
        }
        for (int axis = 1; axis <= 4; axis <<= 1) {
            int transverse = 7 ^ axis;
            if ((shared & transverse) != transverse) continue;
            int quadrant = axis == 1 ? sy | sz << 1 : axis == 2 ? sx | sz << 1 : sx | sy << 1;
            var region = grid.localLayers(axis, quadrant);
            if (region != null) return region;
        }
        return null;
    }

    @Test
    void localLayerProofPreservesIndependentReception() {
        var snapshot = MinecraftRefractedWorldPathTest.snapshot(true, -1, -1, 2, 12);
        var geometry = geometry(snapshot);
        var resolver = MaterialWaveAccumulatorTest.resolver();
        var source = new Vec3(2.25, 66.5, 2.25);
        var section = snapshot.sameSection(source.x, source.y, source.z, source.x, source.y, source.z);
        assertNull(snapshot.layerRuns(section));
        var prepared = WavePathSolver.prepareSurfaces(List.of(face(12, 7, 8)));
        int size = MinecraftJointWavePath.RECEPTION_BATCH_SIZE;
        var receivers = new Vec3[size];
        var amplitudes = new double[size];
        var delays = new double[size];
        var outputs = new WavePathSolver.BatchOutput(size);
        var batch = new MinecraftJointWavePath();
        var scalar = new MinecraftJointWavePath();
        for (int i = 0; i < size; i++) {
            receivers[i] = new Vec3(2.75, 66.5, 4.12673 + i * 0.021);
            amplitudes[i] = 0.31 + i * 0.001;
            delays[i] = (6.73 + i * 0.13) / SPEED;
        }

        var layers = snapshot.jointLayerRuns(source, receivers);
        assertNotNull(layers);
        assertFalse(layers.wholeSection());
        assertEquals(1, layers.axis);
        assertSame(layers, snapshot.jointLayerRuns(source, receivers));
        for (int depth = 1; depth <= 3; depth++) {
            try (var profile = WavePathSolver.beginSearchProfiling()) {
                assertTrue(batch.evaluateCandidatesWithDirectBatch(geometry, resolver, prepared, source, receivers, FREQUENCY, SPEED, 1.0, 0.2, true, 2, depth, amplitudes, delays, null, 0, outputs) > 0);
                assertTrue(profile.jointTopologyGroups() > 0);
                assertTrue(profile.jointTopologyLanes() >= 2);
            }

            for (int i = 0; i < size; i++) {
                compareReception(scalar.evaluateCandidatesWithDirect(geometry, resolver, prepared, source, receivers[i], FREQUENCY, SPEED, 1.0, 0.2, true, 2, depth, amplitudes[i], delays[i]), batchResult(outputs, i));
            }
        }

        receivers[0] = new Vec3(2.75, 66.5, 12.25);
        assertNull(snapshot.jointLayerRuns(source, receivers));
        prepared = WavePathSolver.prepareSurfaces(List.of(face(12, 7, 8), face(1, 7, 8)));
        for (int depth = 1; depth <= 3; depth++) {
            try (var profile = WavePathSolver.beginSearchProfiling()) {
                batch.evaluateCandidatesWithDirectBatch(geometry, resolver, prepared, source, receivers, FREQUENCY, SPEED, 1.0, 0.2, true, 8, depth, amplitudes, delays, null, 0, outputs);
                assertEquals(0, profile.jointTopologyGroups());
                assertTrue(profile.jointScalarCandidates() > 0);
                long[] detail = profile.jointDetailTotals();
                if (profile.jointDetailAllocated() >= 0L) {
                    assertEquals(1, detail[17]);
                    assertEquals(size, detail[18]);
                    assertTrue(detail[19] >= 0L);
                }
            }

            for (int i = 0; i < size; i++) compareReception(scalar.evaluateCandidatesWithDirect(geometry, resolver, prepared, source, receivers[i], FREQUENCY, SPEED, 1.0, 0.2, true, 8, depth, amplitudes[i], delays[i]), batchResult(outputs, i));
        }
    }

    @Test
    void singletonTopologySkipsSharedBatchDispatchAndPreservesResults() {
        var geometry = geometry(MinecraftRefractedWorldPathTest.slab());
        var resolver = MaterialWaveAccumulatorTest.resolver();
        var prepared = WavePathSolver.prepareSurfaces(List.of(face(12, 7, 8)));
        var source = new Vec3(2.25, 66.5, 2.25);
        int size = MinecraftJointWavePath.RECEPTION_BATCH_SIZE;
        var receivers = new Vec3[size];
        var outputs = new WavePathSolver.BatchOutput(size);
        var amplitudes = new double[size];
        var delays = new double[size];
        var batch = new MinecraftJointWavePath();
        var scalar = new MinecraftJointWavePath();
        for (int i = 0; i < size; i++) {
            receivers[i] = new Vec3(2.75, 66.5, 4.12673 + i * 0.021);
            amplitudes[i] = 0.31 + i * 0.001;
            delays[i] = Double.NaN;
        }

        for (int lane = 0; lane < size; lane++) {
            delays[lane] = (6.73 + lane * 0.13) / SPEED;
            try (var profile = WavePathSolver.beginSearchProfiling()) {
                batch.evaluateCandidatesWithDirectBatch(geometry, resolver, prepared, source, receivers, FREQUENCY, SPEED, 1.0, 0.2, true, 2, 1, amplitudes, delays, null, 0, outputs);
                var detail = profile.jointDetailTotals();
                assertEquals(0, profile.jointTopologyGroups());
                assertEquals(1, detail[1]);
                assertEquals(1, detail[9]);
                assertEquals(1, detail[10]);
                assertEquals(0, detail[11]);
                assertEquals(1, detail[12]);
            }
            var expected = scalar.evaluateCandidatesWithDirect(geometry, resolver, prepared, source, receivers[lane], FREQUENCY, SPEED, 1.0, 0.2, true, 2, 1, amplitudes[lane], delays[lane]);
            assertNotNull(expected);
            compareReception(expected, batchResult(outputs, lane));
            for (int i = 0; i < size; i++) if (i != lane) assertNull(batchResult(outputs, i));
            delays[lane] = Double.NaN;
        }
    }

    @Test
    void rejectedFiniteReflectionDoesNotDiscardOtherReceiverLanes() {
        var geometry = geometry(MinecraftRefractedWorldPathTest.slab());
        var resolver = MaterialWaveAccumulatorTest.resolver();
        var source = new Vec3(1.5, 66.5, 2.25);
        var rejected = new Vec3(2.5, 66.5, 6.25);
        var surface = face(12, 7, 8);
        var tiny = face(12, seed(source, rejected, surface, 0).getFirst().point().z(), 0.002);
        var prepared = WavePathSolver.prepareSurfaces(List.of(tiny));
        int size = MinecraftJointWavePath.RECEPTION_BATCH_SIZE;
        var receivers = new Vec3[size];
        var outputs = new WavePathSolver.BatchOutput(size);
        var amplitudes = new double[size];
        var delays = new double[size];
        var scalar = new MinecraftJointWavePath();
        var batch = new MinecraftJointWavePath();
        for (int i = 0; i < size; i++) {
            receivers[i] = i == 5 ? rejected : new Vec3(2.5, 66.5, 9.25 + i * 0.01);
            amplitudes[i] = 0.37;
            delays[i] = 6.73 / SPEED;
        }

        batch.evaluateCandidatesWithDirectBatch(geometry, resolver, prepared, source, receivers, FREQUENCY, SPEED, 1.0, 0.2, true, 2, 1, amplitudes, delays, null, 0, outputs);
        for (int i = 0; i < size; i++) compareReception(scalar.evaluateCandidatesWithDirect(geometry, resolver, prepared, source, receivers[i], FREQUENCY, SPEED, 1.0, 0.2, true, 2, 1, amplitudes[i], delays[i]), batchResult(outputs, i));
        assertNull(batchResult(outputs, 5));
        assertNotNull(batchResult(outputs, 6));
    }

    @Test
    void reflectionRegionSkipsJointSolverWhenConfiguredSpeedMaterialIsAbsent() {
        var resolver = MaterialWaveAccumulatorTest.resolver();
        var cache = new WaveMaterialGeometryCache();
        var airLevel = MinecraftRefractedWorldPathTest.materialLevel(false, -1, -1, -1, -1, false, false);
        var air = cache.captureReflection(airLevel, BOUNDS, resolver);
        assertTrue(air.completeGeometry());
        assertFalse(air.mayRefract());
        assertFalse(air.mayRefract());
        var slabLevel = MinecraftRefractedWorldPathTest.materialLevel(true, -1, -1, -1, -1, false, false);
        var slab = cache.captureReflection(slabLevel, BOUNDS, resolver);
        assertTrue(slab.completeGeometry());
        assertTrue(slab.mayRefract());
        assertTrue(slab.mayRefract());
        MinecraftRefractedWorldPathTest.configure(1.0, null);
        assertFalse(slab.geometryRevisionCurrent());
        var updated = cache.captureReflection(slabLevel, BOUNDS, resolver);
        assertFalse(updated.mayRefract());
    }

    @Test
    void jointWorldAndShipPathsUseExistingFiniteGeometryAndInvalidate() {
        var resolver = MaterialWaveAccumulatorTest.resolver();
        var cache = new WaveMaterialGeometryCache();
        var worldLevel = MinecraftRefractedWorldPathTest.materialLevel(true, -1, -1, 12, 4, false, false);
        var world = cache.captureReflection(worldLevel, BOUNDS, resolver);
        var prepared = world.preparedSurfaces();
        var a = new Vec3(1.5, 66.5, 2.25);
        var b = new Vec3(2.5, 66.5, 6.25);
        var raw = world.rawSurfaces();
        int index = -1;
        for (int i = 0; i < raw.size(); i++) {
            var surface = raw.get(i);
            var center = surface.center();
            if (center.x() == 12.0 && center.y() == 66.5 && center.z() == 4.5 && surface.normal().x() == 1.0) { index = i; break; }
        }
        assertTrue(index >= 0);
        var work = new MinecraftJointWavePath();
        var result = new MinecraftJointWavePath.Result();
        assertTrue(work.evaluate(new MinecraftJointWavePath.Geometry(world.snapshot(), world, BOUNDS, List.of()), resolver, prepared, a, b, seed(a, b, raw.get(index), index), FREQUENCY, SPEED, true, result));
        assertEquals(5, result.crossingCount());
        assertEquals(0.5, result.reflectionCoefficient(), 1.0e-12);
        var airLevel = MinecraftRefractedWorldPathTest.materialLevel(false, -1, -1, -1, -1, false, false);
        var air = cache.captureReflection(airLevel, BOUNDS, resolver);
        var shipLevel = MinecraftRefractedWorldPathTest.materialLevel(true, -1, -1, -1, -1, false, false);
        var shipEntry = cache.captureShip(shipLevel, BOUNDS, resolver);
        var random = new Random(812);
        var independent = new MinecraftJointWavePath();
        independent.useMovingReuse(false);
        var expected = new MinecraftJointWavePath.Result();
        var shipSource = new Object();
        int reused = 0;
        MinecraftJointWavePath.Geometry geometry = null;
        for (int i = 0; i < 64; i++) {
            var pose = new Pose3d();
            pose.position().set(7.5, 66.5, 7.5);
            pose.rotationPoint().set(7.5, 66.5, 7.5);
            pose.orientation().rotationY(0.6 * random.nextDouble() - 0.3);
            pose.scale().set(0.8 + 0.2 * random.nextDouble(), 1.0, 0.8 + 0.2 * random.nextDouble());
            var ship = new MinecraftJointWavePath.Ship(shipSource, pose, BOUNDS, shipEntry);
            geometry = new MinecraftJointWavePath.Geometry(air.snapshot(), air, BOUNDS, List.of(ship));
            a = pose.transformPosition(new Vec3(1.5, 66.5, 2.25));
            b = pose.transformPosition(new Vec3(2.5, 66.5, 6.25));
            var surface = WaveReceptionReflection.transformSurface(face(12, 7, 8), pose);
            prepared = WavePathSolver.prepareSurfaces(List.of(surface));
            for (int lane = 0; lane < 8; lane++) {
                b = pose.transformPosition(new Vec3(2.5, 66.5 + lane * 0.001, 6.25 + lane * 0.001));
                var pathSeed = seed(a, b, surface, 0);
                assertTrue(independent.evaluate(geometry, resolver, prepared, a, b, pathSeed, FREQUENCY, SPEED, true, expected));
                assertTrue(work.evaluate(geometry, resolver, prepared, a, b, pathSeed, FREQUENCY, SPEED, true, result));
                assertEquals(5, result.crossingCount());
                assertEquals(expected.distance(), result.distance(), 1e-8);
                assertEquals(expected.delaySeconds(), result.delaySeconds(), 1e-16);
                assertEquals(expected.attenuationDb(), result.attenuationDb(), 1e-8);
                assertEquals(expected.amplitudeFactor(), result.amplitudeFactor(), 1e-8);
                for (int j = 0; j < result.crossingCount(); j++) {
                    assertEquals(expected.x(j), result.x(j), 1e-8);
                    assertEquals(expected.y(j), result.y(j), 1e-8);
                    assertEquals(expected.z(j), result.z(j), 1e-8);
                }
                if (result.preparedGeometryReused()) reused++;
            }
        }
        assertTrue(reused > 0);
        cache.invalidate(shipLevel);
        assertFalse(work.evaluate(geometry, resolver, prepared, a, b, List.of(), FREQUENCY, SPEED, true, result));
        assertFalse(result.valid());
    }

    @Test
    void preparedBandPathMatchesIndependentMixedSolutions() {
        var curve = new FrequencyMaterialFrequencyCurve(new double[]{FREQUENCY * 0.8, FREQUENCY, FREQUENCY * 1.2}, new double[]{0.7, 1.0, 1.3});
        MinecraftRefractedWorldPathTest.configure(0.5, curve);
        var geometry = geometry(MinecraftRefractedWorldPathTest.slab());
        var resolver = MaterialWaveAccumulatorTest.resolver();
        var surface = face(12.0, 7.0, 8.0);
        var prepared = WavePathSolver.prepareSurfaces(List.of(surface));
        var source = new Vec3(2.5, 66.5, 2.5);
        var receiver = new Vec3(2.5, 66.5, 9.5);
        var bounces = seed(source, receiver, surface, 0);
        var work = new MinecraftJointWavePath();
        var result = new MinecraftJointWavePath.Result();
        var signal = new FrequencySignal(FREQUENCY, 2.0, 0.7, SPEED);
        assertTrue(work.evaluate(geometry, resolver, prepared, source, receiver, bounces, FREQUENCY, SPEED, true, result));
        var band = StationaryBandPath.prepare(geometry, source, receiver, result, signal);
        assertNotNull(band);
        for (int i = 0; i <= 16; i++) {
            double hz = FREQUENCY * (0.8 + 0.025 * i);
            assertTrue(work.evaluate(geometry, resolver, prepared, source, receiver, bounces, hz, SPEED, true, result));
            assertEquals(result.amplitude(signal.amplitude()), band.amplitudeAt(hz), 1.0e-12);
            assertEquals(result.delaySeconds(), band.delay(), 1.0e-16);
            assertEquals(result.phaseOffset(signal.phaseRadians()), band.phase(), 1.0e-12);
        }
    }

    @Test
    void selectedPhysicalArrivalsExposeAllSolvedCrossings() {
        var geometry = geometry(MinecraftRefractedWorldPathTest.slab());
        var resolver = MaterialWaveAccumulatorTest.resolver();
        var surface = face(12, 7, 8);
        var prepared = WavePathSolver.prepareSurfaces(List.of(surface));
        var source = new Vec3(2.5, 66.5, 2.5);
        var receiver = new Vec3(2.5, 66.5, 9.5);
        var work = new MinecraftJointWavePath();
        var expected = new MinecraftJointWavePath.Result();
        assertTrue(work.evaluate(geometry, resolver, prepared, source, receiver, seed(source, receiver, surface, 0), FREQUENCY, SPEED, true, expected));
        int[] selected = {0};
        assertTrue(work.visitPhysicalSpectralCandidates(geometry, resolver, prepared, source, receiver, FREQUENCY, SPEED, 2.0, 0.7, 2, 1, null, null, false, hz -> true, result -> {
            selected[0]++;
            assertEquals(5, result.crossingCount());
            for (int i = 0; i < result.crossingCount(); i++) {
                assertEquals(expected.x(i), result.x(i), 1.0e-10);
                assertEquals(expected.y(i), result.y(i), 1.0e-10);
                assertEquals(expected.z(i), result.z(i), 1.0e-10);
                assertEquals(expected.reflection(i), result.reflection(i));
            }
            assertEquals(expected.amplitude(2.0), result.amplitude(2.0), 1.0e-12);
            assertEquals(expected.delaySeconds(), result.delaySeconds(), 1.0e-16);
        }));
        assertEquals(1, selected[0]);
    }


    @Test
    void failedMovingJointSearchSkipsDiscardedSolvesWithoutSkippingBandCollection() {
        var geometry = geometry(MinecraftRefractedWorldPathTest.snapshot(false, -1, -1, -1, -1));
        var resolver = MaterialWaveAccumulatorTest.resolver();
        var prepared = WavePathSolver.prepareSurfaces(List.of(face(17, 7, 8), face(18, 7, 8)));
        var a = new Vec3(2.25, 66.5, 2.25);
        var b = new Vec3(2.75, 66.5, 5.75);
        var tx = new com.krimzik.spectra.api.motion.FrequencyMotionSnapshot(a.x, a.y, a.z, 1, 0, 0);
        var rx = new com.krimzik.spectra.api.motion.FrequencyMotionSnapshot(b.x, b.y, b.z, 0, 0, 0);
        var work = new MinecraftJointWavePath();
        var trace = new MinecraftJointWavePath.Profile(true);
        assertFalse(work.visitProfiledSpectralCandidates(geometry, resolver, prepared, a, b, FREQUENCY, SPEED, 1.0, 0.0, 8, 1, tx, rx, true, trace));
        assertEquals(1, trace.candidateAttempts);
        assertEquals(1, trace.candidateRejected);
        assertTrue(trace.skippedAfterRejection > 0);
        trace.reset();
        try (var band = FrequencyMaterialRules.beginMovingBand(FREQUENCY * 0.9, FREQUENCY * 1.1)) {
            assertFalse(work.visitProfiledSpectralCandidates(geometry, resolver, prepared, a, b, FREQUENCY, SPEED, 1.0, 0.0, 8, 1, tx, rx, true, trace));
            assertTrue(trace.candidateAttempts > 1);
            assertEquals(trace.candidateAttempts, trace.candidateRejected);
            assertEquals(0, trace.skippedAfterRejection);
        }
    }
}
