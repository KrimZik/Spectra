package com.krimzik.spectra.api.material;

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

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.withSettings;

class FrequencySableReceptionSnapshotFrequencyTest {
    private final ServerLevel level = mock(ServerLevel.class);
    private final MinecraftServer server = mock(MinecraftServer.class);
    private final ServerChunkCache source = mock(ServerChunkCache.class);

    @BeforeEach
    void setup() {
        when(level.getServer()).thenReturn(server);
        when(server.isSameThread()).thenReturn(true);
        when(level.getChunkSource()).thenReturn(source);
        when(level.getMinBuildHeight()).thenReturn(-64);
        when(level.getMaxBuildHeight()).thenReturn(320);
        FrequencyMaterialRules.replaceOverrides(List.of());
        FrequencyMaterialAttenuation.setEnabled(true);
    }

    @AfterEach
    void cleanup() {
        FrequencyMaterialRules.clearActiveFrequency();
        FrequencySableReceptionSnapshot.endStageProfiling();
        FrequencyMaterialAttenuation.setEnabled(false);
        FrequencyMaterialRules.replaceOverrides(List.of());
    }

    private void stoneChunk() {
        PalettedContainer<BlockState> states = new PalettedContainer<>(Block.BLOCK_STATE_REGISTRY, Blocks.AIR.defaultBlockState(), PalettedContainer.Strategy.SECTION_STATES);
        states.set(1, 0, 0, Blocks.STONE.defaultBlockState());

        LevelChunkSection section = mock(LevelChunkSection.class, withSettings().extraInterfaces(FrequencyMaterialSectionAccess.class));
        when(section.getStates()).thenReturn(states);
        when(section.hasOnlyAir()).thenReturn(false);
        when(section.getBlockState(anyInt(), anyInt(), anyInt())).thenAnswer(call -> states.get(call.getArgument(0), call.getArgument(1), call.getArgument(2)));

        FrequencyMaterialSectionAccess access = (FrequencyMaterialSectionAccess) section;
        when(access.spectra$materialSummary()).thenAnswer(call -> FrequencyMaterialSectionCache.create(section));
        AtomicReference<FrequencyMaterialSectionSnapshot> snapshot = new AtomicReference<>(FrequencyMaterialSectionSnapshot.capture(section));
        when(access.spectra$materialSnapshot(server)).thenAnswer(call -> snapshot.get());
        when(access.spectra$materialSnapshotCurrent(eq(server), any())).thenAnswer(call -> snapshot.get() == call.getArgument(1));

        LevelChunk owner = mock(LevelChunk.class);
        LevelChunkSection[] sections = new LevelChunkSection[24];
        sections[8] = section;
        when(owner.getSections()).thenReturn(sections);
        when(source.getChunkNow(0, 0)).thenReturn(owner);
    }

    @Test
    void equivalentBatchRowsRequireTheSameCapturedPaths() {
        stoneChunk();
        Vec3 receiver = new Vec3(2.5, 64.5, 0.5);
        Vec3 emitter = new Vec3(0.5, 64.5, 0.5);
        Vec3 other = new Vec3(0.5, 64.5, 1.5);
        var first = new FrequencySableReceptionSnapshot.BatchInput(receiver, List.of(emitter, other), List.of());
        var equivalent = new FrequencySableReceptionSnapshot.BatchInput(new Vec3(2.5, 64.5, 0.5), List.of(new Vec3(0.5, 64.5, 0.5), other), List.of());
        var reordered = new FrequencySableReceptionSnapshot.BatchInput(receiver, List.of(other, emitter), List.of());
        var movedReceiver = new FrequencySableReceptionSnapshot.BatchInput(new Vec3(Math.nextUp(2.5), 64.5, 0.5), List.of(emitter, other), List.of());
        var movedEmitter = new FrequencySableReceptionSnapshot.BatchInput(receiver, List.of(emitter, new Vec3(0.5, 64.5, Math.nextUp(1.5))), List.of());
        var snapshots = FrequencySableReceptionSnapshot.captureBatch(level, List.of(first, equivalent, reordered, movedReceiver, movedEmitter));
        assertTrue(snapshots.get(0).samePropagationInputs(snapshots.get(1)));
        assertTrue(snapshots.get(1).samePropagationInputs(snapshots.get(0)));
        for (int i = 2; i < snapshots.size(); i++) assertFalse(snapshots.get(0).samePropagationInputs(snapshots.get(i)));
        assertFalse(snapshots.get(0).samePropagationInputs(FrequencySableReceptionSnapshot.capture(level, receiver, List.of(emitter, other), List.of())));
        for (int path = 0; path < 2; path++) {
            assertEquals(Double.doubleToLongBits(snapshots.get(0).factor(path, 915e6, false, null)), Double.doubleToLongBits(snapshots.get(1).factor(path, 915e6, false, null)));
        }
    }

