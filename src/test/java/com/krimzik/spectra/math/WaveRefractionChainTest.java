package com.krimzik.spectra.math;

import org.junit.jupiter.api.Test;

import java.util.Random;

import static com.krimzik.spectra.propagation.geometry.MaterialBoundaryScanner.*;
import static org.junit.jupiter.api.Assertions.*;

class WaveRefractionChainTest {
    @Test
    void contiguousSegmentsProduceOnlySpeedBoundaries() {
        WaveRefractionChain chain = new WaveRefractionChain();
        chain.begin(0, 0, 0, 10, 5, 0, 300);
        chain.accept(300, 0, 0.1, 0);
        chain.accept(300, 0.1, 0.2, Y_AXIS);
        chain.accept(150, 0.2, 0.4, X_AXIS);
        chain.accept(150, 0.4, 0.6, Y_AXIS);
        chain.accept(300, 0.6, 1, X_AXIS);
        assertTrue(chain.finish());
        assertTrue(chain.parallel());
        assertTrue(chain.requiresRefraction());
        assertEquals(2, chain.boundaryCount());
        assertEquals(0.2, chain.fraction(0), 0);
        assertEquals(0.6, chain.fraction(1), 0);
        assertEquals(150, chain.speed(1), 0);
        WaveParallelPathSolver.Path path = new WaveParallelPathSolver.Path();
        assertTrue(chain.solveParallelInto(new WaveParallelPathSolver(), path));
        assertEquals(2, path.count());
        assertEquals(2, path.x(0), 1.0e-12);
        assertEquals(6, path.x(1), 1.0e-12);
    }

    @Test
    void uniformMaterialUsesItsOwnSpeedWithoutBending() {
        WaveRefractionChain chain = new WaveRefractionChain();
        chain.begin(0, 0, 0, 3, 4, 0, 300);
        chain.accept(150, 0, 0.5, 0);
        chain.accept(150, 0.5, 1, Y_AXIS | Z_AXIS);
        assertTrue(chain.finish());
        assertTrue(!chain.requiresRefraction());
        WaveParallelPathSolver.Path path = new WaveParallelPathSolver.Path();
        assertTrue(chain.solveParallelInto(new WaveParallelPathSolver(), path));
        assertEquals(5, path.distance(), 0);
        assertEquals(5.0 / 150, path.delaySeconds(), 0);
        assertEquals(0, path.count());
    }

    @Test
    void mixedOrUnknownAxesAreRetainedButNeverSolvedAsParallel() {
        WaveRefractionChain chain = new WaveRefractionChain();
        WaveParallelPathSolver solver = new WaveParallelPathSolver();
        WaveParallelPathSolver.Path path = new WaveParallelPathSolver.Path();
        for (int axis : new int[]{0, Y_AXIS, X_AXIS | Y_AXIS}) {
            chain.begin(0, 0, 0, 8, 4, 1, 300);
            chain.accept(300, 0, 0.25, 0);
            chain.accept(150, 0.25, 0.75, X_AXIS);
            chain.accept(300, 0.75, 1, axis);
            assertTrue(chain.finish());
            assertTrue(chain.requiresRefraction());
            assertTrue(!chain.parallel());
            assertEquals(axis, chain.enteredAxes(1));
            assertTrue(!chain.solveParallelInto(solver, path));
            assertTrue(Double.isNaN(path.distance()));
            assertEquals(0, path.count());
        }
    }

    @Test
    void partialAndInvalidTraversalCannotExposeOldCandidate() {
        WaveRefractionChain chain = new WaveRefractionChain();
        WaveParallelPathSolver solver = new WaveParallelPathSolver();
        WaveParallelPathSolver.Path path = new WaveParallelPathSolver.Path();
        chain.begin(0, 0, 0, 8, 4, 0, 300);
        chain.accept(300, 0, 0.5, 0);
        chain.accept(150, 0.5, 1, X_AXIS);
        assertTrue(chain.finish());
        assertTrue(chain.solveParallelInto(solver, path));
        assertEquals(1, path.count());
        chain.begin(0, 0, 0, 8, 4, 0, 300);
        chain.accept(300, 0, 0.5, 0);
        assertTrue(!chain.finish());
        assertEquals(0, chain.boundaryCount());
        assertTrue(!chain.solveParallelInto(solver, path));
        assertTrue(Double.isNaN(path.delaySeconds()));
        assertEquals(0, path.count());
        chain.begin(0, 0, 0, 8, 4, 0, 300);
        chain.accept(300, 0, 0.25, 0);
        chain.accept(150, 0.5, 1, X_AXIS);
        assertTrue(!chain.finish());
        chain.begin(0, 0, 0, 8, 4, 0, 300);
        chain.accept(Double.POSITIVE_INFINITY, 0, 1, 0);
        assertTrue(!chain.finish());
    }

