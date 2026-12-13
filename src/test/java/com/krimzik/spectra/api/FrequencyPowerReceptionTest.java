package com.krimzik.spectra.api;

import com.krimzik.spectra.api.TRx.FrequencyEmitter;
import com.krimzik.spectra.api.TRx.FrequencyReceiver;
import com.krimzik.spectra.math.FrequencyPropagation;
import com.krimzik.spectra.api.material.FrequencyMaterialConfig;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.mockStatic;

class FrequencyPowerReceptionTest {
    private static final double FREQUENCY = 915_000_000.0;

    private record Emitter(Vec3 position, FrequencySignal signal) implements FrequencyEmitter {}
    private record Candidate(FrequencyEmitter emitter, FrequencySignal signal, double distanceSquared) implements FrequencyReceptionBatch.Candidate {}

    private static final class Receiver implements FrequencyReceiver {
        FrequencyReceiverProperties properties = FrequencyReceiverProperties.DEFAULT;

        @Override public Vec3 position() { return Vec3.ZERO; }
        @Override public double tunedFrequencyHz() { return FREQUENCY; }
        @Override public double toleranceHz() { return 12_500.0; }
        @Override public FrequencyReceiverProperties receptionProperties() { return properties; }
    }

    private static FrequencyReceptionBatch batch(Receiver receiver, double... powers) {
        var signal = FrequencySignal.rf(FREQUENCY, 5.0, 25_000.0);
        List<Candidate> candidates = new ArrayList<>();
        double[] amplitudes = new double[powers.length];
        for (int i = 0; i < powers.length; i++) {
            candidates.add(new Candidate(new Emitter(new Vec3(i + 1, 0, 0), signal), signal, 1.0));
            amplitudes[i] = Math.sqrt(powers[i]);
        }
        var requirements = FrequencyReceptionRequirements.capture(receiver, receiver.bandwidthHz(), receiver.filterSkirtHz());
        return new FrequencyReceptionBatch(receiver, 0L, Vec3.ZERO, FREQUENCY, receiver.bandwidthHz(), receiver.filterSkirtHz(), requirements, candidates, amplitudes, new double[powers.length], null, null, 0);
    }

    @Test
    void powerUnitsRoundTrip() {
        assertEquals(0.001, FrequencyPower.wattsFromDbm(0.0), 1e-15);
        assertEquals(1.0, FrequencyPower.wattsFromDbm(30.0), 1e-15);
        assertEquals(36.989700043, FrequencyPower.dbmFromWatts(5.0), 1e-9);
        assertEquals(Double.NEGATIVE_INFINITY, FrequencyPower.dbmFromWatts(0.0));
        assertEquals(0.0, FrequencyPower.wattsFromDbm(Double.NEGATIVE_INFINITY));
    }

    @Test
    void calibratedSignalMatchesFriisAtDistance() {
        var signal = FrequencySignal.rf(FREQUENCY, 5.0, 25_000.0, 3.0, 0.0);
        double amplitude = FrequencyPropagation.amplitudeAtDistance(signal.amplitude(), 100.0);
        double expected = 5.0 * Math.pow(10.0, 0.3) * Math.pow(signal.wavelength() / (4.0 * Math.PI * 100.0), 2.0);
        assertEquals(expected, amplitude * amplitude, expected * 1e-12);
        var lowFrequency = FrequencySignal.rf(1_000_000.0, 1.0, 0.0);
        double farAmplitude = FrequencyPropagation.amplitudeAtDistance(lowFrequency.amplitude(), 1000.0);
        assertEquals(lowFrequency.wavelength() / (4.0 * Math.PI * 1000.0), farAmplitude, 1e-12);
    }

    @Test
    void receiverNoiseScalesWithBandwidthAndNoiseFigure() {
        double a = FrequencyPower.thermalNoiseWatts(1_000.0, 0.0);
        assertEquals(-143.975, FrequencyPower.dbmFromWatts(a), 0.02);
        assertEquals(a * 10.0, FrequencyPower.thermalNoiseWatts(10_000.0, 0.0), a * 1e-10);
        assertEquals(a * 10.0, FrequencyPower.thermalNoiseWatts(1_000.0, 10.0), a * 1e-10);
        assertTrue(FrequencyPower.thermalNoiseWatts(0.0, 0.0) > 0.0);
    }

