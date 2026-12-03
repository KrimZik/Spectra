package com.krimzik.spectra.api;

public final class FrequencyPower {
    public static final double SPEED_OF_LIGHT = 299_792_458.0;
    private static final double THERMAL_NOISE_PER_HZ = 1.380649e-23 * 290.0;

    private FrequencyPower() {}

    public static double wattsFromDbm(double dbm) {
        if (dbm == Double.NEGATIVE_INFINITY) return 0.0;
        if (!Double.isFinite(dbm)) throw new IllegalArgumentException("Invalid power");
        double watts = Math.pow(10.0, (dbm - 30.0) / 10.0);
        if (!Double.isFinite(watts) || watts == 0.0) throw new IllegalArgumentException("Power outside representable range");
        return watts;
    }

    public static double dbmFromWatts(double watts) {
        if (Double.isNaN(watts)) return Double.NaN;
        if (!Double.isFinite(watts) || watts < 0.0) throw new IllegalArgumentException("Invalid power");
        return 10.0 * Math.log10(watts) + 30.0;
    }

    public static double powerRatio(double db) {
        double ratio = Math.pow(10.0, db / 10.0);
        if (!Double.isFinite(ratio) || ratio <= 0.0) throw new IllegalArgumentException("Invalid gain or ratio");
        return ratio;
    }

    public static double rfReferenceAmplitude(double frequencyHz, double powerWatts, double antennaGainDbi) {
        if (!Double.isFinite(frequencyHz) || frequencyHz <= 0.0 || !Double.isFinite(powerWatts) || powerWatts < 0.0) throw new IllegalArgumentException("Invalid RF signal");
        double amplitude = Math.sqrt(powerWatts) * Math.sqrt(powerRatio(antennaGainDbi)) * (SPEED_OF_LIGHT / (4.0 * Math.PI) / frequencyHz);
        if (!Double.isFinite(amplitude)) throw new IllegalArgumentException("Invalid reference amplitude");
        return amplitude;
    }

    public static double thermalNoiseWatts(double bandwidthHz, double noiseFigureDb) {
        if (!Double.isFinite(bandwidthHz) || bandwidthHz < 0.0 || !Double.isFinite(noiseFigureDb) || noiseFigureDb < 0.0) throw new IllegalArgumentException("Invalid receiver noise properties");
        double noise = THERMAL_NOISE_PER_HZ * Math.max(1.0, bandwidthHz) * powerRatio(noiseFigureDb);
        if (!Double.isFinite(noise)) throw new IllegalArgumentException("Invalid receiver noise power");
        return noise;
    }
}