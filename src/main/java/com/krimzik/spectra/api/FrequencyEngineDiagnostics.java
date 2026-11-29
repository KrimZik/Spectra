package com.krimzik.spectra.api;

import com.krimzik.spectra.api.TRx.FrequencyReceiver;
import com.krimzik.spectra.api.consumers.FrequencyReceptionConsumer;

public final class FrequencyEngineDiagnostics {
    private FrequencyEngineDiagnostics() {
    }

    public static void forEachReceivedInRange(FrequencyEngine engine, FrequencyReceiver receiver, double rangeMeters, FrequencyReceptionConsumer consumer) {
        engine.forEachReceivedInRange(receiver, rangeMeters, consumer);
    }
}