package com.krimzik.spectra.api.material;

import com.krimzik.spectra.api.motion.FrequencyMotionSnapshot;
import com.krimzik.spectra.math.FrequencyDoppler;
import com.krimzik.spectra.math.WaveCapturedPathTiming;
import com.krimzik.spectra.math.WavePathGeometry;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class WaveDiffractionShipTest {
    private static final double FREQUENCY = 915000000.0, SPEED = 299792458.0;
    private static final WaveMaterialGeometry.DiffractionEdge EDGE = new WaveMaterialGeometry.DiffractionEdge(0, 0, 0, 2, 8, 3, FrequencyMaterialClassifier.STONE);
    private static final WavePathGeometry.Point SOURCE = new WavePathGeometry.Point(3, -1, 4), RECEIVER = new WavePathGeometry.Point(-1, 3, 4);
    private static volatile double checksum;
    private record Arrival(WavePathGeometry.Point point, double amplitude, double delay, double phase) {}

    private record Frame(double cosine, double sine, WavePathGeometry.Point velocity) implements WaveDiffractionPaths.Frame {
        @Override
        public WavePathGeometry.Point worldPoint(WavePathGeometry.Point local) {
            return new WavePathGeometry.Point(30.0 + local.x() * cosine - local.z() * sine, local.y() + 70.0, 40.0 + local.x() * sine + local.z() * cosine);
        }

        @Override
        public WavePathGeometry.Point velocityAt(WavePathGeometry.Point local) {
            return velocity;
        }
    }

    private static FrequencyMotionSnapshot motion(WavePathGeometry.Point p, WavePathGeometry.Point v) {
        return new FrequencyMotionSnapshot(p.x(), p.y(), p.z(), v.x(), v.y(), v.z());
    }

    private static WavePathGeometry.Point velocity(Random random) {
        return new WavePathGeometry.Point(random.nextDouble() * 100.0 - 50.0, random.nextDouble() * 100.0 - 50.0, random.nextDouble() * 100.0 - 50.0);
    }

    private static void reference(double speed, FrequencyMotionSnapshot tx, FrequencyMotionSnapshot rx, WavePathGeometry.Point edge, WavePathGeometry.Point velocity, double[] output) {
        var moving = motion(edge, velocity);
        var fixed = new FrequencyMotionSnapshot(edge.x(), edge.y(), edge.z(), 0.0, 0.0, 0.0);
        var fixedReceiver = new FrequencyMotionSnapshot(rx.x(), rx.y(), rx.z(), 0.0, 0.0, 0.0);
        double incoming = FrequencyDoppler.receivedFrequencyHz(FREQUENCY, speed, tx, fixed);
        double incident = FrequencyDoppler.receivedFrequencyHz(FREQUENCY, speed, tx, moving);
        output[0] = incoming;
        output[1] = incident;
        output[2] = FrequencyDoppler.receivedFrequencyHz(incident, speed, moving, fixedReceiver);
        output[3] = FrequencyDoppler.receivedFrequencyHz(incident, speed, moving, rx);
    }

    @Test
    void rigidFrameMatchesGeneralRotatedGeometry() {
        var random = new Random(45);
        for (int i = 0; i < 10000; i++) {
            double angle = random.nextDouble() * Math.TAU;
            var frame = new Frame(Math.cos(angle), Math.sin(angle), null);
            var a = new WavePathGeometry.Point(1.5 + random.nextDouble() * 5.0, -1.0, 1.0 + random.nextDouble() * 6.0);
            var b = new WavePathGeometry.Point(-1.0, 1.5 + random.nextDouble() * 5.0, 1.0 + random.nextDouble() * 6.0);
            var worldA = frame.worldPoint(a);
            var worldB = frame.worldPoint(b);
            var expectedPoint = WavePathGeometry.diffractionPoint(worldA, worldB, frame.worldPoint(EDGE.start()), frame.worldPoint(EDGE.end()));
            assertNotNull(expectedPoint);
            var expected = new ArrayList<Arrival>();
            var actual = new ArrayList<Arrival>();
            WaveDiffractionPaths.visit(List.of(EDGE), a, b, FREQUENCY, SPEED, 1.0, 0.2, (from, to, distance) -> distance * 0.1, (point, amplitude, delay, phase) -> expected.add(new Arrival(frame.worldPoint(point), amplitude, delay, phase)));
            WaveDiffractionPaths.visitInFrame(List.of(EDGE), a, b, worldA, worldB, frame, FREQUENCY, SPEED, 1.0, 0.2, (from, to, distance) -> {
                assertTrue(from.equals(worldA) || to.equals(worldB));
                return distance * 0.1;
            }, (point, amplitude, delay, phase) -> actual.add(new Arrival(point, amplitude, delay, phase)), null, null, null);
            assertEquals(1, actual.size());
            assertEquals(expected, actual);
            assertEquals(0.0, actual.getFirst().point().distanceTo(expectedPoint), 1.0e-12);
        }
    }

    @Test
    void movingEdgeFrequenciesAndDelayMatchExistingEquations() {
        var random = new Random(33);
        var edge = EDGE.point(SOURCE, RECEIVER);
        double first = SOURCE.distanceTo(edge), second = edge.distanceTo(RECEIVER);
        var expected = new double[4];
        var actual = new double[4];
        for (int i = 0; i < 20000; i++) {
            double speed = i % 2 == 0 ? SPEED : 343.0;
            var tx = motion(SOURCE, velocity(random));
            var rx = motion(RECEIVER, velocity(random));
            var velocity = velocity(random);
            reference(speed, tx, rx, edge, velocity, expected);
            FrequencyDoppler.interactionFrequencies(FREQUENCY, speed, tx, rx, edge, velocity, first, second, actual);
            for (int j = 0; j < 4; j++) assertEquals(expected[j], actual[j], expected[j] * 1.0e-14);
            double age = WaveDiffractionPaths.movingEdgeDelay(speed, tx, rx, edge, velocity);
            double previous = WaveCapturedPathTiming.previousEventAge(0.0, speed, rx.x() - edge.x(), rx.y() - edge.y(), rx.z() - edge.z(), velocity.x(), velocity.y(), velocity.z(), rx.vx(), rx.vy(), rx.vz());
            double duration = age - previous;
            double dx = Math.fma(tx.vx() - velocity.x(), previous, edge.x() - tx.x()) + tx.vx() * duration;
            double dy = Math.fma(tx.vy() - velocity.y(), previous, edge.y() - tx.y()) + tx.vy() * duration;
            double dz = Math.fma(tx.vz() - velocity.z(), previous, edge.z() - tx.z()) + tx.vz() * duration;
            assertEquals(speed * duration, Math.hypot(Math.hypot(dx, dy), dz), 1.0e-12);
        }
    }

    @Test
    void movingFrameUsesLocalIncidentAndSeparateAirFrequencies() {
        var frame = new Frame(0.6, 0.8, new WavePathGeometry.Point(12.0, -20.0, 30.0));
        var a = frame.worldPoint(SOURCE);
        var b = frame.worldPoint(RECEIVER);
        var edge = frame.worldPoint(EDGE.point(SOURCE, RECEIVER));
        var tx = motion(a, new WavePathGeometry.Point(10, -25, 3));
        var rx = motion(b, new WavePathGeometry.Point(-5, 30, -3));
        var frequencies = new double[4];
        reference(343.0, tx, rx, edge, frame.velocity(), frequencies);
        var calls = new ArrayList<Double>();
        var legs = new WaveDiffractionPaths.AirLeg() {
            @Override
            public double lossDb(WavePathGeometry.Point from, WavePathGeometry.Point to, double distance) { throw new AssertionError(); }
            @Override
            public double lossDbAtFrequency(WavePathGeometry.Point from, WavePathGeometry.Point to, double distance, double localFrequency) {
                calls.add(localFrequency);
                return 0.0;
            }
        };
        var selection = new WaveArrivalSelection();
        selection.reset(8, FREQUENCY);
        WaveDiffractionPaths.visitInFrame(List.of(EDGE), SOURCE, RECEIVER, a, b, frame, FREQUENCY, 343.0, 1.0, 0.2, legs, selection, tx, rx, ignored -> false);
        assertTrue(calls.isEmpty());
        WaveDiffractionPaths.visitInFrame(List.of(EDGE), SOURCE, RECEIVER, a, b, frame, FREQUENCY, 343.0, 1.0, 0.2, legs, selection, tx, rx, ignored -> true);
        assertEquals(2, calls.size());
        assertEquals(frequencies[0], calls.getFirst(), FREQUENCY * 1.0e-14);
        assertEquals(frequencies[2], calls.getLast(), FREQUENCY * 1.0e-14);
        var expected = new ArrayList<Arrival>();
        WaveDiffractionPaths.visit(List.of(EDGE), SOURCE, RECEIVER, frequencies[1], 343.0, 1.0, 0.2, (from, to, distance) -> 0.0, (bend, amplitude, delay, phase) -> expected.add(new Arrival(frame.worldPoint(bend), amplitude, delay, phase)));
        var actual = new ArrayList<Double>();
        selection.forEachSpectral((frequency, amplitude, delay, phase) -> {
            assertEquals(frequencies[3], frequency, FREQUENCY * 1.0e-14);
            assertEquals(expected.getFirst().amplitude(), amplitude, 1.0e-14);
            assertEquals(expected.getFirst().phase(), phase, 1.0e-14);
            assertEquals(WaveDiffractionPaths.movingEdgeDelay(343.0, tx, rx, edge, frame.velocity()), delay, 1.0e-14);
            actual.add(frequency);
        });
        assertEquals(1, actual.size());
    }

    @Test
    void measureMovingEdgeDoppler() {
        assumeTrue("1".equals(System.getenv("SPECTRA_DIFFRACTION_BENCH")), "Set SPECTRA_DIFFRACTION_BENCH=1 to measure diffraction mathematics");
        var random = new Random(13);
        var edge = EDGE.point(SOURCE, RECEIVER);
        double first = SOURCE.distanceTo(edge), second = edge.distanceTo(RECEIVER);
        var tx = new FrequencyMotionSnapshot[4096];
        var rx = new FrequencyMotionSnapshot[tx.length];
        var velocities = new WavePathGeometry.Point[tx.length];
        for (int i = 0; i < tx.length; i++) {
            tx[i] = motion(SOURCE, velocity(random));
            rx[i] = motion(RECEIVER, velocity(random));
            velocities[i] = velocity(random);
        }
        double[] before = new double[9], after = new double[9], delays = new double[9], values = new double[4];
        for (int sample = -8; sample < 9; sample++) for (int pass = 0; pass < 3; pass++) {
            int mode = Math.floorMod(sample + pass, 3);
            double sum = 0.0;
            long start = System.nanoTime();
            for (int repeat = 0; repeat < 32; repeat++) for (int i = 0; i < tx.length; i++) {
                if (mode == 2) sum += WaveDiffractionPaths.movingEdgeDelay(SPEED, tx[i], rx[i], edge, velocities[i]);
                else {
                    if (mode == 0) reference(SPEED, tx[i], rx[i], edge, velocities[i], values);
                    else FrequencyDoppler.interactionFrequencies(FREQUENCY, SPEED, tx[i], rx[i], edge, velocities[i], first, second, values);
                    sum += values[0] + values[1] + values[2] + values[3];
                }
            }
            double elapsed = (System.nanoTime() - start) / (32.0 * tx.length);
            checksum = sum;
            if (sample >= 0) (mode == 0 ? before : mode == 1 ? after : delays)[sample] = elapsed;
        }
        Arrays.sort(before);
        Arrays.sort(after);
        Arrays.sort(delays);
        System.out.printf(Locale.ROOT, "[SPECTRA-DIFFRACTION-SHIP-DOPPLER] previousNs=%.3f optimizedNs=%.3f speedup=%.3f maxSampleNs=%.3f%n", before[4], after[4], before[4] / after[4], after[8]);
        System.out.printf(Locale.ROOT, "[SPECTRA-DIFFRACTION-SHIP-DELAY] medianNs=%.3f maxSampleNs=%.3f%n", delays[4], delays[8]);
    }

    private record PointInput(Frame frame, WavePathGeometry.Point a, WavePathGeometry.Point b, WavePathGeometry.Point worldA, WavePathGeometry.Point worldB, WavePathGeometry.Point start, WavePathGeometry.Point end) {}

    @Test
    void measureRotatedEdgePoint() {
        assumeTrue("1".equals(System.getenv("SPECTRA_DIFFRACTION_BENCH")), "Set SPECTRA_DIFFRACTION_BENCH=1 to measure diffraction mathematics");
        var random = new Random(46);
        var inputs = new PointInput[4096];
        for (int i = 0; i < inputs.length; i++) {
            double angle = random.nextDouble() * Math.TAU;
            var frame = new Frame(Math.cos(angle), Math.sin(angle), null);
            var a = new WavePathGeometry.Point(2 + random.nextDouble() * 4, -1, 1 + random.nextDouble() * 6);
            var b = new WavePathGeometry.Point(-1, 2 + random.nextDouble() * 4, 1 + random.nextDouble() * 6);
            inputs[i] = new PointInput(frame, a, b, frame.worldPoint(a), frame.worldPoint(b), frame.worldPoint(EDGE.start()), frame.worldPoint(EDGE.end()));
        }
        double[] before = new double[9], after = new double[9];
        for (int sample = -10; sample < 9; sample++) for (int pass = 0; pass < 2; pass++) {
            boolean optimized = ((sample + pass) & 1) == 0;
            double sum = 0.0;
            long start = System.nanoTime();
            if (optimized) for (int repeat = 0; repeat < 64; repeat++) for (var input : inputs) {
                var point = input.frame().worldPoint(EDGE.point(input.a(), input.b()));
                sum += point.x() + point.y() + point.z();
            } else for (int repeat = 0; repeat < 64; repeat++) for (var input : inputs) {
                var point = WavePathGeometry.diffractionPoint(input.worldA(), input.worldB(), input.start(), input.end());
                sum += point.x() + point.y() + point.z();
            }
            double elapsed = (System.nanoTime() - start) / (64.0 * inputs.length);
            checksum = sum;
            if (sample >= 0) (optimized ? after : before)[sample] = elapsed;
        }
        Arrays.sort(before);
        Arrays.sort(after);
        System.out.printf(Locale.ROOT, "[SPECTRA-DIFFRACTION-SHIP-POINT] previousNs=%.3f optimizedNs=%.3f speedup=%.3f maxSampleNs=%.3f%n", before[4], after[4], before[4] / after[4], after[8]);
    }
}
