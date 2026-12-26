package com.krimzik.spectra.api.material;

import com.krimzik.spectra.api.FrequencySignal;
import com.krimzik.spectra.api.FrequencyEngine.VisualPath;
import com.krimzik.spectra.api.motion.FrequencyMotionSnapshot;
import com.krimzik.spectra.math.WavePathGeometry;
import com.krimzik.spectra.math.WaveMultipathMath;
import com.krimzik.spectra.math.WavePathSolver;
import com.krimzik.spectra.propagation.geometry.SegmentAabbClip;
import com.sun.management.ThreadMXBean;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.lang.management.ManagementFactory;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Locale;
import java.util.Random;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.mockStatic;

class WaveDiffractionSnapshotTest {
    private static final double FREQUENCY = 915000000.0, SPEED = 299792458.0;
    private static final WaveMaterialGeometryCache.Bounds BOUNDS = new WaveMaterialGeometryCache.Bounds(0, 65, 0, 15, 78, 15);
    private static final Vec3 SOURCE = new Vec3(6.5, 70.5, 3.25), RECEIVER = new Vec3(3.25, 70.5, 6.5);
    private static final WavePathGeometry.Point CORNER = new WavePathGeometry.Point(4, 70.5, 4);
    private boolean enabled;
    private static volatile double checksum;

    @BeforeEach
    void setup() {
        enabled = FrequencyMaterialAttenuation.enabled();
        FrequencyMaterialAttenuation.setEnabled(true);
        MinecraftRefractedWorldPathTest.configure(0.5, null);
    }

    @AfterEach
    void cleanup() {
        FrequencyMaterialAttenuation.setEnabled(enabled);
        FrequencyMaterialRules.replaceOverrides(List.of());
    }

    private static WaveReceptionReflection.Capture capture(boolean obstacle) {
        return capture(obstacle, -1);
    }

    private static WaveReceptionReflection.Capture capture(boolean obstacle, long motionTick) {
        return capture(obstacle ? 5 : -1, obstacle ? 3 : -1, motionTick);
    }

    private static WaveReceptionReflection.Capture capture(int obstacleX, int obstacleZ, long motionTick) {
        var level = MinecraftRefractedWorldPathTest.materialLevel(true, -1, -1, obstacleX, obstacleZ, true, false);
        var cache = new WaveMaterialGeometryCache();
        var resolver = MaterialWaveAccumulatorTest.resolver();
        var entry = cache.acquire(level, BOUNDS, BOUNDS, resolver, FREQUENCY).entry();
        assertNotNull(entry);
        return new WaveReceptionReflection.Capture(entry, BOUNDS, List.of(), motionTick, resolver);
    }

    @Test
    void obstructedDirectPathProducesAVisibleCornerArrival() {
        var capture = capture(false);
        var points = new ArrayList<WavePathGeometry.Point>();
        var signal = new FrequencySignal(FREQUENCY, 1.0, 0.0, SPEED);
        assertTrue(capture.visitStationaryDiffractionCandidates(SOURCE, RECEIVER, signal, (point, amplitude, delay, phase) -> {
            assertTrue(amplitude > 0.0 && Double.isFinite(amplitude));
            assertTrue(delay > SOURCE.distanceTo(RECEIVER) / SPEED);
            assertTrue(Double.isFinite(phase));
            points.add(point);
        }));
        assertTrue(points.contains(CORNER));
        points.clear();
        assertTrue(capture.visitStationaryDiffractionCandidates(SOURCE, new Vec3(3.25, 70.5, 2.5), signal, (point, amplitude, delay, phase) -> points.add(point)));
        assertTrue(points.isEmpty());
    }

    @Test
    void selectedVisualDiffractionMatchesReceptionArrivals() {
        try (var config = mockStatic(FrequencyMaterialConfig.class, CALLS_REAL_METHODS)) {
            config.when(FrequencyMaterialConfig::diffractionEnabled).thenReturn(true);
            config.when(FrequencyMaterialConfig::maxDiffractionEdges).thenReturn(2);
            var capture = capture(false, 0);
            var signal = new FrequencySignal(FREQUENCY, 1.0, 0.3, SPEED);
            var tx = new FrequencyMotionSnapshot(SOURCE.x, SOURCE.y, SOURCE.z, 0, 0, 0);
            var rx = new FrequencyMotionSnapshot(RECEIVER.x, RECEIVER.y, RECEIVER.z, 0, 0, 0);
            record Component(double frequency, double amplitude, double delay, double phase) {}
            for (int limit : new int[]{2, 4, 8}) {
                var normal = new ArrayList<Component>();
                var visual = new ArrayList<Component>();
                var interactions = new ArrayList<Integer>();
                assertTrue(capture.forEachReceptionDiffractionComponent(tx, rx, signal, limit, false, ignored -> true, (f, a, d, phase) -> normal.add(new Component(f, a, d, phase))));
                assertTrue(capture.forEachVisualDiffractionComponent(tx, rx, signal, limit, false, ignored -> true, (points, kinds, f, a, d, phase) -> {
                    assertFalse(points.isEmpty());
                    assertNotEquals(0, kinds);
                    visual.add(new Component(f, a, d, phase));
                    interactions.add(kinds);
                }));
                assertFalse(normal.isEmpty());
                assertEquals(normal.size(), visual.size());
                for (int i = 0; i < normal.size(); i++) {
                    assertEquals(normal.get(i).frequency(), visual.get(i).frequency(), 1.0e-5);
                    assertEquals(normal.get(i).amplitude(), visual.get(i).amplitude(), 1.0e-10);
                    assertEquals(normal.get(i).delay(), visual.get(i).delay(), 1.0e-15);
                    assertEquals(normal.get(i).phase(), visual.get(i).phase(), 1.0e-8);
                }
                if (limit == 8) assertTrue(interactions.stream().anyMatch(kinds -> (kinds & VisualPath.DIFFRACTION) != 0));
            }
        }
    }

    @Test
    void additionalObstructionRejectsTheOriginalCorner() {
        var capture = capture(true);
        var points = new ArrayList<WavePathGeometry.Point>();
        var signal = new FrequencySignal(FREQUENCY, 1.0, 0.0, SPEED);
        assertTrue(capture.visitStationaryDiffractionCandidates(SOURCE, RECEIVER, signal, (point, amplitude, delay, phase) -> points.add(point)));
        assertFalse(points.contains(CORNER));
    }
    @Test
    void stationaryMixedReceptionMatchesCapturedArrivalReference() {
        var capture = capture(false);
        var signal = new FrequencySignal(FREQUENCY, 2.0, 0.3, SPEED);
        double sourceAmplitude = 0.7, directAmplitude = 0.01, directDelay = SOURCE.distanceTo(RECEIVER) / SPEED;
        var scaled = new FrequencySignal(FREQUENCY, sourceAmplitude, signal.phaseRadians(), SPEED);
        var surfaces = capture.preparedSurfaces();
        assertNotNull(surfaces);
        record Arrival(double amplitude, double delay, double phase) {}
        for (int limit = 1; limit <= 8; limit++) {
            var arrivals = new ArrayList<Arrival>();
            capture.forEachStationaryBandComponent(surfaces, SOURCE, RECEIVER, scaled, limit, false, (frequency, amplitude, delay, phase) -> arrivals.add(new Arrival(amplitude, delay, phase)));
            int reflected = arrivals.size();
            assertTrue(capture.visitStationaryDiffractionCandidates(SOURCE, RECEIVER, scaled, (edge, amplitude, delay, phase) -> arrivals.add(new Arrival(amplitude, delay, phase))));
            assertTrue(arrivals.size() > reflected);
            arrivals.sort(Comparator.comparingDouble(Arrival::amplitude).reversed());
            var accumulator = new WaveMultipathMath.Accumulator();
            accumulator.add(directAmplitude, FREQUENCY, directDelay, signal.phaseRadians());
            for (int i = 0; i < Math.min(limit - 1, arrivals.size()); i++) {
                var arrival = arrivals.get(i);
                accumulator.add(arrival.amplitude(), FREQUENCY, arrival.delay(), arrival.phase());
            }

            var expected = WavePathSolver.finishReception(accumulator);
            for (int repeat = 0; repeat < 3; repeat++) {
                var actual = capture.evaluateStationaryDiffractionReception(SOURCE, RECEIVER, signal, sourceAmplitude, directAmplitude, directDelay, limit, false);
                assertNotNull(actual);
                assertEquals(expected.paths(), actual.paths());
                assertEquals(expected.amplitude(), actual.amplitude(), 1.0e-13);
                assertEquals(expected.phaseRadians(), actual.phaseRadians(), 1.0e-12);
                assertEquals(expected.power(), actual.power(), 1.0e-13);
            }
        }

        assertNotNull(capture.evaluateStationaryDiffractionReception(SOURCE, RECEIVER, signal, sourceAmplitude, directAmplitude, directDelay, 1, true));
        var broadband = new FrequencySignal(FREQUENCY, 2.0, 0.3, SPEED, 10000.0);
        assertNull(capture.evaluateStationaryDiffractionReception(SOURCE, RECEIVER, broadband, sourceAmplitude, directAmplitude, directDelay, 8, false));
    }

