package com.krimzik.spectra.api.material;

import com.krimzik.spectra.api.motion.FrequencyMotionSnapshot;
import com.krimzik.spectra.math.FrequencyDoppler;
import com.krimzik.spectra.math.WaveCapturedPathTiming;
import com.krimzik.spectra.math.WavePathGeometry;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class WaveDiffractionSpectralTest {
    private static final double FREQUENCY = 915000000.0, SPEED = 299792458.0;
    private static final WaveMaterialGeometry.DiffractionEdge EDGE = new WaveMaterialGeometry.DiffractionEdge(0, 0, 0, 2, 8, 3, FrequencyMaterialClassifier.STONE);
    private static final WavePathGeometry.Point FROM = new WavePathGeometry.Point(3, -1, 4), TO = new WavePathGeometry.Point(-1, 3, 4);
    private static volatile double checksum;
    private record Arrival(double frequency, double amplitude, double delay, double phase) {}

    private static List<Arrival> selected(WaveArrivalSelection selection) {
        var result = new ArrayList<Arrival>();
        selection.forEachSpectral((frequency, amplitude, delay, phase) -> result.add(new Arrival(frequency, amplitude, delay, phase)));
        return result;
    }

    @Test
    void spectralRankingRetainsFrequenciesAcrossShiftsAndTies() {
        var random = new Random(71);
        var selection = new WaveArrivalSelection();
        for (int i = 0; i < 20000; i++) {
            int limit = 1 + random.nextInt(8);
            selection.reset(limit, FREQUENCY);
            var expected = new ArrayList<Arrival>();
            for (int j = 0; j < 40; j++) {
                double frequency = FREQUENCY + j * 100.0, amplitude = random.nextInt(12) * 0.01, delay = random.nextDouble() * 1.0e-7, phase = random.nextDouble();
                if ((j & 1) == 0) {
                    frequency = FREQUENCY;
                    selection.accept(amplitude, delay, phase);
                } else selection.acceptSpectral(frequency, amplitude, delay, phase);
                if (amplitude > 0.0) expected.add(new Arrival(frequency, amplitude, delay, phase));
            }
            expected.sort(Comparator.comparingDouble(Arrival::amplitude).reversed());
            assertEquals(expected.subList(0, Math.min(limit - 1, expected.size())), selected(selection));
        }
    }

    private static FrequencyMotionSnapshot motion(WavePathGeometry.Point point, double vx, double vy, double vz) {
        return new FrequencyMotionSnapshot(point.x(), point.y(), point.z(), vx, vy, vz);
    }

    @Test
    void fixedEdgeDopplerAndRetardedDelayMatchExistingPhysics() {
        var random = new Random(41);
        var edge = EDGE.point(FROM, TO);
        double first = FROM.distanceTo(edge), second = TO.distanceTo(edge);
        for (int i = 0; i < 20000; i++) {
            double speed = i % 2 == 0 ? SPEED : 343.0;
            var tx = motion(FROM, random.nextDouble() * 200 - 100, random.nextDouble() * 200 - 100, random.nextDouble() * 200 - 100);
            var rx = motion(TO, random.nextDouble() * 200 - 100, random.nextDouble() * 200 - 100, random.nextDouble() * 200 - 100);
            var fixed = motion(edge, 0, 0, 0);
            double incident = WaveDiffractionPaths.incidentFrequency(FREQUENCY, speed, tx, edge, first);
            double received = WaveDiffractionPaths.receivedFrequency(incident, speed, rx, edge, second);
            assertEquals(FrequencyDoppler.receivedFrequencyHz(FREQUENCY, speed, tx, fixed), incident, incident * 1.0e-14);
            assertEquals(FrequencyDoppler.reflectedFrequencyHz(FREQUENCY, speed, tx, fixed, rx), received, received * 1.0e-14);
            double previous = WaveCapturedPathTiming.previousEventAge(0.0, speed, TO.x() - edge.x(), TO.y() - edge.y(), TO.z() - edge.z(), 0, 0, 0, rx.vx(), rx.vy(), rx.vz());
            double expected = WaveCapturedPathTiming.previousEventAge(previous, speed, edge.x() - FROM.x(), edge.y() - FROM.y(), edge.z() - FROM.z(), tx.vx(), tx.vy(), tx.vz(), 0, 0, 0);
            assertEquals(expected, WaveDiffractionPaths.movingDelay(speed, tx, edge, first, second), expected * 1.0e-14);
        }
    }

    @Test
    void movingCandidatesUseIncidentFrequencyAndFilterBeforeTraversal() {
        var tx = motion(FROM, -80, 15, 0);
        var rx = motion(TO, -20, 45, 0);
        var edge = EDGE.point(FROM, TO);
        double speed = 343.0, first = FROM.distanceTo(edge), second = TO.distanceTo(edge);
        double incident = FrequencyDoppler.receivedFrequencyHz(FREQUENCY, speed, tx, motion(edge, 0, 0, 0));
        double shifted = FrequencyDoppler.reflectedFrequencyHz(FREQUENCY, speed, tx, motion(edge, 0, 0, 0), rx);
        var selection = new WaveArrivalSelection();
        class Legs implements WaveDiffractionPaths.AirLeg {
            int calls;
            @Override
            public double lossDb(WavePathGeometry.Point from, WavePathGeometry.Point to, double distance) { return distance * 0.1; }
            @Override
            public double lossDbAtFrequency(WavePathGeometry.Point from, WavePathGeometry.Point to, double distance, double localFrequency) {
                assertEquals(incident, localFrequency, incident * 1.0e-14);
                calls++;
                return lossDb(from, to, distance);
            }
        }
        var legs = new Legs();
        selection.reset(8, FREQUENCY);
        WaveDiffractionPaths.visitSpectral(List.of(EDGE), FROM, TO, FREQUENCY, speed, 1.0, 0.2, legs, tx, rx, frequency -> false, selection);
        assertTrue(selected(selection).isEmpty());
        assertEquals(0, legs.calls);
        WaveDiffractionPaths.visitSpectral(List.of(EDGE), FROM, TO, FREQUENCY, speed, 1.0, 0.2, legs, tx, rx, frequency -> Math.abs(frequency - shifted) < shifted * 1.0e-14, selection);
        assertEquals(2, legs.calls);
        var actual = selected(selection).getFirst();
        var expected = new ArrayList<Arrival>();
        WaveDiffractionPaths.visit(List.of(EDGE), FROM, TO, incident, speed, 1.0, 0.2, legs, (bend, amplitude, delay, phase) -> expected.add(new Arrival(shifted, amplitude, WaveDiffractionPaths.movingDelay(speed, tx, bend, first, second), phase)));
        assertEquals(1, selected(selection).size());
        assertEquals(shifted, actual.frequency(), shifted * 1.0e-14);
        assertEquals(expected.getFirst().amplitude(), actual.amplitude(), 1.0e-14);
        assertEquals(expected.getFirst().delay(), actual.delay(), 1.0e-14);
        assertEquals(expected.getFirst().phase(), actual.phase(), 1.0e-14);
    }

    @Test
    void stationarySpectralCandidatesMatchOrdinaryArrivals() {
        var tx = motion(FROM, 0, 0, 0);
        var rx = motion(TO, 0, 0, 0);
        var selection = new WaveArrivalSelection();
        var expected = new ArrayList<Arrival>();
        for (double frequency : new double[]{1.0e6, FREQUENCY, 10.0e9}) {
            expected.clear();
            selection.reset(8, frequency);
            WaveDiffractionPaths.visit(List.of(EDGE), FROM, TO, frequency, SPEED, 1.0, 0.2, (from, to, distance) -> distance * 0.1, (bend, amplitude, delay, phase) -> expected.add(new Arrival(frequency, amplitude, delay, phase)));
            WaveDiffractionPaths.visitSpectral(List.of(EDGE), FROM, TO, frequency, SPEED, 1.0, 0.2, (from, to, distance) -> distance * 0.1, tx, rx, ignored -> true, selection);
            assertEquals(expected, selected(selection));
        }
    }

    @Test
    void measureFixedEdgeDoppler() {
        measureFixedEdge(false);
    }

    @Test
    void measureFixedEdgeDelay() {
        measureFixedEdge(true);
    }

    private static void measureFixedEdge(boolean delay) {
        assumeTrue("1".equals(System.getenv("SPECTRA_DIFFRACTION_BENCH")), "Set SPECTRA_DIFFRACTION_BENCH=1 to measure diffraction mathematics");
        var random = new Random(89);
        var edge = EDGE.point(FROM, TO);
        var fixed = motion(edge, 0, 0, 0);
        double first = FROM.distanceTo(edge), second = TO.distanceTo(edge);
        var tx = new FrequencyMotionSnapshot[4096];
        var rx = new FrequencyMotionSnapshot[tx.length];
        for (int i = 0; i < tx.length; i++) {
            tx[i] = motion(FROM, random.nextDouble() * 200 - 100, random.nextDouble() * 200 - 100, random.nextDouble() * 200 - 100);
            rx[i] = motion(TO, random.nextDouble() * 200 - 100, random.nextDouble() * 200 - 100, random.nextDouble() * 200 - 100);
        }
        double[] before = new double[9], after = new double[9];
        for (int sample = -10; sample < 9; sample++) for (int pass = 0; pass < 2; pass++) {
            boolean optimized = ((sample + pass) & 1) == 0;
            double sum = 0.0;
            long start = System.nanoTime();
            if (optimized) for (int repeat = 0; repeat < 64; repeat++) for (int i = 0; i < tx.length; i++) {
                if (delay) sum += WaveDiffractionPaths.movingDelay(SPEED, tx[i], edge, first, second);
                else {
                    double incident = WaveDiffractionPaths.incidentFrequency(FREQUENCY, SPEED, tx[i], edge, first);
                    sum += WaveDiffractionPaths.receivedFrequency(incident, SPEED, rx[i], edge, second);
                }
            } else for (int repeat = 0; repeat < 64; repeat++) for (int i = 0; i < tx.length; i++) {
                if (delay) {
                    double previous = WaveCapturedPathTiming.previousEventAge(0.0, SPEED, TO.x() - edge.x(), TO.y() - edge.y(), TO.z() - edge.z(), 0, 0, 0, rx[i].vx(), rx[i].vy(), rx[i].vz());
                    sum += WaveCapturedPathTiming.previousEventAge(previous, SPEED, edge.x() - FROM.x(), edge.y() - FROM.y(), edge.z() - FROM.z(), tx[i].vx(), tx[i].vy(), tx[i].vz(), 0, 0, 0);
                } else sum += FrequencyDoppler.reflectedFrequencyHz(FREQUENCY, SPEED, tx[i], fixed, rx[i]);
            }
            double elapsed = (System.nanoTime() - start) / (64.0 * tx.length);
            checksum = sum;
            if (sample >= 0) (optimized ? after : before)[sample] = elapsed;
        }
        Arrays.sort(before);
        Arrays.sort(after);
        System.out.printf(Locale.ROOT, "[SPECTRA-DIFFRACTION-%s] previousNs=%.3f optimizedNs=%.3f speedup=%.3f maxSampleNs=%.3f%n", delay ? "DELAY" : "DOPPLER", before[4], after[4], before[4] / after[4], after[8]);
    }
}
