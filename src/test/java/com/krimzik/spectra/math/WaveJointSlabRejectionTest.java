package com.krimzik.spectra.math;

import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

class WaveJointSlabRejectionTest {
    private static final double SPEED = 299792458.0;

    private static void configure(WaveMixedPathSolver solver, double thickness, double first, double second, double ratio, double angle, boolean reverse) {
        solver.beginReconfiguration(4);
        solver.setInterfaceIfChanged(0, 0, 0, reverse ? thickness : 0, 0, 0, 1, false);
        solver.setInterfaceIfChanged(1, reverse ? second : first, 0, 0, reverse ? Math.cos(angle) : 1, 0, reverse ? Math.sin(angle) : 0, true);
        solver.setInterfaceIfChanged(2, reverse ? first : second, 0, 0, reverse ? 1 : Math.cos(angle), 0, reverse ? 0 : Math.sin(angle), true);
        solver.setInterfaceIfChanged(3, 0, 0, reverse ? 0 : thickness, 0, 0, 1, false);
        solver.setSpeedIfChanged(0, SPEED);
        for (int i = 1; i <= 3; i++) solver.setSpeedIfChanged(i, SPEED * ratio);
        solver.setSpeedIfChanged(4, SPEED);
    }

    @Test
    void rejectsImpossibleTwoPillarTopologyWithoutChangingTheGeneralSolver() {
        var solver = new WaveMixedPathSolver();
        var path = new WaveParallelPathSolver.Path();
        for (boolean reverse : new boolean[]{false, true}) {
            configure(solver, 4, 8, 4, 0.5, 0, reverse);
            assertTrue(solver.impossibleCardinalReflectionRun());
            var from = new WavePathGeometry.Point(4.094644563689299, 6.523695779665629, -0.916528049132781);
            var to = new WavePathGeometry.Point(13.105680978420306, 6.435826160909269, 7.822829625150467);
            assertFalse(solver.solveInto(reverse ? to : from, reverse ? from : to, path));
            assertEquals(0, path.count());
        }
    }

    @Test
    void acceptsKnownValidInternalReflectionGeometry() {
        var solver = new WaveMixedPathSolver();
        var path = new WaveParallelPathSolver.Path();
        var random = new Random(219);
        for (int i = 0; i < 512; i++) {
            double thickness = 4 + random.nextDouble() * 12, ratio = 0.15 + random.nextDouble() * 0.8;
            double sine = ratio * (0.1 + 0.8 * random.nextDouble());
            double slope = sine / Math.sqrt(1 - sine * sine), outside = sine / ratio / Math.sqrt(1 - sine * sine / (ratio * ratio));
            double total = thickness * slope, first = total * 0.2, second = first - total * 0.3;
            double end = second + total - first - (first - second);
            var from = new WavePathGeometry.Point(-2 * outside, 0, -2);
            var to = new WavePathGeometry.Point(end + 2 * outside, 0, thickness + 2);
            for (boolean reverse : new boolean[]{false, true}) {
                configure(solver, thickness, first, second, ratio, 0, reverse);
                assertFalse(solver.impossibleCardinalReflectionRun());
                assertTrue(solver.solveInto(reverse ? to : from, reverse ? from : to, path));
                assertEquals(4, path.count());
                assertEquals(thickness / Math.sqrt(1 - sine * sine) + 4 / Math.sqrt(1 - sine * sine / (ratio * ratio)), path.distance(), 1e-9);
            }
        }
    }

    @Test
    void rejectsAdditionalSpeedContrastsAndPreservesCriticalBoundary() {
        var solver = new WaveMixedPathSolver();
        var path = new WaveParallelPathSolver.Path();
        var random = new Random(719);
        for (int i = 0; i < 512; i++) {
            double thickness = 2 + random.nextDouble() * 8, ratio = 0.1 + random.nextDouble() * 0.8;
            double limit = thickness * ratio / Math.sqrt(1 - ratio * ratio);
            double separation = limit * (1.05 + random.nextDouble());
            for (boolean reverse : new boolean[]{false, true}) {
                configure(solver, thickness, separation, 0, ratio, 0, reverse);
                assertTrue(solver.impossibleCardinalReflectionRun());
                var from = new WavePathGeometry.Point(-1, 0.25, -2);
                var to = new WavePathGeometry.Point(separation + 1, 0.5, thickness + 2);
                assertFalse(solver.solveInto(reverse ? to : from, reverse ? from : to, path));
                configure(solver, thickness, limit, 0, ratio, 0, reverse);
                assertFalse(solver.impossibleCardinalReflectionRun());
                configure(solver, thickness, limit * (1 - 1.0e-10), 0, ratio, 0, reverse);
                assertFalse(solver.impossibleCardinalReflectionRun());
            }
        }
    }

