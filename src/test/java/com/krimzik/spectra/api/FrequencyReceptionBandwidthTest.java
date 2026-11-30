package com.krimzik.spectra.api;

import com.krimzik.spectra.api.TRx.FrequencyEmitter;
import com.krimzik.spectra.api.TRx.FrequencyReceiver;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class FrequencyReceptionBandwidthTest {
    private record Emitter(Vec3 position, FrequencySignal signal) implements FrequencyEmitter {}
    private record Receiver(Vec3 position, double tunedFrequencyHz, double toleranceHz) implements FrequencyReceiver {}
    private record Candidate(FrequencyEmitter emitter, FrequencySignal signal, double distanceSquared) implements FrequencyReceptionBatch.Candidate {}

    @Test
    void adjacentWideBandJammerContributesInterferencePower() {
        FrequencySignal wanted = new FrequencySignal(915_000_000, 1.0, 0.0, 343.0, 20_000);
        FrequencySignal jammer = new FrequencySignal(915_015_000, 1.0, 0.0, 343.0, 20_000);
        var source = new Emitter(Vec3.ZERO, wanted);
        var interferer = new Emitter(Vec3.ZERO, jammer);
        var receiver = new Receiver(Vec3.ZERO, 915_000_000, 10_000);
        var batch = new FrequencyReceptionBatch(receiver, 1L, receiver.position(), receiver.tunedFrequencyHz(), receiver.bandwidthHz(), receiver.filterSkirtHz(), 0.0, List.of(new Candidate(source, wanted, 1), new Candidate(interferer, jammer, 1)), new double[]{1.0, 1.0}, new double[]{0.0, 0.0}, 0);
        var quality = new FrequencyReceptionQuality(batch, 0.0);
        assertEquals(1.0, quality.result(0).desiredPower(), 1e-12);
        assertEquals(1.0, quality.result(0).interferencePower(), 1e-12);
        assertEquals(1.0, quality.result(1).desiredPower(), 1e-12);
        assertEquals(1.0, quality.result(1).interferencePower(), 1e-12);
        assertEquals(0.0, quality.result(0).sinrDb(), 1e-12);
        assertSame(source, batch.emitter(0));
        assertSame(interferer, batch.emitter(1));
    }

    @Test
    void pureCarrierStillWorksExactly() {
        FrequencySignal carrier = new FrequencySignal(915_000_000, 1.0, 0.0, 343.0);
        var source = new Emitter(Vec3.ZERO, carrier);
        var receiver = new Receiver(Vec3.ZERO, 915_000_000, 0);
        var batch = new FrequencyReceptionBatch(receiver, 1L, receiver.position(), receiver.tunedFrequencyHz(), receiver.bandwidthHz(), receiver.filterSkirtHz(), 0.0, List.of(new Candidate(source, carrier, 1)), new double[]{0.5}, new double[]{0}, 0);
        assertEquals(0.25, batch.receptionQuality(0).desiredPower(), 1.0e-12);
        assertTrue(batch.receptionQuality(0).meetsSinr(10.0));
    }
}