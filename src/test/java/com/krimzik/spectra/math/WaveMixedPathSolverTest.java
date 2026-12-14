package com.krimzik.spectra.math;

import org.junit.jupiter.api.Test;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

class WaveMixedPathSolverTest {
    private static final WavePathGeometry.Point X = new WavePathGeometry.Point(1, 0, 0);
    private static final WavePathGeometry.Point Y = new WavePathGeometry.Point(0, 1, 0);
    private static final WavePathGeometry.Point ZERO = new WavePathGeometry.Point(0, 0, 0);

    record Input(WavePathGeometry.Point[] points, WavePathGeometry.Point[] normals, boolean[] reflections, double[] speeds) {
        void configure(WaveMixedPathSolver solver, boolean reverse) {
            int count = normals.length;
            solver.begin(count);
            for (int i = 0; i < count; i++) {
                int index = reverse ? count - 1 - i : i;
                var point = points[index + 1];
                var normal = normals[index];
                double shift = 0.4 * (index % 2 == 0 ? 1.0 : -1.0);
                solver.setInterface(i, point.x() + shift * normal.y(), point.y() - shift * normal.x(), point.z(), normal.x(), normal.y(), normal.z(), reflections[index]);
                solver.setSpeed(i, speeds[reverse ? count - i : i]);
            }
            solver.setSpeed(count, speeds[reverse ? 0 : count]);
        }
    }

    @Test
    void parallelAndUniformPathsReuseExistingSolver() {
        var mixed = new WaveMixedPathSolver();
        var parallel = new WaveParallelPathSolver();
        var actual = new WaveParallelPathSolver.Path();
        var expected = new WaveParallelPathSolver.Path();
        var receiver = new WavePathGeometry.Point(10, 4, -2);
        mixed.begin(0);
        mixed.setSpeed(0, 20);
        assertTrue(mixed.solveInto(ZERO, receiver, actual));
        assertEquals(receiver.distanceTo(ZERO), actual.distance(), 1e-12);
        mixed.begin(2);
        mixed.setInterface(0, new WavePathGeometry.Point(3, 0, 0), X, false);
        mixed.setInterface(1, new WavePathGeometry.Point(6, 0, 0), new WavePathGeometry.Point(-2, 0, 0), false);
        mixed.setSpeed(0, 20);
        mixed.setSpeed(1, 10);
        mixed.setSpeed(2, 20);
        assertTrue(mixed.solveInto(ZERO, receiver, actual));
        assertTrue(parallel.solveInto(ZERO, receiver, X, new double[]{3, 6}, new double[]{20, 10, 20}, expected));
        assertEquals(0, mixed.iterations());
        assertEquals(expected.distance(), actual.distance(), 1e-12);
        assertEquals(expected.delaySeconds(), actual.delaySeconds(), 1e-12);
        for (int i = 0; i < 2; i++) assertPoint(expected.x(i), expected.y(i), expected.z(i), actual, i, 1e-12);
    }

    @Test
    void reflectionMatchesImageMethodAndRejectsWrongSide() {
        var solver = new WaveMixedPathSolver();
        var path = new WaveParallelPathSolver.Path();
        var receiver = new WavePathGeometry.Point(1, 4, 2);
        var plane = new WavePathGeometry.Point(3, 0, 0);
        solver.begin(1);
        solver.setInterface(0, plane, X, true);
        solver.setSpeed(0, 10);
        solver.setSpeed(1, 10);
        assertTrue(solver.solveInto(ZERO, receiver, path));
        var expected = WavePathGeometry.reflectionPoint(ZERO, receiver, plane, X);
        assertPoint(expected.x(), expected.y(), expected.z(), path, 0, 1e-12);
        assertFalse(solver.solveInto(ZERO, new WavePathGeometry.Point(5, 4, 2), path));
        assertEquals(0, path.count());
        assertTrue(Double.isNaN(path.delaySeconds()));
        solver.setSpeed(1, 11);
        assertFalse(solver.solveInto(ZERO, receiver, path));
    }

    @Test
    void knownNonparallelRefractionAndMixedReflectionPathsSolveJointly() {
        var random = new Random(90231);
        var solver = new WaveMixedPathSolver();
        var path = new WaveParallelPathSolver.Path();
        for (int count = 2; count <= 8; count++) {
            for (int i = 0; i < 100; i++) {
                Input input = input(random, count, i % 3 != 0);
                check(input, solver, path, false);
                check(input, solver, path, true);
            }
        }
    }

    @Test
    void mixedFrameBacktrackingPreservesSolutionsAndClearsRejectedPaths() {
        var solver = new WaveMixedPathSolver();
        var path = new WaveParallelPathSolver.Path();
        for (int i = 0; i < 16; i++) {
            solver.beginReconfiguration(3);
            solver.setInterfaceIfChanged(0, 588.5, 167.5, -551.5, 1.0, 0.0, 0.0, false);
            solver.setInterfaceIfChanged(1, 590.5, 172.1705120566761, -551.5, 0.00878645577463232, 0.9999613983524166, 0.0, true);
            solver.setInterfaceIfChanged(2, 592.5, 167.5, -551.5, 1.0, 0.0, 0.0, false);
            solver.setSpeedIfChanged(0, 299792458.0);
            solver.setSpeedIfChanged(1, 149896229.0);
            solver.setSpeedIfChanged(2, 149896229.0);
            solver.setSpeedIfChanged(3, 299792458.0);
            assertTrue(solver.solveInto(585.5, 168.5, -550.5, 595.5, 168.5, -549.9921781462857, path));
            assertEquals(3, path.count());
            assertEquals(12.66104179973681, path.distance(), 1e-10);
            assertEquals(5.6463432388989286e-8, path.delaySeconds(), 1e-18);
            assertPoint(588.5, 171.29230088113445, -550.3020797161286, path, 0, 1e-10);
            assertPoint(590.9160943383887, 172.1668559210409, -550.2400906293045, path, 1, 1e-10);
            assertPoint(592.5, 171.56184277149777, -550.1991862918034, path, 2, 1e-10);

            solver.setInterfaceIfChanged(1, 590.5, 173.28367977184783, -551.5, 0.045064904877666526, 0.9989840611082675, 0.0, true);
            assertFalse(solver.solveInto(585.5, 168.5, -550.5, 595.5, 168.5, -549.0833811859802, path));
            assertEquals(0, path.count());
            assertTrue(Double.isNaN(path.delaySeconds()));
        }
    }

