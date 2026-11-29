package com.krimzik.spectra.dev;

import com.krimzik.spectra.api.FrequencyReceptionQuality;
import com.krimzik.spectra.api.FrequencySpace;
import com.krimzik.spectra.api.material.FrequencySignalPathDetail;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import org.mockito.MockedStatic;
import org.junit.jupiter.api.Test;

import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.times;

class FrequencySignalVisualizationTest {
    private static FrequencySignalVisualization.Trace trace(BlockPos pos) {
        var span = new FrequencySignalPathDetail.Span(0.0, 1.0, ResourceLocation.fromNamespaceAndPath("spectra", "air"), 0.0, 0.0, 1.0);
        return new FrequencySignalVisualization.Trace(pos, 1.0, 915_000_000.0, 20_000.0, 0.5, 0.2, 5.0, 15.0, FrequencyReceptionQuality.Status.RECEIVABLE, 0.0, 1.0, 0.2, 0, true, false, List.of(span));
    }

    @Test
    void enforcesHardTwentySignalLimit() {
        assertEquals(20, FrequencySignalVisualization.MAX_SIGNALS);
        assertFalse(FrequencySignalVisualization.exceedsLimit(0));
        assertFalse(FrequencySignalVisualization.exceedsLimit(1));
        assertFalse(FrequencySignalVisualization.exceedsLimit(20));
        assertTrue(FrequencySignalVisualization.exceedsLimit(21));
    }

    @Test
    void replyLimitsTraceCount() {
        var pos = new BlockPos(0, 64, 0);
        assertEquals(20, new FrequencySignalVisualization.Reply(pos, FrequencySignalVisualization.OK, 20, Collections.nCopies(20, trace(pos))).traces().size());
        assertThrows(IllegalArgumentException.class, () -> new FrequencySignalVisualization.Reply(pos, FrequencySignalVisualization.OK, 21, Collections.nCopies(21, trace(pos))));
    }

    @Test
    void snapshotAndMaterialSpansAreImmutable() {
        var pos = new BlockPos(3, 70, 8);
        var list = new java.util.ArrayList<>(List.of(trace(pos)));
        var reply = new FrequencySignalVisualization.Reply(pos, FrequencySignalVisualization.OK, 1, list);
        list.clear();
        assertEquals(1, reply.traces().size());
        assertThrows(UnsupportedOperationException.class, () -> reply.traces().clear());
        assertThrows(UnsupportedOperationException.class, () -> reply.traces().getFirst().spans().clear());
    }

    @Test
    void excessiveMaterialSpanCountIsRejected() {
        var pos = new BlockPos(0, 64, 0);
        var span = new FrequencySignalPathDetail.Span(0.0, 1.0, ResourceLocation.fromNamespaceAndPath("spectra", "air"), 0.0, 0.0, 1.0);
        assertThrows(IllegalArgumentException.class, () -> new FrequencySignalVisualization.Trace(pos, 1.0, 915_000_000.0, 0.0, 1.0, 1.0, 1.0, Double.POSITIVE_INFINITY, FrequencyReceptionQuality.Status.RECEIVABLE, 0.0, 1.0, 1.0, 0, true, false, Collections.nCopies(FrequencySignalPathDetail.MAX_SPANS + 1, span)));
    }
    @Test
    void emitterPlotCoordinatesSurviveForClientSideShipProjection() {
        Vec3 plotCenter = new Vec3(32_000_000.5, 72.5, -31_000_000.5);
        assertEquals(new BlockPos(32_000_000, 72, -31_000_001), FrequencySignalVisualization.emitterPlotPos(plotCenter));
    }

    @Test
    void movingViewRefreshesFrequentlyWithoutRemovingSignalCap() {
        assertEquals(4, FrequencySignalVisualization.refreshInterval(0));
        assertEquals(4, FrequencySignalVisualization.refreshInterval(1));
        assertEquals(4, FrequencySignalVisualization.refreshInterval(4));
        assertEquals(10, FrequencySignalVisualization.refreshInterval(5));
        assertEquals(10, FrequencySignalVisualization.refreshInterval(20));
        assertTrue(FrequencySignalVisualization.exceedsLimit(21));
    }

    @Test
    void sublevelViewerRangeUsesProjectedDistance() {
        Level level = mock(Level.class);
        Vec3 viewer = new Vec3(4.5, 70.5, 4.5);
        BlockPos plot = new BlockPos(32_000_000, 70, 32_000_000);
        Vec3 plotCenter = Vec3.atCenterOf(plot);

        assertTrue(viewer.distanceToSqr(plotCenter) > 24.0 * 24.0);
        try (MockedStatic<FrequencySpace> space = mockStatic(FrequencySpace.class)) {
            space.when(() -> FrequencySpace.distanceSquaredMeters(level, viewer, plotCenter)).thenReturn(4.0, 625.0);
            assertTrue(FrequencySignalVisualization.withinViewerRange(level, viewer, plot));
            assertFalse(FrequencySignalVisualization.withinViewerRange(level, viewer, plot));
            space.verify(() -> FrequencySpace.distanceSquaredMeters(level, viewer, plotCenter), times(2));
        }
    }

}
