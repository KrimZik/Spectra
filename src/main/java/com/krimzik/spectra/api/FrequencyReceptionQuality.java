package com.krimzik.spectra.api;

import com.krimzik.spectra.api.TRx.FrequencyEmitter;

import java.util.Objects;

public final class FrequencyReceptionQuality {
    public enum Status {
        RECEIVABLE,
        INTERFERED,
        NO_SIGNAL,
        UNKNOWN,
        DISABLED,
        INTERFERENCE_ONLY
    }

    public record Result(FrequencyEmitter desiredEmitter, double desiredPower, double interferencePower, double noisePower, double sinrDb, int interferingEmitters, int unknownPaths, Status status) {
        public boolean receivable() {
            return status == Status.RECEIVABLE;
        }
    }

    private final FrequencyReceptionBatch batch;
    private final boolean enabled;
    private final double noisePower;
    private final double minimumSinrDb;
    private final double minimumPowerRatio;
    private final double totalPower;
    private final int positiveSignals;
    private final int unknownPaths;
    private final int strongestIndex;

    FrequencyReceptionQuality(FrequencyReceptionBatch batch, boolean enabled, double noisePower, double minimumSinrDb) {
        this.batch = Objects.requireNonNull(batch);
        if (!Double.isFinite(noisePower) || noisePower < 0.0 || !Double.isFinite(minimumSinrDb)) {
            throw new IllegalArgumentException("Invalid receiver quality parameters");
        }

        this.enabled = enabled;
        this.noisePower = noisePower;
        this.minimumSinrDb = minimumSinrDb;
        this.minimumPowerRatio = Math.pow(10.0, minimumSinrDb * 0.1);

        if (!enabled) {
            totalPower = 0.0;
            positiveSignals = 0;
            unknownPaths = 0;
            strongestIndex = -1;
            return;
        }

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
                if (power > strongestPower && isTuned(i)) {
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

    private double power(int index) {
        double amplitude = batch.receivedAmplitude(index);
        return amplitude * amplitude;
    }

    private boolean isTuned(int index) {
        FrequencySignal signal = batch.signal(index);
        double receiverHalf = batch.receiver().bandwidthHz() * 0.5;
        return Math.abs(signal.frequencyHz() - batch.receiver().tunedFrequencyHz()) <= receiverHalf;
    }

    public boolean enabled() {
        return enabled;
    }

    public double noisePower() {
        return noisePower;
    }

    public double minimumSinrDb() {
        return minimumSinrDb;
    }

    public int unknownPaths() {
        return unknownPaths;
    }

    public int strongestIndex() {
        return strongestIndex;
    }

    public Status status(int index) {
        Objects.checkIndex(index, batch.size());
        if (!enabled) {
            return Status.DISABLED;
        }
        if (unknownPaths != 0) {
            return Status.UNKNOWN;
        }

        double desiredPower = power(index);
        if (!(desiredPower > 0.0)) {
            return Status.NO_SIGNAL;
        }
        if (!isTuned(index)) {
            return Status.INTERFERENCE_ONLY;
        }

        double interferencePower = Math.max(0.0, totalPower - desiredPower);
        double denominator = interferencePower + noisePower;
        if (denominator == 0.0) {
            return Status.RECEIVABLE;
        }
        if (!Double.isFinite(denominator)) {
            return Status.UNKNOWN;
        }
        return desiredPower / denominator >= minimumPowerRatio ? Status.RECEIVABLE : Status.INTERFERED;
    }

    public Result result(int index) {
        Objects.checkIndex(index, batch.size());
        FrequencyEmitter emitter = batch.emitter(index);
        if (!enabled) {
            return new Result(emitter, Double.NaN, Double.NaN, noisePower, Double.NaN, 0, 0, Status.DISABLED);
        }

        double desiredPower = power(index);
        double interferencePower = Double.isFinite(desiredPower) ? Math.max(0.0, totalPower - desiredPower) : Double.NaN;
        Status status = status(index);
        int interfering = Math.max(0, positiveSignals - (desiredPower > 0.0 ? 1 : 0));
        double sinrDb;

        if (status == Status.UNKNOWN) {
            sinrDb = Double.NaN;
        } else if (desiredPower == 0.0) {
            sinrDb = Double.NEGATIVE_INFINITY;
        } else {
            double denominator = interferencePower + noisePower;
            sinrDb = denominator == 0.0 ? Double.POSITIVE_INFINITY : 10.0 * (Math.log10(desiredPower) - Math.log10(denominator));
        }

        return new Result(emitter, desiredPower, interferencePower, noisePower, sinrDb, interfering, unknownPaths, status);
    }

    public Result strongest() {
        if (strongestIndex >= 0) {
            return result(strongestIndex);
        }
        Status status = !enabled ? Status.DISABLED : unknownPaths != 0 ? Status.UNKNOWN : positiveSignals != 0 ? Status.INTERFERENCE_ONLY : Status.NO_SIGNAL;
        return new Result(null, status == Status.DISABLED ? Double.NaN : 0.0, status == Status.DISABLED ? Double.NaN : totalPower, noisePower, status == Status.NO_SIGNAL ? Double.NEGATIVE_INFINITY : Double.NaN, positiveSignals, unknownPaths, status);
    }
}