    private static void configureThree(WaveMixedPathSolver solver, double thickness, double first, double second, double third, double ratio, boolean reverse) {
        solver.beginReconfiguration(5);
        solver.setInterfaceIfChanged(0, 0, 0, reverse ? thickness : 0, 0, 0, 1, false);
        solver.setInterfaceIfChanged(1, reverse ? third : first, 0, 0, 1, 0, 0, true);
        solver.setInterfaceIfChanged(2, second, 0, 0, 1, 0, 0, true);
        solver.setInterfaceIfChanged(3, reverse ? first : third, 0, 0, 1, 0, 0, true);
        solver.setInterfaceIfChanged(4, 0, 0, reverse ? 0 : thickness, 0, 0, 1, false);
        solver.setSpeedIfChanged(0, SPEED);
        for (int i = 1; i <= 4; i++) solver.setSpeedIfChanged(i, SPEED * ratio);
        solver.setSpeedIfChanged(5, SPEED);
    }

    @Test
    void threeReflectionsUseTotalRequiredLateralTravel() {
        var solver = new WaveMixedPathSolver();
        var path = new WaveParallelPathSolver.Path();
        var random = new Random(722);
        for (int i = 0; i < 256; i++) {
            double thickness = 4 + random.nextDouble() * 8, ratio = 0.2 + random.nextDouble() * 0.6;
            double sine = ratio * (0.2 + 0.5 * random.nextDouble());
            double total = thickness * sine / Math.sqrt(1 - sine * sine);
            double outside = sine / ratio / Math.sqrt(1 - sine * sine / (ratio * ratio));
            double first = total * 0.2, second = first - total * 0.3, third = second + total * 0.25, end = third - total * 0.25;
            var from = new WavePathGeometry.Point(-2 * outside, 0, -2);
            var to = new WavePathGeometry.Point(end - 2 * outside, 0, thickness + 2);
            double limit = thickness * ratio / Math.sqrt(1 - ratio * ratio);
            for (boolean reverse : new boolean[]{false, true}) {
                configureThree(solver, thickness, first, second, third, ratio, reverse);
                assertFalse(solver.impossibleCardinalReflectionRun());
                assertTrue(solver.solveInto(reverse ? to : from, reverse ? from : to, path));
                assertEquals(5, path.count());
                assertEquals(thickness / Math.sqrt(1 - sine * sine) + 4 / Math.sqrt(1 - sine * sine / (ratio * ratio)), path.distance(), 1e-9);
                configureThree(solver, thickness, limit * 0.6, 0, limit * 0.6, ratio, reverse);
                assertTrue(solver.impossibleCardinalReflectionRun());
                assertFalse(solver.solveInto(reverse ? to : from, reverse ? from : to, path));
            }
        }
    }

    @Test
    void proofFallsBackForOtherTopologiesAndContrasts() {
        var solver = new WaveMixedPathSolver();
        configure(solver, 4, 8, 4, 0.8, 0, false);
        assertFalse(solver.impossibleCardinalReflectionRun());
        configure(solver, 4, 8, 4, 0.5, 0.01, false);
        assertFalse(solver.impossibleCardinalReflectionRun());
        configure(solver, 4, 8, 6, 0.5, 0, false);
        assertFalse(solver.impossibleCardinalReflectionRun());
        solver.begin(4);
        assertFalse(solver.impossibleCardinalReflectionRun());
        solver.begin(2);
        assertFalse(solver.impossibleCardinalReflectionRun());
    }

    private static WavePathSolver.Surface slabFace(double x, boolean reverse, double angle) {
        double direction = reverse ? -1.0 : 1.0;
        return new WavePathSolver.Surface(new WavePathGeometry.Point(x, 0.0, 0.0), new WavePathGeometry.Point(direction * Math.cos(angle), 0.0, direction * Math.sin(angle)), new WavePathGeometry.Point(0.0, 1.0, 0.0), new WavePathGeometry.Point(-Math.sin(angle), 0.0, Math.cos(angle)), 64.0, 64.0, 0.5);
    }

