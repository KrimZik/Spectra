package com.krimzik.spectra.api.material;

import java.util.Objects;

final class StructureMaterialCoverage {
    private final StructureMaterialSnapshot snapshot;
    private final WaveMaterialGeometryCache.Bounds bounds;
    private volatile StructureMaterialGeometry preparedGeometry;

    StructureMaterialCoverage(StructureMaterialSnapshot snapshot, WaveMaterialGeometryCache.Bounds bounds) {
        this.snapshot = snapshot;
        this.bounds = bounds;
    }

    StructureMaterialSnapshot snapshot() { return snapshot; }
    WaveMaterialGeometryCache.Bounds bounds() { return bounds; }

    StructureMaterialGeometry prepareGeometry(MinecraftWaveMediumResolver resolver) {
        Objects.requireNonNull(resolver);
        snapshot.requireCurrentRules();
        var result = preparedGeometry;
        if (result != null && result.resolver() == resolver) return result;
        synchronized (this) {
            snapshot.requireCurrentRules();
            result = preparedGeometry;
            if (result != null && result.resolver() == resolver) return result;
            result = StructureMaterialGeometry.prepare(this, resolver);
            snapshot.requireCurrentRules();
            preparedGeometry = result;
            return result;
        }
    }
}