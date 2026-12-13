package com.krimzik.spectra.api.material;

import net.minecraft.resources.ResourceLocation;

class MaterialLossAccumulator implements FrequencyMaterialAttenuation.MaterialSegmentConsumer {
    private FrequencyMaterialRules.FrequencyLossLookup frequencyLoss;
    private double distance, loss;

    void beginLossOnly(FrequencyMaterialRules.FrequencyLossLookup lookup, double distance) {
        frequencyLoss = lookup;
        this.distance = distance;
        loss = 0.0;
    }

    @Override
    public void accept(ResourceLocation material, double from, double to, int axes) {
        throw new IllegalStateException("Missing exact material attenuation");
    }

    @Override
    public void acceptWithLoss(ResourceLocation material, double from, double to, int axes, double decibelsPerMeter) {
        double coefficient = frequencyLoss == null ? decibelsPerMeter : frequencyLoss.loss(material, decibelsPerMeter);
        loss = Math.fma(coefficient, distance * (to - from), loss);
    }

    double lossDb() { return loss; }

    void end() {
        frequencyLoss = null;
    }
}