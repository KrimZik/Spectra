package com.krimzik.spectra.dev;

import com.krimzik.spectra.api.FrequencySpace;
import com.krimzik.spectra.api.material.FrequencySignalPathDetail;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import org.mockito.MockedStatic;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.times;

class FrequencySignalVisualizationTest {
    private static FrequencySignalVisualization.Trace trace(BlockPos pos) {
        var span = new FrequencySignalPathDetail.Span(0.0, 1.0, ResourceLocation.fromNamespaceAndPath("spectra", "air"), 0.0, 0.0, 1.0);
        return new FrequencySignalVisualization.Trace(pos, 1.0, 915_000_000.0, 20_000.0, 0.5, 0.2, 5.0, 15.0, FrequencySignalVisualization.Status.RECEIVABLE, 0.0, 1.0, 0.2, 0, true, false, List.of(span), null);
    }

    @Test
    void rangeSamplesCoverNearFieldAndConfiguredOuterRange() {
        assertEquals(1.0, FrequencySignalVisualization.rangeSampleDistance(0));
        assertEquals(8.0, FrequencySignalVisualization.rangeSampleDistance(1));
        assertEquals(256.0, FrequencySignalVisualization.rangeSampleDistance(FrequencySignalVisualization.RANGE_SAMPLES - 1));
    }

    @Test
    void rangeSamplesDoNotTreatUnavailableGeometryAsNoSignal() {
        assertEquals(FrequencySignalVisualization.SAMPLE_ABOVE, FrequencySignalVisualization.classifySample(true, 0.02, 0.01));
        assertEquals(FrequencySignalVisualization.SAMPLE_BELOW, FrequencySignalVisualization.classifySample(true, 0.001, 0.01));
        assertEquals(FrequencySignalVisualization.SAMPLE_UNKNOWN, FrequencySignalVisualization.classifySample(false, 0.02, 0.01));
        assertEquals(FrequencySignalVisualization.SAMPLE_UNKNOWN, FrequencySignalVisualization.classifySample(true, Double.NaN, 0.01));
    }

    @Test
    void rangeReplyCopiesSampleArrays() {
        float[] distances = new float[FrequencySignalVisualization.RANGE_SEGMENTS];
        byte[] samples = new byte[FrequencySignalVisualization.RANGE_SEGMENTS * FrequencySignalVisualization.RANGE_SAMPLES];
        samples[0] = FrequencySignalVisualization.SAMPLE_ABOVE;
        var reply = new FrequencySignalVisualization.RangeReply(BlockPos.ZERO, FrequencySignalVisualization.OK, distances, Vec3.ZERO, 0.01, samples, false);
        distances[0] = 8;
        samples[0] = FrequencySignalVisualization.SAMPLE_BELOW;
        assertEquals(0.0f, reply.distances()[0]);
        assertEquals(FrequencySignalVisualization.SAMPLE_ABOVE, reply.samples()[0]);
    }

    @Test
    void partialRangeReplyExposesMeasuredEnvelopeWithoutWaitingForCompletion() {
        float[] distances = new float[FrequencySignalVisualization.RANGE_SEGMENTS];
        Arrays.fill(distances, -1.0f);
        distances[0] = 8.0f;
        distances[1] = 16.0f;
        distances[3] = 0.0f;
        distances[4] = Float.NaN;
        byte[] samples = new byte[FrequencySignalVisualization.RANGE_SEGMENTS * FrequencySignalVisualization.RANGE_SAMPLES];
        var reply = new FrequencySignalVisualization.RangeReply(BlockPos.ZERO, FrequencySignalVisualization.OK, distances, Vec3.ZERO, 0.01, samples, false);
        assertFalse(reply.finished());
        assertEquals(2, reply.envelopeDirections());
        assertTrue(reply.hasEnvelopePoint(0));
        assertTrue(reply.hasEnvelopePoint(1));
        assertFalse(reply.hasEnvelopePoint(2));
        assertFalse(reply.hasEnvelopePoint(3));
        assertFalse(reply.hasEnvelopePoint(4));
    }

    @Test
    void allowsMoreThanTwentySignalTraces() {
        var pos = new BlockPos(0, 64, 0);
        assertEquals(100, new FrequencySignalVisualization.Reply(pos, FrequencySignalVisualization.OK, 100, Collections.nCopies(100, trace(pos))).traces().size());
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
        assertThrows(IllegalArgumentException.class, () -> new FrequencySignalVisualization.Trace(pos, 1.0, 915_000_000.0, 0.0, 1.0, 1.0, 1.0, Double.POSITIVE_INFINITY, FrequencySignalVisualization.Status.RECEIVABLE, 0.0, 1.0, 1.0, 0, true, false, Collections.nCopies(FrequencySignalPathDetail.MAX_SPANS + 1, span), null));
    }
    @Test
    void emitterPlotCoordinatesSurviveForClientSideShipProjection() {
        Vec3 plotCenter = new Vec3(32_000_000.5, 72.5, -31_000_000.5);
        assertEquals(new BlockPos(32_000_000, 72, -31_000_001), FrequencySignalVisualization.emitterPlotPos(plotCenter));
    }

    @Test
    void crowdedViewRefreshesLessFrequently() {
        assertEquals(4, FrequencySignalVisualization.refreshInterval(0));
        assertEquals(4, FrequencySignalVisualization.refreshInterval(1));
        assertEquals(4, FrequencySignalVisualization.refreshInterval(4));
        assertEquals(10, FrequencySignalVisualization.refreshInterval(5));
        assertEquals(10, FrequencySignalVisualization.refreshInterval(20));
    }

    @Test
    void sublevelViewerRangeUsesProjectedDistance() {
        Level level = mock(Level.class);
        Vec3 viewer = new Vec3(4.5, 70.5, 4.5);
        BlockPos plot = new BlockPos(32_000_000, 70, 32_000_000);
        Vec3 plotCenter = Vec3.atCenterOf(plot);

        assertTrue(viewer.distanceToSqr(plotCenter) > 256.0 * 256.0);
        try (MockedStatic<FrequencySpace> space = mockStatic(FrequencySpace.class)) {
            space.when(() -> FrequencySpace.distanceSquaredMeters(level, viewer, plotCenter)).thenReturn(4.0, 66_049.0);
            assertTrue(FrequencySignalVisualization.withinViewerRange(level, viewer, plot));
            assertFalse(FrequencySignalVisualization.withinViewerRange(level, viewer, plot));
            space.verify(() -> FrequencySpace.distanceSquaredMeters(level, viewer, plotCenter), times(2));
        }
    }
}