    @Test
    void optInReceptionUsesSharedPathBudgetAndPreservesDisabledReception() {
        var signal = new FrequencySignal(FREQUENCY, 0.7, 0.3, SPEED);
        double directDelay = SOURCE.distanceTo(RECEIVER) / SPEED;
        WaveReceptionReflection.Capture enabledCapture, disabledCapture;
        try (var config = mockStatic(FrequencyMaterialConfig.class, CALLS_REAL_METHODS)) {
            config.when(FrequencyMaterialConfig::diffractionEnabled).thenReturn(false);
            disabledCapture = capture(false, 0);
            config.when(FrequencyMaterialConfig::diffractionEnabled).thenReturn(true);
            config.when(FrequencyMaterialConfig::maxDiffractionEdges).thenReturn(1);
            enabledCapture = capture(false, 0);
        }

        assertTrue(enabledCapture.diffractionEnabled());
        assertFalse(disabledCapture.diffractionEnabled());
        assertTrue(enabledCapture.mayHaveStationaryDiffraction(SOURCE, RECEIVER, FREQUENCY));
        assertFalse(disabledCapture.mayHaveStationaryDiffraction(SOURCE, RECEIVER, FREQUENCY));
        assertFalse(enabledCapture.mayHaveStationaryDiffraction(SOURCE, new Vec3(3.25, 70.5, 2.5), FREQUENCY));
        var tx = new FrequencyMotionSnapshot(SOURCE.x, SOURCE.y, SOURCE.z, 0, 0, 0);
        var rx = new FrequencyMotionSnapshot(RECEIVER.x, RECEIVER.y, RECEIVER.z, 0, 0, 0);
        var surfaces = enabledCapture.preparedSurfaces();
        for (int limit = 1; limit <= 8; limit++) {
            var production = new WaveArrivalSelection();
            assertTrue(enabledCapture.profileDiffraction(SOURCE, RECEIVER, tx, rx, signal, limit, false, true, true, true, production, new WaveDiffractionPairs.Workspace(), null, WaveDiffractionPairs.Model.PRODUCTION));
            var expected = production.combine(FREQUENCY, 0.0, directDelay, signal.phaseRadians());
            var actual = enabledCapture.evaluateReception(surfaces, SOURCE, RECEIVER, signal, signal.amplitude(), 0.0, directDelay, limit, false);
            assertEquals(expected.paths(), actual.paths());
            assertEquals(expected.amplitude(), actual.amplitude(), 1.0e-13);
            assertEquals(expected.phaseRadians(), actual.phaseRadians(), 1.0e-12);
            assertTrue(actual.paths() <= limit - 1);
            if (limit > 1) assertTrue(actual.amplitude() > 0.0);
            var reference = new ArrayList<Component>();
            production.forEachSpectral((f, a, d, p) -> reference.add(new Component(f, a, d, p)));
            var received = new ArrayList<Component>();
            assertEquals(limit > 1, enabledCapture.forEachReceptionDiffractionComponent(tx, rx, signal, limit, false, ignored -> true, (f, a, d, p) -> received.add(new Component(f, a, d, p))));
            assertEquals(reference, received);
        }

        assertFalse(disabledCapture.forEachReceptionDiffractionComponent(tx, rx, signal, 8, false, ignored -> true, (f, a, d, p) -> fail("Disabled diffraction")));
        var disabledSurfaces = disabledCapture.preparedSurfaces();
        var expected = disabledCapture.evaluate(disabledSurfaces, SOURCE, RECEIVER, signal, signal.amplitude(), 0.0, directDelay, 8);
        assertEquals(expected, disabledCapture.evaluateReception(disabledSurfaces, SOURCE, RECEIVER, signal, signal.amplitude(), 0.0, directDelay, 8, false));
        var broadband = new FrequencySignal(FREQUENCY, 0.7, 0.3, SPEED, 1000);
        assertFalse(enabledCapture.forEachReceptionDiffractionComponent(tx, rx, broadband, 8, false, ignored -> true, (f, a, d, p) -> fail("Broadband diffraction not enabled")));
    }

    @Test
    void productionStationaryArrivalCachePreservesExactResultsAndPhase() {
        try (var config = mockStatic(FrequencyMaterialConfig.class, CALLS_REAL_METHODS)) {
            config.when(FrequencyMaterialConfig::diffractionEnabled).thenReturn(true);
            config.when(FrequencyMaterialConfig::maxDiffractionEdges).thenReturn(2);
            var level = MinecraftRefractedWorldPathTest.materialLevel(true, -1, -1, -1, -1, true, false);
            var cache = new WaveMaterialGeometryCache();
            var resolver = MaterialWaveAccumulatorTest.resolver();
            var entry = cache.acquire(level, BOUNDS, BOUNDS, resolver, FREQUENCY).entry();
            assertNotNull(entry);
            var capture = new WaveReceptionReflection.Capture(entry, BOUNDS, List.of(), 0, resolver);
            var tx = new FrequencyMotionSnapshot(SOURCE.x, SOURCE.y, SOURCE.z, 0, 0, 0);
            var rx = new FrequencyMotionSnapshot(RECEIVER.x, RECEIVER.y, RECEIVER.z, 0, 0, 0);
            var selection = new WaveArrivalSelection();
            var workspace = new WaveDiffractionPairs.Workspace();
            for (double phase : new double[]{0.31, -0.7}) {
                var signal = new FrequencySignal(FREQUENCY, 1.0, phase, SPEED);
                cache.useStationaryPaths(false);
                assertTrue(capture.profileDiffraction(SOURCE, RECEIVER, tx, rx, signal, 8, false, true, true, true, selection, workspace, null, WaveDiffractionPairs.Model.PRODUCTION));
                assertFalse(selection.profileDiffractionCacheHit);
                var expected = new ArrayList<Component>();
                selection.forEachSpectral((f, a, d, p) -> expected.add(new Component(f, a, d, p)));
                assertFalse(expected.isEmpty());
                cache.useStationaryPaths(true);
                for (int repeat = 0; repeat < 3; repeat++) {
                    assertTrue(capture.profileDiffraction(SOURCE, RECEIVER, tx, rx, signal, 8, false, true, true, true, selection, workspace, null, WaveDiffractionPairs.Model.PRODUCTION));
                    assertEquals(repeat > 0, selection.profileDiffractionCacheHit);
                    var actual = new ArrayList<Component>();
                    selection.forEachSpectral((f, a, d, p) -> actual.add(new Component(f, a, d, p)));
                    assertEquals(expected, actual);
                }
            }
        }
    }

    @Test
    void productionCoupledAndStationaryBandSamplesShareProfileSelection() {
        try (var config = mockStatic(FrequencyMaterialConfig.class, CALLS_REAL_METHODS)) {
            config.when(FrequencyMaterialConfig::diffractionEnabled).thenReturn(true);
            config.when(FrequencyMaterialConfig::maxDiffractionEdges).thenReturn(2);
            var capture = capture(11, 8, 0);
            var from = new Vec3(3.5, 70.5, 0.25);
            var to = new Vec3(15.25, 70.5, 12.0);
            var tx = new FrequencyMotionSnapshot(from.x, from.y, from.z, 0, 0, 0);
            var rx = new FrequencyMotionSnapshot(to.x, to.y, to.z, 0, 0, 0);
            var selection = new WaveArrivalSelection();
            var workspace = new WaveDiffractionPairs.Workspace();
            assertTrue(capture.mayHaveStationaryDiffraction(from, to, FREQUENCY));
            for (double hz : new double[]{FREQUENCY * 0.95, FREQUENCY, FREQUENCY * 1.05}) {
                var signal = new FrequencySignal(hz, 1.0, 0.31, SPEED);
                for (int limit : new int[]{2, 4, 8}) {
                    assertTrue(capture.profileDiffraction(from, to, tx, rx, signal, limit, false, true, true, true, selection, workspace, null, WaveDiffractionPairs.Model.PRODUCTION));
                    var expected = new ArrayList<Component>();
                    selection.forEachSpectral((f, a, d, p) -> expected.add(new Component(f, a, d, p)));
                    var actual = new ArrayList<Component>();
                    assertTrue(capture.forEachReceptionDiffractionBandComponent(from, to, signal, limit, false, (f, a, d, p) -> actual.add(new Component(f, a, d, p))));
                    assertEquals(expected, actual);
                    actual.clear();
                    assertTrue(capture.forEachReceptionDiffractionComponent(tx, rx, signal, limit, false, ignored -> true, (f, a, d, p) -> actual.add(new Component(f, a, d, p))));
                    assertEquals(expected, actual);
                    assertTrue(actual.size() <= limit - 1);
                }
            }
        }
    }

    @Test
    void stationaryBandReflectionReusesCapturedPaths() {
        var level = MinecraftRefractedWorldPathTest.materialLevel(true, -1, -1, 0, 5, true, false);
        var cache = new WaveMaterialGeometryCache();
        var resolver = MaterialWaveAccumulatorTest.resolver();
        var entry = cache.acquire(level, BOUNDS, BOUNDS, resolver, FREQUENCY).entry();
        var capture = new WaveReceptionReflection.Capture(entry, BOUNDS, List.of(), -1L, resolver);
        var surfaces = capture.preparedSurfaces();
        assertNotNull(surfaces);
        var source = new Vec3(6.5, 70.5, 2.5);
        for (double hz : new double[]{FREQUENCY - 1000000, FREQUENCY, FREQUENCY + 1000000}) {
            var signal = new FrequencySignal(hz, 0.7, 0.3, SPEED);
            var expected = new ArrayList<Component>();
            cache.useStationaryPaths(false);
            capture.forEachStationaryBandComponent(surfaces, source, RECEIVER, signal, 8, false, (f, a, d, p) -> expected.add(new Component(f, a, d, p)));
            assertFalse(expected.isEmpty());
            cache.useStationaryPaths(true);
            var actual = new ArrayList<Component>();
            capture.forEachStationaryBandComponent(surfaces, source, RECEIVER, signal, 8, false, (f, a, d, p) -> actual.add(new Component(f, a, d, p)));
            assertEquals(expected, actual);
            long hits = cache.stationaryPathStats().hits();
            actual.clear();
            capture.forEachStationaryBandComponent(surfaces, source, RECEIVER, signal, 8, false, (f, a, d, p) -> actual.add(new Component(f, a, d, p)));
            assertEquals(expected, actual);
            assertEquals(hits + 1, cache.stationaryPathStats().hits());
        }
    }

