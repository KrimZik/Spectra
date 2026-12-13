package com.krimzik.spectra.math;

import org.junit.jupiter.api.Test;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

class WaveParallelPathSolverTest {
    private static final WavePathGeometry.Point NORMAL = p(1, 0, 0);
    private static final double EPSILON = 1.0e-10;

    private static WavePathGeometry.Point p(double x, double y, double z) {
        return new WavePathGeometry.Point(x, y, z);
    }

    @Test
    void uniformSpeedUsesStraightPath() {
        var source = p(0, 0, 0);
        var receiver = p(12, 8, 4);
        var crossings = new WaveParallelPathSolver.Path();
        assertTrue(new WaveParallelPathSolver().solveInto(source, receiver, NORMAL, new double[]{3, 9}, new double[]{300, 300, 300}, crossings));

        assertPoint(p(3, 2, 1), point(crossings, 0));
        assertPoint(p(9, 6, 3), point(crossings, 1));
        assertEquals(source.distanceTo(receiver), crossings.distance(), EPSILON);
        assertEquals(crossings.distance() / 300, crossings.delaySeconds(), EPSILON);
    }

    @Test
    void normalIncidenceChangesDelayWithoutBending() {
        var crossings = new WaveParallelPathSolver.Path();
        assertTrue(new WaveParallelPathSolver().solveInto(p(0, 0, 0), p(12, 0, 0), NORMAL, new double[]{3, 9}, new double[]{300, 150, 300}, crossings));

        assertPoint(p(3, 0, 0), point(crossings, 0));
        assertPoint(p(9, 0, 0), point(crossings, 1));
        assertEquals(12, crossings.distance(), EPSILON);
        assertEquals(6.0 / 300 + 6.0 / 150, crossings.delaySeconds(), EPSILON);
    }

    @Test
    void slabCrossingsObeySnellAndImproveTravelTime() {
        var source = p(0, 0, 0);
        var receiver = p(12, 8, 4);
        var crossings = new WaveParallelPathSolver.Path();
        double[] speeds = {300, 150, 300};
        assertTrue(new WaveParallelPathSolver().solveInto(source, receiver, NORMAL, new double[]{3, 9}, speeds, crossings));

        assertTrue(point(crossings, 0).y() > 2.0);
        assertTrue(point(crossings, 1).y() < 6.0);
        assertRefraction(source, point(crossings, 0), point(crossings, 1), NORMAL, speeds[0], speeds[1]);
        assertRefraction(point(crossings, 0), point(crossings, 1), receiver, NORMAL, speeds[1], speeds[2]);
        assertTrue(crossings.delaySeconds() < source.distanceTo(receiver) * (0.5 / 300 + 0.5 / 150));
        assertMetrics(source, receiver, crossings, speeds);
    }

    @Test
    void parallelMixedPathMovesReflectionPointAndObeysBothLaws() {
        var source = p(0, 0, 0);
        var receiver = p(1, 12, 0);
        var crossings = new WaveParallelPathSolver.Path();
        double[] speeds = {300, 150, 150, 300};
        assertTrue(new WaveParallelPathSolver().solveInto(source, receiver, NORMAL, new double[]{3, 8, 3}, speeds, crossings));

        assertRefraction(source, point(crossings, 0), point(crossings, 1), NORMAL, 300, 150);
        assertRefraction(point(crossings, 1), point(crossings, 2), receiver, p(-1, 0, 0), 150, 300);
        var expectedBounce = WavePathGeometry.reflectionPoint(point(crossings, 0), point(crossings, 2), p(8, 0, 0), NORMAL);
        assertPoint(expectedBounce, point(crossings, 1));
        var straightBounce = WavePathGeometry.reflectionPoint(source, receiver, p(8, 0, 0), NORMAL);
        assertTrue(Math.abs(straightBounce.y() - point(crossings, 1).y()) > 0.01);
        assertMetrics(source, receiver, crossings, speeds);
    }

    @Test
    void homogeneousReflectionMatchesExistingImageMethod() {
        var source = p(0, 0, 0);
        var receiver = p(1, 12, 4);
        var crossings = new WaveParallelPathSolver.Path();
        assertTrue(new WaveParallelPathSolver().solveInto(source, receiver, NORMAL, new double[]{8}, new double[]{300, 300}, crossings));

        assertPoint(WavePathGeometry.reflectionPoint(source, receiver, p(8, 0, 0), NORMAL), point(crossings, 0));
    }