    @Test
    void chainDispatchesNonparallelCandidatesAndRejectsUnknownNormals() {
        var chain = new WaveRefractionChain();
        var parallel = new WaveParallelPathSolver();
        var mixed = new WaveMixedPathSolver();
        var path = new WaveParallelPathSolver.Path();
        chain.begin(0, 0, 0, 9, 6, 2, 20);
        chain.accept(20, 0, 0.3, 0);
        chain.accept(19.5, 0.3, 0.7, 1);
        chain.accept(20, 0.7, 1.0, 2);
        assertTrue(chain.finish());
        assertFalse(chain.parallel());
        assertTrue(chain.solveInto(parallel, mixed, path));
        assertEquals(2, path.count());
        assertEquals(2.7, path.x(0), 1e-12);
        assertEquals(4.2, path.y(1), 1e-12);
        chain.begin(0, 0, 0, 9, 6, 2, 20);
        chain.accept(20, 0, 0.3, 0);
        chain.accept(15, 0.3, 0.7, 1);
        chain.accept(20, 0.7, 1.0, 2);
        assertTrue(chain.finish());
        assertFalse(chain.solveInto(parallel, mixed, path));
        assertEquals(0, path.count());
        chain.begin(0, 0, 0, 9, 6, 2, 20);
        chain.accept(20, 0, 0.5, 0);
        chain.accept(10, 0.5, 1.0, 3);
        assertTrue(chain.finish());
        assertFalse(chain.solveInto(parallel, mixed, path));
        assertEquals(0, path.count());
    }

    @Test
    void incompleteAndDegenerateChainsCannotExposePreviousOutput() {
        var solver = new WaveMixedPathSolver();
        var path = new WaveParallelPathSolver.Path();
        solver.begin(0);
        solver.setSpeed(0, 10);
        assertTrue(solver.solveInto(ZERO, new WavePathGeometry.Point(5, 2, 1), path));
        solver.begin(2);
        solver.setInterface(0, ZERO, X, false);
        solver.setSpeed(0, 10);
        solver.setSpeed(1, 20);
        assertFalse(solver.solveInto(ZERO, new WavePathGeometry.Point(5, 2, 1), path));
        assertTrue(Double.isNaN(path.distance()));
        solver.setInterface(1, ZERO, Y, false);
        solver.setSpeed(2, 10);
        assertFalse(solver.solveInto(ZERO, ZERO, path));
        assertEquals(0, path.count());
    }

    @Test
    void exactRotatedNormalInputsReusePreparationAndInvalidateOnChanges() {
        var solver = new WaveMixedPathSolver();
        var path = new WaveParallelPathSolver.Path();
        double nx = Math.cos(0.123), nz = Math.sin(0.123);
        solver.begin(1);
        solver.setSpeed(0, 20);
        solver.setSpeed(1, 20);
        solver.setInterface(0, 3, 0, 0, nx, 0, nz, true);
        assertTrue(solver.solveInto(0, 0, 0, 1, 2, 0, path));
        assertTrue(solver.beginReconfiguration(1));
        assertTrue(solver.setInterfaceIfChanged(0, 3, 0, 0, nx, 0, nz, true));
        assertFalse(solver.setInterfaceIfChanged(0, 3, 0, 0, nx * 2, 0, nz * 2, true));
        assertTrue(solver.solveInto(0, 0, 0, 1, 2, 0, path));
        assertTrue(solver.setInterfaceIfChanged(0, 3, 0, 0, nx * 2, 0, nz * 2, true));
        assertFalse(solver.setInterfaceIfChanged(0, 4, 0, 0, nx * 2, 0, nz * 2, true));
        assertTrue(solver.solveInto(0, 0, 0, 1, 2, 0, path));
        solver.setDiffractionEdge(0, new WavePathGeometry.Point(3, 0, 0), new WavePathGeometry.Point(3, 5, 0));
        assertFalse(solver.setInterfaceIfChanged(0, 4, 0, 0, nx * 2, 0, nz * 2, true));
        solver.begin(1);
        assertFalse(solver.setInterfaceIfChanged(0, 4, 0, 0, nx * 2, 0, nz * 2, true));
    }

    private static WavePathGeometry.Point rotated(double x, double y, double z, double c, double s) {
        return new WavePathGeometry.Point(c * x + s * z, y, -s * x + c * z);
    }

    @Test
    void canonicalRotatedFacesAndCoherentSeedsMatchIndependentMixedSolves() {
        var random = new Random(219);
        var solver = new WaveMixedPathSolver();
        var cold = new WaveMixedPathSolver();
        var actual = new WaveParallelPathSolver.Path();
        var expected = new WaveParallelPathSolver.Path();
        double speed = 299792458.0, ratio = 0.8, tangent = Math.sqrt(0.5) / ratio, normal = Math.sqrt(1 - tangent * tangent);
        int reused = 0, warmIterations = 0, coldIterations = 0;
        for (int pose = 0; pose < 64; pose++) {
            double angle = 0.123 + pose * 0.013, c = Math.cos(angle), s = Math.sin(angle);
            var a = rotated(0, 0, 0, c, s);
            var b = rotated(1, 0, 0, c, s);
            var d = rotated(0, 0, 2, c, s);
            var n = rotated(1, 0, 0, c, s);
            var m = rotated(0, 0, 1, c, s);
            for (int lane = 0; lane < 32; lane++) {
                double y = 0.05 * random.nextDouble(), z = 0.02 * random.nextDouble();
                var from = rotated(-normal, y, -tangent, c, s);
                var to = rotated(-tangent, y + 0.01, 2 + normal + z, c, s);
                boolean same = solver.beginReconfiguration(3);
                same &= solver.setInterfaceIfChanged(0, a.x(), a.y(), a.z(), n.x(), n.y(), n.z(), false);
                same &= solver.setInterfaceIfChanged(1, b.x(), b.y(), b.z(), n.x(), n.y(), n.z(), true);
                same &= solver.setInterfaceIfChanged(2, d.x(), d.y(), d.z(), m.x(), m.y(), m.z(), false);
                same &= solver.setSpeedIfChanged(0, speed);
                same &= solver.setSpeedIfChanged(1, speed * ratio);
                same &= solver.setSpeedIfChanged(2, speed * ratio);
                same &= solver.setSpeedIfChanged(3, speed);
                if (same) reused++;
                assertEquals(lane != 0, same);
                cold.begin(3);
                cold.setInterface(0, rotated(0, y, z, c, s), n, false);
                cold.setInterface(1, b, n, true);
                cold.setInterface(2, rotated(z, y, 2, c, s), m, false);
                cold.setSpeed(0, speed);
                cold.setSpeed(1, speed * ratio);
                cold.setSpeed(2, speed * ratio);
                cold.setSpeed(3, speed);
                assertTrue(cold.solveInto(from, to, expected));
                assertTrue(solver.solveCoherentInto(from, to, actual));
                coldIterations += cold.iterations();
                warmIterations += solver.iterations();
                assertEquals(expected.distance(), actual.distance(), 1e-10);
                assertEquals(expected.delaySeconds(), actual.delaySeconds(), 1e-18);
                for (int j = 0; j < 3; j++) assertPoint(expected.x(j), expected.y(j), expected.z(j), actual, j, 1e-9);
            }
        }
        assertEquals(64 * 31, reused);
        assertTrue(warmIterations < coldIterations);
    }

