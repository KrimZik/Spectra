package com.krimzik.spectra.api.material;

import com.krimzik.spectra.api.FrequencySignal;
import com.krimzik.spectra.api.motion.FrequencyMotionSnapshot;
import com.krimzik.spectra.math.FrequencyDoppler;
import com.krimzik.spectra.math.WavePathGeometry;
import dev.ryanhcode.sable.companion.math.Pose3d;
import dev.ryanhcode.sable.sublevel.SubLevel;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.mockStatic;

class WaveDiffractionShipSnapshotTest {
    private static final double FREQUENCY = 915000000.0, SPEED = 299792458.0;
    private static final WaveMaterialGeometryCache.Bounds BOUNDS = new WaveMaterialGeometryCache.Bounds(0, 65, 0, 15, 78, 15);
    private static final Vec3 SOURCE = new Vec3(6.5, 70.5, 3.25), RECEIVER = new Vec3(3.25, 70.5, 6.5), CORNER = new Vec3(4, 70.5, 4);
    private static final WavePathGeometry.Point ZERO = new WavePathGeometry.Point(0, 0, 0);
    private static final WaveReceptionReflection.MotionField STILL = new WaveReceptionReflection.MotionField(ZERO, ZERO, ZERO, ZERO, ZERO);
    private boolean enabled;
    private record Arrival(double amplitude, double delay, double phase) {}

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

    private static WavePathGeometry.Point point(Vec3 p) {
        return new WavePathGeometry.Point(p.x, p.y, p.z);
    }

    private static FrequencyMotionSnapshot motion(Vec3 p, WavePathGeometry.Point v) {
        return new FrequencyMotionSnapshot(p.x, p.y, p.z, v.x(), v.y(), v.z());
    }

    private static Pose3d pose(double angle) {
        var pose = new Pose3d();
        pose.rotationPoint().set(6.0, 70.5, 6.0);
        pose.position().set(6.0, 70.5, 6.0);
        pose.orientation().rotationY(angle);
        return pose;
    }

    private static WaveReceptionReflection.Capture capture(WaveMaterialGeometryCache.Entry world, WaveMaterialGeometryCache.Entry local, SubLevel owner, Pose3d pose, WaveReceptionReflection.MotionField motion, MinecraftWaveMediumResolver resolver) {
        return new WaveReceptionReflection.Capture(world, BOUNDS, List.of(new WaveReceptionReflection.Ship(owner, pose, BOUNDS, local, motion)), 0L, resolver);
    }

    @Test
    void rotatedShipReusesLocalEdgesAndWorldBlockersRejectLegs() {
        var cache = new WaveMaterialGeometryCache();
        var resolver = MaterialWaveAccumulatorTest.resolver();
        var world = cache.captureReflection(MinecraftRefractedWorldPathTest.materialLevel(false, -1, -1, -1, -1, false, false), BOUNDS, resolver);
        var blockedWorld = cache.captureReflection(MinecraftRefractedWorldPathTest.materialLevel(false, -1, -1, 5, 3, false, false), BOUNDS, resolver);
        var local = cache.captureShip(MinecraftRefractedWorldPathTest.materialLevel(true, -1, -1, -1, -1, true, false), BOUNDS, resolver);
        assertNotNull(world);
        assertNotNull(blockedWorld);
        assertNotNull(local);
        var edges = local.diffractionEdges();
        assertFalse(edges.isEmpty());
        var owner = mock(SubLevel.class);
        var signal = new FrequencySignal(FREQUENCY, 1.0, 0.2, SPEED);
        var reference = new ArrayList<Arrival>();
        for (double angle : new double[]{0.0, 0.31, -0.47}) {
            var pose = pose(angle);
            var capture = capture(world, local, owner, pose, STILL, resolver);
            var a = pose.transformPosition(SOURCE);
            var b = pose.transformPosition(RECEIVER);
            var corner = point(pose.transformPosition(CORNER));
            var arrivals = new ArrayList<Arrival>();
            assertTrue(capture.visitStationaryDiffractionCandidates(a, b, signal, (bend, amplitude, delay, phase) -> {
                if (bend.distanceTo(corner) < 1.0e-9) arrivals.add(new Arrival(amplitude, delay, phase));
            }));
            assertEquals(1, arrivals.size());
            assertSame(edges, local.diffractionEdges());
            if (reference.isEmpty()) reference.addAll(arrivals);
            else {
                assertEquals(reference.getFirst().amplitude(), arrivals.getFirst().amplitude(), 1.0e-12);
                assertEquals(reference.getFirst().delay(), arrivals.getFirst().delay(), 1.0e-18);
                assertEquals(reference.getFirst().phase(), arrivals.getFirst().phase(), 1.0e-12);
            }
        }
        var blocked = capture(blockedWorld, local, owner, pose(0.0), STILL, resolver);
        var arrivals = new ArrayList<WavePathGeometry.Point>();
        assertTrue(blocked.visitStationaryDiffractionCandidates(SOURCE, RECEIVER, signal, (bend, amplitude, delay, phase) -> arrivals.add(bend)));
        assertFalse(arrivals.contains(point(CORNER)));
    }

