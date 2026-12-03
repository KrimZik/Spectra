package com.krimzik.spectra.api;

import com.krimzik.spectra.api.TRx.FrequencyEmitter;
import com.krimzik.spectra.api.TRx.FrequencyReceiver;
import com.krimzik.spectra.math.FrequencyMath;
import com.krimzik.spectra.math.WaveMultipathMath;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class FrequencyReceptionPhaseTest {
    private record Emitter(Vec3 position, FrequencySignal signal) implements FrequencyEmitter {}
    private record Receiver(Vec3 position, double tunedFrequencyHz, double toleranceHz) implements FrequencyReceiver {}
    private record Candidate(FrequencyEmitter emitter, FrequencySignal signal, double distanceSquared) implements FrequencyReceptionBatch.Candidate {}

    private static FrequencyReceptionBatch batch(FrequencySignal signal, double amplitude, double delay, double[] phases) {
        var receiver = new Receiver(Vec3.ZERO, signal.frequencyHz(), 0.0);
        var candidates = List.of(new Candidate(new Emitter(Vec3.ZERO, signal), signal, 1.0));
        return new FrequencyReceptionBatch(receiver, 42, Vec3.ZERO, signal.frequencyHz(), 0, 0, 0, candidates, new double[]{99, amplitude}, new double[]{99, delay}, phases, 1);
    }

    @Test
    void directReceptionPreservesExistingSampling() {
        var signal = new FrequencySignal(915_000_003.0, 2, 0.7, 299_792_458);
        double delay = 13.7 / signal.propagationSpeed();
        var batch = batch(signal, 0.3, delay, null);
        assertEquals(FrequencyMath.phaseAtTime(signal.frequencyHz(), 0, signal.phaseRadians(), delay), batch.receivedPhaseRadians(0), 0.0);
        long tick = 1L << 54;
        assertEquals(FrequencyMath.sampleSineAtTick(signal.frequencyHz(), 0.3, signal.phaseRadians(), tick, delay), batch.sampleReceivedAtTick(0, tick), 0.0);
        assertEquals(0.3 * Math.sin(FrequencyMath.phaseAtTime(signal.frequencyHz(), 123.456, signal.phaseRadians(), delay)), batch.sampleReceived(0, 123.456), 0.0);
    }

    @Test
    void multipathPhaseDoesNotApplyDirectDelayTwice() {
        var signal = new FrequencySignal(915_000_003.0, 2, 0.7, 299_792_458);
        double delay = 13.7 / signal.propagationSpeed();
        var acc = new WaveMultipathMath.Accumulator();
        acc.add(0.3, signal.frequencyHz(), delay, signal.phaseRadians());
        acc.add(0.2, signal.frequencyHz(), delay * 1.3, signal.phaseRadians() + Math.PI);
        var wave = acc.result();
        var batch = batch(signal, wave.amplitude(), delay, new double[]{99, wave.phaseRadians()});
        assertEquals(wave.phaseRadians(), batch.receivedPhaseRadians(0), 0.0);
        assertEquals(delay, batch.travelTimeSeconds(0), 0.0);
        assertSame(signal, batch.signal(0));
        assertEquals(wave.amplitude() * Math.sin(wave.phaseRadians()), batch.sampleReceived(0, 0), 1e-15);
        assertEquals(FrequencyMath.sampleSineAtTick(signal.frequencyHz(), wave.amplitude(), wave.phaseRadians(), 42, 0), batch.sampleReceivedAtTick(0, 42), 0.0);
        assertEquals(wave.power(), batch.receptionQuality(0).desiredPower(), 1e-15);
    }

    @Test
    void unknownReceptionRemainsUnknown() {
        var signal = new FrequencySignal(1e9, 1, 0, 299_792_458);
        var batch = batch(signal, Double.NaN, 0, new double[]{0, Double.NaN});
        assertTrue(Double.isNaN(batch.receivedPhaseRadians(0)));
        assertTrue(Double.isNaN(batch.sampleReceived(0, 0)));
        assertTrue(Double.isNaN(batch.sampleReceivedAtTick(0, 0)));
        assertTrue(Double.isNaN(batch.receptionQuality(0).sinrDb()));
    }

    @Test
    void directSlotInMixedBatchPreservesOriginalSampling() {
        var signal = new FrequencySignal(915_000_003.0, 2, 0.7, 299_792_458);
        double delay = 13.7 / signal.propagationSpeed();
        var direct = batch(signal, 0.3, delay, null);
        var mixed = batch(signal, 0.3, delay, new double[]{99, Double.NaN});
        assertEquals(direct.receivedPhaseRadians(0), mixed.receivedPhaseRadians(0), 0.0);
        assertEquals(direct.sampleReceivedAtTick(0, 1L << 54), mixed.sampleReceivedAtTick(0, 1L << 54), 0.0);
        assertEquals(direct.sampleReceived(0, 123.456), mixed.sampleReceived(0, 123.456), 0.0);
    }

    @Test
    void phaseArrayMustCoverBatchOffset() {
        var signal = new FrequencySignal(1e9, 1, 0, 299_792_458);
        assertThrows(IllegalArgumentException.class, () -> batch(signal, 1, 0, new double[]{0}));
    }
}