    @Test
    void coherentMotionMatchesColdSolvesAndInvalidatesOnConfigurationChanges() {
        var input = input(new Random(512), 5, true);
        var solver = new WaveMixedPathSolver();
        var cold = new WaveMixedPathSolver();
        var actual = new WaveParallelPathSolver.Path();
        var expected = new WaveParallelPathSolver.Path();
        input.configure(solver, false);
        input.configure(cold, false);
        var source = input.points[0];
        var receiver = input.points[6];
        int coldIterations = 0, warmIterations = 0;
        for (int i = 0; i < 100; i++) {
            var moving = new WavePathGeometry.Point(receiver.x() + i * 0.002, receiver.y() - i * 0.001, receiver.z() + i * 0.003);
            assertTrue(cold.solveInto(source, moving, expected));
            assertTrue(solver.solveCoherentInto(source, moving, actual));
            coldIterations += cold.iterations();
            warmIterations += solver.iterations();
            assertEquals(expected.delaySeconds(), actual.delaySeconds(), 1e-11);
            assertEquals(expected.distance(), actual.distance(), 1e-9);
            for (int j = 0; j < actual.count(); j++) assertPoint(expected.x(j), expected.y(j), expected.z(j), actual, j, 1e-8);
        }
        assertTrue(warmIterations < coldIterations);
        input.configure(solver, true);
        assertTrue(solver.solveCoherentInto(receiver, source, actual));
        for (int i = 0; i < 5; i++) {
            var p = input.points[5 - i];
            assertPoint(p.x(), p.y(), p.z(), actual, i, 1e-8);
        }
        solver.begin(1);
        assertFalse(solver.solveCoherentInto(source, receiver, actual));
        assertTrue(Double.isNaN(actual.distance()));
    }

    @Test
    void generalSolverPreservesGrazingPathsAndScaledGeometry() {
        var d = unit(new WavePathGeometry.Point(1, 0, 0));
        var normal1 = unit(new WavePathGeometry.Point(0.12, 1, 0.2));
        var d1 = WavePathGeometry.refractedDirection(d, normal1, 20, 12);
        assertNotNull(d1);
        var normal2 = unit(new WavePathGeometry.Point(d1.x() * 0.15 - d1.y(), d1.y() * 0.15 + d1.x(), d1.z() * 0.15));
        double projection = 2.0 * dot(d1, normal2);
        var d2 = unit(new WavePathGeometry.Point(d1.x() - projection * normal2.x(), d1.y() - projection * normal2.y(), d1.z() - projection * normal2.z()));
        var first = new WavePathGeometry.Point(5, 0, 0);
        var second = new WavePathGeometry.Point(first.x() + d1.x() * 6, first.y() + d1.y() * 6, first.z() + d1.z() * 6);
        var receiver = new WavePathGeometry.Point(second.x() + d2.x() * 7, second.y() + d2.y() * 7, second.z() + d2.z() * 7);
        var solver = new WaveMixedPathSolver();
        var path = new WaveParallelPathSolver.Path();
        for (double scale : new double[]{1e-90, 1.0, 1e90}) {
            solver.begin(2);
            solver.setInterface(0, scaled(first, scale), normal1, false);
            solver.setInterface(1, scaled(second, scale), normal2, true);
            solver.setSpeed(0, 20);
            solver.setSpeed(1, 12);
            solver.setSpeed(2, 12);
            assertTrue(solver.solveInto(ZERO, scaled(receiver, scale), path));
            assertEquals(18.0 * scale, path.distance(), 1e-9 * scale);
            assertEquals((5.0 / 20.0 + 13.0 / 12.0) * scale, path.delaySeconds(), 1e-10 * scale);
            assertPoint(first.x() * scale, first.y() * scale, first.z() * scale, path, 0, 1e-8 * scale);
            assertPoint(second.x() * scale, second.y() * scale, second.z() * scale, path, 1, 1e-8 * scale);
        }
    }

    @Test
    void reflectionUnfoldingSolvesNonparallelReflectionOnlyPathsWithoutIterations() {
        var random = new Random(58721);
        var solver = new WaveMixedPathSolver();
        var path = new WaveParallelPathSolver.Path();
        for (int count = 2; count <= 8; count++) {
            for (int sample = 0; sample < 40; sample++) {
                var points = new WavePathGeometry.Point[count + 2];
                var normals = new WavePathGeometry.Point[count];
                var reflections = new boolean[count];
                var speeds = new double[count + 1];
                points[0] = new WavePathGeometry.Point(random.nextDouble(), random.nextDouble(), random.nextDouble());
                var direction = unit(new WavePathGeometry.Point(1, 0.3, -0.2));
                for (int i = 0; i <= count; i++) {
                    double length = 3.0 + random.nextDouble() * 7.0;
                    var point = points[i];
                    points[i + 1] = new WavePathGeometry.Point(point.x() + length * direction.x(), point.y() + length * direction.y(), point.z() + length * direction.z());
                    speeds[i] = 20.0;
                    if (i == count) break;
                    var normal = unit(new WavePathGeometry.Point(direction.x() + 0.5 * (random.nextDouble() - 0.5), direction.y() + 0.5 * (random.nextDouble() - 0.5), direction.z() + 0.5 * (random.nextDouble() - 0.5)));
                    normals[i] = normal;
                    reflections[i] = true;
                    double projection = 2.0 * dot(direction, normal);
                    direction = unit(new WavePathGeometry.Point(direction.x() - projection * normal.x(), direction.y() - projection * normal.y(), direction.z() - projection * normal.z()));
                }
                var input = new Input(points, normals, reflections, speeds);
                check(input, solver, path, false);
                assertEquals(0, solver.iterations());
                check(input, solver, path, true);
                assertEquals(0, solver.iterations());
            }
        }
    }

