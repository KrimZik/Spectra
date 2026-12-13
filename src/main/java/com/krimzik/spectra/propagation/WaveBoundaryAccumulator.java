package com.krimzik.spectra.propagation;

import java.util.Objects;

public final class WaveBoundaryAccumulator {
    private double transmittedEnergy = 1.0;
    private double reflectedEnergy;
    private int boundaryCount;
    private WaveMedium cachedFrom, cachedTo;
    private double cachedReflection, cachedTransmission;

    public void reset() {
        transmittedEnergy = 1.0;
        reflectedEnergy = 0.0;
        boundaryCount = 0;
    }

    public void countBoundary() {
        boundaryCount++;
    }

    public void crossNormal(WaveMedium from, WaveMedium to, boolean reflectionEnabled) {
        Objects.requireNonNull(from);
        Objects.requireNonNull(to);

        countBoundary();

        if (!reflectionEnabled) {
            return;
        }

        preparePair(from, to);

        double incoming = transmittedEnergy;
        reflectedEnergy = Math.fma(incoming, cachedReflection, reflectedEnergy);
        transmittedEnergy = incoming * cachedTransmission;
    }

    public void crossTransmission(WaveMedium from, WaveMedium to) {
        Objects.requireNonNull(from);
        Objects.requireNonNull(to);
        countBoundary();
        preparePair(from, to);
        transmittedEnergy *= cachedTransmission;
    }

    private void preparePair(WaveMedium from, WaveMedium to) {
        if (!((from == cachedFrom && to == cachedTo) || (from == cachedTo && to == cachedFrom))) {
            double first = from.impedance();
            double second = to.impedance();
            if (!Double.isFinite(first) || first <= 0.0 || !Double.isFinite(second) || second <= 0.0) {
                throw new IllegalArgumentException("Invalid wave impedance");
            }

            double ratio = Math.min(first, second) / Math.max(first, second);
            double sum = 1.0 + ratio;
            double contrast = (1.0 - ratio) / sum;
            cachedReflection = contrast * contrast;
            cachedTransmission = 4.0 * ratio / (sum * sum);
            cachedFrom = from;
            cachedTo = to;
        }
    }

    public double transmittedEnergyFraction() {
        return transmittedEnergy;
    }

    public double reflectedEnergyFraction() {
        return reflectedEnergy;
    }

    public double directAmplitudeFactor() {
        return Math.sqrt(transmittedEnergy);
    }

    public int boundaryCount() {
        return boundaryCount;
    }
}