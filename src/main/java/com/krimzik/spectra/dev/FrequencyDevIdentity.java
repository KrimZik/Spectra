package com.krimzik.spectra.dev;

import com.krimzik.spectra.api.TRx.FrequencyEndpoint;

import java.util.UUID;

@org.jetbrains.annotations.ApiStatus.Internal
public final class FrequencyDevIdentity {
    public static final String TAG = "SpectraVisualId";

    private FrequencyDevIdentity() {}

    public static UUID id(FrequencyEndpoint endpoint) {
        if (endpoint == null) return null;
        var transmitter = FrequencyDevTransmitter.visualId(endpoint);
        return transmitter == null ? FrequencyDevReceiver.visualId(endpoint) : transmitter;
    }
}