    @Test
    void stationaryBandJointReflectionReusesSpectralPaths() {
        try (var config = mockStatic(FrequencyMaterialConfig.class, CALLS_REAL_METHODS)) {
            config.when(FrequencyMaterialConfig::maxReflectionBounces).thenReturn(1);
            var level = MinecraftRefractedWorldPathTest.materialLevel(true, -1, -1, 0, 5, true, false);
            var cache = new WaveMaterialGeometryCache();
            var resolver = MaterialWaveAccumulatorTest.resolver();
            var entry = cache.acquire(level, BOUNDS, BOUNDS, resolver, FREQUENCY).entry();
            var capture = new WaveReceptionReflection.Capture(entry, BOUNDS, List.of(), 0L, resolver);
            var surfaces = capture.preparedSurfaces();
            assertNotNull(surfaces);
            var source = new Vec3(6.5, 70.5, 2.5);
            var signal = new FrequencySignal(FREQUENCY, 0.7, 0.3, SPEED);
            var expected = new ArrayList<Component>();
            cache.useStationaryPaths(false);
            capture.forEachStationaryBandComponent(surfaces, source, RECEIVER, signal, 8, true, (f, a, d, p) -> expected.add(new Component(f, a, d, p)));
            assertFalse(expected.isEmpty());
            cache.useStationaryPaths(true);
            var actual = new ArrayList<Component>();
            capture.forEachStationaryBandComponent(surfaces, source, RECEIVER, signal, 8, true, (f, a, d, p) -> actual.add(new Component(f, a, d, p)));
            assertEquals(expected, actual);
            assertTrue(cache.jointPathSummary().startsWith("hits=0 misses=1 "));
            actual.clear();
            capture.forEachStationaryBandComponent(surfaces, source, RECEIVER, signal, 8, true, (f, a, d, p) -> actual.add(new Component(f, a, d, p)));
            assertEquals(expected, actual);
            assertTrue(cache.jointPathSummary().startsWith("hits=1 misses=1 "));
        }
    }

    @Test
    void jointDiffractionBatchPreservesSharedPathLimitsAndCacheReplay() {
        var signal = new FrequencySignal(FREQUENCY, 0.7, 0.3, SPEED);
        int size = MinecraftJointWavePath.RECEPTION_BATCH_SIZE;
        var receivers = new Vec3[size];
        var amplitudes = new double[size];
        var delays = new double[size];
        for (int i = 0; i < size; i++) {
            receivers[i] = RECEIVER.add(0.0, 0.01 * i, 0.0);
            amplitudes[i] = i % 2 == 0 ? 0.0 : 0.01;
            delays[i] = SOURCE.distanceTo(receivers[i]) / SPEED;
        }
        try (var config = mockStatic(FrequencyMaterialConfig.class, CALLS_REAL_METHODS)) {
            config.when(FrequencyMaterialConfig::diffractionEnabled).thenReturn(true);
            for (int edges : new int[]{1, 2}) for (int bounces : new int[]{1, 3}) {
                config.when(FrequencyMaterialConfig::maxDiffractionEdges).thenReturn(edges);
                config.when(FrequencyMaterialConfig::maxReflectionBounces).thenReturn(bounces);
                var scalar = capture(false);
                var batched = capture(false);
                var surfaces = batched.preparedSurfaces();
                assertTrue(batched.supportsJointReceptionBatch(surfaces, true));
                assertFalse(batched.supportsJointReceptionBatch(surfaces, false));
                assertTrue(batched.mayHaveStationaryDiffraction(SOURCE, RECEIVER, FREQUENCY));
                var output = new WavePathSolver.BatchOutput(size);
                for (int limit : new int[]{2, 4, 8}) {
                    var expected = new WavePathSolver.Result[size];
                    for (int i = 0; i < size; i++) expected[i] = scalar.evaluateReception(scalar.preparedSurfaces(), SOURCE, receivers[i], signal, signal.amplitude(), amplitudes[i], delays[i], limit, true);
                    for (int repeat = 0; repeat < 3; repeat++) {
                        batched.evaluateJointReceptionBatch(surfaces, SOURCE, receivers, signal, amplitudes, delays, limit, null, 0, output);
                        for (int i = 0; i < size; i++) {
                            assertEquals(expected[i].paths(), output.pathsAt(i));
                            assertEquals(expected[i].amplitude(), output.amplitudeAt(i), 1.0e-10);
                            assertEquals(expected[i].power(), output.powerAt(i), 1.0e-10);
                            assertEquals(0.0, Math.IEEEremainder(expected[i].phaseRadians() - output.phaseAt(i), 2.0 * Math.PI), 1.0e-8);
                        }
                    }
                }
                double original = amplitudes[0];
                amplitudes[0] = Double.NaN;
                batched.evaluateJointReceptionBatch(surfaces, SOURCE, receivers, signal, amplitudes, delays, 8, null, 0, output);
                assertEquals(-1, output.pathsAt(0));
                assertTrue(output.pathsAt(1) >= 0);
                amplitudes[0] = original;
                batched.evaluateJointReceptionBatch(surfaces, SOURCE, receivers, signal, amplitudes, delays, 8, null, 0, output);
                assertTrue(output.pathsAt(0) >= 0);
            }
        }
    }

    @Test
    void cachedCornerBatchRetainsVerifiedScalarFallbacks() {
        try (var config = mockStatic(FrequencyMaterialConfig.class, CALLS_REAL_METHODS)) {
            config.when(FrequencyMaterialConfig::diffractionEnabled).thenReturn(true);
            config.when(FrequencyMaterialConfig::maxDiffractionEdges).thenReturn(2);
            config.when(FrequencyMaterialConfig::maxReflectionBounces).thenReturn(3);
            var scalar = capture(false, 0L);
            var batched = capture(false, 0L);
            var surfaces = batched.preparedSurfaces();
            var geometry = batched.jointGeometry();
            var cache = geometry.world.jointPaths(surfaces, geometry.bounds);
            assertNotNull(cache);
            var scalarGeometry = scalar.jointGeometry();
            var scalarCache = scalarGeometry.world.jointPaths(scalar.preparedSurfaces(), scalarGeometry.bounds);
            assertNotNull(scalarCache);
            scalarCache.setEnabled(false);
            var signal = new FrequencySignal(FREQUENCY, 0.7, 0.3, SPEED);
            int size = MinecraftJointWavePath.RECEPTION_BATCH_SIZE;
            var receivers = new Vec3[size];
            var amplitudes = new double[size];
            var delays = new double[size];
            var expected = new WavePathSolver.Result[size];
            for (int lane = 0; lane < size; lane++) {
                receivers[lane] = RECEIVER.add(0.0, 0.01 * lane, 0.0);
                delays[lane] = SOURCE.distanceTo(receivers[lane]) / SPEED;
                expected[lane] = scalar.evaluateReception(scalar.preparedSurfaces(), SOURCE, receivers[lane], signal, signal.amplitude(), amplitudes[lane], delays[lane], 8, true);
            }
            assertFalse(batched.supportsJointReceptionGroup(SOURCE, receivers));
            var output = new WavePathSolver.BatchOutput(size);
            for (int repeat = 0; repeat < 8; repeat++) {
                assertEquals(0, batched.evaluateJointReceptionBatch(surfaces, SOURCE, receivers, signal, amplitudes, delays, 8, null, 0, output));
                for (int lane = 0; lane < size; lane++) {
                    assertEquals(expected[lane].paths(), output.pathsAt(lane));
                    assertEquals(expected[lane].amplitude(), output.amplitudeAt(lane), 1.0e-10);
                    assertEquals(expected[lane].power(), output.powerAt(lane), 1.0e-10);
                    assertEquals(0.0, Math.IEEEremainder(expected[lane].phaseRadians() - output.phaseAt(lane), 2.0 * Math.PI), 1.0e-8);
                }
            }
            assertTrue(cacheCount(cache.summary(), "diffractionFallbackStores") > 0L);
            assertTrue(cacheCount(cache.summary(), "diffractionFallbackHits") > 0L);
            String before = cache.summary();
            batched.evaluateJointReceptionBatch(surfaces, SOURCE, receivers, signal, amplitudes, delays, 8, null, 0, output);
            String after = cache.summary();
            long warmHits = cacheCount(after, "diffractionHits") - cacheCount(before, "diffractionHits");
            assertEquals(cacheCount(before, "diffractionStores"), warmHits);
            assertTrue(warmHits > size / 2);
            assertEquals(size - warmHits, cacheCount(after, "diffractionMisses") - cacheCount(before, "diffractionMisses"));
            assertEquals(cacheCount(before, "diffractionFallbackStores"), cacheCount(after, "diffractionFallbackHits") - cacheCount(before, "diffractionFallbackHits"));
            for (int lane = 0; lane < size; lane++) {
                var result = batched.evaluateReception(surfaces, SOURCE, receivers[lane], signal, signal.amplitude(), amplitudes[lane], delays[lane], 8, true);
                assertEquals(expected[lane].paths(), result.paths());
                assertEquals(expected[lane].amplitude(), result.amplitude(), 1.0e-10);
                assertEquals(expected[lane].power(), result.power(), 1.0e-10);
                assertEquals(0.0, Math.IEEEremainder(expected[lane].phaseRadians() - result.phaseRadians(), 2.0 * Math.PI), 1.0e-8);
            }
            assertTrue(cacheCount(cache.summary(), "diffractionHits") - cacheCount(after, "diffractionHits") >= warmHits);
        }
    }

    private static long cacheCount(String summary, String name) {
        int start = summary.indexOf(name + "=") + name.length() + 1;
        int end = summary.indexOf(' ', start);
        return Long.parseLong(summary.substring(start, end < 0 ? summary.length() : end));
    }

