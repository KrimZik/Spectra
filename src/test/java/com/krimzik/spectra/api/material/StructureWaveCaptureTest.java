package com.krimzik.spectra.api.material;

import com.krimzik.spectra.api.FrequencySignal;
import com.krimzik.spectra.api.motion.FrequencyMotionSnapshot;
import com.krimzik.spectra.api.motion.StructureCoordinateFrame;
import com.krimzik.spectra.api.motion.StructureMotionField;
import com.krimzik.spectra.math.WavePathGeometry;
import com.krimzik.spectra.math.WavePathGeometry.Point;
import com.krimzik.spectra.math.WavePathSolver;
import dev.ryanhcode.sable.sublevel.SubLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.CALLS_REAL_METHODS;

class StructureWaveCaptureTest {
    private static final WaveMaterialGeometryCache.Bounds BOUNDS = new WaveMaterialGeometryCache.Bounds(0, 65, 0, 15, 78, 15);
    private static final Point ZERO = new Point(0, 0, 0), PIVOT = new Point(6, 70.5, 6);
    private static final StructureMotionField STILL = new StructureMotionField(ZERO, ZERO, ZERO, ZERO, ZERO);
    private static final StructureMotionField MOVING = new StructureMotionField(PIVOT, new Point(2, 0, -3), new Point(0, 0, -0.5), ZERO, new Point(0.5, 0, 0));
    private static final FrequencySignal SIGNAL = new FrequencySignal(915000000.0, 1.0, 0.2, 299792458.0);
    private boolean enabled;

    private record Scene(ServerLevel level, WaveMaterialGeometryCache cache, MinecraftWaveMediumResolver resolver, WaveMaterialGeometryCache.Entry world, WaveMaterialGeometryCache.Entry nativeLocal, StructureMaterialCoverage local) {}
    private record Arrival(Point point, double amplitude, double delay, double phase) {}
    private record Spectral(double frequency, double amplitude, double delay, double phase) {}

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

    private static Vec3 vec(Point p) { return new Vec3(p.x(), p.y(), p.z()); }
    private static Point point(Vec3 p) { return new Point(p.x, p.y, p.z); }
    private static FrequencyMotionSnapshot motion(Vec3 p) { return new FrequencyMotionSnapshot(p.x, p.y, p.z, 0, 0, 0); }

    private static StructureCoordinateFrame frame(double angle, double scaleX, double scaleZ, Point position) {
        double c = Math.cos(angle), s = Math.sin(angle);
        return new StructureCoordinateFrame(PIVOT, position, new Point(c * scaleX, 0, -s * scaleX), new Point(0, 1, 0), new Point(s * scaleZ, 0, c * scaleZ));
    }

    private static Scene scene(boolean box, boolean obstacle) {
        var cache = new WaveMaterialGeometryCache();
        var resolver = MaterialWaveAccumulatorTest.resolver();
        int xObstacle = obstacle ? 11 : -1, zObstacle = obstacle ? 8 : -1;
        var level = MinecraftRefractedWorldPathTest.materialLevel(false, -1, -1, -1, -1, false, false);
        var world = cache.captureReflection(level, BOUNDS, resolver);
        var nativeLocal = cache.captureShip(MinecraftRefractedWorldPathTest.materialLevel(true, -1, -1, xObstacle, zObstacle, box, false), BOUNDS, resolver);
        var states = new HashMap<BlockPos, BlockState>();
        for (int y = BOUNDS.minY(); y <= BOUNDS.maxY(); y++) for (int z = BOUNDS.minZ(); z <= BOUNDS.maxZ(); z++) for (int x = BOUNDS.minX(); x <= BOUNDS.maxX(); x++) {
            if (x >= 4 && x < 8 && (!box || z >= 4 && z < 8) || x == xObstacle && z == zObstacle) states.put(new BlockPos(x, y, z), Blocks.STONE.defaultBlockState());
        }
        var local = StructureMaterialSnapshot.captureComplete(states, Function.identity(), 1L).coverage(BOUNDS);
        assertNotNull(world);
        assertNotNull(nativeLocal);
        return new Scene(level, cache, resolver, world, nativeLocal, local);
    }

