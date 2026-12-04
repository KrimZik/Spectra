package com.krimzik.spectra.api;

import com.krimzik.spectra.math.FrequencyMath;
import com.krimzik.spectra.math.FrequencyResonance;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class FrequencyPackedSpectralTest {
    @Test
    void finishedComponentsAreIndependentOfLaterBuilderChanges() {
        var signal = new FrequencySignal(1000, 1, 0.3, 300);
        var builder = new FrequencySpectralReception.Builder(signal, 123, 1000, 200, 0, 1);
        var empty = builder.finish(1);
        assertEquals(0, empty.components().size());
        builder.add(1000, 0.5, 0.01, 0.2);
        var first = builder.finish(1);
        var saved = List.copyOf(first.components());
        double sample = first.sampleAtTick(123);
        for (int i = 0; i < 12; i++) builder.add(1000 + i, 0.2, 0.02, 0.4);
        var second = builder.finish(1);
        assertEquals(13, second.components().size());
        assertEquals(saved, first.components());
        assertEquals(sample, first.sampleAtTick(123), 0.0);
        assertEquals(0, empty.components().size());
        assertThrows(UnsupportedOperationException.class, () -> first.components().set(0, second.components().get(0)));
        assertThrows(IndexOutOfBoundsException.class, () -> first.components().get(1));
    }

    @Test
    void packedSamplingAndResonancePreserveComponentOrder() {
        var signal = new FrequencySignal(1000, 1, 0.3, 300);
        var builder = new FrequencySpectralReception.Builder(signal, 123, 1000, 200, 0, 8);
        for (int i = 0; i < 8; i++) builder.add(1000 + i, 0.2 / (i + 1), 0.01 * i, 0.4);
        var wave = builder.finish(1);
        var components = new ArrayList<>(wave.components());
        double seconds = 7.25, natural = 1000, damping = 0.1;
        long tick = 145;
        double timeSample = 0, tickSample = 0, timeResonance = 0, tickResonance = 0;
        for (var c : components) {
            timeSample += FrequencyMath.sampleSine(c.frequency(), c.amplitude(), c.phase(), seconds);
            tickSample += FrequencyMath.sampleSineAtTick(c.frequency(), c.amplitude(), c.phase(), tick, 0);
            timeResonance += FrequencyResonance.sampleReceived(c.frequency(), c.amplitude(), c.phase(), seconds, 0, natural, damping);
            tickResonance += FrequencyResonance.sampleReceivedAtTick(c.frequency(), c.amplitude(), c.phase(), tick, 0, natural, damping);
        }
        assertEquals(timeSample, wave.sample(seconds), 0.0);
        assertEquals(tickSample, wave.sampleAtTick(tick), 0.0);
        assertEquals(timeResonance, wave.resonance(seconds, natural, damping), 0.0);
        assertEquals(tickResonance, wave.resonanceAtTick(tick, natural, damping), 0.0);
    }
}