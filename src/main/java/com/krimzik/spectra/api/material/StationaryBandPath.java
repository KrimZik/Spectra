package com.krimzik.spectra.api.material;

import com.krimzik.spectra.api.FrequencySignal;
import com.krimzik.spectra.api.RawWaveTrace;
import com.krimzik.spectra.math.MaterialAttenuationMath;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.ApiStatus;

import java.util.Arrays;
import java.util.HashMap;
import java.util.function.IntToDoubleFunction;

@ApiStatus.Internal
public class StationaryBandPath {
    private static final ThreadLocal<LossProfile> PROFILES = ThreadLocal.withInitial(LossProfile::new);
    private final ResourceLocation[] materials;
    private final double[] losses;
    private final double amplitude, delay, phase;

    private StationaryBandPath(ResourceLocation[] materials, double[] losses, double amplitude, double delay, double phase) {
        this.materials = materials;
        this.losses = losses;
        this.amplitude = amplitude;
        this.delay = delay;
        this.phase = phase;
    }

    public RawWaveTrace.Geometry rawGeometry() { return null; }

    private static final class ObservedBandPath extends StationaryBandPath {
        private final RawWaveTrace.Geometry geometry;

        private ObservedBandPath(StationaryBandPath path, RawWaveTrace.Geometry geometry) {
            super(path.materials, path.losses, path.amplitude, path.delay, path.phase);
            this.geometry = geometry;
        }

        @Override
        public RawWaveTrace.Geometry rawGeometry() { return geometry; }
    }

    public double delay() { return delay; }
    public double phase() { return phase; }

    public double amplitudeAt(double frequency) {
        return amplitude * FrequencyMaterialRules.amplitudeFactor(lossAt(frequency));
    }

    private double lossAt(double frequency) {
        var lookup = FrequencyMaterialRules.frequencyLossLookup(frequency);
        double loss = 0.0;
        for (int i = 0; i < losses.length; i++) loss += lookup == null ? losses[i] : lookup.loss(materials[i], losses[i]);
        return loss;
    }

    static StationaryBandPath prepare(MinecraftJointWavePath.Geometry geometry, Vec3 source, Vec3 receiver, MinecraftJointWavePath.Result result, FrequencySignal signal) {
        if (!result.valid() || !geometry.current()) return null;
        double amplitude = signal.amplitude() / Math.max(1.0, result.distance()) * Math.sqrt(result.transmittedEnergyFraction()) * result.reflectionMagnitude();
        var prepared = prepare(geometry.snapshot, geometry, source, receiver, result.crossingCount(), result::x, result::y, result::z, result.attenuationDb(), amplitude, result.delaySeconds(), result.phaseOffset(signal.phaseRadians()), signal.frequencyHz());
        if (prepared != null && RawWaveTrace.present() != null) prepared = new ObservedBandPath(prepared, RawWaveTrace.geometry(result.crossingCount(), result::x, result::y, result::z, result::reflection));
        return prepared;
    }

    static StationaryBandPath prepare(FrequencyMaterialWorldSnapshot snapshot, Vec3 source, Vec3 receiver, MinecraftRefractedWavePath.Result result, FrequencySignal signal) {
        if (!result.valid() || !snapshot.materialRulesCurrent()) return null;
        double amplitude = signal.amplitude() / Math.max(1.0, result.distance()) * Math.sqrt(result.transmittedEnergyFraction());
        var prepared = prepare(snapshot, null, source, receiver, result.crossingCount(), result::x, result::y, result::z, result.attenuationDb(), amplitude, result.delaySeconds(), signal.phaseRadians(), signal.frequencyHz());
        if (prepared != null && RawWaveTrace.present() != null) prepared = new ObservedBandPath(prepared, RawWaveTrace.geometry(result.crossingCount(), result::x, result::y, result::z, index -> false));
        return prepared;
    }

    static StationaryBandPath prepareStraight(FrequencyMaterialWorldSnapshot snapshot, Vec3 source, Vec3 receiver, double distance, double frequency, double expectedFactor) {
        if (!snapshot.enabled() || !snapshot.materialRulesCurrent() || FrequencyMaterialAttenuation.profilingSnapshotPath() || !(distance > 0.0 && Double.isFinite(distance)) || !(expectedFactor > 0.0 && Double.isFinite(expectedFactor))) return null;
        if (Math.min(source.y, receiver.y) < snapshot.minY() || Math.max(source.y, receiver.y) >= snapshot.maxY()) return null;
        if (snapshot.uniformPathCell(source.x, source.y, source.z, receiver.x, receiver.y, receiver.z) != null) return null;
        var builder = acquireProfile();
        try {
            builder.begin(distance);
            if (!FrequencyMaterialAttenuation.collectValidatedSnapshotMaterials(snapshot, source.x, source.y, source.z, receiver.x, receiver.y, receiver.z, builder) || !builder.valid || builder.end != 1.0 || !snapshot.materialRulesCurrent()) return null;
            var result = builder.finish(1.0, 0.0, 0.0);
            double actual = result.amplitudeAt(frequency);
            return Double.isFinite(actual) && Math.abs(actual - expectedFactor) <= 1.0e-12 * expectedFactor ? result : null;
        } catch (IllegalStateException exception) {
            return null;
        } finally {
            builder.release();
        }
    }

