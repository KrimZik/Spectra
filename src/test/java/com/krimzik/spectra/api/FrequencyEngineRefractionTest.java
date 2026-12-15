package com.krimzik.spectra.api;

import com.krimzik.spectra.api.TRx.FrequencyEmitter;
import com.krimzik.spectra.api.TRx.FrequencyReceiver;
import com.krimzik.spectra.api.material.FrequencyMaterialAttenuation;
import com.krimzik.spectra.api.material.FrequencyMaterialClassifier;
import com.krimzik.spectra.api.material.FrequencyMaterialConfig;
import com.krimzik.spectra.api.material.FrequencyMaterialFrequencyCurve;
import com.krimzik.spectra.api.material.FrequencyMaterialRules;
import com.krimzik.spectra.api.material.FrequencyMaterialSectionAccess;
import com.krimzik.spectra.api.material.FrequencyMaterialSectionSnapshot;
import com.krimzik.spectra.api.material.MinecraftJointWavePath;
import com.krimzik.spectra.math.FrequencyMath;
import dev.ryanhcode.sable.api.sublevel.SubLevelContainer;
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
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mockito.Mockito.*;

class FrequencyEngineRefractionTest extends FrequencyEngineFixture {
    private static final Vec3 SOURCE = new Vec3(0.5, 8.5, 1.5);
    private static final Vec3 TARGET = new Vec3(12.5, 8.5, 11.5);
    private static final FrequencySignal SIGNAL = new FrequencySignal(123.0, 2.0, 0.7, 100.0);
    private final AtomicLong tick = new AtomicLong();
    private MockedStatic<FrequencySpace> space;
    private MockedStatic<SubLevelContainer> sable;
    private boolean enabled;

    private LevelChunkSection section;
    private FrequencyReceiver receiver;

    private record Emitter(Vec3 position, FrequencySignal signal) implements FrequencyEmitter {
        @Override
        public boolean hasFixedWorldPosition() { return true; }
    }

    private record Receiver(Vec3 position, double tunedFrequencyHz, double toleranceHz) implements FrequencyReceiver {}

