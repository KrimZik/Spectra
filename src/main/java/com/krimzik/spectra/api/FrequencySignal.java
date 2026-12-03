package com.krimzik.spectra.api;

import com.krimzik.spectra.math.FrequencyMath;

public record FrequencySignal(double frequencyHz, double amplitude, double phaseRadians, double propagationSpeed, double bandwidthHz) {
    public FrequencySignal(double frequencyHz, double amplitude, double phaseRadians, double propagationSpeed) {
        this(frequencyHz, amplitude, phaseRadians, propagationSpeed, 0.0);
    }

    public FrequencySignal {
        FrequencySpectrum.validate(frequencyHz, bandwidthHz);
        if (!Double.isFinite(amplitude) || amplitude < 0.0) throw new IllegalArgumentException("Invalid amplitude");
        if (!Double.isFinite(phaseRadians)) throw new IllegalArgumentException("Invalid phase");
        if (!Double.isFinite(propagationSpeed) || propagationSpeed <= 0.0) throw new IllegalArgumentException("Invalid propagation speed");
    }

    public static FrequencySignal rf(double frequencyHz, double powerWatts, double bandwidthHz) {
        return rf(frequencyHz, powerWatts, bandwidthHz, 0.0, 0.0);
    }

    public static FrequencySignal rf(double frequencyHz, double powerWatts, double bandwidthHz, double antennaGainDbi, double phaseRadians) {
        return new FrequencySignal(frequencyHz, FrequencyPower.rfReferenceAmplitude(frequencyHz, powerWatts, antennaGainDbi), phaseRadians, FrequencyPower.SPEED_OF_LIGHT, bandwidthHz);
    }

    public static FrequencySignal rfDbm(double frequencyHz, double powerDbm, double bandwidthHz) {
        return rf(frequencyHz, FrequencyPower.wattsFromDbm(powerDbm), bandwidthHz);
    }

    public double lowFrequencyHz() {
        return FrequencySpectrum.low(frequencyHz, bandwidthHz);
    }

    public double highFrequencyHz() {
        return FrequencySpectrum.high(frequencyHz, bandwidthHz);
    }

    public double sample(double timeSeconds) {
        return FrequencyMath.sampleSine(frequencyHz, amplitude, phaseRadians, timeSeconds);
    }

    public double sampleAtTick(long tick) {
        return FrequencyMath.sampleSineAtTick(frequencyHz, amplitude, phaseRadians, tick, 0.0);
    }

    public double wavelength() {
        return FrequencyMath.wavelength(frequencyHz, propagationSpeed);
    }
}