package com.krimzik.spectra.api.material;

import com.krimzik.spectra.math.StationaryReflectionCache;
import com.krimzik.spectra.math.WaveMultipathMath;
import com.krimzik.spectra.math.WavePathGeometry;
import com.krimzik.spectra.math.WavePathSolver;

class WaveArrivalSelection implements WaveDiffractionPaths.Arrival, WavePathSolver.DepthArrivalConsumer, StationaryReflectionCache.Arrival {
    private final double[] values = new double[7 * 4];
    private double[] interactionFrequencies;
    private WaveDiffractionPairs.Workspace coupledWorkspace;
    private StationaryJointPathCache.SingleLookup diffractionLookup;
    private double[] stationaryValues;
    private WaveArrivalSelection partialSelection;
    private StationaryJointPathCache.SingleLookup partialLookup;

    StationaryJointPathCache.SingleLookup partialLookup() {
        if (partialLookup == null) partialLookup = new StationaryJointPathCache.SingleLookup();
        return partialLookup;
    }

    WaveArrivalSelection partialSelection() {
        if (partialSelection == null) partialSelection = new WaveArrivalSelection();
        partialSelection.reset(maxPaths(), frequency);
        return partialSelection;
    }

    int maxPaths() { return limit / 4 + 1; }


    StationaryJointPathCache.SingleLookup diffractionLookup() {
        if (diffractionLookup == null) diffractionLookup = new StationaryJointPathCache.SingleLookup();
        return diffractionLookup;
    }

    StationaryJointPathCache.Paths stationaryPaths(double frequency) {
        return stationaryPaths(frequency, null);
    }

    StationaryJointPathCache.Paths stationaryPaths(double frequency, WaveDependencyBounds dependency) {
        if (stationaryValues == null) stationaryValues = new double[7 * 3];
        int output = 0;
        for (int i = 0; i < count; i += 4) {
            if (values[i + 3] != frequency) return null;
            stationaryValues[output++] = values[i];
            stationaryValues[output++] = values[i + 1];
            stationaryValues[output++] = values[i + 2];
        }
        return dependency == null ? StationaryJointPathCache.Paths.ofDiffraction(stationaryValues, output / 3, profileJointFallback) : new StationaryJointPathCache.Paths(stationaryValues, output / 3, dependency);
    }
    private final WaveMultipathMath.Accumulator accumulator = new WaveMultipathMath.Accumulator();
    private int count, limit;
    private double frequency;
    boolean busy, profileJointFallback, profileDiffractionCacheHit;
    boolean profilingPartialDiffraction;
    int profilePartialDiffractionReplays, profilePartialConsidered, profilePartialEligible, profilePartialUnavailable, profilePartialLookups, profilePartialScopeRejected, profilePartialEndpointRejected, profilePartialCheapSkipped, profilePartialAdmissionDeferred, profilePartialDependencyRejected;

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
        profilePartialDiffractionReplays = profilePartialConsidered = profilePartialEligible = profilePartialUnavailable = profilePartialLookups = profilePartialScopeRejected = profilePartialEndpointRejected = profilePartialCheapSkipped = profilePartialAdmissionDeferred = profilePartialDependencyRejected = 0;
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
        insert(frequency, amplitude, delay, phase);
    }

    final int insert(double frequency, double amplitude, double delay, double phase) {
        if (!(amplitude > minimumAmplitude())) return -1;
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
        return slot / 4;
    }

    final int size() { return count / 4; }

    final double carrierFrequency() { return frequency; }

    void acceptEdge(double frequency, double amplitude, double delay, double phase, WavePathGeometry.Point edge) {
        acceptSpectral(frequency, amplitude, delay, phase);
    }

    void acceptPair(double frequency, double amplitude, double delay, double phase, WavePathGeometry.Point first, WavePathGeometry.Point second, WaveDiffractionPaths.Frame frame) {
        acceptSpectral(frequency, amplitude, delay, phase);
    }

    void acceptMixed(double frequency, double amplitude, double delay, double phase, WavePathGeometry.Point bounce, WavePathGeometry.Point edge, boolean reverse) {
        acceptSpectral(frequency, amplitude, delay, phase);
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

    void restoreStationary(double[] arrivals, double frequency) {
        if (count != 0) throw new IllegalStateException("Arrival selection is not empty");
        int size = Math.min(limit / 4, arrivals.length / 3);
        for (int i = 0, j = 0; i < size; i++, j += 3) {
            int slot = i * 4;
            values[slot] = arrivals[j];
            values[slot + 1] = arrivals[j + 1];
            values[slot + 2] = arrivals[j + 2];
            values[slot + 3] = frequency;
        }
        count = size * 4;
    }

    void replayInto(WaveArrivalSelection selection) {
        for (int i = 0; i < count; i += 4) selection.acceptSpectral(values[i + 3], values[i], values[i + 1], values[i + 2]);
    }

    void forEachSpectral(WaveReceptionReflection.Capture.SpectralComponent consumer) {
        for (int i = 0; i < count; i += 4) consumer.accept(values[i + 3], values[i], values[i + 1], values[i + 2]);
    }

    WavePathSolver.Result combine(double frequency, double directAmplitude, double directDelay, double directPhase) {
        accumulate(frequency, directAmplitude, directDelay, directPhase);
        return WavePathSolver.finishReception(accumulator);
    }

    void combine(double frequency, double directAmplitude, double directDelay, double directPhase, WavePathSolver.BatchOutput output, int lane) {
        accumulate(frequency, directAmplitude, directDelay, directPhase);
        WavePathSolver.finishReception(accumulator, output, lane);
    }

    private void accumulate(double frequency, double directAmplitude, double directDelay, double directPhase) {
        accumulator.reset();
        if (Double.isFinite(directAmplitude) && directAmplitude > 0.0) accumulator.add(directAmplitude, frequency, directDelay, directPhase);
        for (int i = 0; i < count; i += 4) accumulator.add(values[i], frequency, values[i + 1], values[i + 2]);
    }
}