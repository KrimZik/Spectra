package com.krimzik.spectra.api.material;

import com.krimzik.spectra.math.WaveBoundaryMath;
import com.krimzik.spectra.propagation.WaveMedium;
import dev.ryanhcode.sable.companion.SubLevelAccess;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

public final class FrequencySignalPathDetail {
    public static final int MAX_SPANS = 96;

    public record Span(double start, double end, ResourceLocation material, double startLossDb, double lossDbPerMeter, double transmission) {
        public Span {
            if (material == null || !Double.isFinite(start) || !Double.isFinite(end) || start < 0.0 || end > 1.0 || end <= start || !Double.isFinite(startLossDb) || !Double.isFinite(lossDbPerMeter) || !Double.isFinite(transmission) || transmission < 0.0) {
                throw new IllegalArgumentException("Invalid material span");
            }
        }
    }

    public record Result(List<Span> spans, double totalLossDb, double transmission, double predictedAmplitude, int materialChanges, boolean complete, boolean limited) {
        public Result {
            spans = List.copyOf(spans);
        }
    }

    private final MinecraftMaterialPropagation propagation;
    private final MinecraftWaveMediumResolver resolver;
    private final List<? extends SubLevelAccess> ships;

    public FrequencySignalPathDetail(ServerLevel level, Vec3 receiverPosition, double range) {
        propagation = new MinecraftMaterialPropagation(level);
        resolver = new MinecraftWaveMediumResolver(new WaveMedium(343.0, 1.0, 0.0), Map.of(FrequencyMaterialClassifier.STONE, new WaveMedium(3000.0, 3.0, 0.0), FrequencyMaterialClassifier.METAL, new WaveMedium(3000.0, 6.0, 0.0)), List.of());
        ships = propagation.waveReceiverCandidates(receiverPosition, range);
    }

    public Result describe(Vec3 transmitter, Vec3 receiver, double sourceAmplitude, double frequencyHz) {
        double distance = transmitter.distanceTo(receiver);
        if (!(distance >= 0.0) || !Double.isFinite(distance) || !Double.isFinite(sourceAmplitude) || sourceAmplitude < 0.0 || !Double.isFinite(frequencyHz) || frequencyHz <= 0.0) {
            throw new IllegalArgumentException("Invalid signal path");
        }

        Collector collector = new Collector(resolver, frequencyHz, distance, FrequencyMaterialAttenuation.enabled(), FrequencyMaterialConfig.reflectionEnabled());
        boolean complete = propagation.forEachCombinedMaterialLossSegment(transmitter, receiver, ships, collector);
        return collector.finish(complete, sourceAmplitude);
    }

    static final class Collector implements FrequencyMaterialAttenuation.MaterialSegmentConsumer {
        private final MinecraftWaveMediumResolver resolver;
        private final FrequencyMaterialRules.FrequencyLossLookup lossLookup;
        private final double distance;
        private final double frequencyHz;
        private final boolean attenuation;
        private final boolean reflection;
        private final ArrayList<Span> spans = new ArrayList<>();
        private ResourceLocation previous;
        private double lossDb;
        private double transmission = 1.0;
        private int changes;
        private boolean limited;
        private boolean invalid;
        private double lastEnd;
        private boolean started;

        Collector(MinecraftWaveMediumResolver resolver, double frequencyHz, double distance, boolean attenuation, boolean reflection) {
            this.resolver = resolver;
            this.lossLookup = FrequencyMaterialRules.frequencyLossLookup(frequencyHz);
            this.distance = distance;
            this.frequencyHz = frequencyHz;
            this.attenuation = attenuation;
            this.reflection = reflection;
        }

        @Override
        public void accept(ResourceLocation material, double start, double end, int axes) {
            throw new IllegalStateException("Missing material loss");
        }

        @Override
        public void acceptWithLoss(ResourceLocation material, double start, double end, int axes, double decibelsPerMeter) {
            if (invalid) return;
            if (material == null || !Double.isFinite(start) || !Double.isFinite(end) || start < 0.0 || end > 1.0 || start > end || !Double.isFinite(decibelsPerMeter)) {
                invalid = true;
                return;
            }
            if (end <= start) return;
            if (started && start > lastEnd + 1.0e-10) {
                invalid = true;
                return;
            }
            if (!started && start > 1.0e-10) {
                invalid = true;
                return;
            }

            started = true;
            lastEnd = end;

            if (previous != null && !previous.equals(material)) {
                changes++;
                if (reflection) {
                    double first = resolver.resolveMaterial(previous, frequencyHz).impedance();
                    double second = resolver.resolveMaterial(material, frequencyHz).impedance();
                    transmission *= WaveBoundaryMath.transmissionAmplitudeFactor(first, second);
                }
            }

            double coefficient = attenuation ? lossLookup == null ? decibelsPerMeter : lossLookup.loss(material, decibelsPerMeter) : 0.0;
            if (!Double.isFinite(coefficient)) {
                invalid = true;
                return;
            }

            int last = spans.size() - 1;
            if (!limited && last >= 0) {
                Span old = spans.get(last);
                if (old.material().equals(material) && old.end() == start && old.lossDbPerMeter() == coefficient && old.transmission() == transmission) {
                    spans.set(last, new Span(old.start(), end, material, old.startLossDb(), coefficient, transmission));
                } else {
                    addSpan(start, end, material, coefficient);
                }
            } else if (!limited) {
                addSpan(start, end, material, coefficient);
            }

            if (attenuation) {
                lossDb = Math.fma(coefficient, distance * (end - start), lossDb);
            }
            previous = material;
        }

        private void addSpan(double start, double end, ResourceLocation material, double coefficient) {
            if (spans.size() >= MAX_SPANS) {
                limited = true;
            } else {
                spans.add(new Span(start, end, material, lossDb, coefficient, transmission));
            }
        }

        Result finish(boolean complete, double sourceAmplitude) {
            boolean valid = complete && !invalid && Double.isFinite(lossDb) && Double.isFinite(transmission) && (distance == 0.0 || started && lastEnd >= 1.0 - 1.0e-10);
            if (!valid) {
                return new Result(List.of(), Double.NaN, Double.NaN, Double.NaN, changes, false, limited);
            }

            double predicted = FrequencySignalStrengthCurve.amplitudeAt(sourceAmplitude, distance, 1.0, 0.0, lossDb, 0.0, transmission);
            return new Result(spans, lossDb, transmission, predicted, changes, true, limited);
        }
    }
}
