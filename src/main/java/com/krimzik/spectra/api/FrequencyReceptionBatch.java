package com.krimzik.spectra.api;

import com.krimzik.spectra.api.TRx.FrequencyEmitter;
import com.krimzik.spectra.api.TRx.FrequencyReceiver;
import com.krimzik.spectra.api.material.FrequencyMaterialConfig;
import net.minecraft.world.phys.Vec3;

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
    private final Vec3 capturedReceiverPosition;
    private final double capturedFrequencyHz;
    private final double capturedBandwidthHz;
    private final double capturedFilterSkirtHz;
    private final List<? extends Candidate> candidates;
    private final double[] amplitudes;
    private final double[] travelTimes;
    private final int offset;
    private final FrequencyReceptionQuality quality;

    FrequencyReceptionBatch(FrequencyReceiver receiver, long capturedTick, List<? extends Candidate> candidates, double[] amplitudes, double[] travelTimes, int offset) {
        this(receiver, capturedTick, Objects.requireNonNull(receiver.position()), receiver.tunedFrequencyHz(), receiver.bandwidthHz(), receiver.filterSkirtHz(), candidates, amplitudes, travelTimes, offset);
    }

    FrequencyReceptionBatch(FrequencyReceiver receiver, long capturedTick, Vec3 receiverPosition, double frequencyHz, double bandwidthHz, double skirtHz, List<? extends Candidate> candidates, double[] amplitudes, double[] travelTimes, int offset) {
        this.receiver = Objects.requireNonNull(receiver);
        this.capturedTick = capturedTick;
        this.capturedReceiverPosition = Objects.requireNonNull(receiverPosition);
        this.capturedFrequencyHz = frequencyHz;
        this.capturedBandwidthHz = bandwidthHz;
        this.capturedFilterSkirtHz = skirtHz;
        this.candidates = Objects.requireNonNull(candidates);
        this.amplitudes = Objects.requireNonNull(amplitudes);
        this.travelTimes = Objects.requireNonNull(travelTimes);
        this.offset = offset;

        if (offset < 0 || offset > amplitudes.length || candidates.size() > amplitudes.length - offset || offset > travelTimes.length || candidates.size() > travelTimes.length - offset) {
            throw new IllegalArgumentException("Invalid reception batch bounds");
        }

        quality = new FrequencyReceptionQuality(this, FrequencyMaterialConfig.receiverNoisePower());
    }

    public FrequencyReceiver receiver() {
        return receiver;
    }

    public long capturedTick() {
        return capturedTick;
    }

    public Vec3 capturedReceiverPosition() {
        return capturedReceiverPosition;
    }

    public double capturedFrequencyHz() {
        return capturedFrequencyHz;
    }

    public double capturedBandwidthHz() {
        return capturedBandwidthHz;
    }

    public double capturedFilterSkirtHz() {
        return capturedFilterSkirtHz;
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

    public double powerFraction(int index) {
        FrequencySignal signal = signal(index);
        return FrequencySpectrum.receivedPowerFraction(signal.frequencyHz(), signal.bandwidthHz(), capturedFrequencyHz, capturedBandwidthHz, capturedFilterSkirtHz);
    }

    public double receivedInBandAmplitude(int index) {
        return receivedAmplitude(index);
    }

    public FrequencyReceptionQuality quality() {
        return quality;
    }

    public FrequencyReceptionQuality.Result receptionQuality(int index) {
        return quality.result(index);
    }

    public FrequencyReceptionQuality.Result strongestReception() {
        return quality.strongest();
    }
}
