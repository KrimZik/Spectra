package com.krimzik.spectra.api.material;

import com.krimzik.spectra.api.FrequencySignal;
import com.krimzik.spectra.api.motion.FrequencyMotionSnapshot;
import com.krimzik.spectra.math.FrequencyDoppler;
import com.krimzik.spectra.math.FrequencyMath;
import com.krimzik.spectra.math.WavePathGeometry;
import com.krimzik.spectra.math.WavePathSolver;
import dev.ryanhcode.sable.companion.math.Pose3d;
import dev.ryanhcode.sable.sublevel.SubLevel;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.krimzik.spectra.api.material.MinecraftJointWavePathTest.BOUNDS;
import static com.krimzik.spectra.api.material.MinecraftJointWavePathTest.point;
import static com.krimzik.spectra.api.material.MinecraftJointWavePathTest.seed;
import static com.krimzik.spectra.api.material.MinecraftRefractedWorldPathTest.FREQUENCY;
import static com.krimzik.spectra.api.material.MinecraftRefractedWorldPathTest.SPEED;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

class MinecraftJointWavePhysicsTest {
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

    private static Vec3 crossing(MinecraftJointWavePath.Result result, int index) {
        return new Vec3(result.x(index), result.y(index), result.z(index));
    }

    private static FrequencyMotionSnapshot motion(Vec3 p, double vx, double vy, double vz) {
        return new FrequencyMotionSnapshot(p.x, p.y, p.z, vx, vy, vz);
    }

    private static double transmission(MinecraftJointWavePath.Result result, Vec3 source, Vec3 receiver) {
        double energy = 1.0, impedance = 1.0;
        for (int i = 0; i < result.crossingCount(); i++) {
            if (result.reflection(i)) continue;
            var prev = i == 0 ? source : crossing(result, i - 1);
            var p = crossing(result, i);
            var next = i == result.crossingCount() - 1 ? receiver : crossing(result, i + 1);
            double nextImpedance = impedance == 1.0 ? 3.0 : 1.0;
            double a = nextImpedance * Math.abs(p.x - prev.x) / p.distanceTo(prev);
            double b = impedance * Math.abs(next.x - p.x) / next.distanceTo(p);
            energy *= 4.0 * a * b / ((a + b) * (a + b));
            impedance = nextImpedance;
        }
        return energy;
    }

    @Test
    void planarAndMixedPathsUseSolvedAnglesAndPreserveGeometry() {
        var geometry = MinecraftJointWavePathTest.geometry(MinecraftRefractedWorldPathTest.slab());
        var resolver = MaterialWaveAccumulatorTest.resolver();
        var work = new MinecraftJointWavePath();
        var normal = new MinecraftJointWavePath.Result();
        var angle = new MinecraftJointWavePath.Result();
        var a = new Vec3(1.5, 66.5, 1.5);
        var surface = MinecraftJointWavePathTest.face(12, 7, 8);
        var prepared = WavePathSolver.prepareSurfaces(List.of(surface));
        for (int i = 0; i < 32; i++) {
            for (boolean reflected : new boolean[]{false, true}) {
                var b = new Vec3(reflected ? 2.25 : 12.5, 66.5, 5.0 + i * 0.12);
                var bounces = reflected ? seed(a, b, surface, 0) : List.<WavePathSolver.Bounce>of();
                assertTrue(work.evaluate(geometry, resolver, prepared, a, b, bounces, FREQUENCY, SPEED, true, normal));
                assertTrue(work.evaluatePhysics(geometry, resolver, prepared, a, b, bounces, FREQUENCY, SPEED, true, null, null, angle));
                assertEquals(normal.crossingCount(), angle.crossingCount());
                for (int j = 0; j < normal.crossingCount(); j++) {
                    assertEquals(normal.reflection(j), angle.reflection(j));
                    assertEquals(normal.x(j), angle.x(j), 1.0e-8);
                    assertEquals(normal.y(j), angle.y(j), 1.0e-8);
                    assertEquals(normal.z(j), angle.z(j), 1.0e-8);
                }
                assertEquals(normal.distance(), angle.distance(), 1.0e-9);
                assertEquals(normal.attenuationDb(), angle.attenuationDb(), 1.0e-9);
                assertEquals(normal.delaySeconds(), angle.delaySeconds(), 1.0e-16);
                assertEquals(normal.materialCollections(), angle.materialCollections());
                assertEquals(transmission(angle, a, b), angle.transmittedEnergyFraction(), 1.0e-12);
                assertEquals(reflected ? -0.5 : 1.0, angle.reflectionCoefficient(), 1.0e-12);
                assertEquals(FREQUENCY, angle.receivedFrequencyHz(), 0.0);
                double energy = angle.transmittedEnergyFraction();
                var reverse = reflected ? seed(b, a, surface, 0) : List.<WavePathSolver.Bounce>of();
                assertTrue(work.evaluatePhysics(geometry, resolver, prepared, b, a, reverse, FREQUENCY, SPEED, true, null, null, angle));
                assertEquals(energy, angle.transmittedEnergyFraction(), 1.0e-12);
                assertTrue(work.evaluatePhysics(geometry, resolver, prepared, a, b, bounces, FREQUENCY, SPEED, false, null, null, angle));
                assertEquals(1.0, angle.transmittedEnergyFraction(), 0.0);
            }
        }
    }

