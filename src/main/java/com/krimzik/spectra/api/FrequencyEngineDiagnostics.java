package com.krimzik.spectra.api;

import com.krimzik.spectra.api.TRx.FrequencyReceiver;
import com.krimzik.spectra.api.consumers.FrequencyReceptionConsumer;

public final class FrequencyEngineDiagnostics {
    private FrequencyEngineDiagnostics() {
    }

    public record ReceptionState(long delivered, long superseded, long staleRetries, long obsoleteRetriesAvoided, int pending) {}

    public static ReceptionState receptionState(FrequencyEngine engine) {
        FrequencyEngine.ReceptionFreshnessDiagnostics freshness = engine.receptionFreshnessDiagnostics();
        return new ReceptionState(freshness.deliveredQueries(), freshness.supersededRequests(), freshness.staleRetries(), freshness.obsoleteRetriesAvoided(), engine.pendingReceptionBatchCount());
    }

    public static void forEachReceivedInRange(FrequencyEngine engine, FrequencyReceiver receiver, double rangeMeters, FrequencyReceptionConsumer consumer) {
        engine.forEachReceivedInRange(receiver, rangeMeters, consumer);
    }
}
