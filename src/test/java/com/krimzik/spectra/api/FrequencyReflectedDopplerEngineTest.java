package com.krimzik.spectra.api;

import com.krimzik.spectra.api.TRx.FrequencyEmitter;
import com.krimzik.spectra.api.TRx.FrequencyReceiver;
import com.krimzik.spectra.api.material.FrequencyMaterialAttenuation;
import com.krimzik.spectra.api.material.FrequencyMaterialConfig;
import com.krimzik.spectra.api.motion.FrequencyMotionSnapshot;
import com.krimzik.spectra.math.FrequencyMath;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class FrequencyReflectedDopplerEngineTest {
    @Test
    void propagationSpecificPairQueryIsNotPublic() {
        assertThrows(NoSuchMethodException.class, () -> FrequencyEngine.class.getMethod("dopplerReception", FrequencyEmitter.class, FrequencyReceiver.class));
    }

    @Test
    void directOnlyDopplerRetainsCapturePhaseAndUnfilteredFrequency() {
        var server = mock(MinecraftServer.class);
        var level = mock(ServerLevel.class);
        when(level.getServer()).thenReturn(server);
        when(server.isSameThread()).thenReturn(true);
        when(level.getGameTime()).thenReturn(9000L);
        when(server.getTickCount()).thenReturn(123);
        var engine = new FrequencyEngine(level);
        var emitter = mock(FrequencyEmitter.class);
        var receiver = mock(FrequencyReceiver.class);
        var signal = new FrequencySignal(440, 2, 0.5, 343);
        when(emitter.signal()).thenReturn(signal);
        when(emitter.isEmitting()).thenReturn(true);
        when(emitter.motionSnapshot(level)).thenReturn(new FrequencyMotionSnapshot(0, 0, 0, 0, 0, 0));
        when(receiver.motionSnapshot(level)).thenReturn(new FrequencyMotionSnapshot(10, 0, 0, 20, 0, 0));
        try (var config = mockStatic(FrequencyMaterialConfig.class); var materials = mockStatic(FrequencyMaterialAttenuation.class)) {
            config.when(FrequencyMaterialConfig::reflectionEnabled).thenReturn(false);
            materials.when(FrequencyMaterialAttenuation::enabled).thenReturn(false);
            var result = engine.dopplerReception(emitter, receiver);
            assertEquals(123L, result.capturedTick());
            assertTrue(result.completeWithinSearch());
            assertEquals(1, result.components().size());
            var arrival = result.components().getFirst();
            assertEquals(440 * 323.0 / 343.0, arrival.frequencyHz(), 1e-12);
            assertEquals(0.2, arrival.amplitude(), 1e-12);
            assertEquals(FrequencyMath.phaseAtTick(440, 123, 0.5, 10.0 / 343), arrival.phaseAtCaptureRadians(), 1e-12);
            assertEquals(0.2 * Math.sin(arrival.phaseAtCaptureRadians()), result.sample(0), 1e-12);
            assertEquals(arrival.phaseAtCaptureRadians(), result.instantaneousPhaseRadians(), 1e-12);
            when(emitter.isEmitting()).thenReturn(false);
            assertTrue(engine.dopplerReception(emitter, receiver).components().isEmpty());
        }
    }
}