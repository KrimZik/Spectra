package com.krimzik.spectra.api;

import com.krimzik.spectra.api.TRx.FrequencyEmitter;
import com.krimzik.spectra.api.TRx.FrequencyReceiver;
import com.krimzik.spectra.api.material.*;
import com.krimzik.spectra.api.motion.StructureCoordinateFrame;
import com.krimzik.spectra.api.motion.StructureMotionField;
import com.krimzik.spectra.math.MaterialAttenuationMath;
import com.krimzik.spectra.math.WavePathGeometry.Point;
import dev.ryanhcode.sable.api.sublevel.SubLevelContainer;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

import java.util.List;
import java.util.Map;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mockito.Mockito.*;

class FrequencyStructureReceptionTest extends FrequencyEngineFixture {
    private static final Vec3 SOURCE = new Vec3(0.5, 65.5, 0.5), TARGET = new Vec3(12.5, 65.5, 0.5);
    private static final FrequencySignal SIGNAL = new FrequencySignal(915000000.0, 1.0, 0.0, 343.0);
    private static final Point ZERO = new Point(0, 0, 0), X = new Point(1, 0, 0), Y = new Point(0, 1, 0), Z = new Point(0, 0, 1);
    private static final StructureMotionField STILL = new StructureMotionField(ZERO, ZERO, ZERO, ZERO, ZERO);
    private MockedStatic<FrequencySpace> space;
    private MockedStatic<SubLevelContainer> sable;
    private boolean enabled;
    private FrequencyReceiver receiver;
    private final AtomicLong tick = new AtomicLong();

    private record Emitter(Vec3 position, FrequencySignal signal) implements FrequencyEmitter {
        @Override
        public boolean hasFixedWorldPosition() { return true; }
    }

    private record Receiver(Vec3 position, double tunedFrequencyHz, double toleranceHz) implements FrequencyReceiver {}

    @BeforeEach
    void prepare() {
        tick.set(0L);
        when(level.getGameTime()).thenAnswer(invocation -> tick.get());
        when(server.getTickCount()).thenAnswer(invocation -> (int) tick.get());
        enabled = FrequencyMaterialAttenuation.enabled();
        FrequencyMaterialAttenuation.setEnabled(true);
        FrequencyMaterialRules.replaceMaterials(List.of(), Map.of(FrequencyMaterialClassifier.AIR, new FrequencyMaterialRules.Properties(0.25, null, null), FrequencyMaterialClassifier.STONE, new FrequencyMaterialRules.Properties(3.0, null, null)));
        space = mockWorldSpace(level);
        sable = mockStatic(SubLevelContainer.class);
        sable.when(() -> SubLevelContainer.getContainer(level)).thenReturn(null);
        when(level.getMinBuildHeight()).thenReturn(-64);
        when(level.getMaxBuildHeight()).thenReturn(320);
        var chunks = mock(ServerChunkCache.class);
        when(level.getChunkSource()).thenReturn(chunks);
        var chunk = mock(LevelChunk.class);
        var states = new PalettedContainer<>(Block.BLOCK_STATE_REGISTRY, Blocks.AIR.defaultBlockState(), PalettedContainer.Strategy.SECTION_STATES);
        var section = mock(LevelChunkSection.class, withSettings().extraInterfaces(FrequencyMaterialSectionAccess.class));
        when(section.getStates()).thenReturn(states);
        when(section.hasOnlyAir()).thenReturn(true);
        when(section.getBlockState(anyInt(), anyInt(), anyInt())).thenReturn(Blocks.AIR.defaultBlockState());
        var snapshot = FrequencyMaterialSectionSnapshot.capture(section);
        var access = (FrequencyMaterialSectionAccess) section;
        when(access.spectra$materialSnapshot(server)).thenReturn(snapshot);
        when(access.spectra$materialSnapshotCurrent(server, snapshot)).thenReturn(true);
        var sections = new LevelChunkSection[24];
        sections[8] = section;
        when(chunk.getSections()).thenReturn(sections);
        when(chunk.getBlockState(any())).thenReturn(Blocks.AIR.defaultBlockState());
        when(chunks.getChunkNow(anyInt(), anyInt())).thenReturn(chunk);
        engine.register(new Emitter(SOURCE, SIGNAL));
        receiver = new Receiver(TARGET, SIGNAL.frequencyHz(), 0.0);
        engine.registerReceiver(receiver);
    }