    @Test
    void rotatingShipShiftsStationaryEndpointsAndRejectsUnsupportedCaptures() {
        var cache = new WaveMaterialGeometryCache();
        var resolver = MaterialWaveAccumulatorTest.resolver();
        var world = cache.captureReflection(MinecraftRefractedWorldPathTest.materialLevel(false, -1, -1, -1, -1, false, false), BOUNDS, resolver);
        var local = cache.captureShip(MinecraftRefractedWorldPathTest.materialLevel(true, -1, -1, -1, -1, true, false), BOUNDS, resolver);
        assertNotNull(world);
        assertNotNull(local);
        var owner = mock(SubLevel.class);
        var pose = pose(0.31);
        var field = new WaveReceptionReflection.MotionField(new WavePathGeometry.Point(6, 70.5, 6), new WavePathGeometry.Point(2, 0, -3), new WavePathGeometry.Point(0, 0, -0.5), ZERO, new WavePathGeometry.Point(0.5, 0, 0));
        var capture = capture(world, local, owner, pose, field, resolver);
        var a = pose.transformPosition(SOURCE);
        var b = pose.transformPosition(RECEIVER);
        var bend = pose.transformPosition(CORNER);
        var tx = motion(a, ZERO);
        var rx = motion(b, ZERO);
        var velocity = field.velocityAt(point(CORNER));
        var edge = motion(bend, velocity);
        var signal = new FrequencySignal(FREQUENCY, 1.0, 0.2, SPEED);
        double shifted = FrequencyDoppler.reflectedFrequencyHz(FREQUENCY, SPEED, tx, edge, rx);
        double delay = WaveDiffractionPaths.movingEdgeDelay(SPEED, tx, rx, point(bend), velocity);
        assertNotEquals(FREQUENCY, shifted);
        var arrivals = new ArrayList<Arrival>();
        assertTrue(capture.forEachDiffractionSpectralComponent(tx, rx, signal, 8, false, frequency -> Math.abs(frequency - shifted) <= 1.0e-4, (frequency, amplitude, age, phase) -> {
            assertEquals(shifted, frequency, 1.0e-4);
            arrivals.add(new Arrival(amplitude, age, phase));
        }));
        assertTrue(arrivals.stream().anyMatch(arrival -> Math.abs(arrival.delay() - delay) < 1.0e-18));
        try (var config = mockStatic(FrequencyMaterialConfig.class, CALLS_REAL_METHODS)) {
            config.when(FrequencyMaterialConfig::diffractionEnabled).thenReturn(true);
            config.when(FrequencyMaterialConfig::maxDiffractionEdges).thenReturn(1);
            var production = capture(world, local, owner, pose, field, resolver);
            var received = new ArrayList<Arrival>();
            assertTrue(production.forEachReceptionDiffractionComponent(tx, rx, signal, 8, false, frequency -> Math.abs(frequency - shifted) <= 1.0e-4, (frequency, amplitude, age, phase) -> {
                assertEquals(shifted, frequency, 1.0e-4);
                received.add(new Arrival(amplitude, age, phase));
            }));
            assertEquals(arrivals, received);
            var incomplete = capture(world, local, owner, pose, null, resolver);
            assertFalse(incomplete.forEachReceptionDiffractionComponent(tx, rx, signal, 8, false, ignored -> true, (frequency, amplitude, age, phase) -> fail("Missing motion")));
        }

        assertFalse(capture.forEachDiffractionBandComponent(a, b, signal, 8, false, (frequency, amplitude, age, phase) -> fail("Moving ship must use spectral capture")));
        var unknown = capture(world, local, owner, pose, null, resolver);
        assertFalse(unknown.forEachDiffractionSpectralComponent(tx, rx, signal, 8, false, ignored -> true, (frequency, amplitude, age, phase) -> fail("Missing motion")));
        var scaledPose = new Pose3d(pose);
        scaledPose.scale().set(0.9, 1.0, 1.0);
        var scaled = capture(world, local, owner, scaledPose, STILL, resolver);
        assertFalse(scaled.forEachDiffractionSpectralComponent(tx, rx, signal, 8, false, ignored -> true, (frequency, amplitude, age, phase) -> fail("Non-rigid geometry")));
    }
    @Test
    void movingCoupledShipPathsUseCapturedGeometryAndSharedSelection() {
        var cache = new WaveMaterialGeometryCache();
        var resolver = MaterialWaveAccumulatorTest.resolver();
        var world = cache.captureReflection(MinecraftRefractedWorldPathTest.materialLevel(false, -1, -1, -1, -1, false, false), BOUNDS, resolver);
        var local = cache.captureShip(MinecraftRefractedWorldPathTest.materialLevel(true, -1, -1, 11, 8, true, false), BOUNDS, resolver);
        assertNotNull(world);
        assertNotNull(local);
        var owner = mock(SubLevel.class);
        var from = new Vec3(3.5, 70.5, 0.25);
        var to = new Vec3(15.25, 70.5, 12.0);
        var signal = new FrequencySignal(FREQUENCY, 1.0, 0.2, SPEED);
        var workspace = new WaveDiffractionPairs.Workspace();
        var selection = new WaveArrivalSelection();
        record Spectral(double frequency, double amplitude, double delay, double phase) {}
        for (double angle : new double[]{0.0, -0.03}) {
            var pose = pose(angle);
            var field = new WaveReceptionReflection.MotionField(new WavePathGeometry.Point(6, 70.5, 6), new WavePathGeometry.Point(2, 0, -3), new WavePathGeometry.Point(0, 0, -0.5), ZERO, new WavePathGeometry.Point(0.5, 0, 0));
            var ship = new WaveReceptionReflection.Ship(owner, pose, BOUNDS, local, field);
            var capture = new WaveReceptionReflection.Capture(world, BOUNDS, List.of(ship), 0L, resolver);
            assertNotNull(capture.prepareDiffractionProfile());
            var a = pose.transformPosition(from);
            var b = pose.transformPosition(to);
            var tx = motion(a, ZERO);
            var rx = motion(b, ZERO);
            var reference = new WaveArrivalSelection();
            var referenceWorkspace = new WaveDiffractionPairs.Workspace();
            var legs = new SnapshotDiffractionLegs(capture.jointGeometry(), FREQUENCY);
            reference.reset(8, FREQUENCY);
            local.diffractionPairs().visitCoupledPathsInFrame(point(pose.transformPositionInverse(a)), point(pose.transformPositionInverse(b)), point(a), point(b), ship, referenceWorkspace, FREQUENCY, SPEED, 1.0, signal.phaseRadians(), reference, legs, tx, rx, ignored -> true);
            assertTrue(capture.profileDiffraction(a, b, tx, rx, signal, 8, false, false, false, true, selection, workspace, (first, second, amplitude, distance, v1, v2) -> fail("Isolated profile must not run"), WaveDiffractionPairs.Model.COUPLED));
            var expected = new ArrayList<Spectral>();
            var actual = new ArrayList<Spectral>();
            reference.forEachSpectral((frequency, amplitude, delay, phase) -> expected.add(new Spectral(frequency, amplitude, delay, phase)));
            selection.forEachSpectral((frequency, amplitude, delay, phase) -> actual.add(new Spectral(frequency, amplitude, delay, phase)));
            assertFalse(expected.isEmpty());
            assertEquals(expected, actual);
            assertTrue(actual.stream().anyMatch(arrival -> arrival.frequency() != FREQUENCY));
            assertEquals(referenceWorkspace.offered, workspace.offered);
            try (var config = mockStatic(FrequencyMaterialConfig.class, CALLS_REAL_METHODS)) {
                config.when(FrequencyMaterialConfig::diffractionEnabled).thenReturn(true);
                config.when(FrequencyMaterialConfig::maxDiffractionEdges).thenReturn(2);
                var production = new WaveReceptionReflection.Capture(world, BOUNDS, List.of(ship), 0L, resolver);
                assertTrue(production.profileDiffraction(a, b, tx, rx, signal, 8, false, true, true, true, selection, workspace, null, WaveDiffractionPairs.Model.COUPLED));
                expected.clear();
                actual.clear();
                selection.forEachSpectral((f, amp, d, p) -> expected.add(new Spectral(f, amp, d, p)));
                assertTrue(production.forEachReceptionDiffractionComponent(tx, rx, signal, 8, false, ignored -> true, (f, amp, d, p) -> actual.add(new Spectral(f, amp, d, p))));
                assertEquals(expected, actual);
                assertTrue(actual.size() <= 7);
                assertFalse(production.forEachReceptionDiffractionBandComponent(a, b, signal, 8, false, (f, amp, d, p) -> fail("Stationary sampler must not accept moving geometry")));
            }
        }
    }

