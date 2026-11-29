package com.krimzik.spectra.api.material;

import java.util.Arrays;

public final class FrequencyMaterialFrequencyCurve {
    private final double[] logFrequencies;
    private final double[] multipliers;
    private final double[] slopes;

    public FrequencyMaterialFrequencyCurve(double[] frequenciesHz, double[] multipliers) {
        if (frequenciesHz == null || multipliers == null || frequenciesHz.length < 2 || frequenciesHz.length != multipliers.length) {
            throw new IllegalArgumentException("Invalid frequency curve");
        }

        this.logFrequencies = new double[frequenciesHz.length];
        this.multipliers = multipliers.clone();
        this.slopes = new double[frequenciesHz.length - 1];

        for (int i = 0; i < frequenciesHz.length; i++) {
            double frequency = frequenciesHz[i];
            double multiplier = multipliers[i];

            if (!Double.isFinite(frequency) || frequency <= 0.0 || !Double.isFinite(multiplier) || multiplier < 0.0 || (i > 0 && frequency <= frequenciesHz[i - 1])) {
                throw new IllegalArgumentException("Invalid frequency curve point");
            }

            logFrequencies[i] = Math.log(frequency);

            if (i > 0) {
                double interval = logFrequencies[i] - logFrequencies[i - 1];

                if (!(interval > 0.0)) {
                    throw new IllegalArgumentException("Frequency points too close");
                }

                slopes[i - 1] = (this.multipliers[i] - this.multipliers[i - 1]) / interval;
            }
        }
    }

    public double multiplier(double frequencyHz) {
        if (!Double.isFinite(frequencyHz) || frequencyHz <= 0.0) {
            throw new IllegalArgumentException("Invalid frequency");
        }

        return multiplierAtLogFrequency(Math.log(frequencyHz));
    }

    double multiplierAtLogFrequency(double logFrequency) {
        int last = logFrequencies.length - 1;
        if (logFrequency <= logFrequencies[0]) {
            return multipliers[0];
        }

        if (logFrequency >= logFrequencies[last]) {
            return multipliers[last];
        }

        int index = Arrays.binarySearch(logFrequencies, logFrequency);
        if (index >= 0) {
            return multipliers[index];
        }

        index = -index - 2;
        return Math.max(0.0, Math.fma(slopes[index], logFrequency - logFrequencies[index], multipliers[index]));
    }

    @Override
    public boolean equals(Object object) {
        return this == object || object instanceof FrequencyMaterialFrequencyCurve other && Arrays.equals(logFrequencies, other.logFrequencies) && Arrays.equals(multipliers, other.multipliers);
    }

    @Override
    public int hashCode() {
        return 31 * Arrays.hashCode(logFrequencies) + Arrays.hashCode(multipliers);
    }
}
