package com.krimzik.spectra.api.material;

import com.krimzik.spectra.propagation.WaveBoundaryAccumulator;
import com.krimzik.spectra.propagation.WaveMedium;
import com.krimzik.spectra.propagation.geometry.MaterialBoundaryScanner;
import dev.ryanhcode.sable.companion.SubLevelAccess;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.Vec3;

import java.util.List;
import java.util.Objects;

public final class MinecraftCombinedWavePath implements FrequencyMaterialAttenuation.MaterialSegmentConsumer, MaterialBoundaryScanner.BoundaryConsumer<ResourceLocation> {
    private final MinecraftMaterialPropagation propagation;
    private final MinecraftWaveMediumResolver resolver;
    private final WaveBoundaryAccumulator boundaries = new WaveBoundaryAccumulator();
    private final ThreadLocal<SnapshotWorkspace> snapshotWorkspaces = ThreadLocal.withInitial(SnapshotWorkspace::new);
    private final ThreadLocal<CombinedWorkspace> combinedWorkspaces = ThreadLocal.withInitial(CombinedWorkspace::new);

    private ResourceLocation previousMaterial;
    private double frequencyHz;
    private double pathLength;
    private double lossDb;
    private double attenuationFactor = Double.NaN;
    private boolean reflectionEnabled;
    private boolean attenuationEnabled;
    private FrequencyMaterialRules.FrequencyLossLookup frequencyLoss;

    public MinecraftCombinedWavePath(MinecraftMaterialPropagation propagation, MinecraftWaveMediumResolver resolver) {
        this.propagation = Objects.requireNonNull(propagation);
        this.resolver = Objects.requireNonNull(resolver);

        if (resolver.hasStateSpecificRules()) {
            throw new IllegalArgumentException("Unified cached paths require named material properties");
        }
    }

    public double evaluate(Vec3 start, Vec3 end, List<? extends SubLevelAccess> candidates, double frequencyHz) {
        return evaluate(start, end, candidates, frequencyHz, FrequencyMaterialConfig.reflectionEnabled());
    }

    public double evaluate(Vec3 start, Vec3 end, List<? extends SubLevelAccess> candidates, double frequencyHz, boolean reflectionEnabled) {
        Objects.requireNonNull(start);
        Objects.requireNonNull(end);
        Objects.requireNonNull(candidates);

        if (!Double.isFinite(frequencyHz) || frequencyHz <= 0.0) {
            throw new IllegalArgumentException("Invalid frequency");
        }

        double distance = start.distanceTo(end);

        if (!Double.isFinite(distance)) {
            throw new IllegalArgumentException("Invalid path distance");
        }

        this.frequencyHz = frequencyHz;
        this.frequencyLoss = FrequencyMaterialRules.frequencyLossLookup(frequencyHz);
        this.pathLength = distance;
        this.reflectionEnabled = reflectionEnabled;
        this.attenuationEnabled = FrequencyMaterialAttenuation.enabled();

        previousMaterial = null;
        lossDb = 0.0;
        attenuationFactor = Double.NaN;
        boundaries.reset();

        if (candidates.isEmpty()) {
            double attenuation = propagation.factorWithWorldLossSegments(start, end, this);
            if (!Double.isFinite(attenuation)) {
                return Double.NaN;
            }

            attenuationFactor = attenuationEnabled ? FrequencyMaterialRules.amplitudeFactor(lossDb) : 1.0;
        } else {
            boolean complete = propagation.forEachCombinedMaterialLossSegment(start, end, candidates, this);
            if (!complete) {
                return Double.NaN;
            }

            attenuationFactor = attenuationEnabled ? FrequencyMaterialRules.amplitudeFactor(lossDb) : 1.0;
        }

        return attenuationFactor * boundaries.directAmplitudeFactor();
    }

    @Override
    public void accept(ResourceLocation material, double startFraction, double endFraction, int enteredAxes) {
        throw new IllegalStateException("Missing exact material attenuation");
    }