    @Test
    void partialWorldArrivalsSurviveUnrelatedMotionButNotOverlappingShip() {
        var cache = new WaveMaterialGeometryCache();
        var resolver = MaterialWaveAccumulatorTest.resolver();
        var world = cache.captureReflection(MinecraftRefractedWorldPathTest.materialLevel(true, -1, -1, -1, -1, true, false), BOUNDS, resolver);
        var local = cache.captureShip(MinecraftRefractedWorldPathTest.materialLevel(true, -1, -1, -1, -1, true, false), BOUNDS, resolver);
        assertNotNull(world);
        assertNotNull(local);
        assertTrue(world.diffractionEdges().size() >= 4);
        var owner = mock(SubLevel.class);
        var field = new WaveReceptionReflection.MotionField(ZERO, new WavePathGeometry.Point(1, 0, 0), ZERO, ZERO, ZERO);
        var signal = new FrequencySignal(FREQUENCY, 1.0, 0.2, SPEED);
        var tx = motion(SOURCE, ZERO);
        var rx = motion(RECEIVER, ZERO);
        record Spectral(double frequency, double amplitude, double delay, double phase) {}
        try (var config = mockStatic(FrequencyMaterialConfig.class, CALLS_REAL_METHODS)) {
            config.when(FrequencyMaterialConfig::diffractionEnabled).thenReturn(true);
            config.when(FrequencyMaterialConfig::maxDiffractionEdges).thenReturn(2);
            config.when(FrequencyMaterialConfig::maxReflectionBounces).thenReturn(1);
            for (int i = 0; i < 6; i++) {
                var transform = pose(0.0);
                transform.position().set(i == 5 ? 6.0 : 86.0 + i, 70.5, 6.0);
                cache.useStationaryPaths(false);
                var expected = new ArrayList<Spectral>();
                var reference = capture(world, local, owner, transform, field, resolver);
                assertTrue(reference.forEachReceptionDiffractionComponent(tx, rx, signal, 8, false, f -> true, (f, a, d, p) -> expected.add(new Spectral(f, a, d, p))));
                if (i < 5) assertFalse(expected.isEmpty());
                String before = cache.jointPathSummary();
                cache.useStationaryPaths(true);
                var actual = new ArrayList<Spectral>();
                var current = capture(world, local, owner, transform, field, resolver);
                assertTrue(current.forEachReceptionDiffractionComponent(tx, rx, signal, 8, false, f -> true, (f, a, d, p) -> actual.add(new Spectral(f, a, d, p))));
                assertEquals(expected, actual);
                String after = cache.jointPathSummary();
                long beforeReplays = Long.parseLong(before.split("partialDiffractionReplays=")[1].split(" ")[0]);
                long afterReplays = Long.parseLong(after.split("partialDiffractionReplays=")[1].split(" ")[0]);
                if (i == 4) assertTrue(afterReplays > 0);
                if (i == 5) assertEquals(beforeReplays, afterReplays);
            }
        }
    }

