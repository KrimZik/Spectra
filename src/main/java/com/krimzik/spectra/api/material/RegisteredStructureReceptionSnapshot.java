package com.krimzik.spectra.api.material;

import com.krimzik.spectra.api.FrequencySignal;
import dev.ryanhcode.sable.companion.SubLevelAccess;

import java.util.List;

final class RegisteredStructureReceptionSnapshot extends FrequencySableReceptionSnapshot {
    private final FrequencySableReceptionSnapshot nativeSnapshot;
    private final StructureDirectReception registered;

    RegisteredStructureReceptionSnapshot(FrequencySableReceptionSnapshot nativeSnapshot, StructureDirectReception registered) {
        super(nativeSnapshot);
        this.nativeSnapshot = nativeSnapshot;
        this.registered = registered;
    }

    @Override
    public boolean hasRegisteredStructureCapture() { return true; }

    @Override
    public boolean hasCapturedShips() { return registered.hasCapturedStructures() || nativeSnapshot.hasCapturedShips(); }

    @Override
    public boolean hasMaterialShipDependencies() { return registered.hasCapturedStructures() || nativeSnapshot.hasMaterialShipDependencies(); }

    @Override
    public boolean hasShipIntersections(int index) { return registered.hasCapturedStructures() || nativeSnapshot.hasShipIntersections(index); }

    @Override
    public double factor(int index, double frequencyHz, boolean reflection, MinecraftCombinedWavePath wave) {
        return registered.factor(index, frequencyHz, reflection, wave, Double.NaN);
    }

    @Override
    public double factor(int index, double frequencyHz, boolean reflection, MinecraftCombinedWavePath wave, double distanceMeters) {
        return registered.factor(index, frequencyHz, reflection, wave, distanceMeters);
    }

    @Override
    public WorkerSample sampleFactor(int index, double frequencyHz, boolean reflection, MinecraftCombinedWavePath wave, double distanceMeters) {
        if (!registered.hasCapturedStructures()) return nativeSnapshot.sampleFactor(index, frequencyHz, reflection, wave, distanceMeters);
        long started = System.nanoTime();
        double factor = registered.factor(index, frequencyHz, reflection, wave, distanceMeters);
        long total = System.nanoTime() - started;
        return new WorkerSample(factor, true, total, 0L, 0L, 0L, total);
    }

    @Override
    public boolean evaluateRefractedWorld(int index, double rangeMeters, double frequencyHz, double propagationSpeed, boolean boundaryTransmission, MinecraftCombinedWavePath wave, MinecraftRefractedWavePath.Result result) {
        if (!registered.hasCapturedStructures()) return nativeSnapshot.evaluateRefractedWorld(index, rangeMeters, frequencyHz, propagationSpeed, boundaryTransmission, wave, result);
        result.clear();
        return false;
    }

    @Override
    public boolean noCurrentShipIntersections(List<? extends SubLevelAccess> candidates) {
        return !registered.hasCapturedStructures() && registered.stationaryDependenciesCurrent(candidates) && nativeSnapshot.noCurrentShipIntersections(candidates);
    }

    @Override
    public boolean stationaryShipDependenciesCurrent(List<? extends SubLevelAccess> candidates) {
        return registered.stationaryDependenciesCurrent(candidates);
    }

    @Override
    public boolean capturedStateStillCurrent() { return registered.capturedStateStillCurrent(); }

    @Override
    public boolean currentOnServer(List<? extends SubLevelAccess> currentShips) { return registered.currentOnServer(currentShips); }

    @Override
    public boolean samePropagationInputs(FrequencySableReceptionSnapshot other) {
        return this == other || other instanceof RegisteredStructureReceptionSnapshot snapshot && registered.samePropagationInputs(snapshot.registered);
    }

    @Override
    public StationaryBandPath prepareStraightBandFactor(int index, double distance, double frequency, double expectedFactor) {
        return registered.hasCapturedStructures() ? null : nativeSnapshot.prepareStraightBandFactor(index, distance, frequency, expectedFactor);
    }

    @Override
    public StationaryBandPath prepareStationaryBandDirect(int index, FrequencySignal carrier, MinecraftRefractedWavePath.Result result) { return registered.hasCapturedStructures() ? null : nativeSnapshot.prepareStationaryBandDirect(index, carrier, result); }
}
