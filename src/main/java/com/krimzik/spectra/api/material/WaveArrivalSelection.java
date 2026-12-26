package com.krimzik.spectra.api.material;

import com.krimzik.spectra.math.StationaryReflectionCache;
import com.krimzik.spectra.api.RawWaveTrace;
import com.krimzik.spectra.api.RawWaveTrace.Arrival;
import com.krimzik.spectra.api.RawWaveTrace.Geometry;

import java.util.Arrays;
import java.util.List;

import static com.krimzik.spectra.api.FrequencyEngine.VisualPath.DIFFRACTION;
import static com.krimzik.spectra.api.FrequencyEngine.VisualPath.REFLECTION;
import com.krimzik.spectra.math.WaveMultipathMath;
import com.krimzik.spectra.math.WavePathGeometry;
import com.krimzik.spectra.math.WavePathSolver;

class WaveArrivalSelection implements WaveDiffractionPaths.Arrival, WavePathSolver.DepthArrivalConsumer, StationaryReflectionCache.Arrival {
    private final double[] values = new double[7 * 4];
    private double[] interactionFrequencies;
    private RawWaveTrace raw;
    private Arrival[] rawArrivals;

    void observe(RawWaveTrace raw) {
        this.raw = raw;
        if (raw != null && rawArrivals == null) rawArrivals = new Arrival[7];
        if (rawArrivals != null) Arrays.fill(rawArrivals, null);
        if (raw == null && partialSelection != null) partialSelection.observe(null);
    }

    private void store(Geometry geometry, double frequency, double amplitude, double delay, double phase) {
        int slot = insert(frequency, amplitude, delay, phase);
        if (slot < 0) return;
        System.arraycopy(rawArrivals, slot, rawArrivals, slot + 1, size() - slot - 1);
        rawArrivals[slot] = geometry == null ? null : new Arrival(geometry, frequency, amplitude, delay, phase);
    }

    boolean observingRaw() { return raw != null; }

    void publishRaw() {
        if (raw == null) return;
        for (int i = 0; i < size(); i++) {
            var arrival = rawArrivals[i];
            if (arrival != null) raw.offer(arrival.geometry(), arrival.frequency(), arrival.amplitude(), arrival.delay(), arrival.phase());
        }
    }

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
        if (raw != null) partialSelection.observe(raw);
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
        if (raw != null) {
            var geometry = new Geometry[output / 3];
            for (int i = 0; i < geometry.length; i++) if (rawArrivals[i] != null) geometry[i] = rawArrivals[i].geometry();
            return dependency == null ? StationaryJointPathCache.Paths.ofDiffraction(stationaryValues, output / 3, profileJointFallback, geometry) : StationaryJointPathCache.Paths.ofDependency(stationaryValues, output / 3, dependency, geometry);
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
        if (raw != null) Arrays.fill(rawArrivals, null);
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
        if (raw == null) insert(frequency, amplitude, delay, phase);
        else store(raw.take(frequency, amplitude, delay, phase), frequency, amplitude, delay, phase);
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
        if (raw == null) acceptSpectral(frequency, amplitude, delay, phase);
        else if (amplitude > minimumAmplitude()) store(new Geometry(List.of(RawWaveTrace.vec(edge)), DIFFRACTION), frequency, amplitude, delay, phase);
    }

    void acceptPair(double frequency, double amplitude, double delay, double phase, WavePathGeometry.Point first, WavePathGeometry.Point second, WaveDiffractionPaths.Frame frame) {
        if (raw == null) acceptSpectral(frequency, amplitude, delay, phase);
        else if (amplitude > minimumAmplitude()) store(new Geometry(List.of(RawWaveTrace.vec(frame == null ? first : frame.worldPoint(first)), RawWaveTrace.vec(frame == null ? second : frame.worldPoint(second))), DIFFRACTION), frequency, amplitude, delay, phase);
    }

    void acceptMixed(double frequency, double amplitude, double delay, double phase, WavePathGeometry.Point bounce, WavePathGeometry.Point edge, boolean reverse) {
        if (raw == null) acceptSpectral(frequency, amplitude, delay, phase);
        else if (amplitude > minimumAmplitude()) {
            var a = RawWaveTrace.vec(bounce);
            var b = RawWaveTrace.vec(edge);
            store(new Geometry(reverse ? List.of(b, a) : List.of(a, b), REFLECTION | DIFFRACTION), frequency, amplitude, delay, phase);
        }
    }

    @Override
    public void acceptDepth(int depth, double amplitude, double delay, double phase) {
        if (depth != 0) accept(amplitude, delay, phase);
    }

    @Override
    public void accept(WavePathGeometry.Point edge, double amplitude, double delay, double phase) {
        if (raw == null) accept(amplitude, delay, phase);
        else acceptEdge(frequency, amplitude, delay, phase, edge);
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

    void restoreRaw(Geometry[] geometry) {
        if (raw == null || geometry == null) return;
        for (int i = 0; i < size() && i < geometry.length; i++) {
            int slot = i * 4;
            if (geometry[i] != null) rawArrivals[i] = new Arrival(geometry[i], values[slot + 3], values[slot], values[slot + 1], values[slot + 2]);
        }
    }

    void replayInto(WaveArrivalSelection selection) {
        if (raw == null || selection.raw == null) {
            for (int i = 0; i < count; i += 4) selection.acceptSpectral(values[i + 3], values[i], values[i + 1], values[i + 2]);
        } else {
            for (int i = 0; i < count; i += 4) {
                var arrival = rawArrivals[i / 4];
                selection.store(arrival == null ? null : arrival.geometry(), values[i + 3], values[i], values[i + 1], values[i + 2]);
            }
        }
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
