package com.krimzik.spectra.api;

import com.krimzik.spectra.api.TRx.FrequencyEmitter;
import com.krimzik.spectra.api.TRx.FrequencyReceiver;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class FrequencyReceptionCapturedTuningTest {
    private static final class MutableReceiver implements FrequencyReceiver {
        Vec3 position = Vec3.ZERO;
        double frequency = 915_000_000.0;
        double bandwidth = 10_000.0;
        double skirt = 2_000.0;

        @Override public Vec3 position() { return position; }
        @Override public double tunedFrequencyHz() { return frequency; }
        @Override public double toleranceHz() { return 6_000.0; }
        @Override public double bandwidthHz() { return bandwidth; }
        @Override public double filterSkirtHz() { return skirt; }
    }

    private record Emitter(Vec3 position, FrequencySignal signal) implements FrequencyEmitter {}
    private record Candidate(FrequencyEmitter emitter, FrequencySignal signal, double distanceSquared) implements FrequencyReceptionBatch.Candidate {}

    @Test
    void deliveredBatchRetainsCapturedTuningAfterReceiverMovesAndRetunes() {
        MutableReceiver receiver = new MutableReceiver();
        FrequencySignal signal = new FrequencySignal(915_000_000.0, 1.0, 0.0, 299_792_458.0, 20_000.0);
        Emitter emitter = new Emitter(new Vec3(1.0, 0.0, 0.0), signal);
        Vec3 capturedPosition = new Vec3(2.0, 3.0, 4.0);
        double expected = FrequencySpectrum.receivedPowerFraction(signal.frequencyHz(), signal.bandwidthHz(), 915_000_000.0, 10_000.0, 2_000.0);

        FrequencyReceptionBatch batch = new FrequencyReceptionBatch(receiver, 42L, capturedPosition, 915_000_000.0, 10_000.0, 2_000.0, 0.0004, List.of(new Candidate(emitter, signal, 1.0)), new double[]{0.5}, new double[]{0.01}, 0);

        receiver.position = new Vec3(50.0, 50.0, 50.0);
        receiver.frequency = 920_000_000.0;
        receiver.bandwidth = 500.0;
        receiver.skirt = 0.0;

        assertEquals(capturedPosition, batch.capturedReceiverPosition());
        assertEquals(915_000_000.0, batch.capturedFrequencyHz());
        assertEquals(10_000.0, batch.capturedBandwidthHz());
        assertEquals(2_000.0, batch.capturedFilterSkirtHz());
        assertEquals(42L, batch.capturedTick());
        assertEquals(0.0004, batch.capturedNoisePower());
        assertEquals(0.0004, batch.quality().noisePower());
        assertEquals(expected, batch.powerFraction(0), 1.0e-12);
    }
}