    private static WaveReceptionReflection.Capture nativeCapture(Scene s, StructureCoordinateFrame frame, StructureMotionField motion) {
        return new WaveReceptionReflection.Capture(s.world(), BOUNDS, List.of(new WaveReceptionReflection.Ship(mock(SubLevel.class), StructureWaveFrame.pose(frame), BOUNDS, s.nativeLocal(), motion)), 0L, s.resolver());
    }

    private static WaveReceptionReflection.Capture structureCapture(Scene s, Object owner, StructureCoordinateFrame frame, StructureMotionField motion) {
        return WaveReceptionReflection.captureStructures(s.world(), BOUNDS, List.of(), new StructureWaveScope(s.level(), BOUNDS).publish(List.of(new StructureWaveCapture(owner, s.local(), frame, motion))), 0L, s.resolver());
    }

    private static void compare(MinecraftJointWavePath.Result a, MinecraftJointWavePath.Result b) {
        assertTrue(a.valid());
        assertTrue(b.valid());
        assertEquals(a.crossingCount(), b.crossingCount());
        assertEquals(a.distance(), b.distance(), 1.0e-8);
        assertEquals(a.delaySeconds(), b.delaySeconds(), 1.0e-15);
        assertEquals(a.attenuationDb(), b.attenuationDb(), 1.0e-8);
        assertEquals(a.transmittedEnergyFraction(), b.transmittedEnergyFraction(), 1.0e-9);
        assertEquals(a.reflectionMagnitude(), b.reflectionMagnitude(), 1.0e-9);
        assertEquals(a.receivedFrequencyHz(), b.receivedFrequencyHz(), 1.0e-5);
        assertEquals(a.phaseRadians(SIGNAL.frequencyHz(), SIGNAL.phaseRadians()), b.phaseRadians(SIGNAL.frequencyHz(), SIGNAL.phaseRadians()), 1.0e-6);
        assertEquals(a.totalInternalReflections(), b.totalInternalReflections());
        for (int i = 0; i < a.crossingCount(); i++) {
            assertEquals(a.reflection(i), b.reflection(i));
            assertEquals(a.x(i), b.x(i), 1.0e-8);
            assertEquals(a.y(i), b.y(i), 1.0e-8);
            assertEquals(a.z(i), b.z(i), 1.0e-8);
        }
    }

    private static void compareSpectral(List<Spectral> a, List<Spectral> b) {
        assertFalse(a.isEmpty());
        assertEquals(a.size(), b.size());
        for (int i = 0; i < a.size(); i++) {
            assertEquals(a.get(i).frequency(), b.get(i).frequency(), 1.0e-5);
            assertEquals(a.get(i).amplitude(), b.get(i).amplitude(), 1.0e-10);
            assertEquals(a.get(i).delay(), b.get(i).delay(), 1.0e-15);
            assertEquals(a.get(i).phase(), b.get(i).phase(), 1.0e-8);
        }
    }

    @Test
    void orthogonalFramesPreservePivotAndScaleAndRejectUnsupportedGeometry() {
        for (double angle : new double[]{0, 0.31, -0.47, Math.PI}) {
            var frame = frame(angle, 0.9, 1.2, new Point(20000000, 70.5, -20000000));
            var pose = StructureWaveFrame.pose(frame);
            var p = new Point(4.25, 71.25, 7.75);
            assertTrue(point(pose.transformPosition(vec(p))).distanceTo(frame.toParent(p)) < 1.0e-8);
            assertTrue(point(pose.transformPositionInverse(vec(frame.toParent(p)))).distanceTo(p) < 1.0e-8);
        }
        var shear = new StructureCoordinateFrame(ZERO, ZERO, new Point(1, 0, 0), new Point(0.25, 1, 0), new Point(0, 0, 1));
        var mirror = new StructureCoordinateFrame(ZERO, ZERO, new Point(-1, 0, 0), new Point(0, 1, 0), new Point(0, 0, 1));
        assertThrows(IllegalArgumentException.class, () -> StructureWaveFrame.pose(shear));
        assertThrows(IllegalArgumentException.class, () -> StructureWaveFrame.pose(mirror));
        assertEquals(1.0, StructureWaveFrame.pose(frame(0.31, 1, 1, PIVOT)).scale().x(), 0.0);
    }

