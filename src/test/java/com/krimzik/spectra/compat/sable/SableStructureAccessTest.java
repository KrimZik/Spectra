package com.krimzik.spectra.compat.sable;

import dev.ryanhcode.sable.api.sublevel.ServerSubLevelContainer;
import dev.ryanhcode.sable.api.sublevel.SubLevelContainer;
import dev.ryanhcode.sable.sublevel.ServerSubLevel;
import dev.ryanhcode.sable.sublevel.plot.ServerLevelPlot;
import net.minecraft.server.level.ServerLevel;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class SableStructureAccessTest {
    @Test
    void absentAndEmptyContainersDoNotDiscoverStructures() {
        var level = mock(ServerLevel.class);
        var container = mock(ServerSubLevelContainer.class);
        try (var sable = mockStatic(SubLevelContainer.class)) {
            sable.when(() -> SubLevelContainer.getContainer(level)).thenReturn(null);
            assertEquals(0, SableStructureAccess.loadedSublevelCount(level));
            assertFalse(SableStructureAccess.hasLoadedSublevels(level));
            assertNull(SableStructureAccess.loadedSublevelsOrNull(level));
            sable.when(() -> SubLevelContainer.getContainer(level)).thenReturn(container);
            assertEquals(0, SableStructureAccess.loadedSublevelCount(level));
            assertFalse(SableStructureAccess.hasLoadedSublevels(level));
            assertNull(SableStructureAccess.loadedSublevelsOrNull(level));
            verify(container, never()).getAllSubLevels();
        }
    }

    @Test
    void loadedContainersExposeTheOriginalOrderedListWithoutCopying() {
        var level = mock(ServerLevel.class);
        var container = mock(ServerSubLevelContainer.class);
        var sublevels = List.of(mock(ServerSubLevel.class), mock(ServerSubLevel.class));
        when(container.getLoadedCount()).thenReturn(2);
        doReturn(sublevels).when(container).getAllSubLevels();
        try (var sable = mockStatic(SubLevelContainer.class)) {
            sable.when(() -> SubLevelContainer.getContainer(level)).thenReturn(container);
            assertEquals(2, SableStructureAccess.loadedSublevelCount(level));
            assertTrue(SableStructureAccess.hasLoadedSublevels(level));
            assertSame(sublevels, SableStructureAccess.loadedSublevelsOrNull(level));
        }
    }
    @Test
    void removedAndForeignSublevelsDoNotExposeNativePlotBounds() {
        var ship = mock(ServerSubLevel.class);
        when(ship.isRemoved()).thenReturn(true);
        assertFalse(SableStructureAccess.isLiveNativeSublevel(ship));
        assertTrue(SableStructureAccess.isRemovedNativeSublevel(ship));
        assertNull(SableStructureAccess.plotBoundsOrNull(ship));
        verify(ship, never()).getPlot();
        var foreign = mock(dev.ryanhcode.sable.companion.SubLevelAccess.class);
        assertFalse(SableStructureAccess.isLiveNativeSublevel(foreign));
        assertFalse(SableStructureAccess.isRemovedNativeSublevel(foreign));
        assertNull(SableStructureAccess.plotBoundsOrNull(foreign));
    }
    @Test
    void liveNativePlotBoundsAreReturnedWithoutCopying() {
        var ship = mock(ServerSubLevel.class);
        var plot = mock(ServerLevelPlot.class);
        var bounds = new dev.ryanhcode.sable.companion.math.BoundingBox3i(0, 0, 0, 3, 4, 5);
        when(ship.getPlot()).thenReturn(plot);
        doReturn(bounds).when(plot).getBoundingBox();
        assertTrue(SableStructureAccess.isLiveNativeSublevel(ship));
        assertFalse(SableStructureAccess.isRemovedNativeSublevel(ship));
        assertSame(bounds, SableStructureAccess.plotBoundsOrNull(ship));
    }
}