    @Test
    void weakAndJammedSignalsRemainInBatch() {
        var receiver = new Receiver();
        receiver.properties = new FrequencyReceiverProperties(-110.0, 10.0);
        var batch = batch(receiver, 1e-12, 1e-10, 1e-16);
        assertEquals(3, batch.size());
        assertTrue(batch.isDetectable(0));
        assertFalse(batch.isReceivable(0));
        assertTrue(batch.isReceivable(1));
        assertFalse(batch.isDetectable(2));
        assertFalse(batch.isReceivable(2));
    }

    @Test
    void receiverGainAndCapturedSettingsAreConsistent() {
        var receiver = new Receiver();
        receiver.properties = new FrequencyReceiverProperties(-110.0, 0.0, 10.0, 6.0);
        var batch = batch(receiver, 2e-15);
        assertEquals(2e-14, batch.receivedPowerWatts(0), 1e-26);
        assertTrue(batch.isDetectable(0));
        assertTrue(batch.isReceivable(0));
        receiver.properties = new FrequencyReceiverProperties(-80.0, 30.0);
        assertTrue(batch.isReceivable(0));
        assertFalse(batch(receiver, 2e-15).isDetectable(0));
    }

    @Test
    void unknownReceptionIsNeverDecodable() {
        var receiver = new Receiver();
        var batch = batch(receiver, 1.0, Double.NaN);
        assertTrue(batch.isDetectable(0));
        assertFalse(batch.isReceivable(0));
        assertFalse(batch.isDetectable(1));
        assertTrue(Double.isNaN(batch.receivedPowerDbm(1)));
    }

    @Test
    void rejectsInvalidCalibration() {
        assertThrows(IllegalArgumentException.class, () -> FrequencySignal.rf(FREQUENCY, -1.0, 0.0));
        assertThrows(IllegalArgumentException.class, () -> new FrequencyReceiverProperties(-110.0, 0.0, 0.0, -1.0));
        assertThrows(IllegalArgumentException.class, () -> new FrequencyReceiverProperties(Double.NEGATIVE_INFINITY, 0.0));
    }

    @Test
    void environmentalNoiseAddsExternalNoiseWithoutChangingReceiverThresholds() {
        var properties = new FrequencyReceiverProperties(-110.0, 6.0, 10.0, 6.0);
        double thermal = FrequencyPower.thermalNoiseWatts(1.0, 0.0);
        double[] external = {1.0, 10.0, 100.0, 1000.0};
        var baseline = properties.capture(1000.0, 200.0, FrequencyEnvironmentalNoise.NORMAL);
        assertEquals(FrequencyPower.thermalNoiseWatts(1.0, 6.0) / 10.0 * 1200.0, baseline.noisePower(), 1.0e-28);
        for (var environment : FrequencyEnvironmentalNoise.values()) {
            var captured = properties.capture(1000.0, 200.0, environment);
            double expected = thermal * (external[environment.ordinal()] + FrequencyPower.powerRatio(6.0) - 1.0) * 1200.0 / 10.0;
            assertEquals(expected, captured.noisePower(), expected * 1.0e-12);
            assertEquals(baseline.minimumPower(), captured.minimumPower());
            assertEquals(baseline.minimumRatio(), captured.minimumRatio());
            assertEquals(baseline.antennaGain(), captured.antennaGain());
        }
    }

    @Test
    void capturedNoisePresetChangesDecodabilityButNotSignalPower() {
        var receiver = new Receiver();
        try (var config = mockStatic(FrequencyMaterialConfig.class, CALLS_REAL_METHODS)) {
            config.when(FrequencyMaterialConfig::environmentalNoise).thenReturn(FrequencyEnvironmentalNoise.NORMAL);
            var normal = batch(receiver, 2.0e-14);
            assertTrue(normal.isReceivable(0));
            config.when(FrequencyMaterialConfig::environmentalNoise).thenReturn(FrequencyEnvironmentalNoise.EXTREME);
            var noisy = batch(receiver, 2.0e-14);
            assertTrue(noisy.isDetectable(0));
            assertFalse(noisy.isReceivable(0));
            assertTrue(normal.isReceivable(0));
            assertEquals(normal.receivedPowerWatts(0), noisy.receivedPowerWatts(0));
            assertTrue(noisy.quality().noisePower() > normal.quality().noisePower());
        }
    }
}
