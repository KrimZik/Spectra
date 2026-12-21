package com.krimzik.spectra.api;

import com.krimzik.spectra.api.TRx.FrequencyEmitter;
import com.krimzik.spectra.api.TRx.FrequencyReceiver;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import net.neoforged.fml.ModList;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class BlockFrequencyRuntimeTest {
    @Test
    void ordinaryRegistrationRunsTheSameBehaviorOnceAndRefreshesFrequencyIndex() {
        var server = mock(MinecraftServer.class);
        var level = mock(ServerLevel.class);
        when(server.isSameThread()).thenReturn(true);
        when(level.getServer()).thenReturn(server);
        when(level.dimension()).thenReturn(Level.OVERWORLD);
        var owner = mock(BlockEntity.class);
        var block = mock(Block.class, withSettings().extraInterfaces(BlockFrequencyEndpoints.class));
        var state = mock(BlockState.class);
        when(state.getBlock()).thenReturn(block);
        when(owner.getBlockState()).thenReturn(state);
        when(owner.getBlockPos()).thenReturn(BlockPos.ZERO);
        when(owner.getLevel()).thenReturn(level);
        var radio = (BlockFrequencyEndpoints) block;
        int[] frequency = {440}, calls = {0};

        FrequencyEmitter tx = new FrequencyEmitter() {
            @Override public Vec3 position() { return Vec3.ZERO; }
            @Override public FrequencySignal signal() { return new FrequencySignal(frequency[0], 1, 0, 343); }
        };

        FrequencyReceiver rx = new FrequencyReceiver() {
            @Override public Vec3 position() { return Vec3.ZERO; }
            @Override public double tunedFrequencyHz() { return frequency[0]; }
            @Override public double toleranceHz() { return 0; }
        };

        var endpoints = new BlockFrequencyEndpoints.Endpoints(tx, rx);
        when(radio.frequencyEndpoints(owner)).thenReturn(endpoints);
        when(radio.frequencyTick(owner)).thenReturn((engine, registered) -> {
            assertSame(endpoints, registered);
            calls[0]++;
            if (calls[0] != 1) return false;
            frequency[0] = 880;
            return true;
        });

        var modList = mock(ModList.class);
        try (var mods = mockStatic(ModList.class); var space = mockStatic(FrequencySpace.class)) {
            mods.when(ModList::get).thenReturn(modList);
            space.when(() -> FrequencySpace.worldPosition(eq(level), any(Vec3.class))).thenAnswer(call -> call.getArgument(1));
            var engine = FrequencyApi.get(level);
            try (var registration = FrequencyApi.registerBlockEndpoints(owner); var subscription = engine.subscribeReceiver(rx)) {
                when(server.getTickCount()).thenReturn(10);
                BlockFrequencyRuntime.tick(level);
                BlockFrequencyRuntime.tick(level);
                assertEquals(1, calls[0]);
                verify(owner).setChanged();
                var found = new ArrayList<FrequencyEmitter>();
                engine.forEachMatching(receiver(880), (emitter, signal) -> found.add(emitter));
                assertEquals(1, found.size());
                assertSame(tx, found.getFirst());
                engine.forEachMatching(receiver(440), (emitter, signal) -> fail("Old frequency remained indexed"));
                var subscribers = new ArrayList<FrequencyReceiver>();
                engine.forEachReceiverSubscribedTo(880, subscribers::add);
                assertEquals(1, subscribers.size());
                assertSame(rx, subscribers.getFirst());
                engine.forEachReceiverSubscribedTo(440, receiver -> fail("Old receiver tuning remained subscribed"));
                when(server.getTickCount()).thenReturn(11);
                BlockFrequencyRuntime.tick(level);
                assertEquals(2, calls[0]);
                verify(owner, times(1)).setChanged();
                when(owner.isRemoved()).thenReturn(true);
                when(server.getTickCount()).thenReturn(12);
                BlockFrequencyRuntime.tick(level);
                assertEquals(2, calls[0]);
                assertEquals(0, engine.emitterCount());
                assertEquals(0, engine.receiverCount());
            } finally {
                BlockFrequencyRuntime.close(level);
            }
        }
    }

    private static FrequencyReceiver receiver(double hz) {
        return new FrequencyReceiver() {
            @Override public Vec3 position() { return Vec3.ZERO; }
            @Override public double tunedFrequencyHz() { return hz; }
            @Override public double toleranceHz() { return 0; }
        };
    }
}
