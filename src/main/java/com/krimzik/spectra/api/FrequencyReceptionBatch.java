package com.krimzik.spectra.api;

import com.krimzik.spectra.api.TRx.FrequencyEmitter;
import com.krimzik.spectra.api.TRx.FrequencyReceiver;

import java.util.List;
import java.util.Objects;

public final class FrequencyReceptionBatch {
    public interface Candidate {
        FrequencyEmitter emitter();
        FrequencySignal signal();
        double distanceSquared();
    }

    private final FrequencyReceiver receiver;
    private final long capturedTick;
    private final List<? extends Candidate> candidates;
    private final double[] amplitudes;
    private final double[] travelTimes;
    private final int offset;

    FrequencyReceptionBatch(FrequencyReceiver receiver, long capturedTick, List<? extends Candidate> candidates, double[] amplitudes, double[] travelTimes, int offset) {
        this.receiver = Objects.requireNonNull(receiver);
        this.capturedTick = capturedTick;
        this.candidates = Objects.requireNonNull(candidates);
        this.amplitudes = Objects.requireNonNull(amplitudes);
        this.travelTimes = Objects.requireNonNull(travelTimes);
        this.offset = offset;

        if (offset < 0 || offset > amplitudes.length || candidates.size() > amplitudes.length - offset || offset > travelTimes.length || candidates.size() > travelTimes.length - offset) {
            throw new IllegalArgumentException("Invalid reception batch bounds");
        }
    }

    public FrequencyReceiver receiver() {
        return receiver;
    }

    public long capturedTick() {
        return capturedTick;
    }

    public int size() {
        return candidates.size();
    }

    public FrequencyEmitter emitter(int index) {
        return candidates.get(index).emitter();
    }

    public FrequencySignal signal(int index) {
        return candidates.get(index).signal();
    }

    public double distanceSquaredMeters(int index) {
        return candidates.get(index).distanceSquared();
    }

    public double receivedAmplitude(int index) {
        return amplitudes[offset + Objects.checkIndex(index, size())];
    }

    public double travelTimeSeconds(int index) {
        return travelTimes[offset + Objects.checkIndex(index, size())];
    }
}