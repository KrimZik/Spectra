package com.krimzik.spectra.api;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class FrequencyBroadbandInterferenceTest {
    @Test
    void broadbandPowerUsesIntegratedAmplitudeInsteadOfRepresentativeCarrier() {
        var signal = new FrequencySignal(1000, 2, 0, 300, 100);
        var builder = new FrequencySpectralReception.Builder(signal, 123, 1000, 400, 0);
        builder.add(999, 1, 0, 0);
        builder.add(1001, 1, 0, Math.PI);
        var wave = builder.finish(1);
        assertEquals(0, wave.amplitude(), 1e-12);
        var accumulator = new FrequencyEngine.InterferenceAccumulator(123, 0.1);
        accumulator.addWave(signal, 2, wave.phase(), wave);
        accumulator.addWave(signal, 3, 0, null);
        assertEquals(6.5, accumulator.meanSquareWindow(0.1), 1e-12);
        assertEquals(0, accumulator.sortedCarriers().frequencies().length);
        accumulator.reset(124, 0.1);
        assertEquals(0, accumulator.meanSquareWindow(0.1), 0.0);
    }

    @Test
    void broadbandPowerIsAddedOnceForEveryNarrowbandWindowStrategy() {
        var signal = new FrequencySignal(1000, 2, 0, 300, 100);
        double window = 0.013;
        for (int count : new int[]{1, 8, 64, 1100}) {
            var accumulator = new FrequencyEngine.InterferenceAccumulator(123, window);
            for (int i = 0; i < count; i++) {
                double hz = count == 1100 ? 1000.0 + i * 0.125 : 1000.0 + i;
                accumulator.add(new FrequencySignal(hz, 1, i * 0.1, 300), 0.5, 0.01);
            }
            double narrowband = accumulator.meanSquareWindow(window);
            accumulator.addWave(signal, 2, 0, null);
            assertEquals(narrowband + 2, accumulator.meanSquareWindow(window), 1e-10);
        }
        var invalid = new FrequencyEngine.InterferenceAccumulator(123, window);
        invalid.addWave(signal, Double.NaN, Double.NaN, null);
        assertThrows(IllegalArgumentException.class, () -> invalid.meanSquareWindow(window));
    }
}
