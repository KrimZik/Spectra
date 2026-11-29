package com.krimzik.spectra.api;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class FrequencySpectrumTest {
    @Test
    void exactCarrierIsUnaffected() {
        assertEquals(1.0, FrequencySpectrum.receivedPowerFraction(915_000_000, 0, 915_000_000, 0, 0));
        assertEquals(0.0, FrequencySpectrum.receivedPowerFraction(915_001_000, 0, 915_000_000, 0, 0));
    }

    @Test
    void fullyOverlappingFlatBandsTransferAllPower() {
        assertEquals(1.0, FrequencySpectrum.receivedPowerFraction(915_000_000, 20_000, 915_000_000, 20_000, 0), 1.0e-12);
    }

    @Test
    void adjacentBandTransmitsOnlyItsOverlap() {
        assertEquals(0.25, FrequencySpectrum.receivedPowerFraction(915_015_000, 20_000, 915_000_000, 20_000, 0), 1.0e-12);
    }

    @Test
    void widebandTransmitterDistributesPower() {
        assertEquals(0.2, FrequencySpectrum.receivedPowerFraction(915_000_000, 100_000, 915_000_000, 20_000, 0), 1.0e-12);
    }

    @Test
    void zeroBandwidthReceiverDoesNotIntegrateFlatSpectrum() {
        assertEquals(0.0, FrequencySpectrum.receivedPowerFraction(915_000_000, 20_000, 915_000_000, 0, 0));
    }

    @Test
    void filterSkirtAdmitsPartialAdjacentInterference() {
        assertEquals(0.5, FrequencySpectrum.receivedPowerFraction(915_015_000, 0, 915_000_000, 20_000, 10_000), 1.0e-12);
        assertEquals(0.25, FrequencySpectrum.receivedPowerFraction(915_020_000, 20_000, 915_000_000, 20_000, 10_000), 1.0e-12);
    }

    @Test
    void receivedAmplitudeUsesSquareRootOfPowerFraction() {
        assertEquals(0.5, FrequencySpectrum.receivedAmplitude(1.0, 0.25), 1.0e-12);
    }

    @Test
    void invalidSpectrumIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> FrequencySpectrum.validate(0.0, 0.0));
        assertThrows(IllegalArgumentException.class, () -> FrequencySpectrum.validate(100.0, -1.0));
        assertThrows(IllegalArgumentException.class, () -> FrequencySpectrum.validate(100.0, 300.0));
    }
}