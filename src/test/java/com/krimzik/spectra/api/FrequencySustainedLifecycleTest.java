package com.krimzik.spectra.api;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.ChunkPos;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class FrequencySustainedLifecycleTest extends FrequencyEngineFixture {
    @Test
    void repeatedChunkAndShipRemovalPreservesUnrelatedSubscriptions() {
        var anchor = new BlockPos(32, 64, -17);
        var ship = UUID.randomUUID();
        var retainedEmitter = new TestEmitter(880.0);
        var retainedReceiver = new TestReceiver(880.0, 0.0);
        var retainedTx = engine.register(retainedEmitter);
        var retainedRx = engine.registerReceiver(retainedReceiver);
        var retainedSubscription = engine.subscribeReceiver(retainedReceiver);
        for (int i = 0; i < 256; i++) {
            var chunkReceiver = new TestReceiver(440.0, 0.0);
            var shipReceiver = new TestReceiver(440.0, 0.0);
            var chunkTx = engine.registerChunkBound(anchor, new TestEmitter(440.0));
            var chunkRx = engine.registerReceiverChunkBound(anchor, chunkReceiver);
            var chunkSubscription = engine.subscribeReceiver(chunkReceiver);
            var shipTx = engine.registerSublevelBound(ship, new TestEmitter(440.0));
            var shipRx = engine.registerReceiverSublevelBound(ship, shipReceiver);
            var shipSubscription = engine.subscribeReceiver(shipReceiver);
            assertEquals(3, engine.emitterCount());
            assertEquals(3, engine.receiverCount());
            assertEquals(3, engine.subscribedReceiverCount());

            engine.onChunkUnload(ChunkPos.asLong(2, -2));
            assertEquals(2, engine.emitterCount());
            assertEquals(2, engine.receiverCount());
            assertEquals(2, engine.subscribedReceiverCount());
            engine.onSublevelRemoved(ship);
            chunkSubscription.close();
            chunkTx.close();
            chunkRx.close();
            shipSubscription.close();
            shipTx.close();
            shipRx.close();
            assertEquals(1, engine.emitterCount());
            assertEquals(1, engine.receiverCount());
            assertEquals(1, engine.subscribedReceiverCount());
            assertEquals(0, engine.pendingReceiverWorldPositionRefreshCount());
            assertEquals(0, countMatches(engine, 440.0, 0.0));
            assertEquals(1, countMatches(engine, 880.0, 0.0));
        }
        retainedSubscription.close();
        retainedRx.close();
        retainedTx.close();
        assertEquals(0, engine.emitterCount());
        assertEquals(0, engine.receiverCount());
        assertEquals(0, engine.subscribedReceiverCount());
        engine.shutdown();
    }
}