    @Test
    void movingRefractionMatchesChunkBackedGeometry() {
        var scene = scene(false, false);
        var workspace = new MinecraftJointWavePath();
        for (double angle : new double[]{0, 0.21, -0.47}) {
            var frame = frame(angle, 0.9, 0.95, PIVOT);
            var nativeCapture = nativeCapture(scene, frame, MOVING);
            var capture = structureCapture(scene, new Object(), frame, MOVING);
            var a = vec(frame.toParent(new Point(1.5, 70.5, 2.25)));
            var b = vec(frame.toParent(new Point(12.5, 70.5, 6.25)));
            var expected = new MinecraftJointWavePath.Result();
            var actual = new MinecraftJointWavePath.Result();
            assertTrue(nativeCapture.evaluateJointPhysicalCandidate(workspace, a, b, SIGNAL, List.of(), true, motion(a), motion(b), expected));
            assertTrue(capture.evaluateJointPhysicalCandidate(workspace, a, b, SIGNAL, List.of(), true, motion(a), motion(b), actual));
            assertEquals(2, actual.crossingCount());
            compare(expected, actual);
            assertEquals(nativeCapture.preparedSurfaces().surfaceCount(), capture.preparedSurfaces().surfaceCount());
        }
    }

    @Test
    void materialReflectionUsesExistingJointSolverAndPointMotion() {
        var scene = scene(false, false);
        var frame = frame(0.21, 0.9, 0.95, PIVOT);
        var nativeCapture = nativeCapture(scene, frame, MOVING);
        var capture = structureCapture(scene, new Object(), frame, MOVING);
        assertNotNull(nativeCapture.preparedSurfaces());
        assertNotNull(capture.preparedSurfaces());
        var local = scene.nativeLocal().rawSurfaces().stream().filter(s -> s.center().x() == 8.0 && s.center().y() == 70.5 && s.center().z() == 5.5 && s.normal().x() == 1.0).findFirst().orElseThrow();
        var surface = WaveReceptionReflection.transformSurface(local, StructureWaveFrame.pose(frame));
        var surfaces = WavePathSolver.prepareSurfaces(List.of(surface));
        var a = vec(frame.toParent(new Point(5.5, 70.5, 1.5)));
        var b = vec(frame.toParent(new Point(5.5, 70.5, 9.5)));
        var bounce = WavePathGeometry.reflectionPoint(point(a), point(b), surface.center(), surface.normal());
        assertNotNull(bounce);
        var seed = List.of(new WavePathSolver.Bounce(0, bounce));
        var workspace = new MinecraftJointWavePath();
        var expected = new MinecraftJointWavePath.Result();
        var actual = new MinecraftJointWavePath.Result();
        assertTrue(workspace.evaluatePhysics(nativeCapture.jointGeometry(), scene.resolver(), surfaces, a, b, seed, SIGNAL.frequencyHz(), SIGNAL.propagationSpeed(), true, motion(a), motion(b), expected));
        assertTrue(workspace.evaluatePhysics(capture.jointGeometry(), scene.resolver(), surfaces, a, b, seed, SIGNAL.frequencyHz(), SIGNAL.propagationSpeed(), true, motion(a), motion(b), actual));
        assertEquals(1, actual.crossingCount());
        assertEquals(1, actual.totalInternalReflections());
        compare(expected, actual);
    }

