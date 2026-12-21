package com.krimzik.spectra.api.material;

import dev.ryanhcode.sable.companion.SubLevelAccess;

import java.util.List;

public final class StructureDirectReception {
    private final FrequencySableReceptionSnapshot direct;
    private final StructureWaveScope.Snapshot dependencies;

    StructureDirectReception(FrequencySableReceptionSnapshot direct, StructureWaveScope.Snapshot dependencies) {
        direct.requireDistinctOwners(dependencies.structures());
        this.direct = direct;
        this.dependencies = dependencies;
    }

    public double factor(int index, double frequencyHz, boolean reflection, MinecraftCombinedWavePath wave, double distanceMeters) {
        return direct.factorWithStructures(index, frequencyHz, reflection, wave, distanceMeters, dependencies.structures());
    }

    FrequencySableReceptionSnapshot receptionSnapshot() { return new RegisteredStructureReceptionSnapshot(direct, this); }

    public boolean hasCapturedStructures() { return !dependencies.structures().isEmpty(); }

    public boolean capturedStateStillCurrent() {
        return dependencies.currentGeometry() && direct.capturedStateStillCurrent();
    }

    public boolean stationaryDependenciesCurrent(List<? extends SubLevelAccess> nativeShips) {
        return dependencies.stationary() && dependencies.currentPose(true) && direct.stationaryShipDependenciesCurrent(nativeShips);
    }

    public boolean currentOnServer(List<? extends SubLevelAccess> nativeShips) {
        return dependencies.currentPose(false) && direct.currentOnServer(nativeShips);
    }

    public boolean samePropagationInputs(StructureDirectReception other) {
        return this == other || other != null && dependencies == other.dependencies && direct.samePropagationInputs(other.direct);
    }
}