    @Test
    void capturedDependencyTracksTestedLegsRatherThanDirectSegment() {
        var cache = new WaveMaterialGeometryCache();
        var resolver = MaterialWaveAccumulatorTest.resolver();
        var world = cache.captureReflection(MinecraftRefractedWorldPathTest.materialLevel(false, -1, -1, -1, -1, false, false), BOUNDS, resolver);
        var localBounds = new WaveMaterialGeometryCache.Bounds(11, 70, 8, 11, 70, 8);
        var local = cache.captureShip(MinecraftRefractedWorldPathTest.materialLevel(false, -1, -1, 11, 8, false, false), localBounds, resolver);
        assertNotNull(world);
        assertNotNull(local);
        var owner = mock(SubLevel.class);
        var transform = new Pose3d();
        transform.rotationPoint().set(11.5, 70.5, 8.5);
        transform.position().set(5.0, 70.5, 5.0);
        var moving = new WaveReceptionReflection.MotionField(ZERO, new WavePathGeometry.Point(1, 0, 0), ZERO, ZERO, ZERO);
        var capture = new WaveReceptionReflection.Capture(world, BOUNDS, List.of(new WaveReceptionReflection.Ship(owner, transform, localBounds, local, moving)), 0L, resolver);
        var geometry = capture.jointGeometry();
        var a = new WavePathGeometry.Point(2, 70.5, 2);
        var b = new WavePathGeometry.Point(8, 70.5, 8);
        var bend = new WavePathGeometry.Point(2, 70.5, 8);
        var box = geometry.ships.getFirst().worldBounds;
        assertNotNull(box);
        assertTrue(box.excludesPoint(a.x(), a.y(), a.z()));
        assertTrue(box.excludesPoint(b.x(), b.y(), b.z()));
        assertFalse(box.excludesSegment(a.x(), a.y(), a.z(), b.x(), b.y(), b.z()));
        var legs = SnapshotDiffractionLegs.acquire(geometry, FREQUENCY);
        try {
            assertEquals(1, legs.obstruction(a, b));
            legs.beginDependency(a, b);
            assertTrue(Double.isFinite(legs.lossDb(a, bend, a.distanceTo(bend))));
            assertTrue(Double.isFinite(legs.lossDb(bend, b, bend.distanceTo(b))));
            var dependency = legs.finishDependency(-1);
            assertNotNull(dependency);
            assertTrue(dependency.separated(box));
            assertFalse(dependency.separated(new WaveDependencyBounds(1.5, 70, 4, 2.5, 71, 5)));
            legs.beginDependency(a, b);
            assertTrue(Double.isNaN(legs.lossDb(a, b, a.distanceTo(b))));
            assertNull(legs.finishDependency(-1));
        } finally {
            legs.release();
        }
    }