    @Test
    void stationaryAndMovingDiffractionMatchNativeGeometry() {
        var scene = scene(true, false);
        var frame = frame(0.31, 1, 1, PIVOT);
        var a = vec(frame.toParent(new Point(6.5, 70.5, 3.25)));
        var b = vec(frame.toParent(new Point(3.25, 70.5, 6.5)));
        var expected = new ArrayList<Arrival>();
        var actual = new ArrayList<Arrival>();
        assertTrue(nativeCapture(scene, frame, STILL).visitStationaryDiffractionCandidates(a, b, SIGNAL, (p, amp, delay, phase) -> expected.add(new Arrival(p, amp, delay, phase))));
        assertTrue(structureCapture(scene, new Object(), frame, STILL).visitStationaryDiffractionCandidates(a, b, SIGNAL, (p, amp, delay, phase) -> actual.add(new Arrival(p, amp, delay, phase))));
        assertFalse(expected.isEmpty());
        assertEquals(expected.size(), actual.size());
        for (int i = 0; i < actual.size(); i++) {
            assertTrue(expected.get(i).point().distanceTo(actual.get(i).point()) < 1.0e-9);
            assertEquals(expected.get(i).amplitude(), actual.get(i).amplitude(), 1.0e-10);
            assertEquals(expected.get(i).delay(), actual.get(i).delay(), 1.0e-15);
            assertEquals(expected.get(i).phase(), actual.get(i).phase(), 1.0e-8);
        }
        var nativeMoving = nativeCapture(scene, frame, MOVING);
        var moving = structureCapture(scene, new Object(), frame, MOVING);
        var oldSpectral = new ArrayList<Spectral>();
        var newSpectral = new ArrayList<Spectral>();
        assertTrue(nativeMoving.forEachDiffractionSpectralComponent(motion(a), motion(b), SIGNAL, 8, false, f -> true, (f, amp, delay, phase) -> oldSpectral.add(new Spectral(f, amp, delay, phase))));
        assertTrue(moving.forEachDiffractionSpectralComponent(motion(a), motion(b), SIGNAL, 8, false, f -> true, (f, amp, delay, phase) -> newSpectral.add(new Spectral(f, amp, delay, phase))));
        compareSpectral(oldSpectral, newSpectral);
    }

    @Test
    void recordedCreateRotationPrecisionDoesNotRejectDiffraction() {
        try (var config = mockStatic(FrequencyMaterialConfig.class, CALLS_REAL_METHODS)) {
            config.when(FrequencyMaterialConfig::diffractionEnabled).thenReturn(true);
            config.when(FrequencyMaterialConfig::maxDiffractionEdges).thenReturn(2);
            var scene = scene(true, false);
            for (double[] rotation : new double[][]{{0.9965074062347412, -0.08350460231304169}, {0.7295799851417542, -0.6839653849601746}}) {
                double c = rotation[0], s = rotation[1];
                var raw = new StructureCoordinateFrame(PIVOT, PIVOT, new Point(c, 0, -s), new Point(0, 1, 0), new Point(s, 0, c));
                var material = raw.unitRotation();
                assertFalse(StructureWaveFrame.pose(raw).scale().x() == 1.0);
                assertEquals(1.0, StructureWaveFrame.pose(material).scale().x(), 0.0);
                assertEquals(1.0, StructureWaveFrame.pose(material).scale().z(), 0.0);
                var a = vec(raw.toParent(new Point(6.5, 70.5, 3.25)));
                var b = vec(raw.toParent(new Point(3.25, 70.5, 6.5)));
                var old = structureCapture(scene, new Object(), raw, STILL);
                assertFalse(old.visitStationaryDiffractionCandidates(a, b, SIGNAL, (p, amp, delay, phase) -> fail("Nonunit rotation must not enter the rigid solver")));
                var stationary = structureCapture(scene, new Object(), material, STILL);
                var arrivals = new ArrayList<Arrival>();
                assertTrue(stationary.visitStationaryDiffractionCandidates(a, b, SIGNAL, (p, amp, delay, phase) -> arrivals.add(new Arrival(p, amp, delay, phase))));
                assertFalse(arrivals.isEmpty());
                var capture = structureCapture(scene, new Object(), material, MOVING);
                var normal = new ArrayList<Spectral>();
                var visual = new ArrayList<Spectral>();
                var kinds = new ArrayList<Integer>();
                assertTrue(capture.forEachReceptionDiffractionComponent(motion(a), motion(b), SIGNAL, 8, false, f -> true, (f, amp, delay, phase) -> normal.add(new Spectral(f, amp, delay, phase))));
                assertTrue(capture.forEachVisualDiffractionComponent(motion(a), motion(b), SIGNAL, 8, false, f -> true, (points, interactions, f, amp, delay, phase) -> {
                    visual.add(new Spectral(f, amp, delay, phase));
                    kinds.add(interactions);
                }));
                assertTrue(kinds.stream().anyMatch(value -> (value & com.krimzik.spectra.api.FrequencyEngine.VisualPath.DIFFRACTION) != 0));
                compareSpectral(normal, visual);
            }
        }
    }