    private static int preparedSlab(double thickness, double first, double second, double ratio, int reflections, boolean reverse, double angle) {
        var entry = new WaveRefractionChain();
        var exit = new WaveRefractionChain();
        double a = reverse ? thickness : 0.0, b = reverse ? 0.0 : thickness, speed = SPEED * ratio;
        assertTrue(entry.setCardinal(0.0, 0.0, a - 1.0, 0.0, 0.0, a + 1.0, 4, new double[]{0.5}, new double[]{SPEED, speed}, 1));
        assertTrue(exit.setCardinal(0.0, 0.0, b - 1.0, 0.0, 0.0, b + 1.0, 4, new double[]{0.5}, new double[]{speed, SPEED}, 1));
        var surfaces = WavePathSolver.prepareSurfaces(List.of(slabFace(first, false, 0.0), slabFace(second, true, angle)));
        int p = surfaces.jointPlaneIndex(0, first, 0.0, 0.0, false), q = surfaces.jointPlaneIndex(1, second, 0.0, 0.0, false);
        assertTrue(p >= 0 && q >= 0);
        int[] planes = reflections == 2 ? reverse ? new int[]{q, p} : new int[]{p, q} : new int[]{p, q, p};
        double[] start = new double[reflections + 1], end = new double[reflections + 1];
        Arrays.fill(start, speed);
        Arrays.fill(end, speed);
        start[0] = end[reflections] = SPEED;
        return WaveMixedPathSolver.parallelSlabReflectionRejection(entry, exit, surfaces, planes, reflections, start, end);
    }

    @Test
    void earlyPreparedSlabProofMatchesConfiguredSolver() {
        var solver = new WaveMixedPathSolver();
        var random = new Random(1572);
        for (int i = 0; i < 256; i++) {
            double thickness = 4 + random.nextInt(12), ratio = 0.1 + random.nextDouble() * 0.8;
            double limit = thickness * ratio / Math.sqrt(1.0 - ratio * ratio);
            for (int reflections = 2; reflections <= 3; reflections++) for (boolean reverse : new boolean[]{false, true}) {
                double separation = limit / (reflections - 1) * (0.2 + random.nextDouble() * 2.0);
                if (reflections == 2) configure(solver, thickness, separation, 0.0, ratio, 0.0, reverse);
                else configureThree(solver, thickness, separation, 0.0, separation, ratio, reverse);
                int proof = preparedSlab(thickness, separation, 0.0, ratio, reflections, reverse, 0.0);
                assertTrue(proof != 0);
                assertEquals(solver.impossibleCardinalReflectionRun() ? -1 : 1, proof);
            }
        }
        assertEquals(0, preparedSlab(4.0, 8.0, 4.0, 0.5, 2, false, 0.01));
        assertEquals(0, preparedSlab(4.25, 8.0, 4.0, 0.5, 2, false, 0.0));
        assertEquals(1, preparedSlab(4.0, 4.0 / Math.sqrt(3.0), 0.0, 0.5, 2, false, 0.0));
    }

    @Test
    void embeddedReflectionRunRejectsAdditionalRefractionsBeforeIteration() {
        var solver = new WaveMixedPathSolver();
        var path = new WaveParallelPathSolver.Path();
        double[][] planes = {{0, 0, -439, 0, 0, 1}, {304, 0, 0, 1, 0, 0}, {307, 0, 0, 1, 0, 0}, {0, 0, -434, 0, 0, 1}, {0, 0, -435, 0, 0, 1}, {308, 0, 0, 1, 0, 0}};
        double[] speeds = {SPEED, SPEED * 0.5, SPEED, SPEED * 0.5, SPEED * 0.5, SPEED * 0.5, SPEED};
        for (boolean reverse : new boolean[]{false, true}) {
            solver.beginReconfiguration(6);
            for (int i = 0; i < 6; i++) {
                int j = reverse ? 5 - i : i;
                var p = planes[j];
                solver.setInterfaceIfChanged(i, p[0], p[1], p[2], p[3], p[4], p[5], j == 3 || j == 4);
                solver.setSpeedIfChanged(i, speeds[reverse ? 6 - i : i]);
            }
            solver.setSpeedIfChanged(6, speeds[reverse ? 0 : 6]);
            assertTrue(solver.impossibleCardinalReflectionRun());
            for (int i = 0; i < 128; i++) {
                var from = new WavePathGeometry.Point(299.54732228184463 + i * 0.001, 103.51184788983281, -442.7082640245664);
                var to = new WavePathGeometry.Point(312.2989326260776, 103.48402119065712 + i * 0.001, -429.9830801746819);
                assertFalse(solver.solveInto(reverse ? to : from, reverse ? from : to, path));
                assertEquals(0, solver.iterations());
                assertEquals(0, path.count());
            }
        }
    }