    @Test
    void reusedCapacityMatchesExactSizedBuffers() {
        Random random = new Random(5813);
        WaveRefractionChain chain = new WaveRefractionChain();
        WaveParallelPathSolver solver = new WaveParallelPathSolver();
        WaveParallelPathSolver.Path actual = new WaveParallelPathSolver.Path();
        WaveParallelPathSolver.Path expected = new WaveParallelPathSolver.Path();
        double[] media = {150, 200, 300};
        for (int iteration = 0; iteration < 5000; iteration++) {
            int count = random.nextInt(24);
            double normalDistance = iteration % 2 == 0 ? 30.0 : -30.0;
            double lateral = random.nextDouble() * 40;
            chain.begin(1, 2, 3, 1 + normalDistance, 2 + lateral, 3, 300);
            double[] offsets = new double[count];
            double[] speeds = new double[count + 1];
            int medium = random.nextInt(media.length);
            double from = 0;
            for (int i = 0; i <= count; i++) {
                double to = i == count ? 1.0 : (i + 1.0) / (count + 1.0);
                speeds[i] = media[medium];
                chain.accept(speeds[i], from, to, i == 0 ? 0 : X_AXIS);
                if (i < count) offsets[i] = to * normalDistance;
                from = to;
                medium = (medium + 1 + random.nextInt(2)) % media.length;
            }

            assertTrue(chain.finish());
            assertTrue(chain.solveParallelInto(solver, actual));
            assertTrue(solver.solveInto(new WavePathGeometry.Point(1, 2, 3), new WavePathGeometry.Point(1 + normalDistance, 2 + lateral, 3), new WavePathGeometry.Point(1, 0, 0), offsets, speeds, expected));
            assertEquals(expected.distance(), actual.distance(), 0);
            assertEquals(expected.delaySeconds(), actual.delaySeconds(), 0);
            assertEquals(expected.count(), actual.count());
            for (int i = 0; i < count; i++) {
                assertEquals(expected.x(i), actual.x(i), 0);
                assertEquals(expected.y(i), actual.y(i), 0);
                assertEquals(expected.z(i), actual.z(i), 0);
            }
        }
    }

    @Test
    void zeroLengthPathNeedsNoMaterialSamples() {
        WaveRefractionChain chain = new WaveRefractionChain();
        chain.begin(1, 2, 3, 1, 2, 3, 300);
        assertTrue(chain.finish());
        WaveParallelPathSolver.Path path = new WaveParallelPathSolver.Path();
        assertTrue(chain.solveParallelInto(new WaveParallelPathSolver(), path));
        assertEquals(0, path.distance(), 0);
        assertEquals(0, path.delaySeconds(), 0);
    }
    @Test
    void uniformFastCompletionMatchesOrdinaryCaptureAndClearsOldCrossings() {
        var chain = new WaveRefractionChain();
        var solver = new WaveParallelPathSolver();
        var actual = new WaveParallelPathSolver.Path();
        var expected = new WaveParallelPathSolver.Path();
        chain.begin(1, 2, 3, 11, 6, 5, 300);
        chain.accept(300, 0.0, 0.25, 0);
        chain.accept(150, 0.25, 1.0, X_AXIS);
        assertTrue(chain.finish());
        assertTrue(chain.solveParallelInto(solver, actual));
        assertEquals(1, actual.count());
        for (double scale : new double[]{0.0, 1.0e-160, 1.0, 1.0e140}) {
            chain.begin(0, 0, 0, 3 * scale, 4 * scale, 0, 300);
            assertTrue(chain.finishUniform(150));
            assertTrue(chain.solveParallelInto(solver, actual));
            assertTrue(solver.solveInto(new WavePathGeometry.Point(0, 0, 0), new WavePathGeometry.Point(3 * scale, 4 * scale, 0), new WavePathGeometry.Point(1, 0, 0), new double[0], new double[]{150}, expected));
            assertEquals(expected.distance(), actual.distance(), 0.0);
            assertEquals(expected.delaySeconds(), actual.delaySeconds(), 0.0);
            assertEquals(0, actual.count());
        }
    }

