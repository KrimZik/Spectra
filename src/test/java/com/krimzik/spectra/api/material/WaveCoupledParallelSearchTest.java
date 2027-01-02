package com.krimzik.spectra.api.material;

import com.krimzik.spectra.api.ReceptionPairDiagnostics;
import com.krimzik.spectra.api.ReceptionPairParallelism;
import com.krimzik.spectra.api.ReceptionPairParallelismTest;
import com.krimzik.spectra.api.motion.FrequencyMotionSnapshot;
import com.krimzik.spectra.math.WavePathGeometry.Point;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

class WaveCoupledParallelSearchTest {
    private static final double FREQUENCY = 915000127.0, SPEED = 299792458.0;
    private static final Point SOURCE = new Point(478.5, 63.5, -604.5);
    private static final ReceptionPairParallelism.FrequencyMatch MATCH = new ReceptionPairParallelism.FrequencyMatch() {
        @Override
        public boolean test(double frequency) { return frequency > FREQUENCY - 12.0; }

        @Override
        public boolean parallelTest(double frequency) { throw new AssertionError("Coupled candidate discovery must not evaluate frequency"); }
    };

    private record Arrival(Point first, Point second, double frequency, double amplitude, double delay, double phase) {}

    private record Leg(Point from, Point to, double distance, double frequency) {}

    private static final class Selection extends WaveArrivalSelection {
        private final Arrival[] arrivals = new Arrival[7];

        @Override
        void reset(int maxPaths, double frequency) {
            super.reset(maxPaths, frequency);
            Arrays.fill(arrivals, null);
        }

        @Override
        void acceptPair(double frequency, double amplitude, double delay, double phase, Point first, Point second, WaveDiffractionPaths.Frame frame) {
            int slot = insert(frequency, amplitude, delay, phase);
            if (slot < 0) return;
            System.arraycopy(arrivals, slot, arrivals, slot + 1, size() - slot - 1);
            arrivals[slot] = new Arrival(first, second, frequency, amplitude, delay, phase);
        }

        List<Arrival> paths() { return Arrays.asList(Arrays.copyOf(arrivals, size())); }
    }

    private static final class RecordingLegs implements WaveDiffractionPaths.AirLeg {
        private final Thread owner = Thread.currentThread();
        private final List<Leg> legs = new ArrayList<>();
        private final boolean obstructed;

        RecordingLegs(boolean obstructed) { this.obstructed = obstructed; }

        @Override
        public double lossDb(Point from, Point to, double distance) { return lossDbAtFrequency(from, to, distance, FREQUENCY); }

        @Override
        public double lossDbAtFrequency(Point from, Point to, double distance, double frequency) {
            assertSame(owner, Thread.currentThread());
            legs.add(new Leg(from, to, distance, frequency));
            return obstructed && distance > 20.0 ? Double.NaN : distance * 0.0001;
        }
    }

    private static WaveDiffractionPairs geometry(int count, boolean mixedLengths) {
        var random = new Random(773);
        var edges = new ArrayList<WaveMaterialGeometry.DiffractionEdge>();
        for (int i = 0; i < count; i++) {
            int x = 278 + random.nextInt(212), y = 58 + random.nextInt(18), z = -615 + random.nextInt(180);
            int length = mixedLengths ? i % 10 == 0 ? 8 + random.nextInt(40) : 1 + random.nextInt(4) : 1 + random.nextInt(3);
            edges.add(new WaveMaterialGeometry.DiffractionEdge(x, y, z, i % 3, length, random.nextInt(4), FrequencyMaterialClassifier.STONE));
        }
        edges.sort(Comparator.comparingInt(WaveMaterialGeometry.DiffractionEdge::axis).thenComparingInt(WaveMaterialGeometry.DiffractionEdge::acrossA).thenComparingInt(WaveMaterialGeometry.DiffractionEdge::acrossB).thenComparingInt(WaveMaterialGeometry.DiffractionEdge::along));
        return new WaveDiffractionPairs(edges);
    }

    private static List<Long> counts(WaveDiffractionPairs.Workspace workspace) { return List.of(workspace.candidates, workspace.supported, workspace.validated, workspace.offered, workspace.nonparallelOffered, workspace.motionRejected, workspace.amplitudeRejected, workspace.materialRejected); }