    @Test
    void measureJointDiffractionBatchAgainstScalarReception() {
        try (var config = mockStatic(FrequencyMaterialConfig.class, CALLS_REAL_METHODS)) {
            config.when(FrequencyMaterialConfig::diffractionEnabled).thenReturn(true);
            config.when(FrequencyMaterialConfig::maxDiffractionEdges).thenReturn(2);
            config.when(FrequencyMaterialConfig::maxReflectionBounces).thenReturn(3);
            var signal = new FrequencySignal(FREQUENCY, 0.7, 0.3, SPEED);
            int size = MinecraftJointWavePath.RECEPTION_BATCH_SIZE;
            boolean thorough = "1".equals(System.getenv("SPECTRA_DIFFRACTION_BENCH"));
            int rounds = thorough ? 256 : 16, warmup = thorough ? 16 : 8, sampleCount = thorough ? 11 : 7;
            ThreadMXBean allocation = allocationCounter();
            for (boolean corner : new boolean[]{false, true}) for (boolean cached : new boolean[]{false, true}) {
                var captures = new WaveReceptionReflection.Capture[2];
                for (int i = 0; i < captures.length; i++) {
                    var level = MinecraftRefractedWorldPathTest.materialLevel(true, -1, -1, -1, -1, corner, false);
                    var cache = new WaveMaterialGeometryCache();
                    cache.useStationaryPaths(cached);
                    var resolver = MaterialWaveAccumulatorTest.resolver();
                    var entry = cache.acquire(level, BOUNDS, BOUNDS, resolver, FREQUENCY).entry();
                    captures[i] = new WaveReceptionReflection.Capture(entry, BOUNDS, List.of(), 0L, resolver);
                }
                var source = corner ? SOURCE : new Vec3(2.25, 66.5, 2.25);
                var receivers = new Vec3[size];
                var amplitudes = new double[size];
                var delays = new double[size];
                for (int i = 0; i < size; i++) {
                    receivers[i] = corner ? RECEIVER.add(0.0, 0.01 * i, 0.0) : new Vec3(2.75, 66.5, 4.12673 + i * 0.021);
                    amplitudes[i] = corner ? 0.0 : 0.01;
                    delays[i] = source.distanceTo(receivers[i]) / SPEED;
                }
                var output = new WavePathSolver.BatchOutput(size);
                double[][] samples = new double[2][sampleCount], bytes = new double[2][sampleCount];
                double[] checksums = new double[2], pairedRatios = new double[sampleCount];
                long reused = 0;
                for (int sample = -warmup; sample < sampleCount; sample++) {
                    for (int step = 0; step < 2; step++) {
                        int strategy = (sample + step + warmup) & 1;
                        var capture = captures[strategy];
                        var surfaces = capture.preparedSurfaces();
                        double sum = 0.0;
                        long before = allocation == null ? -1 : allocation.getCurrentThreadAllocatedBytes();
                        long start = System.nanoTime();
                        for (int round = 0; round < rounds; round++) {
                            if (strategy == 0) for (int i = 0; i < size; i++) {
                                var result = capture.evaluateReception(surfaces, source, receivers[i], signal, signal.amplitude(), amplitudes[i], delays[i], 8, true);
                                sum += result.amplitude() + result.power() + Math.cos(result.phaseRadians()) + result.paths();
                            } else {
                                reused += capture.evaluateJointReceptionBatch(surfaces, source, receivers, signal, amplitudes, delays, 8, null, 0, output);
                                for (int i = 0; i < size; i++) {
                                    if (output.pathsAt(i) < 0) throw new AssertionError("Incomplete diffraction lane " + i);
                                    sum += output.amplitudeAt(i) + output.powerAt(i) + Math.cos(output.phaseAt(i)) + output.pathsAt(i);
                                }
                            }
                        }
                        double elapsed = (System.nanoTime() - start) / (double) (size * rounds);
                        long after = allocation == null ? -1 : allocation.getCurrentThreadAllocatedBytes();
                        checksum = sum;
                        checksums[strategy] = sum / rounds;
                        if (sample >= 0) {
                            samples[strategy][sample] = elapsed;
                            bytes[strategy][sample] = before < 0 || after < before ? Double.NaN : (after - before) / (double) (size * rounds);
                        }
                    }
                    assertEquals(checksums[0], checksums[1], 1.0e-8 * Math.max(1.0, Math.abs(checksums[0])));
                    if (sample >= 0) pairedRatios[sample] = samples[1][sample] / samples[0][sample];
                }
                Arrays.sort(samples[0]);
                Arrays.sort(samples[1]);
                Arrays.sort(bytes[0]);
                Arrays.sort(bytes[1]);
                Arrays.sort(pairedRatios);
                int middle = sampleCount / 2, last = sampleCount - 1;
                System.out.printf(Locale.ROOT, "[SPECTRA-JOINT-DIFFRACTION-BATCH] corner=%s cached=%s layers=%s scalarMedianNs=%.3f batchMedianNs=%.3f scalarMinNs=%.3f batchMinNs=%.3f scalarMaxNs=%.3f batchMaxNs=%.3f reused=%d checksum=%.12g samples=%d warmupSamples=%d pairsPerSample=%d pairedMedianRatio=%.6f scalarBytesPerPair=%.3f batchBytesPerPair=%.3f%n", corner, cached, captures[1].supportsJointReceptionGroup(source, receivers), samples[0][middle], samples[1][middle], samples[0][0], samples[1][0], samples[0][last], samples[1][last], reused, checksums[1] * 16, sampleCount, warmup, size * rounds, pairedRatios[middle], bytes[0][middle], bytes[1][middle]);
            }
        }
    }

    private static ThreadMXBean allocationCounter() {
        return ManagementFactory.getThreadMXBean() instanceof ThreadMXBean bean && bean.isThreadAllocatedMemorySupported() && bean.isThreadAllocatedMemoryEnabled() ? bean : null;
    }

    private record Component(double frequency, double amplitude, double delay, double phase) {}

    @Test
    void jointAndBandCarriersShareSelectionAndCoherentReception() {
        try (var config = mockStatic(FrequencyMaterialConfig.class, CALLS_REAL_METHODS)) {
            config.when(FrequencyMaterialConfig::maxReflectionBounces).thenReturn(1);
            var capture = capture(0, 5, 0);
            var source = new Vec3(6.5, 70.5, 2.5);
            var surfaces = capture.preparedSurfaces();
            assertNotNull(surfaces);
            var tx = new FrequencyMotionSnapshot(source.x, source.y, source.z, 0, 0, 0);
            var rx = new FrequencyMotionSnapshot(RECEIVER.x, RECEIVER.y, RECEIVER.z, 0, 0, 0);
            for (double hz : new double[]{FREQUENCY - 1000000, FREQUENCY, FREQUENCY + 1000000}) {
                var signal = new FrequencySignal(hz, 0.7, 0.3, SPEED);
                for (int limit = 2; limit <= 8; limit++) {
                    var reference = new ArrayList<Component>();
                    assertTrue(capture.forEachJointSpectralComponent(surfaces, tx, rx, signal, limit, ignored -> true, (frequency, amplitude, delay, phase) -> reference.add(new Component(frequency, amplitude, delay, phase))), "Joint reference must complete for the separate reflector");
                    assertFalse(reference.isEmpty(), "The joint reference must include a reflection");
                    int reflected = reference.size();
                    assertTrue(capture.visitStationaryDiffractionCandidates(source, RECEIVER, signal, (edge, amplitude, delay, phase) -> reference.add(new Component(hz, amplitude, delay, phase))));
                    assertTrue(reference.size() > reflected, "The reference must also include diffraction");
                    reference.sort(Comparator.comparingDouble(Component::amplitude).reversed());
                    var expected = reference.subList(0, Math.min(limit - 1, reference.size()));
                    var actual = new ArrayList<Component>();
                    assertTrue(capture.forEachDiffractionBandComponent(source, RECEIVER, signal, limit, true, (frequency, amplitude, delay, phase) -> actual.add(new Component(frequency, amplitude, delay, phase))));
                    assertFalse(actual.isEmpty());
                    assertEquals(expected.size(), actual.size());
                    for (int i = 0; i < actual.size(); i++) {
                        assertEquals(expected.get(i).frequency(), actual.get(i).frequency(), 0.0);
                        assertEquals(expected.get(i).amplitude(), actual.get(i).amplitude(), 1.0e-13);
                        assertEquals(expected.get(i).delay(), actual.get(i).delay(), 1.0e-20);
                        assertEquals(expected.get(i).phase(), actual.get(i).phase(), 1.0e-12);
                    }
                    double directDelay = source.distanceTo(RECEIVER) / SPEED;
                    var accumulator = new WaveMultipathMath.Accumulator();
                    accumulator.add(0.01, hz, directDelay, signal.phaseRadians());
                    for (var arrival : actual) accumulator.add(arrival.amplitude(), hz, arrival.delay(), arrival.phase());
                    var result = capture.evaluateStationaryDiffractionReception(source, RECEIVER, signal, signal.amplitude(), 0.01, directDelay, limit, true);
                    assertNotNull(result);
                    assertEquals(WavePathSolver.finishReception(accumulator), result);
                    var spectral = new ArrayList<Component>();
                    assertTrue(capture.forEachDiffractionSpectralComponent(tx, rx, signal, limit, true, ignored -> true, (frequency, amplitude, delay, phase) -> spectral.add(new Component(frequency, amplitude, delay, phase))));
                    assertEquals(actual.size(), spectral.size());
                    for (int i = 0; i < actual.size(); i++) {
                        assertEquals(actual.get(i).frequency(), spectral.get(i).frequency(), 0.0);
                        assertEquals(actual.get(i).amplitude(), spectral.get(i).amplitude(), 1.0e-13);
                        assertEquals(actual.get(i).delay(), spectral.get(i).delay(), 1.0e-20);
                        assertEquals(actual.get(i).phase(), spectral.get(i).phase(), 1.0e-12);
                    }
                    actual.clear();
                    assertTrue(capture.forEachDiffractionSpectralComponent(tx, rx, signal, limit, true, ignored -> false, (frequency, amplitude, delay, phase) -> actual.add(new Component(frequency, amplitude, delay, phase))));
                    assertTrue(actual.isEmpty());
                }
            }
        }
    }

