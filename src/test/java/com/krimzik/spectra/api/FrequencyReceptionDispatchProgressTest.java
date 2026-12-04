package com.krimzik.spectra.api;

import com.krimzik.spectra.api.material.FrequencyMaterialAttenuation;
import com.krimzik.spectra.api.material.FrequencyMaterialConfig;
import dev.ryanhcode.sable.api.sublevel.SubLevelContainer;
import net.minecraft.server.TickTask;
import net.minecraft.server.level.ServerChunkCache;
import com.krimzik.spectra.api.TRx.FrequencyReceiver;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class FrequencyReceptionDispatchProgressTest extends FrequencyEngineFixture {
    private MockedStatic<FrequencySpace> space;
    private MockedStatic<SubLevelContainer> sable;
    private final AtomicLong tick = new AtomicLong();

    @BeforeEach
    void prepare() {
        space = mockWorldSpace(level);
        sable = mockStatic(SubLevelContainer.class);
        sable.when(() -> SubLevelContainer.getContainer(level)).thenReturn(null);

        ServerChunkCache chunks = mock(ServerChunkCache.class);
        LevelChunk chunk = mock(LevelChunk.class);
        when(chunk.getSections()).thenReturn(new LevelChunkSection[24]);
        when(chunks.getChunkNow(anyInt(), anyInt())).thenReturn(chunk);
        when(level.getChunkSource()).thenReturn(chunks);
        when(level.getGameTime()).thenAnswer(invocation -> tick.get());
        FrequencyMaterialAttenuation.setEnabled(true);
    }

    @AfterEach
    void cleanup() {
        engine.shutdown();
        FrequencyApi.workers(server).shutdown();
        FrequencyMaterialAttenuation.setEnabled(false);
        if (sable != null) sable.close();
        if (space != null) space.close();
    }

    @Test
    void idlePumpsDoNotChargeReceptionProcessingBudget() {
        for (int i = 0; i < 100; i++) engine.processCompletedReceptionBatches();
        assertEquals(0.0, engine.receptionMainProcessingMs(), 0.0);
        assertEquals(0L, engine.receptionWakeupDiagnostics().budgetDeferrals());
        assertEquals(0, engine.pendingReceptionBatchCount());
    }

    @Test
    void submissionWakeupCoalescesRequestsAndDoesNotDeliverInline() {
        var tasks = new java.util.ArrayDeque<TickTask>();
        doAnswer(invocation -> { tasks.addLast(invocation.getArgument(0)); return null; }).when(server).tell(any(TickTask.class));
        var callbacks = new AtomicInteger();
        for (int i = 0; i < 3; i++) {
            var receiver = new TestReceiver(440.0, 0.0);
            engine.registerReceiver(receiver);
            engine.receiveInRange(receiver, 1.0, batch -> {
                callbacks.incrementAndGet();
                engine.processCompletedReceptionBatches();
            });
        }
        assertEquals(0, callbacks.get());
        assertEquals(1, tasks.size());
        assertEquals(3, engine.pendingReceptionBatchCount());
        tasks.removeFirst().run();
        assertEquals(1, engine.receptionRoundTiming().submissionWakeups());
        for (int i = 0; i < 20 && engine.pendingReceptionBatchCount() > 0; i++) {
            tick.incrementAndGet();
            engine.processCompletedReceptionBatches();
        }
        assertEquals(0, engine.pendingReceptionBatchCount());
        assertEquals(3, callbacks.get());
        verify(server, times(1)).tell(any(TickTask.class));
    }

    @Test
    void partiallyAssembledGroupEventuallySubmitsWithoutSynchronousFallback() throws Exception {
        assumeTrue(FrequencyMaterialConfig.workerThreads() > 0);
        for (int i = 0; i < 1024; i++) {
            engine.register(new TestEmitter(440.0));
        }

        AtomicInteger callbacks = new AtomicInteger();
        for (int i = 0; i < 3; i++) {
            TestReceiver receiver = new TestReceiver(440.0, 0.0);
            engine.registerReceiver(receiver);
            engine.receiveInRange(receiver, 1.0, (emitter, signal, distance, amplitude, travelTime, receivedPhase) -> callbacks.incrementAndGet());
        }

        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        long nextTick = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(50);
        while (engine.pendingReceptionBatchCount() > 0 && System.nanoTime() < deadline) {
            engine.processCompletedReceptionBatches();
            if (System.nanoTime() >= nextTick) {
                tick.incrementAndGet();
                nextTick += TimeUnit.MILLISECONDS.toNanos(50);
            }
            Thread.sleep(1);
        }

        assertEquals(0, engine.pendingReceptionBatchCount(), engine.receptionDebugState());
        assertEquals(3072, callbacks.get());
        assertTrue(engine.submittedReceptionBatchCount() > 0);
    }

    @Test
    void transientCaptureFailureRetriesWithoutDroppingReception() throws Exception {
        assumeTrue(FrequencyMaterialConfig.workerThreads() > 0);
        for (int i = 0; i < 1024; i++) {
            engine.register(new TestEmitter(440.0));
        }

        AtomicBoolean failOnce = new AtomicBoolean(false);
        FrequencyReceiver receiver = mock(FrequencyReceiver.class);
        when(receiver.position()).thenAnswer(invocation -> {
            if (failOnce.getAndSet(false)) throw new IllegalStateException("Transient capture failure");
            return Vec3.ZERO;
        });
        when(receiver.tunedFrequencyHz()).thenReturn(440.0);
        when(receiver.toleranceHz()).thenReturn(0.0);
        engine.registerReceiver(receiver);
        failOnce.set(true);
        AtomicInteger callbacks = new AtomicInteger();
        engine.receiveInRange(receiver, 1.0, (emitter, signal, distance, amplitude, travelTime, receivedPhase) -> callbacks.incrementAndGet());

        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        long nextTick = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(50);
        while (engine.pendingReceptionBatchCount() > 0 && System.nanoTime() < deadline) {
            engine.processCompletedReceptionBatches();
            if (System.nanoTime() >= nextTick) {
                tick.incrementAndGet();
                nextTick += TimeUnit.MILLISECONDS.toNanos(50);
            }
            Thread.sleep(1);
        }
        assertEquals(0, engine.pendingReceptionBatchCount(), engine.receptionDebugState());
        assertEquals(1024, callbacks.get());
        assertFalse(failOnce.get());
    }
}
