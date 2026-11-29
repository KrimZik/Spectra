package com.krimzik.spectra.api.material;

import com.krimzik.spectra.propagation.WaveMedium;
import net.minecraft.resources.ResourceLocation;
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
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class FrequencyMaterialFrequencyRuntimeTest {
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
        FrequencyMaterialRules.setEnvironmentLoss(0.0, 0.5);
        FrequencyMaterialAttenuation.setEnabled(true);
    }

    @AfterEach
    void cleanup() {
        FrequencyMaterialRules.clearActiveFrequency();
        FrequencyMaterialAttenuation.setEnabled(false);
        FrequencyMaterialRules.replaceOverrides(List.of());
        FrequencyMaterialRules.setEnvironmentLoss(0.0, 0.5);
    }

    private void stoneChunk() {
        PalettedContainer<BlockState> states = new PalettedContainer<>(
                Block.BLOCK_STATE_REGISTRY, Blocks.AIR.defaultBlockState(), PalettedContainer.Strategy.SECTION_STATES);
        states.set(1, 0, 0, Blocks.STONE.defaultBlockState());
        chunk(states);
    }

    private void chunk(PalettedContainer<BlockState> states) {
        LevelChunkSection section = mock(LevelChunkSection.class, withSettings().extraInterfaces(FrequencyMaterialSectionAccess.class));
        when(section.getStates()).thenReturn(states);
        when(section.hasOnlyAir()).thenReturn(false);
        when(section.getBlockState(anyInt(), anyInt(), anyInt())).thenAnswer(call ->
                states.get(call.getArgument(0), call.getArgument(1), call.getArgument(2)));

        FrequencyMaterialSectionAccess access = (FrequencyMaterialSectionAccess) section;
        when(access.spectra$materialSummary()).thenAnswer(call -> FrequencyMaterialSectionCache.create(section));
        AtomicReference<FrequencyMaterialSectionSnapshot> captured = new AtomicReference<>(FrequencyMaterialSectionSnapshot.capture(section));
        when(access.spectra$materialSnapshot(server)).thenAnswer(call -> captured.get());
        when(access.spectra$materialSnapshotCurrent(eq(server), any())).thenAnswer(call -> captured.get() == call.getArgument(1));

        LevelChunk owner = mock(LevelChunk.class);
        LevelChunkSection[] sections = new LevelChunkSection[24];
        sections[8] = section;
        when(owner.getSections()).thenReturn(sections);
        when(source.getChunkNow(0, 0)).thenReturn(owner);
    }

    @Test
    void frequencyDependentSnapshotAndOverlayAgree() throws Exception {
        FrequencyMaterialFrequencyCurve curve = new FrequencyMaterialFrequencyCurve(
                new double[]{100_000_000.0, 1_000_000_000.0, 10_000_000_000.0},
                new double[]{0.5, 1.0, 2.0});
        FrequencyMaterialRules.replaceMaterials(List.of(), Map.of(
                FrequencyMaterialClassifier.STONE,
                new FrequencyMaterialRules.Properties(null, null, null, curve)));
        stoneChunk();

        Vec3 start = new Vec3(0.5, 64.5, 0.5);
        Vec3 end = new Vec3(2.5, 64.5, 0.5);
        FrequencyMaterialWorldSnapshot snapshot = FrequencyMaterialWorldSnapshot.builder(level).includePath(start, end).build();
        double low = FrequencyMaterialAttenuation.factorSnapshotFrequency(snapshot, start, end, 100_000_000.0, 2.0);
        double mid = FrequencyMaterialAttenuation.factorSnapshotFrequency(snapshot, start, end, 1_000_000_000.0, 2.0);
        double high = FrequencyMaterialAttenuation.factorSnapshotFrequency(snapshot, start, end, 10_000_000_000.0, 2.0);

        assertEquals(FrequencyMaterialRules.amplitudeFactor(1.5), low, 1.0e-12);
        assertEquals(FrequencyMaterialRules.amplitudeFactor(3.0), mid, 1.0e-12);
        assertEquals(FrequencyMaterialRules.amplitudeFactor(6.0), high, 1.0e-12);

        MinecraftWaveMediumResolver resolver = new MinecraftWaveMediumResolver(
                new WaveMedium(343.0, 1.0, 0.0),
                Map.of(FrequencyMaterialClassifier.STONE, new WaveMedium(3000.0, 3.0, 0.0)),
                List.of());
        MinecraftCombinedWavePath wave = new MinecraftCombinedWavePath(new MinecraftMaterialPropagation(level), resolver);
        assertEquals(low * 0.75, wave.factorSnapshot(snapshot, start, end, 100_000_000.0, 2.0), 1.0e-12);
        assertEquals(high * 0.75, wave.factorSnapshot(snapshot, start, end, 10_000_000_000.0, 2.0), 1.0e-12);

        MaterialPathOverlay overlay = new MaterialPathOverlay();
        overlay.acceptWithLoss(FrequencyMaterialClassifier.AIR, 0.0, 1.0, 0, 0.0);
        overlay.addSnapshotShip(FrequencyMaterialClassifier.STONE, 0.25, 0.75, 3.0);
        assertEquals(low * 0.75, wave.factorSnapshotCombined(overlay, 2.0, 100_000_000.0, true), 1.0e-12);
        assertTrue(snapshot.currentOnServer());
    }

    @Test
    void activeFrequencyContextAppliesOnlyToDirectSnapshotAndClears() throws Exception {
        FrequencyMaterialRules.replaceMaterials(List.of(), Map.of(
                FrequencyMaterialClassifier.STONE,
                new FrequencyMaterialRules.Properties(null, null, null,
                        new FrequencyMaterialFrequencyCurve(new double[]{100_000_000.0, 10_000_000_000.0}, new double[]{0.5, 2.0}))));
        stoneChunk();
        Vec3 start = new Vec3(0.5, 64.5, 0.5);
        Vec3 end = new Vec3(2.5, 64.5, 0.5);
        FrequencyMaterialWorldSnapshot snapshot = FrequencyMaterialWorldSnapshot.builder(level).includePath(start, end).build();

        double actual = CompletableFuture.supplyAsync(() -> {
            FrequencyMaterialRules.activateFrequency(100_000_000.0);
            try {
                return FrequencyMaterialAttenuation.factorSnapshot(snapshot, start, end);
            } finally {
                FrequencyMaterialRules.clearActiveFrequency();
            }
        }).get();
        assertEquals(FrequencyMaterialRules.amplitudeFactor(1.5), actual, 1.0e-12);
        assertEquals(FrequencyMaterialRules.amplitudeFactor(3.0), FrequencyMaterialAttenuation.factorSnapshot(snapshot, start, end), 1.0e-12);
    }
    @Test
    void equalBaseLossUsesDifferentProfilesInsideOneUniformLossSection() {
        FrequencyMaterialFrequencyCurve lowStone = new FrequencyMaterialFrequencyCurve(
                new double[]{100_000_000.0, 1_000_000_000.0}, new double[]{0.5, 1.0});
        FrequencyMaterialFrequencyCurve highGlass = new FrequencyMaterialFrequencyCurve(
                new double[]{100_000_000.0, 1_000_000_000.0}, new double[]{2.0, 1.0});
        FrequencyMaterialRules.replaceMaterials(List.of(), Map.of(
                FrequencyMaterialClassifier.STONE, new FrequencyMaterialRules.Properties(3.0, null, null, lowStone),
                FrequencyMaterialClassifier.GLASS, new FrequencyMaterialRules.Properties(3.0, null, null, highGlass)));

        PalettedContainer<BlockState> states = new PalettedContainer<>(
                Block.BLOCK_STATE_REGISTRY, Blocks.STONE.defaultBlockState(), PalettedContainer.Strategy.SECTION_STATES);
        states.set(1, 0, 0, Blocks.GLASS.defaultBlockState());
        chunk(states);

        Vec3 start = new Vec3(0.5, 64.5, 0.5);
        Vec3 end = new Vec3(2.5, 64.5, 0.5);
        FrequencyMaterialWorldSnapshot snapshot = FrequencyMaterialWorldSnapshot.builder(level).includePath(start, end).build();
        double low = FrequencyMaterialAttenuation.factorSnapshotFrequency(snapshot, start, end, 100_000_000.0, 2.0);
        double mid = FrequencyMaterialAttenuation.factorSnapshotFrequency(snapshot, start, end, 1_000_000_000.0, 2.0);

        assertEquals(FrequencyMaterialRules.amplitudeFactor(7.5), low, 1.0e-12);
        assertEquals(FrequencyMaterialRules.amplitudeFactor(6.0), mid, 1.0e-12);
        assertTrue(snapshot.currentOnServer());
    }

    @Test
    void reloadReplacesFrequencyCoefficientsForTheSameFrequency() {
        FrequencyMaterialFrequencyCurve weak = new FrequencyMaterialFrequencyCurve(
                new double[]{100_000_000.0, 1_000_000_000.0}, new double[]{0.5, 1.0});
        FrequencyMaterialFrequencyCurve strong = new FrequencyMaterialFrequencyCurve(
                new double[]{100_000_000.0, 1_000_000_000.0}, new double[]{2.0, 1.0});
        Vec3 start = new Vec3(0.5, 64.5, 0.5);
        Vec3 end = new Vec3(2.5, 64.5, 0.5);

        FrequencyMaterialRules.replaceMaterials(List.of(), Map.of(
                FrequencyMaterialClassifier.STONE, new FrequencyMaterialRules.Properties(null, null, null, weak)));
        stoneChunk();
        FrequencyMaterialWorldSnapshot first = FrequencyMaterialWorldSnapshot.builder(level).includePath(start, end).build();
        assertEquals(FrequencyMaterialRules.amplitudeFactor(1.5),
                FrequencyMaterialAttenuation.factorSnapshotFrequency(first, start, end, 100_000_000.0, 2.0), 1.0e-12);

        FrequencyMaterialRules.replaceMaterials(List.of(), Map.of(
                FrequencyMaterialClassifier.STONE, new FrequencyMaterialRules.Properties(null, null, null, strong)));
        stoneChunk();
        FrequencyMaterialWorldSnapshot second = FrequencyMaterialWorldSnapshot.builder(level).includePath(start, end).build();

        assertFalse(first.currentOnServer());
        assertEquals(FrequencyMaterialRules.amplitudeFactor(6.0),
                FrequencyMaterialAttenuation.factorSnapshotFrequency(second, start, end, 100_000_000.0, 2.0), 1.0e-12);
        assertTrue(second.currentOnServer());
    }

    @Test
    void customAssignedMaterialUsesItsFrequencyProfile() {
        ResourceLocation rubber = ResourceLocation.parse("test:rubber");
        FrequencyMaterialFrequencyCurve curve = new FrequencyMaterialFrequencyCurve(
                new double[]{100_000_000.0, 1_000_000_000.0}, new double[]{2.0, 1.0});
        FrequencyMaterialRules.replaceMaterials(
                List.of(new FrequencyMaterialRules.Rule(ResourceLocation.parse("minecraft:stone"), null, rubber, null)),
                Map.of(rubber, new FrequencyMaterialRules.Properties(2.0, null, null, curve)));
        stoneChunk();

        Vec3 start = new Vec3(0.5, 64.5, 0.5);
        Vec3 end = new Vec3(2.5, 64.5, 0.5);
        FrequencyMaterialWorldSnapshot snapshot = FrequencyMaterialWorldSnapshot.builder(level).includePath(start, end).build();

        assertTrue(FrequencyMaterialRules.materialProfileIndex(rubber) > 0);
        assertEquals(FrequencyMaterialRules.amplitudeFactor(4.0),
                FrequencyMaterialAttenuation.factorSnapshotFrequency(snapshot, start, end, 100_000_000.0, 2.0), 1.0e-12);
    }

}