    @BeforeEach
    void prepare() {
        enabled = FrequencyMaterialAttenuation.enabled();

        FrequencyMaterialAttenuation.setEnabled(true);
        FrequencyMaterialRules.replaceOverrides(List.of());
        configure(0.5);
        space = mockWorldSpace(level);
        sable = mockStatic(SubLevelContainer.class);
        sable.when(() -> SubLevelContainer.getContainer(level)).thenReturn(null);
        when(level.getGameTime()).thenAnswer(call -> tick.get());
        when(level.getMinBuildHeight()).thenReturn(0);
        when(level.getMaxBuildHeight()).thenReturn(384);
        var chunks = mock(ServerChunkCache.class);
        when(level.getChunkSource()).thenReturn(chunks);
        var chunk = mock(LevelChunk.class);
        var sections = new LevelChunkSection[24];
        var states = new PalettedContainer<>(Block.BLOCK_STATE_REGISTRY, Blocks.AIR.defaultBlockState(), PalettedContainer.Strategy.SECTION_STATES);
        for (int y = 0; y < 16; y++) for (int z = 0; z < 16; z++) for (int x = 4; x < 8; x++) states.set(x, y, z, Blocks.STONE.defaultBlockState());
        section = mock(LevelChunkSection.class, withSettings().extraInterfaces(FrequencyMaterialSectionAccess.class));
        when(section.getStates()).thenReturn(states);
        when(section.getBlockState(anyInt(), anyInt(), anyInt())).thenAnswer(call -> states.get(call.getArgument(0), call.getArgument(1), call.getArgument(2)));
        when(chunk.getBlockState(any())).thenAnswer(call -> {
            net.minecraft.core.BlockPos pos = call.getArgument(0);
            return pos.getY() >= 0 && pos.getY() < 16 && pos.getX() >= 4 && pos.getX() < 8 ? Blocks.STONE.defaultBlockState() : Blocks.AIR.defaultBlockState();
        });
        sections[0] = section;
        when(chunk.getSections()).thenReturn(sections);
        when(chunks.getChunkNow(anyInt(), anyInt())).thenReturn(chunk);
        refreshSnapshot();
        engine.register(new Emitter(SOURCE, SIGNAL));
        receiver = new Receiver(TARGET, SIGNAL.frequencyHz(), 0.0);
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

    private static void configure(double factor) {
        FrequencyMaterialRules.replaceMaterials(List.of(), Map.of(FrequencyMaterialClassifier.STONE, new FrequencyMaterialRules.Properties(3.0, null, 3.0, null, factor)));
    }

    private void refreshSnapshot() {
        var access = (FrequencyMaterialSectionAccess) section;
        var snapshot = FrequencyMaterialSectionSnapshot.capture(section);
        when(access.spectra$materialSnapshot(server)).thenReturn(snapshot);
        when(access.spectra$materialSnapshotCurrent(eq(server), any())).thenAnswer(call -> call.getArgument(1) == snapshot);
    }

    private static double refractedSine(double speedFactor) {
        double low = 0.0, high = 1.0;
        for (int i = 0; i < 100; i++) {
            double middle = (low + high) * 0.5;
            double innerSin = speedFactor * middle;
            double horizontal = 8.0 * middle / Math.sqrt(1.0 - middle * middle) + 4.0 * innerSin / Math.sqrt(1.0 - innerSin * innerSin);
            if (horizontal < 10.0) low = middle;
            else high = middle;
        }
        return (low + high) * 0.5;
    }

    private static double[] expected(double speedFactor, boolean attenuation, boolean reflection) {
        double sine = refractedSine(speedFactor);
        double outer = 8.0 / Math.sqrt(1.0 - sine * sine);
        double inner = 4.0 / Math.sqrt(1.0 - speedFactor * speedFactor * sine * sine);
        double delay = (outer + inner / speedFactor) / SIGNAL.propagationSpeed();
        double amplitude = SIGNAL.amplitude() / (outer + inner);
        if (attenuation) amplitude *= Math.pow(10.0, -3.0 * inner / 20.0);
        if (reflection) amplitude *= 0.75;
        return new double[]{amplitude, delay, FrequencyMath.phaseAtTime(SIGNAL.frequencyHz(), 0.0, SIGNAL.phaseRadians(), delay)};
    }

    private double[] synchronous() {
        var result = new AtomicReference<double[]>();
        engine.forEachReceivedInRange(receiver, 20.0, (emitter, signal, distanceSquared, amplitude, delay, phase) -> {
            assertSame(SIGNAL, signal);
            assertEquals(SOURCE.distanceToSqr(receiver.position()), distanceSquared, 0.0);
            assertNull(result.getAndSet(new double[]{amplitude, delay, phase}));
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
    void synchronousReceptionUsesBentDistanceAttenuationAndDelayOnlyWhenConfigured() {
        try (var config = mockStatic(FrequencyMaterialConfig.class, CALLS_REAL_METHODS)) {
            config.when(FrequencyMaterialConfig::reflectionEnabled).thenReturn(false);
            config.when(FrequencyMaterialConfig::refractionEnabled).thenReturn(true);
            assertArrayEquals(expected(0.5, true, false), synchronous(), 1.0e-10);
            config.when(FrequencyMaterialConfig::refractionEnabled).thenReturn(false);
            assertArrayEquals(expected(1.0, true, false), synchronous(), 1.0e-10);
            config.when(FrequencyMaterialConfig::refractionEnabled).thenReturn(true);
            configure(1.0);
            refreshSnapshot();
            assertArrayEquals(expected(1.0, true, false), synchronous(), 1.0e-10);
            configure(0.8);
            refreshSnapshot();
            assertArrayEquals(expected(0.8, true, false), synchronous(), 1.0e-10);
        }
    }

    @Test
    void visualRefractionAndRangeUseTheSamePhysicalReception() {
        try (var config = mockStatic(FrequencyMaterialConfig.class, CALLS_REAL_METHODS)) {
            config.when(FrequencyMaterialConfig::refractionEnabled).thenReturn(true);
            config.when(FrequencyMaterialConfig::reflectionEnabled).thenReturn(false);
            config.when(FrequencyMaterialConfig::workerThreads).thenReturn(0);
            var reference = synchronous();
            var tx = FrequencySpectralReception.at(SOURCE, null);
            var rx = FrequencySpectralReception.at(TARGET, null);
            var visual = new AtomicReference<FrequencyEngine.VisualReception>();
            var range = new AtomicReference<Double>();
            assertTrue(engine.scheduleVisualReception(SIGNAL, tx, rx, SIGNAL.frequencyHz(), 0.0, 0.0, 20.0, () -> false, visual::set));
            assertNotNull(visual.get());
            assertTrue(visual.get().completeWithinSearch());
            assertEquals(1, visual.get().paths().size());
            var path = visual.get().paths().getFirst();
            assertEquals(2, path.points().size());
            assertEquals(4.0, path.points().getFirst().x, 1.0e-10);
            assertEquals(8.0, path.points().getLast().x, 1.0e-10);
            assertEquals(reference[0], path.amplitude(), 1.0e-10);
            assertEquals(reference[0], visual.get().combinedAmplitude(), 1.0e-10);
            assertEquals(reference[1], path.delaySeconds(), 1.0e-10);
            assertTrue(engine.scheduleVisualRangeSample(SIGNAL, tx, TARGET, 20.0, () -> false, range::set));
            assertNotNull(range.get());
            assertEquals(reference[0], range.get(), 1.0e-10);
        }
    }

    @Test
    void disablingBulkAttenuationDoesNotDisableRefractionOrBoundaryTransmission() {
        try (var config = mockStatic(FrequencyMaterialConfig.class, CALLS_REAL_METHODS)) {
            config.when(FrequencyMaterialConfig::refractionEnabled).thenReturn(true);
            config.when(FrequencyMaterialConfig::reflectionEnabled).thenReturn(false);
            FrequencyMaterialAttenuation.setEnabled(false);
            assertArrayEquals(expected(0.5, false, false), synchronous(), 1.0e-10);
            config.when(FrequencyMaterialConfig::reflectionEnabled).thenReturn(true);
            config.when(FrequencyMaterialConfig::maxPropagationPaths).thenReturn(1);
            assertArrayEquals(expected(0.5, false, true), synchronous(), 1.0e-10);
        }
    }

    @Test
    void workerAndBatchCallbacksUseSamePhysicalResultAsSynchronousReception() throws Exception {
        assumeTrue(FrequencyMaterialConfig.workerThreads() > 0);
        try (var config = mockStatic(FrequencyMaterialConfig.class, CALLS_REAL_METHODS)) {
            config.when(FrequencyMaterialConfig::refractionEnabled).thenReturn(true);
            config.when(FrequencyMaterialConfig::reflectionEnabled).thenReturn(false);
            var reference = synchronous();
            engine.registerReceiver(receiver);
            var single = new AtomicReference<double[]>();
            var grouped = new AtomicReference<FrequencyReceptionBatch>();
            engine.receiveInRange(receiver, 20.0, (emitter, signal, distanceSquared, amplitude, delay, phase) -> single.set(new double[]{amplitude, delay, phase}));
            engine.receiveInRange(receiver, 20.0, grouped::set);
            drain();
            assertTrue(engine.submittedReceptionBatchCount() > 0);
            assertNotNull(single.get());
            assertNotNull(grouped.get());
            assertArrayEquals(expected(0.5, true, false), reference, 1.0e-10);
            assertArrayEquals(reference, single.get(), 1.0e-10);
            var batch = grouped.get();
            assertEquals(1, batch.size());
            assertEquals(SOURCE.distanceToSqr(TARGET), batch.distanceSquaredMeters(0), 0.0);
            assertArrayEquals(reference, new double[]{batch.receivedAmplitude(0), batch.travelTimeSeconds(0), batch.receivedPhaseRadians(0)}, 1.0e-10);
        }
    }

    @Test
    void automaticReflectionSelectionPreservesSynchronousAndWorkerArrivals() throws Exception {
        assumeTrue(FrequencyMaterialConfig.workerThreads() > 0);
        receiver = new Receiver(new Vec3(2.5, 8.5, 5.5), SIGNAL.frequencyHz(), 0.0);
        try (var config = mockStatic(FrequencyMaterialConfig.class, CALLS_REAL_METHODS)) {
            config.when(FrequencyMaterialConfig::refractionEnabled).thenReturn(true);
            config.when(FrequencyMaterialConfig::reflectionEnabled).thenReturn(true);
            config.when(FrequencyMaterialConfig::maxReflectionBounces).thenReturn(1);
            config.when(FrequencyMaterialConfig::maxPropagationPaths).thenReturn(1);
            var direct = synchronous();
            config.when(FrequencyMaterialConfig::maxPropagationPaths).thenReturn(2);
            var combined = synchronous();
            assertEquals(direct[1], combined[1], 1.0e-12);
            double realDifference = combined[0] * Math.cos(combined[2]) - direct[0] * Math.cos(direct[2]);
            double imaginaryDifference = combined[0] * Math.sin(combined[2]) - direct[0] * Math.sin(direct[2]);
            assertTrue(Math.hypot(realDifference, imaginaryDifference) > 1.0e-8);
            engine.registerReceiver(receiver);
            var single = new AtomicReference<double[]>();
            var grouped = new AtomicReference<FrequencyReceptionBatch>();
            engine.receiveInRange(receiver, 20.0, (emitter, signal, distanceSquared, amplitude, delay, phase) -> single.set(new double[]{amplitude, delay, phase}));
            engine.receiveInRange(receiver, 20.0, grouped::set);
            drain();
            assertNotNull(single.get());
            assertNotNull(grouped.get());
            assertArrayEquals(combined, single.get(), 1.0e-10);
            var batch = grouped.get();
            assertEquals(1, batch.size());
            assertArrayEquals(combined, new double[]{batch.receivedAmplitude(0), batch.travelTimeSeconds(0), batch.receivedPhaseRadians(0)}, 1.0e-10);
        }
    }

    @Test
    void movingWorldReceiverUsesBentArrivalFrequencyInSyncAndWorkerReception() throws Exception {
        assumeTrue(FrequencyMaterialConfig.workerThreads() > 0);
        double sine = refractedSine(0.5);
        double shifted = SIGNAL.frequencyHz() * (1.0 - 10.0 * Math.sqrt(1.0 - sine * sine) / SIGNAL.propagationSpeed());
        receiver = new FrequencyReceiver() {
            @Override
            public Vec3 position() { return TARGET; }

            @Override
            public Vec3 additionalWorldVelocityMetersPerSecond() { return new Vec3(10.0, 0.0, 0.0); }

            @Override
            public double tunedFrequencyHz() { return shifted; }

            @Override
            public double toleranceHz() { return 1.0e-5; }
        };
        try (var config = mockStatic(FrequencyMaterialConfig.class, CALLS_REAL_METHODS)) {
            config.when(FrequencyMaterialConfig::reflectionEnabled).thenReturn(false);
            config.when(FrequencyMaterialConfig::refractionEnabled).thenReturn(true);
            var reference = synchronous();
            var expected = expected(0.5, true, false);
            assertEquals(expected[0], reference[0], 1.0e-10);
            assertEquals(expected[1], reference[1], 1.0e-10);
            engine.registerReceiver(receiver);
            var grouped = new AtomicReference<FrequencyReceptionBatch>();
            engine.receiveInRange(receiver, 20.0, grouped::set);
            drain();
            assertNotNull(grouped.get());
            assertEquals(1, grouped.get().size());
            assertEquals(reference[0], grouped.get().receivedAmplitude(0), 1.0e-10);
            assertEquals(reference[1], grouped.get().travelTimeSeconds(0), 1.0e-10);
            config.when(FrequencyMaterialConfig::refractionEnabled).thenReturn(false);
            var count = new AtomicLong();
            engine.forEachReceivedInRange(receiver, 20.0, (emitter, signal, distance, amplitude, delay, phase) -> count.incrementAndGet());
            assertEquals(0, count.get());
        }
    }

    private void dispatchFullGroup() throws Exception {
        var dispatch = FrequencyEngine.class.getDeclaredMethod("dispatchReceptionBatches", long.class);
        dispatch.setAccessible(true);
        dispatch.invoke(engine, System.nanoTime() + TimeUnit.SECONDS.toNanos(10));
        drain();
    }

    @Test
    void sourceMajorPhysicalBatchesPreserveResultsWithAndWithoutBatching() throws Exception {
        sourceMajorPhysicalBatchesPreserveResults(false);
    }

    @Test
    void sourceMajorDiffractionBatchesPreserveResultsWithAndWithoutBatching() throws Exception {
        sourceMajorPhysicalBatchesPreserveResults(true);
    }

    private void sourceMajorPhysicalBatchesPreserveResults(boolean diffraction) throws Exception {
        assumeTrue(FrequencyMaterialConfig.workerThreads() > 0);
        try (var config = mockStatic(FrequencyMaterialConfig.class, CALLS_REAL_METHODS)) {
            config.when(FrequencyMaterialConfig::refractionEnabled).thenReturn(true);
            config.when(FrequencyMaterialConfig::reflectionEnabled).thenReturn(true);
            config.when(FrequencyMaterialConfig::diffractionEnabled).thenReturn(diffraction);
            config.when(FrequencyMaterialConfig::maxDiffractionEdges).thenReturn(2);
            config.when(FrequencyMaterialConfig::maxReflectionBounces).thenReturn(3);
            config.when(FrequencyMaterialConfig::maxPropagationPaths).thenReturn(8);
            engine.register(new Emitter(new Vec3(12.5, 8.5, 11.5), SIGNAL));
            engine.enableReceptionReflectionStageProfiling();
            int size = MinecraftJointWavePath.RECEPTION_BATCH_SIZE;
            var receivers = new FrequencyReceiver[size];
            var batched = new FrequencyReceptionBatch[size];
            var scalar = new FrequencyReceptionBatch[size];
            for (int i = 0; i < size; i++) {
                receivers[i] = new Receiver(new Vec3(2.5, 8.5, 5.2 + i * 0.01), SIGNAL.frequencyHz(), 0.0);
                engine.registerReceiver(receivers[i]);
                int index = i;
                engine.receiveInRange(receivers[i], 20.0, result -> batched[index] = result);
            }

            dispatchFullGroup();
            String stages = engine.receptionReflectionStageSummary();
            assertTrue(stages.contains("jointBatchGroups=") && !stages.contains("jointBatchGroups=0 "), stages);
            engine.useJointReceptionBatchForDiagnostic(diffraction, false);
            for (int i = 0; i < size; i++) {
                int index = i;
                engine.receiveInRange(receivers[i], 20.0, result -> scalar[index] = result);
            }

            dispatchFullGroup();
            for (int i = 0; i < size; i++) {
                assertNotNull(batched[i]);
                assertNotNull(scalar[i]);
                assertEquals(2, batched[i].size());
                assertEquals(batched[i].size(), scalar[i].size());
                for (int j = 0; j < batched[i].size(); j++) {
                    assertSame(scalar[i].emitter(j), batched[i].emitter(j));
                    assertEquals(scalar[i].signal(j), batched[i].signal(j));
                    assertEquals(scalar[i].distanceSquaredMeters(j), batched[i].distanceSquaredMeters(j), 0.0);
                    assertEquals(scalar[i].receivedAmplitude(j), batched[i].receivedAmplitude(j), 1.0e-10);
                    assertEquals(scalar[i].travelTimeSeconds(j), batched[i].travelTimeSeconds(j), 1.0e-12);
                    assertEquals(scalar[i].receivedPhaseRadians(j), batched[i].receivedPhaseRadians(j), 1.0e-9);
                }
            }
        }
    }

    @Test
    void broadbandRefractionIntegratesMaterialLossInSyncAndWorkerReception() throws Exception {
        assumeTrue(FrequencyMaterialConfig.workerThreads() > 0);
        var curve = new FrequencyMaterialFrequencyCurve(new double[]{190.0, 240.0, 290.0}, new double[]{0.7, 1.0, 1.3});
        FrequencyMaterialRules.replaceMaterials(List.of(), Map.of(FrequencyMaterialClassifier.STONE, new FrequencyMaterialRules.Properties(3.0, null, 3.0, curve, 0.5)));
        refreshSnapshot();
        var signal = new FrequencySignal(240.0, SIGNAL.amplitude(), SIGNAL.phaseRadians(), SIGNAL.propagationSpeed(), 100.0);
        engine.register(new Emitter(SOURCE, signal));
        receiver = new Receiver(TARGET, signal.frequencyHz(), 50.0);
        try (var config = mockStatic(FrequencyMaterialConfig.class, CALLS_REAL_METHODS)) {
            config.when(FrequencyMaterialConfig::reflectionEnabled).thenReturn(false);
            config.when(FrequencyMaterialConfig::refractionEnabled).thenReturn(true);
            var sync = new AtomicReference<double[]>();
            engine.forEachReceivedInRange(receiver, 20.0, (emitter, received, distance, amplitude, delay, phase) -> {
                assertSame(signal, received);
                assertNull(sync.getAndSet(new double[]{amplitude, delay, phase}));
            });
            assertNotNull(sync.get());
            double sine = refractedSine(0.5);
            double inner = 4.0 / Math.sqrt(1.0 - 0.25 * sine * sine), outer = 8.0 / Math.sqrt(1.0 - sine * sine);
            double power = 0.0;
            int samples = 8192;
            for (int i = 0; i < samples; i++) {
                double hz = 190.0 + (i + 0.5) * 100.0 / samples;
                power += Math.pow(10.0, -3.0 * inner * curve.multiplier(hz) / 10.0);
            }
            double amplitude = signal.amplitude() * Math.sqrt(power / samples) / (inner + outer);
            assertEquals(amplitude, sync.get()[0], amplitude * 3.0e-4);
            assertEquals((outer + inner / 0.5) / signal.propagationSpeed(), sync.get()[1], 1.0e-10);
            engine.registerReceiver(receiver);
            var grouped = new AtomicReference<FrequencyReceptionBatch>();
            engine.receiveInRange(receiver, 20.0, grouped::set);
            drain();
            assertNotNull(grouped.get());
            assertEquals(1, grouped.get().size());
            assertArrayEquals(sync.get(), new double[]{grouped.get().receivedAmplitude(0), grouped.get().travelTimeSeconds(0), grouped.get().receivedPhaseRadians(0)}, 1.0e-10);
        }
    }

    @Test
    void broadbandReflectionMatchesIndependentNarrowbandPowerIntegration() {
        var signal = new FrequencySignal(300.0, SIGNAL.amplitude(), SIGNAL.phaseRadians(), SIGNAL.propagationSpeed(), 80.0);
        engine.register(new Emitter(SOURCE, signal));
        Vec3 position = new Vec3(2.5, 8.5, 5.5);
        receiver = new Receiver(position, signal.frequencyHz(), 40.0);
        try (var config = mockStatic(FrequencyMaterialConfig.class, CALLS_REAL_METHODS)) {
            config.when(FrequencyMaterialConfig::reflectionEnabled).thenReturn(true);
            config.when(FrequencyMaterialConfig::refractionEnabled).thenReturn(true);
            config.when(FrequencyMaterialConfig::maxReflectionBounces).thenReturn(1);
            config.when(FrequencyMaterialConfig::maxPropagationPaths).thenReturn(2);
            var broadband = new AtomicReference<Double>();
            engine.forEachReceivedInRange(receiver, 20.0, (emitter, received, distance, amplitude, delay, phase) -> {
                assertSame(signal, received);
                assertNull(broadband.getAndSet(amplitude));
            });
            assertNotNull(broadband.get());
            double power = 0.0;
            int samples = 256;
            for (int i = 0; i < samples; i++) {
                double hz = 260.0 + (i + 0.5) * 80.0 / samples;
                var tone = new FrequencySignal(hz, signal.amplitude(), signal.phaseRadians(), signal.propagationSpeed());
                try (var registration = engine.register(new Emitter(SOURCE, tone))) {
                    var narrow = new AtomicReference<Double>();
                    engine.forEachReceivedInRange(new Receiver(position, hz, 0.0), 20.0, (emitter, received, distance, amplitude, delay, phase) -> {
                        assertSame(tone, received);
                        assertNull(narrow.getAndSet(amplitude));
                    });
                    assertNotNull(narrow.get());
                    power += narrow.get() * narrow.get();
                }
            }
            assertEquals(Math.sqrt(power / samples), broadband.get(), 2.0e-5);
        }
    }

    @Test
    void movingBroadbandReceiverMatchesBentBandRatherThanStraightLineBand() throws Exception {
        assumeTrue(FrequencyMaterialConfig.workerThreads() > 0);
        var signal = new FrequencySignal(240.0, SIGNAL.amplitude(), SIGNAL.phaseRadians(), SIGNAL.propagationSpeed(), 0.1);
        engine.register(new Emitter(SOURCE, signal));
        double sine = refractedSine(0.5);
        double shifted = signal.frequencyHz() * (1.0 - 10.0 * Math.sqrt(1.0 - sine * sine) / signal.propagationSpeed());
        receiver = new FrequencyReceiver() {
            @Override
            public Vec3 position() { return TARGET; }

            @Override
            public Vec3 additionalWorldVelocityMetersPerSecond() { return new Vec3(10.0, 0.0, 0.0); }

            @Override
            public double tunedFrequencyHz() { return shifted; }

            @Override
            public double toleranceHz() { return 0.1; }
        };
        try (var config = mockStatic(FrequencyMaterialConfig.class, CALLS_REAL_METHODS)) {
            config.when(FrequencyMaterialConfig::reflectionEnabled).thenReturn(false);
            config.when(FrequencyMaterialConfig::refractionEnabled).thenReturn(true);
            var sync = new AtomicReference<double[]>();
            engine.forEachReceivedInRange(receiver, 20.0, (emitter, received, distance, amplitude, delay, phase) -> {
                assertSame(signal, received);
                assertNull(sync.getAndSet(new double[]{amplitude, delay, phase}));
            });
            assertNotNull(sync.get());
            var expected = expected(0.5, true, false);
            assertEquals(expected[0], sync.get()[0], 1.0e-10);
            assertEquals(expected[1], sync.get()[1], 1.0e-10);
            engine.registerReceiver(receiver);
            var grouped = new AtomicReference<FrequencyReceptionBatch>();
            engine.receiveInRange(receiver, 20.0, grouped::set);
            drain();
            assertNotNull(grouped.get());
            assertEquals(1, grouped.get().size());
            assertArrayEquals(sync.get(), new double[]{grouped.get().receivedAmplitude(0), grouped.get().travelTimeSeconds(0), grouped.get().receivedPhaseRadians(0)}, 1.0e-10);
            config.when(FrequencyMaterialConfig::refractionEnabled).thenReturn(false);
            var count = new AtomicLong();
            engine.forEachReceivedInRange(receiver, 20.0, (emitter, received, distance, amplitude, delay, phase) -> count.incrementAndGet());
            assertEquals(0, count.get());
        }
    }

    @Test
    void shiftedBroadbandInterfererContributesOnlyAcceptedPowerToSinr() throws Exception {
        assumeTrue(FrequencyMaterialConfig.workerThreads() > 0);
        double sine = refractedSine(0.5);
        double scale = 1.0 - 10.0 * Math.sqrt(1.0 - sine * sine) / SIGNAL.propagationSpeed();
        var jammer = new FrequencySignal(SIGNAL.frequencyHz() + 1.0, SIGNAL.amplitude() * 5.0, 0.0, SIGNAL.propagationSpeed(), 4.0);
        var outside = new FrequencySignal(400.0, SIGNAL.amplitude() * 100.0, 0.0, SIGNAL.propagationSpeed(), 2.0);
        engine.register(new Emitter(SOURCE, jammer));
        engine.register(new Emitter(SOURCE, outside));
        receiver = new FrequencyReceiver() {
            @Override
            public Vec3 position() { return TARGET; }

            @Override
            public Vec3 additionalWorldVelocityMetersPerSecond() { return new Vec3(10.0, 0.0, 0.0); }

            @Override
            public double tunedFrequencyHz() { return SIGNAL.frequencyHz() * scale; }

            @Override
            public double toleranceHz() { return 0.5; }
        };
        try (var config = mockStatic(FrequencyMaterialConfig.class, CALLS_REAL_METHODS)) {
            config.when(FrequencyMaterialConfig::reflectionEnabled).thenReturn(false);
            config.when(FrequencyMaterialConfig::refractionEnabled).thenReturn(true);
            var received = new java.util.IdentityHashMap<FrequencySignal, Double>();
            engine.forEachReceivedInRange(receiver, 20.0, (emitter, signal, distance, amplitude, delay, phase) -> received.put(signal, amplitude));
            assertEquals(2, received.size());
            assertFalse(received.containsKey(outside));
            double desired = expected(0.5, true, false)[0];
            double accepted = FrequencySpectrum.receivedPowerFraction(jammer.frequencyHz() * scale, jammer.bandwidthHz() * scale, receiver.tunedFrequencyHz(), receiver.bandwidthHz(), 0.0);
            double interference = desired * 5.0 * Math.sqrt(accepted);
            assertEquals(desired, received.get(SIGNAL), 1.0e-10);
            assertEquals(interference, received.get(jammer), 1.0e-10);
            engine.registerReceiver(receiver);
            var grouped = new AtomicReference<FrequencyReceptionBatch>();
            engine.receiveInRange(receiver, 20.0, grouped::set);
            drain();
            var batch = grouped.get();
            assertNotNull(batch);
            assertEquals(2, batch.size());
            int index = batch.signal(0) == SIGNAL ? 0 : 1;
            assertSame(SIGNAL, batch.signal(index));
            var quality = batch.receptionQuality(index);
            assertEquals(desired * desired, quality.desiredPower(), 1.0e-10);
            assertEquals(interference * interference, quality.interferencePower(), 1.0e-10);
            assertEquals(1, quality.interferingEmitters());
            assertEquals(10.0 * Math.log10(desired * desired / (interference * interference + quality.noisePower())), quality.sinrDb(), 1.0e-10);
        }
    }
}