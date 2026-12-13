package com.krimzik.spectra.api;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class FrequencyArrivalSnapshotTest {
    @Test
    void finiteWindowPreservesBeatingBetweenDifferentFrequencies() {
        var snapshot = new FrequencyArrivalSnapshot(123, 0, false, List.of(new FrequencyArrivalSnapshot.Arrival(99, 0, 1, 0.02, 0), new FrequencyArrivalSnapshot.Arrival(101, 0, 1, 0.03, Math.PI)));
        assertEquals(0, snapshot.sampleRepresentative(0), 1e-12);
        double start = 0.07, duration = 0.13;
        double sum = 0;
        int samples = 65536;
        for (int i = 0; i < samples; i++) {
            double sample = snapshot.sampleRepresentative(start + duration * (i + 0.5) / samples);
            sum += sample * sample;
        }
        assertEquals(sum / samples, snapshot.meanSquare(start, duration), 1e-7);
        assertTrue(snapshot.meanSquare(0.2, 0.02) > snapshot.meanSquare(0, 0.02));
    }

    @Test
    void coherentEqualFrequenciesCancelAndInvalidResultsRemainUnknown() {
        var snapshot = new FrequencyArrivalSnapshot(123, 0, false, List.of(new FrequencyArrivalSnapshot.Arrival(10, 0, 1, 0.01, 0), new FrequencyArrivalSnapshot.Arrival(10, 0, 1, 0.01, Math.PI)));
        assertEquals(0, snapshot.meanSquare(-0.01, 0.1), 1e-12);
        var invalid = new FrequencyArrivalSnapshot(123, Double.NaN, false, List.of());
        assertTrue(Double.isNaN(invalid.meanSquare(0, 0.1)));
        assertTrue(Double.isNaN(invalid.sampleRepresentative(0)));
        assertThrows(IllegalArgumentException.class, () -> snapshot.meanSquare(0, 0));
    }
}