    @Test
    void mixedTwoEliminatesReflectionUnknownsInEitherDirection() {
        var random = new Random(1459);
        var solver = new WaveMixedPathSolver();
        var path = new WaveParallelPathSolver.Path();
        for (int i = 0; i < 500; i++) {
            var input = input(random, 2, true);
            check(input, solver, path, false);
            assertEquals(0, solver.iterations());
            check(input, solver, path, true);
            assertEquals(0, solver.iterations());
        }
    }

    @Test
    void unfoldedPlanesMustBeCrossedInOrderAndCannotExposeStaleResults() {
        var solver = new WaveMixedPathSolver();
        var path = new WaveParallelPathSolver.Path();
        var receiver = new WavePathGeometry.Point(1, 1, 0);
        solver.begin(2);
        solver.setInterface(0, new WavePathGeometry.Point(0, 4, 0), Y, true);
        solver.setInterface(1, new WavePathGeometry.Point(3, 0, 0), X, true);
        for (int i = 0; i < 3; i++) solver.setSpeed(i, 10);
        assertTrue(solver.solveCoherentInto(ZERO, receiver, path));
        assertEquals(0, solver.iterations());
        assertEquals(Math.sqrt(74.0), path.distance(), 1e-12);
        solver.setInterface(0, new WavePathGeometry.Point(3, 0, 0), X, true);
        solver.setInterface(1, new WavePathGeometry.Point(0, 4, 0), Y, true);
        assertFalse(solver.solveCoherentInto(ZERO, receiver, path));
        assertEquals(0, path.count());
        assertTrue(Double.isNaN(path.distance()));
    }

    @Test
    void scalarSingleRefractionMatchesParallelSolverAcrossRotationsAndSpeeds() {
        var random = new Random(12081);
        var solver = new WaveMixedPathSolver();
        var reference = new WaveParallelPathSolver();
        var actual = new WaveParallelPathSolver.Path();
        var expected = new WaveParallelPathSolver.Path();
        for (int i = 0; i < 2000; i++) {
            var normal = unit(new WavePathGeometry.Point(random.nextDouble() - 0.5, random.nextDouble() - 0.5, random.nextDouble() - 0.5));
            var tangent = unit(new WavePathGeometry.Point(-normal.y(), normal.x(), 0));
            double first = 0.5 + random.nextDouble() * 10.0, second = 0.5 + random.nextDouble() * 10.0;
            double lateral = random.nextDouble() * 40.0;
            var plane = scaled(normal, first);
            var receiver = new WavePathGeometry.Point((first + second) * normal.x() + lateral * tangent.x(), (first + second) * normal.y() + lateral * tangent.y(), (first + second) * normal.z() + lateral * tangent.z());
            double firstSpeed = 1.0 + random.nextDouble() * 60.0, secondSpeed = 1.0 + random.nextDouble() * 60.0;
            solver.begin(1);
            solver.setInterface(0, plane, normal, false);
            solver.setSpeed(0, firstSpeed);
            solver.setSpeed(1, secondSpeed);
            assertTrue(solver.solveInto(ZERO, receiver, actual));
            assertTrue(reference.solveInto(ZERO, receiver, normal, new double[]{first}, new double[]{firstSpeed, secondSpeed}, expected));
            assertPoint(expected.x(0), expected.y(0), expected.z(0), actual, 0, 1e-9);
            assertEquals(expected.distance(), actual.distance(), 1e-9);
            assertEquals(expected.delaySeconds(), actual.delaySeconds(), Math.max(1e-13, expected.delaySeconds() * 1e-12));
        }
    }

    @Test
    void sharedReceiverBatchMatchesIndependentPathsAndInvalidatesOnChanges() {
        var random = new Random(787436);
        var batch = new WaveMixedPathSolver();
        var scalar = new WaveMixedPathSolver();
        var expected = new WaveParallelPathSolver.Path();
        int size = 24;
        double[] x = new double[size], y = new double[size], z = new double[size];
        var paths = new WaveParallelPathSolver.Path[size];
        for (int i = 0; i < size; i++) paths[i] = new WaveParallelPathSolver.Path();
        for (int count : new int[]{2, 4, 8}) {
            for (int sample = 0; sample < 32; sample++) {
                var input = input(random, count, sample % 2 == 0);
                boolean reverse = sample % 3 == 0;
                input.configure(batch, reverse);
                input.configure(scalar, reverse);
                var source = input.points[reverse ? count + 1 : 0];
                var receiver = input.points[reverse ? 0 : count + 1];
                for (int pass = 0; pass < 2; pass++) {
                    double sx = source.x() + pass * 0.001, sy = source.y(), sz = source.z();
                    for (int i = 0; i < size; i++) {
                        double t = i * 0.0005;
                        x[i] = receiver.x() + (i % 7 == 0 ? -t : t);
                        y[i] = receiver.y() - t * 0.3;
                        z[i] = receiver.z() + t * 0.6;
                    }
                    x[7] = Double.NaN;
                    assertEquals(size - 1, batch.solveReceiversInto(sx, sy, sz, x, y, z, 0, size, paths));
                    assertEquals(0, paths[7].count());
                    assertTrue(Double.isNaN(paths[7].distance()));
                    for (int i = 0; i < size; i++) {
                        if (i == 7) continue;
                        assertTrue(scalar.solveInto(sx, sy, sz, x[i], y[i], z[i], expected));
                        assertEquals(expected.distance(), paths[i].distance(), 1e-8);
                        assertEquals(expected.delaySeconds(), paths[i].delaySeconds(), 1e-10);
                        for (int j = 0; j < count; j++) assertPoint(expected.x(j), expected.y(j), expected.z(j), paths[i], j, 1e-8);
                    }
                    assertTrue(batch.solveInto(sx, sy, sz, x[0], y[0], z[0], paths[0]));
                    assertTrue(scalar.solveInto(sx, sy, sz, x[0], y[0], z[0], expected));
                    assertEquals(expected.distance(), paths[0].distance(), 1e-8);
                    assertEquals(3, batch.solveReceiversInto(sx, sy, sz, x, y, z, 2, 5, paths));
                }
            }
        }
        batch.begin(2);
        batch.setSpeed(0, 20);
        assertEquals(0, batch.solveReceiversInto(0, 0, 0, x, y, z, 0, size, paths));
        for (var path : paths) assertTrue(Double.isNaN(path.distance()));
    }