    @Test
    void rotatedInterfacesAndReversePathAgree() {
        var source = p(10, 20, -10);
        var receiver = p(16, 28, 2);
        var normal = p(0.6, 0.8, 0);
        var forward = new WaveParallelPathSolver.Path();
        var reverse = new WaveParallelPathSolver.Path();
        var solver = new WaveParallelPathSolver();
        assertTrue(solver.solveInto(source, receiver, normal, new double[]{2, 7}, new double[]{300, 100, 200}, forward));
        assertTrue(solver.solveInto(receiver, source, normal, new double[]{-3, -8}, new double[]{200, 100, 300}, reverse));

        assertPoint(point(forward, 0), point(reverse, 1));
        assertPoint(point(forward, 1), point(reverse, 0));
        assertEquals(forward.distance(), reverse.distance(), EPSILON);
        assertEquals(forward.delaySeconds(), reverse.delaySeconds(), EPSILON);
    }

    @Test
    void grazingPathsRemainFinite() {
        var crossings = new WaveParallelPathSolver.Path();
        var source = p(0, 0, 0);
        var receiver = p(2, 100_000, 0);
        assertTrue(new WaveParallelPathSolver().solveInto(source, receiver, NORMAL, new double[]{1}, new double[]{100, 300}, crossings));

        assertTrue(point(crossings, 0).y() < 1);
        assertMetrics(source, receiver, crossings, new double[]{100, 300});
    }

    @Test
    void degenerateAndInconsistentReflectionChainsAreRejected() {
        var solver = new WaveParallelPathSolver();
        var crossings = new WaveParallelPathSolver.Path();
        assertTrue(!solver.solveInto(p(0, 0, 0), p(2, 1, 0), NORMAL, new double[]{0}, new double[]{300, 150}, crossings));
        assertTrue(!solver.solveInto(p(0, 0, 0), p(1, 1, 0), NORMAL, new double[]{2}, new double[]{300, 150}, crossings));
        assertThrows(IllegalArgumentException.class, () -> solver.solveInto(p(0, 0, 0), p(2, 1, 0), NORMAL, new double[]{1}, new double[]{300, 0}, crossings));
    }

    @Test
    void randomizedChainsSatisfySnellAndPathMetrics() {
        Random random = new Random(41);
        var solver = new WaveParallelPathSolver();
        var crossings = new WaveParallelPathSolver.Path();
        for (int trial = 0; trial < 2000; trial++) {
            int count = 1 + random.nextInt(8);
            double[] offsets = new double[count];
            double[] speeds = new double[count + 1];
            double x = 0.0;
            for (int i = 0; i <= count; i++) {
                speeds[i] = 100 + random.nextDouble() * 2900;
                x += 0.01 + random.nextDouble() * 20;
                if (i < count) offsets[i] = x;
            }

            var source = p(0, 0, 0);
            var receiver = p(x, random.nextDouble() * 256, random.nextDouble() * 256);
            assertTrue(solver.solveInto(source, receiver, NORMAL, offsets, speeds, crossings));

            for (int i = 0; i < count; i++) assertRefraction(i == 0 ? source : point(crossings, i - 1), point(crossings, i), i == count - 1 ? receiver : point(crossings, i + 1), NORMAL, speeds[i], speeds[i + 1]);
            assertMetrics(source, receiver, crossings, speeds);
        }
    }