    @Test
    void cachedMaterialReflectionSupportsTotalInternalReflectionAndCoherentPhase() {
        var resolver = MaterialWaveAccumulatorTest.resolver();
        var cache = new WaveMaterialGeometryCache();
        var level = MinecraftRefractedWorldPathTest.materialLevel(true, -1, -1, -1, -1, false, false);
        var entry = cache.captureReflection(level, BOUNDS, resolver);
        var geometry = new MinecraftJointWavePath.Geometry(entry.snapshot(), entry, BOUNDS, List.of());
        var surface = entry.rawSurfaces().stream().filter(s -> s.center().x() == 8.0 && s.center().y() == 66.5 && s.center().z() == 5.5 && s.normal().x() == 1.0).findFirst().orElseThrow();
        var surfaces = WavePathSolver.prepareSurfaces(List.of(surface));
        var a = new Vec3(5.5, 66.5, 1.5);
        var b = new Vec3(5.5, 66.5, 9.5);
        var work = new MinecraftJointWavePath();
        var result = new MinecraftJointWavePath.Result();
        assertTrue(work.evaluatePhysics(geometry, resolver, surfaces, a, b, seed(a, b, surface, 0), FREQUENCY, SPEED, true, null, null, result));
        assertEquals(1, result.totalInternalReflections());
        assertEquals(1.0, result.reflectionMagnitude(), 0.0);
        double cos = 2.5 / Math.hypot(2.5, 4.0);
        double expected = 2.0 * Math.atan2(3.0 * Math.sqrt(4.0 * (1.0 - cos * cos) - 1.0), cos);
        assertEquals(expected, result.reflectionPhaseRadians(), 1.0e-12);
        assertEquals(Math.cos(expected), result.reflectionCoefficient(), 1.0e-12);
        assertEquals(Math.sin(expected), result.reflectionImaginaryCoefficient(), 1.0e-12);
        assertEquals(FrequencyMath.phaseAtTime(FREQUENCY, 0.0, expected, result.delaySeconds()), result.phaseRadians(FREQUENCY, 0.0), 1.0e-10);
        cache.invalidate(level);
        assertFalse(work.evaluatePhysics(geometry, resolver, surfaces, a, b, seed(a, b, surface, 0), FREQUENCY, SPEED, true, null, null, result));
        assertFalse(result.valid());
        assertEquals(0, result.totalInternalReflections());
        assertTrue(Double.isNaN(result.receivedFrequencyHz()));
    }

    @Test
    void movingEndpointsUseActualFirstAndLastMediumSpeeds() {
        var geometry = MinecraftJointWavePathTest.geometry(MinecraftRefractedWorldPathTest.slab());
        var resolver = MaterialWaveAccumulatorTest.resolver();
        var work = new MinecraftJointWavePath();
        var result = new MinecraftJointWavePath.Result();
        var a = new Vec3(5.5, 66.5, 1.5);
        var b = new Vec3(12.5, 66.5, 7.5);
        var tx = motion(a, 20.0, 0.0, 4.0);
        var rx = motion(b, -15.0, 0.0, 3.0);
        assertTrue(work.evaluatePhysics(geometry, resolver, null, a, b, List.of(), FREQUENCY, SPEED, true, tx, rx, result));
        assertEquals(1, result.crossingCount());
        var interfaceMotion = motion(crossing(result, 0), 0.0, 0.0, 0.0);
        double expected = FrequencyDoppler.receivedFrequencyHz(FrequencyDoppler.receivedFrequencyHz(FREQUENCY, SPEED * 0.5, tx, interfaceMotion), SPEED, interfaceMotion, rx);
        assertEquals(expected, result.receivedFrequencyHz(), 1.0e-6);
        double phase = result.phaseRadians(FREQUENCY, 0.2);
        assertEquals(FrequencyMath.phaseAtTime(expected, 0.1, phase, 0.0), result.phaseAtTime(FREQUENCY, 0.2, 0.1), 1.0e-8);
        assertFalse(work.evaluatePhysics(geometry, resolver, null, a, b, List.of(), FREQUENCY, SPEED, true, motion(a, SPEED, 0.0, 0.0), rx, result));
        assertFalse(result.valid());
    }

