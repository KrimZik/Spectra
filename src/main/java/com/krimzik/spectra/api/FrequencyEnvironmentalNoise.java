package com.krimzik.spectra.api;

public enum FrequencyEnvironmentalNoise {
    NORMAL(1.0),
    ELEVATED(10.0),
    HIGH(100.0),
    EXTREME(1000.0);

    private final double additionalNoisePerHz;

    FrequencyEnvironmentalNoise(double externalNoiseRatio) {
        additionalNoisePerHz = FrequencyPower.thermalNoiseWatts(1.0, 0.0) * (externalNoiseRatio - 1.0);
    }

    double additionalNoisePerHz() {
        return additionalNoisePerHz;
    }
}