    @Test
    void embeddedValidSlabPathsRetainTheirStationarySolutions() {
        var solver = new WaveMixedPathSolver();
        var path = new WaveParallelPathSolver.Path();
        var random = new Random(1683);
        for (int i = 0; i < 128; i++) {
            double thickness = 4.0 + random.nextDouble() * 8.0, ratio = 0.3 + random.nextDouble() * 0.6;
            double sine = ratio * (0.2 + 0.5 * random.nextDouble());
            double total = thickness * sine / Math.sqrt(1.0 - sine * sine);
            double first = total * 0.2, second = first - total * 0.3, end = second + total * 0.5;
            double airSlope = sine / ratio / Math.sqrt(1.0 - sine * sine / (ratio * ratio));
            double layerRatio = 0.8, layerSine = sine / ratio * layerRatio, layerSlope = layerSine / Math.sqrt(1.0 - layerSine * layerSine);
            double[][] planes = {{0, 0, -3, 0, 0, 1}, {0, 0, -2, 0, 0, 1}, {0, 0, 0, 0, 0, 1}, {first, 0, 0, 1, 0, 0}, {second, 0, 0, 1, 0, 0}, {0, 0, thickness, 0, 0, 1}};
            double[] speeds = {SPEED, SPEED * layerRatio, SPEED, SPEED * ratio, SPEED * ratio, SPEED * ratio, SPEED};
            var from = new WavePathGeometry.Point(-3.0 * airSlope - layerSlope, 0, -4);
            var to = new WavePathGeometry.Point(end + 2.0 * airSlope, 0, thickness + 2.0);
            double distance = 5.0 / Math.sqrt(1.0 - sine * sine / (ratio * ratio)) + 1.0 / Math.sqrt(1.0 - layerSine * layerSine) + thickness / Math.sqrt(1.0 - sine * sine);
            for (boolean reverse : new boolean[]{false, true}) {
                solver.beginReconfiguration(6);
                for (int j = 0; j < 6; j++) {
                    int k = reverse ? 5 - j : j;
                    var p = planes[k];
                    solver.setInterfaceIfChanged(j, p[0], p[1], p[2], p[3], p[4], p[5], k == 3 || k == 4);
                    solver.setSpeedIfChanged(j, speeds[reverse ? 6 - j : j]);
                }
                solver.setSpeedIfChanged(6, speeds[reverse ? 0 : 6]);
                assertFalse(solver.impossibleCardinalReflectionRun());
                assertTrue(solver.solveInto(reverse ? to : from, reverse ? from : to, path));
                assertEquals(6, path.count());
                assertEquals(distance, path.distance(), 1e-8);
            }
        }
    }

    @Test
    void perpendicularRefractionBoundsPreserveCriticalAndValidDirections() {
        var solver = new WaveMixedPathSolver();
        var path = new WaveParallelPathSolver.Path();
        for (double ratio : new double[]{0.5, Math.sqrt(0.5), 0.8}) {
            for (boolean reverse : new boolean[]{false, true}) {
                solver.beginReconfiguration(3);
                solver.setInterfaceIfChanged(0, 0, 0, reverse ? 2 : 0, reverse ? 0 : 1, 0, reverse ? 1 : 0, false);
                solver.setInterfaceIfChanged(1, 1, 0, 0, 1, 0, 0, true);
                solver.setInterfaceIfChanged(2, 0, 0, reverse ? 0 : 2, reverse ? 1 : 0, 0, reverse ? 0 : 1, false);
                solver.setSpeedIfChanged(0, SPEED);
                solver.setSpeedIfChanged(1, SPEED * ratio);
                solver.setSpeedIfChanged(2, SPEED * ratio);
                solver.setSpeedIfChanged(3, SPEED);
                assertEquals(ratio == 0.5, solver.impossibleCardinalReflectionRun());
                if (ratio == 0.8) {
                    double tangent = Math.sqrt(0.5) / ratio, normal = Math.sqrt(1.0 - tangent * tangent);
                    var from = new WavePathGeometry.Point(-normal, 0, -tangent);
                    var to = new WavePathGeometry.Point(-tangent, 0, 2.0 + normal);
                    assertTrue(solver.solveInto(reverse ? to : from, reverse ? from : to, path));
                    assertEquals(3, path.count());
                    assertEquals(2.0 + 2.0 * Math.sqrt(2.0), path.distance(), 1e-9);
                }
            }
        }
    }