    @Test
    void rotatedShipRefractionAndReflectionUseCapturedVelocityAtEachInteraction() {
        var resolver = MaterialWaveAccumulatorTest.resolver();
        var cache = new WaveMaterialGeometryCache();
        var air = cache.captureReflection(MinecraftRefractedWorldPathTest.materialLevel(false, -1, -1, -1, -1, false, false), BOUNDS, resolver);
        var ship = cache.captureShip(MinecraftRefractedWorldPathTest.materialLevel(true, -1, -1, -1, -1, false, false), BOUNDS, resolver);
        var pose = new Pose3d();
        pose.position().set(7.5, 66.5, 7.5);
        pose.rotationPoint().set(7.5, 66.5, 7.5);
        pose.orientation().rotationY(0.21);
        pose.scale().set(0.9, 1.0, 0.95);
        var field = new WaveReceptionReflection.MotionField(point(0, 0, 0), point(3, 0, -2), point(0, 0, -0.3), point(0, 0, 0), point(0.3, 0, 0));
        var captured = new MinecraftJointWavePath.Ship(new Object(), pose, BOUNDS, ship, field);
        var localSurface = MinecraftJointWavePathTest.face(12, 7, 8);
        var surface = WaveReceptionReflection.transformSurface(localSurface, pose);
        var surfaces = WavePathSolver.prepareSurfaces(List.of(surface));
        var geometry = new MinecraftJointWavePath.Geometry(air.snapshot(), air, BOUNDS, List.of(captured), 0, new int[]{1});
        var a = pose.transformPosition(new Vec3(1.5, 66.5, 2.25));
        var b = pose.transformPosition(new Vec3(2.5, 66.5, 6.25));
        var tx = motion(a, 0.0, 0.0, 0.0);
        var rx = motion(b, 0.0, 0.0, 0.0);
        var work = new MinecraftJointWavePath();
        var result = new MinecraftJointWavePath.Result();
        assertTrue(work.evaluatePhysics(geometry, resolver, surfaces, a, b, seed(a, b, surface, 0), FREQUENCY, SPEED, true, tx, rx, result));
        assertEquals(5, result.crossingCount());
        double shifted = FREQUENCY, speed = SPEED;
        var previous = tx;
        for (int i = 0; i < result.crossingCount(); i++) {
            var p = crossing(result, i);
            var local = pose.transformPositionInverse(p);
            var velocity = field.velocityAt(point(local));
            var next = motion(p, velocity.x(), velocity.y(), velocity.z());
            shifted = FrequencyDoppler.receivedFrequencyHz(shifted, speed, previous, next);
            if (!result.reflection(i)) speed = speed == SPEED ? SPEED * 0.5 : SPEED;
            previous = next;
        }
        shifted = FrequencyDoppler.receivedFrequencyHz(shifted, speed, previous, rx);
        assertEquals(shifted, result.receivedFrequencyHz(), 1.0e-6);
        for (double hz : new double[]{FREQUENCY * 0.8, FREQUENCY * 1.2}) {
            var bandResult = new MinecraftJointWavePath.Result();
            assertTrue(work.evaluatePhysics(geometry, resolver, surfaces, a, b, seed(a, b, surface, 0), hz, SPEED, true, tx, rx, bandResult));
            assertEquals(hz * (shifted / FREQUENCY), bandResult.receivedFrequencyHz(), 1.0e-6);
            assertEquals(result.delaySeconds(), bandResult.delaySeconds(), 1.0e-12);
            assertEquals(result.amplitude(1.0), bandResult.amplitude(1.0), 1.0e-12);
        }

        var localMaterialFace = ship.rawSurfaces().stream().filter(s -> s.center().x() == 8.0 && s.center().y() == 66.5 && s.center().z() == 5.5 && s.normal().x() == 1.0).findFirst().orElseThrow();
        var materialFace = WaveReceptionReflection.transformSurface(localMaterialFace, pose);
        var materialSurfaces = WavePathSolver.prepareSurfaces(List.of(materialFace));
        var insideA = pose.transformPosition(new Vec3(5.5, 66.5, 1.5));
        var insideB = pose.transformPosition(new Vec3(5.5, 66.5, 9.5));
        var insideTx = motion(insideA, 0.0, 0.0, 0.0);
        var insideRx = motion(insideB, 0.0, 0.0, 0.0);
        assertTrue(work.evaluatePhysics(geometry, resolver, materialSurfaces, insideA, insideB, seed(insideA, insideB, materialFace, 0), FREQUENCY, SPEED, true, insideTx, insideRx, result));
        assertEquals(1, result.totalInternalReflections());
        assertEquals(1.0, result.reflectionMagnitude(), 0.0);
        var bounce = crossing(result, 0);
        var bounceVelocity = field.velocityAt(point(pose.transformPositionInverse(bounce)));
        var bounceMotion = motion(bounce, bounceVelocity.x(), bounceVelocity.y(), bounceVelocity.z());
        assertEquals(FrequencyDoppler.reflectedFrequencyHz(FREQUENCY, SPEED * 0.5, insideTx, bounceMotion, insideRx), result.receivedFrequencyHz(), 1.0e-6);
        var withoutMotion = new MinecraftJointWavePath.Ship(captured.frame.source(), pose, BOUNDS, ship);
        var incomplete = new MinecraftJointWavePath.Geometry(air.snapshot(), air, BOUNDS, List.of(withoutMotion), 0, new int[]{1});
        assertFalse(work.evaluatePhysics(incomplete, resolver, surfaces, a, b, seed(a, b, surface, 0), FREQUENCY, SPEED, true, tx, rx, result));
        assertFalse(result.valid());
    }

    @Test
    void shipJointScopesRequireExactCapturedPoseGeometryAndStationarity() {
        var resolver = MaterialWaveAccumulatorTest.resolver();
        var cache = new WaveMaterialGeometryCache();
        var world = cache.captureReflection(MinecraftRefractedWorldPathTest.materialLevel(false, -1, -1, -1, -1, false, false), BOUNDS, resolver);
        var local = cache.captureShip(MinecraftRefractedWorldPathTest.materialLevel(true, -1, -1, -1, -1, false, false), BOUNDS, resolver);
        var source = mock(SubLevel.class);
        var pose = new Pose3d();
        var zero = point(0, 0, 0);
        var still = new WaveReceptionReflection.MotionField(zero, zero, zero, zero, zero);
        var moving = new WaveReceptionReflection.MotionField(zero, point(1, 0, 0), zero, zero, zero);
        var first = new WaveReceptionReflection.Capture(world, BOUNDS, List.of(new WaveReceptionReflection.Ship(source, pose, BOUNDS, local, still)), 0L, resolver);
        var second = new WaveReceptionReflection.Capture(world, BOUNDS, List.of(new WaveReceptionReflection.Ship(source, new Pose3d(pose), BOUNDS, local, still)), 1L, resolver);
        Object token = first.jointGeometry().shipJointScope;
        assertNotNull(token);
        assertSame(token, second.jointGeometry().shipJointScope);
        var differentShip = new WaveReceptionReflection.Capture(world, BOUNDS, List.of(new WaveReceptionReflection.Ship(mock(SubLevel.class), pose, BOUNDS, local, still)), 1L, resolver);
        assertNotSame(token, differentShip.jointGeometry().shipJointScope);
        assertSame(first.preparedSurfaces(), second.preparedSurfaces());
        var shifted = new Pose3d(pose);
        shifted.position().set(0.125, 0.0, 0.0);
        var moved = new WaveReceptionReflection.Capture(world, BOUNDS, List.of(new WaveReceptionReflection.Ship(source, shifted, BOUNDS, local, still)), 2L, resolver);
        assertNotSame(token, moved.jointGeometry().shipJointScope);
        var rotatedPose = new Pose3d(shifted);
        rotatedPose.orientation().rotationY(0.3);
        var rotated = new WaveReceptionReflection.Capture(world, BOUNDS, List.of(new WaveReceptionReflection.Ship(source, rotatedPose, BOUNDS, local, still)), 3L, resolver);
        assertNotSame(moved.jointGeometry().shipJointScope, rotated.jointGeometry().shipJointScope);
        var movingCapture = new WaveReceptionReflection.Capture(world, BOUNDS, List.of(new WaveReceptionReflection.Ship(source, pose, BOUNDS, local, moving)), 4L, resolver);
        assertNull(movingCapture.jointGeometry().shipJointScope);
        var unknown = new WaveReceptionReflection.Capture(world, BOUNDS, List.of(new WaveReceptionReflection.Ship(source, pose, BOUNDS, local, null)), -1L, resolver);
        assertNull(unknown.jointGeometry().shipJointScope);
        var replacement = cache.captureShip(MinecraftRefractedWorldPathTest.materialLevel(true, -1, -1, 12, 4, false, false), BOUNDS, resolver);
        var edited = new WaveReceptionReflection.Capture(world, BOUNDS, List.of(new WaveReceptionReflection.Ship(source, pose, BOUNDS, replacement, still)), 5L, resolver);
        assertNotSame(token, edited.jointGeometry().shipJointScope);
        var surfaces = first.preparedSurfaces();
        assertNotNull(surfaces);
        assertSame(surfaces, first.jointGeometry().shipPreparedSurfaces);
    }

