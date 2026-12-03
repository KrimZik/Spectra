package com.krimzik.spectra.api;

import com.krimzik.spectra.api.TRx.FrequencyReceiver;

import java.util.IdentityHashMap;
import com.krimzik.spectra.api.consumers.FrequencyReceptionConsumer;

public final class FrequencyEngineDiagnostics {
    private FrequencyEngineDiagnostics() {}

    public record ReceptionState(long delivered, long superseded, long staleRetries, long obsoleteRetriesAvoided, int pending) {}

    public static final class ProbeTracking {
        public enum InvalidationReason { WORLD_EPOCH, RECEIVER, EMITTER_SET, MATERIAL, EMITTER, WORKER_INVALID, CAPTURE_AGE }
        private final long[][] reasons;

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

    public static void forEachReceivedInRange(FrequencyEngine engine, FrequencyReceiver receiver, double rangeMeters, FrequencyReceptionConsumer consumer) {
        engine.forEachReceivedInRange(receiver, rangeMeters, consumer);
    }
}
