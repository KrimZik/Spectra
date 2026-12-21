package com.krimzik.spectra.api.material;

import com.krimzik.spectra.api.motion.StructureMotionField;
import com.krimzik.spectra.api.motion.FrequencyMotionSnapshot;
import com.krimzik.spectra.math.WavePathSolver;
import com.sun.management.ThreadMXBean;
import dev.ryanhcode.sable.companion.math.Pose3d;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import java.lang.management.ManagementFactory;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

import static com.krimzik.spectra.api.material.MinecraftJointWavePathTest.BOUNDS;
import static com.krimzik.spectra.api.material.MinecraftJointWavePathTest.point;
import static com.krimzik.spectra.api.material.MinecraftJointWavePathTest.seed;
import static com.krimzik.spectra.api.material.MinecraftRefractedWorldPathTest.FREQUENCY;
import static com.krimzik.spectra.api.material.MinecraftRefractedWorldPathTest.SPEED;

class MinecraftJointWavePhysicsBenchmarkTest {
    private static final int CASES = 64, ROUNDS = 32, SAMPLES = 7;
    private static volatile double checksum, collections, phase, shifted;
    private record Fixture(Vec3 source, Vec3 receiver, List<WavePathSolver.Bounce> bounces, FrequencyMotionSnapshot tx, FrequencyMotionSnapshot rx) {}

    @Test
    void measureBoundaryAndMotionOverhead() {
        boolean enabled = FrequencyMaterialAttenuation.enabled();

        try {
            FrequencyMaterialAttenuation.setEnabled(true);
            FrequencyMaterialRules.replaceOverrides(List.of());
            MinecraftRefractedWorldPathTest.configure(0.5, null);
            var resolver = MaterialWaveAccumulatorTest.resolver();
            var air = MinecraftJointWavePathTest.geometry(MinecraftRefractedWorldPathTest.snapshot(false, -1, -1, -1, -1));
            var slab = MinecraftJointWavePathTest.geometry(MinecraftRefractedWorldPathTest.slab());
            var face = MinecraftJointWavePathTest.face(12, 7, 8);
            var synthetic = WavePathSolver.prepareSurfaces(List.of(face));
            measure("uniform", air, resolver, null, fixtures(0, null, null));
            measure("planar", slab, resolver, null, fixtures(0, null, null));
            measure("mixed", slab, resolver, synthetic, fixtures(1, face, null));
            var cache = new WaveMaterialGeometryCache();
            var entry = cache.captureReflection(MinecraftRefractedWorldPathTest.materialLevel(true, -1, -1, -1, -1, false, false), BOUNDS, resolver);
            var reflector = entry.rawSurfaces().stream().filter(s -> s.center().x() == 8.0 && s.center().y() == 66.5 && s.center().z() == 5.5 && s.normal().x() == 1.0).findFirst().orElseThrow();
            var physical = WavePathSolver.prepareSurfaces(List.of(reflector));
            var world = new MinecraftJointWavePath.Geometry(entry.snapshot(), entry, BOUNDS, List.of());
            measure("materialReflection", world, resolver, physical, fixtures(2, reflector, null));
            var background = cache.captureReflection(MinecraftRefractedWorldPathTest.materialLevel(false, -1, -1, -1, -1, false, false), BOUNDS, resolver);
            var ship = cache.captureShip(MinecraftRefractedWorldPathTest.materialLevel(true, -1, -1, -1, -1, false, false), BOUNDS, resolver);
            var pose = new Pose3d();
            pose.position().set(7.5, 66.5, 7.5);
            pose.rotationPoint().set(7.5, 66.5, 7.5);
            pose.orientation().rotationY(0.21);
            pose.scale().set(0.9, 1.0, 0.95);
            var motion = new StructureMotionField(point(0, 0, 0), point(3, 0, -2), point(0, 0, -0.3), point(0, 0, 0), point(0.3, 0, 0));
            var captured = new MinecraftJointWavePath.Ship(new Object(), pose, BOUNDS, ship, motion);
            var geometry = new MinecraftJointWavePath.Geometry(background.snapshot(), background, BOUNDS, List.of(captured), 0, new int[]{1});
            var transformed = WaveReceptionReflection.transformSurface(face, pose);
            measure("movingShipMixed", geometry, resolver, WavePathSolver.prepareSurfaces(List.of(transformed)), fixtures(1, transformed, pose));
        } finally {
            FrequencyMaterialAttenuation.setEnabled(enabled);
            FrequencyMaterialRules.replaceOverrides(List.of());
        }
    }