    @Test
    void pooledShipLegsPreserveNestedCollectorsAndClearCaptureState() {
        var cache = new WaveMaterialGeometryCache();
        var resolver = MaterialWaveAccumulatorTest.resolver();
        var world = cache.captureReflection(MinecraftRefractedWorldPathTest.materialLevel(false, -1, -1, -1, -1, false, false), BOUNDS, resolver);
        var local = cache.captureShip(MinecraftRefractedWorldPathTest.materialLevel(true, -1, -1, -1, -1, true, false), BOUNDS, resolver);
        assertNotNull(world);
        assertNotNull(local);
        var owner = mock(SubLevel.class);
        var geometry = capture(world, local, owner, pose(0.0), STILL, resolver).jointGeometry();
        var rotated = capture(world, local, owner, pose(0.31), STILL, resolver).jointGeometry();
        var from = point(SOURCE);
        var to = point(RECEIVER);
        var corner = point(CORNER);
        var reference = new SnapshotDiffractionLegs(geometry, FREQUENCY);
        var pooled = SnapshotDiffractionLegs.acquire(geometry, FREQUENCY);
        try {
            assertEquals(reference.obstruction(from, to), pooled.obstruction(from, to));
            assertEquals(Double.doubleToLongBits(reference.lossDb(from, corner, from.distanceTo(corner))), Double.doubleToLongBits(pooled.lossDb(from, corner, from.distanceTo(corner))));
            var nested = SnapshotDiffractionLegs.acquire(world.snapshot(), FREQUENCY);
            try {
                assertNotSame(pooled, nested);
                nested.obstruction(from, to);
            } finally {
                nested.release();
            }
            assertEquals(reference.obstruction(from, to), pooled.obstruction(from, to));
        } finally {
            reference.release();
            pooled.release();
        }
        var reused = SnapshotDiffractionLegs.acquire(rotated, FREQUENCY + 1000);
        var rotatedReference = new SnapshotDiffractionLegs(rotated, FREQUENCY + 1000);
        try {
            assertSame(pooled, reused);
            assertEquals(rotatedReference.obstruction(from, to), reused.obstruction(from, to));
            assertEquals(Double.doubleToLongBits(rotatedReference.lossDbAtFrequency(from, corner, from.distanceTo(corner), FREQUENCY - 100)), Double.doubleToLongBits(reused.lossDbAtFrequency(from, corner, from.distanceTo(corner), FREQUENCY - 100)));
        } finally {
            rotatedReference.release();
            reused.release();
        }
    }