    @Test
    void repeatedMediaAndMixedChainsMatchIndependentBisection() {
        Random random = new Random(73);
        var solver = new WaveParallelPathSolver();
        var crossings = new WaveParallelPathSolver.Path();
        for (int trial = 0; trial < 10000; trial++) {
            int count = 1 + random.nextInt(12);
            double[] offsets = new double[count];
            double[] speeds = new double[count + 1];
            double[] heights = new double[count + 1];
            double x = 0.0, sign = 1.0;
            double speed = trial % 2 == 0 ? 299_792_458.0 : 343.0;
            speeds[0] = speed;
            for (int i = 0; i <= count; i++) {
                if (i > 0) {
                    if (random.nextInt(4) == 0) {
                        sign = -sign;
                        speeds[i] = speeds[i - 1];
                    } else {
                        speeds[i] = speed / (1 + random.nextInt(4));
                    }
                }

                heights[i] = 0.01 + random.nextDouble() * 20.0;
                x += sign * heights[i];
                if (i < count) offsets[i] = x;
            }

            double lateral = trial % 5 == 0 ? 100_000.0 : random.nextDouble() * 256.0;
            var source = p(0, 0, 0);
            var receiver = p(x, lateral, 0);
            assertTrue(solver.solveInto(source, receiver, NORMAL, offsets, speeds, crossings));

            double fastest = 0.0, fastestHeight = 0.0;
            for (double value : speeds) fastest = Math.max(fastest, value);
            for (int i = 0; i <= count; i++) {
                if (speeds[i] == fastest) fastestHeight += heights[i];
            }

            double lower = 0.0, upper = lateral / fastestHeight;
            for (int iteration = 0; iteration < 128; iteration++) {
                double tangent = lower + (upper - lower) * 0.5;
                double horizontal = 0.0;
                for (int i = 0; i <= count; i++) horizontal += referenceHorizontal(heights[i], speeds[i] / fastest, tangent);
                if (horizontal < lateral) lower = tangent;
                else upper = tangent;
            }

            double tangent = lower + (upper - lower) * 0.5;
            double horizontal = 0.0, distance = 0.0, delay = 0.0;
            for (int i = 0; i <= count; i++) {
                double segmentHorizontal = referenceHorizontal(heights[i], speeds[i] / fastest, tangent);
                double length = Math.hypot(heights[i], segmentHorizontal);
                horizontal += segmentHorizontal;
                distance += length;
                delay += length / speeds[i];
                if (i < count) assertPoint(p(offsets[i], horizontal, 0), point(crossings, i), Math.max(EPSILON, lateral * 2.0e-13));
            }

            assertEquals(distance, crossings.distance(), Math.max(EPSILON, distance * 2.0e-13));
            assertEquals(delay, crossings.delaySeconds(), Math.max(1.0e-16, delay * 2.0e-13));
            assertMetrics(source, receiver, crossings, speeds);
        }
    }

    @Test
    void extremeScalesAndNearlyEqualMediaRemainFinite() {
        var solver = new WaveParallelPathSolver();
        for (double scale : new double[]{1.0e-155, 1.0, 1.0e150}) {
            var crossings = new WaveParallelPathSolver.Path();
            assertTrue(solver.solveInto(p(0, 0, 0), p(12 * scale, 8 * scale, 0), NORMAL, new double[]{3 * scale, 9 * scale}, new double[]{300, Math.nextDown(300.0), 300}, crossings));

            assertEquals(2.0, point(crossings, 0).y() / scale, 1.0e-10);
            assertEquals(6.0, point(crossings, 1).y() / scale, 1.0e-10);
            assertEquals(Math.hypot(12.0, 8.0), crossings.distance() / scale, 1.0e-10);
            assertEquals(Math.hypot(12.0, 8.0) / 300.0, crossings.delaySeconds() / scale, 1.0e-12);
        }
    }

    @Test
    void reusableOutputInvalidatesOnFailureAndShrinksToNewPath() {
        var solver = new WaveParallelPathSolver();
        var path = new WaveParallelPathSolver.Path();
        var source = p(0, 0, 0);
        var receiver = p(12, 8, 4);
        assertTrue(solver.solveInto(source, receiver, NORMAL, new double[]{3, 9}, new double[]{300, 150, 300}, path));
        assertEquals(2, path.count(), 0.0);
        assertTrue(!solver.solveInto(source, receiver, NORMAL, new double[]{0}, new double[]{300, 150}, path));
        assertEquals(0, path.count(), 0.0);
        assertTrue(Double.isNaN(path.distance()) && Double.isNaN(path.delaySeconds()));
        assertThrows(IndexOutOfBoundsException.class, () -> path.x(0));
        assertTrue(solver.solveInto(source, receiver, NORMAL, new double[]{3}, new double[]{300, 150}, path));
        assertEquals(1, path.count(), 0.0);
        assertThrows(IndexOutOfBoundsException.class, () -> path.y(1));
        assertTrue(solver.solveInto(source, receiver, NORMAL, new double[0], new double[]{300}, path));
        assertEquals(0, path.count(), 0.0);
        assertEquals(source.distanceTo(receiver), path.distance(), EPSILON);
        assertThrows(IllegalArgumentException.class, () -> solver.solveInto(source, receiver, NORMAL, new double[]{3}, new double[]{300, 0}, path));
        assertTrue(Double.isNaN(path.distance()) && Double.isNaN(path.delaySeconds()));
    }

