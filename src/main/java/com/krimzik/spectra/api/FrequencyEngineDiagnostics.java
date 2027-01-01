package com.krimzik.spectra.api;

import com.krimzik.spectra.api.TRx.FrequencyReceiver;

import java.lang.management.ManagementFactory;
import java.lang.management.ThreadMXBean;
import java.util.IdentityHashMap;
import java.util.Locale;
import com.krimzik.spectra.api.consumers.FrequencyReceptionConsumer;

public final class FrequencyEngineDiagnostics {
    private FrequencyEngineDiagnostics() {}

    public record ReceptionState(long delivered, long superseded, long staleRetries, long obsoleteRetriesAvoided, int pending) {}

    public record PipelineState(long batches, long pairs, long receivers, long preparationNanos, long queueNanos, long computeNanos, long readyNanos, long workerNanos, long mainNanos, long budgetDeferrals, long expiredBatches, long skippedPairs, long exhaustedRequests, long reusedPairs, long sharedReceiverPairs) {
        public String summarySince(PipelineState before) {
            long count = batches - before.batches;
            long paths = pairs - before.pairs;
            long queries = receivers - before.receivers;
            long worker = workerNanos - before.workerNanos;
            long compute = computeNanos - before.computeNanos;
            double inverse = 1.0e-6 / Math.max(1L, count);
            return String.format(Locale.ROOT, "batches=%d scheduledPairs=%d receivers=%d avgBatchPairs=%.1f avgBatchReceivers=%.1f avgPrepareToDispatchMs=%.3f avgQueueMs=%.3f avgComputeSpanMs=%.3f avgReadyWaitMs=%.3f workerMs=%.3f workerNsPerScheduledPair=%.3f effectiveWorkersPerBatch=%.2f mainMs=%.3f budgetDeferrals=%d expiredMotionBatches=%d skippedPairs=%d exhaustedRequests=%d reusedPairs=%d sharedReceiverPairs=%d", count, paths, queries, paths / (double) Math.max(1L, count), queries / (double) Math.max(1L, count), (preparationNanos - before.preparationNanos) * inverse, (queueNanos - before.queueNanos) * inverse, compute * inverse, (readyNanos - before.readyNanos) * inverse, worker * 1.0e-6, worker / (double) Math.max(1L, paths), worker / (double) Math.max(1L, compute), (mainNanos - before.mainNanos) * 1.0e-6, budgetDeferrals - before.budgetDeferrals, expiredBatches - before.expiredBatches, skippedPairs - before.skippedPairs, exhaustedRequests - before.exhaustedRequests, reusedPairs - before.reusedPairs, sharedReceiverPairs - before.sharedReceiverPairs);
        }
    }

    public static PipelineState receptionPipelineState(FrequencyEngine engine) {
        return engine.receptionPipelineState();
    }

    public static String jointPathCacheSummary(FrequencyEngine engine) {
        return engine.jointPathCacheSummary();
    }

    public static final class BudgetWindow {
        private final long startTick;
        private long tick = Long.MIN_VALUE;
        private long peakNanos, spentNanos;
        private long prepareNanos, snapshotNanos, validationNanos, deliveryNanos, syncNanos;
        private long peakTick, peakPrepareNanos, peakSnapshotNanos, peakValidationNanos, peakDeliveryNanos, peakSyncNanos;
        private int activeTicks, overBudgetTicks, overFiveMsTicks;
        private final ThreadMXBean cpuBean;
        private long dispatchNanos, reflectionNanos, frameCollectNanos, inputNanos, boundsNanos, cpuNanos;
        private long peakDispatchNanos, peakReflectionNanos, peakFrameCollectNanos, peakInputNanos, peakBoundsNanos, peakCpuNanos;
        private boolean cpuAvailable = true, peakCpuAvailable;

        private static ThreadMXBean currentCpuBean() {
            ThreadMXBean bean = ManagementFactory.getThreadMXBean();
            return bean.isCurrentThreadCpuTimeSupported() && bean.isThreadCpuTimeEnabled() ? bean : null;
        }

        long cpuTime() { return cpuBean == null ? -1L : cpuBean.getCurrentThreadCpuTime(); }

        BudgetWindow(long startTick) {
            this.startTick = startTick;
            cpuBean = currentCpuBean();
        }

        void record(long gameTick, long totalNanos, long budgetNanos, long prepare, long snapshot, long validation, long delivery, long sync) {
            record(gameTick, totalNanos, budgetNanos, prepare, snapshot, validation, delivery, sync, 0L, 0L, 0L, 0L, 0L, -1L);
        }