    @Test
    void shipArrivalReplayPreservesExactMotionAndStationarySolutions() {
        var resolver = MaterialWaveAccumulatorTest.resolver();
        var cache = new WaveMaterialGeometryCache();
        var air = cache.captureReflection(MinecraftRefractedWorldPathTest.materialLevel(false, -1, -1, -1, -1, false, false), BOUNDS, resolver);
        air.preparedSurfaces();
        var local = cache.captureShip(MinecraftRefractedWorldPathTest.materialLevel(true, -1, -1, -1, -1, false, false), BOUNDS, resolver);
        var pose = new Pose3d();
        pose.position().set(7.5, 66.5, 7.5);
        pose.rotationPoint().set(7.5, 66.5, 7.5);
        pose.orientation().rotationY(0.21);
        pose.scale().set(0.9, 1.0, 0.95);
        var zero = point(0, 0, 0);
        var stationary = new WaveReceptionReflection.MotionField(zero, zero, zero, zero, zero);
        var moving = new WaveReceptionReflection.MotionField(zero, point(3, 0, -2), point(0, 0, -0.3), zero, point(0.3, 0, 0));
        var surface = WaveReceptionReflection.transformSurface(MinecraftJointWavePathTest.face(12, 7, 8), pose);
        var surfaces = WavePathSolver.prepareSurfaces(List.of(surface));
        var source = new Object();
        var a = pose.transformPosition(new Vec3(1.5, 66.5, 2.25));
        var b = pose.transformPosition(new Vec3(2.5, 66.5, 6.25));
        var tx = motion(a, 0, 0, 0);
        var rx = motion(b, 0, 0, 0);
        var work = new MinecraftJointWavePath();
        for (boolean motion : new boolean[]{false, true}) {
            var ship = new MinecraftJointWavePath.Ship(source, pose, BOUNDS, local, motion ? moving : stationary);
            var geometry = new MinecraftJointWavePath.Geometry(air.snapshot(), air, BOUNDS, List.of(ship), 0, new int[]{1}, surfaces, motion ? null : new Object());
            for (int i = 0; i < 3; i++) {
                double phase = i * 0.17;
                var actual = new java.util.ArrayList<double[]>();
                var expected = new java.util.ArrayList<double[]>();
                cache.useStationaryPaths(false);
                assertTrue(work.visitSpectralCandidates(geometry, resolver, surfaces, a, b, FREQUENCY, SPEED, 2.0, phase, 2, 1, tx, rx, motion, ignored -> true, (f, amplitude, delay, offset) -> expected.add(new double[]{f, amplitude, delay, offset})));
                cache.useStationaryPaths(true);
                assertTrue(work.visitSpectralCandidates(geometry, resolver, surfaces, a, b, FREQUENCY, SPEED, 2.0, phase, 2, 1, tx, rx, motion, ignored -> true, (f, amplitude, delay, offset) -> actual.add(new double[]{f, amplitude, delay, offset})));
                assertEquals(1, expected.size());
                assertEquals(expected.size(), actual.size());
                double[] expectedArrival = expected.getFirst();
                double[] actualArrival = actual.getFirst();
                assertEquals(expectedArrival[0], actualArrival[0], 1.0e-6);
                assertEquals(expectedArrival[1], actualArrival[1], 1.0e-12);
                assertEquals(expectedArrival[2], actualArrival[2], 1.0e-16);
                assertEquals(expectedArrival[3], actualArrival[3], 1.0e-12);
            }
        }
        assertTrue(cache.jointPathSummary().contains("hits=2 misses=1"), cache.jointPathSummary());
        assertTrue(cache.jointPathSummary().contains("movingShipSpectralReuses=3"), cache.jointPathSummary());
    }

