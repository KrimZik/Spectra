package com.krimzik.spectra.api;

public final class FrequencySpectrum {
    private FrequencySpectrum() {}

    public static double low(double centerHz, double bandwidthHz) {
        validate(centerHz, bandwidthHz);
        return Math.max(0.0, centerHz - bandwidthHz * 0.5);
    }

    public static double high(double centerHz, double bandwidthHz) {
        validate(centerHz, bandwidthHz);
        double high = centerHz + bandwidthHz * 0.5;
        if (!Double.isFinite(high)) throw new IllegalArgumentException("Frequency range overflow");
        return high;
    }

    public static void validate(double centerHz, double bandwidthHz) {
        if (!Double.isFinite(centerHz) || !(centerHz > 0.0) || !Double.isFinite(bandwidthHz) || bandwidthHz < 0.0 || bandwidthHz > 2.0 * centerHz) {
            throw new IllegalArgumentException("Invalid signal spectrum");
        }
    }

    public static double overlap(double lowA, double highA, double lowB, double highB) {
        return Math.max(0.0, Math.min(highA, highB) - Math.max(lowA, lowB));
    }

    public static double filterGain(double offsetHz, double bandwidthHz, double skirtHz) {
        if (!Double.isFinite(offsetHz) || !Double.isFinite(bandwidthHz) || bandwidthHz < 0.0 || !Double.isFinite(skirtHz) || skirtHz < 0.0) {
            throw new IllegalArgumentException("Invalid receive filter");
        }
        double distance = Math.abs(offsetHz);
        double halfWidth = bandwidthHz * 0.5;
        if (distance <= halfWidth) return 1.0;
        if (skirtHz == 0.0) return 0.0;
        return Math.max(0.0, 1.0 - (distance - halfWidth) / skirtHz);
    }

    public static double receivedPowerFraction(double transmitterCenterHz, double transmitterBandwidthHz,
                                               double receiverCenterHz, double receiverBandwidthHz, double skirtHz) {
        validate(transmitterCenterHz, transmitterBandwidthHz);
        validate(receiverCenterHz, receiverBandwidthHz);
        if (!Double.isFinite(skirtHz) || skirtHz < 0.0) throw new IllegalArgumentException("Invalid receiver filter skirt");

        if (transmitterBandwidthHz == 0.0 && receiverBandwidthHz == 0.0 && skirtHz == 0.0) {
            return Double.compare(transmitterCenterHz, receiverCenterHz) == 0 ? 1.0 : 0.0;
        }

        double offset = transmitterCenterHz - receiverCenterHz;
        if (transmitterBandwidthHz == 0.0) return filterGain(offset, receiverBandwidthHz, skirtHz);
        double halfSignal = transmitterBandwidthHz * 0.5;
        double left = offset - halfSignal;
        double right = offset + halfSignal;
        double halfFilter = receiverBandwidthHz * 0.5;

        double flat = overlap(left, right, -halfFilter, halfFilter);
        if (skirtHz == 0.0) return flat / transmitterBandwidthHz;

        double upperA = Math.max(left, halfFilter);
        double upperB = Math.min(right, halfFilter + skirtHz);
        double lowerA = Math.max(left, -halfFilter - skirtHz);
        double lowerB = Math.min(right, -halfFilter);

        double upper = upperB > upperA ? rampIntegral(upperA - halfFilter, upperB - halfFilter, skirtHz, false) : 0.0;
        double lower = lowerB > lowerA ? rampIntegral(lowerA + halfFilter, lowerB + halfFilter, skirtHz, true) : 0.0;
        double value = (flat + upper + lower) / transmitterBandwidthHz;
        return Math.min(1.0, Math.max(0.0, value));
    }

    private static double rampIntegral(double start, double end, double width, boolean increasing) {
        double length = end - start;
        double mid = (start + end) * 0.5;
        return length * (increasing ? 1.0 + mid / width : 1.0 - mid / width);
    }

    public static double receivedAmplitude(double sourceAmplitude, double powerFraction) {
        if (!Double.isFinite(sourceAmplitude) || sourceAmplitude < 0.0 || !Double.isFinite(powerFraction) || powerFraction < 0.0 || powerFraction > 1.0) {
            throw new IllegalArgumentException("Invalid received power");
        }
        return sourceAmplitude * Math.sqrt(powerFraction);
    }
}