    @Test
    void movingRegisteredGeometryVisualArrivalsMatchReception() {
        try (var config = mockStatic(FrequencyMaterialConfig.class, CALLS_REAL_METHODS)) {
            config.when(FrequencyMaterialConfig::diffractionEnabled).thenReturn(true);
            config.when(FrequencyMaterialConfig::maxDiffractionEdges).thenReturn(2);
            var scene = scene(true, false);
            var frame = frame(0.31, 1, 1, PIVOT);
            var a = vec(frame.toParent(new Point(6.5, 70.5, 3.25)));
            var b = vec(frame.toParent(new Point(3.25, 70.5, 6.5)));
            for (var field : List.of(STILL, MOVING)) {
                var capture = structureCapture(scene, new Object(), frame, field);
                var normal = new ArrayList<Spectral>();
                var visual = new ArrayList<Spectral>();
                assertTrue(capture.forEachReceptionDiffractionComponent(motion(a), motion(b), SIGNAL, 8, false, f -> true, (f, amp, d, p) -> normal.add(new Spectral(f, amp, d, p))));
                assertTrue(capture.forEachVisualDiffractionComponent(motion(a), motion(b), SIGNAL, 8, false, f -> true, (points, kinds, f, amp, d, p) -> {
                    assertFalse(points.isEmpty());
                    assertNotEquals(0, kinds);
                    visual.add(new Spectral(f, amp, d, p));
                }));
                compareSpectral(normal, visual);
            }
        }
    }

    @Test
    void coupledDoubleEdgeDiffractionUsesSameSelectionAndMotion() {
        var scene = scene(true, true);
        var frame = frame(-0.03, 1, 1, PIVOT);
        var a = vec(frame.toParent(new Point(3.5, 70.5, 0.25)));
        var b = vec(frame.toParent(new Point(15.25, 70.5, 12.0)));
        var nativeCapture = nativeCapture(scene, frame, MOVING);
        var capture = structureCapture(scene, new Object(), frame, MOVING);
        var oldSelection = new WaveArrivalSelection();
        var newSelection = new WaveArrivalSelection();
        assertNotNull(nativeCapture.prepareDiffractionProfile());
        assertNotNull(capture.prepareDiffractionProfile());
        assertTrue(nativeCapture.profileDiffraction(a, b, motion(a), motion(b), SIGNAL, 8, false, false, false, true, oldSelection, new WaveDiffractionPairs.Workspace(), null, WaveDiffractionPairs.Model.COUPLED));
        assertTrue(capture.profileDiffraction(a, b, motion(a), motion(b), SIGNAL, 8, false, false, false, true, newSelection, new WaveDiffractionPairs.Workspace(), null, WaveDiffractionPairs.Model.COUPLED));
        var expected = new ArrayList<Spectral>();
        var actual = new ArrayList<Spectral>();
        oldSelection.forEachSpectral((f, amp, delay, phase) -> expected.add(new Spectral(f, amp, delay, phase)));
        newSelection.forEachSpectral((f, amp, delay, phase) -> actual.add(new Spectral(f, amp, delay, phase)));
        compareSpectral(expected, actual);
    }

