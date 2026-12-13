package com.krimzik.spectra.api.material;

import com.krimzik.spectra.propagation.WaveBoundaryAccumulator;
import com.krimzik.spectra.propagation.WaveMedium;
import com.sun.management.ThreadMXBean;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import java.lang.management.ManagementFactory;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.*;

class MaterialWaveAccumulatorBenchmarkTest {
    private static final int CASES = 128, ROUNDS = 64, SAMPLES = 7;
    private static final double FREQUENCY = 915.0e6;
    private static volatile double checksum;

    private static final class Segments implements FrequencyMaterialAttenuation.MaterialSegmentConsumer {
        private final ResourceLocation[] materials = new ResourceLocation[64];
        private final double[] starts = new double[64], ends = new double[64], losses = new double[64];
        private int count;

        @Override
        public void accept(ResourceLocation material, double from, double to, int axes) {
            throw new IllegalStateException("Missing exact material attenuation");
        }

        @Override
        public void acceptWithLoss(ResourceLocation material, double from, double to, int axes, double loss) {
            materials[count] = material;
            starts[count] = from;
            ends[count] = to;
            losses[count++] = loss;
        }

        void replay(FrequencyMaterialAttenuation.MaterialSegmentConsumer consumer) {
            for (int i = 0; i < count; i++) consumer.acceptWithLoss(materials[i], starts[i], ends[i], 0, losses[i]);
        }
    }

    private static final class ReferenceAccumulator implements FrequencyMaterialAttenuation.MaterialSegmentConsumer {
        private final WaveBoundaryAccumulator boundaries = new WaveBoundaryAccumulator();
        private MinecraftWaveMediumResolver resolver;
        private long revision = Long.MIN_VALUE;
        private ResourceLocation first, second, previous;
        private WaveMedium firstMedium, secondMedium;
        private FrequencyMaterialRules.FrequencyLossLookup lookup;
        private double frequency, distance, loss;

        void begin(MinecraftWaveMediumResolver resolver, double distance) {
            long current = FrequencyMaterialRules.revision();
            if (this.resolver != resolver || revision != current) {
                this.resolver = resolver;
                revision = current;
                first = second = null;
                firstMedium = secondMedium = null;
            }
            this.frequency = FREQUENCY;
            this.distance = distance;
            lookup = FrequencyMaterialRules.frequencyLossLookup(frequency);
            loss = 0.0;
            previous = null;
            boundaries.reset();
        }

        private WaveMedium resolve(ResourceLocation material) {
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

        @Override
        public void accept(ResourceLocation material, double from, double to, int axes) {
            throw new IllegalStateException("Missing exact material attenuation");
        }

        @Override
        public void acceptWithLoss(ResourceLocation material, double from, double to, int axes, double base) {
            if (previous != null && !previous.equals(material)) boundaries.crossNormal(resolve(previous), resolve(material), true);
            loss = Math.fma(lookup == null ? base : lookup.loss(material, base), distance * (to - from), loss);
            previous = material;
        }

        double factor() { return FrequencyMaterialRules.amplitudeFactor(loss) * boundaries.directAmplitudeFactor(); }

        void end() {
            lookup = null;
            previous = null;
        }
    }

    @Test
    void measureTraversalAndAccumulationSeparately() {
        boolean enabled = FrequencyMaterialAttenuation.enabled();

        try {
            FrequencyMaterialAttenuation.setEnabled(true);
            FrequencyMaterialRules.replaceOverrides(List.of());
            for (int profile = 0; profile < 2; profile++) {
                var curve = profile == 0 ? null : new FrequencyMaterialFrequencyCurve(new double[]{1.0e6, 1.0e9}, new double[]{0.5, 2.0});
                MinecraftRefractedWorldPathTest.configure(0.5, curve);
                String suffix = profile == 0 ? "" : "Profile";
                var world = MinecraftRefractedWorldPathTest.snapshot(false, -1, -1, -1, -1);
                measure("planarShip" + suffix, world, MinecraftRefractedWorldPathTest.slab());
                measure("irregularShip" + suffix, world, MinecraftRefractedWorldPathTest.snapshot(true, 4, 15, -1, -1));
                measure("fragmentedShip" + suffix, world, MinecraftRefractedWorldPathTest.snapshot(true, 6, 3, 10, 5));
            }
        } finally {
            FrequencyMaterialAttenuation.setEnabled(enabled);
            FrequencyMaterialRules.replaceOverrides(List.of());
        }
    }

