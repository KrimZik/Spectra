package com.krimzik.spectra.api.material;

import com.krimzik.spectra.math.WavePathGeometry;
import com.krimzik.spectra.propagation.geometry.SegmentAabbClip;
import net.minecraft.resources.ResourceLocation;

import java.util.function.Supplier;

final class SnapshotDiffractionLegs extends MaterialLossAccumulator implements WaveDiffractionPaths.AirLeg {
    private static final ThreadLocal<SnapshotDiffractionLegs> WORKSPACE = ThreadLocal.withInitial(SnapshotDiffractionLegs::new);
    private FrequencyMaterialWorldSnapshot snapshot;
    private MinecraftJointWavePath.Geometry geometry;
    private FrequencyMaterialRules.FrequencyLossLookup lookup;
    private boolean air, moving, busy, airLegProof;
    private double emitted;
    private double localFrequency;
    private WaveDependencyBounds.Builder dependency;
    private boolean tracing, traceComplete;
    private final SegmentAabbClip.Interval airInterval = new SegmentAabbClip.Interval();

    private SnapshotDiffractionLegs() {}

    SnapshotDiffractionLegs(FrequencyMaterialWorldSnapshot snapshot, double frequency) {
        this(snapshot, null, frequency);
    }

    SnapshotDiffractionLegs(MinecraftJointWavePath.Geometry geometry, double frequency) {
        this(geometry.snapshot, geometry, frequency);
    }

    private SnapshotDiffractionLegs(FrequencyMaterialWorldSnapshot snapshot, MinecraftJointWavePath.Geometry geometry, double frequency) {
        begin(snapshot, geometry, frequency);
    }

    static SnapshotDiffractionLegs acquire(FrequencyMaterialWorldSnapshot snapshot, double frequency) {
        return acquire(snapshot, null, frequency);
    }

    static SnapshotDiffractionLegs acquire(MinecraftJointWavePath.Geometry geometry, double frequency) {
        return acquire(geometry.snapshot, geometry, frequency);
    }

    private static SnapshotDiffractionLegs acquire(FrequencyMaterialWorldSnapshot snapshot, MinecraftJointWavePath.Geometry geometry, double frequency) {
        var workspace = WORKSPACE.get();
        if (workspace.busy) workspace = new SnapshotDiffractionLegs();
        workspace.begin(snapshot, geometry, frequency);
        return workspace;
    }

    private void begin(FrequencyMaterialWorldSnapshot snapshot, MinecraftJointWavePath.Geometry geometry, double frequency) {
        this.lookup = FrequencyMaterialRules.frequencyLossLookup(frequency);
        this.snapshot = snapshot;
        this.geometry = geometry;
        this.emitted = frequency;
        moving = false;
        airLegProof = geometry == null && !FrequencyMaterialAttenuation.profilingSnapshotPath() && snapshot.supportsAirLegProof();
        busy = true;
    }

    void release() {
        end();
        snapshot = null;
        geometry = null;
        lookup = null;
        moving = tracing = false;
        busy = false;
    }

    void beginDependency(WavePathGeometry.Point from, WavePathGeometry.Point to) {
        if (dependency == null) dependency = new WaveDependencyBounds.Builder();
        dependency.resetTrace();
        dependency.include(from.x(), from.y(), from.z());
        dependency.include(to.x(), to.y(), to.z());
        tracing = traceComplete = true;
    }

    WaveDependencyBounds finishDependency(int shipIndex) {
        tracing = false;
        if (!traceComplete) return null;
        if (geometry != null) for (int i = 0; i < geometry.ships.size(); i++) {
            if (i != shipIndex && !dependency.separated(geometry.ships.get(i).worldBounds)) return null;
        }
        return dependency.freeze(0.0);
    }

    private boolean scan(WavePathGeometry.Point from, WavePathGeometry.Point to, double distance) {
        if (!tracing) return scanMaterials(from, to, distance);
        dependency.includeSegment(from.x(), from.y(), from.z(), to.x(), to.y(), to.z());
        boolean complete = scanMaterials(from, to, distance);
        traceComplete &= complete;
        return complete;
    }

