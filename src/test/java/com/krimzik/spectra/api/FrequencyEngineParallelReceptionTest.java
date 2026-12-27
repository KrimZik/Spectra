package com.krimzik.spectra.api;

import com.krimzik.spectra.api.TRx.FrequencyEmitter;
import com.krimzik.spectra.api.TRx.FrequencyReceiver;
import com.krimzik.spectra.api.consumers.FrequencyReceptionBatchConsumer;
import com.krimzik.spectra.api.material.FrequencyMaterialAttenuation;
import com.krimzik.spectra.api.material.FrequencyMaterialConfig;
import dev.ryanhcode.sable.api.sublevel.SubLevelContainer;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.*;
import static org.mockito.Mockito.*;

class FrequencyEngineParallelReceptionTest extends FrequencyEngineFixture {
    private MockedStatic<FrequencySpace> space;
    private MockedStatic<SubLevelContainer> sable;
    private final AtomicLong simulatedGameTick = new AtomicLong();

    @BeforeEach
    void prepare() {
        space = mockWorldSpace(level);
        sable = mockStatic(SubLevelContainer.class);
        sable.when(() -> SubLevelContainer.getContainer(level)).thenReturn(null);

        ServerChunkCache chunks = mock(ServerChunkCache.class);
        net.minecraft.world.level.chunk.LevelChunk chunk = mock(net.minecraft.world.level.chunk.LevelChunk.class);
        when(chunk.getSections()).thenReturn(new net.minecraft.world.level.chunk.LevelChunkSection[24]);
        when(chunks.getChunkNow(anyInt(), anyInt())).thenReturn(chunk);
        when(level.getChunkSource()).thenReturn(chunks);
        simulatedGameTick.set(0L);
        when(level.getGameTime()).thenAnswer(invocation -> simulatedGameTick.get());

        FrequencyMaterialAttenuation.setEnabled(true);
    }

    @AfterEach
    void cleanup() {
        engine.shutdown();
        FrequencyApi.workers(server).shutdown();
        FrequencyMaterialAttenuation.setEnabled(false);

        if (sable != null) {
            sable.close();
        }

        if (space != null) {
            space.close();
        }
    }

    private void registerEmitters(int count) {
        for (int i = 0; i < count; i++) {
            engine.register(new TestEmitter(440.0));
        }
    }

    private void requireWorkers() {
        assumeTrue(FrequencyMaterialConfig.workerThreads() > 0);
    }

    private void submitFirstWorkerBatch() throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        long nextTick = System.nanoTime();

        while (engine.submittedReceptionBatchCount() == 0 && System.nanoTime() < deadline) {
            long now = System.nanoTime();
            if (now >= nextTick) {
                simulatedGameTick.incrementAndGet();
                nextTick = now + TimeUnit.MILLISECONDS.toNanos(50);
            }
            engine.processCompletedReceptionBatches();
            Thread.sleep(1);
        }

