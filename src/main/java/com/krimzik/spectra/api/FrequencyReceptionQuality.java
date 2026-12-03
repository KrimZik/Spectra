package com.krimzik.spectra.api;

import com.krimzik.spectra.api.TRx.FrequencyEmitter;

import java.util.Objects;

public final class FrequencyReceptionQuality {
    public record Result(FrequencyEmitter desiredEmitter, double desiredPower, double interferencePower, double noisePower, double sinrDb, int interferingEmitters, int unknownPaths) {
        public boolean meetsSinr(double minimumDb) {
            if (Double.isNaN(minimumDb)) {
                throw new IllegalArgumentException("Invalid SINR threshold");
            }
            return !Double.isNaN(sinrDb) && sinrDb >= minimumDb;
        }
    }

    private final FrequencyReceptionBatch batch;
    private final double noisePower;
    private final double totalPower;
    private final int positiveSignals;
    private final int unknownPaths;
    private final int strongestIndex;

    FrequencyReceptionQuality(FrequencyReceptionBatch batch, double noisePower) {
        this.batch = Objects.requireNonNull(batch);
        if (!Double.isFinite(noisePower) || noisePower < 0.0) {
            throw new IllegalArgumentException("Invalid receiver noise power");
        }
        this.noisePower = noisePower;

        double sum = 0.0;
        int positive = 0;
        int invalid = 0;
        int strongest = -1;
        double strongestPower = 0.0;
        for (int i = 0, count = batch.size(); i < count; i++) {
            double amplitude = batch.receivedAmplitude(i);
            double power = amplitude * amplitude;
            if (!Double.isFinite(amplitude) || !Double.isFinite(power)) {
                invalid++;
                continue;
            }
            if (power > 0.0) {
                sum += power;
                positive++;
                if (power > strongestPower) {
                    strongestPower = power;
                    strongest = i;
                }
            }
        }
        if (!Double.isFinite(sum)) {
            invalid++;
        }
        totalPower = sum;
        positiveSignals = positive;
        unknownPaths = invalid;
        strongestIndex = strongest;
    }

    public double noisePower() {
        return noisePower;
    }

    public double totalPower() {
        return unknownPaths == 0 ? totalPower : Double.NaN;
    }

    public int unknownPaths() {
        return unknownPaths;
    }

    public int strongestIndex() {
        return strongestIndex;
    }

    boolean meetsRatio(int index, double minimumRatio) {
        double amplitude = batch.receivedAmplitude(index);
        double power = amplitude * amplitude;
        if (unknownPaths != 0 || !Double.isFinite(power) || power <= 0.0) return false;
        double denominator = Math.max(0.0, totalPower - power) + noisePower;
        return Double.isFinite(denominator) && power >= denominator * minimumRatio;
    }

    public Result result(int index) {
        Objects.checkIndex(index, batch.size());
        FrequencyEmitter emitter = batch.emitter(index);
        double amplitude = batch.receivedAmplitude(index);
        double desiredPower = amplitude * amplitude;
        if (unknownPaths != 0 || !Double.isFinite(desiredPower)) {
            return new Result(emitter, Double.isFinite(desiredPower) ? desiredPower : Double.NaN,
                    Double.NaN, noisePower, Double.NaN, 0, unknownPaths);
        }

        double interferencePower = Math.max(0.0, totalPower - desiredPower);
        int interfering = Math.max(0, positiveSignals - (desiredPower > 0.0 ? 1 : 0));
        double denominator = interferencePower + noisePower;
        double sinrDb;
        if (desiredPower == 0.0) {
            sinrDb = Double.NEGATIVE_INFINITY;
        } else if (denominator == 0.0) {
            sinrDb = Double.POSITIVE_INFINITY;
        } else if (!Double.isFinite(denominator)) {
            sinrDb = Double.NaN;
        } else {
            sinrDb = 10.0 * (Math.log10(desiredPower) - Math.log10(denominator));
        }
        return new Result(emitter, desiredPower, interferencePower, noisePower, sinrDb, interfering, 0);
    }

    public Result strongest() {
        if (strongestIndex >= 0) {
            return result(strongestIndex);
        }
        return new Result(null, 0.0, unknownPaths == 0 ? totalPower : Double.NaN,
                noisePower, unknownPaths == 0 ? Double.NEGATIVE_INFINITY : Double.NaN,
                positiveSignals, unknownPaths);
    }
}