    @Test
    void vectorBatchesValidatePredictedAndCorrectedPathsAcrossBlocks() {
        var random = new Random(237516);
        var batch = new WaveMixedPathSolver();
        var scalar = new WaveMixedPathSolver();
        var expected = new WaveParallelPathSolver.Path();
        int size = 71;
        double[] x = new double[size], y = new double[size], z = new double[size];
        var paths = new WaveParallelPathSolver.Path[size];
        for (int i = 0; i < size; i++) paths[i] = new WaveParallelPathSolver.Path();
        int hits = 0, corrections = 0, twoCorrections = 0;
        for (int count : new int[]{2, 8, 4, 2}) {
            for (int sample = 0; sample < 24; sample++) {
                var input = input(random, count, count > 2 && sample % 2 == 0);
                boolean reverse = sample % 2 == 0;
                input.configure(batch, reverse);
                input.configure(scalar, reverse);
                var source = input.points[reverse ? count + 1 : 0];
                var receiver = input.points[reverse ? 0 : count + 1];
                double sx = source.x(), sy = source.y(), sz = source.z();
                for (int pass = 0; pass < 2; pass++) {
                    int from = pass == 0 ? 2 : 4, to = pass == 0 ? 69 : 20;
                    for (int i = 0; i < size; i++) {
                        double t = (i - from) * 0.001;
                        x[i] = receiver.x() + t;
                        y[i] = receiver.y() - t * 0.7;
                        z[i] = receiver.z() + t * 0.5;
                    }
                    int invalid = from + 1, irregular = from + 2;
                    x[invalid] = Double.NaN;
                    y[irregular] += 0.001;
                    paths[from - 1].setSolvedTwo(1, 2, 3, 4, 5, 6, 7, 8);
                    paths[to].setSolvedTwo(1, 2, 3, 4, 5, 6, 7, 8);
                    assertEquals(to - from - 1, batch.solveReceiversInto(sx, sy, sz, x, y, z, from, to, paths));
                    hits += batch.batchPredictionHits();
                    corrections += batch.batchCorrectionLanes();
                    if (count == 2) twoCorrections += batch.batchCorrectionLanes();
                    assertEquals(7.0, paths[from - 1].distance(), 0.0);
                    assertEquals(7.0, paths[to].distance(), 0.0);
                    assertEquals(0, paths[invalid].count());
                    assertTrue(Double.isNaN(paths[invalid].distance()));
                    for (int i = from; i < to; i++) {
                        if (i == invalid) continue;
                        assertTrue(scalar.solveInto(sx, sy, sz, x[i], y[i], z[i], expected));
                        assertEquals(expected.distance(), paths[i].distance(), 1e-8);
                        assertEquals(expected.delaySeconds(), paths[i].delaySeconds(), 1e-10);
                        for (int j = 0; j < count; j++) assertPoint(expected.x(j), expected.y(j), expected.z(j), paths[i], j, 1e-8);
                    }
                }
            }
        }
        assertTrue(hits > 3000);
        assertTrue(corrections > 0);
        assertTrue(twoCorrections > 0);
        batch.begin(2);
        batch.setSpeed(0, 20);
        assertEquals(0, batch.solveReceiversInto(0, 0, 0, x, y, z, 0, size, paths));
        assertEquals(0, batch.batchPredictionHits());
        for (var path : paths) assertTrue(Double.isNaN(path.distance()));
    }

    @Test
    void batchMetricsAndPlaneValidationMatchColdPathsNearBoundaries() {
        var batch = new WaveMixedPathSolver();
        var scalar = new WaveMixedPathSolver();
        var expected = new WaveParallelPathSolver.Path();
        int size = 64;
        double[] x = new double[size], y = new double[size], z = new double[size];
        var paths = new WaveParallelPathSolver.Path[size];
        for (int i = 0; i < size; i++) paths[i] = new WaveParallelPathSolver.Path();
        int hits = 0;
        for (double speed : new double[]{20.0, 1.0e308}) {
            for (int axis = 0; axis < 3; axis++) {
                for (var solver : new WaveMixedPathSolver[]{batch, scalar}) {
                    solver.begin(2);
                    if (axis == 0) {
                        solver.setInterface(0, 1, 0, 0, 1, 0, 0, false);
                        solver.setInterface(1, 2, 2, 0, 0.1, 1, 0, false);
                    } else if (axis == 1) {
                        solver.setInterface(0, 0, 1, 0, 0, 1, 0, false);
                        solver.setInterface(1, 0, 2, 2, 0, 0.1, 1, false);
                    } else {
                        solver.setInterface(0, 0, 0, 1, 0, 0, 1, false);
                        solver.setInterface(1, 2, 0, 2, 1, 0, 0.1, false);
                    }
                    solver.setSpeed(0, speed);
                    solver.setSpeed(1, speed);
                    solver.setSpeed(2, speed);
                }
                for (int i = 0; i < size; i++) {
                    double a = 4.0, b = i == 3 ? 1.79 : 1.801, c = 0.3 + i * 0.0001;
                    x[i] = axis == 0 ? a : axis == 1 ? c : b;
                    y[i] = axis == 0 ? b : axis == 1 ? a : c;
                    z[i] = axis == 0 ? c : axis == 1 ? b : a;
                    paths[i].setSolvedTwo(1, 2, 3, 4, 5, 6, 7, 8);
                }
                int solved = batch.solveReceiversInto(0, 0, 0, x, y, z, 0, size, paths);
                hits += batch.batchPredictionHits();
                int referenceCount = 0;
                for (int i = 0; i < size; i++) {
                    boolean valid = scalar.solveInto(0, 0, 0, x[i], y[i], z[i], expected);
                    if (!valid) {
                        assertEquals(0, paths[i].count());
                        assertTrue(Double.isNaN(paths[i].distance()));
                        continue;
                    }
                    referenceCount++;
                    assertEquals(2, paths[i].count());
                    assertEquals(expected.distance(), paths[i].distance(), 1e-10);
                    assertEquals(expected.delaySeconds(), paths[i].delaySeconds(), Math.abs(expected.delaySeconds()) * 1e-10);
                    for (int j = 0; j < 2; j++) assertPoint(expected.x(j), expected.y(j), expected.z(j), paths[i], j, 1e-9);
                }
                assertEquals(size - 1, referenceCount);
                assertEquals(referenceCount, solved);
            }
        }
        assertTrue(hits > 0);
    }

