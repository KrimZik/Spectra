package com.krimzik.spectra.api.material;

import com.krimzik.spectra.math.WavePathGeometry;
import com.krimzik.spectra.math.WavePathSolver;
import com.sun.management.ThreadMXBean;
import net.minecraft.world.phys.Vec3;
import jdk.jfr.FlightRecorder;
import jdk.jfr.Recording;
import jdk.jfr.consumer.RecordingFile;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class MinecraftJointWavePathBenchmarkTest {
    private static final int CASES = 64, ROUNDS = 64, SAMPLES = 9, WARMUP = 512;
    private static final double FREQUENCY = MinecraftRefractedWorldPathTest.FREQUENCY, SPEED = MinecraftRefractedWorldPathTest.SPEED;
    private static volatile double checksum, collections, provenLegs, preparedReuse;

    @Test
    void measureJointCandidates() throws IOException {
        String mode = System.getenv("SPECTRA_JOINT_MODE");
        assumeTrue(mode != null && !mode.isBlank(), "Run this benchmark in an isolated test worker with SPECTRA_JOINT_MODE set");
        String probe = System.getenv().getOrDefault("SPECTRA_JOINT_PROBE", "throughput");
        assertTrue(List.of("all", "uniform", "refraction", "reflection", "mixedOneBounce", "mixedTwoBounces", "interleaved").contains(mode), "Unknown joint benchmark mode: " + mode);
        assertTrue(List.of("throughput", "stages", "alloc").contains(probe), "Unknown joint benchmark probe: " + probe);
        assertTrue(!mode.equals("interleaved") || probe.equals("throughput"), "Interleaved mode measures throughput only");
        System.out.printf(Locale.ROOT, "[SPECTRA-JOINT-JVM] pid=%d mode=%s probe=%s vm=%s version=%s arguments=%s warmup=%d rounds=%d samples=%d%n", ProcessHandle.current().pid(), mode, probe, System.getProperty("java.vm.name"), System.getProperty("java.vm.version"), ManagementFactory.getRuntimeMXBean().getInputArguments(), WARMUP, ROUNDS, SAMPLES);
        boolean enabled = FrequencyMaterialAttenuation.enabled();

        try {
            FrequencyMaterialAttenuation.setEnabled(true);
            FrequencyMaterialRules.replaceOverrides(List.of());
            MinecraftRefractedWorldPathTest.configure(0.5, null);
            var air = MinecraftRefractedWorldPathTest.snapshot(false, -1, -1, -1, -1);
            var slab = MinecraftRefractedWorldPathTest.slab();
            if (mode.equals("interleaved")) {
                measureInterleaved(air, slab);
            } else {
                if (selected(mode, "uniform")) measure("uniform", air, 0, probe);
                if (selected(mode, "refraction")) measure("refraction", slab, 0, probe);
                if (selected(mode, "reflection")) measure("reflection", air, 1, probe);
                if (selected(mode, "mixedOneBounce")) measure("mixedOneBounce", slab, 1, probe);
                if (selected(mode, "mixedTwoBounces")) measure("mixedTwoBounces", slab, 2, probe);
            }
        } finally {
            FrequencyMaterialAttenuation.setEnabled(enabled);
            FrequencyMaterialRules.replaceOverrides(List.of());
        }
    }

    private static boolean selected(String requested, String mode) { return requested.equals("all") || requested.equals(mode); }

    private static WavePathGeometry.Point point(double x, double y, double z) { return new WavePathGeometry.Point(x, y, z); }

    private static WavePathSolver.Surface face(double x) {
        return new WavePathSolver.Surface(point(x, 66.5, 7), point(1, 0, 0), point(0, 1, 0), point(0, 0, 1), 7, 8, -0.5, false);
    }

    private record Fixture(Vec3 source, Vec3 receiver, List<WavePathSolver.Bounce> bounces) {}

    private static MinecraftJointWavePath.Geometry geometry(FrequencyMaterialWorldSnapshot snapshot) {
        return new MinecraftJointWavePath.Geometry(snapshot, null, new WaveMaterialGeometryCache.Bounds(0, 64, 0, 15, 79, 15), List.of());
    }

    private static Fixture[] fixtures(int bounces) {
        Fixture[] fixtures = new Fixture[CASES];
        for (int i = 0; i < CASES; i++) {
            var a = new Vec3(2.25, 66.5, 2.25);
            var b = new Vec3(bounces == 0 ? 13.5 : 2.75, 66.5, 4.25 + i * 0.03);
            List<WavePathSolver.Bounce> seeds = List.of();
            if (bounces > 0) {
                double first = 12.0 - a.x;
                double unfolded = bounces == 1 ? first + 12.0 - b.x : first + 11.0 + b.x - 1.0;
                double z = Math.fma(b.z - a.z, first / unfolded, a.z);
                var bounce = new WavePathSolver.Bounce(0, point(12, a.y, z));
                seeds = bounces == 1 ? List.of(bounce) : List.of(bounce, new WavePathSolver.Bounce(1, point(1, a.y, Math.fma(b.z - a.z, (first + 11.0) / unfolded, a.z))));
            }
            fixtures[i] = new Fixture(a, b, seeds);
        }
        return fixtures;
    }

    private static void measure(String mode, FrequencyMaterialWorldSnapshot snapshot, int bounces, String probe) throws IOException {
        var geometry = geometry(snapshot);
        var resolver = MaterialWaveAccumulatorTest.resolver();
        var surfaces = WavePathSolver.prepareSurfaces(List.of(face(12), face(1)));
        var work = new MinecraftJointWavePath();
        var result = new MinecraftJointWavePath.Result();
        var fixtures = fixtures(bounces);
        for (var fixture : fixtures) assertTrue(work.evaluate(geometry, resolver, surfaces, fixture.source, fixture.receiver, fixture.bounces, FREQUENCY, SPEED, true, result));
        for (int i = 0; i < WARMUP; i++) run(geometry, resolver, surfaces, work, result, fixtures);
        if (probe.equals("stages")) {
            profile(mode, geometry, resolver, surfaces, work, result, fixtures);
            return;
        }

        if (probe.equals("alloc")) {
            probeAllocations(mode, geometry, resolver, surfaces, work, result, fixtures);
            return;
        }

        ThreadMXBean bean = ManagementFactory.getThreadMXBean() instanceof ThreadMXBean value && value.isThreadAllocatedMemorySupported() && value.isThreadAllocatedMemoryEnabled() ? value : null;
        double[] times = new double[SAMPLES], bytes = new double[SAMPLES];
        for (int i = 0; i < SAMPLES; i++) {
            long before = bean == null ? -1 : bean.getCurrentThreadAllocatedBytes();
            times[i] = run(geometry, resolver, surfaces, work, result, fixtures);
            long after = bean == null ? -1 : bean.getCurrentThreadAllocatedBytes();
            bytes[i] = before < 0 || after < before ? Double.NaN : (after - before) / (double) (CASES * ROUNDS);
        }
        Arrays.sort(times);
        Arrays.sort(bytes);
        System.out.printf(Locale.ROOT, "[SPECTRA-JOINT-PATH] mode=%s medianNs=%.3f minNs=%.3f maxNs=%.3f bytesPerPath=%.3f materialCollectionsPerPath=%.3f provenLegsPerPath=%.3f preparedReusePercent=%.2f checksum=%.12g%n", mode, times[SAMPLES / 2], times[0], times[SAMPLES - 1], bytes[SAMPLES / 2], collections, provenLegs, preparedReuse, checksum);
    }

    private static void profile(String mode, MinecraftJointWavePath.Geometry geometry, MinecraftWaveMediumResolver resolver, WavePathSolver.PreparedSurfaces surfaces, MinecraftJointWavePath work, MinecraftJointWavePath.Result result, Fixture[] fixtures) {
        var profile = new MinecraftJointWavePath.Profile();
        for (int round = 0; round < 64; round++) for (Fixture fixture : fixtures) {
            if (!work.evaluateProfiled(geometry, resolver, surfaces, fixture.source, fixture.receiver, fixture.bounces, FREQUENCY, SPEED, true, result, profile)) throw new AssertionError("Profiled joint path rejected");
        }
        profile = new MinecraftJointWavePath.Profile();
        int profiledRounds = 64;
        for (int round = 0; round < profiledRounds; round++) for (Fixture fixture : fixtures) {
            if (!work.evaluateProfiled(geometry, resolver, surfaces, fixture.source, fixture.receiver, fixture.bounces, FREQUENCY, SPEED, true, result, profile)) throw new AssertionError("Profiled joint path rejected");
        }
        double paths = CASES * (double) profiledRounds;
        System.out.printf(Locale.ROOT, "[SPECTRA-JOINT-STAGES] mode=%s directNs=%.3f seedNs=%.3f preparationNs=%.3f solverNs=%.3f validationNs=%.3f evaluationNs=%.3f%n", mode, profile.directNanos / paths, profile.seedNanos / paths, profile.preparationNanos / paths, profile.solverNanos / paths, profile.validationNanos / paths, profile.evaluationNanos / paths);
    }

    private static void probeAllocations(String mode, MinecraftJointWavePath.Geometry geometry, MinecraftWaveMediumResolver resolver, WavePathSolver.PreparedSurfaces surfaces, MinecraftJointWavePath work, MinecraftJointWavePath.Result result, Fixture[] fixtures) throws IOException {
        if (!(ManagementFactory.getThreadMXBean() instanceof ThreadMXBean bean) || !bean.isThreadAllocatedMemorySupported() || !bean.isThreadAllocatedMemoryEnabled()) {
            System.out.printf(Locale.ROOT, "[SPECTRA-JOINT-ALLOC] mode=%s threadAllocationUnavailable=true%n", mode);
            return;
        }
        long before = bean.getCurrentThreadAllocatedBytes();
        for (int i = 0; i < 32; i++) run(geometry, resolver, surfaces, work, result, fixtures);
        double bytes = (bean.getCurrentThreadAllocatedBytes() - before) / (double) (32 * CASES * ROUNDS);
        System.out.printf(Locale.ROOT, "[SPECTRA-JOINT-ALLOC] mode=%s bytesPerPath=%.3f%n", mode, bytes);
        if (bytes < 1.0 || !FlightRecorder.isAvailable()) return;
        long thread = Thread.currentThread().threadId();
        var file = Files.createTempFile("spectra-joint-alloc", ".jfr");
        try (var recording = new Recording()) {
            recording.enable("jdk.ObjectAllocationInNewTLAB").withStackTrace();
            recording.enable("jdk.ObjectAllocationOutsideTLAB").withStackTrace();
            recording.start();
            for (int i = 0; i < 64; i++) run(geometry, resolver, surfaces, work, result, fixtures);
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
                    for (int i = 0; i < Math.min(10, frames.size()); i++) {
                        var method = frames.get(i).getMethod();
                        site.append(" <- ").append(method.getType().getName()).append('.').append(method.getName());
                    }
                    sites.merge(site.toString(), 1, Integer::sum);
                }
            }
            sites.entrySet().stream().sorted(Map.Entry.<String, Integer>comparingByValue().reversed()).limit(12).forEach(entry -> System.out.printf(Locale.ROOT, "[SPECTRA-JOINT-ALLOC] mode=%s sampledEvents=%d site=%s%n", mode, entry.getValue(), entry.getKey()));
            if (sites.isEmpty()) System.out.printf(Locale.ROOT, "[SPECTRA-JOINT-ALLOC] mode=%s noAllocationEventsRecorded=true%n", mode);
        } finally {
            Files.deleteIfExists(file);
        }
    }

    private static void measureInterleaved(FrequencyMaterialWorldSnapshot air, FrequencyMaterialWorldSnapshot slab) {
        var airGeometry = geometry(air);
        var slabGeometry = geometry(slab);
        var geometries = new MinecraftJointWavePath.Geometry[]{airGeometry, slabGeometry, airGeometry, slabGeometry, slabGeometry};
        var fixtures = new Fixture[][]{fixtures(0), fixtures(0), fixtures(1), fixtures(1), fixtures(2)};
        var resolver = MaterialWaveAccumulatorTest.resolver();
        var surfaces = WavePathSolver.prepareSurfaces(List.of(face(12), face(1)));
        var work = new MinecraftJointWavePath();
        var result = new MinecraftJointWavePath.Result();
        ThreadMXBean bean = ManagementFactory.getThreadMXBean() instanceof ThreadMXBean value && value.isThreadAllocatedMemorySupported() && value.isThreadAllocatedMemoryEnabled() ? value : null;
        double[] times = new double[SAMPLES], bytes = new double[SAMPLES];
        int paths = CASES * ROUNDS * geometries.length;
        for (int i = 0; i < WARMUP / geometries.length; i++) runInterleaved(geometries, resolver, surfaces, work, result, fixtures);
        for (int i = 0; i < SAMPLES; i++) {
            long before = bean == null ? -1 : bean.getCurrentThreadAllocatedBytes();
            times[i] = runInterleaved(geometries, resolver, surfaces, work, result, fixtures);
            long after = bean == null ? -1 : bean.getCurrentThreadAllocatedBytes();
            bytes[i] = before < 0 || after < before ? Double.NaN : (after - before) / (double) paths;
        }
        Arrays.sort(times);
        Arrays.sort(bytes);
        System.out.printf(Locale.ROOT, "[SPECTRA-JOINT-PATH] mode=interleaved medianNs=%.3f minNs=%.3f maxNs=%.3f bytesPerPath=%.3f materialCollectionsPerPath=%.3f provenLegsPerPath=%.3f preparedReusePercent=%.2f checksum=%.12g%n", times[SAMPLES / 2], times[0], times[SAMPLES - 1], bytes[SAMPLES / 2], collections, provenLegs, preparedReuse, checksum);
    }

    private static double runInterleaved(MinecraftJointWavePath.Geometry[] geometries, MinecraftWaveMediumResolver resolver, WavePathSolver.PreparedSurfaces surfaces, MinecraftJointWavePath work, MinecraftJointWavePath.Result result, Fixture[][] fixtures) {
        double sum = 0.0;
        long count = 0, proven = 0, reused = 0;
        long start = System.nanoTime();
        for (int round = 0; round < ROUNDS; round++) for (int i = 0; i < CASES; i++) for (int mode = 0; mode < geometries.length; mode++) {
            var fixture = fixtures[mode][i];
            if (!work.evaluate(geometries[mode], resolver, surfaces, fixture.source, fixture.receiver, fixture.bounces, FREQUENCY, SPEED, true, result)) throw new AssertionError("Interleaved joint path rejected");
            sum += result.distance() + result.delaySeconds() * SPEED + result.amplitude(1.0);
            count += result.materialCollections();
            proven += result.provenLegs();
            if (result.preparedGeometryReused()) reused++;
        }
        long elapsed = System.nanoTime() - start;
        double paths = CASES * ROUNDS * (double) geometries.length;
        checksum = sum;
        collections = count / paths;
        provenLegs = proven / paths;
        preparedReuse = 100.0 * reused / paths;
        return elapsed / paths;
    }

    private static double run(MinecraftJointWavePath.Geometry geometry, MinecraftWaveMediumResolver resolver, WavePathSolver.PreparedSurfaces surfaces, MinecraftJointWavePath work, MinecraftJointWavePath.Result result, Fixture[] fixtures) {
        double sum = 0;
        long count = 0, proven = 0, reused = 0;
        long start = System.nanoTime();
        for (int round = 0; round < ROUNDS; round++) for (Fixture fixture : fixtures) {
            if (!work.evaluate(geometry, resolver, surfaces, fixture.source, fixture.receiver, fixture.bounces, FREQUENCY, SPEED, true, result)) throw new AssertionError("Joint path rejected");
            sum += result.distance() + result.delaySeconds() * SPEED + result.amplitude(1.0);
            count += result.materialCollections();
            proven += result.provenLegs();
            if (result.preparedGeometryReused()) reused++;
        }
        long elapsed = System.nanoTime() - start;
        checksum = sum;
        collections = count / (double) (CASES * ROUNDS);
        provenLegs = proven / (double) (CASES * ROUNDS);
        preparedReuse = 100.0 * reused / (CASES * ROUNDS);
        return elapsed / (double) (CASES * ROUNDS);
    }
}
