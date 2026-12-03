package com.krimzik.spectra.api;

import org.jetbrains.annotations.ApiStatus;

import com.krimzik.spectra.math.FrequencyMath;

import java.util.List;

@ApiStatus.Internal
public record FrequencyDopplerReception(long capturedTick, double instantaneousAmplitude, double instantaneousPhaseRadians, double instantaneousPower, List<Component> components, boolean completeWithinSearch) {
    public FrequencyDopplerReception {
        components = List.copyOf(components);
    }

    public record Component(double frequencyHz, double amplitude, double delaySeconds, double phaseAtCaptureRadians) {
        public double sample(double elapsedSeconds) {
            return FrequencyMath.sampleSine(frequencyHz, amplitude, phaseAtCaptureRadians, elapsedSeconds);
        }
    }

    public double sample(double elapsedSeconds) {
        double sum = 0.0;
        for (Component component : components) sum += component.sample(elapsedSeconds);
        return sum;
    }
}