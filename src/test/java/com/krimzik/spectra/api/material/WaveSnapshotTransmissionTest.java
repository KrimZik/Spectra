package com.krimzik.spectra.api.material;

import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class WaveSnapshotTransmissionTest {
    @Test
    void primitiveTransmissionMatchesRealAttenuationThroughUniformSnapshot() {
        FrequencyMaterialWorldSnapshot snapshot = mock(FrequencyMaterialWorldSnapshot.class);
        FrequencyMaterialWorldSnapshot.Chunk chunk = mock(FrequencyMaterialWorldSnapshot.Chunk.class);
        FrequencyMaterialSectionSnapshot section = mock(FrequencyMaterialSectionSnapshot.class);
        when(snapshot.enabled()).thenReturn(true);
        when(snapshot.minY()).thenReturn(0);
        when(snapshot.maxY()).thenReturn(256);
        when(snapshot.chunk(0, 0)).thenReturn(chunk);
        when(chunk.loaded()).thenReturn(true);
        when(chunk.section(4)).thenReturn(section);
        when(section.sectionLoss()).thenReturn(3.0);
        when(section.sectionProfileIndex()).thenReturn(0);
        var lookup = FrequencyMaterialRules.frequencyLossLookup(915_000_000.0);

        Vec3 transmitter = new Vec3(2.5, 66.5, 2.5);
        Vec3 receiver = new Vec3(8.5, 66.5, 6.5);
        double expected = FrequencyMaterialAttenuation.factorSnapshotFrequency(snapshot, transmitter, receiver, 915_000_000.0, transmitter.distanceTo(receiver));
        double actual = FrequencyMaterialAttenuation.factorSnapshotFrequency(snapshot, transmitter.x, transmitter.y, transmitter.z, receiver.x, receiver.y, receiver.z, lookup);
        assertEquals(expected, actual, 1.0e-15);
        assertTrue(actual > 0.0 && actual < 1.0);
    }

    @Test
    void primitiveTransmissionMatchesExistingSnapshotFrequencyPath() {
        FrequencyMaterialWorldSnapshot snapshot = mock(FrequencyMaterialWorldSnapshot.class);
        when(snapshot.enabled()).thenReturn(false);
        var frequencyLoss = FrequencyMaterialRules.frequencyLossLookup(915_000_000.0);
        double[][] endpoints = {
                {0.5, 64.5, 0.5, 4.5, 64.5, 7.5},
                {1.5, 66.0, 1.5, 1.5, 66.0, 1.5},
                {-12.5, 70.5, 8.5, -11.5, 72.5, 8.5}
        };
        for (double[] p : endpoints) {
            Vec3 start = new Vec3(p[0], p[1], p[2]);
            Vec3 end = new Vec3(p[3], p[4], p[5]);
            double oldValue = FrequencyMaterialAttenuation.factorSnapshotFrequency(snapshot, start, end, 915_000_000.0, start.distanceTo(end));
            double optimized = FrequencyMaterialAttenuation.factorSnapshotFrequency(snapshot, p[0], p[1], p[2], p[3], p[4], p[5], frequencyLoss);
            assertEquals(oldValue, optimized, 0.0);
        }
    }
    @Test
    void combinedLossMatchesSeparateFactorsAcrossMaterialSections() {
        FrequencyMaterialWorldSnapshot snapshot = mock(FrequencyMaterialWorldSnapshot.class);
        FrequencyMaterialWorldSnapshot.Chunk first = mock(FrequencyMaterialWorldSnapshot.Chunk.class);
        FrequencyMaterialWorldSnapshot.Chunk second = mock(FrequencyMaterialWorldSnapshot.Chunk.class);
        FrequencyMaterialSectionSnapshot stone = mock(FrequencyMaterialSectionSnapshot.class);
        FrequencyMaterialSectionSnapshot metal = mock(FrequencyMaterialSectionSnapshot.class);
        when(snapshot.enabled()).thenReturn(true);
        when(snapshot.minY()).thenReturn(0);
        when(snapshot.maxY()).thenReturn(256);
        when(snapshot.chunk(0, 0)).thenReturn(first);
        when(snapshot.chunk(1, 0)).thenReturn(second);
        when(first.loaded()).thenReturn(true);
        when(second.loaded()).thenReturn(true);
        when(first.section(4)).thenReturn(stone);
        when(second.section(4)).thenReturn(metal);
        when(stone.sectionLoss()).thenReturn(3.0);
        when(metal.sectionLoss()).thenReturn(6.0);
        when(stone.sectionProfileIndex()).thenReturn(0);
        when(metal.sectionProfileIndex()).thenReturn(0);
        var lookup = FrequencyMaterialRules.frequencyLossLookup(915_000_000.0);
        double a = FrequencyMaterialAttenuation.factorSnapshotFrequency(snapshot, 10.5, 66.5, 2.5, 14.5, 66.5, 2.5, lookup);
        double b = FrequencyMaterialAttenuation.factorSnapshotFrequency(snapshot, 14.5, 66.5, 2.5, 18.5, 66.5, 2.5, lookup);
        double combined = FrequencyMaterialAttenuation.factorSnapshotWavePath(snapshot, 10.5, 66.5, 2.5, 14.5, 66.5, 2.5, 18.5, 66.5, 2.5, lookup);
        assertEquals(a * b, combined, 1.0e-14);
        assertEquals(FrequencyMaterialRules.amplitudeFactor(31.5), combined, 1.0e-14);
    }

    @Test
    void combinedLossRejectsUnloadedOrUncapturedChunks() {
        FrequencyMaterialWorldSnapshot snapshot = mock(FrequencyMaterialWorldSnapshot.class);
        FrequencyMaterialWorldSnapshot.Chunk loaded = mock(FrequencyMaterialWorldSnapshot.Chunk.class);
        FrequencyMaterialWorldSnapshot.Chunk unloaded = mock(FrequencyMaterialWorldSnapshot.Chunk.class);
        FrequencyMaterialSectionSnapshot section = mock(FrequencyMaterialSectionSnapshot.class);
        when(snapshot.enabled()).thenReturn(true);
        when(snapshot.minY()).thenReturn(0);
        when(snapshot.maxY()).thenReturn(256);
        when(snapshot.chunk(0, 0)).thenReturn(loaded);
        when(snapshot.chunk(1, 0)).thenReturn(unloaded);
        when(loaded.loaded()).thenReturn(true);
        when(loaded.section(4)).thenReturn(section);
        when(section.sectionLoss()).thenReturn(3.0);
        when(section.sectionProfileIndex()).thenReturn(0);
        var lookup = FrequencyMaterialRules.frequencyLossLookup(915_000_000.0);
        assertTrue(Double.isNaN(FrequencyMaterialAttenuation.factorSnapshotWavePath(snapshot, 10.5, 66.5, 2.5, 14.5, 66.5, 2.5, 18.5, 66.5, 2.5, lookup)));
        when(snapshot.chunk(1, 0)).thenThrow(new IllegalStateException("Material chunk was not captured"));
        assertTrue(Double.isNaN(FrequencyMaterialAttenuation.factorSnapshotWavePath(snapshot, 10.5, 66.5, 2.5, 14.5, 66.5, 2.5, 18.5, 66.5, 2.5, lookup)));
    }

    @Test
    void combinedLossRespectsDisabledAttenuation() {
        FrequencyMaterialWorldSnapshot snapshot = mock(FrequencyMaterialWorldSnapshot.class);
        when(snapshot.enabled()).thenReturn(false);
        var lookup = FrequencyMaterialRules.frequencyLossLookup(915_000_000.0);
        assertEquals(1.0, FrequencyMaterialAttenuation.factorSnapshotWavePath(snapshot, 0.5, 66.5, 0.5, 4.5, 65.5, 4.5, 8.5, 66.5, 8.5, lookup), 0.0);
    }
    @Test
    void uniformAirSectionKeepsAirLossAcrossBothLegs() {
        FrequencyMaterialWorldSnapshot snapshot = mock(FrequencyMaterialWorldSnapshot.class);
        FrequencyMaterialWorldSnapshot.Chunk chunk = mock(FrequencyMaterialWorldSnapshot.Chunk.class);
        when(snapshot.enabled()).thenReturn(true);
        when(snapshot.skipAir()).thenReturn(true);
        when(snapshot.airLoss()).thenReturn(0.25);
        when(snapshot.effectiveAirLoss()).thenReturn(0.25);
        when(snapshot.minY()).thenReturn(0);
        when(snapshot.maxY()).thenReturn(256);
        when(snapshot.chunk(0, 0)).thenReturn(chunk);
        when(chunk.loaded()).thenReturn(true);
        when(chunk.onlyAir(4)).thenReturn(true);
        var lookup = FrequencyMaterialRules.frequencyLossLookup(915_000_000.0);
        double actual = FrequencyMaterialAttenuation.factorSnapshotWavePath(snapshot, 2.5, 66.5, 2.5, 5.5, 66.5, 2.5, 5.5, 70.5, 2.5, lookup);
        assertEquals(FrequencyMaterialRules.amplitudeFactor(0.25 * 7.0), actual, 1.0e-14);
    }

    @Test
    void uniformMaterialSectionKeepsLossAcrossBothLegs() {
        FrequencyMaterialWorldSnapshot snapshot = mock(FrequencyMaterialWorldSnapshot.class);
        FrequencyMaterialWorldSnapshot.Chunk chunk = mock(FrequencyMaterialWorldSnapshot.Chunk.class);
        FrequencyMaterialSectionSnapshot section = mock(FrequencyMaterialSectionSnapshot.class);
        when(snapshot.enabled()).thenReturn(true);
        when(snapshot.minY()).thenReturn(0);
        when(snapshot.maxY()).thenReturn(256);
        when(snapshot.chunk(0, 0)).thenReturn(chunk);
        when(chunk.loaded()).thenReturn(true);
        when(chunk.section(4)).thenReturn(section);
        when(section.sectionLoss()).thenReturn(3.0);
        when(section.sectionProfileIndex()).thenReturn(0);
        var lookup = FrequencyMaterialRules.frequencyLossLookup(915_000_000.0);
        double actual = FrequencyMaterialAttenuation.factorSnapshotWavePath(snapshot, 2.5, 66.5, 2.5, 5.5, 66.5, 2.5, 5.5, 70.5, 2.5, lookup);
        assertEquals(FrequencyMaterialRules.amplitudeFactor(21.0), actual, 1.0e-14);
    }

    @Test
    void missingSectionRejectsWaveInsteadOfThrowing() {
        FrequencyMaterialWorldSnapshot snapshot = mock(FrequencyMaterialWorldSnapshot.class);
        FrequencyMaterialWorldSnapshot.Chunk chunk = mock(FrequencyMaterialWorldSnapshot.Chunk.class);
        when(snapshot.enabled()).thenReturn(true);
        when(snapshot.minY()).thenReturn(0);
        when(snapshot.maxY()).thenReturn(256);
        when(snapshot.chunk(0, 0)).thenReturn(chunk);
        when(chunk.loaded()).thenReturn(true);
        when(chunk.section(4)).thenThrow(new IllegalStateException("Material section was not captured"));
        var lookup = FrequencyMaterialRules.frequencyLossLookup(915_000_000.0);
        assertTrue(Double.isNaN(FrequencyMaterialAttenuation.factorSnapshotWavePath(snapshot, 2.5, 66.5, 2.5, 5.5, 66.5, 2.5, 5.5, 70.5, 2.5, lookup)));
        assertTrue(Double.isNaN(FrequencyMaterialAttenuation.snapshotWaveLossDb(snapshot, 2.5, 66.5, 2.5, 5.5, 66.5, 2.5, 3.0, lookup)));
    }
    @Test
    void precomputedLegDistancesMatchOrdinaryTraversal() {
        FrequencyMaterialWorldSnapshot snapshot = mock(FrequencyMaterialWorldSnapshot.class);
        FrequencyMaterialWorldSnapshot.Chunk chunk = mock(FrequencyMaterialWorldSnapshot.Chunk.class);
        FrequencyMaterialSectionSnapshot section = mock(FrequencyMaterialSectionSnapshot.class);
        when(snapshot.enabled()).thenReturn(true);
        when(snapshot.minY()).thenReturn(0);
        when(snapshot.maxY()).thenReturn(256);
        when(snapshot.chunk(0, 0)).thenReturn(chunk);
        when(chunk.loaded()).thenReturn(true);
        when(chunk.section(4)).thenReturn(section);
        when(section.sectionLoss()).thenReturn(3.0);
        when(section.sectionProfileIndex()).thenReturn(0);
        var lookup = FrequencyMaterialRules.frequencyLossLookup(915_000_000.0);
        double expected = FrequencyMaterialAttenuation.factorSnapshotWavePath(snapshot, 2.5, 66.5, 2.5, 5.5, 66.5, 2.5, 5.5, 70.5, 2.5, lookup);
        double actual = FrequencyMaterialAttenuation.factorSnapshotWavePath(snapshot, 2.5, 66.5, 2.5, 5.5, 66.5, 2.5, 5.5, 70.5, 2.5, 3.0, 4.0, lookup);
        assertEquals(expected, actual, 1e-14);
    }
}