    private boolean scanMaterials(WavePathGeometry.Point from, WavePathGeometry.Point to, double distance) {
        air = true;
        beginLossOnly(moving ? null : lookup, distance);
        if (geometry == null) {
            if (airLegProof && distance > 0.0 && !FrequencyMaterialAttenuation.profilingSnapshotPath()) {
                double loss = snapshot.provenAirLeg(from.x(), from.y(), from.z(), to.x(), to.y(), to.z(), airInterval);
                if (!Double.isNaN(loss)) {
                    if (loss == Double.POSITIVE_INFINITY) air = false;
                    else acceptWithLoss(FrequencyMaterialClassifier.AIR, 0.0, 1.0, 0, loss);
                    return true;
                }
            }
            return FrequencyMaterialAttenuation.collectValidatedSnapshotMaterials(snapshot, from.x(), from.y(), from.z(), to.x(), to.y(), to.z(), this);
        }
        var traversal = CapturedMaterialTraversal.acquire(false);
        try {
            traversal.requireCompleteCoverage();
            return geometry.collect(traversal, from.x(), from.y(), from.z(), to.x(), to.y(), to.z(), false) && traversal.overlay.replayWithLoss(this);
        } finally {
            traversal.release();
        }
    }

    int obstruction(WavePathGeometry.Point from, WavePathGeometry.Point to) {
        return !scan(from, to, from.distanceTo(to)) ? -1 : air ? 0 : 1;
    }

    @Override
    public Supplier<WaveDiffractionPaths.PartitionLeg> partitionLegs() {
        if (tracing || FrequencyMaterialRules.collectingMovingBand() || FrequencyMaterialAttenuation.profilingSnapshotPath()) return null;
        var captured = FrequencyMaterialRules.activeFrequencyProfiles();
        var capturedSnapshot = snapshot;
        var capturedGeometry = geometry;
        double capturedFrequency = emitted;
        return () -> {
            FrequencyMaterialRules.useCapturedFrequencyProfiles(captured);
            SnapshotDiffractionLegs legs;
            try {
                legs = acquire(capturedSnapshot, capturedGeometry, capturedFrequency);
            } catch (RuntimeException | Error exception) {
                FrequencyMaterialRules.clearCapturedFrequencyProfiles();
                throw exception;
            }
            return new WaveDiffractionPaths.PartitionLeg() {
                @Override
                public double lossDb(WavePathGeometry.Point from, WavePathGeometry.Point to, double distance) { return legs.lossDb(from, to, distance); }

                @Override
                public double lossDbAtFrequency(WavePathGeometry.Point from, WavePathGeometry.Point to, double distance, double frequency) { return legs.lossDbAtFrequency(from, to, distance, frequency); }

                @Override
                public void close() {
                    try {
                        legs.release();
                    } finally {
                        FrequencyMaterialRules.clearCapturedFrequencyProfiles();
                    }
                }
            };
        };
    }

    @Override
    public double lossDb(WavePathGeometry.Point from, WavePathGeometry.Point to, double distance) {
        return scan(from, to, distance) && air ? snapshot.enabled() ? lossDb() : 0.0 : Double.NaN;
    }

    @Override
    public double lossDbAtFrequency(WavePathGeometry.Point from, WavePathGeometry.Point to, double distance, double localFrequency) {
        this.localFrequency = localFrequency;
        moving = true;
        try {
            return lossDb(from, to, distance);
        } finally {
            moving = false;
        }
    }

    @Override
    public void acceptWithLoss(ResourceLocation material, double from, double to, int axes, double loss) {
        if (to <= from) return;
        if (!FrequencyMaterialClassifier.AIR.equals(material)) air = false;
        if (air && snapshot.enabled()) super.acceptWithLoss(material, from, to, axes, moving ? FrequencyMaterialRules.lossInMaterialFrame(material, loss, emitted, localFrequency) : loss);
    }
}