    @Test
    void movingAirLegsUseLocalFrequencyAndExistingBandProfile() {
        var curve = new FrequencyMaterialFrequencyCurve(new double[]{FREQUENCY * 0.5, FREQUENCY, FREQUENCY * 2.0}, new double[]{0.5, 1.0, 4.0});
        FrequencyMaterialRules.replaceMaterials(List.of(), Map.of(FrequencyMaterialClassifier.AIR, new FrequencyMaterialRules.Properties(0.5, null, 1.0, curve, 1.0)));
        var level = MinecraftRefractedWorldPathTest.materialLevel(false, -1, -1, -1, -1, false, false);
        var cache = new WaveMaterialGeometryCache();
        var entry = cache.acquire(level, BOUNDS, BOUNDS, MaterialWaveAccumulatorTest.resolver(), FREQUENCY).entry();
        assertNotNull(entry);
        var legs = new SnapshotDiffractionLegs(entry.snapshot(), FREQUENCY);
        var from = new WavePathGeometry.Point(3, 70, 3);
        var to = new WavePathGeometry.Point(5, 70, 3);
        assertEquals(1.0, legs.lossDb(from, to, 2.0), 1.0e-12);
        try (var band = FrequencyMaterialRules.beginMovingBand(FREQUENCY * 0.4, FREQUENCY * 1.5)) {
            assertEquals(4.0, legs.lossDbAtFrequency(from, to, 2.0, FREQUENCY * 2.0), 1.0e-12);
            assertNotNull(band.breakpoints());
        }
        assertEquals(1.0, legs.lossDb(from, to, 2.0), 1.0e-12);
    }

    @Test
    void movingWorldEdgeArrivalsRespectSpectralFilter() {
        var capture = capture(false, 0);
        var signal = new FrequencySignal(FREQUENCY, 1.0, 0.0, SPEED);
        var tx = new FrequencyMotionSnapshot(SOURCE.x, SOURCE.y, SOURCE.z, 50, 0, 0);
        var rx = new FrequencyMotionSnapshot(RECEIVER.x, RECEIVER.y, RECEIVER.z, 0, 0, 0);
        var arrivals = new ArrayList<Component>();
        assertTrue(capture.forEachDiffractionSpectralComponent(tx, rx, signal, 8, false, ignored -> true, (frequency, amplitude, delay, phase) -> arrivals.add(new Component(frequency, amplitude, delay, phase))));
        assertFalse(arrivals.isEmpty());
        assertTrue(arrivals.stream().anyMatch(arrival -> arrival.frequency() != FREQUENCY));
        var filtered = new ArrayList<Component>();
        assertTrue(capture.forEachDiffractionSpectralComponent(tx, rx, signal, 8, false, frequency -> frequency != FREQUENCY, (frequency, amplitude, delay, phase) -> filtered.add(new Component(frequency, amplitude, delay, phase))));
        assertFalse(filtered.isEmpty());
        assertTrue(filtered.stream().allMatch(arrival -> arrival.frequency() != FREQUENCY));
    }

    @Test
    void measureCapturedCornerArrivals() {
        assumeTrue("1".equals(System.getenv("SPECTRA_DIFFRACTION_BENCH")), "Set SPECTRA_DIFFRACTION_BENCH=1 to measure diffraction mathematics");
        var capture = capture(false);
        var signal = new FrequencySignal(FREQUENCY, 1.0, 0.0, SPEED);
        var random = new Random(29);
        var sources = new Vec3[1024];
        var receivers = new Vec3[sources.length];
        for (int i = 0; i < sources.length; i++) {
            sources[i] = new Vec3(6.0 + random.nextDouble(), 67.0 + random.nextDouble() * 8.0, 3.0 + random.nextDouble() * 0.5);
            receivers[i] = new Vec3(3.0 + random.nextDouble() * 0.5, 67.0 + random.nextDouble() * 8.0, 6.0 + random.nextDouble());
        }

        class Output implements WaveDiffractionPaths.Arrival {
            double sum;
            int count;

            public void accept(WavePathGeometry.Point point, double amplitude, double delay, double phase) {
                sum += amplitude + delay + phase;
                count++;
            }
        }

        var output = new Output();
        int rounds = 32, warmup = 16;
        var samples = new double[11];
        var bytes = new double[samples.length];
        ThreadMXBean allocation = allocationCounter();
        for (int sample = -warmup; sample < samples.length; sample++) {
            output.sum = 0.0;
            output.count = 0;
            boolean complete = true;
            long before = allocation == null ? -1 : allocation.getCurrentThreadAllocatedBytes();
            long start = System.nanoTime();
            for (int repeat = 0; repeat < rounds; repeat++) for (int i = 0; i < sources.length; i++) complete &= capture.visitStationaryDiffractionCandidates(sources[i], receivers[i], signal, output);
            double elapsed = (System.nanoTime() - start) / (1000.0 * rounds * sources.length);
            long after = allocation == null ? -1 : allocation.getCurrentThreadAllocatedBytes();
            assertTrue(complete);
            assertTrue(output.count >= rounds * sources.length);
            checksum = output.sum;
            if (sample >= 0) {
                samples[sample] = elapsed;
                bytes[sample] = before < 0 || after < before ? Double.NaN : (after - before) / (double) (rounds * sources.length);
            }
        }

        Arrays.sort(samples);
        Arrays.sort(bytes);
        System.out.printf(Locale.ROOT, "[SPECTRA-DIFFRACTION-SNAPSHOT] pairs=%d medianUs=%.3f maxSampleUs=%.3f minSampleUs=%.3f samples=%d warmupSamples=%d pairsPerSample=%d bytesPerPair=%.3f%n", sources.length, samples[samples.length / 2], samples[samples.length - 1], samples[0], samples.length, warmup, rounds * sources.length, bytes[bytes.length / 2]);
    }


    @Test
    void doubleEdgeCandidatesValidateAllCapturedAirLegs() {
        var resolver = MaterialWaveAccumulatorTest.resolver();
        var clearLevel = MinecraftRefractedWorldPathTest.materialLevel(true, -1, -1, 11, 8, true, false);
        var cache = new WaveMaterialGeometryCache();
        var clear = cache.acquire(clearLevel, BOUNDS, BOUNDS, resolver, FREQUENCY).entry();
        assertNotNull(clear);
        var blockedLevel = MinecraftRefractedWorldPathTest.materialLevel(true, -1, -1, 11, 8, true, true);
        var blocked = cache.acquire(blockedLevel, BOUNDS, BOUNDS, resolver, FREQUENCY).entry();
        assertNotNull(blocked);
        var from = new WavePathGeometry.Point(4.0, 70.5, 3.0);
        var to = new WavePathGeometry.Point(13.0, 70.5, 12.0);
        var first = new WavePathGeometry.Point(8.0, 70.5, 4.0);
        var second = new WavePathGeometry.Point(12.0, 70.5, 8.0);
        var search = clear.diffractionPairs();
        var workspace = new WaveDiffractionPairs.Workspace();
        var selection = new WaveArrivalSelection();
        var clearLegs = new SnapshotDiffractionLegs(clear.snapshot(), FREQUENCY);
        var blockedLegs = new SnapshotDiffractionLegs(blocked.snapshot(), FREQUENCY);
        assertTrue(Double.isFinite(clearLegs.lossDb(from, first, from.distanceTo(first))));
        assertTrue(Double.isFinite(clearLegs.lossDb(first, second, first.distanceTo(second))));
        assertTrue(Double.isFinite(clearLegs.lossDb(second, to, second.distanceTo(to))));
        assertTrue(Double.isNaN(blockedLegs.lossDb(first, second, first.distanceTo(second))));
        int[] accepted = {0};
        selection.reset(8);
        search.visitIsolatedPaths(from, to, workspace, FREQUENCY, SPEED, 1.0, selection, clearLegs, (a, b, amplitude, distance, v1, v2) -> {
            if (!a.equals(first) || !b.equals(second)) return;
            assertTrue(amplitude > 0.0);
            assertEquals(from.distanceTo(first) + first.distanceTo(second) + second.distanceTo(to), distance, 0.0);
            accepted[0]++;
        });
        assertEquals(1, accepted[0]);
        search.visitIsolatedPaths(from, to, workspace, FREQUENCY, SPEED, 1.0, selection, blockedLegs, (a, b, amplitude, distance, v1, v2) -> assertFalse(a.equals(first) && b.equals(second)));
        accepted[0] = 0;
        search.visitIsolatedPaths(to, from, workspace, FREQUENCY, SPEED, 1.0, selection, clearLegs, (a, b, amplitude, distance, v1, v2) -> {
            if (a.equals(second) && b.equals(first)) accepted[0]++;
        });
        assertEquals(1, accepted[0]);
        var pooled = SnapshotDiffractionLegs.acquire(clear.snapshot(), FREQUENCY);
        try {
            double expected = clearLegs.lossDb(first, second, first.distanceTo(second));
            assertEquals(expected, pooled.lossDb(first, second, first.distanceTo(second)), 0.0);
            var nested = SnapshotDiffractionLegs.acquire(blocked.snapshot(), FREQUENCY);
            try {
                assertNotSame(pooled, nested);
                assertTrue(Double.isNaN(nested.lossDb(first, second, first.distanceTo(second))));
            } finally {
                nested.release();
            }
            assertEquals(expected, pooled.lossDb(first, second, first.distanceTo(second)), 0.0);
        } finally {
            pooled.release();
        }
        var reused = SnapshotDiffractionLegs.acquire(blocked.snapshot(), FREQUENCY);
        try {
            assertSame(pooled, reused);
            assertTrue(Double.isNaN(reused.lossDb(first, second, first.distanceTo(second))));
        } finally {
            reused.release();
        }
    }

    @Test
    void profileSingleUsesSameSelectedArrivalsAsExistingRoute() {
        var capture = capture(0, 5, 0);
        var from = new Vec3(6.5, 70.5, 2.5);
        var to = RECEIVER;
        var signal = new FrequencySignal(FREQUENCY, 0.7, 0.3, SPEED);
        var tx = new FrequencyMotionSnapshot(from.x, from.y, from.z, 0, 0, 0);
        var rx = new FrequencyMotionSnapshot(to.x, to.y, to.z, 0, 0, 0);
        var geometry = capture.prepareDiffractionProfile();
        assertNotNull(geometry);
        assertTrue(geometry.worldEdges() > 0);
        assertEquals(0, geometry.ships());
        var selection = new WaveArrivalSelection();
        var workspace = new WaveDiffractionPairs.Workspace();
        for (int limit = 2; limit <= 8; limit++) {
            var reference = new ArrayList<Component>();
            assertTrue(capture.forEachDiffractionSpectralComponent(tx, rx, signal, limit, false, ignored -> true, (frequency, amplitude, delay, phase) -> reference.add(new Component(frequency, amplitude, delay, phase))));
            assertTrue(capture.profileDiffraction(from, to, tx, rx, signal, limit, false, true, true, false, selection, workspace, (a, b, amplitude, distance, v1, v2) -> fail("Double-edge route must not run")));
            var actual = new ArrayList<Component>();
            selection.forEachSpectral((frequency, amplitude, delay, phase) -> actual.add(new Component(frequency, amplitude, delay, phase)));
            assertEquals(reference, actual);
        }
    }

