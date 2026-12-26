package com.krimzik.spectra.api;

import com.krimzik.spectra.api.TRx.FrequencyEmitter;
import com.krimzik.spectra.api.TRx.FrequencyReceiver;
import net.minecraft.world.phys.Vec3;
import com.krimzik.spectra.math.FrequencyMath;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

public final class FrequencyReceptionBatch {
    interface Candidate {
        FrequencyEmitter emitter();
        FrequencySignal signal();
        double distanceSquared();
        default Vec3 position() { return null; }
    }

    private final FrequencyReceiver receiver;
    private final long capturedTick;
    private final Vec3 capturedReceiverPosition;
    private final double capturedFrequencyHz;
    private final double capturedBandwidthHz;
    private final double capturedFilterSkirtHz;
    private final double capturedNoisePower;
    private final FrequencyReceptionRequirements requirements;
    private final List<? extends Candidate> candidates;
    private final double[] amplitudes;
    private final double[] travelTimes;
    private final double[] receivedPhases;
    private final FrequencySpectralReception.Wave[] receivedWaves;
    private final RawWaveTrace.Snapshot[] rawPaths;
    private final int[] visibleSlots;
    private final int offset;
    private final FrequencyReceptionQuality quality;

    FrequencyReceptionBatch(FrequencyReceiver receiver, long capturedTick, Vec3 receiverPosition, double frequencyHz, double bandwidthHz, double skirtHz, double noisePower, List<? extends Candidate> candidates, double[] amplitudes, double[] travelTimes, int offset) {
        this(receiver, capturedTick, receiverPosition, frequencyHz, bandwidthHz, skirtHz, noisePower, candidates, amplitudes, travelTimes, null, offset);
    }

    FrequencyReceptionBatch(FrequencyReceiver receiver, long capturedTick, Vec3 receiverPosition, double frequencyHz, double bandwidthHz, double skirtHz, double noisePower, List<? extends Candidate> candidates, double[] amplitudes, double[] travelTimes, double[] receivedPhases, int offset) {
        this(receiver, capturedTick, receiverPosition, frequencyHz, bandwidthHz, skirtHz, noisePower, candidates, amplitudes, travelTimes, receivedPhases, null, offset);
    }

    FrequencyReceptionBatch(FrequencyReceiver receiver, long capturedTick, Vec3 receiverPosition, double frequencyHz, double bandwidthHz, double skirtHz, double noisePower, List<? extends Candidate> candidates, double[] amplitudes, double[] travelTimes, double[] receivedPhases, FrequencySpectralReception.Wave[] receivedWaves, int offset) {
        this(receiver, capturedTick, receiverPosition, frequencyHz, bandwidthHz, skirtHz, FrequencyReceptionRequirements.capture(receiver, bandwidthHz, skirtHz).withNoisePower(noisePower), candidates, amplitudes, travelTimes, receivedPhases, receivedWaves, offset);
    }

    FrequencyReceptionBatch(FrequencyReceiver receiver, long capturedTick, Vec3 receiverPosition, double frequencyHz, double bandwidthHz, double skirtHz, FrequencyReceptionRequirements requirements, List<? extends Candidate> candidates, double[] amplitudes, double[] travelTimes, double[] receivedPhases, FrequencySpectralReception.Wave[] receivedWaves, int offset) {
        this(receiver, capturedTick, receiverPosition, frequencyHz, bandwidthHz, skirtHz, requirements, candidates, amplitudes, travelTimes, receivedPhases, receivedWaves, offset, null);
    }

