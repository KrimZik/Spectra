package com.krimzik.spectra.api.TRx;

public interface FrequencyReceiver extends FrequencyEndpoint {
    double tunedFrequencyHz();
    double toleranceHz();

    default double bandwidthHz() {
        return toleranceHz() * 2.0;
    }

    default double filterSkirtHz() {
        return 0.0;
    }
}