    @Test
    void profileJointFailureFallsBackWithoutDiscardingDiffraction() {
        try (var config = mockStatic(FrequencyMaterialConfig.class, CALLS_REAL_METHODS)) {
            config.when(FrequencyMaterialConfig::maxReflectionBounces).thenReturn(1);
            var capture = capture(false, 0);
            var surfaces = capture.preparedSurfaces();
            assertNotNull(surfaces);
            var tx = new FrequencyMotionSnapshot(SOURCE.x, SOURCE.y, SOURCE.z, 0, 0, 0);
            var rx = new FrequencyMotionSnapshot(RECEIVER.x, RECEIVER.y, RECEIVER.z, 0, 0, 0);
            var signal = new FrequencySignal(FREQUENCY - 1000000, 0.7, 0.3, SPEED);
            var selection = new WaveArrivalSelection();
            var reference = new WaveArrivalSelection();
            var workspace = new WaveDiffractionPairs.Workspace();
            int failures = 0;
            for (int limit = 2; limit <= 8; limit++) {
                boolean joint = capture.forEachJointSpectralComponent(surfaces, tx, rx, signal, limit, ignored -> true, (frequency, amplitude, delay, phase) -> {});
                assertTrue(capture.profileDiffraction(SOURCE, RECEIVER, tx, rx, signal, limit, true, true, true, false, selection, workspace, (a, b, amplitude, distance, v1, v2) -> fail("Double-edge route must not run")));
                assertEquals(!joint, selection.profileJointFallback);
                if (joint) continue;
                failures++;
                assertTrue(capture.profileDiffraction(SOURCE, RECEIVER, tx, rx, signal, limit, false, true, true, false, reference, workspace, (a, b, amplitude, distance, v1, v2) -> fail("Double-edge route must not run")));
                assertFalse(reference.profileJointFallback);
                var actual = new ArrayList<Component>();
                var expected = new ArrayList<Component>();
                selection.forEachSpectral((frequency, amplitude, delay, phase) -> actual.add(new Component(frequency, amplitude, delay, phase)));
                reference.forEachSpectral((frequency, amplitude, delay, phase) -> expected.add(new Component(frequency, amplitude, delay, phase)));
                assertFalse(actual.isEmpty());
                assertEquals(expected, actual);
                assertFalse(capture.forEachDiffractionSpectralComponent(tx, rx, signal, limit, true, ignored -> true, (frequency, amplitude, delay, phase) -> fail("Incomplete joint selection must not emit arrivals")));
                assertTrue(capture.profileDiffraction(SOURCE, RECEIVER, tx, rx, signal, limit, false, true, true, false, selection, workspace, (a, b, amplitude, distance, v1, v2) -> fail("Double-edge route must not run")));
                assertFalse(selection.profileJointFallback);
            }
            assertTrue(failures > 0, "The obstructed corner must exercise the joint fallback");
        }
    }

    @Test
    void jointRejectionProfileMatchesUnprofiledCompletion() {
        try (var config = mockStatic(FrequencyMaterialConfig.class, CALLS_REAL_METHODS)) {
            config.when(FrequencyMaterialConfig::maxReflectionBounces).thenReturn(3);
            var capture = capture(11, 8, 0);
            var from = new Vec3(4.094644563689299, 70.523695779665629, 3.083471950867219);
            var to = new Vec3(13.105680978420306, 70.435826160909269, 11.822829625150467);
            var tx = new FrequencyMotionSnapshot(from.x, from.y, from.z, 0, 0, 0);
            var rx = new FrequencyMotionSnapshot(to.x, to.y, to.z, 0, 0, 0);
            var signal = new FrequencySignal(FREQUENCY, 1.0, 0.0, SPEED);
            var surfaces = capture.preparedSurfaces();
            assertNotNull(surfaces);
            var trace = new MinecraftJointWavePath.Profile(true);
            boolean complete = capture.forEachJointSpectralComponent(surfaces, tx, rx, signal, 8, ignored -> true, (frequency, amplitude, delay, phase) -> {});
            assertEquals(complete, capture.profileJointRejections(from, to, tx, rx, signal, 8, trace));
            assertTrue(trace.candidateAttempts > 0);
            long rejected = 0;
            for (long count : trace.rejectedByStage) rejected += count;
            assertEquals(trace.candidateRejected, rejected);
            if (!complete) assertTrue(rejected > 0);
            assertEquals(complete, capture.forEachJointSpectralComponent(surfaces, tx, rx, signal, 8, ignored -> true, (frequency, amplitude, delay, phase) -> {}));
        }
    }

    @Test
    void repeatedSlabProofReusesExactFailureWithoutDiscardingReflectionFallback() {
        try (var config = mockStatic(FrequencyMaterialConfig.class, CALLS_REAL_METHODS)) {
            config.when(FrequencyMaterialConfig::maxReflectionBounces).thenReturn(3);
            var capture = capture(11, 8, 0);
            var from = new Vec3(4.094644563689299, 70.523695779665629, 3.083471950867219);
            var to = new Vec3(13.105680978420306, 70.435826160909269, 11.822829625150467);
            var tx = new FrequencyMotionSnapshot(from.x, from.y, from.z, 0, 0, 0);
            var rx = new FrequencyMotionSnapshot(to.x, to.y, to.z, 0, 0, 0);
            var signal = new FrequencySignal(FREQUENCY, 1.0, 0.0, SPEED);
            var surfaces = capture.preparedSurfaces();
            assertNotNull(surfaces);
            var trace = new MinecraftJointWavePath.Profile(true);
            assertFalse(capture.profileJointRejections(from, to, tx, rx, signal, 8, trace));
            assertTrue(trace.earlySlabRejections > 0);
            var geometry = capture.jointGeometry();
            var cache = geometry.world.jointPaths(surfaces, geometry.bounds);
            assertNotNull(cache);
            var key = cache.key(geometry.world.jointPathScope(), from, List.of(to), FREQUENCY, SPEED, 1.0, true, 8, 3, StationaryJointPathCache.Route.SPECTRAL);
            var selection = new WaveArrivalSelection();
            var workspace = new WaveDiffractionPairs.Workspace();
            var expected = new ArrayList<Component>();
            var actual = new ArrayList<Component>();
            assertTrue(capture.profileDiffraction(from, to, tx, rx, signal, 8, false, true, true, false, selection, workspace, (a, b, amplitude, distance, v1, v2) -> fail("Double-edge route must not run")));
            selection.forEachSpectral((frequency, amplitude, delay, phase) -> expected.add(new Component(frequency, amplitude, delay, phase)));
            assertFalse(expected.isEmpty());
            for (int i = 0; i < 4; i++) {
                assertTrue(capture.profileDiffraction(from, to, tx, rx, signal, 8, true, true, true, false, selection, workspace, (a, b, amplitude, distance, v1, v2) -> fail("Double-edge route must not run")));
                assertTrue(selection.profileJointFallback);
                actual.clear();
                selection.forEachSpectral((frequency, amplitude, delay, phase) -> actual.add(new Component(frequency, amplitude, delay, phase)));
                assertEquals(expected, actual);
                if (i == 0) assertNull(cache.get(key));
                else assertTrue(StationaryJointPathCache.slabRejected(cache.get(key)));
            }
            assertFalse(capture.forEachJointSpectralComponent(surfaces, tx, rx, signal, 8, MinecraftJointWavePath.ALL_FREQUENCIES, (frequency, amplitude, delay, phase) -> fail("A cached rejection cannot emit partial arrivals")));
            cache.clear();
            var filteredKey = cache.key(geometry.world.jointPathScope(), from, List.of(to), FREQUENCY, SPEED, 1.0, true, 8, 3, StationaryJointPathCache.Route.SPECTRAL);
            assertTrue(capture.forEachJointSpectralComponent(surfaces, tx, rx, signal, 8, ignored -> false, (frequency, amplitude, delay, phase) -> fail("Filtered arrivals cannot be emitted")));
            assertNull(cache.get(filteredKey));
            for (int i = 0; i < 3; i++) {
                assertFalse(capture.forEachJointSpectralComponent(surfaces, tx, rx, signal, 8, hz -> hz == FREQUENCY, (frequency, amplitude, delay, phase) -> fail("A rejected path cannot emit partial arrivals")));
                if (i == 0) assertNull(cache.get(filteredKey));
                else assertTrue(StationaryJointPathCache.slabRejected(cache.get(filteredKey)));
            }
        }
    }

