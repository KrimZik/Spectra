package com.krimzik.spectra.api.TRx;

import com.krimzik.spectra.api.FrequencySignal;

public interface FrequencyEmitter extends FrequencyEndpoint {
    FrequencySignal signal();
    default boolean hasFixedWorldPosition() {
        return false;
    }
    default boolean isEmitting() {
        return true;
    }
}