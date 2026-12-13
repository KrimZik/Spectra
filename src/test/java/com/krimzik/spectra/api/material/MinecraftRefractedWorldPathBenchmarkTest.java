package com.krimzik.spectra.api.material;

import com.krimzik.spectra.math.WaveMixedPathSolver;
import com.krimzik.spectra.math.WaveParallelPathSolver;
import com.sun.management.ThreadMXBean;
import jdk.jfr.FlightRecorder;
import jdk.jfr.Recording;
import jdk.jfr.consumer.RecordingFile;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.util.HashMap;
import java.util.Map;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

import static com.krimzik.spectra.api.material.MinecraftRefractedWorldPathTest.FREQUENCY;
import static com.krimzik.spectra.api.material.MinecraftRefractedWorldPathTest.SPEED;
import static org.junit.jupiter.api.Assertions.*;

class MinecraftRefractedWorldPathBenchmarkTest {
    private static final int CASES = 128, ROUNDS = 64, SAMPLES = 7;
    private static volatile double checksum, traversals;

    @Test
    void measureValidatedPaths() {
        boolean enabled = FrequencyMaterialAttenuation.enabled();

        try {
            FrequencyMaterialAttenuation.setEnabled(true);
            FrequencyMaterialRules.replaceOverrides(List.of());
            MinecraftRefractedWorldPathTest.configure(0.5, null);
            measure("air", MinecraftRefractedWorldPathTest.snapshot(false, -1, -1, -1, -1));
            measure("slab", MinecraftRefractedWorldPathTest.slab());
            measure("irregularSlab", MinecraftRefractedWorldPathTest.snapshot(true, 4, 15, -1, -1));
            MinecraftRefractedWorldPathTest.configure(1.0, null);
            measure("irregularStraight", MinecraftRefractedWorldPathTest.snapshot(true, 4, 15, -1, -1));
        } finally {
            FrequencyMaterialAttenuation.setEnabled(enabled);
            FrequencyMaterialRules.replaceOverrides(List.of());
        }
    }

    @Test
    void locateRefractionAllocations() throws IOException {
        if (!(ManagementFactory.getThreadMXBean() instanceof ThreadMXBean bean) || !bean.isThreadAllocatedMemorySupported() || !bean.isThreadAllocatedMemoryEnabled()) return;
        boolean enabled = FrequencyMaterialAttenuation.enabled();

        try {
            FrequencyMaterialAttenuation.setEnabled(true);
            FrequencyMaterialRules.replaceOverrides(List.of());
            MinecraftRefractedWorldPathTest.configure(0.5, null);
            probeAllocations("air", MinecraftRefractedWorldPathTest.snapshot(false, -1, -1, -1, -1), bean);
            probeAllocations("slab", MinecraftRefractedWorldPathTest.slab(), bean);
            probeAllocations("irregularSlab", MinecraftRefractedWorldPathTest.snapshot(true, 4, 15, -1, -1), bean);
            MinecraftRefractedWorldPathTest.configure(1.0, null);
            probeAllocations("irregularStraight", MinecraftRefractedWorldPathTest.snapshot(true, 4, 15, -1, -1), bean);
        } finally {
            FrequencyMaterialAttenuation.setEnabled(enabled);
            FrequencyMaterialRules.replaceOverrides(List.of());
        }
    }