        void record(long gameTick, long totalNanos, long budgetNanos, long prepare, long snapshot, long validation, long delivery, long sync, long dispatch, long reflection, long frameCollect, long input, long bounds, long cpu) {
            if (gameTick <= startTick) return;
            if (tick != gameTick) {
                tick = gameTick;
                spentNanos = 0L;
                prepareNanos = snapshotNanos = validationNanos = deliveryNanos = syncNanos = 0L;
                dispatchNanos = reflectionNanos = frameCollectNanos = inputNanos = boundsNanos = cpuNanos = 0L;
                cpuAvailable = true;
                activeTicks++;
            }

            if (spentNanos <= budgetNanos && totalNanos > budgetNanos) overBudgetTicks++;
            if (spentNanos <= 5_000_000L && totalNanos > 5_000_000L) overFiveMsTicks++;
            spentNanos = totalNanos;
            prepareNanos += prepare;
            snapshotNanos += snapshot;
            validationNanos += validation;
            deliveryNanos += delivery;
            syncNanos += sync;
            dispatchNanos += dispatch;
            reflectionNanos += reflection;
            frameCollectNanos += frameCollect;
            inputNanos += input;
            boundsNanos += bounds;
            cpuAvailable &= cpu >= 0L;
            if (cpu >= 0L) cpuNanos += cpu;
            if (totalNanos > peakNanos) {
                peakNanos = totalNanos;
                peakTick = gameTick;
                peakPrepareNanos = prepareNanos;
                peakSnapshotNanos = snapshotNanos;
                peakValidationNanos = validationNanos;
                peakDeliveryNanos = deliveryNanos;
                peakSyncNanos = syncNanos;
                peakDispatchNanos = dispatchNanos;
                peakReflectionNanos = reflectionNanos;
                peakFrameCollectNanos = frameCollectNanos;
                peakInputNanos = inputNanos;
                peakBoundsNanos = boundsNanos;
                peakCpuNanos = cpuNanos;
                peakCpuAvailable = cpuAvailable;
            }
        }

        public String peakBreakdown() {
            long measured = peakPrepareNanos + peakSnapshotNanos + peakValidationNanos + peakDeliveryNanos + peakSyncNanos;
            return String.format(Locale.ROOT, "gameTick=%d prepareMs=%.3f snapshotMs=%.3f validationMs=%.3f deliveryMs=%.3f synchronousMs=%.3f otherMs=%.3f", peakTick, peakPrepareNanos * 1.0e-6, peakSnapshotNanos * 1.0e-6, peakValidationNanos * 1.0e-6, peakDeliveryNanos * 1.0e-6, peakSyncNanos * 1.0e-6, Math.max(0L, peakNanos - measured) * 1.0e-6);
        }

        public String peakExecutionBreakdown() {
            long dispatchOther = Math.max(0L, peakDispatchNanos - peakPrepareNanos - peakSnapshotNanos - peakReflectionNanos - peakInputNanos - peakBoundsNanos);
            long measured = peakPrepareNanos + peakSnapshotNanos + peakValidationNanos + peakDeliveryNanos + peakSyncNanos + peakReflectionNanos + peakFrameCollectNanos + peakInputNanos + peakBoundsNanos + dispatchOther;
            return String.format(Locale.ROOT, "gameTick=%d dispatchMs=%.3f dispatchOtherMs=%.3f reflectionCaptureMs=%.3f frameCollectMs=%.3f inputBuildMs=%.3f boundsMs=%.3f remainingMs=%.3f cpuMs=%s nonCpuMs=%s", peakTick, peakDispatchNanos * 1.0e-6, dispatchOther * 1.0e-6, peakReflectionNanos * 1.0e-6, peakFrameCollectNanos * 1.0e-6, peakInputNanos * 1.0e-6, peakBoundsNanos * 1.0e-6, Math.max(0L, peakNanos - measured) * 1.0e-6, peakCpuAvailable ? String.format(Locale.ROOT, "%.3f", peakCpuNanos * 1.0e-6) : "unavailable", peakCpuAvailable ? String.format(Locale.ROOT, "%.3f", Math.max(0L, peakNanos - peakCpuNanos) * 1.0e-6) : "unavailable");
        }

        public String summary() {
            return String.format(Locale.ROOT, "activeTicks=%d peakReceptionMainMs=%.3f overEngineBudgetTicks=%d overFiveMsTicks=%d", activeTicks, peakNanos * 1.0e-6, overBudgetTicks, overFiveMsTicks);
        }
    }

    public static BudgetWindow startBudgetTracking(FrequencyEngine engine, long startTick) {
        engine.checkRunning();
        if (engine.receptionBudgetWindow != null) throw new IllegalStateException("Reception budget tracking already active");
        var window = new BudgetWindow(startTick);
        engine.receptionBudgetWindow = window;
        return window;
    }

    public static void stopBudgetTracking(FrequencyEngine engine, BudgetWindow window) {
        if (engine.receptionBudgetWindow == window) engine.receptionBudgetWindow = null;
    }