    @Override
    public void acceptWithLoss(ResourceLocation material, double startFraction, double endFraction, int enteredAxes, double decibelsPerMeter) {
        if (previousMaterial != null && !previousMaterial.equals(material)) {
            onBoundary(previousMaterial, material, startFraction, enteredAxes);
        }

        if (attenuationEnabled) {
            double effectiveLoss = frequencyLoss == null ? decibelsPerMeter : frequencyLoss.loss(material, decibelsPerMeter);
            lossDb = Math.fma(effectiveLoss, pathLength * (endFraction - startFraction), lossDb);
        }

        previousMaterial = material;
    }

    @Override
    public void onBoundary(ResourceLocation from, ResourceLocation to, double fraction, int crossedAxes) {
        WaveMedium first = resolver.resolveMaterial(from, frequencyHz);
        WaveMedium second = resolver.resolveMaterial(to, frequencyHz);

        boundaries.crossNormal(first, second, reflectionEnabled);
    }

    private static final class SnapshotWorkspace implements FrequencyMaterialAttenuation.MaterialTransitionConsumer {
        final WaveBoundaryAccumulator boundaries = new WaveBoundaryAccumulator();

        MinecraftWaveMediumResolver resolver;
        ResourceLocation previous;
        WaveMedium previousMedium;
        double frequencyHz;
        boolean busy;
        boolean profileBoundaries;
        long boundaryNanos;

        void begin(MinecraftWaveMediumResolver resolver, double frequencyHz) {
            busy = true;
            this.resolver = resolver;
            this.frequencyHz = frequencyHz;
            previous = null;
            previousMedium = null;
            profileBoundaries = false;
            boundaryNanos = 0L;
            boundaries.reset();
        }

        @Override
        public void accept(ResourceLocation material, double startFraction, double endFraction, int enteredAxes) {
            if (previous != null && !previous.equals(material)) {
                long boundaryStarted = profileBoundaries ? System.nanoTime() : 0L;
                WaveMedium from = previousMedium == null ? resolver.resolveMaterial(previous, frequencyHz) : previousMedium;
                WaveMedium to = resolver.resolveMaterial(material, frequencyHz);

                boundaries.crossNormal(from, to, true);
                previousMedium = to;

                if (profileBoundaries) {
                    boundaryNanos += System.nanoTime() - boundaryStarted;
                }
            }

            previous = material;
        }

        void end() {
            previous = null;
            previousMedium = null;
            resolver = null;
            busy = false;
        }
    }

    public double factorSnapshot(FrequencyMaterialWorldSnapshot snapshot, Vec3 start, Vec3 end, double frequencyHz) {
        return factorSnapshot(snapshot, start, end, frequencyHz, Double.NaN);
    }

    public double factorSnapshot(FrequencyMaterialWorldSnapshot snapshot, Vec3 start, Vec3 end, double frequencyHz, double distanceMeters) {
        SnapshotWorkspace workspace = snapshotWorkspaces.get();

        if (workspace.busy) {
            workspace = new SnapshotWorkspace();
        }

        workspace.begin(resolver, frequencyHz);

        try {
            double attenuation = FrequencyMaterialAttenuation.factorSnapshotWithMaterials(snapshot, start, end, workspace, distanceMeters, frequencyHz);
            return Double.isFinite(attenuation) ? attenuation * workspace.boundaries.directAmplitudeFactor() : Double.NaN;
        } finally {
            workspace.end();
        }
    }