    private static void probeAllocations(String mode, FrequencyMaterialWorldSnapshot snapshot, ThreadMXBean bean) throws IOException {
        var wave = MinecraftRefractedWorldPathTest.wave();
        var start = new Vec3(0.5, 66.5, 1.5);
        var ends = new Vec3[CASES];
        var distances = new double[CASES];
        for (int i = 0; i < CASES; i++) {
            ends[i] = new Vec3(12.5, 66.54321 + (i % 8) * 0.127, 2.54321 + (i / 8) * 0.373);
            distances[i] = start.distanceTo(ends[i]);
        }
        var candidate = new MinecraftRefractionCandidate();
        var parallel = new WaveParallelPathSolver();
        var mixed = new WaveMixedPathSolver();
        var path = new WaveParallelPathSolver.Path();
        var result = new MinecraftRefractedWavePath.Result();
        for (int i = 0; i < 8; i++) for (int strategy = 0; strategy < 2; strategy++) run(strategy, wave, snapshot, start, ends, distances, candidate, parallel, mixed, path, result);
        for (int strategy = 0; strategy < 2; strategy++) {
            String name = strategy == 0 ? "captureSolve" : "validatedShared";
            long before = bean.getCurrentThreadAllocatedBytes();
            for (int i = 0; i < 8; i++) run(strategy, wave, snapshot, start, ends, distances, candidate, parallel, mixed, path, result);
            double bytes = (bean.getCurrentThreadAllocatedBytes() - before) / (double) (8 * CASES * ROUNDS);
            System.out.printf(Locale.ROOT, "[SPECTRA-REFRACTION-ALLOC] mode=%s strategy=%s bytesPerPath=%.3f%n", mode, name, bytes);
            if (bytes < 1.0 || !FlightRecorder.isAvailable()) continue;
            long thread = Thread.currentThread().threadId();
            var file = Files.createTempFile("spectra-refraction-alloc", ".jfr");
            try (var recording = new Recording()) {
                recording.enable("jdk.ObjectAllocationInNewTLAB").withStackTrace();
                recording.enable("jdk.ObjectAllocationOutsideTLAB").withStackTrace();
                recording.start();
                for (int i = 0; i < 32; i++) run(strategy, wave, snapshot, start, ends, distances, candidate, parallel, mixed, path, result);
                recording.stop();
                recording.dump(file);
                var sites = new HashMap<String, Integer>();
                try (var events = new RecordingFile(file)) {
                    while (events.hasMoreEvents()) {
                        var event = events.readEvent();
                        var eventThread = event.getThread();
                        var stack = event.getStackTrace();
                        if (eventThread == null || eventThread.getJavaThreadId() != thread || stack == null) continue;
                        StringBuilder site = new StringBuilder(event.getClass("objectClass").getName());
                        var frames = stack.getFrames();
                        for (int i = 0; i < Math.min(8, frames.size()); i++) {
                            var method = frames.get(i).getMethod();
                            site.append(" <- ").append(method.getType().getName()).append('.').append(method.getName());
                        }
                        sites.merge(site.toString(), 1, Integer::sum);
                    }
                }
                sites.entrySet().stream().sorted(Map.Entry.<String, Integer>comparingByValue().reversed()).limit(12).forEach(entry -> System.out.printf(Locale.ROOT, "[SPECTRA-REFRACTION-ALLOC] mode=%s strategy=%s sampledEvents=%d site=%s%n", mode, name, entry.getValue(), entry.getKey()));
                if (sites.isEmpty()) System.out.printf(Locale.ROOT, "[SPECTRA-REFRACTION-ALLOC] mode=%s strategy=%s noAllocationEventsRecorded=true%n", mode, name);
            } finally {
                Files.deleteIfExists(file);
            }
        }
    }