    @Test
    void signedCardinalAxesAndRotatedTwoMediaAgree() {
        var solver = new WaveParallelPathSolver();
        var path = new WaveParallelPathSolver.Path();
        double[] speeds = {300, 150, 300, 150, 300};
        double[] offsets = {2, 4, 6, 8};
        var source = p(0, 0, 0);
        assertTrue(solver.solveInto(source, p(10, 20, 0), NORMAL, offsets, speeds, path));
        double distance = path.distance(), delay = path.delaySeconds();
        var expected = new double[offsets.length];
        for (int i = 0; i < expected.length; i++) expected[i] = path.y(i);

        for (var normal : new WavePathGeometry.Point[]{p(-1, 0, 0), p(0, 1, 0), p(0, -1, 0), p(0, 0, 1), p(0, 0, -1), p(0.6, 0.8, 0)}) {
            var tangent = normal.x() == 0.0 && normal.y() == 0.0 ? p(0, 1, 0) : p(-normal.y(), normal.x(), 0);
            var receiver = p(10 * normal.x() + 20 * tangent.x(), 10 * normal.y() + 20 * tangent.y(), 10 * normal.z() + 20 * tangent.z());
            assertTrue(solver.solveInto(source, receiver, normal, offsets, speeds, path));
            assertEquals(distance, path.distance(), EPSILON);
            assertEquals(delay, path.delaySeconds(), EPSILON);
            for (int i = 0; i < offsets.length; i++) assertPoint(p(offsets[i] * normal.x() + expected[i] * tangent.x(), offsets[i] * normal.y() + expected[i] * tangent.y(), offsets[i] * normal.z() + expected[i] * tangent.z()), point(path, i));
        }
    }

    @Test
    void specializedSlabsMatchIndependentReference() {
        Random random = new Random(431);
        var solver = new WaveParallelPathSolver();
        var path = new WaveParallelPathSolver.Path();
        for (int trial = 0; trial < 12000; trial++) {
            boolean reflected = (trial & 1) == 0;
            int count = reflected ? 3 : 2;
            double outer = 1.0 + random.nextDouble() * 3000.0;
            double inner = trial % 7 == 0 ? Math.nextDown(outer) : 1.0 + random.nextDouble() * 3000.0;
            double[] speeds = reflected ? new double[]{outer, inner, inner, outer} : new double[]{outer, inner, outer};
            double[] heights = new double[count + 1], offsets = new double[count];
            double x = 0.0, sign = trial % 3 == 0 ? -1.0 : 1.0;
            for (int i = 0; i <= count; i++) {
                heights[i] = 0.01 + random.nextDouble() * 20.0;
                if (reflected && i == 2) sign = -sign;
                x += sign * heights[i];
                if (i < count) offsets[i] = x;
            }

            double lateral = trial % 5 == 0 ? 100_000.0 : random.nextDouble() * 256.0;
            var source = p(0, 0, 0);
            var receiver = p(x, lateral, 0);
            assertTrue(solver.solveInto(source, receiver, NORMAL, offsets, speeds, path));
            double fastest = Math.max(outer, inner), fastestHeight = 0.0;
            for (int i = 0; i <= count; i++) {
                if (speeds[i] == fastest) fastestHeight += heights[i];
            }

            double lower = 0.0, upper = lateral / fastestHeight;
            for (int iteration = 0; iteration < 128; iteration++) {
                double tangent = lower + (upper - lower) * 0.5;
                double horizontal = 0.0;
                for (int i = 0; i <= count; i++) horizontal += referenceHorizontal(heights[i], speeds[i] / fastest, tangent);
                if (horizontal < lateral) lower = tangent;
                else upper = tangent;
            }

            double tangent = lower + (upper - lower) * 0.5;
            double horizontal = 0.0, distance = 0.0, delay = 0.0;
            for (int i = 0; i <= count; i++) {
                double segmentHorizontal = referenceHorizontal(heights[i], speeds[i] / fastest, tangent);
                double length = Math.hypot(heights[i], segmentHorizontal);
                horizontal += segmentHorizontal;
                distance += length;
                delay += length / speeds[i];
                if (i < count) assertPoint(p(offsets[i], horizontal, 0), point(path, i), Math.max(EPSILON, lateral * 2.0e-13));
            }

            assertEquals(distance, path.distance(), Math.max(EPSILON, distance * 2.0e-13));
            assertEquals(delay, path.delaySeconds(), Math.max(1.0e-16, delay * 2.0e-13));
            assertMetrics(source, receiver, path, speeds);
        }
    }

