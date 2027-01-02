package com.krimzik.spectra.api.material;

import com.krimzik.spectra.api.ReceptionPairParallelism;
import com.krimzik.spectra.api.ReceptionPairParallelismTest;
import com.krimzik.spectra.api.ReceptionPairDiagnostics;
import com.krimzik.spectra.api.motion.FrequencyMotionSnapshot;
import com.krimzik.spectra.math.WavePathGeometry.Point;
import com.krimzik.spectra.math.WavePathSolver;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

class WaveReflectedParallelSearchTest {
    private static final double FREQUENCY = 915000127.0, SPEED = 299792458.0;

    private record Arrival(Point first, Point second, boolean reverse, double frequency, double amplitude, double delay, double phase) {}

    private static final class Selection extends WaveArrivalSelection {
        private final Arrival[] arrivals = new Arrival[7];

        @Override
        void reset(int maxPaths, double frequency) {
            super.reset(maxPaths, frequency);
            Arrays.fill(arrivals, null);
        }

        @Override
        void acceptMixed(double frequency, double amplitude, double delay, double phase, Point bounce, Point edge, boolean reverse) {
            accept(frequency, amplitude, delay, phase, bounce, edge, reverse);
        }

        @Override
        void acceptPair(double frequency, double amplitude, double delay, double phase, Point first, Point second, WaveDiffractionPaths.Frame frame) {
            accept(frequency, amplitude, delay, phase, frame == null ? first : frame.worldPoint(first), frame == null ? second : frame.worldPoint(second), false);
        }

        private void accept(double frequency, double amplitude, double delay, double phase, Point first, Point second, boolean reverse) {
            int slot = insert(frequency, amplitude, delay, phase);
            if (slot < 0) return;
            System.arraycopy(arrivals, slot, arrivals, slot + 1, size() - slot - 1);
            arrivals[slot] = new Arrival(first, second, reverse, frequency, amplitude, delay, phase);
        }

        List<Arrival> paths() { return Arrays.asList(Arrays.copyOf(arrivals, size())); }
    }

    private static WaveMaterialGeometry.DiffractionEdge edge(int x, int y, int z, int axis, int length, int quadrant) {
        return new WaveMaterialGeometry.DiffractionEdge(x, y, z, axis, length, quadrant, FrequencyMaterialClassifier.STONE);
    }

    private static void sort(List<WaveMaterialGeometry.DiffractionEdge> edges) {
        edges.sort(Comparator.comparingInt(WaveMaterialGeometry.DiffractionEdge::axis).thenComparingInt(WaveMaterialGeometry.DiffractionEdge::acrossA).thenComparingInt(WaveMaterialGeometry.DiffractionEdge::acrossB).thenComparingInt(WaveMaterialGeometry.DiffractionEdge::along));
    }

    @Test
    void movingReflectedPartitionsRetainExactGeometryAndSelection() throws Exception {
        var random = new Random(773);
        var edges = new ArrayList<WaveMaterialGeometry.DiffractionEdge>();
        for (int i = 0; i < 28000; i++) edges.add(edge(278 + random.nextInt(212), 58 + random.nextInt(18), -615 + random.nextInt(180), i % 3, i % 10 == 0 ? 8 + random.nextInt(40) : 1 + random.nextInt(4), random.nextInt(4)));
        sort(edges);
        var surfaces = new ArrayList<WavePathSolver.Surface>();
        var x = new Point(1, 0, 0);
        var y = new Point(0, 1, 0);
        var z = new Point(0, 0, 1);
        for (int i = 0; i < 290; i++) {
            int axis = i % 3;
            surfaces.add(new WavePathSolver.Surface(new Point(278 + random.nextInt(212), 58 + random.nextInt(18), -615 + random.nextInt(180)), axis == 0 ? x : axis == 1 ? y : z, axis == 0 ? y : x, axis == 2 ? y : z, 2 + random.nextInt(8), 2 + random.nextInt(8), 0.8));
        }
        var prepared = WavePathSolver.prepareSurfaces(surfaces);
        var source = new Point(478.5, 63.5, -604.5);
        var diagnostics = new ReceptionPairDiagnostics();
        var parallel = ReceptionPairParallelismTest.withWorkers(6, () -> {
            int admitted = 0;
            var a = new Selection();
            var b = new Selection();
            var aw = new WaveDiffractionPairs.Workspace();
            var bw = new WaveDiffractionPairs.Workspace();
            WaveDiffractionPaths.ReflectorMotion reflector = (index, point) -> new FrequencyMotionSnapshot(point.x(), point.y(), point.z(), index % 3 * 0.25, 0, 0);
            var matches = new ReceptionPairParallelism.FrequencyMatch() {
                @Override
                public boolean test(double hz) { return hz > FREQUENCY - 6.0; }
                @Override
                public boolean parallelTest(double hz) { return hz > FREQUENCY - 6.0; }
            };
            for (int i = 0; i < 12; i++) {
                var receiver = new Point(287.5 + Math.cos(i * 0.31), 69.5, -444.5 + Math.sin(i * 0.31));
                var tx = new FrequencyMotionSnapshot(source.x(), source.y(), source.z(), i % 2, 0, 0);
                var rx = new FrequencyMotionSnapshot(receiver.x(), receiver.y(), receiver.z(), 1.7, 0, 0.8);
                int maxPaths = 2 + i % 7;
                a.reset(maxPaths, FREQUENCY);
                b.reset(maxPaths, FREQUENCY);
                aw.resetProfile();
                bw.resetProfile();
                if (i % 3 == 0) {
                    a.acceptMixed(FREQUENCY, 0.0007, 1.0e-7, 0.0, source, receiver, false);
                    b.acceptMixed(FREQUENCY, 0.0007, 1.0e-7, 0.0, source, receiver, false);
                }
                boolean blocked = i % 4 == 0;
                WaveDiffractionPaths.AirLeg legs = new WaveDiffractionPaths.PartitionLeg() {
                    @Override
                    public double lossDb(Point p, Point q, double distance) { return blocked ? Double.NaN : distance * 0.0001; }
                    @Override
                    public java.util.function.Supplier<WaveDiffractionPaths.PartitionLeg> partitionLegs() { return () -> this; }
                    @Override
                    public void close() {}
                };
                WaveDiffractionPaths.visitReflected(edges, prepared, source, receiver, FREQUENCY, SPEED, 1, 0.31, legs, a, aw, null, tx, rx, matches::test, reflector);
                try (var timing = ReceptionPairParallelismTest.beginTiming(diagnostics, i, FREQUENCY)) {
                    WaveDiffractionPaths.visitReflected(edges, prepared, source, receiver, FREQUENCY, SPEED, 1, 0.31, legs, b, bw, null, tx, rx, matches, reflector);
                }
                var sample = diagnostics.poll();
                assertEquals(a.paths(), b.paths());
                if (sample.reflectedHelpers() > 0) {
                    assertTrue(sample.reflectedPartitions() >= 2);
                    assertTrue(sample.reflectedHelperNanos() > 0);
                    admitted++;
                }
            }
            return admitted;
        });
        assertTrue(parallel > 0);
    }
}
