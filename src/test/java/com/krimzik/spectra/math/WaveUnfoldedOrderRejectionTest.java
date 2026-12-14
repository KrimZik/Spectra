package com.krimzik.spectra.math;

import org.junit.jupiter.api.Test;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

class WaveUnfoldedOrderRejectionTest {
    private static final double SPEED = 299792458.0;
    private static final WavePathGeometry.Point SOURCE = new WavePathGeometry.Point(299.54732228184463, 103.51184788983281, -442.7082640245664);
    private static final WavePathGeometry.Point RECEIVER = new WavePathGeometry.Point(312.30284048921015, 103.46791308045464, -430.08858518742477);
    private static final double[][] INTERFACES = {
            {0.0, 0.0, -439.0, 0.0, 0.0, 1.0},
            {0.0, 0.0, -435.0, 0.0, 0.0, 1.0},
            {305.26901047779853, 101.94398076132997, -426.74648759902016, 0.9300576576841657, 0.07955251542598957, 0.3586978542902661},
            {306.0549559733116, 97.30829308060665, -426.36230356374296, -0.3516398884408433, -0.0902556454708143, 0.9317742791674162},
            {306.1990681354827, 102.02353327675597, -426.38778974472984, 0.9300576576841657, 0.07955251542598957, 0.3586978542902661}
    };
    private static final double[] SPEEDS = {SPEED, SPEED * 0.5, SPEED, SPEED * 0.5, SPEED * 0.5, SPEED};

    private static void configure(WaveMixedPathSolver solver, double shift, boolean reverse, double translation) {
        solver.beginReconfiguration(5);
        for (int i = 0; i < 5; i++) {
            int j = reverse ? 4 - i : i;
            var p = INTERFACES[j];
            double d = j == 3 ? shift : 0.0;
            solver.setInterfaceIfChanged(i, p[0] + translation + d * p[3], p[1] + d * p[4], p[2] + d * p[5], p[3], p[4], p[5], j == 3);
        }

        for (int i = 0; i < 6; i++) solver.setSpeedIfChanged(i, SPEEDS[reverse ? 5 - i : i]);
    }

    @Test
    void capturedMixedPathRejectsTheReflectionOutsideItsUnfoldedSegment() {
        var solver = new WaveMixedPathSolver();
        var path = new WaveParallelPathSolver.Path();
        for (boolean reverse : new boolean[]{false, true}) {
            configure(solver, 0.0, reverse, 0.0);
            assertFalse(solver.solveCoherentInto(reverse ? RECEIVER : SOURCE, reverse ? SOURCE : RECEIVER, path));
            assertTrue(solver.unfoldedOrderRejected());
            assertTrue(solver.iterations() <= 6);
            assertEquals(0, path.count());
            assertTrue(Double.isNaN(path.delaySeconds()));
        }
    }

    @Test
    void nearbyValidReflectionRemainsReciprocalAndClearsRejectionState() {
        var solver = new WaveMixedPathSolver();
        var path = new WaveParallelPathSolver.Path();
        for (boolean reverse : new boolean[]{false, true}) {
            configure(solver, 0.0, reverse, 0.0);
            assertFalse(solver.solveCoherentInto(reverse ? RECEIVER : SOURCE, reverse ? SOURCE : RECEIVER, path));
            configure(solver, -2.0, reverse, 0.0);
            assertTrue(solver.solveCoherentInto(reverse ? RECEIVER : SOURCE, reverse ? SOURCE : RECEIVER, path));
            assertFalse(solver.unfoldedOrderRejected());
            assertEquals(5, path.count());
            assertEquals(22.918746896940046, path.distance(), 1.0e-10);
            assertEquals(9.369473858229428E-8, path.delaySeconds(), 1.0e-18);
        }
    }

    @Test
    void nearbyEndpointsRemainRejectedWithoutReusingNumericalFailure() {
        var solver = new WaveMixedPathSolver();
        var path = new WaveParallelPathSolver.Path();
        var random = new Random(83123);
        configure(solver, 0.0, false, 0.0);
        for (int i = 0; i < 256; i++) {
            var source = new WavePathGeometry.Point(SOURCE.x() + (random.nextDouble() - 0.5) * 0.2, SOURCE.y() + (random.nextDouble() - 0.5) * 0.2, SOURCE.z() + (random.nextDouble() - 0.5) * 0.2);
            var receiver = new WavePathGeometry.Point(RECEIVER.x() + (random.nextDouble() - 0.5) * 0.2, RECEIVER.y() + (random.nextDouble() - 0.5) * 0.2, RECEIVER.z() + (random.nextDouble() - 0.5) * 0.2);
            assertFalse(solver.solveCoherentInto(source, receiver, path));
            assertTrue(solver.unfoldedOrderRejected());
            assertEquals(0, path.count());
        }
    }

    @Test
    void largeCoordinatesAndUncertainUnfoldingKeepTheExistingFallback() {
        var solver = new WaveMixedPathSolver();
        var path = new WaveParallelPathSolver.Path();
        configure(solver, 0.0, false, 9000000.0);
        assertFalse(solver.solveCoherentInto(SOURCE.x() + 9000000.0, SOURCE.y(), SOURCE.z(), RECEIVER.x() + 9000000.0, RECEIVER.y(), RECEIVER.z(), path));
        assertFalse(solver.unfoldedOrderRejected());
        assertEquals(0, path.count());
        configure(solver, -1.5, false, 0.0);
        assertFalse(solver.solveCoherentInto(SOURCE, RECEIVER, path));
        assertFalse(solver.unfoldedOrderRejected());
        assertTrue(solver.iterations() > 6);
    }
}
