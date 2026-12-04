package com.krimzik.spectra.api;

import com.krimzik.spectra.math.FrequencyMath;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class FrequencySpectralReuseTest {
    @Test
    void cachedGainAndSourceTickPhasePreserveMixedArrivalMath() {
        long tick = 1234567;
        var signal = new FrequencySignal(915000127, 1, 0.3, 299792458);
        var builder = new FrequencySpectralReception.Builder(signal, tick, signal.frequencyHz(), 100, 200);
        double[] frequencies = {signal.frequencyHz(), signal.frequencyHz() + 100, signal.frequencyHz(), signal.frequencyHz() - 200, signal.frequencyHz() + 100};
        double real = 0, imaginary = 0;
        for (int i = 0; i < frequencies.length; i++) {
            double f = frequencies[i], amplitude = 0.2 / (i + 1), delay = (3.0 + i) / signal.propagationSpeed(), phaseOffset = signal.phaseRadians() + (i % 2 == 0 ? 0 : Math.PI);
            double gain = FrequencySpectralReception.powerFraction(signal, f, signal.frequencyHz(), 100, 200);
            assertEquals(gain, builder.gain(f), 0.0);
            builder.add(f, amplitude, delay, phaseOffset);
            double phase = FrequencyMath.phaseAtTime(signal.frequencyHz(), 0, phaseOffset, delay);
            double filtered = amplitude * Math.sqrt(gain);
            real = Math.fma(filtered, Math.cos(phase), real);
            imaginary = Math.fma(filtered, Math.sin(phase), imaginary);
        }
        var wave = builder.finish(builder.gain(signal.frequencyHz()));
        assertEquals(Math.hypot(real, imaginary), wave.amplitude(), 0.0);
        assertEquals(Math.atan2(imaginary, real), wave.phase(), 0.0);
        for (int i = 0; i < frequencies.length; i++) {
            double offset = signal.phaseRadians() + (i % 2 == 0 ? 0 : Math.PI);
            double phase = FrequencyMath.phaseAtTime(signal.frequencyHz(), 0, offset, (3.0 + i) / signal.propagationSpeed());
            if (frequencies[i] != signal.frequencyHz()) phase = phase + FrequencyMath.phaseAtTick(signal.frequencyHz(), tick, 0) - FrequencyMath.phaseAtTick(frequencies[i], tick, 0);
            assertEquals(phase, wave.components().get(i).phase(), 0.0);
        }
    }
}