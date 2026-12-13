package com.krimzik.spectra.api.material;

import com.krimzik.spectra.math.WaveParallelPathSolver;
import com.krimzik.spectra.propagation.WaveMedium;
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
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class MinecraftRefractionTraversalOptimizationTest {
    private static final double FREQUENCY = 915_000_000.0;
    private static final double SPEED = 299_792_458.0;
    private final ServerLevel level = mock(ServerLevel.class);
    private final MinecraftServer server = mock(MinecraftServer.class);
    private final ServerChunkCache source = mock(ServerChunkCache.class);
    private boolean enabled;

    @BeforeEach
    void setup() {
        enabled = FrequencyMaterialAttenuation.enabled();

        when(level.getServer()).thenReturn(server);
        when(server.isSameThread()).thenReturn(true);
        when(level.getChunkSource()).thenReturn(source);
        when(level.getMinBuildHeight()).thenReturn(-64);
        when(level.getMaxBuildHeight()).thenReturn(320);
        FrequencyMaterialAttenuation.setEnabled(true);
        FrequencyMaterialRules.replaceMaterials(List.of(), Map.of(FrequencyMaterialClassifier.AIR, new FrequencyMaterialRules.Properties(0.02, null, null, new FrequencyMaterialFrequencyCurve(new double[]{1.0e8, 1.0e10}, new double[]{1.2, 1.8}), 0.75), FrequencyMaterialClassifier.STONE, new FrequencyMaterialRules.Properties(2.0, null, 3.0, new FrequencyMaterialFrequencyCurve(new double[]{1.0e8, 1.0e10}, new double[]{0.5, 2.0}), 0.5)));
    }

    @AfterEach
    void cleanup() {
        FrequencyMaterialAttenuation.endTraversalStats();
        FrequencyMaterialAttenuation.setEnabled(enabled);
        FrequencyMaterialRules.replaceOverrides(List.of());
    }

    private MinecraftCombinedWavePath wave() {
        var resolver = new MinecraftWaveMediumResolver(new WaveMedium(343.0, 1.0, 0.0), Map.of(FrequencyMaterialClassifier.STONE, new WaveMedium(3000.0, 3.0, 0.0)), List.of());
        return new MinecraftCombinedWavePath(new MinecraftMaterialPropagation(level), resolver);
    }

    private FrequencyMaterialWorldSnapshot snapshot(int axis, int chunkX, int chunkZ) {
        var states = new PalettedContainer<>(Block.BLOCK_STATE_REGISTRY, Blocks.AIR.defaultBlockState(), PalettedContainer.Strategy.SECTION_STATES);
        if (axis != 0) {
            for (int y = 0; y < 16; y++) for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) {
                int layer = axis == 1 ? x : axis == 2 ? y : z;
                if (axis == 8 ? x == 4 && y == 5 && z == 6 : axis == 16 || layer >= 4 && layer < 8) states.set(x, y, z, Blocks.STONE.defaultBlockState());
            }
        }
        var section = mock(LevelChunkSection.class, withSettings().extraInterfaces(FrequencyMaterialSectionAccess.class));
        when(section.getStates()).thenReturn(states);
        when(section.hasOnlyAir()).thenReturn(axis == 0);
        var captured = FrequencyMaterialSectionSnapshot.capture(section);
        when(((FrequencyMaterialSectionAccess) section).spectra$materialSnapshot(server)).thenReturn(captured);
        var owner = mock(LevelChunk.class);
        var sections = new LevelChunkSection[24];
        sections[8] = section;
        when(owner.getSections()).thenReturn(sections);
        when(source.getChunkNow(chunkX, chunkZ)).thenReturn(owner);
        return FrequencyMaterialWorldSnapshot.builder(level).includePath(new Vec3(chunkX * 16 + 0.25, 64.25, chunkZ * 16 + 0.25), new Vec3(chunkX * 16 + 15.75, 79.75, chunkZ * 16 + 15.75)).build();
    }

    private void compare(FrequencyMaterialWorldSnapshot snapshot, MinecraftCombinedWavePath wave, MinecraftRefractionCandidate fast, MinecraftRefractionCandidate reference, Vec3 start, Vec3 end) {
        double distance = start.distanceTo(end);
        double actual = wave.factorSnapshotWithRefractionCandidate(snapshot, start, end, FREQUENCY, distance, SPEED, fast);
        double expected = FrequencyMaterialAttenuation.sampleSnapshotPath(() -> wave.factorSnapshotWithRefractionCandidate(snapshot, start, end, FREQUENCY, distance, SPEED, reference)).factor();
        assertEquals(expected, actual, 1.0e-12);
        assertEquals(expected, wave.factorSnapshot(snapshot, start, end, FREQUENCY), 1.0e-12);
        double attenuation = FrequencyMaterialAttenuation.factorSnapshotFrequency(snapshot, start, end, FREQUENCY, distance);
        double referenceAttenuation = FrequencyMaterialAttenuation.sampleSnapshotPath(() -> FrequencyMaterialAttenuation.factorSnapshotFrequency(snapshot, start, end, FREQUENCY, distance)).factor();
        assertEquals(referenceAttenuation, attenuation, 1.0e-12);
        assertEquals(reference.chain().complete(), fast.chain().complete());
        assertTrue(fast.chain().complete());
        assertEquals(reference.chain().parallel(), fast.chain().parallel());
        int count = reference.chain().boundaryCount();
        assertEquals(count, fast.chain().boundaryCount());
        for (int i = 0; i < count; i++) {
            assertEquals(reference.chain().fraction(i), fast.chain().fraction(i), 1.0e-12);
            assertEquals(reference.chain().enteredAxes(i), fast.chain().enteredAxes(i));
            assertEquals(reference.materialBefore(i), fast.materialBefore(i));
            assertEquals(reference.materialAfter(i), fast.materialAfter(i));
        }
        for (int i = 0; i <= count; i++) assertEquals(reference.chain().speed(i), fast.chain().speed(i), 0.0);
        var solver = new WaveParallelPathSolver();
        var expectedPath = new WaveParallelPathSolver.Path();
        var actualPath = new WaveParallelPathSolver.Path();
        double fused = wave.factorSnapshotWithParallelRefraction(snapshot, start, end, FREQUENCY, distance, SPEED, solver, actualPath);
        if (reference.chain().solveParallelInto(solver, expectedPath)) {
            assertEquals(expected, fused, 1.0e-12);
            assertEquals(expectedPath.count(), actualPath.count());
            assertEquals(expectedPath.distance(), actualPath.distance(), 1.0e-10);
            assertEquals(expectedPath.delaySeconds(), actualPath.delaySeconds(), 1.0e-15);
            for (int i = 0; i < expectedPath.count(); i++) {
                assertEquals(expectedPath.x(i), actualPath.x(i), 1.0e-10);
                assertEquals(expectedPath.y(i), actualPath.y(i), 1.0e-10);
                assertEquals(expectedPath.z(i), actualPath.z(i), 1.0e-10);
            }
        } else {
            assertTrue(Double.isNaN(fused));
            assertEquals(0, actualPath.count());
            assertTrue(Double.isNaN(actualPath.distance()));
        }
    }

    @Test
    void uniformSectionsRetainFrequencyLossAndConfiguredSpeeds() {
        var wave = wave();
        var fast = new MinecraftRefractionCandidate();
        var reference = new MinecraftRefractionCandidate();
        var start = new Vec3(-14.5, 65.5, -14.5);
        var end = new Vec3(-3.5, 74.5, -3.5);
        for (int axis : new int[]{0, 16}) {
            var snapshot = snapshot(axis, -1, -1);
            assertNotNull(snapshot.uniformCell(snapshot.sameSection(start.x, start.y, start.z, end.x, end.y, end.z)));
            compare(snapshot, wave, fast, reference, start, end);
            assertFalse(fast.chain().requiresRefraction());
            assertEquals(SPEED * (axis == 0 ? 0.75 : 0.5), fast.chain().speed(0), 0.0);
            double withoutDistance = wave.factorSnapshotWithRefractionCandidate(snapshot, start, end, FREQUENCY, Double.NaN, SPEED, fast);
            assertEquals(wave.factorSnapshot(snapshot, start, end, FREQUENCY), withoutDistance, 1.0e-12);
            var path = new WaveParallelPathSolver.Path();
            assertTrue(fast.chain().solveParallelInto(new WaveParallelPathSolver(), path));
            assertEquals(start.distanceTo(end) / fast.chain().speed(0), path.delaySeconds(), 1.0e-15);
        }
    }

    @Test
    void planarSectionsMatchOriginalTraversalInBothDirections() {
        var wave = wave();
        var fast = new MinecraftRefractionCandidate();
        var reference = new MinecraftRefractionCandidate();
        var random = new Random(8419);
        for (int axis : new int[]{1, 2, 4}) {
            var snapshot = snapshot(axis, -1, -1);
            var section = snapshot.sameSection(-15.5, 64.5, -15.5, -0.5, 79.5, -0.5);
            assertNotNull(section);
            var layers = snapshot.layerRuns(section);
            assertNotNull(layers);
            assertEquals(axis, layers.axis);
            assertSame(layers, snapshot.layerRuns(section));
            for (int i = 0; i < 500; i++) {
                var start = new Vec3(-15.9 + random.nextDouble() * 15.8, 64.1 + random.nextDouble() * 15.8, -15.9 + random.nextDouble() * 15.8);
                var end = new Vec3(-15.9 + random.nextDouble() * 15.8, 64.1 + random.nextDouble() * 15.8, -15.9 + random.nextDouble() * 15.8);
                compare(snapshot, wave, fast, reference, start, end);
                compare(snapshot, wave, fast, reference, end, start);
            }
        }
    }

    @Test
    void nonplanarGeometryAndCornerCrossingsUseOriginalTraversal() {
        var wave = wave();
        var fast = new MinecraftRefractionCandidate();
        var reference = new MinecraftRefractionCandidate();
        var snapshot = snapshot(8, 0, 0);
        var section = snapshot.sameSection(0.5, 64.5, 0.5, 15.5, 79.5, 15.5);
        assertNull(snapshot.layerRuns(section));
        compare(snapshot, wave, fast, reference, new Vec3(0.5, 69.5, 6.5), new Vec3(12.5, 69.5, 6.5));
        snapshot = snapshot(1, 0, 0);
        compare(snapshot, wave, fast, reference, new Vec3(0.5, 64.5, 0.5), new Vec3(12.5, 76.5, 12.5));
        compare(snapshot, wave, fast, reference, new Vec3(8.0, 66.5, 1.5), new Vec3(1.5, 66.5, 1.5));
    }

    @Test
    void uniformShortcutCannotReuseUncapturedOrUnloadedSections() {
        var wave = wave();
        var candidate = new MinecraftRefractionCandidate();
        var start = new Vec3(1.5, 65.5, 1.5);
        var end = new Vec3(12.5, 65.5, 1.5);
        var snapshot = snapshot(0, 0, 0);
        assertTrue(Double.isFinite(wave.factorSnapshotWithRefractionCandidate(snapshot, start, end, FREQUENCY, Double.NaN, SPEED, candidate)));
        assertTrue(candidate.chain().complete());
        assertNull(snapshot.sameSection(17.5, 65.5, 1.5, 22.5, 65.5, 1.5));
        var unloaded = FrequencyMaterialWorldSnapshot.builder(level).includePath(new Vec3(17.5, 65.5, 1.5), new Vec3(22.5, 65.5, 1.5)).build();
        assertTrue(Double.isNaN(wave.factorSnapshotWithRefractionCandidate(unloaded, new Vec3(17.5, 65.5, 1.5), new Vec3(22.5, 65.5, 1.5), FREQUENCY, Double.NaN, SPEED, candidate)));
        assertFalse(candidate.chain().complete());
    }

    @Test
    void uniformPathsAcrossChunksAndVerticalSectionsMatchTraversal() {
        var wave = wave();
        var fast = new MinecraftRefractionCandidate();
        var reference = new MinecraftRefractionCandidate();
        for (int x = -1; x <= 1; x++) snapshot(0, x, -1);
        var start = new Vec3(-14.5, 65.5, -14.5);
        var end = new Vec3(30.5, 86.25, -2.75);
        var snapshot = FrequencyMaterialWorldSnapshot.builder(level).includePath(start, end).build();
        assertNotNull(snapshot.uniformPathCell(start.x, start.y, start.z, end.x, end.y, end.z));
        compare(snapshot, wave, fast, reference, start, end);
        compare(snapshot, wave, fast, reference, end, start);
        assertEquals(SPEED * 0.75, fast.chain().speed(0), 0.0);
    }

    @Test
    void uniformProofRejectsDifferentOrMissingMiddleSections() {
        var wave = wave();
        var candidate = new MinecraftRefractionCandidate();
        var reference = new MinecraftRefractionCandidate();
        var solver = new WaveParallelPathSolver();
        var path = new WaveParallelPathSolver.Path();
        snapshot(0, 0, 0);
        snapshot(16, 1, 0);
        snapshot(0, 2, 0);
        var start = new Vec3(1.5, 65.5, 1.5);
        var end = new Vec3(44.5, 67.5, 4.5);
        var snapshot = FrequencyMaterialWorldSnapshot.builder(level).includePath(start, end).build();
        assertNull(snapshot.uniformPathCell(start.x, start.y, start.z, end.x, end.y, end.z));
        compare(snapshot, wave, candidate, reference, start, end);
        assertEquals(2, candidate.chain().boundaryCount());
        assertTrue(Double.isFinite(wave.factorSnapshotWithParallelRefraction(snapshot, start, end, FREQUENCY, Double.NaN, SPEED, solver, path)));
        when(source.getChunkNow(1, 0)).thenReturn(null);
        snapshot = FrequencyMaterialWorldSnapshot.builder(level).includePath(start, end).build();
        assertNull(snapshot.uniformPathCell(start.x, start.y, start.z, end.x, end.y, end.z));
        assertTrue(Double.isNaN(wave.factorSnapshotWithParallelRefraction(snapshot, start, end, FREQUENCY, Double.NaN, SPEED, solver, path)));
        assertEquals(0, path.count());
        assertTrue(Double.isNaN(path.distance()));
    }

    @Test
    void fusedPathClearsPreviousSolutionWhenNormalsAreNotParallel() {
        var wave = wave();
        var solver = new WaveParallelPathSolver();
        var path = new WaveParallelPathSolver.Path();
        var candidate = new MinecraftRefractionCandidate();
        var slab = snapshot(1, 0, 0);
        assertTrue(Double.isFinite(wave.factorSnapshotWithParallelRefraction(slab, new Vec3(1.5, 65.5, 1.5), new Vec3(12.5, 67.5, 2.5), FREQUENCY, Double.NaN, SPEED, solver, path)));
        assertEquals(2, path.count());
        var block = snapshot(8, 0, 0);
        var start = new Vec3(3.5, 69.25, 6.5);
        var end = new Vec3(5.5, 70.75, 6.5);
        assertTrue(Double.isFinite(wave.factorSnapshotWithRefractionCandidate(block, start, end, FREQUENCY, Double.NaN, SPEED, candidate)));
        assertEquals(2, candidate.chain().boundaryCount());
        assertFalse(candidate.chain().parallel());
        assertTrue(Double.isNaN(wave.factorSnapshotWithParallelRefraction(block, start, end, FREQUENCY, Double.NaN, SPEED, solver, path)));
        assertEquals(0, path.count());
        assertTrue(Double.isNaN(path.distance()));
    }

    @Test
    void fusedCoefficientsRespectFrequencySpeedAndProfileReload() {
        var wave = wave();
        var candidate = new MinecraftRefractionCandidate();
        var solver = new WaveParallelPathSolver();
        var expected = new WaveParallelPathSolver.Path();
        var actual = new WaveParallelPathSolver.Path();
        var snapshot = snapshot(1, 0, 0);
        var start = new Vec3(1.5, 65.5, 1.5);
        var end = new Vec3(12.5, 67.5, 2.5);
        for (double frequency : new double[]{FREQUENCY, FREQUENCY * 2.0, FREQUENCY}) for (double speed : new double[]{SPEED, 343.0, SPEED}) {
            double factor = wave.factorSnapshotWithRefractionCandidate(snapshot, start, end, frequency, Double.NaN, speed, candidate);
            assertTrue(candidate.chain().solveParallelInto(solver, expected));
            assertEquals(factor, wave.factorSnapshotWithParallelRefraction(snapshot, start, end, frequency, Double.NaN, speed, solver, actual), 1.0e-12);
            assertEquals(expected.distance(), actual.distance(), 1.0e-10);
            assertEquals(expected.delaySeconds(), actual.delaySeconds(), 1.0e-12);
        }
        FrequencyMaterialRules.replaceMaterials(List.of(), Map.of(FrequencyMaterialClassifier.STONE, new FrequencyMaterialRules.Properties(4.0, null, 1.0, null, 0.8)));
        snapshot = snapshot(1, 0, 0);
        compare(snapshot, wave, candidate, new MinecraftRefractionCandidate(), start, end);
    }

    @Test
    void mediumReuseInvalidatesAfterMaterialReload() {
        var wave = wave();
        var candidate = new MinecraftRefractionCandidate();
        var start = new Vec3(1.5, 65.5, 1.5);
        var end = new Vec3(12.5, 65.5, 1.5);
        var snapshot = snapshot(1, 0, 0);
        double before = wave.factorSnapshotWithRefractionCandidate(snapshot, start, end, FREQUENCY, Double.NaN, SPEED, candidate);
        var curve = new FrequencyMaterialFrequencyCurve(new double[]{1.0e8, 1.0e10}, new double[]{0.5, 2.0});
        FrequencyMaterialRules.replaceMaterials(List.of(), Map.of(FrequencyMaterialClassifier.STONE, new FrequencyMaterialRules.Properties(2.0, null, 1.0, curve, 0.5)));
        snapshot = snapshot(1, 0, 0);
        double after = wave.factorSnapshotWithRefractionCandidate(snapshot, start, end, FREQUENCY, Double.NaN, SPEED, candidate);
        double expected = wave().factorSnapshot(snapshot, start, end, FREQUENCY);
        assertEquals(expected, after, 1.0e-12);
        assertNotEquals(before, after);
    }
}
