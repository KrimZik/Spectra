package com.krimzik.spectra.api.material;

import com.krimzik.spectra.propagation.WaveBoundaryAccumulator;
import com.krimzik.spectra.propagation.WaveMedium;
import net.minecraft.resources.ResourceLocation;

class MaterialWaveAccumulator extends MaterialLossAccumulator {
    final WaveBoundaryAccumulator boundaries = new WaveBoundaryAccumulator();
    private final MediumPair media = new MediumPair();
    private ResourceLocation previous;
    private double frequency;
    private boolean attenuation, boundaryEnergy, reflectedEnergy;

    void begin(MinecraftWaveMediumResolver resolver, double frequency, double distance, boolean attenuation, boolean boundaryEnergy, boolean reflectedEnergy) {
        beginBoundaries(resolver, frequency, boundaryEnergy, reflectedEnergy);
        this.attenuation = attenuation;
        if (attenuation) beginLossOnly(FrequencyMaterialRules.frequencyLossLookup(frequency), distance);
    }

    void beginBoundaries(MinecraftWaveMediumResolver resolver, double frequency, boolean boundaryEnergy, boolean reflectedEnergy) {
        this.frequency = frequency;
        this.boundaryEnergy = boundaryEnergy;
        this.reflectedEnergy = reflectedEnergy;
        if (boundaryEnergy) media.begin(resolver);
        attenuation = false;
        previous = null;
        boundaries.reset();
    }

    boolean hasTransition(ResourceLocation material) {
        return previous != null && previous != material && !previous.equals(material);
    }

    void transition(ResourceLocation material) {
        if (previous == material) return;
        if (previous != null && !previous.equals(material)) {
            if (boundaryEnergy) {
                WaveMedium from = media.resolve(previous, frequency);
                WaveMedium to = media.resolve(material, frequency);
                if (reflectedEnergy) boundaries.crossNormal(from, to, true);
                else boundaries.crossTransmission(from, to);
            } else {
                boundaries.countBoundary();
            }
        }
        previous = material;
    }

    void cross(ResourceLocation from, ResourceLocation to) {
        if (boundaryEnergy) {
            WaveMedium a = media.resolve(from, frequency), b = media.resolve(to, frequency);
            if (reflectedEnergy) boundaries.crossNormal(a, b, true);
            else boundaries.crossTransmission(a, b);
        } else {
            boundaries.countBoundary();
        }
    }

    @Override
    public void acceptWithLoss(ResourceLocation material, double from, double to, int axes, double decibelsPerMeter) {
        transition(material);
        if (attenuation) super.acceptWithLoss(material, from, to, axes, decibelsPerMeter);
    }

    void acceptWithoutBoundary(ResourceLocation material, double from, double to, int axes, double decibelsPerMeter) {
        previous = material;
        if (attenuation) super.acceptWithLoss(material, from, to, axes, decibelsPerMeter);
    }

    @Override
    double lossDb() { return attenuation ? super.lossDb() : 0.0; }

    double attenuationFactor() { return attenuation ? FrequencyMaterialRules.amplitudeFactor(super.lossDb()) : 1.0; }
    double factor() { return attenuationFactor() * boundaries.directAmplitudeFactor(); }

    @Override
    void end() {
        super.end();
        previous = null;
    }

    static final class MediumPair {
        private MinecraftWaveMediumResolver resolver;
        private long revision;
        private ResourceLocation first, second;
        private WaveMedium firstMedium, secondMedium;

        void begin(MinecraftWaveMediumResolver resolver) {
            long current = FrequencyMaterialRules.revision();
            if (this.resolver != resolver || revision != current) {
                this.resolver = resolver;
                revision = current;
                first = second = null;
                firstMedium = secondMedium = null;
            }
        }

        WaveMedium resolve(ResourceLocation material, double frequency) {
            if (!(frequency > 0.0 && Double.isFinite(frequency))) return resolver.resolveMaterial(material, frequency);
            if (material == first) return firstMedium;
            if (material == second) return secondMedium;
            WaveMedium medium = resolver.resolveMaterial(material, frequency);
            second = first;
            secondMedium = firstMedium;
            first = material;
            firstMedium = medium;
            return medium;
        }
    }
}