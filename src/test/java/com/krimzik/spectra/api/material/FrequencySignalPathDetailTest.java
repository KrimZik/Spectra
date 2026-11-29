package com.krimzik.spectra.api.material;

import com.krimzik.spectra.math.WaveBoundaryMath;
import com.krimzik.spectra.propagation.WaveMedium;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class FrequencySignalPathDetailTest {
    private static MinecraftWaveMediumResolver resolver() {
        return new MinecraftWaveMediumResolver(new WaveMedium(343.0, 1.0, 0.0), Map.of(FrequencyMaterialClassifier.STONE, new WaveMedium(3000.0, 3.0, 0.0)), List.of());
    }

    @Test
    void materialBoundaryPreservesLossAndTransmission() {
        var collector = new FrequencySignalPathDetail.Collector(resolver(), 915_000_127.0, 10.0, true, true);
        collector.acceptWithLoss(FrequencyMaterialClassifier.AIR, 0.0, 0.5, 0, 0.0);
        collector.acceptWithLoss(FrequencyMaterialClassifier.STONE, 0.5, 1.0, 1, 3.0);

        var result = collector.finish(true, 1.0);
        assertTrue(result.complete());
        assertEquals(2, result.spans().size());
        assertEquals(1, result.materialChanges());
        double expectedTransmission = WaveBoundaryMath.transmissionAmplitudeFactor(1.0, 3.0);
        assertEquals(expectedTransmission, result.transmission(), 1.0e-14);
        assertEquals(expectedTransmission, result.spans().get(1).transmission(), 1.0e-14);
        assertEquals(0.1 * Math.pow(10.0, -result.totalLossDb() / 20.0) * expectedTransmission, result.predictedAmplitude(), 1.0e-14);
    }

    @Test
    void adjacentIdenticalMaterialRegionsAreMerged() {
        var collector = new FrequencySignalPathDetail.Collector(resolver(), 915_000_127.0, 10.0, true, true);
        collector.acceptWithLoss(FrequencyMaterialClassifier.AIR, 0.0, 0.4, 0, 0.0);
        collector.acceptWithLoss(FrequencyMaterialClassifier.AIR, 0.4, 1.0, 0, 0.0);
        var result = collector.finish(true, 1.0);
        assertEquals(1, result.spans().size());
        assertEquals(0, result.materialChanges());
        assertEquals(0.1, result.predictedAmplitude(), 1.0e-14);
    }

    @Test
    void partialMaterialPathsAreNeverMarkedComplete() {
        var collector = new FrequencySignalPathDetail.Collector(resolver(), 915_000_127.0, 10.0, true, true);
        collector.acceptWithLoss(FrequencyMaterialClassifier.AIR, 0.0, 0.5, 0, 0.0);
        var result = collector.finish(false, 1.0);
        assertFalse(result.complete());
        assertTrue(result.spans().isEmpty());
    }

    @Test
    void spanCapPreventsUnboundedVisualizationMemory() {
        var collector = new FrequencySignalPathDetail.Collector(resolver(), 915_000_127.0, 10.0, true, false);
        for (int i = 0; i < 100; i++) {
            double a = i / 100.0;
            double b = (i + 1) / 100.0;
            collector.acceptWithLoss(i % 2 == 0 ? FrequencyMaterialClassifier.AIR : FrequencyMaterialClassifier.STONE, a, b, 0, 0.0);
        }
        var result = collector.finish(true, 1.0);
        assertTrue(result.limited());
        assertEquals(FrequencySignalPathDetail.MAX_SPANS, result.spans().size());
    }
}
