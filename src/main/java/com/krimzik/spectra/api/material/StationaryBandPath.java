package com.krimzik.spectra.api.material;

import com.krimzik.spectra.api.FrequencySignal;
import com.krimzik.spectra.math.MaterialAttenuationMath;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.ApiStatus;

import java.util.LinkedHashMap;
import java.util.function.IntToDoubleFunction;

@ApiStatus.Internal
public final class StationaryBandPath {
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
        return prepare(geometry.snapshot, geometry, source, receiver, result.crossingCount(), result::x, result::y, result::z, result.attenuationDb(), amplitude, result.delaySeconds(), result.phaseOffset(signal.phaseRadians()), signal.frequencyHz());
    }

    static StationaryBandPath prepare(FrequencyMaterialWorldSnapshot snapshot, Vec3 source, Vec3 receiver, MinecraftRefractedWavePath.Result result, FrequencySignal signal) {
        if (!result.valid() || !snapshot.materialRulesCurrent()) return null;
        double amplitude = signal.amplitude() / Math.max(1.0, result.distance()) * Math.sqrt(result.transmittedEnergyFraction());
        return prepare(snapshot, null, source, receiver, result.crossingCount(), result::x, result::y, result::z, result.attenuationDb(), amplitude, result.delaySeconds(), signal.phaseRadians(), signal.frequencyHz());
    }

    private static StationaryBandPath prepare(FrequencyMaterialWorldSnapshot snapshot, MinecraftJointWavePath.Geometry geometry, Vec3 source, Vec3 receiver, int crossings, IntToDoubleFunction x, IntToDoubleFunction y, IntToDoubleFunction z, double expectedLoss, double amplitude, double delay, double phase, double frequency) {
        var builder = new LossProfile();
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
    }

    private static final class LossProfile implements FrequencyMaterialAttenuation.MaterialSegmentConsumer {
        private final LinkedHashMap<ResourceLocation, Double> totals = new LinkedHashMap<>();
        private double distance, end;
        private boolean valid;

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
            if (amount != 0.0) totals.merge(material, amount, Double::sum);
            end = to;
        }

        private StationaryBandPath finish(double amplitude, double delay, double phase) {
            var materials = new ResourceLocation[totals.size()];
            double[] losses = new double[materials.length];
            int i = 0;
            for (var entry : totals.entrySet()) {
                materials[i] = entry.getKey();
                losses[i++] = entry.getValue();
            }
            return new StationaryBandPath(materials, losses, amplitude, delay, phase);
        }
    }
}