package com.krimzik.spectra.api;

import com.krimzik.spectra.api.TRx.FrequencyEmitter;
import com.krimzik.spectra.api.TRx.FrequencyReceiver;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class FrequencyReceptionQualityTest {
    private static final FrequencySignal SIGNAL = new FrequencySignal(915_000_000.0, 1.0, 0.0, 343.0);

    private record Emitter(Vec3 position, FrequencySignal signal) implements FrequencyEmitter {}
    private record Receiver(Vec3 position, double tunedFrequencyHz, double toleranceHz) implements FrequencyReceiver {}
    private record Candidate(FrequencyEmitter emitter, FrequencySignal signal, double distanceSquared) implements FrequencyReceptionBatch.Candidate {}

    private static FrequencyReceptionBatch batch(FrequencyEmitter[] emitters, double... amplitudes) {
        FrequencyReceptionBatch.Candidate[] candidates = new FrequencyReceptionBatch.Candidate[emitters.length];
        for (int i = 0; i < emitters.length; i++) {
            candidates[i] = new Candidate(emitters[i], SIGNAL, 1.0);
        }
        var receiver = new Receiver(Vec3.ZERO, SIGNAL.frequencyHz(), 0.0);
        return new FrequencyReceptionBatch(receiver, 42L, receiver.position(), receiver.tunedFrequencyHz(), receiver.bandwidthHz(), receiver.filterSkirtHz(), 0.0, List.of(candidates), amplitudes, new double[amplitudes.length], 0);
    }

    @Test
    void cleanReceptionHasUnboundedSinr() {
        var emitter = new Emitter(Vec3.ZERO, SIGNAL);
        var batch = batch(new FrequencyEmitter[]{emitter}, 0.8);
        var result = batch.receptionQuality(0);
        assertEquals(0.64, result.desiredPower(), 1.0e-12);
        assertEquals(0.0, result.interferencePower());
        assertEquals(Double.POSITIVE_INFINITY, result.sinrDb());
        assertTrue(result.meetsSinr(40.0));
        assertSame(emitter, batch.strongestReception().desiredEmitter());
    }

    @Test
    void coChannelPowerIsMeasuredWithoutSelectingAWinner() {
        var emitter = new Emitter(Vec3.ZERO, SIGNAL);
        var jammer = new Emitter(new Vec3(1, 0, 0), SIGNAL);
        var batch = batch(new FrequencyEmitter[]{emitter, jammer}, 0.2, 1.0);
        assertEquals(0.04, batch.receptionQuality(0).desiredPower(), 1.0e-12);
        assertEquals(1.0, batch.receptionQuality(0).interferencePower(), 1.0e-12);
        assertEquals(1, batch.receptionQuality(0).interferingEmitters());
        assertFalse(batch.receptionQuality(0).meetsSinr(10.0));
        assertTrue(batch.receptionQuality(1).meetsSinr(10.0));
        assertSame(jammer, batch.strongestReception().desiredEmitter());
    }

    @Test
    void sumsInterferencePowerOnce() {
        var a = new Emitter(Vec3.ZERO, SIGNAL);
        var b = new Emitter(new Vec3(1, 0, 0), SIGNAL);
        var c = new Emitter(new Vec3(2, 0, 0), SIGNAL);
        var batch = batch(new FrequencyEmitter[]{a, b, c}, 2.0, 1.0, 2.0);
        var result = new FrequencyReceptionQuality(batch, 1.0).result(0);
        assertEquals(4.0, result.desiredPower(), 1.0e-12);
        assertEquals(5.0, result.interferencePower(), 1.0e-12);
        assertEquals(2, result.interferingEmitters());
        assertEquals(10.0 * Math.log10(4.0 / 6.0), result.sinrDb(), 1.0e-12);
        assertTrue(result.meetsSinr(-5.0));
    }

    @Test
    void zeroAmplitudeHasNegativeInfiniteSinr() {
        var batch = batch(new FrequencyEmitter[]{new Emitter(Vec3.ZERO, SIGNAL)}, 0.0);
        assertEquals(0.0, batch.receptionQuality(0).desiredPower());
        assertEquals(Double.NEGATIVE_INFINITY, batch.receptionQuality(0).sinrDb());
        assertFalse(batch.receptionQuality(0).meetsSinr(-100.0));
    }

    @Test
    void emptyBatchHasNoStrongestEmitter() {
        var batch = batch(new FrequencyEmitter[0]);
        assertNull(batch.strongestReception().desiredEmitter());
        assertEquals(-1, batch.quality().strongestIndex());
        assertEquals(0.0, batch.quality().totalPower());
    }

    @Test
    void unknownMaterialPathsYieldUnknownSinr() {
        var a = new Emitter(Vec3.ZERO, SIGNAL);
        var b = new Emitter(new Vec3(1, 0, 0), SIGNAL);
        var batch = batch(new FrequencyEmitter[]{a, b}, 1.0, Double.NaN);
        assertEquals(1, batch.quality().unknownPaths());
        assertTrue(Double.isNaN(batch.receptionQuality(0).sinrDb()));
        assertTrue(Double.isNaN(batch.quality().totalPower()));
        assertFalse(batch.receptionQuality(0).meetsSinr(-120.0));
    }

    @Test
    void overflowedPowerHasUnknownSinr() {
        var batch = batch(new FrequencyEmitter[]{new Emitter(Vec3.ZERO, SIGNAL)}, Double.MAX_VALUE);
        assertTrue(Double.isNaN(batch.receptionQuality(0).sinrDb()));
    }

    @Test
    void noiseChangesSinrWithoutChangingTheSignal() {
        var batch = batch(new FrequencyEmitter[]{new Emitter(Vec3.ZERO, SIGNAL)}, 0.1);
        var result = new FrequencyReceptionQuality(batch, 0.01).result(0);
        assertEquals(0.01, result.desiredPower(), 1.0e-12);
        assertEquals(0.0, result.sinrDb(), 1.0e-12);
        assertFalse(result.meetsSinr(10.0));
        assertTrue(result.meetsSinr(-1.0));
    }

    @Test
    void respectsBatchArrayOffset() {
        var a = new Emitter(Vec3.ZERO, SIGNAL);
        var receiver = new Receiver(Vec3.ZERO, SIGNAL.frequencyHz(), 0.0);
        var batch = new FrequencyReceptionBatch(receiver, 1L, receiver.position(), receiver.tunedFrequencyHz(), receiver.bandwidthHz(), receiver.filterSkirtHz(), 0.0, List.of(new Candidate(a, SIGNAL, 1.0)), new double[]{1000.0, 0.5}, new double[]{0.0, 1.0}, 1);
        assertEquals(0.25, batch.receptionQuality(0).desiredPower(), 1.0e-12);
    }

    @Test
    void rejectsInvalidNoiseAndThreshold() {
        var batch = batch(new FrequencyEmitter[]{new Emitter(Vec3.ZERO, SIGNAL)}, 1.0);
        assertThrows(IllegalArgumentException.class, () -> new FrequencyReceptionQuality(batch, -1.0));
        assertThrows(IllegalArgumentException.class, () -> new FrequencyReceptionQuality(batch, Double.NaN));
        assertThrows(IllegalArgumentException.class, () -> batch.receptionQuality(0).meetsSinr(Double.NaN));
    }

    @Test
    void repeatedQueriesReturnDeterministicNumbers() {
        var a = new Emitter(Vec3.ZERO, SIGNAL);
        var b = new Emitter(new Vec3(1, 0, 0), SIGNAL);
        var batch = batch(new FrequencyEmitter[]{a, b}, 4.0, 1.0);
        var quality = batch.quality();
        for (int i = 0; i < 100; i++) {
            assertSame(quality, batch.quality());
            assertEquals(16.0, batch.receptionQuality(0).desiredPower());
            assertEquals(1.0, batch.receptionQuality(0).interferencePower());
            assertEquals(1.0, batch.receptionQuality(1).desiredPower());
            assertEquals(16.0, batch.receptionQuality(1).interferencePower());
        }
    }
}