    @Test
    void requestedFrequencyDoesNotDependOnAmbientThreadContext() {
        FrequencyMaterialRules.replaceMaterials(List.of(), Map.of(
                FrequencyMaterialClassifier.STONE,
                new FrequencyMaterialRules.Properties(null, null, null,
                        new FrequencyMaterialFrequencyCurve(
                                new double[]{100_000_000.0, 10_000_000_000.0},
                                new double[]{0.5, 2.0}))));
        stoneChunk();

        Vec3 emitter = new Vec3(0.5, 64.5, 0.5);
        Vec3 receiver = new Vec3(2.5, 64.5, 0.5);
        FrequencySableReceptionSnapshot snapshot = FrequencySableReceptionSnapshot.capture(level, receiver, List.of(emitter), List.of());

        double low = FrequencyMaterialRules.amplitudeFactor(1.5);
        double high = FrequencyMaterialRules.amplitudeFactor(6.0);
        assertEquals(low, snapshot.factor(0, 100_000_000.0, false, null, 2.0), 1.0e-12);
        assertEquals(high, snapshot.factor(0, 10_000_000_000.0, false, null, 2.0), 1.0e-12);
        assertEquals(low, snapshot.factor(0, 100_000_000.0, false, null), 1.0e-12);

        FrequencyMaterialRules.activateFrequency(10_000_000_000.0);
        try {
            assertEquals(low, snapshot.factor(0, 100_000_000.0, false, null, 2.0), 1.0e-12);
        } finally {
            FrequencyMaterialRules.clearActiveFrequency();
        }

        assertTrue(snapshot.currentOnServer(List.of()));
    }
    @Test
    void stageSamplingPreservesFrequencyAttenuation() {
        FrequencyMaterialRules.replaceMaterials(List.of(), Map.of(FrequencyMaterialClassifier.STONE, new FrequencyMaterialRules.Properties(null, null, null, new FrequencyMaterialFrequencyCurve(new double[]{100_000_000.0, 10_000_000_000.0}, new double[]{0.5, 2.0}))));
        stoneChunk();

        Vec3 emitter = new Vec3(0.5, 64.5, 0.5);
        Vec3 receiver = new Vec3(2.5, 64.5, 0.5);
        FrequencySableReceptionSnapshot snapshot = FrequencySableReceptionSnapshot.capture(level, receiver, Collections.nCopies(256, emitter), List.of());

        double expected = FrequencyMaterialRules.amplitudeFactor(1.5);
        FrequencySableReceptionSnapshot.beginStageProfiling();
        String summary;

        try {
            for (int i = 0; i < 256; i++) {
                assertEquals(expected, snapshot.factor(i, 100_000_000.0, false, null, 2.0), 1.0e-12);
            }
        } finally {
            summary = FrequencySableReceptionSnapshot.endStageProfiling();
        }

        assertTrue(summary.contains("stride=256 samples=1 shipHits=0 noShip=1"));
    }

    @Test
    void reflectedStageSamplingPreservesSuppliedDistanceExactly() {
        stoneChunk();
        Vec3 emitter = new Vec3(0.5, 64.5, 0.5);
        Vec3 receiver = new Vec3(2.5, 64.5, 0.5);
        var snapshot = FrequencySableReceptionSnapshot.capture(level, receiver, Collections.nCopies(256, emitter), List.of());
        var resolver = new MinecraftWaveMediumResolver(new com.krimzik.spectra.propagation.WaveMedium(343.0, 1.0, 0.0), Map.of(FrequencyMaterialClassifier.STONE, new com.krimzik.spectra.propagation.WaveMedium(3000.0, 3.0, 0.0)), List.of());
        var wave = new MinecraftCombinedWavePath(new MinecraftMaterialPropagation(level), resolver);
        double distance = 2.125;
        double frequency = 915_000_000.0;
        double expected = snapshot.factor(0, frequency, true, wave, distance);
        assertTrue(Double.isFinite(expected));
        assertTrue(expected != snapshot.factor(0, frequency, true, wave, emitter.distanceTo(receiver)));
        assertEquals(Double.doubleToLongBits(expected), Double.doubleToLongBits(snapshot.sampleFactor(0, frequency, true, wave, distance).factor()));
        var traversal = FrequencyMaterialAttenuation.sampleSnapshotPath(() -> snapshot.factor(0, frequency, true, wave, distance));
        assertEquals(Double.doubleToLongBits(expected), Double.doubleToLongBits(traversal.factor()));
        FrequencySableReceptionSnapshot.beginStageProfiling();
        String summary;
        try {
            for (int i = 0; i < 256; i++) {
                assertEquals(Double.doubleToLongBits(expected), Double.doubleToLongBits(snapshot.factor(i, frequency, true, wave, distance)));
            }
        } finally {
            summary = FrequencySableReceptionSnapshot.endStageProfiling();
        }
        assertTrue(summary.contains("stride=256 samples=1 shipHits=0 noShip=1"));
    }
}
