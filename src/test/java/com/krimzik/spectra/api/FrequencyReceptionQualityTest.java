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
        return new FrequencyReceptionBatch(new Receiver(Vec3.ZERO, SIGNAL.frequencyHz(), 0.0), 42L, List.of(candidates), amplitudes, new double[amplitudes.length], 0);
    }

    @Test
    void automaticallyMarksCleanReception() {
        var emitter = new Emitter(Vec3.ZERO, SIGNAL);
        var batch = batch(new FrequencyEmitter[]{emitter}, 0.8);
        assertEquals(FrequencyReceptionQuality.Status.RECEIVABLE, batch.receptionStatus(0));
        assertTrue(batch.receptionQuality(0).receivable());
        assertEquals(0.64, batch.receptionQuality(0).desiredPower(), 1.0e-12);
        assertEquals(Double.POSITIVE_INFINITY, batch.receptionQuality(0).sinrDb());
        assertSame(emitter, batch.strongestReception().desiredEmitter());
    }

    @Test
    void automaticallyMarksCoChannelInterference() {
        var emitter = new Emitter(Vec3.ZERO, SIGNAL);
        var jammer = new Emitter(new Vec3(1, 0, 0), SIGNAL);
        var batch = batch(new FrequencyEmitter[]{emitter, jammer}, 0.2, 1.0);
        assertEquals(FrequencyReceptionQuality.Status.INTERFERED, batch.receptionStatus(0));
        assertEquals(FrequencyReceptionQuality.Status.RECEIVABLE, batch.receptionStatus(1));
        assertEquals(0.04, batch.receptionQuality(0).desiredPower(), 1.0e-12);
        assertEquals(1.0, batch.receptionQuality(0).interferencePower(), 1.0e-12);
        assertEquals(1, batch.receptionQuality(0).interferingEmitters());
        assertSame(jammer, batch.strongestReception().desiredEmitter());
    }

    @Test
    void sumsInterferencePowerOnce() {
        var a = new Emitter(Vec3.ZERO, SIGNAL);
        var b = new Emitter(new Vec3(1, 0, 0), SIGNAL);
        var c = new Emitter(new Vec3(2, 0, 0), SIGNAL);
        var batch = batch(new FrequencyEmitter[]{a, b, c}, 2.0, 1.0, 2.0);
        var quality = new FrequencyReceptionQuality(batch, true, 1.0, -5.0);
        var result = quality.result(0);
        assertEquals(4.0, result.desiredPower(), 1.0e-12);
        assertEquals(5.0, result.interferencePower(), 1.0e-12);
        assertEquals(2, result.interferingEmitters());
        assertEquals(10.0 * Math.log10(4.0 / 6.0), result.sinrDb(), 1.0e-12);
        assertEquals(FrequencyReceptionQuality.Status.RECEIVABLE, quality.status(0));
    }

    @Test
    void reportsNoSignalForZeroAmplitude() {
        var emitter = new Emitter(Vec3.ZERO, SIGNAL);
        var batch = batch(new FrequencyEmitter[]{emitter}, 0.0);
        assertEquals(FrequencyReceptionQuality.Status.NO_SIGNAL, batch.receptionStatus(0));
        assertEquals(Double.NEGATIVE_INFINITY, batch.receptionQuality(0).sinrDb());
    }

    @Test
    void missingCandidatesProduceNoSignal() {
        var batch = batch(new FrequencyEmitter[0]);
        assertEquals(FrequencyReceptionQuality.Status.NO_SIGNAL, batch.strongestReception().status());
        assertEquals(-1, batch.quality().strongestIndex());
    }

    @Test
    void unknownMaterialPathCannotBeClassifiedAsClean() {
        var a = new Emitter(Vec3.ZERO, SIGNAL);
        var b = new Emitter(new Vec3(1, 0, 0), SIGNAL);
        var batch = batch(new FrequencyEmitter[]{a, b}, 1.0, Double.NaN);
        assertEquals(FrequencyReceptionQuality.Status.UNKNOWN, batch.receptionStatus(0));
        assertEquals(FrequencyReceptionQuality.Status.UNKNOWN, batch.receptionStatus(1));
        assertEquals(1, batch.quality().unknownPaths());
        assertTrue(Double.isNaN(batch.receptionQuality(0).sinrDb()));
    }

    @Test
    void overflowedPowerIsUnknown() {
        var a = new Emitter(Vec3.ZERO, SIGNAL);
        var batch = batch(new FrequencyEmitter[]{a}, Double.MAX_VALUE);
        assertEquals(FrequencyReceptionQuality.Status.UNKNOWN, batch.receptionStatus(0));
    }

    @Test
    void disabledModeDoesNotCalculateQuality() {
        var a = new Emitter(Vec3.ZERO, SIGNAL);
        var batch = batch(new FrequencyEmitter[]{a}, 1.0);
        var quality = new FrequencyReceptionQuality(batch, false, 0.0, 10.0);
        assertEquals(FrequencyReceptionQuality.Status.DISABLED, quality.status(0));
        assertEquals(FrequencyReceptionQuality.Status.DISABLED, quality.strongest().status());
        assertFalse(quality.strongest().receivable());
    }

    @Test
    void configurableNoiseCanMakeCleanSignalInterfered() {
        var a = new Emitter(Vec3.ZERO, SIGNAL);
        var batch = batch(new FrequencyEmitter[]{a}, 0.1);
        var quality = new FrequencyReceptionQuality(batch, true, 0.01, 10.0);
        assertEquals(FrequencyReceptionQuality.Status.INTERFERED, quality.status(0));
        assertEquals(0.0, quality.result(0).sinrDb(), 1.0e-12);
    }

    @Test
    void respectsBatchArrayOffset() {
        var a = new Emitter(Vec3.ZERO, SIGNAL);
        var batch = new FrequencyReceptionBatch(new Receiver(Vec3.ZERO, SIGNAL.frequencyHz(), 0.0), 1L,
                List.of(new Candidate(a, SIGNAL, 1.0)), new double[]{1000.0, 0.5}, new double[]{0.0, 1.0}, 1);
        assertEquals(0.25, batch.receptionQuality(0).desiredPower(), 1.0e-12);
    }

    @Test
    void rejectsInvalidNoiseAndThreshold() {
        var a = new Emitter(Vec3.ZERO, SIGNAL);
        var batch = batch(new FrequencyEmitter[]{a}, 1.0);
        assertThrows(IllegalArgumentException.class, () -> new FrequencyReceptionQuality(batch, true, -1.0, 10.0));
        assertThrows(IllegalArgumentException.class, () -> new FrequencyReceptionQuality(batch, true, 0.0, Double.NaN));
    }

    @Test
    void statusIsDeterministicForRepeatedQueries() {
        var a = new Emitter(Vec3.ZERO, SIGNAL);
        var b = new Emitter(new Vec3(1, 0, 0), SIGNAL);
        var batch = batch(new FrequencyEmitter[]{a, b}, 4.0, 1.0);
        var quality = batch.quality();
        for (int i = 0; i < 100; i++) {
            assertSame(quality, batch.quality());
            assertEquals(FrequencyReceptionQuality.Status.RECEIVABLE, batch.receptionStatus(0));
            assertEquals(FrequencyReceptionQuality.Status.INTERFERED, batch.receptionStatus(1));
        }
    }
}