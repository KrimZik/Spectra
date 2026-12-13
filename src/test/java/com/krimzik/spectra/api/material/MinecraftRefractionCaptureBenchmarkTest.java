package com.krimzik.spectra.api.material;

import com.krimzik.spectra.math.WaveParallelPathSolver;
import com.krimzik.spectra.math.WavePathGeometry;
import com.krimzik.spectra.propagation.WaveMedium;
import com.sun.management.ThreadMXBean;
import dev.ryanhcode.sable.companion.math.Pose3d;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;
import org.joml.Vector3d;

import java.lang.management.ManagementFactory;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class MinecraftRefractionCaptureBenchmarkTest {
    private static final double FREQUENCY = 915_000_000.0;
    private static final double SPEED = 299_792_458.0;
    private static final int CASES = 128;
    private static final int ROUNDS = 128;
    private static final int SAMPLES = 7;
    private static volatile double checksum;

    @Test
    void measureSnapshotCapture() {
        boolean enabled = FrequencyMaterialAttenuation.enabled();
        try {
            FrequencyMaterialAttenuation.setEnabled(true);
            FrequencyMaterialRules.replaceMaterials(List.of(), Map.of(FrequencyMaterialClassifier.STONE, new FrequencyMaterialRules.Properties(null, null, null, null, 0.5)));
            measure(false, false);
            measure(true, false);
            measure(false, true);
        } finally {
            FrequencyMaterialAttenuation.setEnabled(enabled);
            FrequencyMaterialRules.replaceOverrides(List.of());
        }
    }

    @Test
    void measureRotatedOverlayCapture() {
        FrequencyMaterialRules.replaceMaterials(List.of(), Map.of(FrequencyMaterialClassifier.STONE, new FrequencyMaterialRules.Properties(null, null, null, null, 0.5)));
        try {
            var pose = new Pose3d();
            pose.orientation().rotationY(0.63);
            pose.scale().set(2, 3, 4);
            var normal = FrequencySableReceptionSnapshot.transformedNormal(pose, 1, new Vector3d());
            assertNotNull(normal);
            var start = new Vec3(0, 64, 0);
            Vec3[] ends = new Vec3[CASES];
            double[] distances = new double[CASES];
            for (int i = 0; i < CASES; i++) {
                ends[i] = new Vec3(12.5, 64 + (i % 8) * 0.25, (i / 8) * 0.125);
                distances[i] = start.distanceTo(ends[i]);
            }
            var resolver = new MinecraftWaveMediumResolver(new WaveMedium(343.0, 1.0, 0.0), Map.of(FrequencyMaterialClassifier.STONE, new WaveMedium(3000.0, 3.0, 0.0)), List.of());
            var wave = new MinecraftCombinedWavePath(new MinecraftMaterialPropagation(mock(ServerLevel.class)), resolver);
            var overlay = new MaterialPathOverlay();
            var candidate = new MinecraftRefractionCandidate();
            var solver = new WaveParallelPathSolver();
            var path = new WaveParallelPathSolver.Path();
            var owner = new WaveMaterialGeometry.ShipFrame(new Object(), pose);
            double[][] times = new double[3][SAMPLES], allocations = new double[3][SAMPLES];
            double[] sums = new double[3];
            ThreadMXBean bean = ManagementFactory.getThreadMXBean() instanceof ThreadMXBean value && value.isThreadAllocatedMemorySupported() && value.isThreadAllocatedMemoryEnabled() ? value : null;
            for (int warm = 0; warm < 8; warm++) for (int strategy = 0; strategy < 3; strategy++) evaluateOverlay(wave, overlay, candidate, solver, path, owner, normal, start, ends, distances, strategy);
            for (int sample = 0; sample < SAMPLES; sample++) for (int j = 0; j < 3; j++) {
                int strategy = (sample + j) % 3;
                long before = bean == null ? -1L : bean.getCurrentThreadAllocatedBytes();
                times[strategy][sample] = evaluateOverlay(wave, overlay, candidate, solver, path, owner, normal, start, ends, distances, strategy);
                long after = bean == null ? -1L : bean.getCurrentThreadAllocatedBytes();
                allocations[strategy][sample] = before < 0 || after < before ? Double.NaN : (after - before) / (double) (CASES * ROUNDS);
                sums[strategy] = checksum;
            }
            String[] names = {"EXISTING_WAVE", "INTERFACE_CAPTURE", "PARALLEL_SOLVE"};
            for (int strategy = 0; strategy < 3; strategy++) {
                Arrays.sort(times[strategy]);
                Arrays.sort(allocations[strategy]);
                System.out.printf(Locale.ROOT, "[SPECTRA-REFRACTION-CAPTURE] mode=rotatedOverlay strategy=%s medianNs=%.3f minNs=%.3f maxNs=%.3f bytesPerPath=%.3f checksum=%.12g%n", names[strategy], times[strategy][SAMPLES / 2], times[strategy][0], times[strategy][SAMPLES - 1], allocations[strategy][SAMPLES / 2], sums[strategy]);
            }
            assertEquals(sums[0], sums[1], Math.abs(sums[0]) * 1.0e-12);
        } finally {
            FrequencyMaterialRules.replaceOverrides(List.of());
        }
    }

    private static double evaluateOverlay(MinecraftCombinedWavePath wave, MaterialPathOverlay overlay, MinecraftRefractionCandidate candidate, WaveParallelPathSolver solver, WaveParallelPathSolver.Path path, WaveMaterialGeometry.ShipFrame owner, WavePathGeometry.Point normal, Vec3 start, Vec3[] ends, double[] distances, int strategy) {
        double sum = 0.0;
        long started = System.nanoTime();
        for (int round = 0; round < ROUNDS; round++) for (int i = 0; i < CASES; i++) {
            overlay.resetWithNormals();
            overlay.acceptWithLoss(FrequencyMaterialClassifier.AIR, 0.0, 1.0, 0, 0.0);
            int segment = overlay.addOrientedShip(FrequencyMaterialClassifier.STONE, 0.25, 0.75, 3.0, owner, normal, 0, Double.NaN);
            overlay.closeOrientedShip(segment, 0.75, normal, 0, Double.NaN);
            if (strategy == 0) sum += wave.factorSnapshotCombined(overlay, distances[i], FREQUENCY, true);
            else {
                sum += wave.factorSnapshotCombinedWithRefractionCandidate(overlay, start, ends[i], FREQUENCY, SPEED, true, candidate);
                if (strategy == 2) {
                    if (!candidate.chain().solveParallelInto(solver, path)) throw new AssertionError("Unsolved rotated refraction candidate");
                    sum += path.distance() + path.delaySeconds();
                }
            }
        }
        checksum = sum;
        return (System.nanoTime() - started) / (double) (CASES * ROUNDS);
    }

    private static void measure(boolean slab, boolean multiSection) {
        var level = mock(ServerLevel.class);
        var server = mock(MinecraftServer.class);
        var source = mock(ServerChunkCache.class);
        when(level.getServer()).thenReturn(server);
        when(server.isSameThread()).thenReturn(true);
        when(level.getChunkSource()).thenReturn(source);
        when(level.getMinBuildHeight()).thenReturn(-64);
        when(level.getMaxBuildHeight()).thenReturn(320);
        var states = new PalettedContainer<>(Block.BLOCK_STATE_REGISTRY, Blocks.AIR.defaultBlockState(), PalettedContainer.Strategy.SECTION_STATES);
        if (slab) for (int x = 4; x < 8; x++) for (int y = 0; y < 16; y++) for (int z = 0; z < 16; z++) states.set(x, y, z, Blocks.STONE.defaultBlockState());
        var section = mock(LevelChunkSection.class, withSettings().extraInterfaces(FrequencyMaterialSectionAccess.class));
        when(section.getStates()).thenReturn(states);
        when(section.hasOnlyAir()).thenReturn(!slab);
        var captured = FrequencyMaterialSectionSnapshot.capture(section);
        when(((FrequencyMaterialSectionAccess) section).spectra$materialSnapshot(server)).thenReturn(captured);
        var chunk = mock(LevelChunk.class);
        var sections = new LevelChunkSection[24];
        sections[8] = section;
        when(chunk.getSections()).thenReturn(sections);
        when(source.getChunkNow(0, 0)).thenReturn(chunk);
        if (multiSection) {
            when(source.getChunkNow(1, 0)).thenReturn(chunk);
            when(source.getChunkNow(2, 0)).thenReturn(chunk);
        }
        var builder = FrequencyMaterialWorldSnapshot.builder(level);
        var start = new Vec3(1.5, 65.5, 1.5);
        Vec3[] ends = new Vec3[CASES];
        double[] distances = new double[CASES];
        for (int i = 0; i < CASES; i++) {
            ends[i] = new Vec3(multiSection ? 44.5 : 12.5, 65.5 + (i % 8) * 0.25, 1.5 + (i / 8) * 0.375);
            distances[i] = start.distanceTo(ends[i]);
            builder.includePath(start, ends[i]);
        }
        var snapshot = builder.build();
        var resolver = new MinecraftWaveMediumResolver(new WaveMedium(343.0, 1.0, 0.0), Map.of(FrequencyMaterialClassifier.STONE, new WaveMedium(3000.0, 3.0, 0.0)), List.of());
        var wave = new MinecraftCombinedWavePath(new MinecraftMaterialPropagation(level), resolver);
        var candidate = new MinecraftRefractionCandidate();
        var solver = new WaveParallelPathSolver();
        var path = new WaveParallelPathSolver.Path();
        var fusedPath = new WaveParallelPathSolver.Path();
        var tiles = List.of(WaveMaterialGeometry.refresh(snapshot, 0, 64, 0, 15, 79, 15, null));
        for (int i = 0; i < CASES; i++) {
            double expected = wave.factorSnapshot(snapshot, start, ends[i], FREQUENCY, distances[i]);
            double actual = wave.factorSnapshotWithRefractionCandidate(snapshot, start, ends[i], FREQUENCY, distances[i], SPEED, candidate);
            assertEquals(expected, actual, 1.0e-12);
            assertTrue(candidate.chain().complete());
            assertEquals(slab ? 2 : 0, candidate.chain().boundaryCount());
            assertTrue(candidate.chain().solveParallelInto(solver, path));
            double fused = wave.factorSnapshotWithParallelRefraction(snapshot, start, ends[i], FREQUENCY, distances[i], SPEED, solver, fusedPath);
            assertEquals(actual, fused, 1.0e-12);
            assertEquals(path.count(), fusedPath.count());
            assertEquals(path.distance(), fusedPath.distance(), 1.0e-10);
            assertEquals(path.delaySeconds(), fusedPath.delaySeconds(), 1.0e-15);
            if (multiSection) assertNotNull(snapshot.uniformPathCell(start.x, start.y, start.z, ends[i].x, ends[i].y, ends[i].z));
        }
        int strategies = slab ? 6 : 5;
        for (int warm = 0; warm < 20; warm++) for (int strategy = 0; strategy < strategies; strategy++) evaluate(snapshot, wave, candidate, solver, path, tiles, start, ends, distances, strategy);
        double[][] times = new double[strategies][SAMPLES], allocations = new double[strategies][SAMPLES];
        double[] sums = new double[strategies];
        ThreadMXBean bean = ManagementFactory.getThreadMXBean() instanceof ThreadMXBean value && value.isThreadAllocatedMemorySupported() && value.isThreadAllocatedMemoryEnabled() ? value : null;
        for (int sample = 0; sample < SAMPLES; sample++) for (int j = 0; j < strategies; j++) {
            int strategy = (sample + j) % strategies;
            long before = bean == null ? -1L : bean.getCurrentThreadAllocatedBytes();
            times[strategy][sample] = evaluate(snapshot, wave, candidate, solver, path, tiles, start, ends, distances, strategy);
            long after = bean == null ? -1L : bean.getCurrentThreadAllocatedBytes();
            allocations[strategy][sample] = before < 0 || after < before ? Double.NaN : (after - before) / (double) (CASES * ROUNDS);
            sums[strategy] = checksum;
        }
        String[] names = {"ATTENUATION_ONLY", "EXISTING_WAVE", "INTERFACE_CAPTURE", "PARALLEL_SOLVE", "FUSED_SOLVE", "GEOMETRY_LOOKUP"};
        for (int strategy = 0; strategy < strategies; strategy++) {
            Arrays.sort(times[strategy]);
            Arrays.sort(allocations[strategy]);
            System.out.printf(Locale.ROOT, "[SPECTRA-REFRACTION-CAPTURE] mode=%s strategy=%s medianNs=%.3f minNs=%.3f maxNs=%.3f bytesPerPath=%.3f checksum=%.12g%n", slab ? "slab" : multiSection ? "multiAir" : "air", names[strategy], times[strategy][SAMPLES / 2], times[strategy][0], times[strategy][SAMPLES - 1], allocations[strategy][SAMPLES / 2], sums[strategy]);
        }
        assertEquals(sums[1], sums[2], Math.abs(sums[1]) * 1.0e-12);
        assertEquals(sums[3], sums[4], Math.abs(sums[3]) * 1.0e-12);
    }

    private static double evaluate(FrequencyMaterialWorldSnapshot snapshot, MinecraftCombinedWavePath wave, MinecraftRefractionCandidate candidate, WaveParallelPathSolver solver, WaveParallelPathSolver.Path path, List<WaveMaterialGeometry.CellGrid> tiles, Vec3 start, Vec3[] ends, double[] distances, int strategy) {
        double sum = 0.0;
        long started = System.nanoTime();
        for (int round = 0; round < ROUNDS; round++) for (int i = 0; i < CASES; i++) {
            if (strategy == 0) sum += FrequencyMaterialAttenuation.factorSnapshotFrequency(snapshot, start, ends[i], FREQUENCY, distances[i]);
            else if (strategy == 1) sum += wave.factorSnapshot(snapshot, start, ends[i], FREQUENCY, distances[i]);
            else if (strategy == 5) sum += WaveMaterialGeometry.matchesMaterialInterface(tiles, 1, 4.0, 4.0, ends[i].y, ends[i].z, FrequencyMaterialClassifier.AIR, FrequencyMaterialClassifier.STONE) ? 1.0 : 0.0;
            else if (strategy == 4) {
                sum += wave.factorSnapshotWithParallelRefraction(snapshot, start, ends[i], FREQUENCY, distances[i], SPEED, solver, path);
                if (!Double.isFinite(path.distance())) throw new AssertionError("Unsolved fused refraction path");
                sum += path.distance() + path.delaySeconds();
            } else {
                double factor = wave.factorSnapshotWithRefractionCandidate(snapshot, start, ends[i], FREQUENCY, distances[i], SPEED, candidate);
                sum += factor;
                if (strategy == 3) {
                    if (!candidate.chain().solveParallelInto(solver, path)) throw new AssertionError("Unsolved refraction candidate");
                    sum += path.distance() + path.delaySeconds();
                }
            }
        }
        checksum = sum;
        return (System.nanoTime() - started) / (double) (CASES * ROUNDS);
    }
}
