package com.krimzik.spectra.api.material;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class FrequencySignalStrengthCurveTest {
    @Test
    void airPathFadesWithActualDistanceFalloff() {
        assertEquals(1.0, FrequencySignalStrengthCurve.amplitudeAt(1.0, 40.0, 0.0, 0.0, 0.0, 0.0, 1.0), 1.0e-14);
        assertEquals(0.1, FrequencySignalStrengthCurve.amplitudeAt(1.0, 40.0, 0.25, 0.0, 0.0, 0.0, 1.0), 1.0e-14);
        assertEquals(0.025, FrequencySignalStrengthCurve.amplitudeAt(1.0, 40.0, 1.0, 0.0, 0.0, 0.0, 1.0), 1.0e-14);
    }

    @Test
    void materialAttenuationUsesTraversedDistanceNotTotalDistance() {
        double atBoundary = FrequencySignalStrengthCurve.amplitudeAt(1.0, 10.0, 0.5, 0.5, 0.0, 3.0, 1.0);
        double atEnd = FrequencySignalStrengthCurve.amplitudeAt(1.0, 10.0, 1.0, 0.5, 0.0, 3.0, 1.0);
        assertEquals(0.2, atBoundary, 1.0e-14);
        assertEquals(0.1 * Math.pow(10.0, -15.0 / 20.0), atEnd, 1.0e-14);
    }

    @Test
    void attenuationAndBoundaryTransmissionAreBothApplied() {
        double actual = FrequencySignalStrengthCurve.amplitudeAt(1.0, 10.0, 1.0, 0.5, 3.0, 2.0, 0.6);
        double expected = 0.1 * Math.pow(10.0, -13.0 / 20.0) * 0.6;
        assertEquals(expected, actual, 1.0e-14);
    }

    @Test
    void preventsInvalidSignalSamples() {
        assertThrows(IllegalArgumentException.class, () -> FrequencySignalStrengthCurve.amplitudeAt(1.0, 10.0, 0.3, 0.4, 0.0, 0.0, 1.0));
        assertThrows(IllegalArgumentException.class, () -> FrequencySignalStrengthCurve.amplitudeAt(1.0, 10.0, 1.1, 0.0, 0.0, 0.0, 1.0));
        assertThrows(IllegalArgumentException.class, () -> FrequencySignalStrengthCurve.amplitudeAt(1.0, 10.0, 0.5, 0.0, 0.0, 0.0, Double.NaN));
    }
}