    @Test
    void rotatedAndReversedNormalsShareTheSameParallelSolve() {
        var normal = new WavePathGeometry.Point(0.6, 0.8, 0.0);
        var opposite = new WavePathGeometry.Point(-0.6, -0.8, 0.0);
        var source = new WavePathGeometry.Point(2.0, 3.0, 4.0);
        var receiver = new WavePathGeometry.Point(12.0, 8.0, 7.0);
        double projection = 10.0 * 0.6 + 5.0 * 0.8;
        var chain = new WaveRefractionChain();
        chain.begin(source.x(), source.y(), source.z(), receiver.x(), receiver.y(), receiver.z(), 300.0);
        chain.accept(300.0, 0.0, 0.25, 0);
        chain.accept(150.0, 0.25, 0.75, 0, normal);
        chain.accept(300.0, 0.75, 1.0, 0, opposite);
        assertTrue(chain.finish());
        assertTrue(chain.parallel());
        assertEquals(normal, chain.normal(0));
        assertEquals(opposite, chain.normal(1));
        var solver = new WaveParallelPathSolver();
        var actual = new WaveParallelPathSolver.Path();
        var expected = new WaveParallelPathSolver.Path();
        assertTrue(chain.solveParallelInto(solver, actual));
        assertTrue(solver.solveInto(source, receiver, normal, new double[]{projection * 0.25, projection * 0.75}, new double[]{300.0, 150.0, 300.0}, expected));
        assertEquals(expected.distance(), actual.distance(), 1.0e-12);
        assertEquals(expected.delaySeconds(), actual.delaySeconds(), 1.0e-14);
        for (int i = 0; i < actual.count(); i++) {
            assertEquals(expected.x(i), actual.x(i), 1.0e-12);
            assertEquals(expected.y(i), actual.y(i), 1.0e-12);
            assertEquals(expected.z(i), actual.z(i), 1.0e-12);
        }
    }

    @Test
    void rotatedNonparallelAndInvalidNormalsAreNotSolvedAsParallel() {
        var chain = new WaveRefractionChain();
        var solver = new WaveParallelPathSolver();
        var path = new WaveParallelPathSolver.Path();
        for (var normal : new WavePathGeometry.Point[]{new WavePathGeometry.Point(0.8, 0.6, 0.0), new WavePathGeometry.Point(2.0, 0.0, 0.0), null}) {
            chain.begin(0, 0, 0, 8, 4, 1, 300);
            chain.accept(300, 0, 0.25, 0);
            chain.accept(150, 0.25, 0.75, 0, new WavePathGeometry.Point(0.6, 0.8, 0.0));
            chain.accept(300, 0.75, 1, 0, normal);
            assertTrue(chain.finish());
            assertFalse(chain.parallel());
            assertFalse(chain.solveParallelInto(solver, path));
        }
    }
    @Test
    void directCardinalCaptureMatchesSegmentCaptureAndInvalidatesOnFailure() {
        var expected = new WaveRefractionChain();
        var actual = new WaveRefractionChain();
        var solver = new WaveParallelPathSolver();
        var expectedPath = new WaveParallelPathSolver.Path();
        var actualPath = new WaveParallelPathSolver.Path();
        double[] fractions = new double[15];
        double[] speeds = new double[16];
        for (int i = 0; i < speeds.length; i++) speeds[i] = i % 2 == 0 ? 300 : 150;
        for (int i = 0; i < fractions.length; i++) fractions[i] = (i + 1) / 16.0;
        expected.begin(17, 6, 2, 1, 10, 3, 300);
        for (int i = 0; i < speeds.length; i++) expected.accept(speeds[i], i == 0 ? 0 : fractions[i - 1], i == fractions.length ? 1 : fractions[i], i == 0 ? 0 : X_AXIS);
        assertTrue(expected.finish());
        assertTrue(actual.setCardinal(17, 6, 2, 1, 10, 3, X_AXIS, fractions, speeds, 15));
        assertTrue(expected.solveParallelInto(solver, expectedPath));
        assertTrue(actual.solveParallelInto(solver, actualPath));
        assertEquals(expectedPath.distance(), actualPath.distance(), 0.0);
        assertEquals(expectedPath.delaySeconds(), actualPath.delaySeconds(), 0.0);
        assertEquals(15, actualPath.count());
        for (int i = 0; i < 15; i++) {
            assertEquals(expectedPath.x(i), actualPath.x(i), 0.0);
            assertEquals(expectedPath.y(i), actualPath.y(i), 0.0);
            assertEquals(expectedPath.z(i), actualPath.z(i), 0.0);
        }
        fractions[4] = fractions[3];
        assertFalse(actual.setCardinal(17, 6, 2, 1, 10, 3, X_AXIS, fractions, speeds, 15));
        assertFalse(actual.complete());
        assertFalse(actual.solveParallelInto(solver, actualPath));
        assertTrue(actual.setUniform(17, 6, 2, 1, 10, 3, 300, 150));
        assertTrue(actual.solveParallelInto(solver, actualPath));
        assertEquals(0, actualPath.count());
        assertEquals(actualPath.distance() / 150, actualPath.delaySeconds(), 0.0);
    }