    @Test
    void combinesRequiredTravelAcrossDifferentReflectionAxes() {
        var solver = new WaveMixedPathSolver();
        var path = new WaveParallelPathSolver.Path();
        double thickness = 4.0, ratio = 0.8, tangent = 0.35;
        double normal = Math.sqrt(1.0 - 2.0 * tangent * tangent), total = thickness * tangent / normal;
        double outerTangent = tangent / ratio, outerNormal = Math.sqrt(1.0 - 2.0 * outerTangent * outerTangent);
        double outer = 2.0 * outerTangent / outerNormal;
        var from = new WavePathGeometry.Point(-outer, -outer, -2.0);
        var to = new WavePathGeometry.Point(outer, outer, thickness + 2.0);
        for (boolean impossible : new boolean[]{false, true}) {
            double[][] planes = {{0, 0, 0, 0, 0, 1}, {total * 0.1, 0, 0, 1, 0, 0}, {0, total * 0.3, 0, 0, 1, 0}, {impossible ? total * 0.1 - 2.0 : -total * 0.4, 0, 0, 1, 0, 0}, {0, impossible ? total * 0.3 - 2.0 : -total * 0.2, 0, 0, 1, 0}, {0, 0, thickness, 0, 0, 1}};
            for (boolean reverse : new boolean[]{false, true}) {
                solver.beginReconfiguration(6);
                for (int i = 0; i < 6; i++) {
                    int j = reverse ? 5 - i : i;
                    var p = planes[j];
                    solver.setInterfaceIfChanged(i, p[0], p[1], p[2], p[3], p[4], p[5], j > 0 && j < 5);
                    solver.setSpeedIfChanged(i, i == 0 ? SPEED : SPEED * (impossible ? 0.5 : ratio));
                }
                solver.setSpeedIfChanged(6, SPEED);
                assertEquals(impossible, solver.impossibleCardinalReflectionRun());
                assertEquals(!impossible, solver.solveInto(reverse ? to : from, reverse ? from : to, path));
                if (impossible) assertEquals(0, solver.iterations());
                else assertEquals(thickness / normal + 4.0 / outerNormal, path.distance(), 1e-9);
            }
        }
    }

    @Test
    void rejectsPerpendicularRefractionsOutsideReflectionRuns() {
        var solver = new WaveMixedPathSolver();
        var path = new WaveParallelPathSolver.Path();
        for (boolean reverse : new boolean[]{false, true}) {
            for (double ratio : new double[]{0.5, Math.sqrt(0.5), 0.9}) {
                double[][] planes = {{0, 0, 0, 0, 0, 1}, {2, 0, 0, 1, 0, 0}, {0, 0, 5, 0, 0, 1}};
                double[] speeds = {SPEED, SPEED * ratio, SPEED, SPEED};
                solver.beginReconfiguration(3);
                for (int i = 0; i < 3; i++) {
                    int j = reverse ? 2 - i : i;
                    var p = planes[j];
                    solver.setInterfaceIfChanged(i, p[0], p[1], p[2], p[3], p[4], p[5], j == 2);
                    solver.setSpeedIfChanged(i, speeds[reverse ? 3 - i : i]);
                }
                solver.setSpeedIfChanged(3, speeds[reverse ? 0 : 3]);
                assertEquals(ratio == 0.5, solver.impossibleCardinalReflectionRun());
                if (ratio == 0.5) {
                    var from = new WavePathGeometry.Point(-1, 0, -1);
                    var to = new WavePathGeometry.Point(4, 0, 4);
                    assertFalse(solver.solveInto(reverse ? to : from, reverse ? from : to, path));
                    assertEquals(0, solver.iterations());
                }
            }
        }
    }