        assertTrue(engine.submittedReceptionBatchCount() > 0, engine.receptionDebugState());
    }

    private void drain() throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        long nextTick = System.nanoTime();

        while (engine.pendingReceptionBatchCount() != 0 && System.nanoTime() < deadline) {
            long now = System.nanoTime();
            if (now >= nextTick) {
                simulatedGameTick.incrementAndGet();
                nextTick = now + TimeUnit.MILLISECONDS.toNanos(50);
            }
            engine.processCompletedReceptionBatches();
            Thread.sleep(1);
        }

        assertEquals(0, engine.pendingReceptionBatchCount(), engine.receptionDebugState());
    }

    @Test
    void repeatedWaitingSampleCoalescesWithoutDroppingActiveWork() throws Exception {
        requireWorkers();
        registerEmitters(1024);
        TestReceiver receiver = new TestReceiver(440.0, 0.0);
        engine.registerReceiver(receiver);
        AtomicInteger callbacks = new AtomicInteger();
        com.krimzik.spectra.api.consumers.FrequencyReceptionConsumer callback =
                (emitter, signal, distance, amplitude, travelTime, receivedPhase) -> callbacks.incrementAndGet();
        engine.receiveInRange(receiver, 1.0, callback);
        engine.receiveInRange(receiver, 1.0, callback);
        engine.receiveInRange(receiver, 1.0, callback);
        assertEquals(2, engine.pendingReceptionBatchCount());
        assertEquals(1, engine.receptionFreshnessDiagnostics().supersededRequests());
        drain();
        assertEquals(2048, callbacks.get());
        assertEquals(2, engine.receptionFreshnessDiagnostics().deliveredQueries());
    }

    @Test
    void separateWaitingCallbacksArePreserved() throws Exception {
        requireWorkers();
        registerEmitters(1024);
        TestReceiver receiver = new TestReceiver(440.0, 0.0);
        engine.registerReceiver(receiver);
        AtomicInteger first = new AtomicInteger();
        AtomicInteger second = new AtomicInteger();
        com.krimzik.spectra.api.consumers.FrequencyReceptionConsumer firstCallback =
                (emitter, signal, distance, amplitude, travelTime, receivedPhase) -> first.incrementAndGet();
        com.krimzik.spectra.api.consumers.FrequencyReceptionConsumer secondCallback =
                (emitter, signal, distance, amplitude, travelTime, receivedPhase) -> second.incrementAndGet();
        engine.receiveInRange(receiver, 1.0, firstCallback);
        engine.receiveInRange(receiver, 1.0, secondCallback);
        engine.receiveInRange(receiver, 1.0, firstCallback);
        assertEquals(3, engine.pendingReceptionBatchCount());
        drain();
        assertEquals(2048, first.get());
        assertEquals(1024, second.get());
    }

    @Test
    void obsoleteHistoricalSampleDeliversBothCapturedAndNewerWork() throws Exception {
        requireWorkers();
        registerEmitters(1024);
        TestReceiver receiver = new TestReceiver(440.0, 0.0);
        engine.registerReceiver(receiver);
        AtomicInteger callbacks = new AtomicInteger();
        com.krimzik.spectra.api.consumers.FrequencyReceptionConsumer callback =
                (emitter, signal, distance, amplitude, travelTime, receivedPhase) -> callbacks.incrementAndGet();
        engine.receiveInRange(receiver, 1.0, callback);
        submitFirstWorkerBatch();
        engine.receiveInRange(receiver, 1.0, callback);
        engine.register(new TestEmitter(440.0));
        drain();
        assertEquals(1024 + 1025, callbacks.get());
        assertEquals(0, engine.receptionFreshnessDiagnostics().obsoleteRetriesAvoided());
        assertEquals(2, engine.receptionFreshnessDiagnostics().deliveredQueries());
    }

    @Test
    void independentCallbacksKeepTheirOwnCapturedTransmitterSets() throws Exception {
        requireWorkers();
        registerEmitters(1024);
        TestReceiver receiver = new TestReceiver(440.0, 0.0);
        engine.registerReceiver(receiver);
        AtomicInteger first = new AtomicInteger();
        AtomicInteger second = new AtomicInteger();
        engine.receiveInRange(receiver, 1.0, (emitter, signal, distance, amplitude, travelTime, receivedPhase) -> first.incrementAndGet());
        submitFirstWorkerBatch();
        engine.receiveInRange(receiver, 1.0, (emitter, signal, distance, amplitude, travelTime, receivedPhase) -> second.incrementAndGet());
        engine.register(new TestEmitter(440.0));
        drain();
        assertEquals(1024, first.get());
        assertEquals(1025, second.get());
    }

    @Test
    void unregisteredReceiverUsesSynchronousReceptionAutomatically() {
        registerEmitters(3);
        TestReceiver receiver = new TestReceiver(440.0, 0.0);
        AtomicInteger callbacks = new AtomicInteger();
        engine.receiveInRange(receiver, 1.0, (emitter, signal, distance, amplitude, travelTime, receivedPhase) -> callbacks.incrementAndGet());
        assertEquals(3, callbacks.get());
        assertEquals(0, engine.pendingReceptionBatchCount());
    }

    @Test
    void parallelReceptionDeliversOnServerThread() throws Exception {
        requireWorkers();
        registerEmitters(1024);

        TestReceiver receiver = new TestReceiver(440.0, 0.0);
        engine.registerReceiver(receiver);

        Thread serverThread = Thread.currentThread();
        AtomicInteger callbacks = new AtomicInteger();

        engine.receiveInRange(receiver, 1.0, (emitter, signal, distance, amplitude, travelTime, receivedPhase) -> {
            assertSame(serverThread, Thread.currentThread());
            callbacks.incrementAndGet();
        });

        assertEquals(1, engine.pendingReceptionBatchCount());
        assertEquals(0, callbacks.get());

        drain();

        assertEquals(1024, callbacks.get());
    }

    @Test
    void newlyRegisteredEmitterInvalidatesPendingResult() throws Exception {
        requireWorkers();
        registerEmitters(1024);

        TestReceiver receiver = new TestReceiver(440.0, 0.0);
        engine.registerReceiver(receiver);

        AtomicInteger callbacks = new AtomicInteger();

        engine.receiveInRange(receiver, 1.0, (emitter, signal, distance, amplitude, travelTime, receivedPhase) -> callbacks.incrementAndGet());

        assertEquals(1, engine.pendingReceptionBatchCount());

        engine.register(new TestEmitter(440.0));

        drain();

        assertEquals(1025, callbacks.get());
    }

    @Test
    void denseReceptionDetectsDeactivatedEmitter() throws Exception {
        requireWorkers();
        registerEmitters(1023);

        TestEmitter changed = new TestEmitter(440.0);
        engine.register(changed);

        AtomicInteger callbacks = new AtomicInteger();

        for (int i = 0; i < 25; i++) {
            TestReceiver receiver = new TestReceiver(440.0, 0.0);
            engine.registerReceiver(receiver);

            engine.receiveInRange(receiver, 1.0, (emitter, signal, distance, amplitude, travelTime, receivedPhase) -> callbacks.incrementAndGet());
        }

        submitFirstWorkerBatch();
        changed.emitting = false;
        drain();

        assertTrue(callbacks.get() >= 25 * 1023);
        assertTrue(callbacks.get() <= 25 * 1024);
    }

    @Test
    void denseReceptionDetectsEmitterReplacement() throws Exception {
        requireWorkers();

        registerEmitters(1023);

        TestEmitter removed = new TestEmitter(440.0);
        var registration = engine.register(removed);

        TestEmitter replacement = new TestEmitter(440.0);

        AtomicInteger callbacks = new AtomicInteger();
        AtomicInteger removedCallbacks = new AtomicInteger();
        AtomicInteger replacementCallbacks = new AtomicInteger();

        for (int i = 0; i < 25; i++) {
            TestReceiver receiver = new TestReceiver(440.0, 0.0);
            engine.registerReceiver(receiver);

            engine.receiveInRange(receiver, 1.0, (emitter, signal, distance, amplitude, travelTime, receivedPhase) -> {
                callbacks.incrementAndGet();

                if (emitter == removed) {
                    removedCallbacks.incrementAndGet();
                }

                if (emitter == replacement) {
                    replacementCallbacks.incrementAndGet();
                }
            });
        }

        submitFirstWorkerBatch();

        registration.close();
        engine.register(replacement);

        drain();

        assertEquals(25 * 1024, callbacks.get());
        assertEquals(25, removedCallbacks.get() + replacementCallbacks.get());
        assertTrue(removedCallbacks.get() > 0);

        TestReceiver fresh = new TestReceiver(440.0, 0.0);
        engine.registerReceiver(fresh);
        AtomicInteger freshRemoved = new AtomicInteger();
        AtomicInteger freshReplacement = new AtomicInteger();
        engine.receiveInRange(fresh, 1.0, (emitter, signal, distance, amplitude, travelTime, receivedPhase) -> {
            if (emitter == removed) freshRemoved.incrementAndGet();
            if (emitter == replacement) freshReplacement.incrementAndGet();
        });
        drain();
        assertEquals(0, freshRemoved.get());
        assertEquals(1, freshReplacement.get());
    }

    @Test
    void newlyActivatedEmitterInvalidatesPendingResult() throws Exception {
        requireWorkers();
        registerEmitters(1024);

        TestEmitter inactive = new TestEmitter(440.0);
        inactive.emitting = false;
        engine.register(inactive);

        TestReceiver receiver = new TestReceiver(440.0, 0.0);
        engine.registerReceiver(receiver);

        AtomicInteger callbacks = new AtomicInteger();

        engine.receiveInRange(receiver, 1.0, (emitter, signal, distance, amplitude, travelTime, receivedPhase) -> callbacks.incrementAndGet());

        assertEquals(1, engine.pendingReceptionBatchCount());

        inactive.emitting = true;

        drain();

        assertEquals(1025, callbacks.get());
    }

    @Test
    void removedReceiverNeverReceivesPendingCallbacks() throws Exception {
        requireWorkers();
        registerEmitters(1024);

        TestReceiver receiver = new TestReceiver(440.0, 0.0);
        var registration = engine.registerReceiver(receiver);

        AtomicInteger callbacks = new AtomicInteger();

        engine.receiveInRange(receiver, 1.0, (emitter, signal, distance, amplitude, travelTime, receivedPhase) -> callbacks.incrementAndGet());

        assertEquals(1, engine.pendingReceptionBatchCount());

        registration.close();

        drain();

        assertEquals(0, callbacks.get());
    }

    @Test
    void smallGroupUsesWorkerReception() throws Exception {
        requireWorkers();
        registerEmitters(1024);

        TestReceiver first = new TestReceiver(440.0, 0.0);
        TestReceiver second = new TestReceiver(440.0, 0.0);
        TestReceiver third = new TestReceiver(440.0, 0.0);

        engine.registerReceiver(first);
        engine.registerReceiver(second);
        engine.registerReceiver(third);

        AtomicInteger callbacks = new AtomicInteger();

        engine.receiveInRange(first, 1.0, (emitter, signal, distance, amplitude, travelTime, receivedPhase) -> callbacks.incrementAndGet());
        engine.receiveInRange(second, 1.0, (emitter, signal, distance, amplitude, travelTime, receivedPhase) -> callbacks.incrementAndGet());
        engine.receiveInRange(third, 1.0, (emitter, signal, distance, amplitude, travelTime, receivedPhase) -> callbacks.incrementAndGet());

        assertEquals(3, engine.pendingReceptionBatchCount());
        assertEquals(0, callbacks.get());

        drain();

        assertEquals(3072, callbacks.get());
        assertTrue(engine.submittedReceptionBatchCount() > 0);
        assertEquals(0, engine.receptionTimings().adaptiveSyncRequests());
        assertEquals(0, engine.pendingReceptionBatchCount());
    }

    @Test
    void shutdownDiscardsPendingReceptionCallbacks() {
        requireWorkers();
        registerEmitters(1024);

        TestReceiver receiver = new TestReceiver(440.0, 0.0);
        engine.registerReceiver(receiver);

        AtomicInteger callbacks = new AtomicInteger();

        engine.receiveInRange(receiver, 1.0, (emitter, signal, distance, amplitude, travelTime, receivedPhase) -> callbacks.incrementAndGet());

        assertEquals(1, engine.pendingReceptionBatchCount());

        engine.shutdown();

        assertEquals(0, callbacks.get());
        assertThrows(IllegalStateException.class, engine::processCompletedReceptionBatches);
    }

    @Test
    void largeReceiverGroupUsesSharedWorkerBatches() throws Exception {
        requireWorkers();
        registerEmitters(1024);

        AtomicInteger callbacks = new AtomicInteger();

        for (int i = 0; i < 32; i++) {
            TestReceiver receiver = new TestReceiver(440.0, 0.0);
            engine.registerReceiver(receiver);
            engine.receiveInRange(receiver, 1.0, (emitter, signal, distance, amplitude, travelTime, receivedPhase) -> callbacks.incrementAndGet());
        }

        assertEquals(32, engine.pendingReceptionBatchCount());
        assertEquals(0, callbacks.get());

        drain();

        assertEquals(32_768, callbacks.get());
        assertEquals(0, engine.pendingReceptionBatchCount());

        assertTrue(engine.submittedReceptionBatchCount() > 0, engine.receptionDebugState());
        assertTrue(engine.submittedReceptionBatchCount() <= 32, engine.receptionDebugState());

        FrequencyEngine.ReceptionTimings timings = engine.receptionTimings();

        assertEquals(0, timings.adaptiveSyncRequests());
        assertTrue(timings.activeTicks() > 0);
        assertTrue(timings.maxActiveTickMs() >= timings.p95ActiveTickMs());

        FrequencyEngine.ReceptionSchedulerDiagnostics scheduler = engine.receptionSchedulerDiagnostics();

        assertTrue(scheduler.readyBehindHeadTicks() <= scheduler.headBlockedTicks());
        assertTrue(scheduler.peakReadyBehindHead() <= 15);
        assertTrue(scheduler.overBudgetTicks() <= timings.activeTicks());
        assertTrue(scheduler.worstTickOtherMs() >= 0.0);
    }

    @Test
    void compatibleLightweightReceiversUseSharedWorkerBatches() throws Exception {
        requireWorkers();
        registerEmitters(64);
        AtomicInteger callbacks = new AtomicInteger();
        for (int i = 0; i < 32; i++) {
            TestReceiver receiver = new TestReceiver(440.0, 0.0);
            engine.registerReceiver(receiver);
            engine.receiveInRange(receiver, 1.0, (emitter, signal, distance, amplitude, travelTime, receivedPhase) -> callbacks.incrementAndGet());
        }
        drain();
        assertEquals(32 * 64, callbacks.get());
        assertTrue(engine.submittedReceptionBatchCount() > 0);
        assertTrue(engine.submittedReceptionBatchCount() < 32, engine.receptionDebugState());
    }

    @Test
    void sharedFixedFramePreservesFrequencyAndRange() throws Exception {
        requireWorkers();

        record FixedEmitter(Vec3 position, FrequencySignal signal)
                implements FrequencyEmitter {
            @Override
            public boolean hasFixedWorldPosition() {
                return true;
            }
        }

        for (int i = 0; i < 1024; i++) {
            Vec3 position = i % 4 == 0 ? new Vec3(300.0, 0.0, 0.0) : Vec3.ZERO;
            double frequency = i % 2 == 0 ? 440.0 : 880.0;
            engine.registerChunkBound(BlockPos.containing(position), new FixedEmitter(position, new FrequencySignal(frequency, 1.0, 0.0, 343.0)));
        }

        AtomicInteger callbacks = new AtomicInteger();

        for (int i = 0; i < 25; i++) {
            TestReceiver receiver = new TestReceiver(440.0, 0.0);
            engine.registerReceiver(receiver);
            engine.receiveInRange(receiver, 256.0, (emitter, signal, distance, amplitude, travelTime, receivedPhase) -> callbacks.incrementAndGet());
        }

        drain();

        assertEquals(25 * 256, callbacks.get());
        assertTrue(engine.submittedReceptionBatchCount() > 0);
    }

    @Test
    void sharedFixedFrameRejectsDeactivatedEmitter() throws Exception {
        requireWorkers();
        FrequencySignal signal = new FrequencySignal(440.0, 1.0, 0.0, 343.0);

        record FixedEmitter(Vec3 position, FrequencySignal signal) implements FrequencyEmitter {
            @Override
            public boolean hasFixedWorldPosition() {
                return true;
            }
        }

        for (int i = 0; i < 1023; i++) {
            engine.registerChunkBound(BlockPos.ZERO, new FixedEmitter(Vec3.ZERO, signal));
        }

        AtomicBoolean active = new AtomicBoolean(true);
        FrequencyEmitter changed = new FrequencyEmitter() {
            @Override
            public Vec3 position() {
                return Vec3.ZERO;
            }

            @Override
            public FrequencySignal signal() {
                return signal;
            }

            @Override
            public boolean hasFixedWorldPosition() {
                return true;
            }

            @Override
            public boolean isEmitting() {
                return active.get();
            }
        };

        engine.registerChunkBound(BlockPos.ZERO, changed);
        AtomicInteger callbacks = new AtomicInteger();

        for (int i = 0; i < 25; i++) {
            TestReceiver receiver = new TestReceiver(440.0, 0.0);
            engine.registerReceiver(receiver);
            engine.receiveInRange(receiver, 1.0, (emitter, current, distance, amplitude, travelTime, receivedPhase) -> callbacks.incrementAndGet());
        }

        submitFirstWorkerBatch();
        active.set(false);
        drain();

        assertTrue(callbacks.get() >= 25 * 1023);
        assertTrue(callbacks.get() <= 25 * 1024);
    }

    @Test
    void oversizedReceiverUsesParallelReceptionWithoutLosingSignals() throws Exception {
        requireWorkers();
        int emitterCount = 16_385;
        registerEmitters(emitterCount);

        TestReceiver receiver = new TestReceiver(440.0, 0.0);
        engine.registerReceiver(receiver);

        AtomicInteger callbacks = new AtomicInteger();
        engine.receiveInRange(receiver, 1.0, (emitter, signal, distance, amplitude, travelTime, receivedPhase) -> callbacks.incrementAndGet());
        drain();

        assertEquals(emitterCount, callbacks.get());
        assertTrue(engine.submittedReceptionBatchCount() > 0);
        assertEquals(0, engine.receptionTimings().adaptiveSyncRequests());
        assertEquals(0.0, engine.receptionTimings().synchronousMs());
        assertEquals(0, engine.pendingReceptionBatchCount());
    }

    @Test
    void denseReceptionDetectsRegisteredFrequencyChange() throws Exception {
        requireWorkers();

        FrequencySignal original = new FrequencySignal(440.0, 1.0, 0.0, 343.0);
        FrequencySignal[] current = {original};

        record FixedEmitter(Vec3 position, FrequencySignal signal) implements FrequencyEmitter {
            @Override
            public boolean hasFixedWorldPosition() {
                return true;
            }
        }

        for (int i = 0; i < 1023; i++) {
            engine.registerChunkBound(BlockPos.ZERO, new FixedEmitter(Vec3.ZERO, original));
        }

        FrequencyEmitter changed = new FrequencyEmitter() {
            @Override
            public Vec3 position() {
                return Vec3.ZERO;
            }

            @Override
            public FrequencySignal signal() {
                return current[0];
            }

            @Override
            public boolean hasFixedWorldPosition() {
                return true;
            }
        };

        engine.registerChunkBound(BlockPos.ZERO, changed);
        AtomicInteger callbacks = new AtomicInteger();

        for (int i = 0; i < 25; i++) {
            TestReceiver receiver = new TestReceiver(440.0, 0.0);
            engine.registerReceiver(receiver);
            engine.receiveInRange(receiver, 1.0, (emitter, signal, distance, amplitude, travelTime, receivedPhase) -> callbacks.incrementAndGet());
        }

        submitFirstWorkerBatch();

        current[0] = new FrequencySignal(880.0, 1.0, 0.0, 343.0);
        engine.updateEmitter(changed);

        drain();

        assertTrue(callbacks.get() >= 25 * 1023);
        assertTrue(callbacks.get() <= 25 * 1024);
    }

    @Test
    void denseReceptionRevalidatesAfterCallbackChangesSignal() throws Exception {
        requireWorkers();

        FrequencySignal original = new FrequencySignal(440.0, 1.0, 0.0, 343.0);
        FrequencySignal[] current = {original};

        record FixedEmitter(Vec3 position, FrequencySignal signal) implements FrequencyEmitter {
            @Override
            public boolean hasFixedWorldPosition() {
                return true;
            }
        }

        for (int i = 0; i < 1023; i++) {
            engine.registerChunkBound(BlockPos.ZERO, new FixedEmitter(Vec3.ZERO, original));
        }

        FrequencyEmitter changed = new FrequencyEmitter() {
            @Override
            public Vec3 position() {
                return Vec3.ZERO;
            }

            @Override
            public FrequencySignal signal() {
                return current[0];
            }

            @Override
            public boolean hasFixedWorldPosition() {
                return true;
            }
        };

        engine.registerChunkBound(BlockPos.ZERO, changed);

        AtomicInteger callbacks = new AtomicInteger();
        AtomicInteger changedCallbacks = new AtomicInteger();

        for (int i = 0; i < 25; i++) {
            TestReceiver receiver = new TestReceiver(440.0, 0.0);
            engine.registerReceiver(receiver);

            engine.receiveInRange(receiver, 1.0, (emitter, signal, distance, amplitude, travelTime, receivedPhase) -> {
                callbacks.incrementAndGet();

                if (emitter == changed) {
                    if (changedCallbacks.getAndIncrement() == 0) {
                        current[0] = new FrequencySignal(440.0, 0.5, 0.0, 343.0);
                    } else {
                        assertTrue(signal.amplitude() == 1.0 || signal.amplitude() == 0.5);
                    }
                }
            });
        }

        drain();

        assertEquals(25 * 1024, callbacks.get());
        assertEquals(25, changedCallbacks.get());
        TestReceiver fresh = new TestReceiver(440.0, 0.0);
        engine.registerReceiver(fresh);
        AtomicInteger freshChanged = new AtomicInteger();
        engine.receiveInRange(fresh, 1.0, (emitter, signal, distance, amplitude, travelTime, receivedPhase) -> {
            if (emitter == changed) {
                assertEquals(0.5, signal.amplitude(), 0.0);
                freshChanged.incrementAndGet();
            }
        });
        drain();
        assertEquals(1, freshChanged.get());
    }

    @Test
    void denseBoundsRemainValidAfterBoundaryEmitterReplacement() throws Exception {
        requireWorkers();
        FrequencySignal signal = new FrequencySignal(440.0, 1.0, 0.0, 343.0);

        record FixedEmitter(Vec3 position, FrequencySignal signal) implements FrequencyEmitter {
            @Override
            public boolean hasFixedWorldPosition() {
                return true;
            }
        }

        for (int i = 0; i < 1024; i++) {
            engine.registerChunkBound(BlockPos.ZERO, new FixedEmitter(Vec3.ZERO, signal));
        }

        Vec3 firstPosition = new Vec3(8.0, 0.0, 0.0);
        var first = engine.registerChunkBound(BlockPos.containing(firstPosition), new FixedEmitter(firstPosition, signal));

        TestReceiver receiver = new TestReceiver(440.0, 0.0);
        engine.registerReceiver(receiver);

        AtomicInteger callbacks = new AtomicInteger();

        for (int i = 0; i < 25; i++) {
            engine.receiveInRange(receiver, 32.0, (emitter, current, distance, amplitude, travelTime, receivedPhase) -> callbacks.incrementAndGet());
        }

        drain();
        assertEquals(25 * 1025, callbacks.get());

        first.close();

        Vec3 secondPosition = new Vec3(-8.0, 0.0, 0.0);
        engine.registerChunkBound(BlockPos.containing(secondPosition), new FixedEmitter(secondPosition, signal));

        for (int i = 0; i < 25; i++) {
            engine.receiveInRange(receiver, 32.0, (emitter, current, distance, amplitude, travelTime, receivedPhase) -> callbacks.incrementAndGet());
        }

        drain();

        assertEquals(50 * 1025, callbacks.get());
        assertEquals(0.0, engine.receptionTimings().synchronousMs());
        assertEquals(0, engine.pendingReceptionBatchCount());
    }

    @Test
    void receiverMovementInvalidatesQueuedReception() throws Exception {
        requireWorkers();
        registerEmitters(1024);

        AtomicReference<Vec3> position = new AtomicReference<>(Vec3.ZERO);

        FrequencyReceiver receiver = mock(FrequencyReceiver.class);
        when(receiver.position()).thenAnswer(invocation -> position.get());
        when(receiver.tunedFrequencyHz()).thenReturn(440.0);
        when(receiver.toleranceHz()).thenReturn(0.0);

        engine.registerReceiver(receiver);

        Thread serverThread = Thread.currentThread();
        AtomicInteger callbacks = new AtomicInteger();
        AtomicInteger staleResults = new AtomicInteger();

        engine.receiveInRange(receiver, 1.0, (emitter, signal, distanceSquared, amplitude, travelTime, receivedPhase) -> {
            if (Thread.currentThread() != serverThread || Math.abs(distanceSquared) > 1.0e-12) {
                staleResults.incrementAndGet();
            }

            callbacks.incrementAndGet();
        });

        submitFirstWorkerBatch();
        position.set(new Vec3(0.25, 0.0, 0.0));
        drain();

        assertEquals(1024, callbacks.get());
        assertEquals(0, staleResults.get());
    }

    @Test
    void sameReceiverRetriesBeforeNewerReception() throws Exception {
        requireWorkers();
        registerEmitters(1023);

        TestEmitter changed = new TestEmitter(440.0);
        engine.register(changed);

        TestReceiver receiver = new TestReceiver(440.0, 0.0);
        engine.registerReceiver(receiver);

        Thread serverThread = Thread.currentThread();
        AtomicInteger callbacks = new AtomicInteger();
        AtomicInteger orderViolations = new AtomicInteger();

        for (int i = 0; i < 2; i++) {
            int requestIndex = i;

            engine.receiveInRange(receiver, 1.0, (emitter, signal, distance, amplitude, travelTime, receivedPhase) -> {
                if (Thread.currentThread() != serverThread || callbacks.get() / 1024 != requestIndex) {
                    orderViolations.incrementAndGet();
                }

                callbacks.incrementAndGet();
            });
        }

        assertEquals(2, engine.pendingReceptionBatchCount());
        submitFirstWorkerBatch();
        changed.emitting = false;
        drain();

        assertEquals(2047, callbacks.get());
        assertEquals(0, orderViolations.get());
        assertEquals(0, engine.pendingReceptionBatchCount());
    }

    @Test
    void validationFailureRetriesBeforeNextReceiverRequest() throws Exception {
        requireWorkers();
        registerEmitters(1024);

        AtomicBoolean failValidation = new AtomicBoolean();

        FrequencyReceiver receiver = mock(FrequencyReceiver.class);
        when(receiver.position()).thenAnswer(invocation -> {
            if (failValidation.compareAndSet(true, false)) {
                throw new IllegalStateException("Transient receiver position failure");
            }

            return Vec3.ZERO;
        });
        when(receiver.tunedFrequencyHz()).thenReturn(440.0);
        when(receiver.toleranceHz()).thenReturn(0.0);

        engine.registerReceiver(receiver);

        Thread serverThread = Thread.currentThread();
        AtomicInteger firstCallbacks = new AtomicInteger();
        AtomicInteger secondCallbacks = new AtomicInteger();
        AtomicInteger orderViolations = new AtomicInteger();

        engine.receiveInRange(receiver, 1.0, (emitter, signal, distance, amplitude, travelTime, receivedPhase) -> {
            if (Thread.currentThread() != serverThread || secondCallbacks.get() != 0) {
                orderViolations.incrementAndGet();
            }

            firstCallbacks.incrementAndGet();
        });

        engine.receiveInRange(receiver, 1.0, (emitter, signal, distance, amplitude, travelTime, receivedPhase) -> {
            if (Thread.currentThread() != serverThread || firstCallbacks.get() != 1024) {
                orderViolations.incrementAndGet();
            }

            secondCallbacks.incrementAndGet();
        });

        assertEquals(2, engine.pendingReceptionBatchCount());

        submitFirstWorkerBatch();
        failValidation.set(true);

        drain();

        assertEquals(1024, firstCallbacks.get());
        assertEquals(1024, secondCallbacks.get());
        assertEquals(0, orderViolations.get());
        assertEquals(0, engine.pendingReceptionBatchCount());
        assertTrue(engine.submittedReceptionBatchCount() >= 2);
        assertTrue(engine.receptionSchedulerDiagnostics().maxSingleValidationMs() > 0.0);
    }

    @Test
    void batchedReceptionDeliversAllSignalsOnceOnServerThread() throws Exception {
        requireWorkers();
        registerEmitters(1024);

        TestReceiver receiver = new TestReceiver(440.0, 0.0);
        engine.registerReceiver(receiver);

        Thread serverThread = Thread.currentThread();
        AtomicInteger calls = new AtomicInteger();
        AtomicInteger signals = new AtomicInteger();

        engine.receiveInRange(receiver, 1.0, batch -> {
            assertSame(serverThread, Thread.currentThread());
            assertSame(receiver, batch.receiver());
            assertEquals(1024, batch.size());

            for (int i = 0; i < batch.size(); i++) {
                assertNotNull(batch.emitter(i));
                assertEquals(440.0, batch.signal(i).frequencyHz());
                assertTrue(Double.isFinite(batch.distanceSquaredMeters(i)));
                assertTrue(Double.isFinite(batch.receivedAmplitude(i)));
                assertTrue(Double.isFinite(batch.travelTimeSeconds(i)));
            }

            double expectedPower = 0.0;
            for (int i = 0; i < batch.size(); i++) {
                double amplitude = batch.receivedAmplitude(i);
                expectedPower += amplitude * amplitude;
            }
            assertEquals(expectedPower, batch.quality().totalPower(), 0.0);
            calls.incrementAndGet();
            signals.addAndGet(batch.size());
        });

        drain();

        assertEquals(1, calls.get());
        assertEquals(1024, signals.get());
        assertTrue(engine.receptionMainBreakdown().viewCount() >= 1L);
    }

    @Test
    void worldReflectionPreservesPhaseAcrossReceptionModes() throws Exception {
        requireWorkers();
        FrequencyMaterialAttenuation.setEnabled(false);
        when(level.getMinBuildHeight()).thenReturn(0);
        when(level.getMaxBuildHeight()).thenReturn(384);
        ServerChunkCache chunks = level.getChunkSource();
        var air = mock(net.minecraft.world.level.chunk.LevelChunk.class);
        var metal = mock(net.minecraft.world.level.chunk.LevelChunk.class);
        var airSections = new net.minecraft.world.level.chunk.LevelChunkSection[24];
        var metalSections = new net.minecraft.world.level.chunk.LevelChunkSection[24];
        var section = mock(net.minecraft.world.level.chunk.LevelChunkSection.class, withSettings().extraInterfaces(com.krimzik.spectra.api.material.FrequencyMaterialSectionAccess.class));
        var access = (com.krimzik.spectra.api.material.FrequencyMaterialSectionAccess) section;
        var material = mock(com.krimzik.spectra.api.material.FrequencyMaterialSectionSnapshot.class);
        when(material.cell(anyInt(), anyInt(), anyInt())).thenReturn(new com.krimzik.spectra.api.material.FrequencyMaterialSectionSnapshot.Cell(0.0, com.krimzik.spectra.api.material.FrequencyMaterialClassifier.METAL, -1));
        when(section.getBlockState(anyInt(), anyInt(), anyInt())).thenReturn(net.minecraft.world.level.block.Blocks.IRON_BLOCK.defaultBlockState());
        when(access.spectra$materialSnapshot(server)).thenReturn(material);
        when(access.spectra$materialSnapshotCurrent(eq(server), any())).thenReturn(true);
        metalSections[0] = section;
        when(air.getSections()).thenReturn(airSections);
        when(metal.getSections()).thenReturn(metalSections);
        when(air.getBlockState(any(BlockPos.class))).thenReturn(net.minecraft.world.level.block.Blocks.AIR.defaultBlockState());
        when(metal.getBlockState(any(BlockPos.class))).thenAnswer(call -> {
            BlockPos pos = call.getArgument(0);
            return pos.getY() >= 0 && pos.getY() < 16 ? net.minecraft.world.level.block.Blocks.IRON_BLOCK.defaultBlockState() : net.minecraft.world.level.block.Blocks.AIR.defaultBlockState();
        });
        when(chunks.getChunkNow(anyInt(), anyInt())).thenAnswer(call -> (int) call.getArgument(0) == 1 ? metal : air);
        FrequencySignal wave = new FrequencySignal(100.0, 1.0, 0.4, 100.0);
        registerInterferenceEmitter(engine, new Vec3(14.5, 8.5, 8.5), wave);
        FrequencyReceiver receiver = mock(FrequencyReceiver.class);
        when(receiver.position()).thenReturn(new Vec3(14.5, 8.5, 9.5));
        when(receiver.tunedFrequencyHz()).thenReturn(100.0);
        when(receiver.toleranceHz()).thenReturn(0.0);
        engine.registerReceiver(receiver);
        double[] direct = new double[2];
        double[] sync = new double[2];
        double[] individual = new double[2];
        double[] batched = new double[2];
        AtomicInteger callbacks = new AtomicInteger();
        try (MockedStatic<FrequencyMaterialConfig> config = mockStatic(FrequencyMaterialConfig.class, CALLS_REAL_METHODS)) {
            config.when(FrequencyMaterialConfig::reflectionEnabled).thenReturn(false);
            engine.forEachReceivedInRange(receiver, 8.0, (emitter, signal, distance, amplitude, delay, phase) -> {
                direct[0] = amplitude;
                direct[1] = phase;
            });

            config.when(FrequencyMaterialConfig::reflectionEnabled).thenReturn(true);
            config.when(FrequencyMaterialConfig::maxPropagationPaths).thenReturn(4);
            engine.forEachReceivedInRange(receiver, 8.0, (emitter, signal, distance, amplitude, delay, phase) -> {
                assertSame(wave, signal);
                assertEquals(0.01, delay, 1e-15);
                sync[0] = amplitude;
                sync[1] = phase;
            });

            assertTrue(Math.abs(sync[0] * Math.cos(sync[1]) - direct[0] * Math.cos(direct[1])) > 1e-8 || Math.abs(sync[0] * Math.sin(sync[1]) - direct[0] * Math.sin(direct[1])) > 1e-8, "Reflection must contribute to the received wave");
            engine.receiveInRange(receiver, 8.0, (emitter, signal, distance, amplitude, delay, phase) -> {
                assertSame(wave, signal);
                assertEquals(0.01, delay, 1e-15);
                individual[0] = amplitude;
                individual[1] = phase;
                callbacks.incrementAndGet();
            });

            engine.receiveInRange(receiver, 8.0, batch -> {
                assertEquals(1, batch.size());
                batched[0] = batch.receivedAmplitude(0);
                batched[1] = batch.receivedPhaseRadians(0);
                callbacks.incrementAndGet();
            });

            drain();
            assertEquals(2, callbacks.get());
            assertArrayEquals(sync, individual, 1e-12);
            assertArrayEquals(sync, batched, 1e-12);
            var paths = new java.util.ArrayList<java.util.List<FrequencyEngine.VisualPath>>();
            for (int i = 0; i < 2; i++) {
                engine.receiveInRange(receiver, 8.0, (com.krimzik.spectra.api.consumers.FrequencyReceptionBatchConsumer.Raw) batch -> {
                    assertEquals(1, batch.size());
                    assertEquals(sync[0], batch.receivedAmplitude(0), 1e-12);
                    assertEquals(sync[1], batch.receivedPhaseRadians(0), 1e-12);
                    assertEquals(new Vec3(14.5, 8.5, 8.5), batch.capturedEmitterPosition(0));
                    assertTrue(batch.rawPaths(0).stream().anyMatch(path -> (path.interactions() & FrequencyEngine.VisualPath.REFLECTION) != 0 && !path.points().isEmpty()));
                    assertTrue(batch.rawEnginePathCount(0) > 1);
                    assertTrue(batch.rawCaptureInfo(0).startsWith("captured"));
                    paths.add(batch.rawPaths(0));
                });
                drain();
            }
            assertEquals(2, paths.size());
            assertEquals(paths.getFirst().stream().map(FrequencyEngine.VisualPath::points).toList(), paths.getLast().stream().map(FrequencyEngine.VisualPath::points).toList());

            var distant = mock(FrequencyEmitter.class);
            var distantPosition = new Vec3(145.5, 140.5, 140.5);
            when(distant.position()).thenReturn(distantPosition);
            when(distant.signal()).thenReturn(wave);
            when(distant.isEmitting()).thenReturn(true);
            when(distant.motionSnapshot(level)).thenReturn(new com.krimzik.spectra.api.motion.FrequencyMotionSnapshot(distantPosition.x, distantPosition.y, distantPosition.z, 1.0, 0.0, -1.0));
            engine.register(distant);
            when(receiver.toleranceHz()).thenReturn(1.0);
            var synchronousNear = new java.util.concurrent.atomic.AtomicReference<Double>();
            engine.forEachReceivedInRange(receiver, 256.0, (emitter, signal, distance, amplitude, delay, phase) -> {
                if (emitter != distant) synchronousNear.set(amplitude);
            });
            assertNotNull(synchronousNear.get());
            assertEquals(sync[0], synchronousNear.get(), 1e-12);

            var deliveredNear = new AtomicBoolean();
            engine.receiveInRange(receiver, 256.0, (com.krimzik.spectra.api.consumers.FrequencyReceptionBatchConsumer.Raw) batch -> {
                for (int i = 0; i < batch.size(); i++) {
                    if (batch.emitter(i) == distant) continue;
                    assertEquals(sync[0], batch.receivedAmplitude(i), 1e-12);
                    assertTrue(batch.rawEnginePathCount(i) > 1);
                    assertTrue(batch.rawCaptureInfo(i).startsWith("partitioned captured"));
                    assertTrue(batch.rawPaths(i).stream().anyMatch(path -> (path.interactions() & FrequencyEngine.VisualPath.REFLECTION) != 0));
                    deliveredNear.set(true);
                }
            });
            drain();
            assertTrue(deliveredNear.get());
        }
    }

    @Test
    void workerDeliveryMatchesAutomaticDopplerReception() throws Exception {
        requireWorkers();
        var signal = new FrequencySignal(1000, 2, 0.7, 300);
        FrequencyEmitter emitter = mock(FrequencyEmitter.class);
        when(emitter.position()).thenReturn(Vec3.ZERO);
        when(emitter.signal()).thenReturn(signal);
        when(emitter.isEmitting()).thenReturn(true);
        when(emitter.motionSnapshot(level)).thenReturn(new com.krimzik.spectra.api.motion.FrequencyMotionSnapshot(0, 0, 0, 0, 0, 0));
        FrequencyReceiver receiver = mock(FrequencyReceiver.class);
        when(receiver.position()).thenReturn(new Vec3(10, 0, 0));
        when(receiver.tunedFrequencyHz()).thenReturn(900.0);
        when(receiver.motionSnapshot(level)).thenReturn(new com.krimzik.spectra.api.motion.FrequencyMotionSnapshot(10, 0, 0, 30, 0, 0));
        engine.register(emitter);
        engine.registerReceiver(receiver);
        double[] sync = new double[2];
        double[] individual = new double[2];
        AtomicInteger callbacks = new AtomicInteger();
        AtomicReference<FrequencyReceptionBatch> result = new AtomicReference<>();
        try (var config = mockStatic(FrequencyMaterialConfig.class, CALLS_REAL_METHODS)) {
            config.when(FrequencyMaterialConfig::reflectionEnabled).thenReturn(false);
            engine.forEachReceivedInRange(receiver, 20, (source, original, distance, amplitude, delay, phase) -> {
                sync[0] = amplitude;
                sync[1] = phase;
            });
            assertTrue(sync[0] > 0);
            double expected = engine.sampleInterferenceInRange(receiver, 20, 0.037);
            engine.receiveInRange(receiver, 20, (source, original, distance, amplitude, delay, phase) -> {
                individual[0] = amplitude;
                individual[1] = phase;
                callbacks.incrementAndGet();
            });
            engine.receiveInRange(receiver, 20, result::set);
            drain();
            assertEquals(1, callbacks.get());
            assertNotNull(result.get());
            assertEquals(1, result.get().size());
            assertSame(signal, result.get().signal(0));
            assertArrayEquals(sync, individual, 1e-12);
            assertEquals(sync[0], result.get().receivedAmplitude(0), 1e-12);
            assertEquals(expected, result.get().sampleReceived(0, 0.037), 1e-12);
            assertTrue(engine.submittedReceptionBatchCount() > 0);
        }
    }

    @Test
    void denseSharedFramePreservesReceiverDistances() throws Exception {
        requireWorkers();

        record FixedEmitter(Vec3 position, FrequencySignal signal) implements FrequencyEmitter {
            @Override
            public boolean hasFixedWorldPosition() {
                return true;
            }
        }

        record PositionedReceiver(Vec3 position, double tunedFrequencyHz, double toleranceHz) implements FrequencyReceiver {}
        FrequencySignal signal = new FrequencySignal(440.0, 1.0, 0.0, 343.0);

        for (int i = 0; i < 1024; i++) {
            Vec3 position = new Vec3(i % 32, 0.0, i / 32);
            engine.registerChunkBound(BlockPos.containing(position), new FixedEmitter(position, signal));
        }

        AtomicInteger batches = new AtomicInteger();

        for (int i = 0; i < 25; i++) {
            Vec3 position = new Vec3(i % 5, 0.0, i / 5);
            PositionedReceiver receiver = new PositionedReceiver(position, 440.0, 0.0);

            engine.registerReceiver(receiver);

            engine.receiveInRange(receiver, 128.0, batch -> {
                assertEquals(1024, batch.size());

                for (int j = 0; j < batch.size(); j++) {
                    double expected = batch.emitter(j).position().distanceToSqr(receiver.position());
                    assertEquals(expected, batch.distanceSquaredMeters(j), 1.0e-9);
                }

                batches.incrementAndGet();
            });
        }

        drain();

        assertEquals(25, batches.get());
        String summary = engine.sharedEmitterFrameSummary();
        String[] frame = summary.split("[= ]");
        long sharedReceivers = Long.parseLong(frame[1]);
        long sharedPaths = Long.parseLong(frame[3]);
        assertTrue(sharedReceivers > 0, summary);
        assertEquals(sharedReceivers * 1024L, sharedPaths, summary);
    }

    @Test
    void rawReceptionNotifiesRetriesAndTerminalDiscardWithoutWaitingForViewTimeout() throws Exception {
        requireWorkers();
        registerEmitters(1024);
        TestReceiver receiver = new TestReceiver(440.0, 0.0);
        engine.registerReceiver(receiver);
        var callbacks = new AtomicInteger();
        var availability = new java.util.ArrayList<Boolean>();
        var pending = new java.util.ArrayList<Boolean>();
        var consumer = new FrequencyReceptionBatchConsumer.Raw() {
            @Override
            public void accept(FrequencyReceptionBatch batch) {
                callbacks.incrementAndGet();
            }

            @Override
            public void unavailable(boolean retrying) {
                availability.add(retrying);
                pending.add(engine.isReceptionPending(receiver, this));
            }
        };

        try (MockedStatic<FrequencyMaterialConfig> config = mockStatic(FrequencyMaterialConfig.class, CALLS_REAL_METHODS)) {
            config.when(FrequencyMaterialConfig::reflectionEnabled).thenReturn(true);
            config.when(FrequencyMaterialConfig::maxReflectionBounces).thenReturn(3);
            config.when(FrequencyMaterialConfig::maxPropagationPaths).thenReturn(8);
            engine.receiveInRange(receiver, 1.0, consumer);
            assertTrue(engine.isReceptionPending(receiver, consumer));
            int invalidated = 0;
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (engine.pendingReceptionBatchCount() != 0 && System.nanoTime() < deadline) {
                simulatedGameTick.incrementAndGet();
                engine.processCompletedReceptionBatches();
                if (engine.submittedReceptionBatchCount() > invalidated) {
                    invalidated = engine.submittedReceptionBatchCount();
                    engine.onChunkUnload(Long.MIN_VALUE);
                }
                Thread.sleep(1);
            }

            assertEquals(0, engine.pendingReceptionBatchCount(), engine.receptionDebugState());
            assertEquals(3, invalidated);
            assertEquals(java.util.List.of(true, true, false), availability);
            assertEquals(java.util.List.of(true, true, false), pending);
            assertFalse(engine.isReceptionPending(receiver, consumer));
            assertEquals(1, engine.exhaustedReflectionRequests());
            assertEquals(0, callbacks.get());
            assertEquals(0.0, engine.receptionTimings().synchronousMs());

            config.when(FrequencyMaterialConfig::reflectionEnabled).thenReturn(false);
            engine.receiveInRange(receiver, 1.0, consumer);
            assertTrue(engine.isReceptionPending(receiver, consumer));
            drain();
            assertEquals(1, callbacks.get());
            assertFalse(engine.isReceptionPending(receiver, consumer));
            assertEquals(java.util.List.of(true, true, false), availability);
        }
    }

    @Test
    void repeatedlyInvalidatedHeavyReflectionDoesNotRunSynchronously() throws Exception {
        requireWorkers();
        registerEmitters(1024);
        TestReceiver receiver = new TestReceiver(440.0, 0.0);
        engine.registerReceiver(receiver);
        AtomicInteger callbacks = new AtomicInteger();
        try (MockedStatic<FrequencyMaterialConfig> config = mockStatic(FrequencyMaterialConfig.class, CALLS_REAL_METHODS)) {
            config.when(FrequencyMaterialConfig::reflectionEnabled).thenReturn(true);
            config.when(FrequencyMaterialConfig::maxReflectionBounces).thenReturn(3);
            config.when(FrequencyMaterialConfig::maxPropagationPaths).thenReturn(8);
            engine.receiveInRange(receiver, 1.0, (emitter, signal, distance, amplitude, travelTime, phase) -> callbacks.incrementAndGet());
            int invalidated = 0;
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (engine.pendingReceptionBatchCount() != 0 && System.nanoTime() < deadline) {
                simulatedGameTick.incrementAndGet();
                engine.processCompletedReceptionBatches();
                if (engine.submittedReceptionBatchCount() > invalidated) {
                    invalidated = engine.submittedReceptionBatchCount();
                    engine.onChunkUnload(Long.MIN_VALUE);
                }
                Thread.sleep(1);
            }
            assertEquals(0, engine.pendingReceptionBatchCount(), engine.receptionDebugState());
            assertEquals(3, invalidated);
            assertEquals(1, engine.exhaustedReflectionRequests());
            assertEquals(0, callbacks.get());
            assertEquals(0.0, engine.receptionTimings().synchronousMs());
        }
    }
}