    @Test
    void combinedProfileMatchesIndependentObstructionScans() {
        var capture = capture(11, 8, 0);
        assertNotNull(capture.prepareDiffractionProfile());
        var world = capture.jointGeometry().world;
        var signal = new FrequencySignal(FREQUENCY, 1.0, 0.3, SPEED);
        var selection = new WaveArrivalSelection();
        var reference = new WaveArrivalSelection();
        var workspace = new WaveDiffractionPairs.Workspace();
        var referenceWorkspace = new WaveDiffractionPairs.Workspace();
        var random = new Random(1517);
        var actual = new ArrayList<Component>();
        var expected = new ArrayList<Component>();
        int doubleArrivals = 0;
        for (int i = 0; i < 32; i++) {
            var from = new Vec3(4.0 + random.nextDouble() * 0.2 - 0.1, 70.5, 3.0 + random.nextDouble() * 0.2 - 0.1);
            var to = new Vec3(13.0 + random.nextDouble() * 0.2 - 0.1, 70.5, 12.0 + random.nextDouble() * 0.2 - 0.1);
            if (i % 3 == 1) {
                var swap = from;
                from = to;
                to = swap;
            } else if (i % 3 == 2) {
                to = new Vec3(3.0, 70.5, 2.0);
            }
            var a = new WavePathGeometry.Point(from.x, from.y, from.z);
            var b = new WavePathGeometry.Point(to.x, to.y, to.z);
            for (int limit = 1; limit <= 8; limit++) {
                reference.reset(limit, FREQUENCY);
                if (!WaveDiffractionPaths.cannotDisplace(a, b, signal.amplitude(), reference.minimumAmplitude())) {
                    var legs = new SnapshotDiffractionLegs(world.snapshot(), FREQUENCY);
                    int obstruction = legs.obstruction(a, b);
                    assertTrue(obstruction >= 0);
                    if (obstruction > 0) WaveDiffractionPaths.visit(world.diffractionEdges(), a, b, FREQUENCY, SPEED, signal.amplitude(), signal.phaseRadians(), legs, reference);
                }
                if (reference.minimumAmplitude() != Double.POSITIVE_INFINITY) {
                    var legs = new SnapshotDiffractionLegs(world.snapshot(), FREQUENCY);
                    int obstruction = legs.obstruction(a, b);
                    assertTrue(obstruction >= 0);
                    if (obstruction > 0) world.diffractionPairs().visitIsolatedPaths(a, b, referenceWorkspace, FREQUENCY, SPEED, signal.amplitude(), reference, legs, (first, second, amplitude, distance, v1, v2) -> reference.accept(amplitude, distance / SPEED, Double.NaN));
                }
                assertTrue(capture.profileDiffraction(from, to, null, null, signal, limit, false, false, true, true, selection, workspace, (first, second, amplitude, distance, v1, v2) -> selection.accept(amplitude, distance / SPEED, Double.NaN)));
                actual.clear();
                expected.clear();
                selection.forEachSpectral((frequency, amplitude, delay, phase) -> actual.add(new Component(frequency, amplitude, delay, phase)));
                reference.forEachSpectral((frequency, amplitude, delay, phase) -> expected.add(new Component(frequency, amplitude, delay, phase)));
                assertEquals(expected, actual);
                for (var component : actual) if (Double.isNaN(component.phase())) doubleArrivals++;
            }
        }
        assertTrue(doubleArrivals > 0);
    }

    @Test
    void profileDoubleSelectsValidatedUnphasedArrivals() {
        var capture = capture(11, 8, 0);
        var from = new Vec3(4.0, 70.5, 3.0);
        var to = new Vec3(13.0, 70.5, 12.0);
        var tx = new FrequencyMotionSnapshot(from.x, from.y, from.z, 0, 0, 0);
        var rx = new FrequencyMotionSnapshot(to.x, to.y, to.z, 0, 0, 0);
        var signal = new FrequencySignal(FREQUENCY, 1.0, 0.0, SPEED);
        assertNotNull(capture.prepareDiffractionProfile());
        var selection = new WaveArrivalSelection();
        var workspace = new WaveDiffractionPairs.Workspace();
        long initialBytes = workspace.retainedArrayBytes();
        assertTrue(capture.profileDiffraction(from, to, tx, rx, signal, 8, false, false, false, true, selection, workspace, (a, b, amplitude, distance, v1, v2) -> selection.accept(amplitude, distance / SPEED, Double.NaN)));
        var actual = new ArrayList<Component>();
        selection.forEachSpectral((frequency, amplitude, delay, phase) -> actual.add(new Component(frequency, amplitude, delay, phase)));
        assertFalse(actual.isEmpty());
        assertTrue(actual.size() <= 7);
        for (var arrival : actual) {
            assertTrue(arrival.amplitude() > 0.0);
            assertTrue(arrival.delay() > from.distanceTo(to) / SPEED);
            assertTrue(Double.isNaN(arrival.phase()));
        }
        assertTrue(workspace.retainedArrayBytes() > initialBytes);
        assertThrows(IllegalArgumentException.class, () -> selection.combine(FREQUENCY, 0.0, 0.0, 0.0));
    }

    @Test
    void coupledProfileUsesCapturedAirLegsAndSharedCoherentSelection() {
        var capture = capture(11, 8, 0);
        assertNotNull(capture.prepareDiffractionProfile());
        var from = new Vec3(3.5, 70.5, 0.25);
        var to = new Vec3(15.25, 70.5, 12.0);
        var signal = new FrequencySignal(FREQUENCY, 1.0, 0.31, SPEED);
        var selection = new WaveArrivalSelection();
        var workspace = new WaveDiffractionPairs.Workspace();
        var reference = new WaveArrivalSelection();
        var referenceWorkspace = new WaveDiffractionPairs.Workspace();
        var world = capture.jointGeometry().world;
        var actual = new ArrayList<Component>();
        var expected = new ArrayList<Component>();
        for (int reverse = 0; reverse < 2; reverse++) {
            var start = reverse == 0 ? from : to;
            var end = reverse == 0 ? to : from;
            var a = new WavePathGeometry.Point(start.x, start.y, start.z);
            var b = new WavePathGeometry.Point(end.x, end.y, end.z);
            for (int limit = 1; limit <= 8; limit++) {
                reference.reset(limit, FREQUENCY);
                var legs = new SnapshotDiffractionLegs(world.snapshot(), FREQUENCY);
                assertEquals(1, legs.obstruction(a, b));
                world.diffractionPairs().visitCoupledPaths(a, b, referenceWorkspace, FREQUENCY, SPEED, signal.amplitude(), signal.phaseRadians(), reference, legs);
                assertTrue(capture.profileDiffraction(start, end, null, null, signal, limit, false, false, false, true, selection, workspace, (first, second, amplitude, distance, v1, v2) -> fail("Isolated profile must not run"), WaveDiffractionPairs.Model.COUPLED));
                actual.clear();
                expected.clear();
                reference.forEachSpectral((frequency, amplitude, delay, phase) -> expected.add(new Component(frequency, amplitude, delay, phase)));
                selection.forEachSpectral((frequency, amplitude, delay, phase) -> actual.add(new Component(frequency, amplitude, delay, phase)));
                assertEquals(expected, actual);
                assertEquals(referenceWorkspace.offered, workspace.offered);
                assertTrue(actual.size() <= limit - 1);
                if (limit == 8) {
                    assertFalse(actual.isEmpty());
                    assertTrue(workspace.validated > 0);
                }
                for (var arrival : actual) assertTrue(Double.isFinite(arrival.phase()));
                assertTrue(Double.isFinite(selection.combine(FREQUENCY, 0.0, 0.0, 0.0).amplitude()));
            }
        }
        assertTrue(capture.profileDiffraction(from, to, null, null, signal, 8, false, true, true, true, selection, workspace, (first, second, amplitude, distance, v1, v2) -> fail("Isolated profile must not run"), WaveDiffractionPairs.Model.COUPLED));
        assertTrue(Double.isFinite(selection.combine(FREQUENCY, 0.01, from.distanceTo(to) / SPEED, signal.phaseRadians()).amplitude()));
    }

    @Test
    void movingCoupledProfilePreservesCapturedMaterialAndSpectralArrivals() {
        var capture = capture(11, 8, 0);
        assertNotNull(capture.prepareDiffractionProfile());
        var from = new Vec3(3.5, 70.5, 0.25);
        var to = new Vec3(15.25, 70.5, 12.0);
        var tx = new FrequencyMotionSnapshot(from.x, from.y, from.z, 120.0, 0.0, 30.0);
        var rx = new FrequencyMotionSnapshot(to.x, to.y, to.z, -50.0, 0.0, 20.0);
        var signal = new FrequencySignal(FREQUENCY, 1.0, 0.31, SPEED);
        var selection = new WaveArrivalSelection();
        var workspace = new WaveDiffractionPairs.Workspace();
        var reference = new WaveArrivalSelection();
        var referenceWorkspace = new WaveDiffractionPairs.Workspace();
        var world = capture.jointGeometry().world;
        var a = new WavePathGeometry.Point(from.x, from.y, from.z);
        var b = new WavePathGeometry.Point(to.x, to.y, to.z);
        var legs = new SnapshotDiffractionLegs(world.snapshot(), FREQUENCY);
        reference.reset(8, FREQUENCY);
        world.diffractionPairs().visitCoupledPathsInFrame(a, b, a, b, null, referenceWorkspace, FREQUENCY, SPEED, 1.0, 0.31, reference, legs, tx, rx, ignored -> true);
        assertTrue(capture.profileDiffraction(from, to, tx, rx, signal, 8, false, false, false, true, selection, workspace, (first, second, amplitude, distance, v1, v2) -> fail("Isolated profile must not run"), WaveDiffractionPairs.Model.COUPLED));
        var actual = new ArrayList<Component>();
        var expected = new ArrayList<Component>();
        reference.forEachSpectral((frequency, amplitude, delay, phase) -> expected.add(new Component(frequency, amplitude, delay, phase)));
        selection.forEachSpectral((frequency, amplitude, delay, phase) -> actual.add(new Component(frequency, amplitude, delay, phase)));
        assertFalse(expected.isEmpty());
        assertEquals(expected, actual);
        assertEquals(referenceWorkspace.offered, workspace.offered);
        assertTrue(actual.stream().anyMatch(component -> component.frequency() != FREQUENCY));
    }
    @Test
    void reflectedDiffractionUsesCapturedFiniteFaceAndAirLegs() {
        try (var config = mockStatic(FrequencyMaterialConfig.class, CALLS_REAL_METHODS)) {
            config.when(FrequencyMaterialConfig::maxReflectionBounces).thenReturn(1);
            var capture = capture(11, 8, 0);
            var source = new Vec3(6.5, 70.5, 2.5);
            var receiver = new Vec3(14.5, 70.5, 3.5);
            var signal = new FrequencySignal(FREQUENCY, 1.0, 0.3, SPEED);
            var selection = new WaveArrivalSelection();
            var workspace = new WaveDiffractionPairs.Workspace();
            double expectedDelay = (Math.sqrt(4.5) + Math.hypot(6.5, 8.5)) / SPEED;
            var expected = new ArrayList<Component>();
            for (boolean reverse : new boolean[]{false, true}) {
                var from = reverse ? receiver : source;
                var to = reverse ? source : receiver;
                var tx = new FrequencyMotionSnapshot(from.x, from.y, from.z, 0, 0, 0);
                var rx = new FrequencyMotionSnapshot(to.x, to.y, to.z, 0, 0, 0);
                assertTrue(capture.profileDiffraction(from, to, tx, rx, signal, 8, false, false, false, true, selection, workspace, (a, b, amp, distance, v1, v2) -> fail("Isolated route must not run"), WaveDiffractionPairs.Model.REFLECTED));
                assertTrue(workspace.offered > 0);
                var actual = new ArrayList<Component>();
                selection.forEachSpectral((frequency, amplitude, delay, phase) -> actual.add(new Component(frequency, amplitude, delay, phase)));
                var arrival = actual.stream().filter(value -> Math.abs(value.delay() - expectedDelay) < 1.0e-18 && value.amplitude() > 0.0).findFirst().orElseThrow();
                if (!reverse) expected.add(arrival);
                else {
                    assertEquals(expected.getFirst().amplitude(), arrival.amplitude(), 1.0e-13);
                    assertEquals(expected.getFirst().delay(), arrival.delay(), 1.0e-18);
                    assertEquals(expected.getFirst().phase(), arrival.phase(), 1.0e-12);
                }
            }
        }
    }