    @Test
    void movingSpectralScratchDoesNotRequirePersistentCacheScope() {
        var resolver = MaterialWaveAccumulatorTest.resolver();
        var cache = new WaveMaterialGeometryCache();
        var air = cache.captureReflection(MinecraftRefractedWorldPathTest.materialLevel(false, -1, -1, -1, -1, false, false), BOUNDS, resolver);
        var local = cache.captureShip(MinecraftRefractedWorldPathTest.materialLevel(true, -1, -1, -1, -1, false, false), BOUNDS, resolver);
        var pose = new Pose3d();
        pose.position().set(7.5, 66.5, 7.5);
        pose.rotationPoint().set(7.5, 66.5, 7.5);
        pose.orientation().rotationY(0.21);
        pose.scale().set(0.9, 1.0, 0.95);
        var zero = point(0, 0, 0);
        var moving = new WaveReceptionReflection.MotionField(zero, point(3, 0, -2), point(0, 0, -0.3), zero, point(0.3, 0, 0));
        var surface = WaveReceptionReflection.transformSurface(MinecraftJointWavePathTest.face(12, 7, 8), pose);
        var surfaces = WavePathSolver.prepareSurfaces(List.of(surface));
        var ship = new MinecraftJointWavePath.Ship(new Object(), pose, BOUNDS, local, moving);
        var geometry = new MinecraftJointWavePath.Geometry(air.snapshot(), air, BOUNDS, List.of(ship), 0, new int[]{1}, null, null);
        var a = pose.transformPosition(new Vec3(1.5, 66.5, 2.25));
        var b = pose.transformPosition(new Vec3(2.5, 66.5, 6.25));
        var tx = motion(a, 0, 0, 0);
        var rx = motion(b, 0, 0, 0);
        var work = new MinecraftJointWavePath();
        var reference = new MinecraftJointWavePath();
        reference.useMovingReuse(false);
        var before = new MinecraftJointWavePath.Profile(true);
        var after = new MinecraftJointWavePath.Profile(true);
        assertTrue(reference.visitProfiledSpectralCandidates(geometry, resolver, surfaces, a, b, FREQUENCY, SPEED, 2.0, 0.2, 2, 1, tx, rx, true, before));
        assertTrue(work.visitProfiledSpectralCandidates(geometry, resolver, surfaces, a, b, FREQUENCY, SPEED, 2.0, 0.2, 2, 1, tx, rx, true, after));
        assertEquals(2, before.candidateAttempts);
        assertEquals(1, after.candidateAttempts);
        var expected = new java.util.ArrayList<double[]>();
        var actual = new java.util.ArrayList<double[]>();
        var nested = new java.util.ArrayList<double[]>();
        assertTrue(reference.visitSpectralCandidates(geometry, resolver, surfaces, a, b, FREQUENCY, SPEED, 2.0, 0.2, 2, 1, tx, rx, true, MinecraftJointWavePath.ALL_FREQUENCIES, (f, amplitude, delay, phase) -> expected.add(new double[]{f, amplitude, delay, phase})));
        assertTrue(work.visitSpectralCandidates(geometry, resolver, surfaces, a, b, FREQUENCY, SPEED, 2.0, 0.2, 2, 1, tx, rx, true, MinecraftJointWavePath.ALL_FREQUENCIES, (f, amplitude, delay, phase) -> {
            assertTrue(work.visitSpectralCandidates(geometry, resolver, surfaces, a, b, FREQUENCY, SPEED, 2.0, 0.2, 2, 1, tx, rx, true, MinecraftJointWavePath.ALL_FREQUENCIES, (nf, na, nd, np) -> nested.add(new double[]{nf, na, nd, np})));
            actual.add(new double[]{f, amplitude, delay, phase});
        }));
        assertEquals(1, expected.size());
        assertEquals(1, actual.size());
        assertEquals(1, nested.size());
        for (var arrival : List.of(actual.getFirst(), nested.getFirst())) {
            assertEquals(expected.getFirst()[0], arrival[0], 1.0e-6);
            assertEquals(expected.getFirst()[1], arrival[1], 1.0e-12);
            assertEquals(expected.getFirst()[2], arrival[2], 1.0e-16);
            assertEquals(expected.getFirst()[3], arrival[3], 1.0e-12);
        }
        assertThrows(IllegalStateException.class, () -> work.visitSpectralCandidates(geometry, resolver, surfaces, a, b, FREQUENCY, SPEED, 2.0, 0.2, 2, 1, tx, rx, true, MinecraftJointWavePath.ALL_FREQUENCIES, (f, amplitude, delay, phase) -> { throw new IllegalStateException(); }));
        actual.clear();
        assertTrue(work.visitSpectralCandidates(geometry, resolver, surfaces, a, b, FREQUENCY, SPEED, 2.0, 0.2, 2, 1, tx, rx, true, MinecraftJointWavePath.ALL_FREQUENCIES, (f, amplitude, delay, phase) -> actual.add(new double[]{f, amplitude, delay, phase})));
        assertEquals(1, actual.size());
        assertEquals(expected.getFirst()[0], actual.getFirst()[0], 1.0e-6);
        assertEquals(expected.getFirst()[1], actual.getFirst()[1], 1.0e-12);
        assertEquals(expected.getFirst()[2], actual.getFirst()[2], 1.0e-16);
        assertEquals(expected.getFirst()[3], actual.getFirst()[3], 1.0e-12);
    }

    @Test
    void sableReceptionSelectsExistingJointSolversAndRejectsInvalidCapture() {
        var resolver = MaterialWaveAccumulatorTest.resolver();
        var cache = new WaveMaterialGeometryCache();
        var worldLevel = MinecraftRefractedWorldPathTest.materialLevel(false, -1, -1, -1, -1, false, false);
        var air = cache.captureReflection(worldLevel, BOUNDS, resolver);
        var local = cache.captureShip(MinecraftRefractedWorldPathTest.materialLevel(true, -1, -1, -1, -1, false, false), BOUNDS, resolver);
        var pose = new Pose3d();
        pose.position().set(7.5, 66.5, 7.5);
        pose.rotationPoint().set(7.5, 66.5, 7.5);
        pose.orientation().rotationY(0.21);
        pose.scale().set(0.9, 1.0, 0.95);
        var zero = point(0, 0, 0);
        var stationary = new WaveReceptionReflection.MotionField(zero, zero, zero, zero, zero);
        var moving = new WaveReceptionReflection.MotionField(zero, point(1, 0, 0), zero, zero, zero);
        var source = mock(SubLevel.class);
        var capture = new WaveReceptionReflection.Capture(air, BOUNDS, List.of(new WaveReceptionReflection.Ship(source, pose, BOUNDS, local, stationary)), 0L, resolver);
        var movingCapture = new WaveReceptionReflection.Capture(air, BOUNDS, List.of(new WaveReceptionReflection.Ship(source, pose, BOUNDS, local, moving)), 0L, resolver);
        var unknownCapture = new WaveReceptionReflection.Capture(air, BOUNDS, List.of(new WaveReceptionReflection.Ship(source, pose, BOUNDS, local, null)), -1L, resolver);
        var a = pose.transformPosition(new Vec3(1.5, 66.5, 2.25));
        var b = pose.transformPosition(new Vec3(12.5, 66.5, 6.25));
        var signal = new FrequencySignal(FREQUENCY, 2.0, 0.2, SPEED);
        var reference = new MinecraftJointWavePath.Result();
        assertTrue(capture.supportsStationaryRefraction());
        assertTrue(capture.evaluateJointCandidate(new MinecraftJointWavePath(), a, b, signal, List.of(), true, reference));
        var result = capture.evaluateStationaryRefraction(a, b, signal, 20.0, true);
        assertNotNull(result);
        assertEquals(2, result.crossingCount());
        assertEquals(reference.distance(), result.distance(), 1.0e-10);
        assertEquals(reference.delaySeconds(), result.delaySeconds(), 1.0e-17);
        assertEquals(reference.attenuationDb(), result.attenuationDb(), 1.0e-10);
        assertEquals(reference.amplitude(signal.amplitude()), result.amplitudeFactor() * signal.amplitude() / Math.max(1.0, result.distance()), 1.0e-12);
        assertFalse(movingCapture.supportsStationaryRefraction());
        assertFalse(unknownCapture.supportsStationaryRefraction());
        assertNull(movingCapture.evaluateStationaryRefraction(a, b, signal, 20.0, true));
        assertNull(unknownCapture.evaluateStationaryRefraction(a, b, signal, 20.0, true));
        var tx = motion(a, 2.0, 0.0, 3.0);
        var rx = motion(b, -1.0, 0.0, 2.0);
        assertTrue(movingCapture.evaluateJointPhysicalCandidate(new MinecraftJointWavePath(), a, b, signal, List.of(), true, tx, rx, reference));
        var movingResult = movingCapture.evaluateMovingRefraction(a, b, signal, 20.0, true, tx, rx);
        assertNotNull(movingResult);
        assertEquals(2, movingResult.crossingCount());
        assertEquals(reference.delaySeconds(), movingResult.delaySeconds(), 0.0);
        assertEquals(reference.amplitude(signal.amplitude()), movingResult.amplitude(signal.amplitude()), 0.0);
        assertEquals(reference.receivedFrequencyHz(), movingResult.receivedFrequencyHz(), 0.0);
        double shifted = FREQUENCY, speed = SPEED;
        var previous = tx;
        for (int i = 0; i < movingResult.crossingCount(); i++) {
            var crossing = crossing(movingResult, i);
            var velocity = moving.velocityAt(point(pose.transformPositionInverse(crossing)));
            var next = motion(crossing, velocity.x(), velocity.y(), velocity.z());
            shifted = FrequencyDoppler.receivedFrequencyHz(shifted, speed, previous, next);
            speed = speed == SPEED ? SPEED * 0.5 : SPEED;
            previous = next;
        }
        assertEquals(FrequencyDoppler.receivedFrequencyHz(shifted, speed, previous, rx), movingResult.receivedFrequencyHz(), 1.0e-6);
        assertNull(movingCapture.evaluateMovingRefraction(a, b, signal, 0.0, true, tx, rx));
        assertFalse(movingResult.valid());
        assertNull(unknownCapture.evaluateMovingRefraction(a, b, signal, 20.0, true, tx, rx));
        assertNull(movingCapture.evaluateMovingRefraction(a, b, signal, 20.0, true, rx, tx));

        assertNull(capture.evaluateStationaryRefraction(a, b, signal, 0.0, true));
        assertFalse(result.valid());
        assertSame(result, capture.evaluateStationaryRefraction(a, b, signal, 20.0, false));
        assertEquals(1.0, result.transmittedEnergyFraction(), 0.0);
        cache.invalidate(worldLevel);
        assertNull(capture.evaluateStationaryRefraction(a, b, signal, 20.0, true));
    }

