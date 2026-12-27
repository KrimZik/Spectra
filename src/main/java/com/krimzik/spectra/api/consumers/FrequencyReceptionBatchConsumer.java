package com.krimzik.spectra.api.consumers;

import com.krimzik.spectra.api.FrequencyReceptionBatch;

@FunctionalInterface
public interface FrequencyReceptionBatchConsumer {
    void accept(FrequencyReceptionBatch batch);

    @FunctionalInterface
    interface Raw extends FrequencyReceptionBatchConsumer {
        default void unavailable(boolean retrying) {}
    }
}