    private static void collect(FrequencyMaterialWorldSnapshot world, FrequencyMaterialWorldSnapshot ship, Vec3 start, Vec3 end, Segments segments) {
        var workspace = CapturedMaterialTraversal.acquire(false);
        try {
            segments.count = 0;
            if (!workspace.collectWorld(world, start, end) || !workspace.collectShip(ship, start, end, 0.0, 1.0) || !workspace.overlay.replayWithLoss(segments)) throw new AssertionError("Incomplete material collection");
        } finally {
            workspace.release();
        }
    }

    private static void measure(String mode, FrequencyMaterialWorldSnapshot world, FrequencyMaterialWorldSnapshot ship) {
        var resolver = MaterialWaveAccumulatorTest.resolver();
        var wave = MinecraftRefractedWorldPathTest.wave();
        var full = new MaterialWaveAccumulator();
        var lossOnly = new MaterialLossAccumulator();
        var reference = new ReferenceAccumulator();
        var scratch = new Segments();
        var start = new Vec3(0.5, 66.5, 1.5);
        var ends = new Vec3[CASES];
        var distances = new double[CASES];
        var segments = new Segments[CASES];
        var captured = new CapturedMaterialTraversal[CASES];
        int totalSegments = 0;
        for (int i = 0; i < CASES; i++) {
            ends[i] = new Vec3(12.5, 66.54321 + (i % 8) * 0.127, 2.54321 + (i / 8) * 0.373);
            distances[i] = start.distanceTo(ends[i]);
            segments[i] = new Segments();
            collect(world, ship, start, ends[i], segments[i]);
            totalSegments += segments[i].count;
            captured[i] = new CapturedMaterialTraversal();
            if (!captured[i].collectWorld(world, start, ends[i]) || !captured[i].collectShip(ship, start, ends[i], 0.0, 1.0)) throw new AssertionError("Incomplete material collection");
        }

        String[] strategies = {"traversalAndMerge", "referenceAccumulation", "sharedAccumulation", "lossOnlyAccumulation", "fullEvaluation", "geometryLookup", "collectionOnly", "mergeAndReplay"};
        ThreadMXBean bean = ManagementFactory.getThreadMXBean() instanceof ThreadMXBean value && value.isThreadAllocatedMemorySupported() && value.isThreadAllocatedMemoryEnabled() ? value : null;
        double[][] timings = new double[strategies.length][SAMPLES], allocations = new double[strategies.length][SAMPLES];
        double[] sums = new double[strategies.length];
        for (int i = 0; i < 8; i++) for (int strategy = 0; strategy < strategies.length; strategy++) run(strategy, wave, resolver, full, lossOnly, reference, scratch, world, ship, start, ends, distances, segments, captured);
        for (int sample = 0; sample < SAMPLES; sample++) for (int j = 0; j < strategies.length; j++) {
            int strategy = (sample + j) % strategies.length;
            long before = bean == null ? -1 : bean.getCurrentThreadAllocatedBytes();
            timings[strategy][sample] = run(strategy, wave, resolver, full, lossOnly, reference, scratch, world, ship, start, ends, distances, segments, captured);
            long after = bean == null ? -1 : bean.getCurrentThreadAllocatedBytes();
            allocations[strategy][sample] = before < 0 || after < before ? Double.NaN : (after - before) / (double) (CASES * ROUNDS);
            sums[strategy] = checksum;
        }
        assertEquals(sums[1], sums[2], 1.0e-12 * Math.max(1.0, Math.abs(sums[1])));
        assertEquals(sums[1], sums[4], 1.0e-12 * Math.max(1.0, Math.abs(sums[1])));
        assertEquals((double) totalSegments * ROUNDS, sums[0], 0.0);
        assertEquals(sums[0], sums[7], 0.0);
        for (int strategy = 0; strategy < strategies.length; strategy++) {
            Arrays.sort(timings[strategy]);
            Arrays.sort(allocations[strategy]);
            System.out.printf(Locale.ROOT, "[SPECTRA-MATERIAL-ACCUMULATION] mode=%s strategy=%s medianNs=%.3f minNs=%.3f maxNs=%.3f bytesPerPath=%.3f segmentsPerPath=%.3f checksum=%.12g%n", mode, strategies[strategy], timings[strategy][SAMPLES / 2], timings[strategy][0], timings[strategy][SAMPLES - 1], allocations[strategy][SAMPLES / 2], totalSegments / (double) CASES, sums[strategy]);
        }
    }

