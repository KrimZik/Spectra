package com.krimzik.spectra.api.material;

import com.krimzik.spectra.math.WaveLosslessRegion;
import com.krimzik.spectra.math.WavePathGeometry.Point;
import com.krimzik.spectra.math.WavePathSolver;

class SnapshotWaveTransmission implements WavePathSolver.CoordinateTransmission {
    private final FrequencyMaterialWorldSnapshot snapshot;
    private final FrequencyMaterialRules.FrequencyLossLookup loss;
    private final WaveLosslessRegion region;
    private final boolean adaptiveRegions;

    SnapshotWaveTransmission(FrequencyMaterialWorldSnapshot snapshot, double frequency, WaveLosslessRegion region) {
        this(snapshot, FrequencyMaterialRules.frequencyLossLookup(frequency), region, false);
    }

    SnapshotWaveTransmission(FrequencyMaterialWorldSnapshot snapshot, FrequencyMaterialRules.FrequencyLossLookup loss, WaveLosslessRegion region, boolean adaptiveRegions) {
        this.snapshot = snapshot;
        this.loss = loss;
        this.region = loss == null && FrequencyMaterialRules.activeFrequencyLookup() == null ? region : null;
        this.adaptiveRegions = adaptiveRegions;
    }

    @Override
    public double factorCoordinates(double fromX, double fromY, double fromZ, double toX, double toY, double toZ, double distance) {
        if (!snapshot.enabled()) return 1.0;
        if (region != null && region.containsSegment(fromX, fromY, fromZ, toX, toY, toZ)) {
            bypassed(1);
            return 1.0;
        }

        return FrequencyMaterialAttenuation.waveAmplitudeFactor(FrequencyMaterialAttenuation.snapshotWaveLossDb(snapshot, fromX, fromY, fromZ, toX, toY, toZ, distance, loss, adaptiveRegions));
    }

    @Override
    public double reflectedFactor(Point from, double x, double y, double z, Point to, double first, double second) {
        if (!snapshot.enabled()) return 1.0;
        if (region != null && region.containsReflection(from, x, y, z, to)) {
            bypassed(2);
            return 1.0;
        }

        return FrequencyMaterialAttenuation.factorSnapshotWavePath(snapshot, from.x(), from.y(), from.z(), x, y, z, to.x(), to.y(), to.z(), first, second, loss, adaptiveRegions);
    }

    void bypassed(int segments) {}
}