    double factorSnapshotProfiled(FrequencyMaterialWorldSnapshot snapshot, Vec3 start, Vec3 end, double frequencyHz, double distanceMeters, FrequencySableReceptionSnapshot.SampleTimings timings) {
        SnapshotWorkspace workspace = snapshotWorkspaces.get();

        if (workspace.busy) {
            workspace = new SnapshotWorkspace();
        }

        workspace.begin(resolver, frequencyHz);
        workspace.profileBoundaries = true;

        try {
            long worldStarted = System.nanoTime();

            double attenuation = FrequencyMaterialAttenuation.factorSnapshotWithMaterials(snapshot, start, end, workspace, distanceMeters, frequencyHz);

            timings.worldNanos += System.nanoTime() - worldStarted - workspace.boundaryNanos;
            timings.waveNanos += workspace.boundaryNanos;

            long waveStarted = System.nanoTime();
            double result = Double.isFinite(attenuation) ? attenuation * workspace.boundaries.directAmplitudeFactor() : Double.NaN;

            timings.waveNanos += System.nanoTime() - waveStarted;

            return result;
        } finally {
            workspace.end();
        }
    }

    private static final class CombinedWorkspace implements FrequencyMaterialAttenuation.MaterialSegmentConsumer {
        final WaveBoundaryAccumulator transmission = new WaveBoundaryAccumulator();
        MinecraftWaveMediumResolver resolver;
        FrequencyMaterialRules.FrequencyLossLookup frequencyLoss;
        ResourceLocation previous;
        double distance;
        double frequencyHz;
        double loss;
        boolean attenuationEnabled;
        boolean busy;

        void begin(MinecraftWaveMediumResolver resolver, double distance, double frequencyHz, boolean attenuationEnabled) {
            busy = true;
            this.resolver = resolver;
            this.distance = distance;
            this.frequencyHz = frequencyHz;
            this.attenuationEnabled = attenuationEnabled;
            frequencyLoss = attenuationEnabled ? FrequencyMaterialRules.frequencyLossLookup(frequencyHz) : null;
            previous = null;
            loss = 0.0;
            transmission.reset();
        }

        @Override
        public void accept(ResourceLocation material, double from, double to, int axes) {
            throw new IllegalStateException("Missing exact material attenuation");
        }

        @Override
        public void acceptWithLoss(ResourceLocation material, double from, double to, int axes, double decibelsPerMeter) {
            if (previous != null && !previous.equals(material)) {
                transmission.crossNormal(resolver.resolveMaterial(previous, frequencyHz), resolver.resolveMaterial(material, frequencyHz), true);
            }

            if (attenuationEnabled) {
                double coefficient = frequencyLoss == null ? decibelsPerMeter : frequencyLoss.loss(material, decibelsPerMeter);
                loss = Math.fma(coefficient, distance * (to - from), loss);
            }

            previous = material;
        }

        double factor() {
            double attenuation = attenuationEnabled ? FrequencyMaterialRules.amplitudeFactor(loss) : 1.0;
            return attenuation * transmission.directAmplitudeFactor();
        }

        void end() {
            resolver = null;
            frequencyLoss = null;
            previous = null;
            busy = false;
        }
    }

    public double factorSnapshotCombined(MaterialPathOverlay overlay, double distance, double frequencyHz, boolean attenuationEnabled) {
        if (!Double.isFinite(distance) || distance < 0.0 || !Double.isFinite(frequencyHz) || frequencyHz <= 0.0) {
            throw new IllegalArgumentException("Invalid snapshot wave path");
        }

        CombinedWorkspace workspace = combinedWorkspaces.get();
        if (workspace.busy) workspace = new CombinedWorkspace();
        workspace.begin(resolver, distance, frequencyHz, attenuationEnabled);

        try {
            return overlay.replayWithLoss(workspace) ? workspace.factor() : Double.NaN;
        } finally {
            workspace.end();
        }
    }

    public double attenuationFactor() {
        return attenuationFactor;
    }

    public double transmissionAmplitudeFactor() {
        return boundaries.directAmplitudeFactor();
    }

    public double transmittedEnergyFraction() {
        return boundaries.transmittedEnergyFraction();
    }

    public double reflectedEnergyFraction() {
        return boundaries.reflectedEnergyFraction();
    }

    public int boundaryCount() {
        return boundaries.boundaryCount();
    }
}