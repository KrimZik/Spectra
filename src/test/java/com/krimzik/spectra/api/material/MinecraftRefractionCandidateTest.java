package com.krimzik.spectra.api.material;

import com.google.gson.JsonParser;
import com.krimzik.spectra.math.WaveParallelPathSolver;
import com.krimzik.spectra.propagation.WaveMedium;
import dev.ryanhcode.sable.companion.SubLevelAccess;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.util.profiling.ProfilerFiller;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static com.krimzik.spectra.propagation.geometry.MaterialBoundaryScanner.X_AXIS;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class MinecraftRefractionCandidateTest {
    private static final ResourceLocation AIR = FrequencyMaterialClassifier.AIR;
    private static final ResourceLocation STONE = FrequencyMaterialClassifier.STONE;
    private static final double SIGNAL_SPEED = 299_792_458.0;
    private static final double FREQUENCY = 915_000_000.0;

    @AfterEach
    void cleanup() {
        FrequencyMaterialRules.clearCapturedFrequencyProfiles();
        FrequencyMaterialRules.replaceOverrides(List.of());
    }

    private static MinecraftCombinedWavePath wave() {
        var resolver = new MinecraftWaveMediumResolver(new WaveMedium(343.0, 1.0, 0.0), Map.of(STONE, new WaveMedium(3000.0, 3.0, 0.0)), List.of());
        return new MinecraftCombinedWavePath(new MinecraftMaterialPropagation(mock(ServerLevel.class)), resolver);
    }

    private static FrequencyMaterialWorldSnapshot snapshot() {
        var snapshot = mock(FrequencyMaterialWorldSnapshot.class);
        when(snapshot.enabled()).thenReturn(true);
        when(snapshot.minY()).thenReturn(0);
        when(snapshot.maxY()).thenReturn(256);
        return snapshot;
    }

    private static void section(FrequencyMaterialWorldSnapshot snapshot, int x, ResourceLocation material, double loss) {
        var chunk = mock(FrequencyMaterialWorldSnapshot.Chunk.class);
        var section = mock(FrequencyMaterialSectionSnapshot.class);
        when(snapshot.chunk(x, 0)).thenReturn(chunk);
        when(chunk.loaded()).thenReturn(true);
        when(chunk.section(4)).thenReturn(section);
        when(section.sectionMaterial()).thenReturn(material);
        when(section.sectionLoss()).thenReturn(loss);
        when(section.sectionProfileIndex()).thenReturn(0);
    }

    @Test
    void materialSpeedDefaultsToSignalSpeedRatherThanAcousticImpedanceDefaults() {
        FrequencyMaterialRules.replaceOverrides(List.of());
        var snapshot = snapshot();
        section(snapshot, 0, AIR, 0.0);
        section(snapshot, 1, STONE, 3.0);
        Vec3 start = new Vec3(4.5, 66.5, 2.5);
        Vec3 end = new Vec3(20.5, 66.5, 10.5);
        var wave = wave();
        var candidate = new MinecraftRefractionCandidate();
        assertEquals(wave.factorSnapshot(snapshot, start, end, FREQUENCY), wave.factorSnapshotWithRefractionCandidate(snapshot, start, end, FREQUENCY, start.distanceTo(end), SIGNAL_SPEED, candidate), 1.0e-15);
        assertTrue(candidate.chain().complete());
        assertFalse(candidate.chain().requiresRefraction());
        assertEquals(SIGNAL_SPEED, candidate.chain().speed(0), 0.0);
    }

    @Test
    void attenuationTraversalCapturesParallelMaterialChain() {
        FrequencyMaterialRules.replaceMaterials(List.of(), Map.of(STONE, new FrequencyMaterialRules.Properties(null, null, null, null, 0.5)));
        var snapshot = snapshot();
        section(snapshot, 0, AIR, 0.0);
        section(snapshot, 1, STONE, 3.0);
        section(snapshot, 2, AIR, 0.0);
        Vec3 start = new Vec3(4.5, 66.5, 2.5);
        Vec3 end = new Vec3(36.5, 66.5, 10.5);
        var wave = wave();
        var candidate = new MinecraftRefractionCandidate();
        double expected = wave.factorSnapshot(snapshot, start, end, FREQUENCY);
        clearInvocations(snapshot);
        double actual = wave.factorSnapshotWithRefractionCandidate(snapshot, start, end, FREQUENCY, start.distanceTo(end), SIGNAL_SPEED, candidate);
        assertEquals(expected, actual, 1.0e-15);
        verify(snapshot, times(1)).chunk(0, 0);
        verify(snapshot, times(1)).chunk(1, 0);
        verify(snapshot, times(1)).chunk(2, 0);
        assertTrue(candidate.chain().complete());
        assertTrue(candidate.chain().parallel());
        assertEquals(2, candidate.chain().boundaryCount());
        assertEquals(X_AXIS, candidate.chain().enteredAxes(0));
        assertEquals(X_AXIS, candidate.chain().enteredAxes(1));
        assertEquals(11.5 / 32, candidate.chain().fraction(0), 1.0e-15);
        assertEquals(27.5 / 32, candidate.chain().fraction(1), 1.0e-15);
        assertEquals(SIGNAL_SPEED * 0.5, candidate.chain().speed(1), 0.0);
        var path = new WaveParallelPathSolver.Path();
        assertTrue(candidate.chain().solveParallelInto(new WaveParallelPathSolver(), path));
        assertEquals(16.0, path.x(0), 1.0e-12);
        assertEquals(32.0, path.x(1), 1.0e-12);
    }

    @Test
    void incompleteSnapshotInvalidatesReusableCandidate() {
        FrequencyMaterialRules.replaceMaterials(List.of(), Map.of(STONE, new FrequencyMaterialRules.Properties(null, null, null, null, 0.5)));
        var snapshot = snapshot();
        section(snapshot, 0, AIR, 0.0);
        section(snapshot, 1, STONE, 3.0);
        Vec3 start = new Vec3(4.5, 66.5, 2.5);
        Vec3 end = new Vec3(20.5, 66.5, 10.5);
        var wave = wave();
        var candidate = new MinecraftRefractionCandidate();
        assertTrue(Double.isFinite(wave.factorSnapshotWithRefractionCandidate(snapshot, start, end, FREQUENCY, start.distanceTo(end), SIGNAL_SPEED, candidate)));
        assertTrue(candidate.chain().complete());
        var unloaded = mock(FrequencyMaterialWorldSnapshot.Chunk.class);
        when(snapshot.chunk(1, 0)).thenReturn(unloaded);
        assertTrue(Double.isNaN(wave.factorSnapshotWithRefractionCandidate(snapshot, start, end, FREQUENCY, start.distanceTo(end), SIGNAL_SPEED, candidate)));
        assertFalse(candidate.chain().complete());
        assertEquals(0, candidate.chain().boundaryCount());
        when(snapshot.chunk(1, 0)).thenThrow(new IllegalStateException("Material chunk was not captured"));
        assertThrows(IllegalStateException.class, () -> wave.factorSnapshotWithRefractionCandidate(snapshot, start, end, FREQUENCY, start.distanceTo(end), SIGNAL_SPEED, candidate));
        assertFalse(candidate.chain().complete());
    }

    @Test
    void combinedShipBoundarySpeedsAreCapturedWithoutInventingNormals() {
        FrequencyMaterialRules.replaceMaterials(List.of(), Map.of(STONE, new FrequencyMaterialRules.Properties(null, null, null, null, 0.5)));
        MaterialPathOverlay overlay = new MaterialPathOverlay();
        overlay.acceptWithLoss(AIR, 0.0, 1.0, 0, 0.0);
        overlay.accept(mock(SubLevelAccess.class), STONE, 0.25, 0.75, X_AXIS, 3.0);
        Vec3 start = new Vec3(0, 66, 0);
        Vec3 end = new Vec3(8, 66, 4);
        var wave = wave();
        var candidate = new MinecraftRefractionCandidate();
        assertEquals(wave.factorSnapshotCombined(overlay, start.distanceTo(end), FREQUENCY, true), wave.factorSnapshotCombinedWithRefractionCandidate(overlay, start, end, FREQUENCY, SIGNAL_SPEED, true, candidate), 1.0e-15);
        assertTrue(candidate.chain().complete());
        assertEquals(2, candidate.chain().boundaryCount());
        assertEquals(0, candidate.chain().enteredAxes(0));
        assertEquals(0, candidate.chain().enteredAxes(1));
        assertFalse(candidate.chain().parallel());
    }

    @Test
    void transitionCaptureMatchesFullTraversalAndProfiledTraversal() {
        FrequencyMaterialRules.replaceMaterials(List.of(), Map.of(STONE, new FrequencyMaterialRules.Properties(null, null, null, null, 0.5)));
        var snapshot = snapshot();
        for (int i = 0; i < 6; i++) section(snapshot, i, i == 2 || i == 3 ? STONE : AIR, i == 2 || i == 3 ? 3.0 : 0.0);
        var start = new Vec3(4.5, 66.5, 2.5);
        var end = new Vec3(84.5, 66.5, 10.5);
        double distance = start.distanceTo(end);
        var wave = wave();
        var actual = new MinecraftRefractionCandidate();
        var expected = new MinecraftRefractionCandidate();
        var consumer = expected.begin(start, end, SIGNAL_SPEED, (material, from, to, axes) -> {}, true);
        assertTrue(Double.isFinite(FrequencyMaterialAttenuation.factorSnapshotWithMaterials(snapshot, start, end, consumer, distance, FREQUENCY)));
        expected.finish(true);
        double baseline = wave.factorSnapshot(snapshot, start, end, FREQUENCY, distance);
        assertEquals(baseline, wave.factorSnapshotWithRefractionCandidate(snapshot, start, end, FREQUENCY, distance, SIGNAL_SPEED, actual), 1.0e-15);
        assertSameChain(expected, actual);
        var sample = FrequencyMaterialAttenuation.sampleSnapshotPath(() -> wave.factorSnapshotWithRefractionCandidate(snapshot, start, end, FREQUENCY, distance, SIGNAL_SPEED, actual));
        assertEquals(baseline, sample.factor(), 1.0e-15);
        assertSameChain(expected, actual);
    }

    private static void assertSameChain(MinecraftRefractionCandidate expected, MinecraftRefractionCandidate actual) {
        assertTrue(expected.chain().complete());
        assertTrue(actual.chain().complete());
        assertEquals(expected.chain().boundaryCount(), actual.chain().boundaryCount());
        assertEquals(expected.chain().parallel(), actual.chain().parallel());
        for (int i = 0; i < expected.chain().boundaryCount(); i++) {
            assertEquals(expected.chain().fraction(i), actual.chain().fraction(i), 0.0);
            assertEquals(expected.chain().enteredAxes(i), actual.chain().enteredAxes(i));
            assertEquals(expected.materialBefore(i), actual.materialBefore(i));
            assertEquals(expected.materialAfter(i), actual.materialAfter(i));
        }
        for (int i = 0; i <= expected.chain().boundaryCount(); i++) assertEquals(expected.chain().speed(i), actual.chain().speed(i), 0.0);
    }

    @Test
    void uniformRunsPreserveConfiguredSpeedAndResetAfterUnloadedChunk() {
        FrequencyMaterialRules.replaceMaterials(List.of(), Map.of(AIR, new FrequencyMaterialRules.Properties(null, null, null, null, 0.75)));
        var snapshot = snapshot();
        section(snapshot, 0, AIR, 0.0);
        section(snapshot, 1, AIR, 0.0);
        var start = new Vec3(4.5, 66.5, 2.5);
        var candidate = new MinecraftRefractionCandidate();
        var wave = wave();
        var solver = new WaveParallelPathSolver();
        var path = new WaveParallelPathSolver.Path();
        for (var end : List.of(new Vec3(8.5, 66.5, 10.5), new Vec3(20.5, 66.5, 10.5))) {
            assertEquals(1.0, wave.factorSnapshotWithRefractionCandidate(snapshot, start, end, FREQUENCY, start.distanceTo(end), SIGNAL_SPEED, candidate), 0.0);
            assertTrue(candidate.chain().complete());
            assertFalse(candidate.chain().requiresRefraction());
            assertEquals(SIGNAL_SPEED * 0.75, candidate.chain().speed(0), 0.0);
            assertTrue(candidate.chain().solveParallelInto(solver, path));
            assertEquals(start.distanceTo(end) / (SIGNAL_SPEED * 0.75), path.delaySeconds(), 1.0e-15);
        }
        when(snapshot.chunk(1, 0)).thenReturn(mock(FrequencyMaterialWorldSnapshot.Chunk.class));
        var end = new Vec3(20.5, 66.5, 10.5);
        assertTrue(Double.isNaN(wave.factorSnapshotWithRefractionCandidate(snapshot, start, end, FREQUENCY, start.distanceTo(end), SIGNAL_SPEED, candidate)));
        assertFalse(candidate.chain().solveParallelInto(solver, path));
        assertTrue(Double.isNaN(path.distance()));
    }

    @Test
    void reloadCapturesAbsoluteAndRelativeSpeedsForWorkers() {
        var listener = new FrequencyMaterialData();
        var resources = mock(ResourceManager.class);
        var profiler = mock(ProfilerFiller.class);
        listener.apply(Map.of(ResourceLocation.parse("spectra:stone_speed"), JsonParser.parseString("{\"material\":\"spectra:stone\",\"speed_factor\":0.5}")), resources, profiler);
        assertEquals(SIGNAL_SPEED * 0.5, FrequencyMaterialRules.captureRefractionSpeeds().speed(STONE, SIGNAL_SPEED), 0.0);
        assertEquals(343.0 * 0.5, FrequencyMaterialRules.captureRefractionSpeeds().speed(STONE, 343.0), 0.0);
        var captured = FrequencyMaterialRules.captureFrequencyProfiles();
        listener.apply(Map.of(ResourceLocation.parse("spectra:stone_speed"), JsonParser.parseString("{\"material\":\"spectra:stone\",\"speed_mps\":1200}")), resources, profiler);
        assertEquals(1200.0, FrequencyMaterialRules.captureRefractionSpeeds().speed(STONE, SIGNAL_SPEED), 0.0);
        FrequencyMaterialRules.useCapturedFrequencyProfiles(captured);
        assertEquals(SIGNAL_SPEED * 0.5, FrequencyMaterialRules.captureRefractionSpeeds().speed(STONE, SIGNAL_SPEED), 0.0);
        assertEquals(SIGNAL_SPEED, FrequencyMaterialRules.captureRefractionSpeeds().speed(AIR, SIGNAL_SPEED), 0.0);
        FrequencyMaterialRules.clearCapturedFrequencyProfiles();
        assertEquals(1200.0, FrequencyMaterialRules.captureRefractionSpeeds().speed(STONE, SIGNAL_SPEED), 0.0);
        assertThrows(IllegalArgumentException.class, () -> listener.apply(Map.of(ResourceLocation.parse("spectra:invalid"), JsonParser.parseString("{\"material\":\"spectra:stone\",\"speed_factor\":0.5,\"speed_mps\":1200}")), resources, profiler));
        assertThrows(IllegalArgumentException.class, () -> new FrequencyMaterialRules.Properties(null, null, null, null, 0.0));
    }
}