    @Test
    void mixedNativeAndCapturedStructuresShareOneRefractionPath() {
        var scene = scene(false, false);
        var first = frame(0, 1, 1, PIVOT);
        var second = frame(0, 1, 1, new Point(11, 70.5, 6));
        var nativeFirst = new WaveReceptionReflection.Ship(mock(SubLevel.class), StructureWaveFrame.pose(first), BOUNDS, scene.nativeLocal(), STILL);
        var nativeSecond = new WaveReceptionReflection.Ship(mock(SubLevel.class), StructureWaveFrame.pose(second), BOUNDS, scene.nativeLocal(), STILL);
        var nativeCapture = new WaveReceptionReflection.Capture(scene.world(), BOUNDS, List.of(nativeFirst, nativeSecond), 0L, scene.resolver());
        var capture = WaveReceptionReflection.captureStructures(scene.world(), BOUNDS, List.of(nativeFirst), new StructureWaveScope(scene.level(), BOUNDS).publish(List.of(new StructureWaveCapture(new Object(), scene.local(), second, STILL))), 0L, scene.resolver());
        var a = new Vec3(1.5, 70.5, 2.25);
        var b = new Vec3(14.5, 70.5, 6.25);
        var expected = new MinecraftJointWavePath.Result();
        var actual = new MinecraftJointWavePath.Result();
        var workspace = new MinecraftJointWavePath();
        assertTrue(nativeCapture.evaluateJointPhysicalCandidate(workspace, a, b, SIGNAL, List.of(), true, motion(a), motion(b), expected));
        assertTrue(capture.evaluateJointPhysicalCandidate(workspace, a, b, SIGNAL, List.of(), true, motion(a), motion(b), actual));
        assertEquals(4, actual.crossingCount());
        compare(expected, actual);
    }

    @Test
    void geometryIdentitySurvivesPoseChangesAndRequiresLiveValidation() {
        var scene = scene(true, false);
        var owner = new Object();
        var frame = frame(0, 1, 1, PIVOT);
        var first = structureCapture(scene, owner, frame, STILL);
        var second = structureCapture(scene, owner, frame, STILL);
        var moved = structureCapture(scene, owner, frame(0.31, 1, 1, PIVOT), STILL);
        assertSame(first.jointGeometry().ships.getFirst().geometry, moved.jointGeometry().ships.getFirst().geometry);
        assertSame(first.preparedSurfaces(), second.preparedSurfaces());
        assertNotSame(first.preparedSurfaces(), moved.preparedSurfaces());
        assertTrue(first.current(scene.cache()));
        assertThrows(IllegalArgumentException.class, () -> WaveReceptionReflection.captureStructures(scene.world(), BOUNDS, List.of(), new StructureWaveScope(scene.level(), BOUNDS).publish(List.of(new StructureWaveCapture(owner, scene.local(), frame, STILL), new StructureWaveCapture(owner, scene.local(), frame, STILL))), 0L, scene.resolver()));
        FrequencyMaterialRules.replaceOverrides(List.of());
        assertFalse(first.jointGeometry().current());
    }

    @Test
    void scopeSeparatesMotionFromGeometryAndRejectsReplacementAndRemoval() {
        var scene = scene(false, false);
        var owner = new Object();
        var scope = new StructureWaveScope(scene.level(), BOUNDS);
        var pose = frame(0, 1, 1, PIVOT);
        var original = new StructureWaveCapture(owner, scene.local(), pose, STILL);
        var captured = scope.publish(List.of(original));
        var first = WaveReceptionReflection.captureStructures(scene.world(), BOUNDS, List.of(), captured, 0L, scene.resolver());
        assertTrue(first.current(scene.cache()));
        assertTrue(captured.currentPose(scene.level(), true));
        var moved = new StructureWaveCapture(owner, scene.local(), frame(.31, 1, 1, PIVOT), MOVING);
        var next = scope.publish(List.of(moved));
        assertTrue(first.current(scene.cache()));
        assertFalse(captured.currentPose(scene.level(), false));
        assertFalse(next.currentPose(scene.level(), true));
        assertThrows(IllegalArgumentException.class, () -> WaveReceptionReflection.captureStructures(scene.world(), BOUNDS, List.of(), captured, 1L, scene.resolver()));
        var movedCapture = WaveReceptionReflection.captureStructures(scene.world(), BOUNDS, List.of(), next, 1L, scene.resolver());
        assertSame(first.jointGeometry().ships.getFirst().geometry, movedCapture.jointGeometry().ships.getFirst().geometry);
        var replacement = StructureMaterialSnapshot.captureComplete(new HashMap<BlockPos, BlockState>(), Function.identity(), 1L).coverage(BOUNDS);
        scope.publish(List.of(new StructureWaveCapture(owner, replacement, moved.frame(), STILL)));
        assertFalse(first.current(scene.cache()));
        assertFalse(movedCapture.current(scene.cache()));
        scope.publish(List.of(original));
        assertFalse(first.current(scene.cache()));
        var newest = WaveReceptionReflection.captureStructures(scene.world(), BOUNDS, List.of(), scope.publish(List.of(original)), 2L, scene.resolver());
        scope.publish(List.of());
        assertFalse(newest.current(scene.cache()));
        scope.close();
        assertThrows(IllegalStateException.class, () -> scope.publish(List.of()));
    }

