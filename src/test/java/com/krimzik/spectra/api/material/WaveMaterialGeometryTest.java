package com.krimzik.spectra.api.material;

import com.krimzik.spectra.propagation.WaveMedium;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class WaveMaterialGeometryTest {
    @Test
    void adjacentMaterialsProduceOneInterfaceWithCorrectCoefficient() {
        var geometry = WaveMaterialGeometry.capture((x, y, z) -> x == 0 ? FrequencyMaterialClassifier.AIR : FrequencyMaterialClassifier.STONE, 0, 0, 0, 1, 0, 0);
        assertEquals(2, geometry.cells());
        assertEquals(1, geometry.interfaces().size());
        var resolver = mock(MinecraftWaveMediumResolver.class);
        when(resolver.resolveMaterial(FrequencyMaterialClassifier.AIR, 915_000_000.0)).thenReturn(new WaveMedium(343.0, 1.0, 0.0));
        when(resolver.resolveMaterial(FrequencyMaterialClassifier.STONE, 915_000_000.0)).thenReturn(new WaveMedium(3000.0, 3.0, 0.0));
        var surfaces = geometry.reflectionSurfaces(resolver, 915_000_000.0);
        assertEquals(1, surfaces.size());
        var face = surfaces.getFirst();
        assertEquals(1.0, face.center().x());
        assertEquals(0.5, face.reflectionCoefficient(), 1.0e-12);
        assertTrue(face.materialInterface());
    }

    @Test
    void unknownCellsDoNotBecomeReflectors() {
        var geometry = WaveMaterialGeometry.capture((x, y, z) -> x == 1 ? null : FrequencyMaterialClassifier.STONE, 0, 0, 0, 2, 0, 0);
        assertEquals(1, geometry.missingCells());
        assertTrue(geometry.interfaces().isEmpty());
    }

    @Test
    void isolatedBlockProvidesSixInterfaces() {
        var geometry = WaveMaterialGeometry.capture((x, y, z) -> x == 1 && y == 1 && z == 1 ? FrequencyMaterialClassifier.METAL : FrequencyMaterialClassifier.AIR, 0, 0, 0, 2, 2, 2);
        assertEquals(6, geometry.interfaces().size());
        for (int axis = 0; axis < 3; axis++) {
            int expected = axis;
            assertEquals(2L, geometry.interfaces().stream().filter(face -> face.axis() == expected).count());
        }
    }

    @Test
    void snapshotCaptureDoesNotInventMissingChunkBoundaries() {
        var snapshot = mock(FrequencyMaterialWorldSnapshot.class);
        var chunk = mock(FrequencyMaterialWorldSnapshot.Chunk.class);
        when(snapshot.minY()).thenReturn(0);
        when(snapshot.maxY()).thenReturn(256);
        when(snapshot.chunk(0, 0)).thenReturn(chunk);
        when(chunk.loaded()).thenReturn(true);
        when(chunk.onlyAir(4)).thenReturn(true);
        when(snapshot.chunk(1, 0)).thenThrow(new IllegalStateException("Material chunk was not captured"));
        var geometry = WaveMaterialGeometry.capture(snapshot, 15, 64, 0, 16, 64, 0);
        assertEquals(1, geometry.missingCells());
        assertTrue(geometry.interfaces().isEmpty());
    }
}