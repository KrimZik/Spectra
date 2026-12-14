package com.krimzik.spectra.api.material;

import com.krimzik.spectra.math.StationaryReflectionCache;
import com.krimzik.spectra.math.WaveMultipathMath;
import com.krimzik.spectra.math.WavePathGeometry;
import com.krimzik.spectra.math.WavePathSolver;

final class WaveArrivalSelection implements WaveDiffractionPaths.Arrival, WavePathSolver.DepthArrivalConsumer, StationaryReflectionCache.Arrival {
    private final double[] values = new double[7 * 4];
    private double[] interactionFrequencies;
    private WaveDiffractionPairs.Workspace coupledWorkspace;
    private StationaryJointPathCache.SingleLookup diffractionLookup;
    private double[] stationaryValues;

    StationaryJointPathCache.SingleLookup diffractionLookup() {
        if (diffractionLookup == null) diffractionLookup = new StationaryJointPathCache.SingleLookup();
        return diffractionLookup;
    }

    StationaryJointPathCache.Paths stationaryPaths(double frequency) {
        if (stationaryValues == null) stationaryValues = new double[7 * 3];
        int output = 0;
        for (int i = 0; i < count; i += 4) {
            if (values[i + 3] != frequency) return null;
            stationaryValues[output++] = values[i];
            stationaryValues[output++] = values[i + 1];
            stationaryValues[output++] = values[i + 2];
        }
        return StationaryJointPathCache.Paths.of(stationaryValues, output / 3);
    }
    private final WaveMultipathMath.Accumulator accumulator = new WaveMultipathMath.Accumulator();
    private int count, limit;
    private double frequency;
    boolean busy, profileJointFallback, profileDiffractionCacheHit;

    double[] interactionFrequencies() {
        if (interactionFrequencies == null) interactionFrequencies = new double[4];
        return interactionFrequencies;
    }

    WaveDiffractionPairs.Workspace coupledWorkspace() {
        if (coupledWorkspace == null) coupledWorkspace = new WaveDiffractionPairs.Workspace();
        coupledWorkspace.resetProfile();
        return coupledWorkspace;
    }

    void reset(int maxPaths) {
        reset(maxPaths, 0.0);
    }

    void reset(int maxPaths, double frequency) {
        if (maxPaths < 1 || maxPaths > 8) throw new IllegalArgumentException("Invalid propagation path limit");
        limit = (maxPaths - 1) * 4;
        this.frequency = frequency;
        count = 0;
        profileJointFallback = profileDiffractionCacheHit = false;
    }

    @Override
    public double minimumAmplitude() {
        return limit == 0 ? Double.POSITIVE_INFINITY : count == limit ? values[count - 4] : 0.0;
    }

    @Override
    public void accept(double amplitude, double delay, double phase) {
        acceptSpectral(frequency, amplitude, delay, phase);
    }

    void acceptSpectral(double frequency, double amplitude, double delay, double phase) {
        if (!(amplitude > minimumAmplitude())) return;
        int slot = Math.min(count, limit - 4);
        while (slot > 0 && amplitude > values[slot - 4]) {
            values[slot] = values[slot - 4];
            values[slot + 1] = values[slot - 3];
            values[slot + 2] = values[slot - 2];
            values[slot + 3] = values[slot - 1];
            slot -= 4;
        }

        values[slot] = amplitude;
        values[slot + 1] = delay;
        values[slot + 2] = phase;
        values[slot + 3] = frequency;
        count = Math.min(count + 4, limit);
    }

    @Override
    public void acceptDepth(int depth, double amplitude, double delay, double phase) {
        if (depth != 0) accept(amplitude, delay, phase);
    }

    @Override
    public void accept(WavePathGeometry.Point edge, double amplitude, double delay, double phase) {
        accept(amplitude, delay, phase);
    }

    void forEach(StationaryReflectionCache.Arrival consumer) {
        for (int i = 0; i < count; i += 4) consumer.accept(values[i], values[i + 1], values[i + 2]);
    }

    void forEachSpectral(WaveReceptionReflection.Capture.SpectralComponent consumer) {
        for (int i = 0; i < count; i += 4) consumer.accept(values[i + 3], values[i], values[i + 1], values[i + 2]);
    }

    WavePathSolver.Result combine(double frequency, double directAmplitude, double directDelay, double directPhase) {
        accumulator.reset();
        if (Double.isFinite(directAmplitude) && directAmplitude > 0.0) accumulator.add(directAmplitude, frequency, directDelay, directPhase);
        for (int i = 0; i < count; i += 4) accumulator.add(values[i], frequency, values[i + 1], values[i + 2]);
        return WavePathSolver.finishReception(accumulator);
    }
}