    @Test
    void spectralMixedArrivalUsesSolvedFrequencyBeforeFiltering() {
        var geometry = MinecraftJointWavePathTest.geometry(MinecraftRefractedWorldPathTest.slab());
        var resolver = MaterialWaveAccumulatorTest.resolver();
        var a = new Vec3(1.5, 66.5, 1.5);
        var b = new Vec3(2.25, 66.5, 6.25);
        var tx = motion(a, 2.0, 0.0, 3.0);
        var rx = motion(b, -1.0, 0.0, 2.0);
        var surface = MinecraftJointWavePathTest.face(12, 7, 8);
        var surfaces = WavePathSolver.prepareSurfaces(List.of(surface));
        var work = new MinecraftJointWavePath();
        var expected = new MinecraftJointWavePath.Result();
        assertTrue(work.evaluatePhysics(geometry, resolver, surfaces, a, b, seed(a, b, surface, 0), FREQUENCY, SPEED, true, tx, rx, expected));
        assertTrue(expected.crossingCount() > 1);
        var received = new java.util.ArrayList<double[]>();
        double shifted = expected.receivedFrequencyHz();
        assertTrue(work.visitSpectralCandidates(geometry, resolver, surfaces, a, b, FREQUENCY, SPEED, 2.0, 0.2, 2, 1, tx, rx, true, f -> Math.abs(f - shifted) < 1.0e-6, (f, amplitude, delay, phase) -> received.add(new double[]{f, amplitude, delay, phase})));
        assertEquals(1, received.size());
        assertEquals(shifted, received.getFirst()[0], 1.0e-6);
        assertEquals(expected.amplitude(2.0), received.getFirst()[1], 1.0e-12);
        assertEquals(expected.delaySeconds(), received.getFirst()[2], 1.0e-16);
        assertEquals(expected.phaseOffset(0.2), received.getFirst()[3], 1.0e-12);
        received.clear();
        assertTrue(work.visitSpectralCandidates(geometry, resolver, surfaces, a, b, FREQUENCY, SPEED, 2.0, 0.2, 2, 1, tx, rx, true, f -> false, (f, amplitude, delay, phase) -> received.add(new double[]{f, amplitude, delay, phase})));
        assertTrue(received.isEmpty());
    }

