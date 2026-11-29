package com.krimzik.spectra.api.material;

import com.krimzik.spectra.math.FrequencyPropagation;

public final class FrequencySignalStrengthCurve {
    private FrequencySignalStrengthCurve() {}

    public static double amplitudeAt(double sourceAmplitude, double totalDistance, double fraction, double segmentStart, double startLossDb, double lossDbPerMeter, double transmissionFactor) {
        if (!Double.isFinite(sourceAmplitude) || sourceAmplitude < 0.0 || !Double.isFinite(totalDistance) || totalDistance < 0.0 || !Double.isFinite(fraction) || fraction < 0.0 || fraction > 1.0 || !Double.isFinite(segmentStart) || segmentStart < 0.0 || segmentStart > fraction || !Double.isFinite(startLossDb) || !Double.isFinite(lossDbPerMeter) || !Double.isFinite(transmissionFactor) || transmissionFactor < 0.0) {
            throw new IllegalArgumentException("Invalid signal path sample");
        }
        double lossDb = Math.fma(totalDistance * (fraction - segmentStart), lossDbPerMeter, startLossDb);
        return FrequencyPropagation.amplitudeAtDistance(sourceAmplitude, totalDistance * fraction) * Math.pow(10.0, -lossDb * 0.05) * transmissionFactor;
    }
}