    public static String materialCacheSummary(FrequencyEngine engine) {
        var stats = engine.materialCacheStats();
        return "hits=" + stats.cacheHits() + " misses=" + stats.coldMisses() + " traceBuilds=" + stats.traceBuilds() + " rulesInvalidations=" + stats.rulesInvalidations() + " sectionInvalidations=" + stats.sectionInvalidations() + " failedTraces=" + stats.failedTraces() + " evictions=" + stats.evictions() + " entries=" + stats.entries();
    }

    public static String reflectionCacheSummary(FrequencyEngine engine) {
        return engine.stationaryReflectionCacheStats().summary();
    }

    public static final class ProbeTracking {
        public enum InvalidationReason { WORLD_EPOCH, RECEIVER, EMITTER_SET, MATERIAL, EMITTER, WORKER_INVALID, CAPTURE_AGE }
        private final long[][] reasons;
        private ReceptionPairDiagnostics pairDiagnostics;

        private final IdentityHashMap<FrequencyReceiver, Integer> indices;
        private final long[] prepared;
        private final long[] delivered;
        private final long[] invalidated;
        private final long[] avoided;
        private final long[] retried;

        private ProbeTracking(FrequencyReceiver[] receivers) {
            indices = new IdentityHashMap<>(receivers.length);
            prepared = new long[receivers.length];
            delivered = new long[receivers.length];
            invalidated = new long[receivers.length];
            avoided = new long[receivers.length];
            retried = new long[receivers.length];
            reasons = new long[InvalidationReason.values().length][receivers.length];
            for (int i = 0; i < receivers.length; i++) {
                if (indices.put(receivers[i], i) != null) throw new IllegalArgumentException("Duplicate probe receiver");
            }
        }

        void prepared(FrequencyReceiver receiver) {
            Integer index = indices.get(receiver);
            if (index != null) prepared[index]++;
        }

        void delivered(FrequencyReceiver receiver) {
            Integer index = indices.get(receiver);
            if (index != null) delivered[index]++;
        }

        void invalidated(FrequencyReceiver receiver) {
            Integer index = indices.get(receiver);
            if (index != null) invalidated[index]++;
        }

        void avoided(FrequencyReceiver receiver) {
            Integer index = indices.get(receiver);
            if (index != null) avoided[index]++;
        }

        void retried(FrequencyReceiver receiver) {
            Integer index = indices.get(receiver);
            if (index != null) retried[index]++;
        }

        void invalidationReason(FrequencyReceiver receiver, InvalidationReason reason) {
            Integer index = indices.get(receiver);
            if (index != null) reasons[reason.ordinal()][index]++;
        }

        public ReceptionPairDiagnostics enablePairDiagnostics() {
            if (pairDiagnostics == null) pairDiagnostics = new ReceptionPairDiagnostics();
            return pairDiagnostics;
        }

        ReceptionPairDiagnostics pairDiagnostics(FrequencyReceiver receiver) { return indices.containsKey(receiver) ? pairDiagnostics : null; }

        public long[] reasonCounts(InvalidationReason reason) { return reasons[reason.ordinal()].clone(); }
        public long[] preparedCounts() { return prepared.clone(); }
        public long[] deliveredCounts() { return delivered.clone(); }
        public long[] invalidatedCounts() { return invalidated.clone(); }
        public long[] avoidedCounts() { return avoided.clone(); }
        public long[] retriedCounts() { return retried.clone(); }
    }

    public static ProbeTracking startProbeTracking(FrequencyEngine engine, FrequencyReceiver[] receivers) {
        if (engine.receptionProbeTracking != null) throw new IllegalStateException("Reception probe tracking already active");
        engine.checkRunning();
        ProbeTracking tracking = new ProbeTracking(receivers);
        engine.receptionProbeTracking = tracking;
        return tracking;
    }

    public static void stopProbeTracking(FrequencyEngine engine, ProbeTracking tracking) {
        if (engine.receptionProbeTracking == tracking) engine.receptionProbeTracking = null;
    }

    public static ReceptionState receptionState(FrequencyEngine engine) {
        FrequencyEngine.ReceptionFreshnessDiagnostics freshness = engine.receptionFreshnessDiagnostics();
        return new ReceptionState(freshness.deliveredQueries(), freshness.supersededRequests(), freshness.staleRetries(), freshness.obsoleteRetriesAvoided(), engine.pendingReceptionBatchCount());
    }

    public static void receiveSynchronouslyInRange(FrequencyEngine engine, FrequencyReceiver receiver, double rangeMeters, FrequencyReceptionConsumer consumer) {
        engine.forEachReceivedInRange(receiver, rangeMeters, consumer);
    }
}
