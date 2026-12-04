package com.krimzik.spectra.api.material;

import com.krimzik.spectra.math.WavePathGeometry;
import com.krimzik.spectra.math.WavePathSolver;
import dev.ryanhcode.sable.companion.math.Pose3d;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class WaveSableReflectionTest {
    private static final WavePathGeometry.Point X = new WavePathGeometry.Point(1, 0, 0);
    private static final WavePathGeometry.Point Y = new WavePathGeometry.Point(0, 1, 0);
    private static final WavePathGeometry.Point Z = new WavePathGeometry.Point(0, 0, 1);

    private static WavePathGeometry.Point point(Vec3 value) {
        return new WavePathGeometry.Point(value.x, value.y, value.z);
    }

    private static void assertPoint(WavePathGeometry.Point expected, WavePathGeometry.Point actual) {
        assertEquals(expected.x(), actual.x(), 1e-8);
        assertEquals(expected.y(), actual.y(), 1e-8);
        assertEquals(expected.z(), actual.z(), 1e-8);
    }

    @Test
    void fullPoseTransformsCenterNormalAndBothFaceAxes() {
        var pose = new Pose3d();
        pose.position().set(100, 70, -50);
        pose.rotationPoint().set(20, 64, 30);
        pose.orientation().rotationY(0.63);
        pose.scale().set(2, 3, 4);
        var local = new WavePathSolver.Surface(new WavePathGeometry.Point(21, 65, 31), X, Y, Z, 0.5, 0.5, 0.75, true);
        var transformed = WaveReceptionReflection.transformSurface(local, pose);
        assertPoint(point(pose.transformPosition(new Vec3(21, 65, 31))), transformed.center());
        assertEquals(1.5, transformed.halfWidth(), 1e-12);
        assertEquals(2.0, transformed.halfHeight(), 1e-12);
        assertEquals(local.reflectionCoefficient(), transformed.reflectionCoefficient());
        assertTrue(transformed.materialInterface());
        for (int u : new int[]{-1, 1}) for (int v : new int[]{-1, 1}) {
            var c = transformed.center();
            var a = transformed.axisU();
            var b = transformed.axisV();
            var actual = new WavePathGeometry.Point(c.x() + u * transformed.halfWidth() * a.x() + v * transformed.halfHeight() * b.x(), c.y() + u * transformed.halfWidth() * a.y() + v * transformed.halfHeight() * b.y(), c.z() + u * transformed.halfWidth() * a.z() + v * transformed.halfHeight() * b.z());
            assertPoint(point(pose.transformPosition(new Vec3(21, 65 + u * 0.5, 31 + v * 0.5))), actual);
        }
    }

    @Test
    void rigidShipMotionPreservesEquivalentReflection() {
        var local = new WavePathSolver.Surface(new WavePathGeometry.Point(0, 0, 0), X, Y, Z, 4, 4, 0.75, true);
        var tx = new Vec3(2, 1, 0);
        var rx = new Vec3(3, -1, 0);
        var original = WavePathSolver.evaluate(point(tx), point(rx), 100, 343, 1, 0.2, 2, List.of(local), (a,b) -> 1.0);
        assertEquals(2, original.paths());
        var pose = new Pose3d();
        pose.position().set(100, 70, -50);
        pose.rotationPoint().set(0.5, 0.2, 0.1);
        pose.orientation().rotationY(0.63);
        var moved = WaveReceptionReflection.transformSurface(local, pose);
        var result = WavePathSolver.evaluate(point(pose.transformPosition(tx)), point(pose.transformPosition(rx)), 100, 343, 1, 0.2, 2, List.of(moved), (a,b) -> 1.0);
        assertEquals(original.paths(), result.paths());
        assertEquals(original.amplitude(), result.amplitude(), 1e-10);
        assertEquals(original.power(), result.power(), 1e-10);
        assertEquals(Math.cos(original.phaseRadians()), Math.cos(result.phaseRadians()), 1e-10);
        assertEquals(Math.sin(original.phaseRadians()), Math.sin(result.phaseRadians()), 1e-10);
    }
    @Test
    void rotatedAdjacentFacesProduceOneArrivalAtSharedEdge() {
        var pose = new Pose3d();
        pose.orientation().rotationY(0.63);
        var a = new WavePathSolver.Surface(new WavePathGeometry.Point(0, -0.5, 0), X, Y, Z, 0.5, 1, 0.75, true);
        var b = new WavePathSolver.Surface(new WavePathGeometry.Point(0, 0.5, 0), X, Y, Z, 0.5, 1, 0.75, true);
        var merged = new WavePathSolver.Surface(new WavePathGeometry.Point(0, 0, 0), X, Y, Z, 1, 1, 0.75, true);
        var tx = point(pose.transformPosition(new Vec3(2, 0, -0.25)));
        var rx = point(pose.transformPosition(new Vec3(2, 0, 0.25)));
        var groups = WavePathSolver.prepareSurfacesWithCoplanarGroups(WavePathSolver.prepareSurfaces(List.of()), List.of(List.of(WaveReceptionReflection.transformSurface(a, pose), WaveReceptionReflection.transformSurface(b, pose))));
        var actual = WavePathSolver.evaluatePrepared(tx, rx, 100, 343, 1, 0.2, 4, groups, (from,to) -> 1.0);
        var expected = WavePathSolver.evaluate(tx, rx, 100, 343, 1, 0.2, 4, List.of(WaveReceptionReflection.transformSurface(merged, pose)), (from,to) -> 1.0);
        assertEquals(2, actual.paths());
        assertEquals(expected.paths(), actual.paths());
        assertEquals(expected.amplitude(), actual.amplitude(), 1e-12);
        assertEquals(expected.power(), actual.power(), 1e-12);
    }

    @Test
    void stationaryMotionRequiresZeroTranslationAndVelocityGradient() {
        var zero = new WavePathGeometry.Point(0, 0, 0);
        assertTrue(WaveReceptionReflection.MotionField.fromSamples(zero, zero, zero, zero, zero).stationary());
        assertFalse(WaveReceptionReflection.MotionField.fromSamples(zero, X, X, X, X).stationary());
        assertFalse(WaveReceptionReflection.MotionField.fromSamples(zero, zero, Y, zero, zero).stationary());
        var tiny = new WavePathGeometry.Point(0, 0, Math.nextUp(0.0));
        assertFalse(WaveReceptionReflection.MotionField.fromSamples(zero, zero, zero, tiny, zero).stationary());
    }

    @Test
    void localGroupsPreserveTransformsOrderAndExactPoseReuse() {
        var a = new WavePathSolver.Surface(new WavePathGeometry.Point(0, 0, 0), X, Y, Z, .5, .5, .75, true);
        var b = new WavePathSolver.Surface(new WavePathGeometry.Point(0, 1, 0), X, Y, Z, .5, .5, .5, true);
        var c = new WavePathSolver.Surface(new WavePathGeometry.Point(2, 0, 0), X, Y, Z, .5, .5, .9, true);
        var local = new WaveReceptionReflection.LocalGeometry(List.of(a, c, b));
        var stats = new WaveMaterialGeometryCache.ShipPreparationStats();
        var pose = new Pose3d();
        pose.rotationPoint().set(3, 2, 1);
        pose.scale().set(2, 3, 4);
        for (int i = 0; i < 8; i++) {
            pose.position().set(10 + i, 70, -50);
            pose.orientation().rotationY(i * .17);
            var transformed = local.transform(pose);
            assertEquals(List.of(List.of(WaveReceptionReflection.transformSurface(a, pose), WaveReceptionReflection.transformSurface(b, pose)), List.of(WaveReceptionReflection.transformSurface(c, pose))), transformed);
            var prepared = local.prepared(i, pose, 10, stats);
            assertEquals(13, prepared.endIndex());
            assertTrue(prepared == local.prepared(i, pose, 10, stats));
            assertFalse(prepared == local.prepared(i, pose, 11, stats));
        }
        assertEquals(16L, stats.shipPlaneBuilds.sum());
        assertEquals(8L, stats.shipPlaneHits.sum());
    }
}