    @AfterEach
    void cleanup() {
        engine.shutdown();
        FrequencyApi.workers(server).shutdown();
        if (sable != null) sable.close();
        if (space != null) space.close();
        FrequencyMaterialRules.replaceOverrides(List.of());
        FrequencyMaterialAttenuation.setEnabled(enabled);
    }

    private StructureProviderRegistry.Structure register(StructureProviderRegistry.Provider provider) {
        var frame = new StructureCoordinateFrame(ZERO, new Point(4, 65, 0), new Point(4, 0, 0), Y, Z);
        return provider.register(new Object(), Map.of(BlockPos.ZERO, Blocks.STONE.defaultBlockState()), Function.identity(), 1L, new WaveMaterialGeometryCache.Bounds(0, 0, 0, 0, 0, 0), frame, STILL);
    }

    private double synchronous() {
        var result = new AtomicReference<Double>();
        engine.forEachReceivedInRange(receiver, 16.0, (emitter, signal, distanceSquared, amplitude, delay, phase) -> {
            assertEquals(144.0, distanceSquared, 0.0);
            assertNull(result.getAndSet(amplitude));
        });
        assertNotNull(result.get());
        return result.get();
    }

    private void drain() throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        long nextTick = System.nanoTime();
        while (engine.pendingReceptionBatchCount() != 0 && System.nanoTime() < deadline) {
            long now = System.nanoTime();
            if (now >= nextTick) {
                tick.incrementAndGet();
                nextTick = now + TimeUnit.MILLISECONDS.toNanos(50);
            }
            engine.processCompletedReceptionBatches();
            Thread.sleep(1);
        }
        assertEquals(0, engine.pendingReceptionBatchCount(), engine.receptionDebugState());
    }

    @Test
    void synchronousAndFallbackUseRegisteredAttenuationWithoutReflections() throws Exception {
        try (var config = mockStatic(FrequencyMaterialConfig.class, CALLS_REAL_METHODS); var provider = engine.structureProviders().registerProvider("create")) {
            config.when(FrequencyMaterialConfig::reflectionEnabled).thenReturn(false);
            config.when(FrequencyMaterialConfig::refractionEnabled).thenReturn(false);
            config.when(FrequencyMaterialConfig::workerThreads).thenReturn(0);
            double baseline = synchronous();
            var structure = register(provider);
            double expected = MaterialAttenuationMath.amplitudeFactor(8.0 * 0.25 + 4.0 * 3.0) / 12.0;
            assertEquals(expected, synchronous(), 1.0e-12);
            var batch = new AtomicReference<FrequencyReceptionBatch>();
            engine.receiveInRange(receiver, 16.0, batch::set);
            drain();
            assertNotNull(batch.get());
            assertEquals(1, batch.get().size());
            assertEquals(expected, batch.get().receivedAmplitude(0), 1.0e-12);
            structure.close();
            assertEquals(baseline, synchronous(), 1.0e-12);
        }
    }

    @Test
    void workerAndSynchronousUseSameRegisteredAttenuation() throws Exception {
        assumeTrue(FrequencyMaterialConfig.workerThreads() > 0);
        try (var config = mockStatic(FrequencyMaterialConfig.class, CALLS_REAL_METHODS); var provider = engine.structureProviders().registerProvider("create")) {
            config.when(FrequencyMaterialConfig::reflectionEnabled).thenReturn(false);
            config.when(FrequencyMaterialConfig::refractionEnabled).thenReturn(false);
            register(provider);
            double expected = synchronous();
            assertEquals(MaterialAttenuationMath.amplitudeFactor(8.0 * 0.25 + 4.0 * 3.0) / 12.0, expected, 1.0e-12);
            var single = new AtomicReference<Double>();
            var batch = new AtomicReference<FrequencyReceptionBatch>();
            engine.receiveInRange(receiver, 16.0, (emitter, signal, distanceSquared, amplitude, delay, phase) -> single.set(amplitude));
            engine.receiveInRange(receiver, 16.0, batch::set);
            drain();
            assertTrue(engine.submittedReceptionBatchCount() > 0);
            assertNotNull(single.get());
            assertNotNull(batch.get());
            assertEquals(expected, single.get(), 1.0e-12);
            assertEquals(expected, batch.get().receivedAmplitude(0), 1.0e-12);
        }
    }

    @Test
    void visualAndRangeReceptionUseRegisteredBoundaryTransmission() {
        try (var config = mockStatic(FrequencyMaterialConfig.class, CALLS_REAL_METHODS); var provider = engine.structureProviders().registerProvider("create")) {
            config.when(FrequencyMaterialConfig::reflectionEnabled).thenReturn(true);
            config.when(FrequencyMaterialConfig::refractionEnabled).thenReturn(false);
            config.when(FrequencyMaterialConfig::maxPropagationPaths).thenReturn(1);
            config.when(FrequencyMaterialConfig::workerThreads).thenReturn(0);
            double baseline = synchronous();
            register(provider);
            double expected = synchronous();
            assertTrue(expected < baseline);
            var tx = FrequencySpectralReception.at(SOURCE, null);
            var rx = FrequencySpectralReception.at(TARGET, null);
            var visual = new AtomicReference<FrequencyEngine.VisualReception>();
            var range = new AtomicReference<Double>();
            assertTrue(engine.scheduleVisualReception(SIGNAL, tx, rx, SIGNAL.frequencyHz(), 0.0, 0.0, 16.0, () -> false, visual::set));
            assertTrue(engine.scheduleVisualRangeSample(SIGNAL, tx, TARGET, 16.0, () -> false, range::set));
            assertNotNull(visual.get());
            assertTrue(visual.get().completeWithinSearch());
            assertEquals(expected, visual.get().combinedAmplitude(), 1.0e-12);
            assertEquals(expected, range.get(), 1.0e-12);
        }
    }

    private LinkedBlockingQueue<Runnable> deferredDeliveries() {
        var owner = Thread.currentThread();
        when(server.isSameThread()).thenAnswer(invocation -> Thread.currentThread() == owner);
        var deliveries = new LinkedBlockingQueue<Runnable>();
        doAnswer(invocation -> {
            deliveries.add(invocation.getArgument(0));
            return null;
        }).when(server).execute(any(Runnable.class));
        return deliveries;
    }

    private Runnable deferredVisual(AtomicReference<FrequencyEngine.VisualReception> result, AtomicBoolean obsolete) throws InterruptedException {
        var deliveries = deferredDeliveries();
        var tx = FrequencySpectralReception.at(SOURCE, null);
        var rx = FrequencySpectralReception.at(TARGET, null);
        assertTrue(engine.scheduleVisualReception(SIGNAL, tx, rx, SIGNAL.frequencyHz(), 0.0, 0.0, 16.0, obsolete::get, received -> assertNull(result.getAndSet(received))));
        var delivery = deliveries.poll(10, TimeUnit.SECONDS);
        assertNotNull(delivery);
        assertNull(result.get());
        return delivery;
    }

    private static void assertUnavailable(FrequencyEngine.VisualReception result) {
        assertNotNull(result);
        assertFalse(result.completeWithinSearch());
        assertTrue(Double.isNaN(result.combinedAmplitude()));
        assertTrue(result.paths().isEmpty());
    }

    @Test
    void deferredVisualRejectsNewProviderAndRemovedMaterialOwner() throws Exception {
        assumeTrue(FrequencyMaterialConfig.workerThreads() > 0);
        try (var config = mockStatic(FrequencyMaterialConfig.class, CALLS_REAL_METHODS)) {
            config.when(FrequencyMaterialConfig::reflectionEnabled).thenReturn(false);
            config.when(FrequencyMaterialConfig::refractionEnabled).thenReturn(false);
            var result = new AtomicReference<FrequencyEngine.VisualReception>();
            var obsolete = new AtomicBoolean();
            var delivery = deferredVisual(result, obsolete);
            try (var provider = engine.structureProviders().registerProvider("create")) {
                var structure = register(provider);
                delivery.run();
                assertUnavailable(result.getAndSet(null));
                delivery = deferredVisual(result, obsolete);
                delivery.run();
                assertTrue(result.getAndSet(null).completeWithinSearch());
                delivery = deferredVisual(result, obsolete);
                structure.close();
                delivery.run();
                assertUnavailable(result.get());
            }
        }
    }

    @Test
    void deferredVisualAllowsBoundedMovementButRejectsExpiredMovingGeometry() throws Exception {
        assumeTrue(FrequencyMaterialConfig.workerThreads() > 0);
        try (var config = mockStatic(FrequencyMaterialConfig.class, CALLS_REAL_METHODS); var provider = engine.structureProviders().registerProvider("create")) {
            config.when(FrequencyMaterialConfig::reflectionEnabled).thenReturn(false);
            config.when(FrequencyMaterialConfig::refractionEnabled).thenReturn(false);
            var structure = register(provider);
            var result = new AtomicReference<FrequencyEngine.VisualReception>();
            var obsolete = new AtomicBoolean();
            var moved = new StructureCoordinateFrame(ZERO, new Point(5, 65, 0), new Point(4, 0, 0), Y, Z);
            var moving = new StructureMotionField(ZERO, X, ZERO, ZERO, ZERO);
            var delivery = deferredVisual(result, obsolete);
            structure.publishPose(moved, moving);
            when(server.getTickCount()).thenReturn(4);
            delivery.run();
            assertTrue(result.getAndSet(null).completeWithinSearch());
            delivery = deferredVisual(result, obsolete);
            when(server.getTickCount()).thenReturn(9);
            delivery.run();
            assertUnavailable(result.getAndSet(null));
            structure.publishPose(moved, STILL);
            delivery = deferredVisual(result, obsolete);
            when(server.getTickCount()).thenReturn(14);
            delivery.run();
            assertTrue(result.get().completeWithinSearch());
        }
    }

    @Test
    void deferredVisualCompletesObsoleteAndShutdownWorkWithoutStaleArrivals() throws Exception {
        assumeTrue(FrequencyMaterialConfig.workerThreads() > 0);
        try (var config = mockStatic(FrequencyMaterialConfig.class, CALLS_REAL_METHODS); var provider = engine.structureProviders().registerProvider("create")) {
            config.when(FrequencyMaterialConfig::reflectionEnabled).thenReturn(false);
            config.when(FrequencyMaterialConfig::refractionEnabled).thenReturn(false);
            register(provider);
            var result = new AtomicReference<FrequencyEngine.VisualReception>();
            var obsolete = new AtomicBoolean();
            var delivery = deferredVisual(result, obsolete);
            obsolete.set(true);
            delivery.run();
            assertUnavailable(result.getAndSet(null));
            obsolete.set(false);
            delivery = deferredVisual(result, obsolete);
            engine.shutdown();
            delivery.run();
            assertUnavailable(result.get());
        }
    }

    @Test
    void deferredRangeRejectsMaterialReplacementBeforeDelivery() throws Exception {
        assumeTrue(FrequencyMaterialConfig.workerThreads() > 0);
        try (var config = mockStatic(FrequencyMaterialConfig.class, CALLS_REAL_METHODS); var provider = engine.structureProviders().registerProvider("create")) {
            config.when(FrequencyMaterialConfig::reflectionEnabled).thenReturn(false);
            config.when(FrequencyMaterialConfig::refractionEnabled).thenReturn(false);
            var structure = register(provider);
            var deliveries = deferredDeliveries();
            var result = new AtomicReference<Double>();
            var tx = FrequencySpectralReception.at(SOURCE, null);
            assertTrue(engine.scheduleVisualRangeSample(SIGNAL, tx, TARGET, 16.0, () -> false, amplitude -> assertNull(result.getAndSet(amplitude))));
            var delivery = deliveries.poll(10, TimeUnit.SECONDS);
            assertNotNull(delivery);
            assertNull(result.get());
            structure.publishMaterials(Map.of(BlockPos.ZERO, Blocks.DIRT.defaultBlockState()), Function.identity(), 2L, new WaveMaterialGeometryCache.Bounds(0, 0, 0, 0, 0, 0));
            delivery.run();
            assertNotNull(result.get());
            assertTrue(Double.isNaN(result.get()));
        }
    }
}