    @Test
    void emptyPopulationRejectsNewEntrantsAndScopesAreLevelAndBoundsSpecific() {
        var scene = scene(false, false);
        var scope = new StructureWaveScope(scene.level(), BOUNDS);
        var empty = scope.publish(List.of());
        var capture = WaveReceptionReflection.captureStructures(scene.world(), BOUNDS, List.of(), empty, 0L, scene.resolver());
        assertTrue(capture.current(scene.cache()));
        assertFalse(capture.hasCapturedShips());
        var other = new StructureWaveScope(mock(ServerLevel.class), BOUNDS).publish(List.of());
        assertThrows(IllegalArgumentException.class, () -> WaveReceptionReflection.captureStructures(scene.world(), BOUNDS, List.of(), other, 0L, scene.resolver()));
        var wrongBounds = new StructureWaveScope(scene.level(), new WaveMaterialGeometryCache.Bounds(0, 65, 0, 14, 78, 15)).publish(List.of());
        assertThrows(IllegalArgumentException.class, () -> WaveReceptionReflection.captureStructures(scene.world(), BOUNDS, List.of(), wrongBounds, 0L, scene.resolver()));
        var ship = new StructureWaveCapture(new Object(), scene.local(), frame(0, 1, 1, PIVOT), STILL);
        scope.publish(List.of(ship));
        assertFalse(capture.current(scene.cache()));
        var next = WaveReceptionReflection.captureStructures(scene.world(), BOUNDS, List.of(), scope.publish(List.of(ship)), 1L, scene.resolver());
        scope.close();
        assertFalse(next.current(scene.cache()));
    }

    @Test
    void samePoseMotionChangeDoesNotRevalidateStationaryCapture() {
        var scene = scene(false, false);
        var scope = new StructureWaveScope(scene.level(), BOUNDS);
        var owner = new Object();
        var pose = frame(0, 1, 1, PIVOT);
        var still = scope.publish(List.of(new StructureWaveCapture(owner, scene.local(), pose, STILL)));
        var capture = WaveReceptionReflection.captureStructures(scene.world(), BOUNDS, List.of(), still, 0L, scene.resolver());
        scope.publish(List.of(new StructureWaveCapture(owner, scene.local(), pose, MOVING)));
        assertTrue(capture.current(scene.cache()));
        assertTrue(still.currentPose(scene.level(), false));
        assertFalse(still.currentPose(scene.level(), true));
        assertThrows(IllegalArgumentException.class, () -> WaveReceptionReflection.captureStructures(scene.world(), BOUNDS, List.of(), still, 1L, scene.resolver()));
    }

    @Test
    void scopeValidationStaysOnOwnerThreadAndRulesInvalidateOldGeometry() throws Exception {
        var scene = scene(false, false);
        var scope = new StructureWaveScope(scene.level(), BOUNDS);
        var snapshot = scope.publish(List.of(new StructureWaveCapture(new Object(), scene.local(), frame(0, 1, 1, PIVOT), STILL)));
        var failure = new java.util.concurrent.atomic.AtomicReference<Throwable>();
        var worker = new Thread(() -> {
            try {
                snapshot.currentGeometry();
            } catch (Throwable t) {
                failure.set(t);
            }
        });
        worker.start();
        worker.join();
        assertTrue(failure.get() instanceof IllegalStateException);
        assertTrue(snapshot.currentGeometry());
        FrequencyMaterialRules.replaceOverrides(List.of());
        assertFalse(snapshot.currentGeometry());
    }

