package com.krimzik.spectra.api;

import com.krimzik.spectra.api.TRx.FrequencyEmitter;
import net.minecraft.world.phys.Vec3;

import java.lang.management.ManagementFactory;
import java.lang.management.ThreadMXBean;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.atomic.AtomicLong;

public final class ReceptionPairDiagnostics {
    private static final int MAX_PENDING = 2048;
    private static final ThreadLocal<Timing> CURRENT = new ThreadLocal<>();
    private final ArrayBlockingQueue<Sample> pending = new ArrayBlockingQueue<>(MAX_PENDING);
    private final AtomicLong dropped = new AtomicLong();
    private final ThreadMXBean cpuBean = ManagementFactory.getThreadMXBean();

    private long cpuTime() { return cpuBean.isCurrentThreadCpuTimeSupported() && cpuBean.isThreadCpuTimeEnabled() ? cpuBean.getCurrentThreadCpuTime() : -1L; }

    public enum Stage { DIRECT, GEOMETRY, JOINT_REFLECTION, REFLECTION, DIFFRACTION, OBSTRUCTION, SINGLE_EDGE, COUPLED_EDGE, CROSS_FRAME, REFLECTED_EDGE }

    public enum DiffractionStage { SINGLE, COUPLED, CROSS_FRAME, REFLECTED }

    public record DiffractionCounts(long candidates, long supported, long validated, long offered, long motionRejected, long amplitudeRejected, long materialRejected) {
        private static final DiffractionCounts EMPTY = new DiffractionCounts(0, 0, 0, 0, 0, 0, 0);

        DiffractionCounts plus(DiffractionCounts other) {
            return new DiffractionCounts(candidates + other.candidates, supported + other.supported, validated + other.validated, offered + other.offered, motionRejected + other.motionRejected, amplitudeRejected + other.amplitudeRejected, materialRejected + other.materialRejected);
        }

        DiffractionCounts minus(DiffractionCounts other) {
            return new DiffractionCounts(candidates - other.candidates, supported - other.supported, validated - other.validated, offered - other.offered, motionRejected - other.motionRejected, amplitudeRejected - other.amplitudeRejected, materialRejected - other.materialRejected);
        }
    }

    public record Sample(long capturedTick, int pair, int tasks, FrequencyEmitter emitter, Vec3 source, Vec3 receiver, double frequency, double bandwidth, int surfaces, int planes, int worldEdges, int localEdges, int frames, int obstruction, boolean jointFallback, boolean completed, long totalNanos, long cpuNanos, long[] stageNanos, DiffractionCounts[] diffractionCounts, int diffractionCacheReplays, int selectedDiffractionPaths) {
        public long nanos(Stage stage) { return stageNanos[stage.ordinal()]; }
        public DiffractionCounts diffraction(DiffractionStage stage) {
            var counts = diffractionCounts[stage.ordinal()];
            return counts == null ? DiffractionCounts.EMPTY : counts;
        }
    }

    public static final class Timing implements AutoCloseable {
        private final ReceptionPairDiagnostics owner;
        private final long capturedTick, started = System.nanoTime(), cpuStarted;
        private final int pair, tasks;
        private final FrequencyEmitter emitter;
        private final Vec3 source, receiver;
        private final double frequency, bandwidth;
        private final long[] stageNanos = new long[Stage.values().length];
        private final DiffractionCounts[] diffractionCounts = new DiffractionCounts[DiffractionStage.values().length];
        private DiffractionCounts workspacePrevious = DiffractionCounts.EMPTY;
        private int diffractionCacheReplays, selectedDiffractionPaths = -1;
        private int surfaces, planes, worldEdges = -1, localEdges = -1, frames, obstruction = Integer.MIN_VALUE;
        private boolean jointFallback, completed;

        private Timing(ReceptionPairDiagnostics owner, long capturedTick, int pair, int tasks, FrequencyEmitter emitter, Vec3 source, Vec3 receiver, double frequency, double bandwidth) {
            this.owner = owner;
            this.cpuStarted = owner.cpuTime();
            this.capturedTick = capturedTick;
            this.pair = pair;
            this.tasks = tasks;
            this.emitter = emitter;
            this.source = source;
            this.receiver = receiver;
            this.frequency = frequency;
            this.bandwidth = bandwidth;
        }

        public void geometry(int surfaces, int planes, int frames) {
            this.surfaces = surfaces;
            this.planes = planes;
            this.frames = frames;
        }

        public void worldEdges(int count) { worldEdges = count; }
        public void localEdges(int count) { localEdges = Math.max(0, localEdges) + count; }
        public void obstruction(int value) { obstruction = value; }
        public void jointFallback() { jointFallback = true; }
        public void completed() { completed = true; }
        public void completed(int selectedDiffractionPaths) { this.selectedDiffractionPaths = selectedDiffractionPaths; completed(); }
        public void diffractionCacheReplay() { diffractionCacheReplays++; }

        public void diffraction(DiffractionStage stage, DiffractionCounts counts) {
            int index = stage.ordinal();
            var previous = diffractionCounts[index];
            diffractionCounts[index] = previous == null ? counts : previous.plus(counts);
        }

        public void workspaceStart() { workspacePrevious = DiffractionCounts.EMPTY; }

        public void workspaceDiffraction(DiffractionStage stage, DiffractionCounts current) {
            diffraction(stage, current.minus(workspacePrevious));
            workspacePrevious = current;
        }
        public void record(Stage stage, long start) { stageNanos[stage.ordinal()] += System.nanoTime() - start; }

        @Override
        public void close() {
            if (CURRENT.get() != this) return;
            CURRENT.remove();
            long cpuFinished = owner.cpuTime();
            long cpuNanos = cpuStarted < 0 || cpuFinished < cpuStarted ? -1L : cpuFinished - cpuStarted;
            if (!owner.pending.offer(new Sample(capturedTick, pair, tasks, emitter, source, receiver, frequency, bandwidth, surfaces, planes, worldEdges, localEdges, frames, obstruction, jointFallback, completed, System.nanoTime() - started, cpuNanos, stageNanos, diffractionCounts, diffractionCacheReplays, selectedDiffractionPaths))) owner.dropped.incrementAndGet();
        }
    }

    Timing begin(long capturedTick, int pair, int tasks, FrequencyEmitter emitter, Vec3 source, Vec3 receiver, double frequency, double bandwidth) {
        if (CURRENT.get() != null) return null;
        var timing = new Timing(this, capturedTick, pair, tasks, emitter, source, receiver, frequency, bandwidth);
        CURRENT.set(timing);
        return timing;
    }

    public static Timing current() { return CURRENT.get(); }
    public Sample poll() { return pending.poll(); }
    public long dropped() { return dropped.get(); }
}