    @Test
    void explicitWorldAndMovingShipEdgesShareOneSequence() {
        var cache = new WaveMaterialGeometryCache();
        var resolver = MaterialWaveAccumulatorTest.resolver();
        var world = cache.captureReflection(MinecraftRefractedWorldPathTest.materialLevel(true, -1, -1, -1, -1, true, false), BOUNDS, resolver);
        var local = cache.captureShip(MinecraftRefractedWorldPathTest.materialLevel(false, -1, -1, 11, 8, false, false), BOUNDS, resolver);
        assertNotNull(world);
        assertNotNull(local);
        var first = world.diffractionEdges().stream().filter(edge -> edge.axis() == 1 && edge.x() == 8 && edge.z() == 4).findFirst().orElseThrow();
        var second = local.diffractionEdges().stream().filter(edge -> edge.axis() == 1 && edge.x() == 12 && edge.z() == 8).findFirst().orElseThrow();
        var from = new Vec3(3.5, 70.5, 0.25);
        var to = new Vec3(15.25, 70.5, 12.0);
        var sequence = List.of(MinecraftJointWavePath.InteractionSeed.diffraction(first, -1, first.point(70.5)), MinecraftJointWavePath.InteractionSeed.diffraction(second, 0, second.point(70.5)));
        var signal = new FrequencySignal(FREQUENCY, 1.0, 0.2, SPEED);
        var owner = mock(SubLevel.class);
        var output = new MinecraftJointWavePath.SequenceGeometryResult();
        for (double angle : new double[]{0.0, -0.03}) {
            var pose = pose(angle);
            var still = capture(world, local, owner, pose, STILL, resolver);
            assertTrue(still.evaluateSequenceGeometry(from, to, null, null, signal, sequence, output));
            assertEquals(2, output.crossingCount());
            assertTrue(output.diffraction(0));
            assertTrue(output.diffraction(1));
            double distance = output.distance();
            assertTrue(still.evaluateSequenceGeometry(to, from, null, null, signal, sequence.reversed(), output));
            assertEquals(distance, output.distance(), 1.0e-9);
            var field = new WaveReceptionReflection.MotionField(new WavePathGeometry.Point(6, 70.5, 6), new WavePathGeometry.Point(2, 0, -3), ZERO, ZERO, ZERO);
            var moving = capture(world, local, owner, pose, field, resolver);
            assertTrue(moving.evaluateSequenceGeometry(from, to, motion(from, ZERO), motion(to, ZERO), signal, sequence, output));
            assertNotEquals(FREQUENCY, output.receivedFrequencyHz());
            assertTrue(output.delaySeconds() > 0.0);
        }
    }
    @Test
    void capturedFloatQuaternionRetainsConservativeDependencyBounds() {
        var bounds = new WaveMaterialGeometryCache.Bounds(20481031, 113, 20485127, 20481033, 130, 20485129);
        var pose = new Pose3d();
        pose.position().set(310.2277526855469, 109.55476379394531, -430.1438903808594);
        pose.orientation().set(-0.0380869135260582, 0.7001320123672485, -0.05998370051383972, 0.7104692459106445);
        pose.rotationPoint().set(20481032.5, 119.1642156862745, 20485128.5);
        var box = MinecraftJointWavePath.dependencyBounds(pose, bounds);
        assertNotNull(box);
        assertTrue(box.excludesPoint(299.5, 103.5, -442.75));
        for (int i = 0; i < 8; i++) {
            var point = pose.transformPosition(new Vec3((i & 1) == 0 ? bounds.minX() : bounds.maxX() + 1.0, (i & 2) == 0 ? bounds.minY() : bounds.maxY() + 1.0, (i & 4) == 0 ? bounds.minZ() : bounds.maxZ() + 1.0));
            assertFalse(box.excludesPoint(point.x, point.y, point.z));
        }
        var random = new java.util.Random(19742L);
        for (int i = 0; i < 4096; i++) {
            var local = new Vec3(bounds.minX() + random.nextDouble() * 3.0, bounds.minY() + random.nextDouble() * 18.0, bounds.minZ() + random.nextDouble() * 3.0);
            var point = pose.transformPosition(local);
            assertFalse(box.excludesPoint(point.x, point.y, point.z));
            var inverse = pose.transformPositionInverse(point);
            assertEquals(local.x, inverse.x, 1.0e-4);
            assertEquals(local.y, inverse.y, 1.0e-4);
            assertEquals(local.z, inverse.z, 1.0e-4);
        }
        var interval = new com.krimzik.spectra.propagation.geometry.SegmentAabbClip.Interval();
        for (int i = 0; i < 4096; i++) {
            var a = new Vec3(300.0 + random.nextDouble() * 20.0, 98.0 + random.nextDouble() * 24.0, -440.0 + random.nextDouble() * 20.0);
            var b = new Vec3(300.0 + random.nextDouble() * 20.0, 98.0 + random.nextDouble() * 24.0, -440.0 + random.nextDouble() * 20.0);
            if (!box.excludesSegment(a.x, a.y, a.z, b.x, b.y, b.z)) continue;
            var localA = pose.transformPositionInverse(a);
            var localB = pose.transformPositionInverse(b);
            assertFalse(com.krimzik.spectra.propagation.geometry.SegmentAabbClip.clip(localA.x, localA.y, localA.z, localB.x, localB.y, localB.z, bounds.minX(), bounds.minY(), bounds.minZ(), bounds.maxX() + 1.0, bounds.maxY() + 1.0, bounds.maxZ() + 1.0, interval));
        }
        pose.orientation().set(0.0, 0.0, 0.0, 1.01);
        assertNull(MinecraftJointWavePath.dependencyBounds(pose, bounds));
        pose.orientation().identity();
        pose.scale().set(1.0, 0.9, 1.0);
        assertNull(MinecraftJointWavePath.dependencyBounds(pose, bounds));
    }

}