    @Test
    void specializedSlabsRejectInvalidTransitions() {
        var solver = new WaveParallelPathSolver();
        var path = new WaveParallelPathSolver.Path();
        var source = p(0, 0, 0);
        var receiver = p(10, 20, 0);
        assertTrue(!solver.solveInto(source, receiver, NORMAL, new double[]{3, 2}, new double[]{300, 150, 300}, path));
        assertTrue(!solver.solveInto(source, receiver, NORMAL, new double[]{3, 8, 3}, new double[]{300, 150, 150, 300}, path));
        assertTrue(!solver.solveInto(source, receiver, NORMAL, new double[]{3, 3}, new double[]{300, 150, 300}, path));
        assertTrue(Double.isNaN(path.distance()) && Double.isNaN(path.delaySeconds()));
    }

    @Test
    void preparedMediaAndChainsMatchOneOffSolves() {
        Random random = new Random(943);
        var solver = new WaveParallelPathSolver();
        var expected = new WaveParallelPathSolver.Path();
        var prepared = new WaveParallelPathSolver.Path();
        var chainPath = new WaveParallelPathSolver.Path();
        var source = p(0, 0, 0);
        for (int trial = 0; trial < 6000; trial++) {
            int count = 1 + random.nextInt(16);
            double[] speeds = new double[count + 1], offsets = new double[count];
            double x = 0.0;
            for (int i = 0; i <= count; i++) {
                x += 0.01 + random.nextDouble() * 30.0;
                if (i < count) offsets[i] = x;
                speeds[i] = trial % 4 == 0 ? 300.0 : trial % 4 == 1 ? 300.0 / (1 + i % 2) : trial % 4 == 2 ? 300.0 / (1 + i % 4) : 1.0 + random.nextDouble() * 3000.0;
            }

            var media = WaveParallelPathSolver.prepareMedia(speeds);
            var chain = WaveParallelPathSolver.prepareChain(x, offsets, media);
            for (int step = 0; step < 2; step++) {
                var receiver = p(x + step * 0.25, trial % 9 == 0 ? 0.0 : random.nextDouble() * (trial % 5 == 0 ? 100000.0 : 256.0), trial % 9 == 0 ? 0.0 : random.nextDouble() * 256.0);
                assertTrue(solver.solveInto(source, receiver, NORMAL, offsets, speeds, expected));
                assertTrue(solver.solvePreparedInto(source, receiver, NORMAL, offsets, media, prepared));
                assertTrue(solver.solvePreparedChainInto(source, receiver, NORMAL, chain, chainPath));
                assertPathMatches(expected, prepared);
                assertPathMatches(expected, chainPath);
                assertMetrics(source, receiver, chainPath, speeds);
            }
        }
    }

    @Test
    void preparedChainsPreserveInputsAndRejectInvalidGeometry() {
        var solver = new WaveParallelPathSolver();
        var path = new WaveParallelPathSolver.Path();
        var expected = new WaveParallelPathSolver.Path();
        var source = p(0, 0, 0);
        var receiver = p(1, 12, 0);
        double[] speeds = {300, 150, 150, 300}, offsets = {3, 8, 3};
        var media = WaveParallelPathSolver.prepareMedia(speeds);
        var chain = WaveParallelPathSolver.prepareChain(1, offsets, media);
        assertTrue(solver.solveInto(source, receiver, NORMAL, offsets, speeds, expected));
        speeds[0] = Double.NaN;
        offsets[0] = Double.NaN;
        assertTrue(solver.solvePreparedChainInto(source, receiver, NORMAL, chain, path));
        assertPathMatches(expected, path);
        assertTrue(!solver.solvePreparedChainInto(source, p(10, 12, 0), NORMAL, chain, path));
        assertEquals(0, path.count(), 0);
        assertTrue(Double.isNaN(path.distance()) && Double.isNaN(path.delaySeconds()));
        assertThrows(IllegalArgumentException.class, () -> WaveParallelPathSolver.prepareMedia(speeds));
        assertThrows(IllegalArgumentException.class, () -> WaveParallelPathSolver.prepareChain(1, offsets, media));
        assertThrows(IllegalArgumentException.class, () -> WaveParallelPathSolver.prepareChain(10, new double[]{3, 8, 3}, media));
    }

