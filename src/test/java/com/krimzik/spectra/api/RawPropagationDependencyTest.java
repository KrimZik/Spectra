package com.krimzik.spectra.api;

import com.krimzik.spectra.api.material.FrequencySableReceptionSnapshot;
import com.krimzik.spectra.api.material.WaveMaterialGeometryCache;
import com.krimzik.spectra.api.material.WaveReceptionReflection;
import org.junit.jupiter.api.Test;

import java.util.IdentityHashMap;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class RawPropagationDependencyTest {
    @Test
    void independentCaptureRegionsKeepUnchangedGeometry() {
        var direct = mock(FrequencySableReceptionSnapshot.class);
        var east = mock(WaveReceptionReflection.Capture.class);
        var west = mock(WaveReceptionReflection.Capture.class);
        var cache = mock(WaveMaterialGeometryCache.class);
        when(direct.capturedStateStillCurrent()).thenReturn(true);
        when(east.current(cache)).thenReturn(false);
        when(west.current(cache)).thenReturn(true);

        var first = new RawWaveTrace.Dependency(direct, 0, false, east, cache, false);
        var second = new RawWaveTrace.Dependency(direct, 1, false, west, cache, false);
        var third = new RawWaveTrace.Dependency(direct, 2, false, west, cache, false);
        var checked = new IdentityHashMap<Object, Boolean>();
        assertFalse(first.current(checked));
        assertTrue(second.current(checked));
        assertTrue(third.current(checked));
        verify(east, times(1)).current(cache);
        verify(west, times(1)).current(cache);
        verify(direct, times(1)).capturedStateStillCurrent();
    }

    @Test
    void newlyIntersectingStructureCanInvalidatePreviouslyValidCoverage() {
        var direct = mock(FrequencySableReceptionSnapshot.class);
        var capture = mock(WaveReceptionReflection.Capture.class);
        var dependency = new RawWaveTrace.Dependency(direct, 0, false, capture, null, false);
        when(capture.intersectsWorldRegion(0, 0, 0, 16, 16, 16)).thenReturn(true);
        when(direct.pathIntersectsWorldRegion(0, 32, 0, 0, 48, 16, 16)).thenReturn(true);
        assertTrue(dependency.mayUseStructure(0, 0, 0, 16, 16, 16));
        assertTrue(dependency.mayUseStructure(32, 0, 0, 48, 16, 16));
        assertFalse(dependency.mayUseStructure(64, 0, 0, 80, 16, 16));
        assertTrue(new RawWaveTrace.Dependency(direct, 0, true, capture, null, false).mayUseStructure(64, 0, 0, 80, 16, 16));
    }

    @Test
    void straightDependenciesCanSurviveUnrelatedDirectSnapshotChanges() {
        var direct = mock(FrequencySableReceptionSnapshot.class);
        when(direct.capturedStateStillCurrent()).thenReturn(false);
        when(direct.capturedPathStillCurrent(0)).thenReturn(true);
        when(direct.capturedPathStillCurrent(1)).thenReturn(false);

        var checked = new IdentityHashMap<Object, Boolean>();
        assertTrue(new RawWaveTrace.Dependency(direct, 0, false, null, null, false).current(checked));
        assertFalse(new RawWaveTrace.Dependency(direct, 1, false, null, null, false).current(checked));
        assertFalse(new RawWaveTrace.Dependency(direct, 0, true, null, null, false).current(checked));
        assertFalse(new RawWaveTrace.Dependency(direct, 0, false, null, null, true).current(checked));
        verify(direct, times(1)).capturedStateStillCurrent();
    }
}