    @Test
    void movingTopologyReuseAcrossAlternatingSurfacesPreservesExactPhysicalResults() {
        var geometry = MinecraftJointWavePathTest.geometry(MinecraftRefractedWorldPathTest.slab());
        var resolver = MaterialWaveAccumulatorTest.resolver();
        var faces = List.of(MinecraftJointWavePathTest.face(12, 7, 8), MinecraftJointWavePathTest.face(13, 7, 8));
        var surfaces = WavePathSolver.prepareSurfaces(faces);
        var work = new MinecraftJointWavePath();
        var reference = new MinecraftJointWavePath();
        reference.useMovingReuse(false);
        var actual = new MinecraftJointWavePath.Result();
        var expected = new MinecraftJointWavePath.Result();
        int reused = 0;
        for (int i = 0; i < 96; i++) {
            var a = new Vec3(1.53 + i * 0.002, 66.5, 1.37 + i * 0.007);
            var b = new Vec3(2.29 + i * 0.003, 66.5, 5.19 + i * 0.013);
            var tx = motion(a, 4.0, 0.0, -2.0);
            var rx = motion(b, -3.0, 0.0, 1.0);
            int index = i & 1;
            var bounces = seed(a, b, faces.get(index), index);
            assertTrue(reference.evaluatePhysics(geometry, resolver, surfaces, a, b, bounces, FREQUENCY, SPEED, true, tx, rx, expected));
            assertTrue(work.evaluatePhysics(geometry, resolver, surfaces, a, b, bounces, FREQUENCY, SPEED, true, tx, rx, actual));
            assertSamePhysicalResult(expected, actual);
            if (actual.planarTopologyReused()) reused++;
        }
        assertTrue(reused >= 80, "Reused topologies: " + reused);
        MinecraftRefractedWorldPathTest.configure(0.65, null);
        var a = new Vec3(1.53, 66.5, 1.37);
        var b = new Vec3(2.29, 66.5, 5.19);
        var tx = motion(a, 4.0, 0.0, -2.0);
        var rx = motion(b, -3.0, 0.0, 1.0);
        var bounces = seed(a, b, faces.getFirst(), 0);
        assertFalse(work.evaluatePhysics(geometry, resolver, surfaces, a, b, bounces, FREQUENCY, SPEED, true, tx, rx, actual));
        geometry = MinecraftJointWavePathTest.geometry(MinecraftRefractedWorldPathTest.slab());
        assertTrue(reference.evaluatePhysics(geometry, resolver, surfaces, a, b, bounces, FREQUENCY, SPEED, true, tx, rx, expected));
        assertTrue(work.evaluatePhysics(geometry, resolver, surfaces, a, b, bounces, FREQUENCY, SPEED, true, tx, rx, actual));
        assertFalse(actual.planarTopologyReused());
        assertSamePhysicalResult(expected, actual);
    }

    private static void assertSamePhysicalResult(MinecraftJointWavePath.Result expected, MinecraftJointWavePath.Result actual) {
        assertEquals(expected.crossingCount(), actual.crossingCount());
        assertEquals(expected.receivedFrequencyHz(), actual.receivedFrequencyHz(), 0.0);
        assertEquals(expected.distance(), actual.distance(), 0.0);
        assertEquals(expected.delaySeconds(), actual.delaySeconds(), 0.0);
        assertEquals(expected.attenuationDb(), actual.attenuationDb(), 0.0);
        assertEquals(expected.transmittedEnergyFraction(), actual.transmittedEnergyFraction(), 0.0);
        assertEquals(expected.reflectionMagnitude(), actual.reflectionMagnitude(), 0.0);
        assertEquals(expected.reflectionPhaseRadians(), actual.reflectionPhaseRadians(), 0.0);
        for (int i = 0; i < expected.crossingCount(); i++) {
            assertEquals(expected.reflection(i), actual.reflection(i));
            assertEquals(expected.x(i), actual.x(i), 0.0);
            assertEquals(expected.y(i), actual.y(i), 0.0);
            assertEquals(expected.z(i), actual.z(i), 0.0);
        }
    }

    @Test
    void movingSpectralReusePreservesDiscoveryFilteringAndNewArrivals() {
        var geometry = MinecraftJointWavePathTest.geometry(MinecraftRefractedWorldPathTest.slab());
        var resolver = MaterialWaveAccumulatorTest.resolver();
        var surfaces = WavePathSolver.prepareSurfaces(List.of(MinecraftJointWavePathTest.face(12, 4.0, 2.0), MinecraftJointWavePathTest.face(1, 7.0, 8.0)));
        var work = new MinecraftJointWavePath();
        var reference = new MinecraftJointWavePath();
        reference.useMovingReuse(false);
        int nonempty = 0;
        var counts = new java.util.HashSet<Integer>();
        for (int i = 0; i < 96; i++) {
            var a = new Vec3(2.17, 66.5, 1.73 + i * 0.09);
            var b = new Vec3(3.13, 66.5, 2.21 + i * 0.09);
            var tx = motion(a, 2.0, 0.0, 3.0);
            var rx = motion(b, -1.0, 0.0, 2.0);
            int depth = 1 + i % 3;
            double min = i % 4 == 0 ? FREQUENCY : FREQUENCY - 1000.0;
            java.util.function.DoublePredicate matches = frequency -> frequency >= min && frequency <= FREQUENCY + 1000.0;
            var actual = new java.util.ArrayList<double[]>();
            var expected = new java.util.ArrayList<double[]>();
            boolean solved = work.visitSpectralCandidates(geometry, resolver, surfaces, a, b, FREQUENCY, SPEED, 2.0, 0.2, 8, depth, tx, rx, true, matches, (f, amplitude, delay, phase) -> actual.add(new double[]{f, amplitude, delay, phase}));
            assertEquals(reference.visitSpectralCandidates(geometry, resolver, surfaces, a, b, FREQUENCY, SPEED, 2.0, 0.2, 8, depth, tx, rx, true, matches, (f, amplitude, delay, phase) -> expected.add(new double[]{f, amplitude, delay, phase})), solved);
            assertEquals(expected.size(), actual.size());
            for (int j = 0; j < expected.size(); j++) assertArrayEquals(expected.get(j), actual.get(j), 0.0);
            if (solved) {
                counts.add(actual.size());
                if (!actual.isEmpty()) nonempty++;
            }
        }
        assertTrue(nonempty > 0);
        assertTrue(counts.size() > 1, "Expected changing arrival counts");
    }

    @Test
    void worldOnlyMovingRefractionUsesCapturedPhysicalSolver() {
        var resolver = MaterialWaveAccumulatorTest.resolver();
        var cache = new WaveMaterialGeometryCache();
        var world = cache.captureReflection(MinecraftRefractedWorldPathTest.materialLevel(true, -1, -1, -1, -1, false, false), BOUNDS, resolver);
        var capture = new WaveReceptionReflection.Capture(world, BOUNDS, List.of(), 0L, resolver);
        var a = new Vec3(1.5, 66.5, 2.25);
        var b = new Vec3(12.5, 66.5, 6.25);
        var tx = motion(a, 2.0, 0.0, 3.0);
        var rx = motion(b, -1.0, 0.0, 2.0);
        var signal = new FrequencySignal(FREQUENCY, 2.0, 0.2, SPEED);
        var reference = new MinecraftJointWavePath.Result();
        assertTrue(capture.evaluateJointPhysicalCandidate(new MinecraftJointWavePath(), a, b, signal, List.of(), true, tx, rx, reference));
        var actual = capture.evaluateMovingRefraction(a, b, signal, 20.0, true, tx, rx);
        assertNotNull(actual);
        assertEquals(2, actual.crossingCount());
        assertEquals(reference.receivedFrequencyHz(), actual.receivedFrequencyHz(), 0.0);
        assertEquals(reference.delaySeconds(), actual.delaySeconds(), 0.0);
        assertEquals(reference.amplitude(signal.amplitude()), actual.amplitude(signal.amplitude()), 0.0);
        assertNull(capture.evaluateMovingRefraction(a, b, signal, 0.0, true, tx, rx));
        assertFalse(actual.valid());
    }