    @Test
    void independentlyRotatingNativeBodiesAndCreateMaterialPreserveOneMixedPath() {
        var scene = scene(false, false);
        var hull = mock(SubLevel.class);
        var swivel = mock(SubLevel.class);
        var create = new Object();
        var first = frame(0, 1, 1, new Point(3, 70.5, 6));
        var second = frame(Math.PI, 1, 1, new Point(8, 70.5, 6));
        var third = new StructureCoordinateFrame(PIVOT, new Point(13, 70.5, 6), new Point(1, 0, 0), new Point(0, 0, 1), new Point(0, -1, 0));
        var hullMotion = new StructureMotionField(PIVOT, new Point(4, 0, 0), new Point(0, 0, -0.25), ZERO, new Point(0.25, 0, 0));
        var swivelMotion = new StructureMotionField(PIVOT, new Point(4, 0, 0), new Point(0, 0, 1.5), ZERO, new Point(-1.5, 0, 0));
        var childMotion = new StructureMotionField(PIVOT, new Point(-2, 0, 0), ZERO, new Point(0, -1, 0), new Point(0, 0, -1));
        var nativeHull = new WaveReceptionReflection.Ship(hull, StructureWaveFrame.pose(first), BOUNDS, scene.nativeLocal(), hullMotion);
        var nativeSwivel = new WaveReceptionReflection.Ship(swivel, StructureWaveFrame.pose(second), BOUNDS, scene.nativeLocal(), swivelMotion);
        var nativeChild = new WaveReceptionReflection.Ship(mock(SubLevel.class), StructureWaveFrame.pose(third), BOUNDS, scene.nativeLocal(), childMotion);
        var a = new Vec3(0.5, 70.5, 5.5);
        var b = new Vec3(15.5, 70.5, 5.5);
        var expectedCapture = new WaveReceptionReflection.Capture(scene.world(), BOUNDS, List.of(nativeHull, nativeSwivel, nativeChild), 0L, scene.resolver());
        try (var scope = new StructureWaveScope(scene.level(), BOUNDS)) {
            var registered = new StructureWaveCapture(create, scene.local(), third, childMotion);
            var snapshot = scope.publish(List.of(registered));
            var mixed = WaveReceptionReflection.captureStructures(scene.world(), BOUNDS, List.of(nativeHull, nativeSwivel), snapshot, 0L, scene.resolver());
            var ships = mixed.jointGeometry().ships;
            assertEquals(3, ships.size());
            assertSame(hull, ships.get(0).frame.source());
            assertSame(swivel, ships.get(1).frame.source());
            assertSame(create, ships.get(2).frame.source());
            assertEquals(hullMotion, ships.get(0).motion);
            assertEquals(swivelMotion, ships.get(1).motion);
            assertEquals(childMotion, ships.get(2).motion);
            var expected = new MinecraftJointWavePath.Result();
            var actual = new MinecraftJointWavePath.Result();
            var workspace = new MinecraftJointWavePath();
            assertTrue(expectedCapture.evaluateJointPhysicalCandidate(workspace, a, b, SIGNAL, List.of(), true, motion(a), motion(b), expected));
            assertTrue(mixed.evaluateJointPhysicalCandidate(workspace, a, b, SIGNAL, List.of(), true, motion(a), motion(b), actual));
            assertEquals(6, actual.crossingCount());
            compare(expected, actual);
            assertThrows(IllegalArgumentException.class, () -> WaveReceptionReflection.captureStructures(scene.world(), BOUNDS, List.of(nativeHull, nativeSwivel, nativeSwivel), snapshot, 0L, scene.resolver()));

            var moved = new StructureCoordinateFrame(PIVOT, new Point(13.25, 70.5, 6), third.alongX(), third.alongY(), third.alongZ());
            var next = WaveReceptionReflection.captureStructures(scene.world(), BOUNDS, List.of(nativeHull, nativeSwivel), scope.publish(List.of(new StructureWaveCapture(create, scene.local(), moved, childMotion))), 1L, scene.resolver());
            assertSame(ships.get(2).geometry, next.jointGeometry().ships.get(2).geometry);
            assertFalse(snapshot.currentPose(false));

            var duplicate = scope.publish(List.of(new StructureWaveCapture(swivel, scene.local(), second, swivelMotion)));
            assertThrows(IllegalArgumentException.class, () -> WaveReceptionReflection.captureStructures(scene.world(), BOUNDS, List.of(nativeHull, nativeSwivel), duplicate, 1L, scene.resolver()));
        }
    }
}
