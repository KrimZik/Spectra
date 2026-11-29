package com.krimzik.spectra.api;

import com.krimzik.spectra.api.TRx.FrequencyEmitter;
import com.krimzik.spectra.api.TRx.FrequencyReceiver;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class FrequencyEngineBandwidthTest {
    private static final class Tx implements FrequencyEmitter {
        private FrequencySignal signal;

        Tx(FrequencySignal signal) {
            this.signal = signal;
        }

        @Override
        public Vec3 position() {
            return Vec3.ZERO;
        }

        @Override
        public FrequencySignal signal() {
            return signal;
        }
    }

    private record Rx(double tunedFrequencyHz, double bandwidthHz, double filterSkirtHz) implements FrequencyReceiver {
        @Override
        public Vec3 position() {
            return Vec3.ZERO;
        }

        @Override
        public double toleranceHz() {
            return bandwidthHz * 0.5;
        }
    }

    @Test
    void broadSignalMatchesOffCenterReceiverWithoutDoubleDelivery() {
        MinecraftServer server = mock(MinecraftServer.class);
        ServerLevel level = mock(ServerLevel.class);
        when(level.getServer()).thenReturn(server);
        when(server.isSameThread()).thenReturn(true);
        FrequencyEngine engine = new FrequencyEngine(level);
        Tx tx = new Tx(new FrequencySignal(100_000.0, 1.0, 0.0, 343.0, 20_000.0));
        Rx rx = new Rx(108_000.0, 4_000.0, 0.0);
        try (MockedStatic<FrequencySpace> space = mockStatic(FrequencySpace.class)) {
            space.when(() -> FrequencySpace.worldPosition(eq(level), any(Vec3.class))).thenAnswer(call -> call.getArgument(1));
            engine.register(tx);
            List<FrequencyEmitter> matches = new ArrayList<>();
            engine.forEachMatching(rx, (emitter, signal) -> matches.add(emitter));
            assertEquals(List.of(tx), matches);
            matches.clear();
            engine.forEachMatchingInRange(rx, 10.0, (emitter, signal, distanceSquared) -> matches.add(emitter));
            assertEquals(List.of(tx), matches);
        } finally {
            engine.shutdown();
        }
    }

    @Test
    void bandwidthChangeWithoutCenterChangeUpdatesDiscovery() {
        MinecraftServer server = mock(MinecraftServer.class);
        ServerLevel level = mock(ServerLevel.class);
        when(level.getServer()).thenReturn(server);
        when(server.isSameThread()).thenReturn(true);
        FrequencyEngine engine = new FrequencyEngine(level);
        Tx tx = new Tx(new FrequencySignal(100_000.0, 1.0, 0.0, 343.0));
        Rx rx = new Rx(108_000.0, 4_000.0, 0.0);
        try {
            engine.register(tx);
            int[] hits = {0};
            engine.forEachMatching(rx, (emitter, signal) -> hits[0]++);
            assertEquals(0, hits[0]);
            tx.signal = new FrequencySignal(100_000.0, 1.0, 0.0, 343.0, 20_000.0);
            engine.updateEmitter(tx);
            engine.forEachMatching(rx, (emitter, signal) -> hits[0]++);
            assertEquals(1, hits[0]);
            tx.signal = new FrequencySignal(100_000.0, 1.0, 0.0, 343.0);
            engine.updateEmitter(tx);
            engine.forEachMatching(rx, (emitter, signal) -> hits[0]++);
            assertEquals(1, hits[0]);
        } finally {
            engine.shutdown();
        }
    }

    @Test
    void adjacentFrequencyRequiresPositiveFilterGain() {
        MinecraftServer server = mock(MinecraftServer.class);
        ServerLevel level = mock(ServerLevel.class);
        when(level.getServer()).thenReturn(server);
        when(server.isSameThread()).thenReturn(true);
        FrequencyEngine engine = new FrequencyEngine(level);
        Tx tx = new Tx(new FrequencySignal(115_000.0, 1.0, 0.0, 343.0));
        try {
            engine.register(tx);
            int[] hits = {0};
            engine.forEachMatching(new Rx(100_000.0, 20_000.0, 0.0), (emitter, signal) -> hits[0]++);
            assertEquals(0, hits[0]);
            engine.forEachMatching(new Rx(100_000.0, 20_000.0, 10_000.0), (emitter, signal) -> hits[0]++);
            assertEquals(1, hits[0]);
        } finally {
            engine.shutdown();
        }
    }
}
