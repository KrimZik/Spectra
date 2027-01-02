package com.krimzik.spectra.api.material;

import com.krimzik.spectra.api.ReceptionPairDiagnostics;
import com.krimzik.spectra.api.ReceptionPairParallelism;
import com.krimzik.spectra.api.motion.FrequencyMotionSnapshot;
import com.krimzik.spectra.math.WavePathGeometry.Point;
import com.krimzik.spectra.math.WavePathSolver;

import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

final class WaveReflectedDiffractionParallel {
    private static final ThreadLocal<WaveDiffractionPairs.Workspace> WORKSPACE = ThreadLocal.withInitial(WaveDiffractionPairs.Workspace::new);

    private WaveReflectedDiffractionParallel() {}

    static boolean visit(List<WaveMaterialGeometry.DiffractionEdge> edges, WavePathSolver.PreparedSurfaces surfaces, Point source, Point receiver, double frequency, double speed, double scale, double amplitude, double phase, WaveDiffractionPaths.AirLeg legs, WaveArrivalSelection selection, WaveDiffractionPairs.Workspace workspace, FrequencyMotionSnapshot tx, FrequencyMotionSnapshot rx, ReceptionPairParallelism.FrequencyMatch matches, WaveDiffractionPaths.ReflectorMotion reflectorMotion, int firstPlane, int endPlane) {
        int helpers = ReceptionPairParallelism.available();
        if (helpers < 2) return false;
        var factory = legs.partitionLegs();
        if (factory == null) return false;
        int planes = endPlane - firstPlane;
        int partitions = Math.min(helpers + 1, planes / 16);
        if (partitions < 2) return false;
        var output = new Partition[partitions];
        int limit = selection.maxPaths();
        double cutoff = selection.minimumAmplitude();
        var sharedCutoff = new AtomicLong(Double.doubleToRawLongBits(cutoff));
        var parent = Thread.currentThread();
        var timing = ReceptionPairDiagnostics.current();
        var parallel = ReceptionPairParallelism.run(partitions, helpers, timing != null, index -> {
            var part = new Partition(limit, frequency, cutoff, sharedCutoff);
            var local = WORKSPACE.get();
            local.resetProfile();
            int from = firstPlane + (int) ((long) planes * index / partitions);
            int to = firstPlane + (int) ((long) planes * (index + 1) / partitions);
            if (Thread.currentThread() == parent) {
                WaveDiffractionPaths.visitDenseReflectedWorld(edges, surfaces, source, receiver, frequency, speed, scale, amplitude, phase, legs, part, local, tx, rx, matches::parallelTest, reflectorMotion, from, to);
            } else try (var fork = factory.get()) {
                WaveDiffractionPaths.visitDenseReflectedWorld(edges, surfaces, source, receiver, frequency, speed, scale, amplitude, phase, fork, part, local, tx, rx, matches::parallelTest, reflectorMotion, from, to);
            }
            part.counts(local);
            output[index] = part;
        });
        if (parallel == null) return false;
        for (var part : output) part.replay(selection, workspace);
        if (timing != null) timing.parallelReflected(parallel);
        return true;
    }

    private record Arrival(double frequency, double amplitude, double delay, double phase, Point bounce, Point edge, boolean reverse) {}

    private static final class Partition extends WaveArrivalSelection {
        private final double cutoff;
        private final AtomicLong sharedCutoff;
        private final Arrival[] arrivals = new Arrival[7];
        private long candidates, supported, validated, offered, motionRejected, amplitudeRejected, materialRejected;

        Partition(int limit, double frequency, double cutoff, AtomicLong sharedCutoff) {
            this.cutoff = cutoff;
            this.sharedCutoff = sharedCutoff;
            reset(limit, frequency);
        }

        @Override
        public double minimumAmplitude() { return Math.max(Math.max(cutoff, super.minimumAmplitude()), Math.nextDown(Double.longBitsToDouble(sharedCutoff.get()))); }

        @Override
        void acceptMixed(double frequency, double amplitude, double delay, double phase, Point bounce, Point edge, boolean reverse) {
            int slot = insert(frequency, amplitude, delay, phase);
            if (slot < 0) return;
            System.arraycopy(arrivals, slot, arrivals, slot + 1, size() - slot - 1);
            arrivals[slot] = new Arrival(frequency, amplitude, delay, phase, bounce, edge, reverse);
            long local = Double.doubleToRawLongBits(super.minimumAmplitude());
            for (long previous; local > (previous = sharedCutoff.get()) && !sharedCutoff.compareAndSet(previous, local);) {}
        }

        void counts(WaveDiffractionPairs.Workspace workspace) {
            candidates = workspace.candidates;
            supported = workspace.supported;
            validated = workspace.validated;
            offered = workspace.offered;
            motionRejected = workspace.motionRejected;
            amplitudeRejected = workspace.amplitudeRejected;
            materialRejected = workspace.materialRejected;
        }

        void replay(WaveArrivalSelection selection, WaveDiffractionPairs.Workspace workspace) {
            for (int i = 0; i < size(); i++) {
                var arrival = arrivals[i];
                selection.acceptMixed(arrival.frequency(), arrival.amplitude(), arrival.delay(), arrival.phase(), arrival.bounce(), arrival.edge(), arrival.reverse());
            }
            workspace.candidates += candidates;
            workspace.supported += supported;
            workspace.validated += validated;
            workspace.offered += offered;
            workspace.motionRejected += motionRejected;
            workspace.amplitudeRejected += amplitudeRejected;
            workspace.materialRejected += materialRejected;
        }
    }
}