    private static int geometryKind(FrequencyMaterialWorldSnapshot snapshot, Vec3 start, Vec3 end) {
        var section = snapshot.sameSection(start.x, start.y, start.z, end.x, end.y, end.z);
        var uniform = section == null ? snapshot.uniformAcrossSections(start.x, start.y, start.z, end.x, end.y, end.z) : snapshot.uniformWithinSection(section, start.x, start.y, start.z, end.x, end.y, end.z);
        return uniform != null ? 1 : snapshot.layerRuns(section) != null ? 2 : 3;
    }

    private static double run(int strategy, MinecraftCombinedWavePath wave, MinecraftWaveMediumResolver resolver, MaterialWaveAccumulator full, MaterialLossAccumulator lossOnly, ReferenceAccumulator reference, Segments scratch, FrequencyMaterialWorldSnapshot world, FrequencyMaterialWorldSnapshot ship, Vec3 start, Vec3[] ends, double[] distances, Segments[] segments, CapturedMaterialTraversal[] captured) {
        double sum = 0.0;
        long started = System.nanoTime();
        for (int round = 0; round < ROUNDS; round++) for (int i = 0; i < CASES; i++) {
            double value;
            switch (strategy) {
                case 0 -> {
                    collect(world, ship, start, ends[i], scratch);
                    value = scratch.count;
                }
                case 1 -> {
                    reference.begin(resolver, distances[i]);
                    segments[i].replay(reference);
                    value = reference.factor();
                    reference.end();
                }
                case 2 -> {
                    full.begin(resolver, FREQUENCY, distances[i], true, true, false);
                    segments[i].replay(full);
                    value = full.factor();
                    full.end();
                }
                case 3 -> {
                    lossOnly.beginLossOnly(FrequencyMaterialRules.frequencyLossLookup(FREQUENCY), distances[i]);
                    segments[i].replay(lossOnly);
                    value = FrequencyMaterialAttenuation.waveAmplitudeFactor(lossOnly.lossDb());
                    lossOnly.end();
                }
                case 4 -> {
                    var workspace = CapturedMaterialTraversal.acquire(false);
                    try {
                        if (!workspace.collectWorld(world, start, ends[i]) || !workspace.collectShip(ship, start, ends[i], 0.0, 1.0)) throw new AssertionError("Incomplete material collection");
                        value = wave.factorSnapshotCombined(workspace.overlay, distances[i], FREQUENCY, world.enabled());
                    } finally {
                        workspace.release();
                    }
                }
                case 5 -> {
                    Vec3 end = ends[i];
                    value = geometryKind(world, start, end) + geometryKind(ship, start, end);
                }
                case 6 -> {
                    var workspace = CapturedMaterialTraversal.acquire(false);
                    try {
                        if (!workspace.collectWorld(world, start, ends[i]) || !workspace.collectShip(ship, start, ends[i], 0.0, 1.0)) throw new AssertionError("Incomplete material collection");
                        value = workspace.overlay.collectedSegmentCount();
                    } finally {
                        workspace.release();
                    }
                }
                default -> {
                    scratch.count = 0;
                    if (!captured[i].overlay.replayWithLoss(scratch)) throw new AssertionError("Incomplete material merge");
                    value = scratch.count;
                }
            }
            if (!Double.isFinite(value)) throw new AssertionError("Invalid material result");
            sum += value;
        }
        checksum = sum;
        return (System.nanoTime() - started) / (double) (CASES * ROUNDS);
    }
}
