package com.krimzik.spectra.api.material;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import java.lang.ref.Reference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class FrequencyMaterialWorldSnapshotTest {
    @Test
    void primitiveChunkLookupPreservesPositiveAndNegativeCoordinates() {
        ServerLevel level = mock(ServerLevel.class);
        MinecraftServer server = mock(MinecraftServer.class);
        ServerChunkCache chunks = mock(ServerChunkCache.class);

        when(level.getServer()).thenReturn(server);
        when(server.isSameThread()).thenReturn(true);
        when(level.getChunkSource()).thenReturn(chunks);
        when(level.getMinBuildHeight()).thenReturn(-64);
        when(level.getMaxBuildHeight()).thenReturn(320);
        when(chunks.getChunkNow(anyInt(), anyInt())).thenReturn(null);

        FrequencyMaterialWorldSnapshot snapshot = FrequencyMaterialWorldSnapshot.builder(level).includePath(new Vec3(-17.0, 64.0, -17.0), new Vec3(17.0, 64.0, 17.0)).build();

        assertFalse(snapshot.chunk(-2, -2).loaded());
        assertFalse(snapshot.chunk(1, 1).loaded());

        assertThrows(IllegalStateException.class, () -> snapshot.chunk(64, 64));

        assertTrue(snapshot.currentOnServer());
    }

    @Test
    void changedSectionInvalidatesOnlyIntersectingDirectCoverage() {
        var level = mock(ServerLevel.class);
        var server = mock(MinecraftServer.class);
        var chunks = mock(ServerChunkCache.class);
        var airChunk = mock(LevelChunk.class);
        var changedChunk = mock(LevelChunk.class);
        var section = mock(LevelChunkSection.class, withSettings().extraInterfaces(FrequencyMaterialSectionAccess.class));
        var access = (FrequencyMaterialSectionAccess) section;
        var material = mock(FrequencyMaterialSectionSnapshot.class);
        when(level.getServer()).thenReturn(server);
        when(server.isSameThread()).thenReturn(true);
        when(level.getChunkSource()).thenReturn(chunks);
        when(level.getMinBuildHeight()).thenReturn(-64);
        when(level.getMaxBuildHeight()).thenReturn(320);
        when(airChunk.getSections()).thenReturn(new LevelChunkSection[24]);
        when(chunks.getChunkNow(anyInt(), anyInt())).thenReturn(airChunk);
        var sections = new LevelChunkSection[24];
        sections[8] = section;
        when(changedChunk.getSections()).thenReturn(sections);
        when(chunks.getChunkNow(2, 0)).thenReturn(changedChunk);
        when(section.hasOnlyAir()).thenReturn(false);
        when(access.spectra$materialSnapshot(server)).thenReturn(material);
        when(access.spectra$materialSnapshotCurrent(server, material)).thenReturn(true);

        var receiver = new Vec3(8, 65, 8);
        var west = new Vec3(-24, 65, 8);
        var east = new Vec3(40, 65, 8);
        var snapshot = FrequencyMaterialWorldSnapshot.builder(level).includePath(west, receiver).includePath(east, receiver).build();
        assertTrue(snapshot.currentOnServer(true));
        assertTrue(snapshot.currentPathOnServer(west, receiver));
        assertTrue(snapshot.currentPathOnServer(east, receiver));

        when(access.spectra$materialSnapshotCurrent(server, material)).thenReturn(false);
        assertFalse(snapshot.currentOnServer(true));
        assertTrue(snapshot.currentPathOnServer(west, receiver));
        assertFalse(snapshot.currentPathOnServer(east, receiver));

        when(chunks.getChunkNow(2, 0)).thenReturn(null);
        assertTrue(snapshot.currentPathOnServer(west, receiver));
        assertFalse(snapshot.currentPathOnServer(east, receiver));
    }

    @Test
    void capturedMaterialRemainsReadableAfterLiveIdentityIsReleased() throws ReflectiveOperationException {
        ServerLevel level = mock(ServerLevel.class);
        MinecraftServer server = mock(MinecraftServer.class);
        ServerChunkCache chunks = mock(ServerChunkCache.class);
        LevelChunk chunk = mock(LevelChunk.class);
        LevelChunkSection section = mock(LevelChunkSection.class, withSettings().extraInterfaces(FrequencyMaterialSectionAccess.class));
        var material = mock(FrequencyMaterialSectionSnapshot.class);
        var cell = new FrequencyMaterialSectionSnapshot.Cell(0.0, FrequencyMaterialClassifier.AIR, -1);
        var access = (FrequencyMaterialSectionAccess) section;
        when(level.getServer()).thenReturn(server);
        when(server.isSameThread()).thenReturn(true);
        when(level.getChunkSource()).thenReturn(chunks);
        when(level.getMinBuildHeight()).thenReturn(-64);
        when(level.getMaxBuildHeight()).thenReturn(320);
        when(chunks.getChunkNow(0, 0)).thenReturn(chunk);
        var sections = new LevelChunkSection[24];
        sections[8] = section;
        when(chunk.getSections()).thenReturn(sections);
        when(section.hasOnlyAir()).thenReturn(false);
        when(access.spectra$materialSnapshot(server)).thenReturn(material);
        when(access.spectra$materialSnapshotCurrent(server, material)).thenReturn(true);
        when(material.uniformCell()).thenReturn(cell);

        var start = new Vec3(2.0, 65.0, 2.0);
        var end = new Vec3(4.0, 66.0, 4.0);
        var snapshot = FrequencyMaterialWorldSnapshot.builder(level).includeBounds(start, end).build();
        var saved = snapshot.chunk(0, 0);
        var savedSection = snapshot.sameSection(start.x, start.y, start.z, end.x, end.y, end.z);
        assertTrue(snapshot.currentOnServer(true));
        assertSame(cell, snapshot.uniformPathCell(start.x, start.y, start.z, end.x, end.y, end.z));
        var scopes = new JointPathScopeIndex<String>(4);
        var token = scopes.resolve("region", snapshot.jointPathStamp());
        var unchanged = FrequencyMaterialWorldSnapshot.builder(level).reuseSections(snapshot).includeBounds(start, end);
        assertSame(token, scopes.resolve("region", unchanged.build().jointPathStamp()));
        assertEquals(1, unchanged.reusedSections());

        clearSource(savedSection);
        assertFalse(snapshot.currentOnServer());
        assertSame(cell, snapshot.uniformPathCell(start.x, start.y, start.z, end.x, end.y, end.z));
        assertThrows(IllegalStateException.class, snapshot::jointPathStamp);
        clearSource(saved);
        assertTrue(saved.loaded());
        assertFalse(saved.matches(null));
        assertFalse(saved.matches(chunk));
        when(chunks.getChunkNow(0, 0)).thenReturn(null);
        assertFalse(snapshot.currentOnServer());
        assertSame(cell, snapshot.uniformPathCell(start.x, start.y, start.z, end.x, end.y, end.z));

        var missing = FrequencyMaterialWorldSnapshot.builder(level).includeBounds(start, end).build();
        assertFalse(missing.chunk(0, 0).loaded());
        assertTrue(missing.currentOnServer());
        assertFalse(missing.currentOnServer(true));
        when(chunks.getChunkNow(0, 0)).thenReturn(chunk);
        assertFalse(missing.currentOnServer());
        var refreshed = FrequencyMaterialWorldSnapshot.builder(level).reuseSections(snapshot).includeBounds(start, end);
        var replacement = refreshed.build();
        assertEquals(0, refreshed.reusedSections());
        assertTrue(replacement.currentOnServer(true));
        assertSame(cell, replacement.uniformPathCell(start.x, start.y, start.z, end.x, end.y, end.z));
    }

    @Test
    void repeatedSmallPathCoverageAndTransferredSnapshotRemainImmutable() {
        var level = mock(ServerLevel.class);
        var server = mock(MinecraftServer.class);
        var chunks = mock(ServerChunkCache.class);
        var chunk = mock(LevelChunk.class);
        when(level.getServer()).thenReturn(server);
        when(server.isSameThread()).thenReturn(true);
        when(level.getChunkSource()).thenReturn(chunks);
        when(level.getMinBuildHeight()).thenReturn(-64);
        when(level.getMaxBuildHeight()).thenReturn(320);
        when(chunk.getSections()).thenReturn(new LevelChunkSection[24]);
        when(chunks.getChunkNow(-1, -1)).thenReturn(chunk);
        when(chunks.getChunkNow(-1, 0)).thenReturn(chunk);
        when(chunks.getChunkNow(0, -1)).thenReturn(chunk);

        var low = new Vec3(-2.25, 65.25, -2.25);
        var high = new Vec3(2.25, 66.25, 2.25);
        var upperLow = new Vec3(-2.25, 81.25, -2.25);
        var upperHigh = new Vec3(2.25, 82.25, 2.25);
        var builder = FrequencyMaterialWorldSnapshot.builder(level);
        for (int i = 0; i < 128; i++) builder.includePath(low, high);
        builder.includePath(upperHigh, upperLow);
        var snapshot = builder.build();
        assertEquals(6, builder.refreshedSections());
        verify(chunks, times(1)).getChunkNow(-1, -1);
        verify(chunks, times(1)).getChunkNow(-1, 0);
        verify(chunks, times(1)).getChunkNow(0, -1);
        verify(chunks, times(1)).getChunkNow(0, 0);
        assertTrue(snapshot.chunk(-1, -1).loaded());
        assertTrue(snapshot.chunk(-1, 0).loaded());
        assertTrue(snapshot.chunk(0, -1).loaded());
        assertFalse(snapshot.chunk(0, 0).loaded());
        assertNotNull(snapshot.sectionIdentityAt(-2, 65, -2));
        assertNotNull(snapshot.sectionIdentityAt(-2, 81, -2));
        assertNull(snapshot.sectionIdentityAt(-2, 97, -2));
        assertTrue(snapshot.currentOnServer());
        assertFalse(snapshot.currentOnServer(true));
        assertThrows(IllegalStateException.class, () -> builder.includePath(low, high));
        assertThrows(IllegalStateException.class, builder::build);
        var reused = FrequencyMaterialWorldSnapshot.builder(level).reuseSections(snapshot).includeBounds(low, upperHigh);
        var next = reused.build();
        assertEquals(6, reused.reusedSections());
        assertSame(snapshot.sectionIdentityAt(-2, 65, -2), next.sectionIdentityAt(-2, 65, -2));
        assertTrue(next.currentOnServer());
    }

    private static void clearSource(Object captured) throws ReflectiveOperationException {
        var field = captured.getClass().getDeclaredField("source");
        field.setAccessible(true);
        ((Reference<?>) field.get(captured)).clear();
    }
}