    @Test
    void preparedChainsHandleRotatedPlanesAndExtremeSpeeds() {
        var solver = new WaveParallelPathSolver();
        var path = new WaveParallelPathSolver.Path();
        var expected = new WaveParallelPathSolver.Path();
        var source = p(0, 0, 0);
        var normal = p(0.6, 0.8, 0);
        var receiver = p(6, 8, 25);
        double[] offsets = {2, 5, 8};
        for (double factor : new double[]{1.0, 1.0e-250, 1.0e250}) {
            double[] speeds = {300 * factor, 150 * factor, 100 * factor, 300 * factor};
            var media = WaveParallelPathSolver.prepareMedia(speeds);
            var chain = WaveParallelPathSolver.prepareChain(10, offsets, media);
            assertTrue(solver.solveInto(source, receiver, normal, offsets, speeds, expected));
            assertTrue(solver.solvePreparedChainInto(source, receiver, normal, chain, path));
            assertPathMatches(expected, path);
        }
    }

    @Test
    void coherentPathsMatchColdSolvesDuringMotion() {
        Random random = new Random(571);
        var solver = new WaveParallelPathSolver();
        var expected = new WaveParallelPathSolver.Path();
        var actual = new WaveParallelPathSolver.Path();
        var warmStart = new WaveParallelPathSolver.WarmStart();
        var source = p(0, 0, 0);
        var coldStart = new WaveParallelPathSolver.WarmStart();
        long coldIterations = 0, warmIterations = 0;
        for (int trial = 0; trial < 1500; trial++) {
            int count = 2 + random.nextInt(12);
            double[] offsets = new double[count], speeds = new double[count + 1];
            double x = 0.0;
            for (int i = 0; i <= count; i++) {
                x += 1.0 + random.nextDouble() * 20.0;
                if (i < count) offsets[i] = x;
                speeds[i] = trial % 2 == 0 ? 300.0 / (1 + i % 4) : 100.0 + random.nextDouble() * 2900.0;
            }

            var chain = WaveParallelPathSolver.prepareChain(x, offsets, WaveParallelPathSolver.prepareMedia(speeds));
            double y = 5.0 + random.nextDouble() * 250.0;
            double z = random.nextDouble() * 50.0;
            for (int frame = 0; frame < 8; frame++) {
                var receiver = p(x, y + frame * 0.05, z - frame * 0.02);
                assertTrue(solver.solvePreparedChainInto(source, receiver, NORMAL, chain, expected));
                coldStart.reset();
                assertTrue(solver.solveCoherentInto(source, receiver, NORMAL, chain, coldStart, actual));
                coldIterations += coldStart.iterations();
                assertTrue(solver.solveCoherentInto(source, receiver, NORMAL, chain, warmStart, actual));
                warmIterations += warmStart.iterations();
                assertPathMatches(expected, actual);
                assertMetrics(source, receiver, actual, speeds);
            }
        }

        assertTrue(warmIterations < coldIterations);
    }