    @Test
    void preservesValidPerpendicularRefractionWithExternalReflection() {
        var solver = new WaveMixedPathSolver();
        var path = new WaveParallelPathSolver.Path();
        var random = new Random(91);
        for (int k = 0; k < 128; k++) {
            double ratio = 0.8 + 0.19 * random.nextDouble(), ux = ratio * 0.8, uz = Math.sqrt(1 - ux * ux);
            double z = 2 * uz / ux, vz = uz / ratio, vx = Math.sqrt(1 - vz * vz);
            var from = new WavePathGeometry.Point(-0.8, 0, -0.6);
            var to = new WavePathGeometry.Point(2 + 3.5 * vx, 0, z + 0.5 * vz);
            double[][] planes = {{0, 0, 0, 0, 0, 1}, {2, 0, 0, 1, 0, 0}, {0, 0, z + 2 * vz, 0, 0, 1}};
            double[] speeds = {SPEED, SPEED * ratio, SPEED, SPEED};
            for (boolean reverse : new boolean[]{false, true}) {
                solver.beginReconfiguration(3);
                for (int i = 0; i < 3; i++) {
                    int j = reverse ? 2 - i : i;
                    var p = planes[j];
                    solver.setInterfaceIfChanged(i, p[0], p[1], p[2], p[3], p[4], p[5], j == 2);
                    solver.setSpeedIfChanged(i, speeds[reverse ? 3 - i : i]);
                }
                solver.setSpeedIfChanged(3, speeds[reverse ? 0 : 3]);
                assertFalse(solver.impossibleCardinalReflectionRun());
                assertTrue(solver.solveInto(reverse ? to : from, reverse ? from : to, path));
                assertEquals(4.5 + 2 / ux, path.distance(), 1.0e-8);
            }
        }
    }

    private static WavePathGeometry.Point rotate(double x, double y, double z, double a, double b) {
        double c = Math.cos(a), d = Math.sin(a), e = Math.cos(b), f = Math.sin(b);
        double u = c * x + d * z, v = -d * x + c * z;
        return new WavePathGeometry.Point(u, e * y - f * v, f * y + e * v);
    }

    private static void configureAngular(WaveMixedPathSolver solver, double a, double b, double ratio, boolean turning, boolean mixed, boolean reverse) {
        double[][] planes = {{0, 0, 0, 1, 0, 0}, {1, 0, 0, 1, 0, turning ? -1 : 0}, {0, 0, 2, 0, 0, 1}};
        solver.beginReconfiguration(3);
        for (int i = 0; i < 3; i++) {
            int j = reverse ? 2 - i : i;
            var p = planes[j];
            var point = rotate(p[0], p[1], p[2], a, b);
            var normal = mixed && j == 2 ? new WavePathGeometry.Point(0, 0, 1) : rotate(p[3], p[4], p[5], a, b);
            solver.setInterfaceIfChanged(i, point.x(), point.y(), point.z(), normal.x(), normal.y(), normal.z(), j == 1);
            solver.setSpeedIfChanged(i, i == 0 ? SPEED : SPEED * ratio);
        }
        solver.setSpeedIfChanged(3, SPEED);
    }

    @Test
    void rotatedAndMixedFrameAngularBoundsRejectWithoutIteration() {
        var solver = new WaveMixedPathSolver();
        var path = new WaveParallelPathSolver.Path();
        var random = new Random(781);
        for (int i = 0; i < 512; i++) {
            double a = 0.05 + random.nextDouble() * 0.25, b = 0.05 + random.nextDouble() * 0.25;
            var from = rotate(-1, 0, -1, a, b);
            var to = rotate(-1, 0, 3, a, b);
            for (boolean reverse : new boolean[]{false, true}) for (boolean mixed : new boolean[]{false, true}) {
                configureAngular(solver, a, b, 0.5, false, mixed, reverse);
                assertFalse(solver.solveInto(reverse ? to : from, reverse ? from : to, path));
                assertEquals(0, solver.iterations());
                assertEquals(0, path.count());
            }
        }
    }

    @Test
    void reflectedAngularBoundsPreserveValidTurningPathsAndReciprocity() {
        var solver = new WaveMixedPathSolver();
        var path = new WaveParallelPathSolver.Path();
        var random = new Random(782);
        for (int i = 0; i < 512; i++) {
            double a = random.nextDouble() * Math.PI, b = random.nextDouble() * Math.PI, ratio = 0.1 + random.nextDouble() * 0.8;
            var from = rotate(-1, 0, 0, a, b);
            var to = rotate(1, 0, 3, a, b);
            for (boolean reverse : new boolean[]{false, true}) {
                configureAngular(solver, a, b, ratio, true, false, reverse);
                assertTrue(solver.solveInto(reverse ? to : from, reverse ? from : to, path));
                assertEquals(3, path.count());
                assertEquals(5.0, path.distance(), 1e-9);
                assertEquals((2.0 + 3.0 / ratio) / SPEED, path.delaySeconds(), 1e-18);
            }
        }
    }

}
