package com.krimzik.spectra.api.material;

import com.krimzik.spectra.propagation.geometry.MaterialBoundaryScanner;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.Vec3;

import java.util.Objects;

public final class MinecraftWorldWavePath implements MaterialBoundaryScanner.BoundaryConsumer<ResourceLocation> {
    private final MinecraftMaterialPropagation propagation;
    private final MinecraftWaveMediumResolver resolver;
    private final MaterialWaveAccumulator accumulation = new MaterialWaveAccumulator();

    private double attenuationFactor = Double.NaN;

    public MinecraftWorldWavePath(MinecraftMaterialPropagation propagation, MinecraftWaveMediumResolver resolver) {
        this.propagation = Objects.requireNonNull(propagation);
        this.resolver = Objects.requireNonNull(resolver);

        if (resolver.hasStateSpecificRules()) {
            throw new IllegalArgumentException("Cached wave paths require named material properties, not block-specific wave-medium rules");
        }
    }

    public double evaluate(Vec3 start, Vec3 end, double frequencyHz) {
        return evaluate(start, end, frequencyHz, FrequencyMaterialConfig.reflectionEnabled());
    }

    public double evaluate(Vec3 start, Vec3 end, double frequencyHz, boolean reflectionEnabled) {
        Objects.requireNonNull(start);
        Objects.requireNonNull(end);

        if (!Double.isFinite(frequencyHz) || frequencyHz <= 0.0) {
            throw new IllegalArgumentException("Invalid frequency");
        }

        this.attenuationFactor = Double.NaN;
        accumulation.beginBoundaries(resolver, frequencyHz, reflectionEnabled, true);

        try {
            double attenuation = propagation.factorWithWorldBoundaries(start, end, this);
            if (!Double.isFinite(attenuation)) return Double.NaN;

            attenuationFactor = attenuation;
            return attenuation * accumulation.boundaries.directAmplitudeFactor();
        } finally {
            accumulation.end();
        }
    }

    @Override
    public void onBoundary(ResourceLocation from, ResourceLocation to, double fraction, int crossedAxes) {
        accumulation.cross(from, to);
    }

    public double attenuationFactor() {
        return attenuationFactor;
    }

    public double transmissionAmplitudeFactor() {
        return accumulation.boundaries.directAmplitudeFactor();
    }

    public double transmittedEnergyFraction() {
        return accumulation.boundaries.transmittedEnergyFraction();
    }

    public double reflectedEnergyFraction() {
        return accumulation.boundaries.reflectedEnergyFraction();
    }

    public int boundaryCount() {
        return accumulation.boundaries.boundaryCount();
    }
}