    @Test
    void parallelCandidateDiscoveryRetainsExactOrderAndMaterialCalls() throws Exception {
        var diagnostics = new ReceptionPairDiagnostics();
        var parallel = ReceptionPairParallelismTest.withWorkers(6, () -> {
            int admitted = 0;
            for (boolean mixed : new boolean[]{false, true}) {
                var pairs = geometry(28869, mixed);
                var baseline = new Selection();
                var candidate = new Selection();
                var bw = new WaveDiffractionPairs.Workspace();
                var cw = new WaveDiffractionPairs.Workspace();
                for (int i = 0; i < 14; i++) {
                    var receiver = new Point(287.5 + 5.0 * Math.cos(i * 0.31), 69.5, -444.5 + 5.0 * Math.sin(i * 0.31));
                    var tx = new FrequencyMotionSnapshot(SOURCE.x(), SOURCE.y(), SOURCE.z(), i % 2, 0, 0);
                    var rx = new FrequencyMotionSnapshot(receiver.x(), receiver.y(), receiver.z(), 1.7, 0, 0.8);
                    int maxPaths = 2 + i % 7;
                    baseline.reset(maxPaths, FREQUENCY);
                    candidate.reset(maxPaths, FREQUENCY);
                    bw.resetProfile();
                    cw.resetProfile();
                    if (i % 3 == 0) {
                        baseline.acceptPair(FREQUENCY, 0.0007, 1.0e-7, 0.0, SOURCE, receiver, null);
                        candidate.acceptPair(FREQUENCY, 0.0007, 1.0e-7, 0.0, SOURCE, receiver, null);
                    }
                    var bl = new RecordingLegs(i % 4 == 0);
                    var cl = new RecordingLegs(i % 4 == 0);
                    pairs.visitCoupledPathsInFrame(SOURCE, receiver, SOURCE, receiver, null, bw, FREQUENCY, SPEED, 1.0, 0.31, baseline, bl, tx, rx, MATCH::test);
                    try (var timing = ReceptionPairParallelismTest.beginTiming(diagnostics, i, FREQUENCY)) {
                        pairs.visitCoupledPathsInFrame(SOURCE, receiver, SOURCE, receiver, null, cw, FREQUENCY, SPEED, 1.0, 0.31, candidate, cl, tx, rx, MATCH);
                    }
                    assertEquals(baseline.paths(), candidate.paths());
                    assertEquals(bl.legs, cl.legs);
                    assertEquals(counts(bw), counts(cw));
                    var sample = diagnostics.poll();
                    if (sample.coupledHelpers() > 0) {
                        assertTrue(sample.coupledPartitions() >= 3);
                        assertTrue(sample.coupledHelperNanos() > 0L);
                        admitted++;
                    }
                }
            }
            return admitted;
        });
        assertTrue(parallel > 0);
    }

    @Test
    void stationaryMovingTransmitterAndInsufficientSpareWorkersKeepSerialSearch() throws Exception {
        var pairs = geometry(18000, false);
        var diagnostics = new ReceptionPairDiagnostics();
        for (int workers : new int[]{2, 6}) ReceptionPairParallelismTest.withWorkers(workers, () -> {
            var workspace = new WaveDiffractionPairs.Workspace();
            var selection = new Selection();
            var receiver = new Point(287.5, 69.5, -444.5);
            for (int mode = 0; mode < 3; mode++) {
                if (mode == 2 && workers == 6) continue;
                var tx = new FrequencyMotionSnapshot(SOURCE.x(), SOURCE.y(), SOURCE.z(), mode == 1 ? 1.7 : 0, 0, 0);
                var rx = new FrequencyMotionSnapshot(receiver.x(), receiver.y(), receiver.z(), mode == 2 ? 1.7 : 0, 0, 0);
                selection.reset(8, FREQUENCY);
                workspace.resetProfile();
                try (var timing = ReceptionPairParallelismTest.beginTiming(diagnostics, mode, FREQUENCY)) {
                    pairs.visitCoupledPathsInFrame(SOURCE, receiver, SOURCE, receiver, null, workspace, FREQUENCY, SPEED, 1.0, 0.31, selection, new RecordingLegs(false), tx, rx, MATCH);
                }
                assertEquals(0, diagnostics.poll().coupledHelpers());
            }
            return null;
        });
    }

    @Test
    void endpointReuseMatchesFreshSearchAcrossBoundariesAndEviction() {
        var workspace = new WaveDiffractionPairs.Workspace();
        var original = geometry(8192, false);
        var changed = geometry(8192, true);
        var nearby = geometry(1510, false);
        int supported = 0;
        for (int i = 0; i < 42; i++) {
            var pairs = i == 18 || i == 19 ? changed : i == 24 ? nearby : original;
            double x = switch (i) {
                case 0, 40 -> 287.5;
                case 1 -> Math.nextDown(288.0);
                case 2 -> 288.0;
                case 3 -> Math.nextUp(288.0);
                default -> 287.25 + i * 0.6;
            };
            var source = i < 24 ? SOURCE : new Point(478.5 + i * 0.03, 63.5, -604.5);
            var receiver = new Point(x, 69.5, i == 5 ? -445 : -444.5);
            double frequency = i % 5 == 0 ? FREQUENCY * 2 : FREQUENCY;
            var tx = new FrequencyMotionSnapshot(source.x(), source.y(), source.z(), i % 3 == 0 ? 1.5 : 0, 0, 0);
            var rx = new FrequencyMotionSnapshot(receiver.x(), receiver.y(), receiver.z(), 0.5, 0, 0.8);
            var fresh = new WaveDiffractionPairs.Workspace();
            var baseline = new Selection();
            var candidate = new Selection();
            var originalLegs = new RecordingLegs(i % 7 == 0);
            var reusedLegs = new RecordingLegs(i % 7 == 0);
            baseline.reset(4, frequency);
            candidate.reset(4, frequency);
            workspace.resetProfile();
            pairs.visitCoupledPathsInFrame(source, receiver, source, receiver, null, fresh, frequency, SPEED, 1.0, 0.31, baseline, originalLegs, tx, rx, MATCH::test);
            pairs.visitCoupledPathsInFrame(source, receiver, source, receiver, null, workspace, frequency, SPEED, 1.0, 0.31, candidate, reusedLegs, tx, rx, MATCH::test);
            assertEquals(baseline.paths(), candidate.paths());
            assertEquals(originalLegs.legs, reusedLegs.legs);
            assertEquals(counts(fresh), counts(workspace));
            supported += candidate.paths().size();
        }
        assertTrue(supported > 0);
    }
}