    @Test
    void explicitRefractedDiffractionUsesJointMaterialTopologyAndMovingTiming() {
        var capture = capture(11, 8, 0);
        var geometry = capture.jointGeometry();
        var edge = geometry.world.diffractionEdges().stream().filter(value -> value.axis() == 1 && value.x() == 12 && value.z() == 8).findFirst().orElseThrow();
        var source = new Vec3(1.5, 70.5, 5.5);
        var receiver = new Vec3(13.5, 70.5, 10.5);
        var seed = MinecraftJointWavePath.InteractionSeed.diffraction(edge, -1, new WavePathGeometry.Point(12, 70.5, 8));
        var sequence = List.of(seed);
        var signal = new FrequencySignal(FREQUENCY, 1.0, 0.0, SPEED);
        var output = new MinecraftJointWavePath.SequenceGeometryResult();
        assertTrue(capture.evaluateSequenceGeometry(source, receiver, null, null, signal, sequence, output));
        assertEquals(3, output.crossingCount());
        assertEquals(4.0, output.x(0), 1.0e-10);
        assertEquals(8.0, output.x(1), 1.0e-10);
        assertEquals(12.0, output.x(2), 1.0e-10);
        assertTrue(output.diffraction(2));
        assertFalse(output.reflection(2));
        double inner = new Vec3(output.x(0), output.y(0), output.z(0)).distanceTo(new Vec3(output.x(1), output.y(1), output.z(1)));
        double delay = output.delaySeconds(), distance = output.distance();
        assertEquals((distance + inner) / SPEED, delay, 1.0e-16);
        assertTrue(capture.evaluateSequenceGeometry(receiver, source, null, null, signal, sequence, output));
        assertTrue(output.diffraction(0));
        assertEquals(distance, output.distance(), 1.0e-9);
        assertEquals(delay, output.delaySeconds(), 1.0e-16);
        var tx = new FrequencyMotionSnapshot(source.x, source.y, source.z, 2, 0, 0);
        var rx = new FrequencyMotionSnapshot(receiver.x, receiver.y, receiver.z, -1, 0, 0);
        assertTrue(capture.evaluateSequenceGeometry(source, receiver, tx, rx, signal, sequence, output));
        assertNotEquals(FREQUENCY, output.receivedFrequencyHz());
        assertTrue(output.delaySeconds() > 0.0);
        var invalid = MinecraftJointWavePath.InteractionSeed.diffraction(edge, -1, edge.start());
        assertFalse(capture.evaluateSequenceGeometry(source, receiver, tx, rx, signal, List.of(invalid), output));
        assertFalse(output.valid());
    }

    @Test
    void reflectedDiffractionFixtureInsideActualCaptureBounds() {
        var capture = capture(11, 8, 0);
        var source = new Vec3(6.5, 70.5, 3.5);
        var receiver = new Vec3(11.5, 70.5, 7.5);
        var signal = new FrequencySignal(FREQUENCY, 1.0, 0.0, SPEED);
        var selection = new WaveArrivalSelection();
        var workspace = new WaveDiffractionPairs.Workspace();
        var tx = new FrequencyMotionSnapshot(source.x, source.y, source.z, 0, 0, 0);
        var rx = new FrequencyMotionSnapshot(receiver.x, receiver.y, receiver.z, 0, 0, 0);
        assertTrue(capture.profileDiffraction(source, receiver, tx, rx, signal, 8, false, false, false, true, selection, workspace, (a, b, amp, distance, v1, v2) -> fail("Isolated route must not run"), WaveDiffractionPairs.Model.REFLECTED));
        assertTrue(workspace.offered > 0);
    }

    @Test
    void rectangularAirLegProofMatchesStrictMaterialTraversal() {
        var level = MinecraftRefractedWorldPathTest.materialLevel(true, -1, -1, -1, -1, true, false);
        var padded = FrequencyMaterialWorldSnapshot.builder(level).includePath(new Vec3(0.25, 64.25, 0.25), new Vec3(15.75, 79.75, 15.75)).build();
        assertFalse(padded.supportsAirLegProof());
        var snapshot = FrequencyMaterialWorldSnapshot.builder(level).includePath(new Vec3(1.25, 65.25, 1.25), new Vec3(14.75, 78.75, 14.75)).build();
        assertTrue(snapshot.supportsAirLegProof());
        var interval = new SegmentAabbClip.Interval();
        assertTrue(Double.isFinite(snapshot.provenAirLeg(1.5, 70.5, 1.5, 3.5, 70.5, 1.5, interval)));
        assertEquals(Double.POSITIVE_INFINITY, snapshot.provenAirLeg(1.5, 70.5, 6.5, 10.5, 70.5, 6.5, interval));
        var legs = new SnapshotDiffractionLegs(snapshot, FREQUENCY);
        var random = new Random(113);
        for (int i = 0; i < 2048; i++) {
            double ax = random.nextDouble() * 15, az = random.nextDouble() * 15, bx = random.nextDouble() * 15, bz = random.nextDouble() * 15;
            if ((i & 1) == 0) { ax = Math.floor(ax); bz = Math.floor(bz); }
            var a = new WavePathGeometry.Point(ax, 70.5, az);
            var b = new WavePathGeometry.Point(bx, 70.5, bz);
            double distance = a.distanceTo(b);
            int obstruction = legs.obstruction(a, b);
            double loss = legs.lossDb(a, b, distance);
            FrequencyMaterialAttenuation.beginTraversalStats();
            try {
                assertEquals(legs.obstruction(a, b), obstruction);
                double expected = legs.lossDb(a, b, distance);
                if (Double.isNaN(expected)) assertTrue(Double.isNaN(loss));
                else assertEquals(expected, loss, 1.0e-12);
            } finally {
                FrequencyMaterialAttenuation.endTraversalStats();
            }
        }
    }

    @Test
    void stationaryProductionFallbackReplaysCompleteExactArrivals() {
        try (var config = mockStatic(FrequencyMaterialConfig.class, CALLS_REAL_METHODS)) {
            config.when(FrequencyMaterialConfig::diffractionEnabled).thenReturn(true);
            config.when(FrequencyMaterialConfig::maxDiffractionEdges).thenReturn(2);
            config.when(FrequencyMaterialConfig::maxReflectionBounces).thenReturn(3);
            var capture = capture(11, 8, 0);
            var from = new Vec3(4.094644563689299, 70.523695779665629, 3.083471950867219);
            var to = new Vec3(13.105680978420306, 70.435826160909269, 11.822829625150467);
            var tx = new FrequencyMotionSnapshot(from.x, from.y, from.z, 0, 0, 0);
            var rx = new FrequencyMotionSnapshot(to.x, to.y, to.z, 0, 0, 0);
            var signal = new FrequencySignal(FREQUENCY, 1.0, 0.0, SPEED);
            var geometry = capture.jointGeometry();
            var cache = geometry.world.jointPaths(capture.preparedSurfaces(), geometry.bounds);
            assertNotNull(cache);
            var selection = new WaveArrivalSelection();
            var workspace = new WaveDiffractionPairs.Workspace();
            var expected = new ArrayList<Component>();
            cache.setEnabled(false);
            assertTrue(capture.profileDiffraction(from, to, tx, rx, signal, 8, true, true, true, true, selection, workspace, null, WaveDiffractionPairs.Model.PRODUCTION));
            assertTrue(selection.profileJointFallback);
            selection.forEachSpectral((f, a, d, p) -> expected.add(new Component(f, a, d, p)));
            assertFalse(expected.isEmpty());
            cache.setEnabled(true);
            for (int repeat = 0; repeat < 4; repeat++) {
                assertTrue(capture.profileDiffraction(from, to, tx, rx, signal, 8, true, true, true, true, selection, workspace, null, WaveDiffractionPairs.Model.PRODUCTION));
                assertTrue(selection.profileJointFallback);
                assertEquals(repeat > 1, selection.profileDiffractionCacheHit);
                var actual = new ArrayList<Component>();
                selection.forEachSpectral((f, a, d, p) -> actual.add(new Component(f, a, d, p)));
                assertEquals(expected, actual);
            }
            assertTrue(cache.summary().contains("diffractionFallbackStores=1 "));
            assertTrue(cache.summary().contains("diffractionFallbackHits=2 "));
            cache.clear();
            assertTrue(capture.profileDiffraction(from, to, tx, rx, signal, 8, true, true, true, true, selection, workspace, null, WaveDiffractionPairs.Model.PRODUCTION));
            assertFalse(selection.profileDiffractionCacheHit);
        }
    }

}
