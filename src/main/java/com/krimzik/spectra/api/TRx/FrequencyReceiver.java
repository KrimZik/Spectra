package com.krimzik.spectra.api.TRx;

import com.krimzik.spectra.api.FrequencyReceiverProperties;

public interface FrequencyReceiver extends FrequencyEndpoint {
    double tunedFrequencyHz();
    double toleranceHz();

    default FrequencyReceiverProperties receptionProperties() {
        return FrequencyReceiverProperties.DEFAULT;
    }

    default double bandwidthHz() {
        return toleranceHz() * 2.0;
    }

    default double filterSkirtHz() {
        return 0.0;
    }
}