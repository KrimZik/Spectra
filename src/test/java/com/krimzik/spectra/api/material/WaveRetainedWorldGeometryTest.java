package com.krimzik.spectra.api.material;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class WaveRetainedWorldGeometryTest {
    private static final WaveMaterialGeometryCache.Bounds REGION = new WaveMaterialGeometryCache.Bounds(0, 65, 0, 127, 72, 63);

    private static void evict(WaveMaterialGeometryCache cache, ServerLevel level) {
        for (int i = 0; i < 8; i++) cache.captureReflection(level, new WaveMaterialGeometryCache.Bounds(i, 65, 0, i + 1, 66, 1), WaveMaterialGeometryCache.DIAGNOSTIC_RESOLVER);
    }

    @Test
    void shiftedWorldBoundsReuseOnlyUnchangedTiles() {
        var level = mock(ServerLevel.class);
        var server = mock(MinecraftServer.class);
        var source = mock(ServerChunkCache.class);
        when(level.getServer()).thenReturn(server);
        when(server.isSameThread()).thenReturn(true);
        when(level.getChunkSource()).thenReturn(source);
        when(level.getMinBuildHeight()).thenReturn(-64);
        when(level.getMaxBuildHeight()).thenReturn(320);
        var air = material(FrequencyMaterialClassifier.AIR, 0.0);
        var metal = material(FrequencyMaterialClassifier.METAL, 6.0);
        var state = new AtomicReference<>(air);
        var base = chunk(null);
        var loaded = new AtomicReference<>(chunk(section(server, state)));
        when(source.getChunkNow(anyInt(), anyInt())).thenAnswer(call -> (int) call.getArgument(0) == 1 && (int) call.getArgument(1) == 1 ? loaded.get() : base);
        var resolver = WaveMaterialGeometryCache.DIAGNOSTIC_RESOLVER;
        var cache = new WaveMaterialGeometryCache();
        var first = cache.captureReflection(level, REGION, resolver).prepare();
        var second = cache.captureReflection(level, new WaveMaterialGeometryCache.Bounds(0, 65, 0, 128, 72, 63), resolver).prepare();
        assertNotSame(first, second);
        assertSame(first.tiles().getFirst(), second.tiles().getFirst());
        state.set(metal);
        var changed = cache.captureReflection(level, new WaveMaterialGeometryCache.Bounds(0, 65, 0, 129, 72, 63), resolver).prepare();
        assertNotSame(second.tiles().getFirst(), changed.tiles().getFirst());
        assertTrue(changed.surfaceCount() > 0);
        loaded.set(null);
        var missing = cache.captureReflection(level, new WaveMaterialGeometryCache.Bounds(0, 65, 0, 130, 72, 63), resolver).prepare();
        assertEquals(16 * 8 * 16, missing.missingCells());
        loaded.set(chunk(section(server, state)));
        var restored = cache.captureReflection(level, new WaveMaterialGeometryCache.Bounds(0, 65, 0, 131, 72, 63), resolver).prepare();
        assertEquals(0, restored.missingCells());
        assertTrue(restored.surfaceCount() > 0);
    }

    @Test
    void restoresOnlyUnchangedWorldGeometryAfterEviction() {
        verifyRestore(REGION);
    }

    @Test
    void restoresSmallWorldPartitionsAndRechecksMaterialChanges() {
        verifyRestore(new WaveMaterialGeometryCache.Bounds(0, 65, 0, 31, 72, 31));
    }

    private static void verifyRestore(WaveMaterialGeometryCache.Bounds region) {
        var level = mock(ServerLevel.class);
        var server = mock(MinecraftServer.class);
        var source = mock(ServerChunkCache.class);
        when(level.getServer()).thenReturn(server);
        when(server.isSameThread()).thenReturn(true);
        when(level.getChunkSource()).thenReturn(source);
        when(level.getMinBuildHeight()).thenReturn(-64);
        when(level.getMaxBuildHeight()).thenReturn(320);
        var air = material(FrequencyMaterialClassifier.AIR, 0.0);
        var metal = material(FrequencyMaterialClassifier.METAL, 6.0);
        var state = new AtomicReference<>(air);
        var base = chunk(null);
        var loaded = new AtomicReference<>(chunk(section(server, state)));
        when(source.getChunkNow(anyInt(), anyInt())).thenAnswer(call -> (int) call.getArgument(0) == 1 && (int) call.getArgument(1) == 1 ? loaded.get() : base);
        var resolver = WaveMaterialGeometryCache.DIAGNOSTIC_RESOLVER;
        var cache = new WaveMaterialGeometryCache();
        var original = cache.captureReflection(level, region, resolver);
        var prepared = original.prepare();
        var pairs = original.diffractionPairs();
        assertTrue(original.completeGeometry());
        evict(cache, level);
        var restored = cache.captureReflection(level, region, resolver);
        assertNotSame(original, restored);
        assertNotSame(original.snapshot(), restored.snapshot());
        assertSame(prepared, restored.prepare());
        assertSame(pairs, restored.diffractionPairs());
        evict(cache, level);
        state.set(material(FrequencyMaterialClassifier.AIR, 0.0));
        var refreshed = cache.captureReflection(level, region, resolver);
        assertNotSame(restored.jointPathScope(), refreshed.jointPathScope());
        assertNotSame(prepared, refreshed.prepare());
        assertSame(prepared.surfaces(), refreshed.preparedSurfaces());
        assertSame(pairs, refreshed.diffractionPairs());
        evict(cache, level);
        state.set(metal);
        var edited = cache.captureReflection(level, region, resolver);
        assertNotSame(prepared, edited.prepare());
        assertTrue(edited.prepare().surfaceCount() > 0);
        assertNotSame(pairs, edited.diffractionPairs());
        evict(cache, level);
        loaded.set(null);
        assertFalse(cache.captureReflection(level, region, resolver).completeGeometry());
        evict(cache, level);
        loaded.set(chunk(section(server, state)));
        var reloaded = cache.captureReflection(level, region, resolver);
        assertNotSame(edited.prepare(), reloaded.prepare());
        assertTrue(reloaded.completeGeometry());
        evict(cache, level);
        var before = reloaded.prepare();
        cache.invalidate(level);
        var after = cache.captureReflection(level, region, resolver).prepare();
        assertNotSame(before, after);
        evict(cache, level);
        cache.clear();
        assertNotSame(after, cache.captureReflection(level, region, resolver).prepare());
    }

    @Test
    void rotatingSmallRegionsDoNotDisplaceLargeWorlds() {
        var level = mock(ServerLevel.class);
        var server = mock(MinecraftServer.class);
        var source = mock(ServerChunkCache.class);
        when(level.getServer()).thenReturn(server);
        when(server.isSameThread()).thenReturn(true);
        when(level.getChunkSource()).thenReturn(source);
        when(level.getMinBuildHeight()).thenReturn(-64);
        when(level.getMaxBuildHeight()).thenReturn(320);
        var base = chunk(null);
        when(source.getChunkNow(anyInt(), anyInt())).thenReturn(base);
        var resolver = WaveMaterialGeometryCache.DIAGNOSTIC_RESOLVER;
        var cache = new WaveMaterialGeometryCache();
        var large = cache.captureReflection(level, REGION, resolver).prepare();
        var regions = new WaveMaterialGeometryCache.Bounds[36];
        var geometry = new WaveMaterialGeometryCache.Prepared[regions.length];
        for (int i = 0; i < regions.length; i++) {
            regions[i] = new WaveMaterialGeometryCache.Bounds(i, 65, 0, i + 31, 80, 31);
            geometry[i] = cache.captureReflection(level, regions[i], resolver).prepare();
        }
        for (int i = 0; i < regions.length; i++) assertSame(geometry[i], cache.captureReflection(level, regions[i], resolver).prepare());
        assertSame(large, cache.captureReflection(level, REGION, resolver).prepare());
        for (int i = 0; i < 20; i++) cache.captureReflection(level, new WaveMaterialGeometryCache.Bounds(i, 65, 0, i + 63, 79, 63), resolver).prepare();
        assertNotSame(geometry[0], cache.captureReflection(level, regions[0], resolver).prepare());
        assertSame(large, cache.captureReflection(level, REGION, resolver).prepare());
    }

    private static FrequencyMaterialSectionSnapshot material(net.minecraft.resources.ResourceLocation id, double loss) {
        var material = mock(FrequencyMaterialSectionSnapshot.class);
        when(material.sectionMaterial()).thenReturn(id);
        when(material.cell(anyInt(), anyInt(), anyInt())).thenReturn(new FrequencyMaterialSectionSnapshot.Cell(loss, id, -1));
        return material;
    }

    private static LevelChunkSection section(MinecraftServer server, AtomicReference<FrequencyMaterialSectionSnapshot> current) {
        var section = mock(LevelChunkSection.class, withSettings().extraInterfaces(FrequencyMaterialSectionAccess.class));
        var access = (FrequencyMaterialSectionAccess) section;
        when(section.hasOnlyAir()).thenReturn(false);
        when(access.spectra$materialSnapshot(server)).thenAnswer(call -> current.get());
        when(access.spectra$materialSnapshotCurrent(eq(server), any())).thenAnswer(call -> current.get() == call.getArgument(1));
        return section;
    }

    private static LevelChunk chunk(LevelChunkSection section) {
        var chunk = mock(LevelChunk.class);
        var sections = new LevelChunkSection[24];
        sections[8] = section;
        when(chunk.getSections()).thenReturn(sections);
        return chunk;
    }
}