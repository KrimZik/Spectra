package com.krimzik.spectra.api.material;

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

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.withSettings;

class FrequencyMaterialSnapshotTraversalOptimizationTest {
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
        FrequencyMaterialRules.replaceMaterials(List.of(), Map.of());
        FrequencyMaterialRules.setEnvironmentLoss(0.0, 0.5);
        FrequencyMaterialAttenuation.setEnabled(true);
    }

    @AfterEach
    void cleanup() {
        FrequencyMaterialAttenuation.endTraversalStats();
        FrequencyMaterialAttenuation.setEnabled(false);
        FrequencyMaterialRules.replaceMaterials(List.of(), Map.of());
        FrequencyMaterialRules.replaceOverrides(List.of());
        FrequencyMaterialRules.setEnvironmentLoss(0.0, 0.5);
    }

    private FrequencyMaterialWorldSnapshot snapshot(int chunkX, int chunkZ, Vec3 start, Vec3 end) {
        PalettedContainer<BlockState> states = new PalettedContainer<>(Block.BLOCK_STATE_REGISTRY, Blocks.AIR.defaultBlockState(), PalettedContainer.Strategy.SECTION_STATES);
        states.set(1, 0, 0, Blocks.STONE.defaultBlockState());

        LevelChunkSection section = mock(LevelChunkSection.class, withSettings().extraInterfaces(FrequencyMaterialSectionAccess.class));
        when(section.getStates()).thenReturn(states);
        when(section.hasOnlyAir()).thenReturn(false);

        FrequencyMaterialSectionAccess access = (FrequencyMaterialSectionAccess) section;
        AtomicReference<FrequencyMaterialSectionSnapshot> saved = new AtomicReference<>(FrequencyMaterialSectionSnapshot.capture(section));
        when(access.spectra$materialSnapshot(server)).thenAnswer(call -> saved.get());
        when(access.spectra$materialSnapshotCurrent(eq(server), any())).thenAnswer(call -> saved.get() == call.getArgument(1));

        LevelChunk owner = mock(LevelChunk.class);
        LevelChunkSection[] sections = new LevelChunkSection[24];
        sections[8] = section;
        when(owner.getSections()).thenReturn(sections);
        when(source.getChunkNow(chunkX, chunkZ)).thenReturn(owner);

        return FrequencyMaterialWorldSnapshot.builder(level).includePath(start, end).build();
    }

    @Test
    void uniformRegionInsideMixedSectionUsesDirectTraversal() {
        Vec3 start = new Vec3(8.25, 64.5, 8.25);
        Vec3 end = new Vec3(9.75, 64.5, 9.75);
        FrequencyMaterialWorldSnapshot world = snapshot(0, 0, start, end);
        ArrayList<ResourceLocation> materials = new ArrayList<>();

        FrequencyMaterialAttenuation.TraversalStats stats = FrequencyMaterialAttenuation.beginTraversalStats();
        double factor;

        try {
            factor = FrequencyMaterialAttenuation.factorSnapshotWithMaterials(world, start, end, (material, from, to, axes) -> materials.add(material));
        } finally {
            FrequencyMaterialAttenuation.endTraversalStats();
        }

        double distance = start.distanceTo(end);
        double expected = FrequencyMaterialRules.amplitudeFactor(FrequencyMaterialRules.decibelsPerMeter(Blocks.AIR.defaultBlockState()) * distance);

        assertEquals(expected, factor, 1.0e-12);
        assertEquals(List.of(FrequencyMaterialClassifier.AIR), materials);
        assertEquals(1L, stats.sameRegionPaths);
        assertEquals(1L, stats.materialSegments);
    }

    @Test
    void uniformRegionWorksAtNegativeWorldCoordinates() {
        Vec3 start = new Vec3(-7.75, 64.5, -7.75);
        Vec3 end = new Vec3(-6.25, 64.5, -6.25);
        FrequencyMaterialWorldSnapshot world = snapshot(-1, -1, start, end);

        FrequencyMaterialAttenuation.TraversalStats stats = FrequencyMaterialAttenuation.beginTraversalStats();
        double factor;

        try {
            factor = FrequencyMaterialAttenuation.factorSnapshotWithMaterials(world, start, end, (material, from, to, axes) -> {});
        } finally {
            FrequencyMaterialAttenuation.endTraversalStats();
        }

        double distance = start.distanceTo(end);
        double airLoss = FrequencyMaterialRules.decibelsPerMeter(Blocks.AIR.defaultBlockState());
        assertEquals(FrequencyMaterialRules.amplitudeFactor(airLoss * distance), factor, 1.0e-12);
        assertEquals(1L, stats.sameRegionPaths);
    }

    @Test
    void mixedRegionStillTraversesActualBlocks() {
        Vec3 start = new Vec3(0.5, 64.5, 0.5);
        Vec3 end = new Vec3(2.5, 64.5, 0.5);
        FrequencyMaterialWorldSnapshot world = snapshot(0, 0, start, end);
        ArrayList<ResourceLocation> materials = new ArrayList<>();

        double factor = FrequencyMaterialAttenuation.factorSnapshotWithMaterials(world, start, end, (material, from, to, axes) -> materials.add(material));
        double loss = FrequencyMaterialRules.decibelsPerMeter(Blocks.AIR.defaultBlockState()) + FrequencyMaterialRules.decibelsPerMeter(Blocks.STONE.defaultBlockState());

        assertEquals(FrequencyMaterialRules.amplitudeFactor(loss), factor, 1.0e-12);
        assertEquals(List.of(FrequencyMaterialClassifier.AIR, FrequencyMaterialClassifier.STONE, FrequencyMaterialClassifier.AIR), materials);
    }

    @Test
    void frequencyScalingPreservesMixedRegionResults() {
        FrequencyMaterialRules.replaceMaterials(List.of(), Map.of(FrequencyMaterialClassifier.STONE, new FrequencyMaterialRules.Properties(null, null, null, new FrequencyMaterialFrequencyCurve(new double[]{100_000_000.0, 10_000_000_000.0}, new double[]{0.5, 2.0}))));

        Vec3 start = new Vec3(0.5, 64.5, 0.5);
        Vec3 end = new Vec3(2.5, 64.5, 0.5);
        FrequencyMaterialWorldSnapshot world = snapshot(0, 0, start, end);

        double air = FrequencyMaterialRules.decibelsPerMeter(Blocks.AIR.defaultBlockState());
        double stone = FrequencyMaterialRules.decibelsPerMeter(Blocks.STONE.defaultBlockState());
        assertEquals(FrequencyMaterialRules.amplitudeFactor(air + stone * 0.5), FrequencyMaterialAttenuation.factorSnapshotFrequency(world, start, end, 100_000_000.0, 2.0), 1.0e-12);
        assertEquals(FrequencyMaterialRules.amplitudeFactor(air + stone * 2.0), FrequencyMaterialAttenuation.factorSnapshotFrequency(world, start, end, 10_000_000_000.0, 2.0), 1.0e-12);
    }

    @Test
    void unloadedChunkStillInvalidatesMaterialTransitionPath() {
        Vec3 start = new Vec3(15.5, 64.5, 0.5);
        Vec3 end = new Vec3(16.5, 64.5, 0.5);
        FrequencyMaterialWorldSnapshot world = snapshot(0, 0, start, end);

        double factor = FrequencyMaterialAttenuation.factorSnapshotWithMaterials(world, start, end, (material, from, to, axes) -> {});

        assertTrue(Double.isNaN(factor));
    }
}
