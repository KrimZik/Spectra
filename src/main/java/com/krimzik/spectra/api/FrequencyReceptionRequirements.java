package com.krimzik.spectra.api;

import com.krimzik.spectra.api.TRx.FrequencyReceiver;
import com.krimzik.spectra.api.material.FrequencyMaterialConfig;

record FrequencyReceptionRequirements(double minimumPower, double minimumRatio, double antennaGain, double noisePower) {
    static FrequencyReceptionRequirements capture(FrequencyReceiver receiver, double bandwidthHz, double skirtHz) {
        FrequencyReceiverProperties properties = receiver.receptionProperties();
        if (properties == null) properties = FrequencyReceiverProperties.DEFAULT;
        return properties.capture(bandwidthHz, skirtHz, FrequencyMaterialConfig.environmentalNoise());
    }

    FrequencyReceptionRequirements withNoisePower(double power) {
        return new FrequencyReceptionRequirements(minimumPower, minimumRatio, antennaGain, power);
    }
}