    private static Fixture[] fixtures(int kind, WavePathSolver.Surface face, Pose3d pose) {
        var result = new Fixture[CASES];
        for (int i = 0; i < CASES; i++) {
            Vec3 a = kind == 2 ? new Vec3(5.5, 66.5, 1.5 + i * 0.002) : new Vec3(1.5, 66.5, 2.25);
            Vec3 b = kind == 2 ? new Vec3(5.5, 66.5, 9.5 - i * 0.002) : new Vec3(kind == 1 ? 2.5 : 12.5, 66.5, 6.25 + i * 0.02);
            if (pose != null) {
                a = pose.transformPosition(a);
                b = pose.transformPosition(b);
            }
            var bounces = face == null ? List.<WavePathSolver.Bounce>of() : seed(a, b, face, 0);
            result[i] = new Fixture(a, b, bounces, new FrequencyMotionSnapshot(a.x, a.y, a.z, 20, 0, 4), new FrequencyMotionSnapshot(b.x, b.y, b.z, -15, 0, 3));
        }
        return result;
    }

    private static void measure(String mode, MinecraftJointWavePath.Geometry geometry, MinecraftWaveMediumResolver resolver, WavePathSolver.PreparedSurfaces surfaces, Fixture[] fixtures) {
        var work = new MinecraftJointWavePath[]{new MinecraftJointWavePath(), new MinecraftJointWavePath(), new MinecraftJointWavePath()};
        var result = new MinecraftJointWavePath.Result[]{new MinecraftJointWavePath.Result(), new MinecraftJointWavePath.Result(), new MinecraftJointWavePath.Result()};
        var strategies = new String[]{"normal", "oblique", "obliqueDoppler"};
        double[][] timings = new double[3][SAMPLES], bytes = new double[3][SAMPLES];
        double[] sums = new double[3], counts = new double[3], phases = new double[3], frequencies = new double[3];
        ThreadMXBean bean = ManagementFactory.getThreadMXBean() instanceof ThreadMXBean value && value.isThreadAllocatedMemorySupported() && value.isThreadAllocatedMemoryEnabled() ? value : null;
        for (int i = 0; i < 24; i++) for (int j = 0; j < 3; j++) run(geometry, resolver, surfaces, work[j], result[j], fixtures, j);
        for (int i = 0; i < SAMPLES; i++) for (int j = 0; j < 3; j++) {
            int strategy = (i + j) % 3;
            long before = bean == null ? -1 : bean.getCurrentThreadAllocatedBytes();
            timings[strategy][i] = run(geometry, resolver, surfaces, work[strategy], result[strategy], fixtures, strategy);
            long after = bean == null ? -1 : bean.getCurrentThreadAllocatedBytes();
            bytes[strategy][i] = before < 0 || after < before ? Double.NaN : (after - before) / (double) (CASES * ROUNDS);
            sums[strategy] = checksum;
            counts[strategy] = collections;
            phases[strategy] = phase;
            frequencies[strategy] = shifted;
        }
        for (int j = 0; j < 3; j++) {
            Arrays.sort(timings[j]);
            Arrays.sort(bytes[j]);
            System.out.printf(Locale.ROOT, "[SPECTRA-JOINT-PHYSICS] mode=%s strategy=%s medianNs=%.3f minNs=%.3f maxNs=%.3f bytesPerPath=%.3f collectionsPerPath=%.3f checksum=%.12g phaseChecksum=%.12g frequencyChecksum=%.12g%n", mode, strategies[j], timings[j][SAMPLES / 2], timings[j][0], timings[j][SAMPLES - 1], bytes[j][SAMPLES / 2], counts[j], sums[j], phases[j], frequencies[j]);
        }
    }

    private static double run(MinecraftJointWavePath.Geometry geometry, MinecraftWaveMediumResolver resolver, WavePathSolver.PreparedSurfaces surfaces, MinecraftJointWavePath work, MinecraftJointWavePath.Result result, Fixture[] fixtures, int strategy) {
        double sum = 0.0, phaseSum = 0.0, frequencySum = 0.0;
        long count = 0L;
        long start = System.nanoTime();
        for (int round = 0; round < ROUNDS; round++) for (var fixture : fixtures) {
            boolean accepted = strategy == 0 ? work.evaluate(geometry, resolver, surfaces, fixture.source, fixture.receiver, fixture.bounces, FREQUENCY, SPEED, true, result) : work.evaluatePhysics(geometry, resolver, surfaces, fixture.source, fixture.receiver, fixture.bounces, FREQUENCY, SPEED, true, strategy == 2 ? fixture.tx : null, strategy == 2 ? fixture.rx : null, result);
            if (!accepted) throw new AssertionError("Joint physics path rejected");
            sum += result.distance() + result.delaySeconds() * SPEED + result.amplitude(1.0);
            phaseSum += result.reflectionPhaseRadians();
            frequencySum += strategy == 0 ? FREQUENCY : result.receivedFrequencyHz();
            count += result.materialCollections();
        }
        long elapsed = System.nanoTime() - start;
        checksum = sum;
        phase = phaseSum;
        shifted = frequencySum;
        collections = count / (double) (CASES * ROUNDS);
        return elapsed / (double) (CASES * ROUNDS);
    }
}
