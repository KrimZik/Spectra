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

    private static void clearSource(Object captured) throws ReflectiveOperationException {
        var field = captured.getClass().getDeclaredField("source");
        field.setAccessible(true);
        ((Reference<?>) field.get(captured)).clear();
    }
}