    @Test
    void slabCapturePreservesCrossingsAcrossGeometryChangesAndReuse() {
        var chain = new WaveRefractionChain();
        var solver = new WaveParallelPathSolver();
        var expected = new WaveParallelPathSolver.Path();
        var actual = new WaveParallelPathSolver.Path();
        var random = new Random(62838);
        for (int i = 0; i < 10000; i++) {
            int axis = 1 << (i % 3);
            double direction = (i % 2 == 0 ? 1.0 : -1.0) * (2.0 + random.nextDouble() * 20.0);
            double a = random.nextDouble() * 0.4 + 0.05, b = random.nextDouble() * 0.4 + 0.55;
            double outer = i % 2 == 0 ? 343.0 : 299792458.0;
            double inner = outer * (0.1 + random.nextDouble() * 2.9);
            double x = axis == 1 ? direction : random.nextDouble() * 20.0;
            double y = axis == 2 ? direction : random.nextDouble() * 20.0;
            double z = axis == 4 ? direction : random.nextDouble() * 20.0;
            var source = new WavePathGeometry.Point(0, 0, 0);
            var receiver = new WavePathGeometry.Point(x, y, z);
            assertTrue(solver.solveInto(source, receiver, WaveInterfaceNormals.cardinal(axis), new double[]{a * direction, b * direction}, new double[]{outer, inner, outer}, expected));
            assertTrue(chain.setCardinalSlab(0, 0, 0, x, y, z, axis, a, b, outer, inner));
            assertEquals(2, chain.boundaryCount());
            assertEquals(axis, chain.enteredAxes(0));
            assertEquals(axis, chain.enteredAxes(1));
            assertEquals(a, chain.fraction(0), 0.0);
            assertEquals(b, chain.fraction(1), 0.0);
            assertEquals(direction, chain.cardinalDirection(axis), 0.0);
            assertEquals(a * direction, chain.cardinalPlane(0), 0.0);
            assertEquals(b * direction, chain.cardinalPlane(1), 0.0);
            assertEquals(outer, chain.speed(0), 0.0);
            assertEquals(inner, chain.speed(1), 0.0);
            assertEquals(outer, chain.speed(2), 0.0);
            assertTrue(chain.solveParallelInto(solver, actual));
            assertEquals(expected.distance(), actual.distance(), 1.0e-10);
            assertEquals(expected.delaySeconds(), actual.delaySeconds(), 1.0e-12);
            for (int j = 0; j < 2; j++) {
                assertEquals(expected.x(j), actual.x(j), 1.0e-10);
                assertEquals(expected.y(j), actual.y(j), 1.0e-10);
                assertEquals(expected.z(j), actual.z(j), 1.0e-10);
            }
        }
        assertFalse(chain.setCardinalSlab(0, 0, 0, 10, 2, 3, 1, 0.75, 0.25, 300, 150));
        assertFalse(chain.complete());
        assertFalse(chain.solveParallelInto(solver, actual));
        assertEquals(0, actual.count());
        assertTrue(chain.setUniform(0, 0, 0, 10, 2, 3, 300, 150));
        assertTrue(chain.solveParallelInto(solver, actual));
        assertEquals(0, actual.count());
        chain.begin(0, 0, 0, 10, 2, 3, 300);
        chain.accept(300, 0, 0.5, 0);
        chain.accept(150, 0.5, 1.0, 1);
        assertTrue(chain.finish());
        assertTrue(chain.solveParallelInto(solver, actual));
        assertEquals(1, actual.count());
    }

}