    @Test
    void anchorReuseValidatesEveryLaneAndInvalidatesOnEndpointOrGeometryChanges() {
        var random = new Random(756123);
        var batch = new WaveMixedPathSolver();
        var scalar = new WaveMixedPathSolver();
        var expected = new WaveParallelPathSolver.Path();
        int size = 64, reuse = 0;
        double[] x = new double[size], y = new double[size], z = new double[size];
        var paths = new WaveParallelPathSolver.Path[size];
        for (int i = 0; i < size; i++) paths[i] = new WaveParallelPathSolver.Path();
        for (int count : new int[]{2, 4, 8}) {
            for (int sample = 0; sample < 8; sample++) {
                var input = input(random, count, count > 2);
                boolean reverse = sample % 2 == 0;
                input.configure(batch, reverse);
                input.configure(scalar, reverse);
                var source = input.points[reverse ? count + 1 : 0];
                var receiver = input.points[reverse ? 0 : count + 1];
                for (int i = 0; i < size; i++) {
                    double t = i * 0.001;
                    x[i] = receiver.x() + t;
                    y[i] = receiver.y() - t * 0.7;
                    z[i] = receiver.z() + t * 0.5;
                }
                for (int pass = 0; pass < 6; pass++) {
                    if (pass == 2) x[1] = Double.NaN;
                    if (pass == 3) {
                        x[1] = receiver.x() + 0.001;
                        y[0] += 1e-7;
                    }
                    if (pass == 5) input.configure(batch, reverse);
                    double sx = source.x() + (pass == 4 ? 0.0001 : 0.0), sy = source.y(), sz = source.z();
                    int solved = batch.solveReceiversInto(sx, sy, sz, x, y, z, 0, size, paths);
                    int hits = batch.batchAnchorHits();
                    if (pass == 1 || pass == 2) reuse += hits;
                    else assertEquals(0, hits);
                    int valid = 0;
                    for (int i = 0; i < size; i++) {
                        if (!scalar.solveInto(sx, sy, sz, x[i], y[i], z[i], expected)) {
                            assertEquals(0, paths[i].count());
                            assertTrue(Double.isNaN(paths[i].distance()));
                            continue;
                        }
                        valid++;
                        assertEquals(count, paths[i].count());
                        assertEquals(expected.distance(), paths[i].distance(), 1e-8);
                        assertEquals(expected.delaySeconds(), paths[i].delaySeconds(), 1e-10);
                        for (int j = 0; j < count; j++) assertPoint(expected.x(j), expected.y(j), expected.z(j), paths[i], j, 1e-8);
                    }
                    assertEquals(valid, solved);
                }
            }
        }
        assertTrue(reuse > 100);
    }

    @Test
    void movingAnchorsMatchFreshSolvesAndInvalidateOnGeometryChanges() {
        var random = new Random(456721);
        var batch = new WaveMixedPathSolver();
        var scalar = new WaveMixedPathSolver();
        var expected = new WaveParallelPathSolver.Path();
        int size = 64, predictions = 0;
        double[] x = new double[size], y = new double[size], z = new double[size];
        var paths = new WaveParallelPathSolver.Path[size];
        for (int i = 0; i < size; i++) paths[i] = new WaveParallelPathSolver.Path();
        for (int count : new int[]{2, 4, 8}) {
            for (int sample = 0; sample < 8; sample++) {
                var input = input(random, count, count > 2);
                boolean reverse = sample % 2 == 0;
                input.configure(batch, reverse);
                input.configure(scalar, reverse);
                var source = input.points[reverse ? count + 1 : 0];
                var receiver = input.points[reverse ? 0 : count + 1];
                for (int frame = 0; frame < 12; frame++) {
                    double shift = (sample % 2 == 0 ? frame : frame % 3 - 1) * 0.0002;
                    double shiftY = (sample % 2 == 0 ? -frame : frame % 4 - 2) * 0.0001;
                    double shiftZ = frame * 0.0001;
                    double sx = source.x(), sy = source.y(), sz = source.z();
                    if (sample % 3 != 1) {
                        sx += shift * 0.3;
                        sy -= shiftZ * 0.2;
                        sz += shiftY * 0.5;
                    }
                    for (int i = 0; i < size; i++) {
                        double t = i * (0.001 + (sample % 3 == 0 ? 0.0 : frame * 0.000001));
                        x[i] = receiver.x() + t + (sample % 3 == 0 ? 0.0 : shift);
                        y[i] = receiver.y() - t * 0.7 + (sample % 3 == 0 ? 0.0 : shiftY);
                        z[i] = receiver.z() + t * 0.5 + (sample % 3 == 0 ? 0.0 : shiftZ);
                    }
                    if (frame == 4) x[1] = Double.NaN;
                    if (frame == 7) {
                        input.configure(batch, reverse);
                        input.configure(scalar, reverse);
                    }
                    int solved = batch.solveReceiversInto(sx, sy, sz, x, y, z, 0, size, paths);
                    if (frame == 0 || frame == 7) assertEquals(0, batch.predictedAnchorHits());
                    int predicted = batch.predictedAnchorHits();
                    predictions += predicted;
                    if (predicted > 0) {
                        assertEquals(solved, batch.solveReceiversInto(sx, sy, sz, x, y, z, 0, size, paths));
                        assertTrue(batch.batchAnchorHits() > 0);
                    }
                    int valid = 0;
                    for (int i = 0; i < size; i++) {
                        if (!scalar.solveInto(sx, sy, sz, x[i], y[i], z[i], expected)) {
                            assertEquals(0, paths[i].count());
                            assertTrue(Double.isNaN(paths[i].distance()));
                            continue;
                        }
                        valid++;
                        assertEquals(count, paths[i].count());
                        assertEquals(expected.distance(), paths[i].distance(), 1e-8);
                        assertEquals(expected.delaySeconds(), paths[i].delaySeconds(), 1e-10);
                        for (int j = 0; j < count; j++) assertPoint(expected.x(j), expected.y(j), expected.z(j), paths[i], j, 1e-8);
                    }
                    assertEquals(valid, solved);
                }
            }
        }
        assertTrue(predictions > 100);
    }