    @Test
    void coherentPathsHandleChangedGeometryAndInvalidation() {
        var solver = new WaveParallelPathSolver();
        var expected = new WaveParallelPathSolver.Path();
        var actual = new WaveParallelPathSolver.Path();
        var warmStart = new WaveParallelPathSolver.WarmStart();
        var source = p(0, 0, 0);
        double[] offsets = {3, 8, 3}, speeds = {300, 150, 150, 300};
        var chain = WaveParallelPathSolver.prepareChain(1, offsets, WaveParallelPathSolver.prepareMedia(speeds));
        for (var receiver : new WavePathGeometry.Point[]{p(1, 20, 0), p(1, 20, 0), p(2, 21, 0), p(1, 0, 0), p(1, 1.0e5, 0), p(1, 0.01, 0), p(1, 20, 0)}) {
            assertTrue(solver.solvePreparedChainInto(source, receiver, NORMAL, chain, expected));
            assertTrue(solver.solveCoherentInto(source, receiver, NORMAL, chain, warmStart, actual));
            assertPathMatches(expected, actual);
        }

        assertTrue(!solver.solveCoherentInto(source, p(10, 20, 0), NORMAL, chain, warmStart, actual));
        assertTrue(actual.count() == 0 && Double.isNaN(actual.distance()));
        assertTrue(solver.solvePreparedChainInto(source, p(1, 20, 0), NORMAL, chain, expected));
        var coldStart = new WaveParallelPathSolver.WarmStart();
        assertTrue(solver.solveCoherentInto(source, p(1, 20, 0), NORMAL, chain, coldStart, actual));
        int coldIterations = coldStart.iterations();
        assertTrue(solver.solveCoherentInto(source, p(1, 20, 0), NORMAL, chain, warmStart, actual));
        assertEquals(coldIterations, warmStart.iterations(), 0);
        assertPathMatches(expected, actual);
        assertTrue(solver.solveCoherentInto(source, p(1, 20, 0), NORMAL, chain, warmStart, actual));
        assertEquals(1, warmStart.iterations(), 0);
        var changed = WaveParallelPathSolver.prepareChain(1, offsets, WaveParallelPathSolver.prepareMedia(new double[]{300, 80, 80, 300}));
        assertTrue(solver.solvePreparedChainInto(source, p(1, 20, 0), NORMAL, changed, expected));
        assertTrue(solver.solveCoherentInto(source, p(1, 20, 0), NORMAL, changed, warmStart, actual));
        assertPathMatches(expected, actual);
        warmStart.reset();
    }

    private static void assertPathMatches(WaveParallelPathSolver.Path expected, WaveParallelPathSolver.Path actual) {
        assertEquals(expected.count(), actual.count(), 0);
        double tolerance = Math.max(EPSILON, expected.distance() * 3.0e-13);
        for (int i = 0; i < expected.count(); i++) assertPoint(point(expected, i), point(actual, i), tolerance);
        assertEquals(expected.distance(), actual.distance(), tolerance);
        assertEquals(expected.delaySeconds(), actual.delaySeconds(), Math.max(Double.MIN_VALUE, Math.abs(expected.delaySeconds()) * 3.0e-13));
    }

    private static WavePathGeometry.Point point(WaveParallelPathSolver.Path path, int index) {
        return p(path.x(index), path.y(index), path.z(index));
    }

    private static double referenceHorizontal(double height, double ratio, double tangent) {
        return height * ratio * (tangent / Math.hypot(1.0, Math.sqrt((1.0 - ratio) * (1.0 + ratio)) * tangent));
    }

    private static void assertRefraction(WavePathGeometry.Point from, WavePathGeometry.Point crossing, WavePathGeometry.Point to, WavePathGeometry.Point normal, double before, double after) {
        var incident = p(crossing.x() - from.x(), crossing.y() - from.y(), crossing.z() - from.z());
        var refracted = WavePathGeometry.refractedDirection(incident, normal, before, after);
        double distance = crossing.distanceTo(to);
        assertNotNull(refracted);
        assertPoint(p((to.x() - crossing.x()) / distance, (to.y() - crossing.y()) / distance, (to.z() - crossing.z()) / distance), refracted, 1.0e-7);
    }

    private static void assertMetrics(WavePathGeometry.Point source, WavePathGeometry.Point receiver, WaveParallelPathSolver.Path crossings, double[] speeds) {
        double distance = 0.0, delay = 0.0;
        for (int i = 0; i <= crossings.count(); i++) {
            double length = (i == 0 ? source : point(crossings, i - 1)).distanceTo(i == crossings.count() ? receiver : point(crossings, i));
            distance += length;
            delay += length / speeds[i];
        }

        assertEquals(distance, crossings.distance(), Math.max(EPSILON, distance * 1.0e-12));
        assertEquals(delay, crossings.delaySeconds(), Math.max(EPSILON, delay * 1.0e-12));
    }

    private static void assertPoint(WavePathGeometry.Point expected, WavePathGeometry.Point actual) {
        assertPoint(expected, actual, EPSILON);
    }

