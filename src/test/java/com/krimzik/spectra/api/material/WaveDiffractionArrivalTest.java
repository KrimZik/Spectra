package com.krimzik.spectra.api.material;

import com.krimzik.spectra.math.WavePathGeometry;
import com.krimzik.spectra.math.WaveMultipathMath;
import com.krimzik.spectra.math.FrequencyMath;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

class WaveDiffractionArrivalTest {
    private static final double SPEED = 299792458.0, FREQUENCY = 915000000.0;
    private static final WaveMaterialGeometry.DiffractionEdge EDGE = new WaveMaterialGeometry.DiffractionEdge(0, 0, 0, 2, 8, 3, FrequencyMaterialClassifier.STONE);
    private static final WavePathGeometry.Point SOURCE = new WavePathGeometry.Point(3, -1, 4), RECEIVER = new WavePathGeometry.Point(-1, 3, 4);

    private record Arrival(WavePathGeometry.Point point, double amplitude, double delay, double phase) {}

    private static List<Arrival> arrivals(WaveMaterialGeometry.DiffractionEdge edge, WavePathGeometry.Point source, WavePathGeometry.Point receiver, WaveDiffractionPaths.AirLeg legs) {
        var result = new ArrayList<Arrival>();
        WaveDiffractionPaths.visit(List.of(edge), source, receiver, FREQUENCY, SPEED, 2.0, 0.3, legs, (point, amplitude, delay, phase) -> result.add(new Arrival(point, amplitude, delay, phase)));
        return result;
    }

    @Test
    void shadowIsReciprocalAcrossAllAxesAndQuadrants() {
        for (int axis = 0; axis < 3; axis++) for (int quadrant = 0; quadrant < 4; quadrant++) {
            var edge = new WaveMaterialGeometry.DiffractionEdge(0, 0, 0, axis, 8, quadrant, FrequencyMaterialClassifier.STONE);
            int a = (axis + 1) % 3, b = (axis + 2) % 3;
            double sa = (quadrant & 1) == 0 ? -1 : 1, sb = (quadrant & 2) == 0 ? -1 : 1;
            double[] tx = new double[3], rx = new double[3];
            tx[axis] = rx[axis] = 4;
            tx[a] = 3 * sa; tx[b] = -sb;
            rx[a] = -sa; rx[b] = 3 * sb;
            var from = new WavePathGeometry.Point(tx[0], tx[1], tx[2]);
            var to = new WavePathGeometry.Point(rx[0], rx[1], rx[2]);
            assertTrue(WaveDiffractionPaths.shadow(edge, from, to));
            assertTrue(WaveDiffractionPaths.shadow(edge, to, from));
            var paths = arrivals(edge, from, to, (u, v, distance) -> 0.0);
            assertEquals(1, paths.size());
            assertEquals(paths, arrivals(edge, to, from, (u, v, distance) -> 0.0));
            rx[b] = 0.1 * sb;
            to = new WavePathGeometry.Point(rx[0], rx[1], rx[2]);
            assertTrue(!WaveDiffractionPaths.shadow(edge, from, to));
        }
    }

    @Test
    void coherentArrivalUsesOneDistanceLossAndPhase() {
        var path = arrivals(EDGE, SOURCE, RECEIVER, (a, b, distance) -> 0.25 * distance).getFirst();
        double length = 2.0 * Math.sqrt(10.0), excess = length - SOURCE.distanceTo(RECEIVER);
        double v = Math.sqrt(4.0 * FREQUENCY * excess / SPEED);
        double expected = 2.0 / length * Math.pow(10.0, -0.25 * length / 20.0) * WavePathGeometry.knifeEdgeAmplitudeFactor(v);
        assertEquals(new WavePathGeometry.Point(0, 0, 4), path.point());
        assertEquals(expected, path.amplitude(), 1.0e-15);
        assertEquals(length / SPEED, path.delay(), 1.0e-20);
        assertEquals(0.3 + WavePathGeometry.knifeEdgeShadowPhaseOffsetRadians(v), path.phase(), 1.0e-14);
        var accumulator = new WaveMultipathMath.Accumulator();
        accumulator.add(path.amplitude(), FREQUENCY, path.delay(), path.phase());
        double phase = FrequencyMath.phaseAtTime(FREQUENCY, 0.0, path.phase(), path.delay());
        var result = accumulator.result();
        assertEquals(expected * Math.cos(phase), result.amplitude() * Math.cos(result.phaseRadians()), 1.0e-14);
        assertEquals(expected * Math.sin(phase), result.amplitude() * Math.sin(result.phaseRadians()), 1.0e-14);
    }

    @Test
    void rejectsNonShadowFiniteTipsAndBlockedLegs() {
        var never = new WaveDiffractionPaths.AirLeg() {
            public double lossDb(WavePathGeometry.Point from, WavePathGeometry.Point to, double distance) { throw new AssertionError("Unexpected traversal"); }
        };
        assertTrue(arrivals(EDGE, SOURCE, new WavePathGeometry.Point(4, -2, 4), never).isEmpty());
        assertTrue(arrivals(EDGE, new WavePathGeometry.Point(3, -1, 9), new WavePathGeometry.Point(-1, 3, 9), never).isEmpty());
        assertTrue(arrivals(EDGE, SOURCE, RECEIVER, (a, b, distance) -> Double.NaN).isEmpty());
        assertTrue(arrivals(EDGE, SOURCE, RECEIVER, (a, b, distance) -> a.equals(SOURCE) ? 0.0 : Double.NaN).isEmpty());
    }

    @Test
    void stableExcessDistanceMatchesOrdinaryGeometryAndNearGrazingLimit() {
        var random = new Random(81);
        var bend = new WavePathGeometry.Point(0, 0, 0);
        for (int i = 0; i < 10000; i++) {
            var a = new WavePathGeometry.Point(-random.nextDouble() * 128, random.nextDouble() * 64, random.nextDouble() * 64);
            var b = new WavePathGeometry.Point(random.nextDouble() * 128, random.nextDouble() * 64, random.nextDouble() * 64);
            double first = a.distanceTo(bend), second = b.distanceTo(bend), direct = a.distanceTo(b);
            assertEquals(first + second - direct, WaveDiffractionPaths.excessDistance(a, bend, b, first, second, direct), 1.0e-12);
        }
        var a = new WavePathGeometry.Point(-100, 1.0e-8, 0);
        var b = new WavePathGeometry.Point(100, 1.0e-8, 0);
        assertEquals(0.0, a.distanceTo(bend) + b.distanceTo(bend) - a.distanceTo(b), 0.0);
        assertEquals(1.0e-18, WaveDiffractionPaths.excessDistance(a, bend, b, a.distanceTo(bend), b.distanceTo(bend), a.distanceTo(b)), 1.0e-32);
    }
}
