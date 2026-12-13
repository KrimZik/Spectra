package com.krimzik.spectra.api.material;

import com.krimzik.spectra.math.WavePathSolver;
import com.sun.management.ThreadMXBean;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import java.lang.management.ManagementFactory;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

import static com.krimzik.spectra.api.material.MinecraftJointReceiverBatchTest.*;
import static com.krimzik.spectra.api.material.MinecraftRefractedWorldPathTest.FREQUENCY;
import static com.krimzik.spectra.api.material.MinecraftRefractedWorldPathTest.SPEED;
import static org.junit.jupiter.api.Assertions.assertEquals;

class MinecraftJointReceiverBatchBenchmarkTest {
    private static final int SAMPLES = 7;
    private static volatile double checksum, collections, reuse;

    @Test
    void measurePhysicalReceiverBatches() {
        boolean enabled = FrequencyMaterialAttenuation.enabled();

        try {
            FrequencyMaterialAttenuation.setEnabled(true);
            FrequencyMaterialRules.replaceOverrides(List.of());
            MinecraftRefractedWorldPathTest.configure(0.5, null);
            var geometry = geometry(MinecraftRefractedWorldPathTest.slab());
            var resolver = MaterialWaveAccumulatorTest.resolver();
            var surfaces = WavePathSolver.prepareSurfaces(List.of(face(12, 8), face(1, 8)));
            for (int depth = 1; depth <= 2; depth++) for (int size : new int[]{64, 128, 1024}) measure(geometry, resolver, surfaces, depth, size);
        } finally {
            FrequencyMaterialAttenuation.setEnabled(enabled);
            FrequencyMaterialRules.replaceOverrides(List.of());
        }
    }

    private static void measure(MinecraftJointWavePath.Geometry geometry, MinecraftWaveMediumResolver resolver, WavePathSolver.PreparedSurfaces surfaces, int depth, int size) {
        var a = new Vec3(2.25, 66.5, 2.25);
        var receivers = new Vec3[size];
        var seeds = new ArrayList<List<WavePathSolver.Bounce>>(size);
        for (int i = 0; i < size; i++) {
            receivers[i] = new Vec3(2.75, 66.5, 4.25173 + i * (1.89 / Math.max(1, size - 1)));
            seeds.add(seeds(a, receivers[i], depth, false));
        }
        var work = new MinecraftJointWavePath[]{new MinecraftJointWavePath(), new MinecraftJointWavePath(), new MinecraftJointWavePath()};
        var output = new MinecraftJointWavePath.Result[][]{results(size), results(size), results(size)};
        String[] strategies = {"reference", "preparedScalar", "physicalBatch"};
        int rounds = Math.max(4, 4096 / size);
        for (int i = 0; i < 16; i++) for (int j = 0; j < 3; j++) run(geometry, resolver, surfaces, a, receivers, seeds, work[j], output[j], j, rounds);
        double[][] time = new double[3][SAMPLES], bytes = new double[3][SAMPLES];
        double[] checksums = new double[3], counts = new double[3], reused = new double[3];
        ThreadMXBean bean = ManagementFactory.getThreadMXBean() instanceof ThreadMXBean value && value.isThreadAllocatedMemorySupported() && value.isThreadAllocatedMemoryEnabled() ? value : null;
        for (int i = 0; i < SAMPLES; i++) for (int j = 0; j < 3; j++) {
            int strategy = (i + j) % 3;
            long before = bean == null ? -1 : bean.getCurrentThreadAllocatedBytes();
            time[strategy][i] = run(geometry, resolver, surfaces, a, receivers, seeds, work[strategy], output[strategy], strategy, rounds);
            long after = bean == null ? -1 : bean.getCurrentThreadAllocatedBytes();
            bytes[strategy][i] = before < 0 || after < before ? Double.NaN : (after - before) / (double) (size * rounds);
            checksums[strategy] = checksum;
            counts[strategy] = collections;
            reused[strategy] = reuse;
        }
        for (int j = 0; j < 3; j++) {
            assertEquals(checksums[0], checksums[j], 1.0e-8 * Math.max(1.0, Math.abs(checksums[0])));
            Arrays.sort(time[j]);
            Arrays.sort(bytes[j]);
            System.out.printf(Locale.ROOT, "[SPECTRA-JOINT-BATCH] bounces=%d receivers=%d strategy=%s medianNs=%.3f minNs=%.3f maxNs=%.3f bytesPerPath=%.3f collectionsPerPath=%.3f topologyReusePercent=%.2f checksum=%.12g%n", depth, size, strategies[j], time[j][SAMPLES / 2], time[j][0], time[j][SAMPLES - 1], bytes[j][SAMPLES / 2], counts[j], reused[j], checksums[j]);
        }
    }

    private static double run(MinecraftJointWavePath.Geometry geometry, MinecraftWaveMediumResolver resolver, WavePathSolver.PreparedSurfaces surfaces, Vec3 source, Vec3[] receivers, List<List<WavePathSolver.Bounce>> seeds, MinecraftJointWavePath work, MinecraftJointWavePath.Result[] output, int strategy, int rounds) {
        double sum = 0.0;
        long count = 0, reused = 0;
        long start = System.nanoTime();
        for (int round = 0; round < rounds; round++) {
            if (strategy == 2) {
                if (work.evaluateReceivers(geometry, resolver, surfaces, source, receivers, seeds, FREQUENCY, SPEED, true, output) != receivers.length) throw new AssertionError("Joint batch rejected");
            } else for (int i = 0; i < receivers.length; i++) {
                boolean accepted = strategy == 0 ? work.evaluateReference(geometry, resolver, surfaces, source, receivers[i], seeds.get(i), FREQUENCY, SPEED, true, output[i]) : work.evaluate(geometry, resolver, surfaces, source, receivers[i], seeds.get(i), FREQUENCY, SPEED, true, output[i]);
                if (!accepted) throw new AssertionError("Joint path rejected");
            }
            for (var result : output) {
                sum += result.distance() + result.delaySeconds() * SPEED + result.amplitude(1.0);
                count += result.materialCollections();
                if (result.planarTopologyReused()) reused++;
            }
        }
        long elapsed = System.nanoTime() - start;
        int paths = receivers.length * rounds;
        checksum = sum;
        collections = count / (double) paths;
        reuse = 100.0 * reused / paths;
        return elapsed / (double) paths;
    }
}
