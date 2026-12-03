package com.krimzik.spectra.api;

import com.krimzik.spectra.api.material.WaveReceptionReflection;
import com.krimzik.spectra.api.motion.FrequencyMotionSnapshot;
import com.krimzik.spectra.math.FrequencyDoppler;
import com.krimzik.spectra.math.FrequencyMath;
import com.krimzik.spectra.math.FrequencyResonance;
import com.krimzik.spectra.math.WavePathSolver;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.ApiStatus;

import java.util.ArrayList;
import java.util.List;

@ApiStatus.Internal
public final class FrequencySpectralReception {
    private FrequencySpectralReception() {}

    public static boolean moving(FrequencyMotionSnapshot motion) {
        return motion != null && (motion.vx() != 0.0 || motion.vy() != 0.0 || motion.vz() != 0.0);
    }

    public static FrequencyMotionSnapshot at(Vec3 position, FrequencyMotionSnapshot motion) {
        return new FrequencyMotionSnapshot(position.x, position.y, position.z, motion == null ? 0.0 : motion.vx(), motion == null ? 0.0 : motion.vy(), motion == null ? 0.0 : motion.vz());
    }

    public static double shiftedFrequency(FrequencySignal signal, FrequencyMotionSnapshot from, FrequencyMotionSnapshot to) {
        if (!moving(from) && !moving(to)) return signal.frequencyHz();
        try {
            return FrequencyDoppler.receivedFrequencyHz(signal.frequencyHz(), signal.propagationSpeed(), from, to);
        } catch (IllegalArgumentException exception) {
            return Double.NaN;
        }
    }

    public static double powerFraction(FrequencySignal signal, double shifted, double frequency, double bandwidth, double skirt) {
        if (!Double.isFinite(shifted) || shifted <= 0.0) return 0.0;
        double shiftedBandwidth = signal.bandwidthHz() == 0.0 ? 0.0 : signal.bandwidthHz() * (shifted / signal.frequencyHz());
        if (!Double.isFinite(shiftedBandwidth)) return 0.0;
        return FrequencySpectrum.receivedPowerFraction(shifted, Math.min(shiftedBandwidth, 2.0 * shifted), frequency, bandwidth, skirt);
    }

    record Component(double frequency, double amplitude, double phase) {}

    record Wave(boolean matched, double amplitude, double phase, double directPowerFraction, List<Component> components) {
        double sample(double seconds) {
            if (!Double.isFinite(amplitude)) return Double.NaN;
            double sum = 0.0;
            for (var c : components) sum += FrequencyMath.sampleSine(c.frequency(), c.amplitude(), c.phase(), seconds);
            return sum;
        }

        double sampleAtTick(long tick) {
            if (!Double.isFinite(amplitude)) return Double.NaN;
            double sum = 0.0;
            for (var c : components) sum += FrequencyMath.sampleSineAtTick(c.frequency(), c.amplitude(), c.phase(), tick, 0.0);
            return sum;
        }

        double resonance(double seconds, double natural, double damping) {
            if (!Double.isFinite(amplitude)) return Double.NaN;
            double sum = 0.0;
            for (var c : components) sum += FrequencyResonance.sampleReceived(c.frequency(), c.amplitude(), c.phase(), seconds, 0.0, natural, damping);
            return sum;
        }

        double resonanceAtTick(long tick, double natural, double damping) {
            if (!Double.isFinite(amplitude)) return Double.NaN;
            double sum = 0.0;
            for (var c : components) sum += FrequencyResonance.sampleReceivedAtTick(c.frequency(), c.amplitude(), c.phase(), tick, 0.0, natural, damping);
            return sum;
        }
    }

    static final class Builder {
        private final FrequencySignal signal;
        private final long tick;
        private final double frequency, bandwidth, skirt;
        private final ArrayList<Component> components = new ArrayList<>(4);
        private boolean matched;
        private double real, imaginary;

        Builder(FrequencySignal signal, long tick, double frequency, double bandwidth, double skirt) {
            this.signal = signal;
            this.tick = tick;
            this.frequency = frequency;
            this.bandwidth = bandwidth;
            this.skirt = skirt;
        }

        double gain(double shifted) {
            return powerFraction(signal, shifted, frequency, bandwidth, skirt);
        }

        void add(double shifted, double amplitude, double delay, double phaseOffset) {
            double gain = gain(shifted);
            if (gain <= 0.0) return;
            matched = true;
            if (amplitude == 0.0) return;
            double filtered = amplitude * Math.sqrt(gain);
            double phase = FrequencyMath.phaseAtTime(signal.frequencyHz(), 0.0, phaseOffset, delay);
            real = Math.fma(filtered, Math.cos(phase), real);
            imaginary = Math.fma(filtered, Math.sin(phase), imaginary);
            double shiftedPhase = shifted == signal.frequencyHz() ? phase : phase + FrequencyMath.phaseAtTick(signal.frequencyHz(), tick, 0.0) - FrequencyMath.phaseAtTick(shifted, tick, 0.0);
            components.add(new Component(shifted, filtered, shiftedPhase));
        }

        Wave finish(double directGain) {
            return new Wave(matched, Math.hypot(real, imaginary), Math.atan2(imaginary, real), directGain, List.copyOf(components));
        }
    }

    static Wave evaluate(FrequencySignal signal, long tick, FrequencyMotionSnapshot from, FrequencyMotionSnapshot to, double frequency, double bandwidth, double skirt, double directAmplitude, double delay, WaveReceptionReflection.Capture capture, WavePathSolver.PreparedSurfaces surfaces, int maxPaths) {
        var builder = new Builder(signal, tick, frequency, bandwidth, skirt);
        double shifted = shiftedFrequency(signal, from, to);
        double directGain = builder.gain(shifted);
        if (!Double.isFinite(directAmplitude)) {
            return new Wave(true, Double.NaN, Double.NaN, directGain, List.of());
        }
        builder.add(shifted, directAmplitude, delay, signal.phaseRadians());
        if (capture != null && surfaces != null && surfaces.surfaceCount() != 0 && maxPaths > 1 && signal.bandwidthHz() == 0.0 && signal.amplitude() > 0.0) {
            capture.forEachSpectralReflection(surfaces, from, to, signal, maxPaths, shiftedFrequency -> builder.gain(shiftedFrequency) > 0.0, (x, y, z, shiftedFrequency, amplitude, pathDelay, offset) -> builder.add(shiftedFrequency, amplitude, pathDelay, offset));
        }
        return builder.finish(directGain);
    }
}