    FrequencyReceptionBatch(FrequencyReceiver receiver, long capturedTick, Vec3 receiverPosition, double frequencyHz, double bandwidthHz, double skirtHz, FrequencyReceptionRequirements requirements, List<? extends Candidate> candidates, double[] amplitudes, double[] travelTimes, double[] receivedPhases, FrequencySpectralReception.Wave[] receivedWaves, int offset, RawWaveTrace.Snapshot[] rawPaths) {
        this.rawPaths = rawPaths;
        this.receiver = Objects.requireNonNull(receiver);
        this.capturedTick = capturedTick;
        this.capturedReceiverPosition = Objects.requireNonNull(receiverPosition);
        this.capturedFrequencyHz = frequencyHz;
        this.capturedBandwidthHz = bandwidthHz;
        this.capturedFilterSkirtHz = skirtHz;
        this.requirements = Objects.requireNonNull(requirements);
        this.capturedNoisePower = requirements.noisePower();
        this.candidates = Objects.requireNonNull(candidates);
        this.amplitudes = Objects.requireNonNull(amplitudes);
        this.travelTimes = Objects.requireNonNull(travelTimes);
        this.receivedPhases = receivedPhases;
        this.receivedWaves = receivedWaves;
        this.offset = offset;

        if (offset < 0 || offset > amplitudes.length || candidates.size() > amplitudes.length - offset || offset > travelTimes.length || candidates.size() > travelTimes.length - offset || (receivedPhases != null && (offset > receivedPhases.length || candidates.size() > receivedPhases.length - offset))) {
            throw new IllegalArgumentException("Invalid reception batch bounds");
        }

        int[] slots = null;
        if (receivedWaves != null) {
            if (offset > receivedWaves.length || candidates.size() > receivedWaves.length - offset) {
                throw new IllegalArgumentException("Invalid spectral reception batch bounds");
            }
            int count = 0;
            for (int i = 0; i < candidates.size(); i++) {
                var wave = receivedWaves[offset + i];
                if (wave == null || wave.matched()) count++;
            }
            if (count != candidates.size()) {
                slots = new int[count];
                int next = 0;
                for (int i = 0; i < candidates.size(); i++) {
                    var wave = receivedWaves[offset + i];
                    if (wave == null || wave.matched()) slots[next++] = i;
                }
            }
        }

        visibleSlots = slots;
        quality = new FrequencyReceptionQuality(this, capturedNoisePower);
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

    public double capturedNoisePower() {
        return capturedNoisePower;
    }

    public int size() {
        return visibleSlots == null ? candidates.size() : visibleSlots.length;
    }

    private int candidateIndex(int index) {
        Objects.checkIndex(index, size());
        return visibleSlots == null ? index : visibleSlots[index];
    }

    private int slot(int index) {
        return offset + candidateIndex(index);
    }

    private FrequencySpectralReception.Wave wave(int index) {
        return receivedWaves == null ? null : receivedWaves[slot(index)];
    }

    public FrequencyEmitter emitter(int index) {
        return candidates.get(candidateIndex(index)).emitter();
    }

    public FrequencySignal signal(int index) {
        return candidates.get(candidateIndex(index)).signal();
    }

    @org.jetbrains.annotations.ApiStatus.Internal
    public Vec3 capturedEmitterPosition(int index) { return candidates.get(candidateIndex(index)).position(); }

    @org.jetbrains.annotations.ApiStatus.Internal
    public List<FrequencyEngine.VisualPath> rawPaths(int index) {
        var raw = rawPaths == null ? null : rawPaths[slot(index)];
        return raw == null ? List.of() : raw.paths();
    }

    @org.jetbrains.annotations.ApiStatus.Internal
    public int rawEnginePathCount(int index) {
        var wave = wave(index);
        if (wave != null) return wave.components().size();
        var raw = rawPaths == null ? null : rawPaths[slot(index)];
        return raw == null ? -1 : raw.enginePaths();
    }

    @org.jetbrains.annotations.ApiStatus.Internal
    public String rawCaptureInfo(int index) {
        var raw = rawPaths == null ? null : rawPaths[slot(index)];
        return raw == null ? "not observed" : raw.capture();
    }

    @org.jetbrains.annotations.ApiStatus.Internal
    public RawWaveTrace.Dependency rawGeometryDependency(int index) {
        var raw = rawPaths == null ? null : rawPaths[slot(index)];
        return raw == null ? null : raw.dependency();
    }

    public double distanceSquaredMeters(int index) {
        return candidates.get(candidateIndex(index)).distanceSquared();
    }

    public Optional<FrequencyArrivalSnapshot> spectralArrivals(int index) {
        var wave = wave(index);
        return wave == null ? Optional.empty() : Optional.of(wave.snapshot(signal(index)));
    }

    public double receivedAmplitude(int index) {
        return amplitudes[slot(index)];
    }

    public double travelTimeSeconds(int index) {
        return travelTimes[slot(index)];
    }

    public double receivedPhaseRadians(int index) {
        int slot = slot(index);
        if (!Double.isFinite(amplitudes[slot])) return Double.NaN;
        if (receivedPhases != null && !Double.isNaN(receivedPhases[slot])) return receivedPhases[slot];
        FrequencySignal signal = signal(index);
        double delay = travelTimes[slot];
        if (!Double.isFinite(delay) || delay < 0.0) return Double.NaN;
        return FrequencyMath.phaseAtTime(signal.frequencyHz(), 0.0, signal.phaseRadians(), delay);
    }

    public double sampleReceivedAtTick(int index, long tick) {
        var wave = wave(index);
        if (wave != null) return wave.sampleAtTick(tick);
        double amplitude = receivedAmplitude(index);
        FrequencySignal signal = signal(index);
        if (!Double.isFinite(amplitude)) return Double.NaN;
        if (receivedPhases == null || Double.isNaN(receivedPhases[slot(index)])) {
            double delay = travelTimeSeconds(index);
            if (!Double.isFinite(delay) || delay < 0.0) return Double.NaN;
            return FrequencyMath.sampleSineAtTick(signal.frequencyHz(), amplitude, signal.phaseRadians(), tick, delay);
        }

        double phase = receivedPhaseRadians(index);
        if (!Double.isFinite(phase)) return Double.NaN;
        return FrequencyMath.sampleSineAtTick(signal.frequencyHz(), amplitude, phase, tick, 0.0);
    }

    public double sampleReceived(int index, double timeSeconds) {
        var wave = wave(index);
        if (wave != null) return wave.sample(timeSeconds);
        double amplitude = receivedAmplitude(index);
        FrequencySignal signal = signal(index);
        if (!Double.isFinite(amplitude)) return Double.NaN;
        if (receivedPhases == null || Double.isNaN(receivedPhases[slot(index)])) {
            double delay = travelTimeSeconds(index);
            if (!Double.isFinite(delay) || delay < 0.0) return Double.NaN;
            return amplitude * Math.sin(FrequencyMath.phaseAtTime(signal.frequencyHz(), timeSeconds, signal.phaseRadians(), delay));
        }

        double phase = receivedPhaseRadians(index);
        if (!Double.isFinite(phase)) return Double.NaN;
        return amplitude * Math.sin(FrequencyMath.phaseAtTime(signal.frequencyHz(), timeSeconds, phase, 0.0));
    }

    public double powerFraction(int index) {
        var wave = wave(index);
        if (wave != null) return wave.directPowerFraction();
        FrequencySignal signal = signal(index);
        return FrequencySpectrum.receivedPowerFraction(signal.frequencyHz(), signal.bandwidthHz(), capturedFrequencyHz, capturedBandwidthHz, capturedFilterSkirtHz);
    }

    public double receivedPowerWatts(int index) {
        double amplitude = receivedAmplitude(index);
        return amplitude * amplitude * requirements.antennaGain();
    }

    public double receivedPowerDbm(int index) {
        double power = receivedPowerWatts(index);
        return Double.isFinite(power) ? FrequencyPower.dbmFromWatts(power) : Double.NaN;
    }

    public boolean isDetectable(int index) {
        double amplitude = receivedAmplitude(index);
        double power = amplitude * amplitude;
        return Double.isFinite(power) && power >= requirements.minimumPower();
    }

    public boolean isReceivable(int index) {
        return isDetectable(index) && quality.meetsRatio(index, requirements.minimumRatio());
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