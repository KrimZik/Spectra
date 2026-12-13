package com.krimzik.spectra.api.material;

import com.sun.management.ThreadMXBean;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import java.lang.management.ManagementFactory;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.*;

class CapturedMaterialTraversalBenchmarkTest {
    private static final int CASES = 128, ROUNDS = 64, SAMPLES = 7;
    private static volatile double checksum;

    private static final class ReferenceCollector implements FrequencyMaterialAttenuation.MaterialSegmentConsumer {
        final MaterialPathOverlay overlay = new MaterialPathOverlay();

        @Override
        public void accept(ResourceLocation material, double from, double to, int axes) {
            throw new IllegalStateException("Missing exact material attenuation");
        }

        @Override
        public void acceptWithLoss(ResourceLocation material, double from, double to, int axes, double loss) {
            overlay.addSnapshotShip(material, from, to, loss);
        }
    }

    @Test
    void measureSharedCollection() {
        boolean enabled = FrequencyMaterialAttenuation.enabled();

        try {
            FrequencyMaterialAttenuation.setEnabled(true);
            FrequencyMaterialRules.replaceOverrides(List.of());
            MinecraftRefractedWorldPathTest.configure(0.5, null);
            var world = MinecraftRefractedWorldPathTest.snapshot(false, -1, -1, -1, -1);
            measure("planarShip", world, MinecraftRefractedWorldPathTest.slab());
            measure("irregularShip", world, MinecraftRefractedWorldPathTest.snapshot(true, 4, 15, -1, -1));
        } finally {
            FrequencyMaterialAttenuation.setEnabled(enabled);
            FrequencyMaterialRules.replaceOverrides(List.of());
        }
    }

    private static void measure(String mode, FrequencyMaterialWorldSnapshot world, FrequencyMaterialWorldSnapshot ship) {
        var wave = MinecraftRefractedWorldPathTest.wave();
        var reference = new ReferenceCollector();
        var start = new Vec3(0.5, 66.5, 1.5);
        var ends = new Vec3[CASES];
        var distances = new double[CASES];
        for (int i = 0; i < CASES; i++) {
            ends[i] = new Vec3(12.5, 66.54321 + (i % 8) * 0.127, 2.54321 + (i / 8) * 0.373);
            distances[i] = start.distanceTo(ends[i]);
        }

        ThreadMXBean bean = ManagementFactory.getThreadMXBean() instanceof ThreadMXBean value && value.isThreadAllocatedMemorySupported() && value.isThreadAllocatedMemoryEnabled() ? value : null;
        double[][] timings = new double[2][SAMPLES], allocations = new double[2][SAMPLES];
        double[] sums = new double[2];
        for (int i = 0; i < 8; i++) for (int strategy = 0; strategy < 2; strategy++) run(strategy, wave, reference, world, ship, start, ends, distances);
        for (int sample = 0; sample < SAMPLES; sample++) for (int j = 0; j < 2; j++) {
            int strategy = (sample + j) & 1;
            long before = bean == null ? -1 : bean.getCurrentThreadAllocatedBytes();
            timings[strategy][sample] = run(strategy, wave, reference, world, ship, start, ends, distances);
            long after = bean == null ? -1 : bean.getCurrentThreadAllocatedBytes();
            allocations[strategy][sample] = before < 0 || after < before ? Double.NaN : (after - before) / (double) (CASES * ROUNDS);
            sums[strategy] = checksum;
        }

        assertEquals(sums[0], sums[1], 1.0e-12 * Math.max(1.0, Math.abs(sums[0])));
        for (int strategy = 0; strategy < 2; strategy++) {
            Arrays.sort(timings[strategy]);
            Arrays.sort(allocations[strategy]);
            System.out.printf(Locale.ROOT, "[SPECTRA-SHARED-MATERIAL] mode=%s strategy=%s medianNs=%.3f minNs=%.3f maxNs=%.3f bytesPerPath=%.3f checksum=%.12g%n", mode, strategy == 0 ? "reference" : "shared", timings[strategy][SAMPLES / 2], timings[strategy][0], timings[strategy][SAMPLES - 1], allocations[strategy][SAMPLES / 2], sums[strategy]);
        }
    }

    private static double run(int strategy, MinecraftCombinedWavePath wave, ReferenceCollector reference, FrequencyMaterialWorldSnapshot world, FrequencyMaterialWorldSnapshot ship, Vec3 start, Vec3[] ends, double[] distances) {
        double sum = 0.0;
        long started = System.nanoTime();
        for (int round = 0; round < ROUNDS; round++) for (int i = 0; i < CASES; i++) {
            double factor;
            if (strategy == 0) {
                reference.overlay.reset();
                if (!Double.isFinite(FrequencyMaterialAttenuation.factorSnapshotWithMaterials(world, start, ends[i], reference.overlay)) || !Double.isFinite(FrequencyMaterialAttenuation.factorSnapshotRelativeToAirWithMaterials(ship, start, ends[i], reference))) throw new AssertionError("Incomplete material collection");
                factor = wave.factorSnapshotCombined(reference.overlay, distances[i], MinecraftRefractedWorldPathTest.FREQUENCY, world.enabled());
            } else {
                var workspace = CapturedMaterialTraversal.acquire(false);
                try {
                    if (!workspace.collectWorld(world, start, ends[i]) || !workspace.collectShip(ship, start, ends[i], 0.0, 1.0)) throw new AssertionError("Incomplete material collection");
                    factor = wave.factorSnapshotCombined(workspace.overlay, distances[i], MinecraftRefractedWorldPathTest.FREQUENCY, world.enabled());
                } finally {
                    workspace.release();
                }
            }

            if (!Double.isFinite(factor)) throw new AssertionError("Invalid material factor");
            sum += factor;
        }
        checksum = sum;
        return (System.nanoTime() - started) / (double) (CASES * ROUNDS);
    }
}