    private static void measure(String mode, FrequencyMaterialWorldSnapshot snapshot) {
        var wave = MinecraftRefractedWorldPathTest.wave();
        var start = new Vec3(0.5, 66.5, 1.5);
        Vec3[] ends = new Vec3[CASES];
        double[] distances = new double[CASES];
        var candidate = new MinecraftRefractionCandidate();
        var parallel = new WaveParallelPathSolver();
        var mixed = new WaveMixedPathSolver();
        var path = new WaveParallelPathSolver.Path();
        var result = new MinecraftRefractedWavePath.Result();
        for (int i = 0; i < CASES; i++) {
            ends[i] = new Vec3(12.5, 66.54321 + (i % 8) * 0.127, 2.54321 + (i / 8) * 0.373);
            distances[i] = start.distanceTo(ends[i]);
            assertTrue(Double.isFinite(wave.factorSnapshotWithRefractionCandidate(snapshot, start, ends[i], FREQUENCY, distances[i], SPEED, candidate)));
            assertTrue(candidate.chain().solveInto(parallel, mixed, path));
            assertTrue(wave.evaluateRefractedWorld(snapshot, start, ends[i], FREQUENCY, SPEED, true, result));
            assertEquals(path.count(), result.crossingCount());
            assertEquals(path.distance(), result.distance(), 1.0e-10);
            assertEquals(path.delaySeconds(), result.delaySeconds(), 1.0e-18);
        }
        ThreadMXBean bean = ManagementFactory.getThreadMXBean() instanceof ThreadMXBean value && value.isThreadAllocatedMemorySupported() && value.isThreadAllocatedMemoryEnabled() ? value : null;
        double[][] timings = new double[2][SAMPLES], allocations = new double[2][SAMPLES];
        double[] sums = new double[2], traversalCounts = new double[2];
        for (int i = 0; i < 8; i++) for (int strategy = 0; strategy < 2; strategy++) run(strategy, wave, snapshot, start, ends, distances, candidate, parallel, mixed, path, result);
        for (int sample = 0; sample < SAMPLES; sample++) for (int j = 0; j < 2; j++) {
            int strategy = (sample + j) & 1;
            long before = bean == null ? -1 : bean.getCurrentThreadAllocatedBytes();
            timings[strategy][sample] = run(strategy, wave, snapshot, start, ends, distances, candidate, parallel, mixed, path, result);
            long after = bean == null ? -1 : bean.getCurrentThreadAllocatedBytes();
            allocations[strategy][sample] = before < 0 || after < before ? Double.NaN : (after - before) / (double) (CASES * ROUNDS);
            sums[strategy] = checksum;
            traversalCounts[strategy] = traversals;
        }
        for (int strategy = 0; strategy < 2; strategy++) {
            Arrays.sort(timings[strategy]);
            Arrays.sort(allocations[strategy]);
            System.out.printf(Locale.ROOT, "[SPECTRA-REFRACTED-WORLD] mode=%s strategy=%s medianNs=%.3f minNs=%.3f maxNs=%.3f bytesPerPath=%.3f materialTraversalsPerPath=%.3f checksum=%.12g%n", mode, strategy == 0 ? "captureSolve" : "validatedShared", timings[strategy][SAMPLES / 2], timings[strategy][0], timings[strategy][SAMPLES - 1], allocations[strategy][SAMPLES / 2], traversalCounts[strategy], sums[strategy]);
        }
    }

    private static double run(int strategy, MinecraftCombinedWavePath wave, FrequencyMaterialWorldSnapshot snapshot, Vec3 start, Vec3[] ends, double[] distances, MinecraftRefractionCandidate candidate, WaveParallelPathSolver parallel, WaveMixedPathSolver mixed, WaveParallelPathSolver.Path path, MinecraftRefractedWavePath.Result result) {
        double sum = 0.0;
        long traversalCount = 0;
        long started = System.nanoTime();
        for (int round = 0; round < ROUNDS; round++) for (int i = 0; i < CASES; i++) {
            if (strategy == 0) {
                double factor = wave.factorSnapshotWithRefractionCandidate(snapshot, start, ends[i], FREQUENCY, distances[i], SPEED, candidate);
                if (!Double.isFinite(factor) || !candidate.chain().solveInto(parallel, mixed, path)) throw new AssertionError("Incomplete refraction candidate");
                sum += path.distance() + path.delaySeconds() + factor;
            } else {
                if (!wave.evaluateRefractedWorld(snapshot, start, ends[i], FREQUENCY, SPEED, true, result)) throw new AssertionError("Incomplete validated path");
                sum += result.distance() + result.delaySeconds() + result.amplitudeFactor();
                traversalCount += result.materialTraversals();
            }
        }
        checksum = sum;
        traversals = strategy == 0 ? Double.NaN : traversalCount / (double) (CASES * ROUNDS);
        return (System.nanoTime() - started) / (double) (CASES * ROUNDS);
    }
}
