package com.krimzik.spectra.api;

import com.krimzik.spectra.api.material.WaveReceptionReflection;
import com.krimzik.spectra.api.motion.FrequencyMotionSnapshot;
import com.krimzik.spectra.math.FrequencyDoppler;
import com.krimzik.spectra.math.FrequencyMath;
import com.krimzik.spectra.math.FrequencyResonance;
import com.krimzik.spectra.math.WavePathSolver;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.ApiStatus;

import java.util.AbstractList;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Objects;
import java.util.RandomAccess;
import java.util.function.DoublePredicate;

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

    record Component(double frequency, double amplitude, double phase, double delay) {}

    static final class PackedComponents extends AbstractList<Component> implements RandomAccess {
        private static final PackedComponents EMPTY = new PackedComponents(new double[0], 0);
        private final double[] values;
        private final int size;

        private PackedComponents(double[] values, int size) {
            this.values = values;
            this.size = size;
        }

        @Override
        public int size() { return size; }

        double frequency(int index) { return values[index * 4]; }
        double amplitude(int index) { return values[index * 4 + 1]; }
        double phase(int index) { return values[index * 4 + 2]; }

        double delay(int index) { return values[index * 4 + 3]; }

        @Override
        public Component get(int index) {
            Objects.checkIndex(index, size);
            return new Component(frequency(index), amplitude(index), phase(index), delay(index));
        }
    }

    record Wave(boolean matched, double amplitude, double phase, double directPowerFraction, PackedComponents components, long referenceTick) {
        FrequencyArrivalSnapshot snapshot(FrequencySignal signal) {
            var arrivals = new ArrayList<FrequencyArrivalSnapshot.Arrival>(components.size());
            for (int i = 0; i < components.size(); i++) {
                double frequency = components.frequency(i);
                double bandwidth = Math.min(signal.bandwidthHz() * (frequency / signal.frequencyHz()), 2.0 * frequency);
                double capturePhase = FrequencyMath.phaseAtTick(frequency, referenceTick, components.phase(i));
                arrivals.add(new FrequencyArrivalSnapshot.Arrival(frequency, bandwidth, components.amplitude(i), components.delay(i), capturePhase));
            }
            return new FrequencyArrivalSnapshot(referenceTick, amplitude, signal.bandwidthHz() > 0.0, arrivals);
        }

        double sample(double seconds) {
            if (!Double.isFinite(amplitude)) return Double.NaN;
            double sum = 0.0;
            for (int i = 0; i < components.size(); i++) sum += FrequencyMath.sampleSine(components.frequency(i), components.amplitude(i), components.phase(i), seconds);
            return sum;
        }

        double sampleAtTick(long tick) {
            if (!Double.isFinite(amplitude)) return Double.NaN;
            double sum = 0.0;
            for (int i = 0; i < components.size(); i++) sum += FrequencyMath.sampleSineAtTick(components.frequency(i), components.amplitude(i), components.phase(i), tick, 0.0);
            return sum;
        }

        double resonance(double seconds, double natural, double damping) {
            if (!Double.isFinite(amplitude)) return Double.NaN;
            double sum = 0.0;
            for (int i = 0; i < components.size(); i++) sum += FrequencyResonance.sampleReceived(components.frequency(i), components.amplitude(i), components.phase(i), seconds, 0.0, natural, damping);
            return sum;
        }

        double resonanceAtTick(long tick, double natural, double damping) {
            if (!Double.isFinite(amplitude)) return Double.NaN;
            double sum = 0.0;
            for (int i = 0; i < components.size(); i++) sum += FrequencyResonance.sampleReceivedAtTick(components.frequency(i), components.amplitude(i), components.phase(i), tick, 0.0, natural, damping);
            return sum;
        }
    }

    static final class Builder {
        private final FrequencySignal signal;
        private final long tick;
        private final double frequency, bandwidth, skirt;
        private final int expectedPaths;
        private double[] components;
        private int componentCount;
        private boolean shared;
        private boolean matched;
        private double real, imaginary;
        private double sourceGain = Double.NaN, sourceTickPhase = Double.NaN;

        Builder(FrequencySignal signal, long tick, double frequency, double bandwidth, double skirt) {
            this(signal, tick, frequency, bandwidth, skirt, 4);
        }

        Builder(FrequencySignal signal, long tick, double frequency, double bandwidth, double skirt, int expectedPaths) {
            this.expectedPaths = Math.max(1, Math.min(8, expectedPaths));
            this.signal = signal;
            this.tick = tick;
            this.frequency = frequency;
            this.bandwidth = bandwidth;
            this.skirt = skirt;
        }

        double gain(double shifted) {
            if (shifted != signal.frequencyHz()) return powerFraction(signal, shifted, frequency, bandwidth, skirt);
            if (Double.isNaN(sourceGain)) sourceGain = powerFraction(signal, shifted, frequency, bandwidth, skirt);
            return sourceGain;
        }

        private boolean matchesParallel(double shifted) {
            return powerFraction(signal, shifted, frequency, bandwidth, skirt) > 0.0;
        }

        void add(double shifted, double amplitude, double delay, double phaseOffset) {
            addWithGain(shifted, amplitude, delay, phaseOffset, gain(shifted));
        }

        void addWithGain(double shifted, double amplitude, double delay, double phaseOffset, double gain) {
            if (gain <= 0.0) return;
            matched = true;
            if (amplitude == 0.0) return;
            double filtered = amplitude * Math.sqrt(gain);
            double phase = FrequencyMath.phaseAtTime(signal.frequencyHz(), 0.0, phaseOffset, delay);
            real = Math.fma(filtered, Math.cos(phase), real);
            imaginary = Math.fma(filtered, Math.sin(phase), imaginary);
            double shiftedPhase = phase;
            if (shifted != signal.frequencyHz()) {
                if (Double.isNaN(sourceTickPhase)) sourceTickPhase = FrequencyMath.phaseAtTick(signal.frequencyHz(), tick, 0.0);
                shiftedPhase = phase + sourceTickPhase - FrequencyMath.phaseAtTick(shifted, tick, 0.0);
            }
            int offset = componentCount * 4;
            if (components == null) components = new double[expectedPaths * 4];
            else if (offset == components.length || shared) {
                int capacity = offset == components.length ? (componentCount + Math.max(1, componentCount / 2)) * 4 : components.length;
                components = Arrays.copyOf(components, capacity);
                shared = false;
            }
            components[offset] = shifted;
            components[offset + 1] = filtered;
            components[offset + 2] = shiftedPhase;
            components[offset + 3] = delay;
            componentCount++;
        }

        Wave finish(double directGain) {
            var packed = componentCount == 0 ? PackedComponents.EMPTY : new PackedComponents(components, componentCount);
            shared = componentCount != 0;
            return new Wave(matched, Math.hypot(real, imaginary), Math.atan2(imaginary, real), directGain, packed, tick);
        }
    }

    static Wave evaluate(FrequencySignal signal, long tick, FrequencyMotionSnapshot from, FrequencyMotionSnapshot to, double frequency, double bandwidth, double skirt, double directAmplitude, double delay, WaveReceptionReflection.Capture capture, WavePathSolver.PreparedSurfaces surfaces, int maxPaths) {
        return evaluate(signal, tick, from, to, frequency, bandwidth, skirt, directAmplitude, delay, shiftedFrequency(signal, from, to), capture, surfaces, maxPaths, false);
    }

    static Wave evaluate(FrequencySignal signal, long tick, FrequencyMotionSnapshot from, FrequencyMotionSnapshot to, double frequency, double bandwidth, double skirt, double directAmplitude, double delay, double shifted, WaveReceptionReflection.Capture capture, WavePathSolver.PreparedSurfaces surfaces, int maxPaths, boolean refraction) {
        boolean reflected = capture != null && surfaces != null && (surfaces.surfaceCount() != 0 || capture.diffractionEnabled()) && maxPaths > 1
                && signal.bandwidthHz() == 0.0 && signal.amplitude() > 0.0;
        var builder = new Builder(signal, tick, frequency, bandwidth, skirt, reflected ? maxPaths : 1);
        double directGain = builder.gain(shifted);
        if (!Double.isFinite(directAmplitude)) {
            return new Wave(true, Double.NaN, Double.NaN, directGain, PackedComponents.EMPTY, tick);
        }

        builder.addWithGain(shifted, directAmplitude, delay, signal.phaseRadians(), directGain);
        if (reflected) {
            if (capture.diffractionEnabled()) {
                DoublePredicate matches = moving(to) && ReceptionPairParallelism.available() >= 2 ? new ReceptionPairParallelism.FrequencyMatch() {
                    @Override
                    public boolean test(double shiftedFrequency) { return builder.gain(shiftedFrequency) > 0.0; }
                    @Override
                    public boolean parallelTest(double shiftedFrequency) { return builder.matchesParallel(shiftedFrequency); }
                } : shiftedFrequency -> builder.gain(shiftedFrequency) > 0.0;
                if (capture.forEachReceptionDiffractionComponent(from, to, signal, maxPaths, refraction, matches, builder::add)) return builder.finish(directGain);
            }
            if (refraction && capture.forEachJointSpectralComponent(surfaces, from, to, signal, maxPaths, shiftedFrequency -> builder.gain(shiftedFrequency) > 0.0, builder::add)) return builder.finish(directGain);
            if (capture.supportsStationarySpectralComponents(surfaces, from, to)) {
                double reflectedGain = builder.gain(signal.frequencyHz());
                if (reflectedGain > 0.0) {
                    capture.forEachStationarySpectralComponent(surfaces, from, to, signal, maxPaths, (frequencyHz, amplitude, pathDelay, offset) -> builder.addWithGain(frequencyHz, amplitude, pathDelay, offset, reflectedGain));
                }
            } else {
                capture.forEachSpectralComponent(surfaces, from, to, signal, maxPaths, shiftedFrequency -> builder.gain(shiftedFrequency) > 0.0, (shiftedFrequency, amplitude, pathDelay, offset) -> builder.add(shiftedFrequency, amplitude, pathDelay, offset));
            }
        }
        return builder.finish(directGain);
    }
}