package com.krimzik.spectra.api;

import com.krimzik.spectra.api.TRx.FrequencyEmitter;
import com.krimzik.spectra.api.TRx.FrequencyReceiver;
import com.krimzik.spectra.api.material.FrequencyMaterialAttenuation;
import com.krimzik.spectra.api.material.FrequencyMaterialConfig;
import com.krimzik.spectra.api.motion.FrequencyMotionSnapshot;
import com.krimzik.spectra.math.FrequencyMath;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class FrequencyAutomaticDopplerEngineTest extends FrequencyEngineFixture {
    @Test
    void normalReceptionAcceptsShiftedCarrierRejectsNominalCarrierAndSamplesShiftedWave() throws Exception {
        var emitter = mock(FrequencyEmitter.class);
        var receiver = mock(FrequencyReceiver.class);
        var signal = new FrequencySignal(1000, 2, 0.7, 300);
        when(emitter.position()).thenReturn(Vec3.ZERO);
        when(emitter.motionSnapshot(level)).thenReturn(new FrequencyMotionSnapshot(0, 0, 0, 0, 0, 0));
        when(emitter.signal()).thenReturn(signal);
        when(emitter.isEmitting()).thenReturn(true);
        when(receiver.position()).thenReturn(new Vec3(10, 0, 0));
        when(receiver.motionSnapshot(level)).thenReturn(new FrequencyMotionSnapshot(10, 0, 0, 30, 0, 0));
        when(receiver.tunedFrequencyHz()).thenReturn(900.0);
        when(server.getTickCount()).thenReturn(123);
        AtomicLong gameTick = new AtomicLong(123);
        when(level.getGameTime()).thenAnswer(invocation -> gameTick.get());
        try (var space = mockWorldSpace(level); var config = mockStatic(FrequencyMaterialConfig.class); var material = mockStatic(FrequencyMaterialAttenuation.class)) {
            config.when(FrequencyMaterialConfig::reflectionEnabled).thenReturn(false);
            config.when(FrequencyMaterialConfig::workerThreads).thenReturn(0);
            config.when(FrequencyMaterialConfig::environmentalNoise).thenReturn(FrequencyEnvironmentalNoise.NORMAL);
            material.when(FrequencyMaterialAttenuation::enabled).thenReturn(false);
            engine.register(emitter);
            engine.registerReceiver(receiver);
            List<FrequencySignal> matches = new ArrayList<>();
            engine.receiveInRange(receiver, 20, (source, original, distance, amplitude, delay, phase) -> {
                matches.add(original);
                assertEquals(100, distance, 0);
                assertEquals(0.2, amplitude, 1e-12);
                assertEquals(10.0 / 300, delay, 0);
            });
            assertEquals(List.of(signal), matches);
            double phase = FrequencyMath.phaseAtTick(1000, 123, 0.7, 10.0 / 300);
            double elapsed = 0.037;
            double expected = FrequencyMath.sampleSine(900, 0.2, phase, elapsed);
            assertEquals(expected, engine.sampleInterferenceInRange(receiver, 20, 123 / 20.0 + elapsed), 1e-11);
            var batch = new AtomicReference<FrequencyReceptionBatch>();
            engine.receiveInRange(receiver, 20, batch::set);
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            long nextTick = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(50);
            while (batch.get() == null && System.nanoTime() < deadline) {
                if (System.nanoTime() >= nextTick) {
                    gameTick.incrementAndGet();
                    nextTick = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(50);
                }
                engine.processCompletedReceptionBatches();
                Thread.sleep(1);
            }
            assertNotNull(batch.get(), engine.receptionDebugState());
            assertEquals(1, batch.get().size());
            assertEquals(expected, batch.get().sampleReceived(0, 123 / 20.0 + elapsed), 1e-11);
            when(receiver.tunedFrequencyHz()).thenReturn(1000.0);
            matches.clear();
            engine.receiveInRange(receiver, 20, (source, original, distance, amplitude, delay, receivedPhase) -> matches.add(original));
            assertTrue(matches.isEmpty());
        } finally {
            engine.shutdown();
        }
    }

    @Test
    void defaultEndpointVelocityDiscoversEmitterOutsideNominalBand() {
        var signal = new FrequencySignal(1000, 2, 0.7, 300);
        FrequencyEmitter emitter = new FrequencyEmitter() {
            @Override
            public Vec3 position() {
                return new Vec3(-10, 0, 0);
            }

            @Override
            public Vec3 additionalWorldVelocityMetersPerSecond() {
                return new Vec3(-30, 0, 0);
            }

            @Override
            public FrequencySignal signal() {
                return signal;
            }
        };

        double shifted = 1000.0 * (300.0 / 330.0);
        var receiver = new TestReceiver(shifted, 0.001);
        try (var space = mockWorldSpace(level); var config = mockStatic(FrequencyMaterialConfig.class); var material = mockStatic(FrequencyMaterialAttenuation.class)) {
            config.when(FrequencyMaterialConfig::reflectionEnabled).thenReturn(false);
            material.when(FrequencyMaterialAttenuation::enabled).thenReturn(false);
            engine.register(emitter);
            List<FrequencyEmitter> matches = new ArrayList<>();
            engine.forEachReceivedInRange(receiver, 20, (source, original, distance, amplitude, delay, phase) -> {
                matches.add(source);
                assertSame(signal, original);
                assertEquals(100.0, distance, 0.0);
                assertEquals(0.2, amplitude, 1e-12);
            });
            assertEquals(List.of(emitter), matches);
            engine.forEachReceivedInRange(new TestReceiver(1000, 0.0), 20, (source, original, distance, amplitude, delay, phase) -> fail("Unexpected nominal-frequency reception"));
        } finally {
            engine.shutdown();
        }
    }
}