    @Test
    void vectorBatchRejectsNonlinearGroupsAndResolvesEveryReceiver() {
        var random = new Random(975641);
        var batch = new WaveMixedPathSolver();
        var scalar = new WaveMixedPathSolver();
        var expected = new WaveParallelPathSolver.Path();
        int size = 48;
        double[] x = new double[size], y = new double[size], z = new double[size];
        var paths = new WaveParallelPathSolver.Path[size];
        for (int i = 0; i < size; i++) paths[i] = new WaveParallelPathSolver.Path();
        for (int count : new int[]{2, 4, 8}) {
            for (int sample = 0; sample < 12; sample++) {
                var input = input(random, count, count > 2);
                input.configure(batch, false);
                input.configure(scalar, false);
                var source = input.points[0];
                var receiver = input.points[count + 1];
                for (int i = 0; i < size; i++) {
                    x[i] = receiver.x() + i * 0.001;
                    y[i] = receiver.y() + (i % 4 - 2) * 0.004;
                    z[i] = receiver.z() - (i % 3 - 1) * 0.003;
                }
                assertEquals(size, batch.solveReceiversInto(source.x(), source.y(), source.z(), x, y, z, 0, size, paths));
                assertEquals(0, batch.batchPredictionHits());
                for (int i = 0; i < size; i++) {
                    assertTrue(scalar.solveInto(source.x(), source.y(), source.z(), x[i], y[i], z[i], expected));
                    assertEquals(expected.distance(), paths[i].distance(), 1e-8);
                    assertEquals(expected.delaySeconds(), paths[i].delaySeconds(), 1e-10);
                    for (int j = 0; j < count; j++) assertPoint(expected.x(j), expected.y(j), expected.z(j), paths[i], j, 1e-8);
                }
            }
        }
    }

    @Test
    void batchesPreserveUniformAndParallelFastPathsAndPartialRanges() {
        var solver = new WaveMixedPathSolver();
        var path = new WaveParallelPathSolver.Path();
        var paths = new WaveParallelPathSolver.Path[]{new WaveParallelPathSolver.Path(), new WaveParallelPathSolver.Path(), new WaveParallelPathSolver.Path(), new WaveParallelPathSolver.Path()};
        double[] x = {5, 6, Double.NaN, 8}, y = {1, 2, 3, 4}, z = {2, 3, 4, 5};
        solver.begin(0);
        solver.setSpeed(0, 20);
        assertEquals(3, solver.solveReceiversInto(0, 0, 0, x, y, z, 0, 4, paths));
        double untouched = paths[0].distance();
        assertEquals(2, solver.solveReceiversInto(0, 1, 0, x, y, z, 1, 4, paths));
        assertEquals(untouched, paths[0].distance(), 0.0);
        assertTrue(Double.isNaN(paths[2].distance()));
        solver.begin(2);
        solver.setInterface(0, 1, 0, 0, 1, 0, 0, false);
        solver.setInterface(1, 2, 0, 0, -1, 0, 0, false);
        solver.setSpeed(0, 20);
        solver.setSpeed(1, 12);
        solver.setSpeed(2, 20);
        assertEquals(3, solver.solveReceiversInto(0, 0, 0, x, y, z, 0, 4, paths));
        for (int i = 0; i < 4; i++) {
            if (i == 2) continue;
            assertTrue(solver.solveInto(0, 0, 0, x[i], y[i], z[i], path));
            assertEquals(path.distance(), paths[i].distance(), 1e-10);
            assertEquals(path.delaySeconds(), paths[i].delaySeconds(), 1e-12);
            for (int j = 0; j < 2; j++) assertPoint(path.x(j), path.y(j), path.z(j), paths[i], j, 1e-9);
        }
        assertEquals(0, solver.solveReceiversInto(Double.NaN, 0, 0, x, y, z, 0, 4, paths));
        for (var result : paths) assertTrue(Double.isNaN(result.distance()));
        assertEquals(3, solver.solveReceiversInto(0, 0, 0, x, y, z, 0, 4, paths));
    }

    @Test
    void implicitMotionAndCachedFactorsMatchColdSolvesAndInvalidate() {
        var random = new Random(827319);
        var coherent = new WaveMixedPathSolver();
        var cold = new WaveMixedPathSolver();
        var actual = new WaveParallelPathSolver.Path();
        var expected = new WaveParallelPathSolver.Path();
        int implicitHits = 0, factorHits = 0;
        for (int count : new int[]{2, 4, 8}) {
            for (int sample = 0; sample < 16; sample++) {
                var input = input(random, count, count > 2 && sample % 2 == 0);
                for (boolean reverse : new boolean[]{false, true}) {
                    input.configure(coherent, reverse);
                    input.configure(cold, reverse);
                    var source = input.points[reverse ? count + 1 : 0];
                    var receiver = input.points[reverse ? 0 : count + 1];
                    for (int frame = 0; frame < 32; frame++) {
                        double shift = frame * 0.0001;
                        double a = frame < 16 ? shift : 0.0016 + (frame % 2 == 0 ? 0.0002 : -0.0002);
                        double b = frame < 16 ? -shift * 0.7 : -0.00112 + (frame % 3 - 1) * 0.0002;
                        double c = frame < 16 ? shift * 0.5 : 0.0008 + (frame % 4 - 2) * 0.00015;
                        var sx = new WavePathGeometry.Point(source.x() + b * 0.3, source.y() - c * 0.2, source.z() + a * 0.1);
                        var rx = new WavePathGeometry.Point(receiver.x() + a, receiver.y() + b, receiver.z() + c);
                        assertTrue(cold.solveInto(sx, rx, expected));
                        assertTrue(coherent.solveCoherentInto(sx, rx, actual));
                        assertEquals(expected.distance(), actual.distance(), 1e-9);
                        assertEquals(expected.delaySeconds(), actual.delaySeconds(), 1e-11);
                        assertTrue(coherent.residual() <= 1e-13);
                        for (int i = 0; i < count; i++) assertPoint(expected.x(i), expected.y(i), expected.z(i), actual, i, 1e-8);
                        if (coherent.usedImplicitPrediction()) implicitHits++;
                        if (coherent.reusedFactor()) factorHits++;
                        if (frame == 0) {
                            assertFalse(coherent.usedImplicitPrediction());
                            assertFalse(coherent.reusedFactor());
                        }
                    }
                    coherent.begin(count);
                    assertFalse(coherent.solveCoherentInto(source, receiver, actual));
                    assertFalse(coherent.usedImplicitPrediction());
                    assertFalse(coherent.reusedFactor());
                    assertEquals(0, actual.count());
                }
            }
        }
        assertTrue(implicitHits > 100);
        assertTrue(factorHits > 100);
    }

