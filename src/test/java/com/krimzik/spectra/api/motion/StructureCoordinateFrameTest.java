package com.krimzik.spectra.api.motion;

import com.krimzik.spectra.math.WavePathGeometry.Point;
import org.junit.jupiter.api.Test;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

class StructureCoordinateFrameTest {
    private static final Point ZERO = new Point(0, 0, 0), X = new Point(1, 0, 0), Y = new Point(0, 1, 0), Z = new Point(0, 0, 1), PIVOT = new Point(0.5, 0.5, 0.5);

    @Test
    void rotationAroundHalfBlockPivotAndLargeTranslationRoundTrip() {
        var frame = new StructureCoordinateFrame(PIVOT, new Point(20000000.5, 80.5, -19999999.5), Z, Y, new Point(-1, 0, 0));
        var point = new Point(2.5, 1.5, 4.5);
        assertEquals(new Point(19999996.5, 81.5, -19999997.5), frame.toParent(point));
        assertEquals(point, frame.toLocal(frame.toParent(point)));
        assertEquals(frame.parentOrigin(), frame.toParent(PIVOT));
    }

    @Test
    void nestedParentWithScalingComposesExactlyOnce() {
        var parent = new StructureCoordinateFrame(new Point(20000000, 64, -20000000), new Point(12, 90, -5), new Point(0, 0, 2), new Point(0, 3, 0), new Point(-4, 0, 0));
        var child = new StructureCoordinateFrame(PIVOT, new Point(20000010.5, 65.5, -19999997.5), Z, Y, new Point(-1, 0, 0));
        var combined = parent.compose(child);
        var random = new Random(17L);
        for (int i = 0; i < 50000; i++) {
            var point = new Point(random.nextInt(128) - 64, random.nextInt(128) - 64, random.nextInt(128) - 64);
            assertEquals(parent.toParent(child.toParent(point)), combined.toParent(point));
            assertPoint(point, combined.toLocal(combined.toParent(point)), 1e-12);
        }
    }

    @Test
    void affineInverseAndNormalPreserveShearedSurface() {
        var frame = new StructureCoordinateFrame(ZERO, new Point(123, 456, 789), new Point(2, 0, 0), new Point(1, 3, 0), new Point(0, 1, 4));
        var p = new Point(1.3, -2.5, 3.75);
        assertPoint(p, frame.toLocal(frame.toParent(p)), 1e-12);
        var normal = frame.normalToParent(X);
        var tangentY = frame.directionToParent(Y);
        var tangentZ = frame.directionToParent(Z);
        assertEquals(0.0, dot(normal, tangentY), 1e-12);
        assertEquals(0.0, dot(normal, tangentZ), 1e-12);
        assertEquals(1.0, dot(normal, normal), 1e-12);
        assertTrue(dot(normal, frame.directionToParent(X)) > 0.0);
    }

    @Test
    void rotationOnlyMotionUsesBasisDifferenceWithoutLargeCoordinateCancellation() {
        var origin = new Point(20000000.5, 65.5, -19999999.5);
        var before = new StructureCoordinateFrame(PIVOT, origin, X, Y, Z);
        var after = new StructureCoordinateFrame(PIVOT, origin, Z, Y, new Point(-1, 0, 0));
        var field = after.averageMotionFrom(before, 0.05);
        assertFalse(field.stationary());
        assertEquals(ZERO, field.velocityAt(PIVOT));
        assertEquals(new Point(-40, 0, 40), field.velocityAt(new Point(2.5, 0.5, 0.5)));
        assertTrue(before.averageMotionFrom(before, 0.05).stationary());
        var point = new Point(3.5, 2.5, 5.5);
        var a = before.toParent(point);
        var b = after.toParent(point);
        assertEquals(new Point((b.x() - a.x()) * 20, (b.y() - a.y()) * 20, (b.z() - a.z()) * 20), field.velocityAt(point));
    }

    @Test
    void rejectsSingularFramesAndDiscontinuousOriginSamples() {
        assertThrows(IllegalArgumentException.class, () -> new StructureCoordinateFrame(ZERO, ZERO, X, X, Z));
        var frame = new StructureCoordinateFrame(ZERO, ZERO, X, Y, Z);
        var other = new StructureCoordinateFrame(PIVOT, ZERO, X, Y, Z);
        assertThrows(IllegalArgumentException.class, () -> frame.averageMotionFrom(other, 0.05));
        assertThrows(IllegalArgumentException.class, () -> frame.averageMotionFrom(frame, 0.0));
        assertThrows(IllegalArgumentException.class, () -> frame.normalToParent(ZERO));
    }

    private static double dot(Point a, Point b) {
        return a.x() * b.x() + a.y() * b.y() + a.z() * b.z();
    }

    private static void assertPoint(Point expected, Point actual, double tolerance) {
        assertEquals(expected.x(), actual.x(), tolerance);
        assertEquals(expected.y(), actual.y(), tolerance);
        assertEquals(expected.z(), actual.z(), tolerance);
    }
}
