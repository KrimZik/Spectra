package com.krimzik.spectra.api.material;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.server.packs.resources.SimpleJsonResourceReloadListener;
import net.minecraft.tags.TagKey;
import net.minecraft.util.profiling.ProfilerFiller;

import java.util.*;

public final class FrequencyMaterialData extends SimpleJsonResourceReloadListener {
    public FrequencyMaterialData() {
        super(new Gson(), "spectra/materials");
    }

    @Override
    protected void apply(Map<ResourceLocation, JsonElement> resources, ResourceManager manager, ProfilerFiller profiler) {
        List<FrequencyMaterialRules.Rule> rules = new ArrayList<>();
        Map<ResourceLocation, FrequencyMaterialRules.Properties> definitions = new HashMap<>();

        for (var entry : resources.entrySet().stream().sorted(Map.Entry.comparingByKey()).toList()) {

            JsonObject object = entry.getValue().getAsJsonObject();

            boolean hasBlock = object.has("block");
            boolean hasTag = object.has("tag");

            if (hasBlock && hasTag) {
                throw new IllegalArgumentException("Expected one block or tag in " + entry.getKey());
            }

            ResourceLocation material = object.has("material") ? ResourceLocation.parse(object.get("material").getAsString()) : null;

            Double loss = optionalNumber(object, "db_loss");
            Double speed = optionalNumber(object, "speed_mps");
            Double speedFactor = optionalNumber(object, "speed_factor");
            Double impedance = optionalNumber(object, "impedance");
            FrequencyMaterialFrequencyCurve frequencyScaling = optionalFrequencyScaling(object);

            if (material == null && (speed != null || speedFactor != null || impedance != null || frequencyScaling != null)) {
                throw new IllegalArgumentException("Wave properties require a material in " + entry.getKey());
            }

            if (!hasBlock && !hasTag && material == null) {
                throw new IllegalArgumentException("Missing material or block/tag in " + entry.getKey());
            }

            if (material != null && (loss != null || speed != null || speedFactor != null || impedance != null || frequencyScaling != null)) {
                FrequencyMaterialRules.Properties properties = new FrequencyMaterialRules.Properties(loss, speed, impedance, frequencyScaling, speedFactor);
                definitions.merge(material, properties, FrequencyMaterialRules.Properties::merge);
            }

            if (hasBlock || hasTag) {
                if (material == null && loss == null) {
                    throw new IllegalArgumentException("Material assignment has no properties in " + entry.getKey());
                }

                ResourceLocation id = ResourceLocation.parse(object.get(hasBlock ? "block" : "tag").getAsString());
                rules.add(hasBlock ? new FrequencyMaterialRules.Rule(id, null, material, material == null ? loss : null) : new FrequencyMaterialRules.Rule(null, TagKey.create(Registries.BLOCK, id), material, material == null ? loss : null));
            }
        }

        FrequencyMaterialRules.replaceMaterials(rules, definitions);
    }

    private static FrequencyMaterialFrequencyCurve optionalFrequencyScaling(JsonObject object) {
        if (!object.has("frequency_scaling")) {
            return null;
        }

        JsonArray points = object.getAsJsonArray("frequency_scaling");
        if (points.size() < 2) {
            throw new IllegalArgumentException("Frequency scaling requires at least two points");
        }

        double[] frequencies = new double[points.size()];
        double[] multipliers = new double[points.size()];

        for (int i = 0; i < points.size(); i++) {
            JsonObject point = points.get(i).getAsJsonObject();

            if (!point.has("hz") || !point.has("multiplier")) {
                throw new IllegalArgumentException("Incomplete frequency scaling point");
            }

            frequencies[i] = point.get("hz").getAsDouble();
            multipliers[i] = point.get("multiplier").getAsDouble();
        }

        return new FrequencyMaterialFrequencyCurve(frequencies, multipliers);
    }

    private static Double optionalNumber(JsonObject object, String name) {
        return object.has(name) ? object.get(name).getAsDouble() : null;
    }
}