    @Test
    void movingWorldSourceUsesMaterialFrameFrequencyAndRetardedDelay() {
        var curve = new FrequencyMaterialFrequencyCurve(new double[]{100.0, 110.0, 120.0}, new double[]{1.0, 2.0, 3.0});
        MinecraftRefractedWorldPathTest.configure(0.5, curve);
        var geometry = MinecraftJointWavePathTest.geometry(MinecraftRefractedWorldPathTest.slab());
        var work = new MinecraftJointWavePath();
        var result = new MinecraftJointWavePath.Result();
        var source = new Vec3(1.5, 66.5, 2.5);
        var receiver = new Vec3(12.5, 66.5, 2.5);
        var resolver = MaterialWaveAccumulatorTest.resolver();
        assertTrue(work.evaluatePhysics(geometry, resolver, null, source, receiver, List.of(), 100.0, 100.0, false, motion(source, 10.0, 0.0, 0.0), motion(receiver, 0.0, 0.0, 0.0), result));
        assertEquals(2, result.crossingCount());
        assertEquals(100.0 / 0.9, result.receivedFrequencyHz(), 1.0e-10);
        assertEquals(12.0 * curve.multiplier(100.0 / 0.9), result.attenuationDb(), 1.0e-9);
        assertEquals(0.15 / 0.9, result.delaySeconds(), 1.0e-12);
        assertTrue(work.evaluatePhysics(geometry, resolver, null, source, receiver, List.of(), 100.0, 100.0, false, null, null, result));
        assertEquals(12.0, result.attenuationDb(), 1.0e-10);
        assertEquals(0.15, result.delaySeconds(), 1.0e-12);
    }

    @Test
    void translatingShipUsesLocalFrequencyRatherThanWorldFrequency() {
        var curve = new FrequencyMaterialFrequencyCurve(new double[]{90.0, 100.0, 110.0}, new double[]{1.0, 2.0, 3.0});
        MinecraftRefractedWorldPathTest.configure(0.5, curve);
        var resolver = MaterialWaveAccumulatorTest.resolver();
        var cache = new WaveMaterialGeometryCache();
        var air = cache.captureReflection(MinecraftRefractedWorldPathTest.materialLevel(false, -1, -1, -1, -1, false, false), BOUNDS, resolver);
        var ship = cache.captureShip(MinecraftRefractedWorldPathTest.materialLevel(true, -1, -1, -1, -1, false, false), BOUNDS, resolver);
        var pose = new Pose3d();
        pose.position().set(7.5, 66.5, 7.5);
        pose.rotationPoint().set(7.5, 66.5, 7.5);
        pose.scale().set(1.0, 1.0, 1.0);
        var zero = point(0, 0, 0);
        var field = new WaveReceptionReflection.MotionField(zero, point(5, 0, 0), zero, zero, zero);
        var captured = new MinecraftJointWavePath.Ship(new Object(), pose, BOUNDS, ship, field);
        var geometry = new MinecraftJointWavePath.Geometry(air.snapshot(), air, BOUNDS, List.of(captured));
        var source = new Vec3(1.5, 66.5, 2.5);
        var receiver = new Vec3(12.5, 66.5, 2.5);
        var work = new MinecraftJointWavePath();
        var result = new MinecraftJointWavePath.Result();
        assertTrue(work.evaluatePhysics(geometry, resolver, null, source, receiver, List.of(), 100.0, 100.0, false, motion(source, 0.0, 0.0, 0.0), motion(receiver, 0.0, 0.0, 0.0), result));
        assertEquals(2, result.crossingCount());
        assertEquals(100.0, result.receivedFrequencyHz(), 1.0e-10);
        assertEquals(12.0 * curve.multiplier(95.0), result.attenuationDb(), 1.0e-9);
        double exitAge = 4.5 / 95.0;
        double entryAge = exitAge + 4.0 / 45.0;
        double expected = entryAge + (2.5 - 5.0 * entryAge) / 100.0;
        assertEquals(expected, result.delaySeconds(), 1.0e-12);
        var reference = new MinecraftJointWavePath();
        reference.useMovingReuse(false);
        var expectedResult = new MinecraftJointWavePath.Result();
        var tx = motion(source, 0.0, 0.0, 0.0);
        var rx = motion(receiver, 0.0, 0.0, 0.0);
        try (var band = FrequencyMaterialRules.beginMovingBand(90.0, 110.0)) {
            assertTrue(work.evaluatePhysics(geometry, resolver, null, source, receiver, List.of(), 100.0, 100.0, false, tx, rx, result));
        }
        for (int i = 0; i < 17; i++) {
            double hz = 90.0 + i * 1.25;
            assertTrue(reference.evaluatePhysics(geometry, resolver, null, source, receiver, List.of(), hz, 100.0, false, tx, rx, expectedResult));
            assertTrue(work.evaluatePhysics(geometry, resolver, null, source, receiver, List.of(), hz, 100.0, false, tx, rx, result));
            assertEquals(expectedResult.attenuationDb(), result.attenuationDb(), 0.0);
            assertEquals(expectedResult.receivedFrequencyHz(), result.receivedFrequencyHz(), 0.0);
            assertEquals(expectedResult.delaySeconds(), result.delaySeconds(), 0.0);
            assertEquals(expectedResult.amplitude(1.0), result.amplitude(1.0), 0.0);
        }

    }

}