    private static StationaryBandPath prepare(FrequencyMaterialWorldSnapshot snapshot, MinecraftJointWavePath.Geometry geometry, Vec3 source, Vec3 receiver, int crossings, IntToDoubleFunction x, IntToDoubleFunction y, IntToDoubleFunction z, double expectedLoss, double amplitude, double delay, double phase, double frequency) {
        var builder = acquireProfile();
        try {
            if (snapshot.enabled()) {
                double ax = source.x, ay = source.y, az = source.z;
                for (int i = 0; i <= crossings; i++) {
                    double bx = i == crossings ? receiver.x : x.applyAsDouble(i), by = i == crossings ? receiver.y : y.applyAsDouble(i), bz = i == crossings ? receiver.z : z.applyAsDouble(i);
                    builder.begin(MaterialAttenuationMath.distanceMeters(bx - ax, by - ay, bz - az));
                    if (builder.distance != 0.0) {
                        boolean collected;
                        if (geometry == null || geometry.ships.isEmpty()) {
                            collected = FrequencyMaterialAttenuation.collectValidatedSnapshotMaterials(snapshot, ax, ay, az, bx, by, bz, builder);
                        } else {
                            var traversal = CapturedMaterialTraversal.acquire(false);
                            try {
                                traversal.requireCompleteCoverage();
                                collected = geometry.collect(traversal, ax, ay, az, bx, by, bz, false) && traversal.overlay.replayWithLoss(builder);
                            } finally {
                                traversal.release();
                            }
                        }
                        if (!collected || !builder.valid || builder.end != 1.0) return null;
                    }
                    ax = bx; ay = by; az = bz;
                }
            }
            if (!snapshot.materialRulesCurrent() || geometry != null && !geometry.current()) return null;
            var result = builder.finish(amplitude, delay, phase);
            double actual = result.lossAt(frequency);
            if (!Double.isFinite(actual) || Math.abs(actual - expectedLoss) > 1.0e-10 * Math.max(1.0, expectedLoss)) return null;
            return result;
        } finally {
            builder.release();
        }
    }

    private static LossProfile acquireProfile() {
        var shared = PROFILES.get();
        var builder = shared.busy ? new LossProfile() : shared;
        builder.busy = true;
        return builder;
    }

    private static final class LossProfile implements FrequencyMaterialAttenuation.MaterialSegmentConsumer {
        private ResourceLocation[] materials = new ResourceLocation[8];
        private double[] losses = new double[8];
        private HashMap<ResourceLocation, Integer> indices;
        private int size;
        private double distance, end;
        private boolean valid, busy;

        private void begin(double distance) {
            this.distance = distance;
            end = 0.0;
            valid = Double.isFinite(distance) && distance >= 0.0;
        }

        @Override
        public void accept(ResourceLocation material, double from, double to, int axes) { valid = false; }

        @Override
        public void acceptWithLoss(ResourceLocation material, double from, double to, int axes, double loss) {
            if (!valid) return;
            if (!(material != null && from == end && to > from && to <= 1.0 && loss >= 0.0 && Double.isFinite(loss))) {
                valid = false;
                return;
            }
            double amount = loss * (distance * (to - from));
            if (amount != 0.0) add(material, amount);
            end = to;
        }

        private void add(ResourceLocation material, double amount) {
            if (indices == null) {
                for (int i = 0; i < size; i++) {
                    if (material.equals(materials[i])) {
                        losses[i] += amount;
                        return;
                    }
                }
                if (size == 16) {
                    indices = new HashMap<>();
                    for (int i = 0; i < size; i++) indices.put(materials[i], i);
                }
            }
            if (indices != null) {
                Integer index = indices.putIfAbsent(material, size);
                if (index != null) {
                    losses[index] += amount;
                    return;
                }
            }

            if (size == materials.length) {
                materials = Arrays.copyOf(materials, size << 1);
                losses = Arrays.copyOf(losses, size << 1);
            }
            materials[size] = material;
            losses[size++] = amount;
        }

        private StationaryBandPath finish(double amplitude, double delay, double phase) {
            return new StationaryBandPath(Arrays.copyOf(materials, size), Arrays.copyOf(losses, size), amplitude, delay, phase);
        }

        private void release() {
            if (materials.length > 64) {
                materials = new ResourceLocation[8];
                losses = new double[8];
            } else Arrays.fill(materials, 0, size, null);
            indices = null;
            size = 0;
            busy = false;
        }
    }
}