    private static void assertPoint(WavePathGeometry.Point expected, WavePathGeometry.Point actual, double tolerance) {
        assertNotNull(expected);
        assertNotNull(actual);
        assertEquals(expected.x(), actual.x(), tolerance);
        assertEquals(expected.y(), actual.y(), tolerance);
        assertEquals(expected.z(), actual.z(), tolerance);
    }
    @Test
    void cardinalSlabKernelMatchesGeneralSolverInBothDirections() {
        var random = new Random(711359);
        var solver = new WaveParallelPathSolver();
        var expected = new WaveParallelPathSolver.Path();
        var actual = new WaveParallelPathSolver.Path();
        double[] offsets = new double[2], speeds = new double[3];
        for (int axis : new int[]{1, 2, 4}) for (int i = 0; i < 4000; i++) {
            double sign = i % 2 == 0 ? 1.0 : -1.0;
            double normal = sign * (1.0 + random.nextDouble() * 20.0);
            double a = i % 11 == 0 ? 0.0 : random.nextDouble() * 50.0, b = i % 11 == 0 ? 0.0 : random.nextDouble() * 50.0;
            var source = p(-12, 4, 7);
            var end = p(source.x() + (axis == 1 ? normal : a), source.y() + (axis == 2 ? normal : axis == 1 ? a : b), source.z() + (axis == 4 ? normal : b));
            offsets[0] = normal * (0.05 + random.nextDouble() * 0.4);
            offsets[1] = normal * (0.55 + random.nextDouble() * 0.4);
            speeds[0] = speeds[2] = i % 3 == 0 ? 299792458 : 343;
            speeds[1] = speeds[0] * (0.1 + random.nextDouble() * 3.0);
            assertTrue(solver.solveInto(source, end, WaveInterfaceNormals.cardinal(axis), offsets, speeds, expected));
            assertTrue(solver.solveCardinalSlabInto(source.x(), source.y(), source.z(), end.x(), end.y(), end.z(), axis, offsets, speeds, actual));
            assertEquals(expected.distance(), actual.distance(), EPSILON);
            assertEquals(expected.delaySeconds(), actual.delaySeconds(), EPSILON);
            assertEquals(expected.count(), actual.count());
            for (int j = 0; j < expected.count(); j++) assertPoint(point(expected, j), point(actual, j));
        }
        assertFalse(solver.solveCardinalSlabInto(0, 0, 0, 10, 1, 0, 1, new double[]{4, 2}, new double[]{300, 150, 300}, actual));
        assertEquals(0, actual.count());
        assertTrue(Double.isNaN(actual.distance()));
    }

    @Test
    void scalarSlabKernelHandlesExtremeGeometryAndAlternatingMaterialCoefficients() {
        var solver = new WaveParallelPathSolver();
        var expected = new WaveParallelPathSolver.Path();
        var actual = new WaveParallelPathSolver.Path();
        var source = p(0, 0, 0);
        double[] speeds = new double[3], offsets = new double[2];
        for (double scale : new double[]{1.0, 1.0e-110, 1.0e110, 1.0}) for (double contrast : new double[]{0.2, 2.0, 0.999999999999, 1.0}) for (double lateral : new double[]{0.0, 0.0001, 0.3, 10.0, 10000.0}) {
            speeds[0] = speeds[2] = 300.0;
            speeds[1] = speeds[0] * contrast;
            offsets[0] = 2.0 * scale;
            offsets[1] = 6.0 * scale;
            var receiver = p(10.0 * scale, lateral * scale, 0.0);
            assertTrue(solver.solveInto(source, receiver, NORMAL, offsets, speeds, expected));
            assertTrue(solver.solveCardinalSlabInto(0, 0, 0, receiver.x(), receiver.y(), receiver.z(), 1, offsets[0], offsets[1], speeds[0], speeds[1], actual));
            assertEquals(expected.distance(), actual.distance(), Math.abs(expected.distance()) * 1.0e-11);
            assertEquals(expected.delaySeconds(), actual.delaySeconds(), Math.abs(expected.delaySeconds()) * 1.0e-11);
            assertEquals(2, actual.count());
            for (int j = 0; j < 2; j++) assertPoint(point(expected, j), point(actual, j), Math.abs(expected.distance()) * 1.0e-11);
        }
        assertFalse(solver.solveCardinalSlabInto(0, 0, 0, 10, 1, 0, 1, 2, 6, Double.NaN, 150, actual));
        assertEquals(0, actual.count());
        assertTrue(Double.isNaN(actual.distance()));
        assertTrue(solver.solveCardinalSlabInto(0, 0, 0, 10, 1, 0, 1, 2, 6, 300, 150, actual));
        assertEquals(2, actual.count());
    }

}