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

        FrequencyMaterialRules.replaceOverrides(java.util.List.of());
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
            assertNotSame(first.entry().jointPathScope(), farChange.entry().jointPathScope());
            assertEquals(0, originalPaths.size());
            assertEquals(0, farPaths.size());
            assertEquals(2L, cache.stationaryPathStats().misses());
            assertEquals(1L, cache.stationaryPathStats().hits());
            assertTrue(executor.submit(() -> farChange.entry().prove(endpoints, endpoints, false)).get().hit());
            rightState.set(metal);
            assertFalse(cache.current(farChange.entry()));
            var changed = cache.acquire(level, 15, 65, 8, FREQUENCY);
            assertEquals("invalidated", changed.reason());
            assertNotSame(farChange.entry().jointPathScope(), changed.entry().jointPathScope());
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

    @Test
    void sharedReceptionReusesExactCaptureAndOnlyExtendsMissingCoverage() {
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
        var left = chunk(section(server, new AtomicReference<>(air)));
        var right = chunk(section(server, new AtomicReference<>(metal)));
        var far = chunk(section(server, new AtomicReference<>(air)));
        when(source.getChunkNow(anyInt(), anyInt())).thenAnswer(call -> (int) call.getArgument(1) != 0 ? null : switch ((int) call.getArgument(0)) {
            case 0 -> left;
            case 1 -> right;
            case 2 -> far;
            default -> null;
        });
        var direct = FrequencySableReceptionSnapshot.capture(level, new net.minecraft.world.phys.Vec3(8.5, 65.5, 8.5), java.util.List.of(new net.minecraft.world.phys.Vec3(24.5, 65.5, 8.5)), java.util.List.of()).materialSnapshot();
        var exact = new WaveMaterialGeometryCache.Bounds(8, 65, 8, 24, 65, 8);
        var wider = new WaveMaterialGeometryCache.Bounds(8, 65, 8, 36, 65, 8);
        var resolver = new MinecraftWaveMediumResolver(new com.krimzik.spectra.propagation.WaveMedium(343, 1, 0), java.util.Map.of(FrequencyMaterialClassifier.METAL, new com.krimzik.spectra.propagation.WaveMedium(343, 6, 0)), java.util.List.of());
        var cache = new WaveMaterialGeometryCache();
        try (var profile = FrequencyMaterialCaptureProfile.begin()) {
            var entry = cache.captureReflection(level, exact, resolver, direct);
            assertSame(direct, entry.snapshot());
            assertEquals(1, profile.sharedSnapshotReuses);
            assertEquals(2, profile.sharedSectionReuses);
            assertEquals(0, profile.sectionRequests);
            assertEquals(0, profile.chunkLookups);
            assertTrue(cache.current(entry));
            System.out.println("[SPECTRA-SHARED-CAPTURE] mode=exact " + profile.summary());
        }

        WaveMaterialGeometryCache.Entry extended;
        try (var profile = FrequencyMaterialCaptureProfile.begin()) {
            extended = cache.captureReflection(level, wider, resolver, direct);
            assertNotSame(direct, extended.snapshot());
            assertEquals(2, profile.sharedSectionReuses);
            assertEquals(1, profile.sectionRequests);
            assertEquals(0, profile.sharedSnapshotReuses);
            assertSame(direct.sectionIdentityAt(8, 65, 8), extended.snapshot().sectionIdentityAt(8, 65, 8));
            assertSame(direct.sectionIdentityAt(24, 65, 8), extended.snapshot().sectionIdentityAt(24, 65, 8));
            assertNull(direct.sectionIdentityAt(36, 65, 8));
            assertNotNull(extended.snapshot().sectionIdentityAt(36, 65, 8));
            System.out.println("[SPECTRA-SHARED-CAPTURE] mode=partial " + profile.summary());
        }

        try (var profile = FrequencyMaterialCaptureProfile.begin()) {
            var reference = new WaveMaterialGeometryCache().captureReflection(level, wider, resolver);
            assertEquals(3, profile.sectionRequests);
            assertEquals(reference.rawSurfaces(), extended.rawSurfaces());
            assertTrue(extended.completeGeometry());
            System.out.println("[SPECTRA-SHARED-CAPTURE] mode=reference " + profile.summary());
        }

        var narrow = new WaveMaterialGeometryCache.Bounds(8, 65, 8, 12, 65, 8);
        var narrowed = cache.captureReflection(level, narrow, resolver, direct);
        assertNotSame(direct, narrowed.snapshot());
        assertSame(direct.sectionIdentityAt(8, 65, 8), narrowed.snapshot().sectionIdentityAt(8, 65, 8));
        assertNull(narrowed.snapshot().sectionIdentityAt(24, 65, 8));
    }

    @Test
    void sharedCaptureRejectsStaleSectionsAndPreservesPriorGeometryIdentity() {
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
        var left = chunk(section(server, leftState));
        var right = chunk(section(server, rightState));
        var loaded = new AtomicReference<>(right);
        when(source.getChunkNow(anyInt(), anyInt())).thenAnswer(call -> (int) call.getArgument(1) != 0 ? null : switch ((int) call.getArgument(0)) {
            case 0 -> left;
            case 1 -> loaded.get();
            default -> null;
        });
        var start = new net.minecraft.world.phys.Vec3(8.5, 65.5, 8.5);
        var end = new net.minecraft.world.phys.Vec3(24.5, 65.5, 8.5);
        var bounds = new WaveMaterialGeometryCache.Bounds(8, 65, 8, 24, 65, 8);
        var resolver = new MinecraftWaveMediumResolver(new com.krimzik.spectra.propagation.WaveMedium(343, 1, 0), java.util.Map.of(FrequencyMaterialClassifier.METAL, new com.krimzik.spectra.propagation.WaveMedium(343, 6, 0)), java.util.List.of());
        var direct = FrequencyMaterialWorldSnapshot.builder(level).includeBounds(start, end).build();
        var cache = new WaveMaterialGeometryCache();
        var first = cache.captureReflection(level, bounds, resolver, direct);
        assertSame(direct, first.snapshot());
        assertEquals(0, first.rawSurfaces().size());
        rightState.set(metal);
        var fresh = FrequencyMaterialWorldSnapshot.builder(level).includeBounds(start, end).build();
        try (var profile = FrequencyMaterialCaptureProfile.begin()) {
            var changed = cache.captureReflection(level, bounds, resolver, fresh);
            assertSame(first.snapshot().sectionIdentityAt(8, 65, 8), changed.snapshot().sectionIdentityAt(8, 65, 8));
            assertSame(fresh.sectionIdentityAt(24, 65, 8), changed.snapshot().sectionIdentityAt(24, 65, 8));
            assertEquals(1, profile.sharedSectionReuses);
            assertEquals(0, profile.sectionRequests);
            assertTrue(changed.rawSurfaces().size() > 0);
            assertEquals(0, first.rawSurfaces().size());
        }

        try (var profile = FrequencyMaterialCaptureProfile.begin()) {
            var rebuilt = new WaveMaterialGeometryCache().captureReflection(level, bounds, resolver, direct);
            assertNotSame(direct, rebuilt.snapshot());
            assertEquals(1, profile.sharedSectionReuses);
            assertEquals(1, profile.sectionRequests);
            assertTrue(rebuilt.rawSurfaces().size() > 0);
        }

        loaded.set(null);
        var missing = cache.captureReflection(level, bounds, resolver, fresh);
        assertFalse(missing.completeGeometry());
        assertNull(missing.snapshot().sectionIdentityAt(24, 65, 8));
        assertTrue(cache.current(missing));
        loaded.set(chunk(section(server, new AtomicReference<>(air))));
        assertFalse(cache.current(missing));
        var reloaded = cache.captureReflection(level, bounds, resolver, fresh);
        assertTrue(reloaded.completeGeometry());
        assertNotSame(fresh.sectionIdentityAt(24, 65, 8), reloaded.snapshot().sectionIdentityAt(24, 65, 8));
        assertEquals(0, reloaded.rawSurfaces().size());

        FrequencyMaterialRules.replaceOverrides(java.util.List.of());
        try (var profile = FrequencyMaterialCaptureProfile.begin()) {
            var renewed = cache.captureReflection(level, bounds, resolver, fresh);
            assertEquals(0, profile.sharedSectionReuses);
            assertEquals(2, profile.sectionRequests);
            assertTrue(cache.current(renewed));
        }
    }

    @Test
    void shipPlotCaptureReusesLocalSectionsWithoutBroadeningCoverage() {
        var level = mock(ServerLevel.class);
        var server = mock(MinecraftServer.class);
        var source = mock(ServerChunkCache.class);
        when(level.getServer()).thenReturn(server);
        when(server.isSameThread()).thenReturn(true);
        when(level.getChunkSource()).thenReturn(source);
        when(level.getMinBuildHeight()).thenReturn(-64);
        when(level.getMaxBuildHeight()).thenReturn(320);
        var material = new AtomicReference<>(material(FrequencyMaterialClassifier.METAL, 6.0));
        var world = chunk(section(server, new AtomicReference<>(material(FrequencyMaterialClassifier.AIR, 0.0))));
        var plot = chunk(section(server, material));
        when(source.getChunkNow(anyInt(), anyInt())).thenAnswer(call -> (int) call.getArgument(1) != 0 ? null : switch ((int) call.getArgument(0)) {
            case 0 -> world;
            case 10 -> plot;
            default -> null;
        });
        var direct = FrequencyMaterialWorldSnapshot.builder(level).includePath(new net.minecraft.world.phys.Vec3(8.5, 65.5, 8.5), new net.minecraft.world.phys.Vec3(9.5, 65.5, 8.5)).includePath(new net.minecraft.world.phys.Vec3(168.5, 65.5, 8.5), new net.minecraft.world.phys.Vec3(169.5, 65.5, 8.5)).build();
        var bounds = new WaveMaterialGeometryCache.Bounds(168, 65, 8, 168, 65, 8);
        var resolver = new MinecraftWaveMediumResolver(new com.krimzik.spectra.propagation.WaveMedium(343, 1, 0), java.util.Map.of(FrequencyMaterialClassifier.METAL, new com.krimzik.spectra.propagation.WaveMedium(343, 6, 0)), java.util.List.of());
        var cache = new WaveMaterialGeometryCache();
        try (var profile = FrequencyMaterialCaptureProfile.begin()) {
            var ship = cache.captureShip(level, bounds, resolver, direct);
            assertNotSame(direct, ship.snapshot());
            assertSame(direct.sectionIdentityAt(168, 65, 8), ship.snapshot().sectionIdentityAt(168, 65, 8));
            assertNull(ship.snapshot().sectionIdentityAt(8, 65, 8));
            assertEquals(1, profile.sharedSectionReuses);
            assertEquals(0, profile.sectionRequests);
            assertTrue(ship.completeGeometry());
            assertEquals(6, ship.rawSurfaces().size());
            System.out.println("[SPECTRA-SHARED-CAPTURE] mode=ship " + profile.summary());
        }
    }

    @Test
    void shipCrossingReusesPreparedCellsEvenWithoutReflectiveSurfaces() {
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
        var plotState = new AtomicReference<>(metal);
        var worldChunk = chunk(section(server, new AtomicReference<>(air)));
        var plotChunk = chunk(section(server, plotState));
        when(source.getChunkNow(anyInt(), anyInt())).thenAnswer(call -> (int) call.getArgument(1) != 0 ? null : switch ((int) call.getArgument(0)) {
            case 0 -> worldChunk;
            case 10 -> plotChunk;
            default -> null;
        });
        var cache = new WaveMaterialGeometryCache();
        var resolver = new MinecraftWaveMediumResolver(new com.krimzik.spectra.propagation.WaveMedium(343, 1, 0), java.util.List.of());
        var bounds = new WaveMaterialGeometryCache.Bounds(168, 65, 8, 168, 65, 8);
        var entry = cache.captureShip(level, bounds, resolver);
        var world = cache.captureReflection(level, new WaveMaterialGeometryCache.Bounds(6, 64, 6, 11, 67, 11), resolver);
        var prepared = entry.prepare();
        assertEquals(0, prepared.surfaceCount());
        assertEquals(6, prepared.interfaces());
        var pose = new dev.ryanhcode.sable.companion.math.Pose3d();
        pose.rotationPoint().set(168, 65, 8);
        pose.position().set(8, 65, 8);
        pose.orientation().rotationY(0.41);
        pose.scale().set(1.25, 0.8, 1.1);
        var scratch = new org.joml.Vector3d();
        var hit = pose.transformPosition(new net.minecraft.world.phys.Vec3(168, 65.5, 8.5));
        var edge = pose.transformPosition(new net.minecraft.world.phys.Vec3(168, 65.0, 8.5));
        try (var profile = FrequencyMaterialCaptureProfile.begin()) {
            assertTrue(world.matchesMaterialAt(hit.x, hit.y, hit.z, FrequencyMaterialClassifier.AIR));
            assertFalse(world.matchesMaterialAt(hit.x, hit.y, hit.z, FrequencyMaterialClassifier.WATER));
            assertTrue(entry.matchesShipInterface(pose, scratch, 1, 168, hit.x, hit.y, hit.z, FrequencyMaterialClassifier.AIR, FrequencyMaterialClassifier.METAL));
            assertTrue(entry.matchesShipInterface(pose, scratch, -1, 168, hit.x, hit.y, hit.z, FrequencyMaterialClassifier.METAL, FrequencyMaterialClassifier.AIR));
            assertFalse(entry.matchesShipInterface(pose, scratch, 1, 168, edge.x, edge.y, edge.z, FrequencyMaterialClassifier.AIR, FrequencyMaterialClassifier.METAL));
            assertSame(prepared, entry.prepare());
            assertEquals(0, profile.sectionRequests);
        }
        plotState.set(air);
        assertFalse(cache.current(entry));
        var changed = cache.captureShip(level, bounds, resolver);
        assertFalse(changed.matchesShipInterface(pose, scratch, 1, 168, hit.x, hit.y, hit.z, FrequencyMaterialClassifier.AIR, FrequencyMaterialClassifier.METAL));
        cache.invalidate(level);
        assertFalse(changed.geometryRevisionCurrent());
        assertFalse(world.geometryRevisionCurrent());
    }

    @Test
    void jointPathsSurviveUnrelatedChangesAndGeometryEntryEviction() {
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
        var firstState = new AtomicReference<>(air);
        var otherState = new AtomicReference<>(air);
        var firstChunk = chunk(section(server, firstState));
        var otherChunk = chunk(section(server, otherState));
        var loaded = new AtomicReference<>(firstChunk);
        when(source.getChunkNow(anyInt(), anyInt())).thenAnswer(call -> (int) call.getArgument(1) != 0 ? null : switch ((int) call.getArgument(0)) {
            case 0 -> loaded.get();
            case 2 -> otherChunk;
            default -> null;
        });
        var bounds = new WaveMaterialGeometryCache.Bounds(4, 65, 4, 12, 67, 12);
        var other = new WaveMaterialGeometryCache.Bounds(36, 65, 4, 44, 67, 12);
        var resolver = new MinecraftWaveMediumResolver(new com.krimzik.spectra.propagation.WaveMedium(343, 1, 0), java.util.List.of());
        var cache = new WaveMaterialGeometryCache();
        var first = cache.captureReflection(level, bounds, resolver);
        var firstScope = first.jointPathScope();
        var paths = first.jointPaths(first.prepare().surfaces(), bounds);
        assertNotNull(paths);
        var tx = new net.minecraft.world.phys.Vec3(5.5, 65.5, 5.5);
        var rx = new net.minecraft.world.phys.Vec3(11.5, 65.5, 11.5);
        var key = paths.key(firstScope, tx, java.util.List.of(rx), FREQUENCY, 343, 1, true, 8, 3, StationaryJointPathCache.Route.SCALAR);
        paths.put(key, new StationaryJointPathCache.Paths[]{new StationaryJointPathCache.Paths(new double[]{0.1, 0.02, Math.PI}, 1)});
        var from = new WavePathGeometry.Point(tx.x, tx.y, tx.z);
        var to = new WavePathGeometry.Point(rx.x, rx.y, rx.z);
        var reflected = first.stationaryPaths(first.prepare().surfaces(), from, to, FREQUENCY, 1, 8, 3);
        assertNotNull(reflected);
        var unrelated = cache.captureReflection(level, other, resolver);
        otherState.set(metal);
        assertNotSame(unrelated.jointPathScope(), cache.captureReflection(level, other, resolver).jointPathScope());
        assertSame(first, cache.captureReflection(level, bounds, resolver));
        for (int i = 1; i <= 9; i++) cache.capture(level, other, other, resolver, FREQUENCY + i);
        var recaptured = cache.captureReflection(level, bounds, resolver);
        assertNotSame(first, recaptured);
        assertSame(firstScope, recaptured.jointPathScope());
        assertNotNull(recaptured.jointPaths(recaptured.prepare().surfaces(), bounds).get(key));
        assertTrue(cache.jointPathSummary().contains("scopeReuses=1"), cache.jointPathSummary());
        var before = cache.stationaryPathStats();
        assertSame(reflected, recaptured.stationaryPaths(recaptured.prepare().surfaces(), from, to, FREQUENCY, 1, 8, 3));
        var reuse = cache.stationaryPathStats().since(before);
        assertEquals(1, reuse.hits());
        assertEquals(0, reuse.misses());
        firstState.set(metal);
        var changed = cache.captureReflection(level, bounds, resolver);
        assertNotSame(firstScope, changed.jointPathScope());
        var changedKey = paths.key(changed.jointPathScope(), tx, java.util.List.of(rx), FREQUENCY, 343, 1, true, 8, 3, StationaryJointPathCache.Route.SCALAR);
        assertNull(paths.get(changedKey));
        before = cache.stationaryPathStats();
        assertNotNull(changed.stationaryPaths(changed.prepare().surfaces(), from, to, FREQUENCY, 1, 8, 3));
        assertEquals(1, cache.stationaryPathStats().since(before).misses());
        loaded.set(null);
        var unloaded = cache.captureReflection(level, bounds, resolver);
        assertNull(unloaded.jointPaths(unloaded.prepare().surfaces(), bounds));
        loaded.set(firstChunk);
        var reloaded = cache.captureReflection(level, bounds, resolver);
        assertNotSame(changed.jointPathScope(), reloaded.jointPathScope());
        cache.invalidate(level);
        assertFalse(reloaded.geometryRevisionCurrent());
        assertNotSame(reloaded.jointPathScope(), cache.captureReflection(level, bounds, resolver).jointPathScope());
    }

    @Test
    void sameSectionOutsideTileEditRetainsGeometryButNotPhysicalPathScope() {
        var level = mock(ServerLevel.class);
        var server = mock(MinecraftServer.class);
        var source = mock(ServerChunkCache.class);
        when(level.getServer()).thenReturn(server);
        when(server.isSameThread()).thenReturn(true);
        when(level.getChunkSource()).thenReturn(source);
        when(level.getMinBuildHeight()).thenReturn(-64);
        when(level.getMaxBuildHeight()).thenReturn(320);
        var states = new net.minecraft.world.level.chunk.PalettedContainer<net.minecraft.world.level.block.state.BlockState>(net.minecraft.world.level.block.Block.BLOCK_STATE_REGISTRY, net.minecraft.world.level.block.Blocks.STONE.defaultBlockState(), net.minecraft.world.level.chunk.PalettedContainer.Strategy.SECTION_STATES);
        var current = new AtomicReference<FrequencyMaterialSectionSnapshot>();
        var section = section(server, current);
        when(section.getStates()).thenReturn(states);
        current.set(FrequencyMaterialSectionSnapshot.capture(section));
        var chunk = chunk(section);
        when(source.getChunkNow(0, 0)).thenReturn(chunk);
        var bounds = new WaveMaterialGeometryCache.Bounds(0, 64, 0, 7, 71, 7);
        var resolver = new MinecraftWaveMediumResolver(new com.krimzik.spectra.propagation.WaveMedium(343, 1, 0), java.util.List.of());
        var cache = new WaveMaterialGeometryCache();
        var first = cache.captureReflection(level, bounds, resolver);
        var initial = first.prepare();
        var edges = first.diffractionEdges();
        assertSame(edges, first.diffractionEdges());
        var changes = new java.util.BitSet();
        states.set(15, 15, 15, net.minecraft.world.level.block.Blocks.GLASS.defaultBlockState());
        changes.set(4095);
        current.set(FrequencyMaterialSectionSnapshot.refresh(section, current.get(), changes));
        var outside = cache.captureReflection(level, bounds, resolver);
        assertNotSame(first, outside);
        assertNotSame(first.jointPathScope(), outside.jointPathScope());
        assertSame(initial.surfaces(), outside.prepare().surfaces());
        assertSame(initial.grid().geometry(), outside.prepare().grid().geometry());
        assertSame(initial.diffraction(), outside.prepare().diffraction());
        assertSame(edges, outside.diffractionEdges());
        changes.clear();
        states.set(3, 3, 3, net.minecraft.world.level.block.Blocks.GLASS.defaultBlockState());
        changes.set((3 << 8) | (3 << 4) | 3);
        current.set(FrequencyMaterialSectionSnapshot.refresh(section, current.get(), changes));
        var inside = cache.captureReflection(level, bounds, resolver);
        assertNotSame(outside.jointPathScope(), inside.jointPathScope());
        assertNotSame(initial.grid().geometry(), inside.prepare().grid().geometry());
        assertNotSame(initial.diffraction(), inside.prepare().diffraction());
        assertEquals(WaveMaterialGeometry.capture(inside.snapshot(), 0, 64, 0, 7, 71, 7), inside.prepare().grid().geometry());
        assertTrue(inside.prepare().interfaces() > 0);
    }

    @Test
    void alignedRefreshReusesUnchangedTilesAndSharesChangedTilesAcrossRegions() {
        var level = mock(ServerLevel.class);
        var server = mock(MinecraftServer.class);
        var source = mock(ServerChunkCache.class);
        when(level.getServer()).thenReturn(server);
        when(server.isSameThread()).thenReturn(true);
        when(level.getChunkSource()).thenReturn(source);
        when(level.getMinBuildHeight()).thenReturn(-64);
        when(level.getMaxBuildHeight()).thenReturn(320);
        var changed = new AtomicReference<>(material(FrequencyMaterialClassifier.AIR, 0.0));
        var editedChunk = chunk(section(server, changed));
        var air = chunk(section(server, new AtomicReference<>(material(FrequencyMaterialClassifier.AIR, 0.0))));
        when(source.getChunkNow(anyInt(), anyInt())).thenAnswer(call -> (int) call.getArgument(0) == 0 && (int) call.getArgument(1) == 0 ? editedChunk : air);
        var resolver = WaveMaterialGeometryCache.DIAGNOSTIC_RESOLVER;
        var firstBounds = new WaveMaterialGeometryCache.Bounds(0, 64, 0, 63, 79, 63);
        var secondBounds = new WaveMaterialGeometryCache.Bounds(0, 64, 0, 64, 79, 63);
        var cache = new WaveMaterialGeometryCache();
        var first = cache.captureReflection(level, firstBounds, resolver);
        var second = cache.captureReflection(level, secondBounds, resolver);
        var initial = first.prepare();
        var initialSecond = second.prepare();
        first.diffractionEdges();
        second.diffractionEdges();
        changed.set(material(FrequencyMaterialClassifier.METAL, 1.0));
        assertFalse(cache.current(first));
        assertFalse(cache.current(second));
        var refreshed = cache.captureReflection(level, firstBounds, resolver);
        var updated = refreshed.prepare();
        assertNotSame(initial.tiles().getFirst().materials(), updated.tiles().getFirst().materials());
        assertNotSame(first.jointPathScope(), refreshed.jointPathScope());
        assertTrue(updated.tiles().stream().anyMatch(tile -> initial.tiles().stream().anyMatch(old -> old.materials() == tile.materials())));
        var shared = cache.captureReflection(level, secondBounds, resolver);
        var updatedSecond = shared.prepare();
        assertSame(updated.tiles().getFirst().materials(), updatedSecond.tiles().getFirst().materials());
        assertNotSame(initialSecond.tiles().getFirst().materials(), updatedSecond.tiles().getFirst().materials());
        assertNotSame(second.jointPathScope(), shared.jointPathScope());
        var fresh = new WaveMaterialGeometryCache().captureReflection(level, secondBounds, resolver);
        assertEquals(fresh.prepare().rawSurfaces(), updatedSecond.rawSurfaces());
        assertEquals(fresh.diffractionEdges(), shared.diffractionEdges());
    }

    @Test
    void stationaryGeometryReusesCellsWhenOnlyCaptureCoverageChanges() {
        var level = mock(ServerLevel.class);
        var server = mock(MinecraftServer.class);
        var source = mock(ServerChunkCache.class);
        when(level.getServer()).thenReturn(server);
        when(server.isSameThread()).thenReturn(true);
        when(level.getChunkSource()).thenReturn(source);
        when(level.getMinBuildHeight()).thenReturn(-64);
        when(level.getMaxBuildHeight()).thenReturn(320);
        var air = chunk(section(server, new AtomicReference<>(material(FrequencyMaterialClassifier.AIR, 0.0))));
        var changed = new AtomicReference<>(material(FrequencyMaterialClassifier.AIR, 0.0));
        var distant = chunk(section(server, changed));
        when(source.getChunkNow(0, 0)).thenReturn(air);
        when(source.getChunkNow(1, 0)).thenReturn(distant);
        var geometry = new WaveMaterialGeometryCache.Bounds(0, 64, 0, 7, 71, 7);
        var coverage = new WaveMaterialGeometryCache.Bounds(0, 64, 0, 31, 71, 7);
        var resolver = WaveMaterialGeometryCache.DIAGNOSTIC_RESOLVER;
        var cache = new WaveMaterialGeometryCache();
        var first = cache.capture(level, geometry, coverage, resolver, FREQUENCY);
        var initial = first.prepare();
        changed.set(material(FrequencyMaterialClassifier.METAL, 1.0));
        var second = cache.capture(level, geometry, coverage, resolver, FREQUENCY);
        assertNotSame(first, second);
        assertNotSame(first.jointPathScope(), second.jointPathScope());
        assertSame(initial.grid().materials(), second.prepare().grid().materials());
        assertSame(initial.surfaces(), second.prepare().surfaces());
        assertSame(initial.diffraction(), second.prepare().diffraction());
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