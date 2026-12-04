package com.krimzik.spectra.api.material;

import com.krimzik.spectra.math.WavePathGeometry;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class WaveMaterialGeometryCacheTest {
    private static final double FREQUENCY = 915e6;

    @Test
    void reusesPreparedGeometryAndInvalidatesChangedSectionsAndChunks() throws Exception {
        var level = mock(ServerLevel.class);
        var server = mock(MinecraftServer.class);
        var source = mock(ServerChunkCache.class);
        when(level.getServer()).thenReturn(server);
        when(server.isSameThread()).thenReturn(true);
        when(level.getChunkSource()).thenReturn(source);
        when(level.getMinBuildHeight()).thenReturn(-64);
        when(level.getMaxBuildHeight()).thenReturn(320);
        var section = mock(LevelChunkSection.class, withSettings().extraInterfaces(FrequencyMaterialSectionAccess.class));
        when(section.hasOnlyAir()).thenReturn(false);
        var access = (FrequencyMaterialSectionAccess) section;
        var air = mock(FrequencyMaterialSectionSnapshot.class);
        var metal = mock(FrequencyMaterialSectionSnapshot.class);
        when(air.sectionMaterial()).thenReturn(FrequencyMaterialClassifier.AIR);
        when(metal.sectionMaterial()).thenReturn(FrequencyMaterialClassifier.METAL);
        var current = new AtomicReference<>(air);
        when(access.spectra$materialSnapshot(server)).thenAnswer(call -> current.get());
        when(access.spectra$materialSnapshotCurrent(eq(server), any())).thenAnswer(call -> current.get() == call.getArgument(1));
        var chunk = mock(LevelChunk.class);
        var sections = new LevelChunkSection[24];
        sections[8] = section;
        when(chunk.getSections()).thenReturn(sections);
        var loaded = new AtomicReference<>(chunk);
        Thread owner = Thread.currentThread();
        when(source.getChunkNow(anyInt(), anyInt())).thenAnswer(call -> {
            assertSame(owner, Thread.currentThread());
            return (int) call.getArgument(0) == 0 && (int) call.getArgument(1) == 0 ? loaded.get() : null;
        });

        var cache = new WaveMaterialGeometryCache();
        var first = cache.acquire(level, 8, 65, 8, FREQUENCY);
        assertEquals("cold", first.reason());
        WaveMaterialGeometryCache.Prepared initial;
        try (var executor = java.util.concurrent.Executors.newSingleThreadExecutor()) {
            initial = executor.submit(first.entry()::prepare).get();
            assertEquals(0, initial.surfaceCount());
            assertEquals(729, initial.cells());
            var hit = cache.acquire(level, 8, 65, 8, FREQUENCY);
            assertTrue(hit.hit());
            assertSame(first.entry(), hit.entry());
            assertSame(initial, executor.submit(hit.entry()::prepare).get());
            current.set(metal);
            var changed = cache.acquire(level, 8, 65, 8, FREQUENCY);
            assertEquals("invalidated", changed.reason());
            assertNotSame(first.entry(), changed.entry());
            var rebuilt = executor.submit(changed.entry()::prepare).get();
            assertEquals(81, rebuilt.interfaces());
            assertEquals(0, initial.surfaceCount());
            loaded.set(null);
            var unloaded = cache.acquire(level, 8, 65, 8, FREQUENCY);
            assertEquals("invalidated", unloaded.reason());
            assertEquals(729, executor.submit(unloaded.entry()::prepare).get().missingCells());
            loaded.set(chunk);
            assertEquals("invalidated", cache.acquire(level, 8, 65, 8, FREQUENCY).reason());
        }

        assertEquals("bounds_or_frequency", cache.acquire(level, 9, 65, 8, FREQUENCY).reason());
        assertEquals("bounds_or_frequency", cache.acquire(level, 9, 65, 8, FREQUENCY + 1).reason());
        cache.invalidate(level);
        assertEquals("cold", cache.acquire(level, 8, 65, 8, FREQUENCY).reason());
        cache.clear();
        assertEquals("cold", cache.acquire(level, 8, 65, 8, FREQUENCY).reason());
        double airLoss = FrequencyMaterialRules.airLossDbPerMeter();
        double waterLoss = FrequencyMaterialRules.waterLossDbPerMeter();
        FrequencyMaterialRules.setEnvironmentLoss(airLoss, waterLoss);
        assertEquals("invalidated", cache.acquire(level, 8, 65, 8, FREQUENCY).reason());
        when(server.isSameThread()).thenReturn(false);
        assertThrows(IllegalStateException.class, () -> cache.acquire(level, 8, 65, 8, FREQUENCY));
    }

    @Test
    void incrementalCaptureReusesUnchangedSectionsAndProofDependencies() throws Exception {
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
        var leftState = new AtomicReference<>(air);
        var rightState = new AtomicReference<>(air);
        var left = section(server, leftState);
        var right = section(server, rightState);
        var leftChunk = chunk(left);
        var rightChunk = chunk(right);
        var farState = new AtomicReference<>(air);
        var far = section(server, farState);
        var farChunk = chunk(far);
        var loadedRight = new AtomicReference<>(rightChunk);
        Thread owner = Thread.currentThread();
        when(source.getChunkNow(anyInt(), anyInt())).thenAnswer(call -> {
            assertSame(owner, Thread.currentThread());
            int x = call.getArgument(0), z = call.getArgument(1);
            if (z == 1 && x == 0) return farChunk;
            if (z != 0) return null;
            return x == 0 ? leftChunk : x == 1 ? loadedRight.get() : null;
        });

        var cache = new WaveMaterialGeometryCache();
        var endpoints = new WavePathGeometry.Point[]{new WavePathGeometry.Point(14.5, 65.5, 8.5)};
        var first = cache.acquire(level, 15, 65, 8, FREQUENCY);
        try (var executor = java.util.concurrent.Executors.newSingleThreadExecutor()) {
            var original = executor.submit(first.entry()::prepare).get();
            var originalPaths = executor.submit(() -> first.entry().stationaryPaths(original.surfaces(), endpoints[0], endpoints[0], FREQUENCY, 1.0, 8, 3)).get();
            assertNotNull(originalPaths);
            assertSame(originalPaths, executor.submit(() -> first.entry().stationaryPaths(original.surfaces(), endpoints[0], endpoints[0], FREQUENCY, 1.0, 8, 3)).get());
            assertEquals(1L, cache.stationaryPathStats().hits());
            var originalProof = executor.submit(() -> first.entry().prove(endpoints, endpoints, false)).get();
            assertTrue(originalProof.proof().zeroDirectLoss());
            assertFalse(originalProof.hit());
            assertTrue(cache.current(first.entry()));
            assertTrue(executor.submit(() -> first.entry().prove(endpoints, endpoints, false)).get().hit());
            farState.set(metal);
            var farChange = cache.acquire(level, 15, 65, 8, FREQUENCY);
            assertEquals("invalidated", farChange.reason());
            var farPrepared = executor.submit(farChange.entry()::prepare).get();
            assertEquals(729, farPrepared.grid().reusedCells());
            assertSame(original.surfaces(), farPrepared.surfaces());
            var farPaths = executor.submit(() -> farChange.entry().stationaryPaths(farPrepared.surfaces(), endpoints[0], endpoints[0], FREQUENCY, 1.0, 8, 3)).get();
            assertNotNull(farPaths);
            assertNotSame(first.entry(), farChange.entry());
            assertEquals(0, originalPaths.size());
            assertEquals(0, farPaths.size());
            assertEquals(2L, cache.stationaryPathStats().misses());
            assertEquals(1L, cache.stationaryPathStats().hits());
            assertTrue(executor.submit(() -> farChange.entry().prove(endpoints, endpoints, false)).get().hit());
            rightState.set(metal);
            assertFalse(cache.current(farChange.entry()));
            var changed = cache.acquire(level, 15, 65, 8, FREQUENCY);
            assertEquals("invalidated", changed.reason());
            assertEquals(1, changed.refreshedSections());
            assertTrue(changed.reusedSections() >= 1);
            assertSame(first.entry().snapshot().sectionIdentityAt(14, 65, 8), changed.entry().snapshot().sectionIdentityAt(14, 65, 8));
            assertNotSame(first.entry().snapshot().sectionIdentityAt(16, 65, 8), changed.entry().snapshot().sectionIdentityAt(16, 65, 8));
            verify((FrequencyMaterialSectionAccess) left, times(1)).spectra$materialSnapshot(server);
            verify((FrequencyMaterialSectionAccess) right, times(2)).spectra$materialSnapshot(server);
            var rebuilt = executor.submit(changed.entry()::prepare).get();
            assertEquals(441, rebuilt.grid().reusedCells());
            var full = WaveMaterialGeometry.capture(changed.entry().snapshot(), 11, 63, 4, 19, 71, 12);
            assertEquals(full, rebuilt.grid().geometry());
            assertEquals(0, original.interfaces());
            assertTrue(rebuilt.interfaces() > 0);
            var retained = executor.submit(() -> changed.entry().prove(endpoints, endpoints, false)).get();
            assertTrue(retained.hit());
            assertSame(originalProof.proof(), retained.proof());
            leftState.set(metal);
            var localChange = cache.acquire(level, 15, 65, 8, FREQUENCY);
            var invalidated = executor.submit(() -> localChange.entry().prove(endpoints, endpoints, false)).get();
            assertFalse(invalidated.hit());
            assertFalse(invalidated.proof().zeroDirectLoss());
            assertTrue(originalProof.proof().zeroDirectLoss());
            loadedRight.set(null);
            var unloaded = cache.acquire(level, 15, 65, 8, FREQUENCY);
            var unknown = executor.submit(unloaded.entry()::prepare).get();
            assertTrue(unknown.missingCells() > 0);
            assertEquals(WaveMaterialGeometry.capture(unloaded.entry().snapshot(), 11, 63, 4, 19, 71, 12), unknown.grid().geometry());
            loadedRight.set(rightChunk);
            var loaded = cache.acquire(level, 15, 65, 8, FREQUENCY);
            assertEquals("invalidated", loaded.reason());
            assertEquals(0, executor.submit(loaded.entry()::prepare).get().missingCells());
        }
    }

    @Test
    void arbitraryBoundsUseSuppliedResolverAndInvalidateOnResolverChange() throws Exception {
        var level = mock(ServerLevel.class);
        var server = mock(MinecraftServer.class);
        var source = mock(ServerChunkCache.class);
        when(level.getServer()).thenReturn(server);
        when(server.isSameThread()).thenReturn(true);
        when(level.getChunkSource()).thenReturn(source);
        when(level.getMinBuildHeight()).thenReturn(-64);
        when(level.getMaxBuildHeight()).thenReturn(320);
        var air = material(FrequencyMaterialClassifier.AIR, 0.0);
        var metal = material(FrequencyMaterialClassifier.METAL, 1.0);
        var left = chunk(section(server, new AtomicReference<>(air)));
        var right = chunk(section(server, new AtomicReference<>(metal)));
        Thread owner = Thread.currentThread();
        when(source.getChunkNow(anyInt(), anyInt())).thenAnswer(call -> {
            assertSame(owner, Thread.currentThread());
            int x = call.getArgument(0), z = call.getArgument(1);
            return z != 0 ? null : x == 0 ? left : x == 1 ? right : null;
        });

        var bounds = new WaveMaterialGeometryCache.Bounds(14, 65, 7, 17, 66, 9);
        var medium = new com.krimzik.spectra.propagation.WaveMedium(343.0, 1.0, 0.0);
        var resolver = new MinecraftWaveMediumResolver(medium, java.util.List.of());
        var reflecting = new MinecraftWaveMediumResolver(medium, java.util.Map.of(FrequencyMaterialClassifier.METAL, new com.krimzik.spectra.propagation.WaveMedium(343.0, 6.0, 0.0)), java.util.List.of());
        var cache = new WaveMaterialGeometryCache();
        var first = cache.acquire(level, bounds, bounds, resolver, FREQUENCY);
        try (var executor = java.util.concurrent.Executors.newSingleThreadExecutor()) {
            var prepared = executor.submit(first.entry()::prepare).get();
            assertEquals(24, prepared.cells());
            assertEquals(6, prepared.interfaces());
            assertEquals(0, prepared.missingCells());
            assertTrue(first.entry().completeGeometry());
            assertSame(prepared.surfaces(), first.entry().preparedSurfaces());
            assertSame(first.entry(), cache.capture(level, bounds, bounds, resolver, FREQUENCY));
            assertTrue(cache.acquire(level, bounds, bounds, resolver, FREQUENCY).hit());
            var changed = cache.acquire(level, bounds, bounds, reflecting, FREQUENCY);
            assertFalse(changed.hit());
            assertTrue(cache.current(first.entry()));
            var reflected = executor.submit(changed.entry()::prepare).get();
            assertEquals(6, reflected.interfaces());
            assertEquals(reflected.grid().geometry().reflectionSurfaces(reflecting, FREQUENCY).size(), reflected.surfaceCount());
            assertNotSame(prepared, reflected);
            assertTrue(cache.current(changed.entry()));
            assertThrows(IllegalArgumentException.class, () -> cache.acquire(level, bounds, new WaveMaterialGeometryCache.Bounds(14, 65, 7, 16, 66, 9), reflecting, FREQUENCY));
            assertTrue(cache.current(changed.entry()));
            var production = cache.captureReflection(level, bounds, reflecting);
            assertSame(production, cache.captureReflection(level, bounds, reflecting));
            var productionGeometry = executor.submit(production::prepare).get();
            assertEquals(reflected.surfaceCount(), productionGeometry.surfaceCount());
            assertEquals(reflected.rawSurfaces(), productionGeometry.rawSurfaces());
            for (int i = 1; i <= 9; i++) cache.capture(level, bounds, bounds, resolver, FREQUENCY + i);
            assertTrue(cache.current(first.entry()));
            assertNotSame(first.entry(), cache.capture(level, bounds, bounds, resolver, FREQUENCY));
            cache.invalidate(level);
            assertFalse(cache.current(first.entry()));
            assertFalse(cache.current(changed.entry()));
        }
        assertThrows(IllegalArgumentException.class, () -> new WaveMaterialGeometryCache.Bounds(0, 0, 0, 256, 256, 256));
    }

    @Test
    void tiledCoveragePreservesSeamFacesAndCountsMissingCellsOnce() {
        var level = mock(ServerLevel.class);
        var server = mock(MinecraftServer.class);
        var source = mock(ServerChunkCache.class);
        when(level.getServer()).thenReturn(server);
        when(server.isSameThread()).thenReturn(true);
        when(level.getChunkSource()).thenReturn(source);
        when(level.getMinBuildHeight()).thenReturn(-64);
        when(level.getMaxBuildHeight()).thenReturn(320);
        var air = chunk(section(server, new AtomicReference<>(material(FrequencyMaterialClassifier.AIR, 0.0))));
        var metal = chunk(section(server, new AtomicReference<>(material(FrequencyMaterialClassifier.METAL, 1.0))));
        var missing = new java.util.concurrent.atomic.AtomicBoolean();
        when(source.getChunkNow(anyInt(), anyInt())).thenAnswer(call -> {
            int x = call.getArgument(0), z = call.getArgument(1);
            if (x < 0 || x > 3 || z < 0 || z > 3 || (missing.get() && x == 1 && z == 1)) return null;
            return x < 2 ? air : metal;
        });

        var bounds = new WaveMaterialGeometryCache.Bounds(0, 64, 0, 63, 79, 63);
        var medium = new com.krimzik.spectra.propagation.WaveMedium(343.0, 1.0, 0.0);
        var resolver = new MinecraftWaveMediumResolver(medium, java.util.Map.of(FrequencyMaterialClassifier.METAL, new com.krimzik.spectra.propagation.WaveMedium(343.0, 6.0, 0.0)), java.util.List.of());
        var cache = new WaveMaterialGeometryCache();
        var first = cache.capture(level, bounds, bounds, resolver, FREQUENCY);
        var prepared = first.prepare();
        assertEquals(65536, prepared.cells());
        assertEquals(1024, prepared.interfaces());
        assertEquals(1024, prepared.surfaceCount());
        assertEquals(0, prepared.missingCells());
        assertTrue(prepared.tiles().size() > 1);
        assertTrue(prepared.tiles().stream().allMatch(tile -> tile.geometry().cells() <= 32768));
        var unique = new java.util.HashSet<WaveMaterialGeometry.Interface>();
        for (var tile : prepared.tiles()) unique.addAll(tile.geometry().interfaces());
        assertEquals(1024, unique.size());
        assertTrue(unique.stream().allMatch(face -> face.x() == 31 && face.axis() == 0));
        missing.set(true);
        assertFalse(cache.current(first));
        var rebuilt = cache.capture(level, bounds, bounds, resolver, FREQUENCY).prepare();
        assertEquals(4096, rebuilt.missingCells());
        assertTrue(rebuilt.tiles().stream().anyMatch(tile -> tile.reusedCells() > 0));
        cache.clear();
        assertFalse(cache.current(first));
    }

    @Test
    void shipGeometryUsesOwnedPlotAndSyntheticExteriorAir() {
        var level = mock(ServerLevel.class);
        var server = mock(MinecraftServer.class);
        var source = mock(ServerChunkCache.class);
        when(level.getServer()).thenReturn(server);
        when(server.isSameThread()).thenReturn(true);
        when(level.getChunkSource()).thenReturn(source);
        when(level.getMinBuildHeight()).thenReturn(-64);
        when(level.getMaxBuildHeight()).thenReturn(320);

        var metal = material(FrequencyMaterialClassifier.METAL, 6.0);
        var state = new AtomicReference<>(metal);
        var chunk = chunk(section(server, state));
        when(source.getChunkNow(anyInt(), anyInt())).thenAnswer(call -> (int) call.getArgument(0) == 0 && (int) call.getArgument(1) == 0 ? chunk : null);

        var cache = new WaveMaterialGeometryCache();
        var bounds = new WaveMaterialGeometryCache.Bounds(0, 64, 0, 0, 64, 0);
        var resolver = new MinecraftWaveMediumResolver(new com.krimzik.spectra.propagation.WaveMedium(343, 1, 0), java.util.Map.of(FrequencyMaterialClassifier.METAL, new com.krimzik.spectra.propagation.WaveMedium(343, 6, 0)), java.util.List.of());
        var entry = cache.captureShip(level, bounds, resolver);
        assertTrue(entry.completeGeometry());
        assertEquals(6, entry.rawSurfaces().size());
        assertSame(entry, cache.captureShip(level, bounds, resolver));
        state.set(material(FrequencyMaterialClassifier.AIR, 0.0));
        assertFalse(cache.current(entry));

        var next = cache.captureShip(level, bounds, resolver);
        assertTrue(next.completeGeometry());
        assertEquals(0, next.rawSurfaces().size());
        assertEquals(6, entry.rawSurfaces().size());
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