    private static WavePathGeometry.Point scaled(WavePathGeometry.Point p, double scale) {
        return new WavePathGeometry.Point(p.x() * scale, p.y() * scale, p.z() * scale);
    }

    static Input input(Random random, int count, boolean mixed) {
        var points = new WavePathGeometry.Point[count + 2];
        var normals = new WavePathGeometry.Point[count];
        var reflections = new boolean[count];
        var speeds = new double[count + 1];
        points[0] = new WavePathGeometry.Point(random.nextDouble() * 20 - 10, random.nextDouble() * 20 - 10, random.nextDouble() * 20 - 10);
        var direction = unit(new WavePathGeometry.Point(random.nextDouble() + 0.2, random.nextDouble() - 0.5, random.nextDouble() - 0.5));
        speeds[0] = 20.0;
        for (int i = 0; i <= count; i++) {
            double length = 2.0 + random.nextDouble() * 8.0;
            var previous = points[i];
            points[i + 1] = new WavePathGeometry.Point(previous.x() + length * direction.x(), previous.y() + length * direction.y(), previous.z() + length * direction.z());
            if (i == count) break;
            var normal = unit(new WavePathGeometry.Point(direction.x() + 0.6 * (random.nextDouble() - 0.5), direction.y() + 0.6 * (random.nextDouble() - 0.5), direction.z() + 0.6 * (random.nextDouble() - 0.5)));
            normals[i] = normal;
            reflections[i] = mixed && i % 3 == 1;
            if (reflections[i]) {
                speeds[i + 1] = speeds[i];
                double projection = 2.0 * dot(direction, normal);
                direction = unit(new WavePathGeometry.Point(direction.x() - projection * normal.x(), direction.y() - projection * normal.y(), direction.z() - projection * normal.z()));
            } else {
                speeds[i + 1] = speeds[i] * (0.7 + 0.6 * random.nextDouble());
                direction = WavePathGeometry.refractedDirection(direction, normal, speeds[i], speeds[i + 1]);
                assertNotNull(direction);
            }
        }
        return new Input(points, normals, reflections, speeds);
    }

    private static void check(Input input, WaveMixedPathSolver solver, WaveParallelPathSolver.Path path, boolean reverse) {
        input.configure(solver, reverse);
        int count = input.normals.length;
        assertTrue(solver.solveInto(input.points[reverse ? count + 1 : 0], input.points[reverse ? 0 : count + 1], path));
        assertEquals(count, path.count());
        double distance = 0.0, delay = 0.0;
        for (int i = 0; i <= count; i++) {
            double length = input.points[i].distanceTo(input.points[i + 1]);
            distance += length;
            delay += length / input.speeds[i];
            if (i == count) continue;
            var expected = input.points[i + 1];
            assertPoint(expected.x(), expected.y(), expected.z(), path, reverse ? count - 1 - i : i, 1e-8);
        }
        assertEquals(distance, path.distance(), distance * 1e-11);
        assertEquals(delay, path.delaySeconds(), delay * 1e-12);
        assertTrue(solver.residual() <= 1e-13);
    }

    private static void assertPoint(double x, double y, double z, WaveParallelPathSolver.Path path, int i, double tolerance) {
        assertEquals(x, path.x(i), tolerance);
        assertEquals(y, path.y(i), tolerance);
        assertEquals(z, path.z(i), tolerance);
    }

    private static WavePathGeometry.Point unit(WavePathGeometry.Point p) {
        double length = Math.sqrt(dot(p, p));
        return new WavePathGeometry.Point(p.x() / length, p.y() / length, p.z() / length);
    }

    private static double dot(WavePathGeometry.Point a, WavePathGeometry.Point b) {
        return a.x() * b.x() + a.y() * b.y() + a.z() * b.z();
    }
    @Test
    void smallParallelReflectionGroupsMatchIndependentSolvesExactly() {
        var solver = new WaveMixedPathSolver();
        var reference = new WaveMixedPathSolver();
        var expected = new WaveParallelPathSolver.Path();
        var paths = new WaveParallelPathSolver.Path[11];
        double[] x = new double[paths.length], y = new double[paths.length], z = new double[paths.length];
        var random = new Random(89321);
        for (int i = 0; i < paths.length; i++) paths[i] = new WaveParallelPathSolver.Path();
        for (int depth = 1; depth <= 3; depth++) {
            int count = depth * 3;
            for (var work : new WaveMixedPathSolver[]{solver, reference}) {
                work.begin(count);
                work.setSpeed(0, 300.0);
                for (int i = 0; i < count; i++) {
                    int leg = i / 3, crossing = i % 3;
                    double plane = crossing == 2 ? leg % 2 == 0 ? 12 : 1 : (crossing == 0) == (leg % 2 == 0) ? 4 : 8;
                    work.setInterface(i, plane, 0, 0, leg % 2 == 0 ? 1 : -1, 0, 0, crossing == 2);
                    work.setSpeed(i + 1, crossing == 0 ? 150.0 : 300.0);
                }
            }
            assertTrue(solver.parallelInterfaces());
            for (int group = 2; group <= paths.length; group++) {
                for (int i = 0; i < group; i++) {
                    x[i] = depth % 2 == 1 ? 9.0 + random.nextDouble() * 2 : 2.0 + random.nextDouble();
                    y[i] = random.nextDouble() * 5;
                    z[i] = random.nextDouble() * 5;
                }
                assertEquals(group, solver.solveReceiversInto(2.25, 0.5, 0.5, x, y, z, 0, group, paths));
                for (int i = 0; i < group; i++) {
                    assertTrue(reference.solveInto(2.25, 0.5, 0.5, x[i], y[i], z[i], expected));
                    assertEquals(expected.distance(), paths[i].distance(), 0.0);
                    assertEquals(expected.delaySeconds(), paths[i].delaySeconds(), 0.0);
                    for (int j = 0; j < count; j++) assertPoint(expected.x(j), expected.y(j), expected.z(j), paths[i], j, 0.0);
                }
            }
        }
    }

}
