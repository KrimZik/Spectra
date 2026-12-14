package com.krimzik.spectra.api.material;

import java.util.Locale;

final class FrequencyMaterialCaptureProfile implements AutoCloseable {
    private static final ThreadLocal<FrequencyMaterialCaptureProfile> ACTIVE = new ThreadLocal<>();

    long builderSetupNanos;
    long chunkLookupNanos;
    long coverageNanos;
    long sectionAccessNanos;
    long copyNanos;
    long paletteNanos;
    long classificationNanos;
    long summaryNanos;
    long freezeNanos;
    long validationNanos;
    long jointScopeNanos;
    long geometryEntryNanos;
    long worldCaptureNanos;
    long shipDiscoveryNanos;
    long shipCaptureNanos;
    long shipMotionNanos;
    long assemblyNanos;
    int chunkLookups;
    int missingChunks;
    int sectionRequests;
    int sharedSectionReuses;
    int sharedSnapshotReuses;
    int freshSnapshots;
    int uniformSnapshots;
    int classifiedStates;
    int airSections;

    private FrequencyMaterialCaptureProfile() {}

    static FrequencyMaterialCaptureProfile begin() {
        if (ACTIVE.get() != null) throw new IllegalStateException("Material capture profiling already active");
        var profile = new FrequencyMaterialCaptureProfile();
        ACTIVE.set(profile);
        return profile;
    }

    static FrequencyMaterialCaptureProfile current() {
        return ACTIVE.get();
    }

    @Override
    public void close() {
        if (ACTIVE.get() != this) throw new IllegalStateException("Invalid material capture profiling scope");
        ACTIVE.remove();
    }

    String summary() {
        return String.format(Locale.ROOT, "chunkLookups=%d missingChunks=%d sectionRequests=%d sharedSectionReuses=%d sharedSnapshotReuses=%d freshSnapshots=%d cachedSnapshots=%d airSections=%d uniformSnapshots=%d classifiedStates=%d builderSetupMs=%.3f coverageMs=%.3f chunkLookupMs=%.3f sectionAccessMs=%.3f paletteCopyMs=%.3f paletteEnumerationMs=%.3f classificationMs=%.3f sectionSummaryMs=%.3f freezeMs=%.3f cacheValidationMs=%.3f jointScopeMs=%.3f geometryEntryMs=%.3f worldCaptureMs=%.3f shipDiscoveryMs=%.3f shipCaptureMs=%.3f shipMotionMs=%.3f assemblyMs=%.3f", chunkLookups, missingChunks, sectionRequests, sharedSectionReuses, sharedSnapshotReuses, freshSnapshots, Math.max(0, sectionRequests - freshSnapshots), airSections, uniformSnapshots, classifiedStates, builderSetupNanos * 1.0e-6, coverageNanos * 1.0e-6, chunkLookupNanos * 1.0e-6, sectionAccessNanos * 1.0e-6, copyNanos * 1.0e-6, Math.max(0L, paletteNanos - classificationNanos) * 1.0e-6, classificationNanos * 1.0e-6, summaryNanos * 1.0e-6, freezeNanos * 1.0e-6, validationNanos * 1.0e-6, jointScopeNanos * 1.0e-6, geometryEntryNanos * 1.0e-6, worldCaptureNanos * 1.0e-6, shipDiscoveryNanos * 1.0e-6, shipCaptureNanos * 1.0e-6, shipMotionNanos * 1.0e-6, assemblyNanos * 1.0e-6);
    }
}