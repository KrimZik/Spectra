package com.krimzik.spectra.api.material;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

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
}