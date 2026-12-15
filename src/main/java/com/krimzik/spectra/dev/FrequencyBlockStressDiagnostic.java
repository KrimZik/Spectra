package com.krimzik.spectra.dev;

import com.krimzik.spectra.api.FrequencyEngineDiagnostics;
import com.krimzik.spectra.api.FrequencyReceptionBatch;
import com.krimzik.spectra.api.consumers.FrequencyReceptionBatchConsumer;
import com.krimzik.spectra.api.FrequencyApi;
import com.krimzik.spectra.api.FrequencyEngine;
import com.krimzik.spectra.api.FrequencySignal;
import com.krimzik.spectra.api.TRx.FrequencyEmitter;
import com.krimzik.spectra.api.TRx.FrequencyReceiver;
import com.krimzik.spectra.api.consumers.FrequencyReceptionConsumer;
import com.krimzik.spectra.api.registration.FrequencyRegistration;
import com.mojang.logging.LogUtils;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.coordinates.BlockPosArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.level.LevelEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import org.slf4j.Logger;

import java.lang.management.ManagementFactory;
import java.util.Locale;
import java.util.UUID;
import java.util.function.Consumer;

public final class FrequencyBlockStressDiagnostic {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final int COUNT = 50_000;
    private static final int THREADED_COUNT = 1_200;
    private static final int THREADED_PROBES = 32;
    private static final double THREADED_FREQUENCY = 915_000_000.0;
    private static final double THREADED_RANGE = 2.0;
    private static final int FIXED = 25_000;
    private static final int REGISTER_PER_TICK = 256;
    private static final int STOP_PER_TICK = 512;
    private static final int WARMUP_TICKS = 40;
    private static final int MEASURE_TICKS = 600;
    private static final int SUSTAINED_TICKS = 6_000;
    private static final int SAMPLE_TICKS = 200;
    private static final int CHURN_TICKS = 20;
    private static final int CHURN_PAIRS = 4;
    private static final int QUERIES_PER_DIRECTION = 8;
    private static final double RANGE_METERS = 0.25;
    private static final FrequencySignal[] SIGNALS = new FrequencySignal[128];

    static {
        for (int i = 0; i < SIGNALS.length; i++) {
            SIGNALS[i] = new FrequencySignal(915_000_000.0 + i * 1000.0, 1.0, 0.0, 299_792_458.0);
        }
    }

    private static Session active;

    private FrequencyBlockStressDiagnostic() {}

    public static void install() {
        NeoForge.EVENT_BUS.addListener(FrequencyBlockStressDiagnostic::registerCommands);
        NeoForge.EVENT_BUS.addListener(FrequencyBlockStressDiagnostic::serverTick);
        NeoForge.EVENT_BUS.addListener(FrequencyBlockStressDiagnostic::levelUnload);
        NeoForge.EVENT_BUS.addListener(FrequencyBlockStressDiagnostic::serverStopped);
    }

    private static void registerCommands(RegisterCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("freqstress")
                .requires(source -> source.hasPermission(2))
                .then(Commands.literal("start").then(Commands.argument("pos", BlockPosArgument.blockPos()).executes(ctx -> start(ctx.getSource().getPlayerOrException(), BlockPosArgument.getLoadedBlockPos(ctx, "pos")))))
                .then(Commands.literal("threaded").then(Commands.argument("pos", BlockPosArgument.blockPos()).executes(ctx -> startThreaded(ctx.getSource().getPlayerOrException(), BlockPosArgument.getLoadedBlockPos(ctx, "pos"), false))))
                .then(Commands.literal("fairness").then(Commands.argument("pos", BlockPosArgument.blockPos()).executes(ctx -> startThreaded(ctx.getSource().getPlayerOrException(), BlockPosArgument.getLoadedBlockPos(ctx, "pos"), true))))
                .then(Commands.literal("fairness_narrowband").then(Commands.argument("pos", BlockPosArgument.blockPos()).executes(ctx -> startThreaded(ctx.getSource().getPlayerOrException(), BlockPosArgument.getLoadedBlockPos(ctx, "pos"), true, false, true))))
                .then(Commands.literal("fairness_stationary").then(Commands.argument("pos", BlockPosArgument.blockPos()).executes(ctx -> startThreaded(ctx.getSource().getPlayerOrException(), BlockPosArgument.getLoadedBlockPos(ctx, "pos"), true, true, false))))
                .then(Commands.literal("fairness_stationary_narrowband").then(Commands.argument("pos", BlockPosArgument.blockPos()).executes(ctx -> startThreaded(ctx.getSource().getPlayerOrException(), BlockPosArgument.getLoadedBlockPos(ctx, "pos"), true, true, true))))
                .then(Commands.literal("sustained").then(Commands.argument("pos", BlockPosArgument.blockPos()).executes(ctx -> startSustained(ctx.getSource().getPlayerOrException(), BlockPosArgument.getLoadedBlockPos(ctx, "pos")))))
                .then(Commands.literal("status").executes(ctx -> status(ctx.getSource().getPlayerOrException())))
                .then(Commands.literal("stop").executes(ctx -> stop(ctx.getSource().getPlayerOrException()))));
    }

    private static int start(ServerPlayer player, BlockPos pos) {
        if (active != null) {
            player.sendSystemMessage(Component.literal("[FreqStress] A run already exists; use /freqstress status or stop."));
            return 0;
        }
        ServerLevel level = player.serverLevel();
        active = new Session(level, pos.immutable(), player.getUUID());
        player.sendSystemMessage(Component.literal("[FreqStress] Started: 50K TX + 50K RX on one block entity. " + "Registration is batched. Keep the chunk loaded; use /freqstress status."));
        return 1;
    }

    private static int startThreaded(ServerPlayer player, BlockPos pos, boolean fairness) {
        return startThreaded(player, pos, fairness, false, false);
    }

    private static int startThreaded(ServerPlayer player, BlockPos pos, boolean fairness, boolean stationary, boolean narrowband) {
        if (active != null) {
            player.sendSystemMessage(Component.literal("[FreqStress] A run already exists; use /freqstress status or stop."));
            return 0;
        }
        ServerLevel level = player.serverLevel();
        active = new Session(level, pos.immutable(), player.getUUID(), true, fairness, stationary, narrowband);
        player.sendSystemMessage(Component.literal(fairness ? "[FreqStress] Fairness mode: 1200 TX/RX, 32 equivalent receivers, rotating submission order, 600 measured ticks. /freqstress status" : "[FreqStress] Threaded mode: 1200 TX/RX, 32 continuous receivers, 600 measured ticks. /freqstress status"));
        return 1;
    }

    private static int startSustained(ServerPlayer player, BlockPos pos) {
        if (active != null) {
            player.sendSystemMessage(Component.literal("[FreqStress] A run already exists; use /freqstress status or stop."));
            return 0;
        }

        active = new Session(player.serverLevel(), pos.immutable(), player.getUUID(), true, true, false, false, true);
        player.sendSystemMessage(Component.literal("[FreqStress] Sustained mode: 1200 TX/RX, 32 probes, unique transmitter positions, alternating receiver groups, registration churn and automatic cleanup. 6000 measured ticks. /freqstress status"));
        return 1;
    }

    private static int status(ServerPlayer player) {
        Session session = active;
        if (session == null) {
            player.sendSystemMessage(Component.literal("[FreqStress] No active run."));
            return 0;
        }

        player.sendSystemMessage(Component.literal(session.statusLine()));
        player.sendSystemMessage(Component.literal(session.timingLine()));
        if (session.threaded) player.sendSystemMessage(Component.literal(session.threadedLine()));
        return 1;
    }

    private static int stop(ServerPlayer player) {
        Session session = active;
        if (session == null) {
            player.sendSystemMessage(Component.literal("[FreqStress] No active run."));
            return 0;
        }

        session.requestStop();
        player.sendSystemMessage(Component.literal("[FreqStress] Batched cleanup started; /freqstress status for progress."));
        return 1;
    }

    private static void serverTick(ServerTickEvent.Post event) {
        Session session = active;
        if (session == null || session.level.getServer() != event.getServer()) return;

        if (session.state != State.STOPPING && session.state != State.CLEANUP_DRAIN && !session.anchorChunkLoaded()) {
            LOGGER.warn("[FreqStress] Anchor chunk unloaded; cleaning up.");
            session.requestStop();
        }

        try {
            session.tick();
            if (session.state == State.DONE) {
                active = null;
                LOGGER.info("[FreqStress] All registrations closed.");
            }
        } catch (RuntimeException exception) {
            LOGGER.error("[FreqStress] Diagnostic failed; cleaning up", exception);
            session.requestStop();
        }
    }

    private static void levelUnload(LevelEvent.Unload event) {
        if (active != null && active.level == event.getLevel()) {
            active.closeAll();
            active = null;
        }
    }

    private static void serverStopped(ServerStoppedEvent event) {
        if (active != null && active.level.getServer() == event.getServer()) {
            active.closeAll();
            active = null;
        }
    }

    private enum State { REGISTERING, INDEXING, WARMUP, MEASURING, DRAINING, COMPLETE, STOPPING, CLEANUP_DRAIN, DONE }

    private static final class Pair {
        final Vec3 home;
        Vec3 current;
        Pair(Vec3 home) {
            this.home = home;
            this.current = home;
        }
    }

    private static final class Tx implements FrequencyEmitter {
        final Pair pair;
        final boolean stationary;
        FrequencySignal signal;
        boolean enabled = true;
        Tx(Pair pair, FrequencySignal signal, boolean stationary) { this.pair = pair; this.signal = signal; this.stationary = stationary; }
        @Override public boolean hasFixedWorldPosition() { return stationary; }
        @Override public Vec3 position() { return pair.current; }
        @Override public FrequencySignal signal() { return signal; }
        @Override public boolean isEmitting() { return enabled; }
    }

    private static final class Rx implements FrequencyReceiver {
        final Pair pair;
        double frequency;
        final boolean threaded;
        Vec3 fixedPosition;
        Rx(Pair pair, double frequency, boolean threaded) { this.pair = pair; this.frequency = frequency; this.threaded = threaded; }
        @Override public Vec3 position() { return fixedPosition == null ? pair.current : fixedPosition; }
        @Override public double tunedFrequencyHz() { return frequency; }
        @Override public double toleranceHz() { return threaded ? 6_000.0 : 0.0; }
        @Override public double bandwidthHz() { return threaded ? 12_000.0 : 0.0; }
        @Override public double filterSkirtHz() { return threaded ? 2_000.0 : 0.0; }
    }

    private static final class ReceiverCounter implements Consumer<FrequencyReceiver> {
        FrequencyReceiver expected;
        int matches;
        void reset(FrequencyReceiver expected) { this.expected = expected; matches = 0; }
        @Override public void accept(FrequencyReceiver receiver) {
            if (receiver == expected) matches++;
        }
    }

    private static final class EmitterCounter implements FrequencyReceptionConsumer {
        FrequencyEmitter expected;
        int matches;
        void reset(FrequencyEmitter expected) { this.expected = expected; matches = 0; }
        @Override public void accept(FrequencyEmitter emitter, FrequencySignal signal, double distanceSquared, double amplitude, double travelTime, double receivedPhase) {
            if (emitter == expected && distanceSquared <= RANGE_METERS * RANGE_METERS) matches++;
        }
    }

    private static final class Session {
        final ServerLevel level;
        final BlockPos blockPos;
        final UUID requester;
        final FrequencyEngine engine;
        final boolean threaded;
        final boolean fairness, stationary, narrowband, sustained;
        final int measureTarget;
        final int initialEmitters, initialReceivers, initialSubscriptions;
        FrequencyEngineDiagnostics.BudgetWindow budgetWindow;
        int churnCursor, churnedPairs, cleanupDrainTicks;
        long churnNanos, peakChurnNanos;
        final int targetCount;
        FrequencyEngineDiagnostics.ReceptionState initialReception;
        FrequencyEngineDiagnostics.PipelineState initialPipeline, lastSamplePipeline;
        final Probe[] probes = new Probe[THREADED_PROBES];
        FrequencyEngineDiagnostics.ProbeTracking probeTracking;
        long threadedSubmitted;
        long threadedCallbacks;
        final int[] threadedProbeCallbacks = new int[THREADED_PROBES];
        final long[] threadedProbeLastTick = new long[THREADED_PROBES];
        final long[] threadedProbeMaxGap = new long[THREADED_PROBES];
        final long[] threadedProbeGapTotal = new long[THREADED_PROBES];
        final int[] threadedProbeGapSamples = new int[THREADED_PROBES];
        long threadedResults;
        long threadedEmpty;
        long threadedMaxAgeTicks;
        long threadedTotalAgeTicks;
        long threadedLateCallbacks;
        long threadedSubmitNanos;
        long threadedMaxSubmitNanos;
        int drainTicks;

        final Pair[] pairs;
        final Tx[] tx;
        final Rx[] rx;
        final FrequencyRegistration[] txRegistrations;
        final FrequencyRegistration[] rxRegistrations;
        final FrequencyRegistration[] subscriptions;
        final ReceiverCounter receiverCounter = new ReceiverCounter();
        final EmitterCounter emitterCounter = new EmitterCounter();

        State state = State.REGISTERING;
        int registered;
        int closing = -1;
        int indexTicks;
        int warmupTicks;
        int measuredTicks;
        int movementCursor;
        long movedPairs;
        long registrationNanos;
        long txQueryNanos;
        long rxQueryNanos;
        long maxQueryTickNanos;
        long misses;
        long totalTxQueries;
        long totalRxQueries;

        Session(ServerLevel level, BlockPos blockPos, UUID requester) {
            this(level, blockPos, requester, false, false, false, false);
        }

        Session(ServerLevel level, BlockPos blockPos, UUID requester, boolean threaded, boolean fairness, boolean stationary, boolean narrowband) {
            this(level, blockPos, requester, threaded, fairness, stationary, narrowband, false);
        }

        Session(ServerLevel level, BlockPos blockPos, UUID requester, boolean threaded, boolean fairness, boolean stationary, boolean narrowband, boolean sustained) {
            this.threaded = threaded;
            this.fairness = fairness;
            this.stationary = stationary;
            this.narrowband = narrowband;
            this.targetCount = threaded ? THREADED_COUNT : COUNT;
            this.sustained = sustained;
            this.measureTarget = sustained ? SUSTAINED_TICKS : MEASURE_TICKS;
            pairs = new Pair[targetCount];
            tx = new Tx[targetCount];
            rx = new Rx[targetCount];
            txRegistrations = new FrequencyRegistration[targetCount];
            rxRegistrations = new FrequencyRegistration[targetCount];
            subscriptions = new FrequencyRegistration[targetCount];
            this.level = level;
            this.blockPos = blockPos;
            this.requester = requester;
            this.engine = FrequencyApi.get(level);
            initialEmitters = engine.emitterCount();
            initialReceivers = engine.receiverCount();
            initialSubscriptions = engine.subscribedReceiverCount();
            this.initialReception = threaded ? FrequencyEngineDiagnostics.receptionState(engine) : null;
        }

        boolean anchorChunkLoaded() {
            return level.getChunkSource().hasChunk(blockPos.getX() >> 4, blockPos.getZ() >> 4);
        }

        void tick() {
            switch (state) {
                case REGISTERING -> registerBatch();
                case INDEXING -> {
                    indexTicks++;
                    if (engine.pendingReceiverWorldPositionRefreshCount() == 0) {
                        state = State.WARMUP;
                        LOGGER.info("[FreqStress] {} TX/RX indexed; beginning warmup.", targetCount);
                    } else if (indexTicks > 1_000) {
                        throw new IllegalStateException("Spatial refresh queue stalled");
                    }
                }
                case WARMUP -> {
                    movePairs();
                    if (threaded) runThreaded(false);
                    else runQueries(false);
                    if (++warmupTicks == WARMUP_TICKS) {
                        state = State.MEASURING;
                        if (threaded) {
                            initialReception = FrequencyEngineDiagnostics.receptionState(engine);
                            initialPipeline = FrequencyEngineDiagnostics.receptionPipelineState(engine);
                            LOGGER.info("[FreqStress] WORKLOAD stationary={} narrowband={}", stationary, narrowband);
                            LOGGER.info("[FreqStress] JOINT_PATH_CACHE phase=start {}", FrequencyEngineDiagnostics.jointPathCacheSummary(engine));
                            FrequencyReceiver[] tracked = new FrequencyReceiver[THREADED_PROBES];
                            System.arraycopy(rx, 0, tracked, 0, THREADED_PROBES);
                            probeTracking = FrequencyEngineDiagnostics.startProbeTracking(engine, tracked);
                            budgetWindow = FrequencyEngineDiagnostics.startBudgetTracking(engine, level.getGameTime());
                            if (sustained) logSustainedSample("start");
                        }
                        LOGGER.info("[FreqStress] Warmup complete; measuring {} ticks.", measureTarget);
                    }
                }
                case MEASURING -> {
                    movePairs();
                    if (sustained) updateSustainedWorkload();
                    if (threaded) runThreaded(true);
                    else runQueries(true);
                    measuredTicks++;
                    if (sustained && measuredTicks % SAMPLE_TICKS == 0) logSustainedSample("measure");
                    if (measuredTicks == measureTarget) {
                        if (threaded) state = State.DRAINING;
                        else finish();
                    }
                }
                case DRAINING -> {
                    if (engine.pendingReceptionBatchCount() == 0 || ++drainTicks == 100) finish();
                }
                case STOPPING -> closeBatch();
                case CLEANUP_DRAIN -> {
                    if (engine.pendingReceptionBatchCount() == 0 || ++cleanupDrainTicks == 100) {
                        logSustainedSample("cleanup");
                        LOGGER.info("[FreqStress] CLEANUP emitterDelta={} receiverDelta={} subscriptionDelta={} pending={} pendingIndex={} drainTicks={}", engine.emitterCount() - initialEmitters, engine.receiverCount() - initialReceivers, engine.subscribedReceiverCount() - initialSubscriptions, engine.pendingReceptionBatchCount(), engine.pendingReceiverWorldPositionRefreshCount(), cleanupDrainTicks);
                        state = State.DONE;
                    }
                }
                case COMPLETE, DONE -> { }
            }
        }

        void registerBatch() {
            long start = System.nanoTime();
            int end = Math.min(targetCount, registered + REGISTER_PER_TICK);
            while (registered < end) {
                int i = registered++;
                registerIndex(i);
            }
            registrationNanos += System.nanoTime() - start;
            if (registered == targetCount) {
                state = State.INDEXING;
                LOGGER.info("[FreqStress] Registered {} TX/RX; waiting for receiver spatial index.", targetCount);
            }
        }

        void registerIndex(int i) {
            Vec3 p = sustained ? new Vec3(blockPos.getX() + 0.5 + (i % 12) * 0.07, blockPos.getY() + 0.5 + (i / 12 % 10) * 0.07, blockPos.getZ() + 0.5 + (i / 120) * 0.07)
                    : threaded
                    ? new Vec3(blockPos.getX() + 0.5 + (i & 3) * 0.12, blockPos.getY() + 0.5 + ((i >>> 2) & 3) * 0.12, blockPos.getZ() + 0.5 + ((i >>> 4) & 3) * 0.12)
                    : new Vec3(blockPos.getX() + 0.5 + (i & 127) * 2.0, blockPos.getY() + 1.5 + ((i >>> 7) & 15) * 2.0, blockPos.getZ() + 0.5 + (i >>> 11) * 2.0);
            Pair pair = new Pair(p);
            FrequencySignal signal = threaded ? threadedSignal(i, false) : SIGNALS[i & 127];
            Tx emitter = new Tx(pair, signal, stationary);
            Rx receiver = new Rx(pair, threaded ? THREADED_FREQUENCY : signal.frequencyHz(), threaded);
            if (fairness && i < THREADED_PROBES) {
                receiver.fixedPosition = new Vec3(blockPos.getX() + 0.5, blockPos.getY() + 0.5, blockPos.getZ() + 0.5);
            }
            pairs[i] = pair;
            tx[i] = emitter;
            rx[i] = receiver;
            txRegistrations[i] = engine.registerChunkBound(blockPos, emitter);
            rxRegistrations[i] = engine.registerReceiverChunkBound(blockPos, receiver);
            subscriptions[i] = threaded ? engine.subscribeReceiver(receiver) : i < FIXED ? engine.subscribeFixedWorldReceiver(receiver) : engine.subscribeReceiver(receiver);
            if (threaded && i < THREADED_PROBES) probes[i] = new Probe(i);
        }

        void updateSustainedWorkload() {
            if (measuredTicks % SAMPLE_TICKS == 0) {
                boolean distinct = (measuredTicks / SAMPLE_TICKS & 1) != 0;
                for (int i = 0; i < THREADED_PROBES; i++) {
                    rx[i].fixedPosition = distinct ? pairs[i].home : new Vec3(blockPos.getX() + 0.5, blockPos.getY() + 0.5, blockPos.getZ() + 0.5);
                }
            }

            if (measuredTicks % CHURN_TICKS == 0) {
                long started = System.nanoTime();
                for (int j = 0; j < CHURN_PAIRS; j++) {
                    int i = THREADED_PROBES + churnCursor++ % (targetCount - THREADED_PROBES);
                    closeIndex(i);
                    registerIndex(i);
                    churnedPairs++;
                }
                long elapsed = System.nanoTime() - started;
                churnNanos += elapsed;
                peakChurnNanos = Math.max(peakChurnNanos, elapsed);
            }
        }

        void logSustainedSample(String phase) {
            Runtime runtime = Runtime.getRuntime();
            long committed = runtime.totalMemory();
            long used = committed - runtime.freeMemory();
            long collections = 0L, collectionMillis = 0L;
            for (var collector : ManagementFactory.getGarbageCollectorMXBeans()) {
                collections += Math.max(0L, collector.getCollectionCount());
                collectionMillis += Math.max(0L, collector.getCollectionTime());
            }
            LOGGER.info("[FreqStress] SUSTAINED_SAMPLE phase={} tick={} heapUsedBytes={} heapCommittedBytes={} gcCollections={} gcMillis={} callbacks={} results={} churnedPairs={} churnMs={} peakChurnMs={} pending={} pendingIndex={} emitters={} receivers={} subscriptions={}", phase, measuredTicks, used, committed, collections, collectionMillis, threadedCallbacks, threadedResults, churnedPairs, churnNanos * 1.0e-6, peakChurnNanos * 1.0e-6, engine.pendingReceptionBatchCount(), engine.pendingReceiverWorldPositionRefreshCount(), engine.emitterCount(), engine.receiverCount(), engine.subscribedReceiverCount());
            var pipeline = FrequencyEngineDiagnostics.receptionPipelineState(engine);
            if (lastSamplePipeline != null && measuredTicks > 0 && phase.equals("measure")) {
                LOGGER.info("[FreqStress] SUSTAINED_PIPELINE tick={} layout={} {}", measuredTicks, ((measuredTicks - 1) / SAMPLE_TICKS & 1) == 0 ? "equivalent" : "distinct", pipeline.summarySince(lastSamplePipeline));
            }
            lastSamplePipeline = pipeline;
            LOGGER.info("[FreqStress] JOINT_PATH_CACHE phase={} {}", phase, FrequencyEngineDiagnostics.jointPathCacheSummary(engine));
            LOGGER.info("[FreqStress] WORLD_PATH_CACHE phase={} {}", phase, FrequencyEngineDiagnostics.materialCacheSummary(engine));
            LOGGER.info("[FreqStress] REFLECTION_CACHE phase={} {}", phase, FrequencyEngineDiagnostics.reflectionCacheSummary(engine));
        }

        void movePairs() {
            if (stationary) return;
            double offset = ((warmupTicks + measuredTicks) & 1) == 0 ? 0.5 : -0.5;
            for (int j = 0; j < 128; j++) {
                int i = threaded ? movementCursor++ % targetCount : FIXED + (movementCursor++ % (COUNT - FIXED));
                Pair pair = pairs[i];
                pair.current = pair.home.add(0.0, threaded ? offset * 0.3 : offset, 0.0);
            }
            movedPairs += 128;
        }

        void runQueries(boolean measured) {
            long txStart = System.nanoTime();
            int errors = 0;
            for (int q = 0; q < QUERIES_PER_DIRECTION; q++) {
                int i = (int) (((long) (warmupTicks + measuredTicks) * 397L + q * 131L) % COUNT);
                receiverCounter.reset(rx[i]);
                engine.forEachSubscribedReceiverForEmitterInRange(tx[i], RANGE_METERS, receiverCounter);
                if (receiverCounter.matches != 1) errors++;
            }
            long txElapsed = System.nanoTime() - txStart;

            long rxStart = System.nanoTime();
            for (int q = 0; q < QUERIES_PER_DIRECTION; q++) {
                int i = (int) (((long) (warmupTicks + measuredTicks) * 397L + q * 131L) % COUNT);
                emitterCounter.reset(tx[i]);
                FrequencyEngineDiagnostics.receiveSynchronouslyInRange(engine, rx[i], RANGE_METERS, emitterCounter);
                if (emitterCounter.matches != 1) errors++;
            }
            long rxElapsed = System.nanoTime() - rxStart;

            if (measured) {
                misses += errors;
                totalTxQueries += QUERIES_PER_DIRECTION;
                totalRxQueries += QUERIES_PER_DIRECTION;
                txQueryNanos += txElapsed;
                rxQueryNanos += rxElapsed;
                maxQueryTickNanos = Math.max(maxQueryTickNanos, txElapsed + rxElapsed);
            }
            if (errors != 0 && !measured) {
                throw new IllegalStateException("Warmup receiver/emitter mismatch: " + errors);
            }
        }

        String statusLine() {
            int pending = state == State.DONE ? 0 : engine.pendingReceiverWorldPositionRefreshCount();
            if (threaded) {
                return String.format(Locale.ROOT, "[FreqStress] mode=%s phase=%s TX=%d RX=%d probes=%d pendingIndex=%d measured=%d/%d moved=%d cleanupRemaining=%d", sustained ? "sustained" : fairness ? "fairness" : "threaded", state, registered, registered, THREADED_PROBES, pending, measuredTicks, measureTarget, movedPairs, state == State.STOPPING ? closing + 1 : 0);
            }

            return String.format(Locale.ROOT, "[FreqStress] phase=%s TX=%d RX=%d fixed=%d moving=%d pending=%d measured=%d/%d misses=%d moved=%d cleanupRemaining=%d", state, registered, registered, Math.min(registered, FIXED), Math.max(0, registered - FIXED), pending, measuredTicks, MEASURE_TICKS, misses, movedPairs, state == State.STOPPING ? closing + 1 : 0);
        }

        String timingLine() {
            double txUs = totalTxQueries == 0 ? 0.0 : txQueryNanos / (1000.0 * totalTxQueries);
            double rxUs = totalRxQueries == 0 ? 0.0 : rxQueryNanos / (1000.0 * totalRxQueries);
            if (threaded) return String.format(Locale.ROOT, "[FreqStress] registration=%.2f ms indexingWait=%d ticks continuousReception=%d ticks", registrationNanos / 1_000_000.0, indexTicks, measureTarget);
            return String.format(Locale.ROOT, "[FreqStress] registration=%.2f ms indexingWait=%d ticks TX->RX=%.3f us/query RX->TX=%.3f us/query peakQueryBatch=%.3f ms totalQueries=%d", registrationNanos / 1_000_000.0, indexTicks, txUs, rxUs, maxQueryTickNanos / 1_000_000.0, totalTxQueries + totalRxQueries);
        }

        private FrequencySignal threadedSignal(int index, boolean alternate) {
            double frequency = (index & 7) == 0 ? THREADED_FREQUENCY + 20_000.0 : THREADED_FREQUENCY + (alternate ? 2_000.0 : 0.0);
            double bandwidth = narrowband ? 0.0 : (index & 7) == 0 ? 50_000.0 : (index & 3) == 0 ? 4_000.0 : 0.0;
            return new FrequencySignal(frequency, 1.0, 0.0, 299_792_458.0, bandwidth);
        }

        private final class Probe implements FrequencyReceptionBatchConsumer {
            final int index;
            Probe(int index) { this.index = index; }
            @Override public void accept(FrequencyReceptionBatch batch) {
                if (state != State.MEASURING && state != State.DRAINING) return;
                threadedCallbacks++;
                threadedProbeCallbacks[index]++;
                long now = level.getGameTime();
                long previous = threadedProbeLastTick[index];
                if (previous != 0L) {
                    long gap = Math.max(0L, now - previous);
                    threadedProbeGapTotal[index] += gap;
                    threadedProbeMaxGap[index] = Math.max(threadedProbeMaxGap[index], gap);
                    threadedProbeGapSamples[index]++;
                }
                threadedProbeLastTick[index] = now;
                threadedResults += batch.size();
                if (batch.size() == 0) threadedEmpty++;
                long age = Math.max(0L, level.getGameTime() - batch.capturedTick());
                threadedTotalAgeTicks += age;
                threadedMaxAgeTicks = Math.max(threadedMaxAgeTicks, age);
                if (age > 2L) threadedLateCallbacks++;
            }
        }

        void runThreaded(boolean measured) {
            long started = System.nanoTime();
            int tick = warmupTicks + measuredTicks;
            if (!fairness && (tick % 10) == 0) {
                for (int j = 0; j < 4; j++) {
                    int i = (tick * 17 + j * 89) % targetCount;
                    Tx emitter = tx[i];
                    emitter.signal = threadedSignal(i, ((tick / 10) & 1) != 0);
                    engine.updateEmitter(emitter);
                    tx[(i + 19) % targetCount].enabled = ((tick / 10) & 1) == 0;
                }
                for (int i = 0; i < THREADED_PROBES; i += 8) {
                    Rx receiver = rx[i];
                    receiver.frequency = THREADED_FREQUENCY + ((tick / 10) & 1) * 2_000.0;
                    engine.updateReceiverSubscription(receiver);
                }
            }
            int start = fairness ? (tick % THREADED_PROBES) : 0;
            for (int i = 0; i < THREADED_PROBES; i++) {
                int index = fairness ? ((start + i) % THREADED_PROBES) : i;
                engine.receiveInRange(rx[index], THREADED_RANGE, probes[index]);
            }
            long elapsed = System.nanoTime() - started;
            if (measured) {
                threadedSubmitted += THREADED_PROBES;
                threadedSubmitNanos += elapsed;
                threadedMaxSubmitNanos = Math.max(threadedMaxSubmitNanos, elapsed);
            }
        }

        void finish() {
            state = State.COMPLETE;
            LOGGER.info("{}", statusLine());
            LOGGER.info("{}", timingLine());
            if (threaded) {
                LOGGER.info("{}", threadedLine());
                LOGGER.info("{}", fairnessLine());
                LOGGER.info("{}", fairnessDetailLine());
                LOGGER.info("[FreqStress] WORKER_PIPELINE {}", FrequencyEngineDiagnostics.receptionPipelineState(engine).summarySince(initialPipeline));
                LOGGER.info("[FreqStress] JOINT_PATH_CACHE phase=end {}", FrequencyEngineDiagnostics.jointPathCacheSummary(engine));
                if (probeTracking != null) {
                    LOGGER.info("{}", probeLifecycleLine());
                    LOGGER.info("{}", probeInvalidationReasonsLine());
                }
            }
            if (probeTracking != null) FrequencyEngineDiagnostics.stopProbeTracking(engine, probeTracking);
            if (budgetWindow != null) {
                LOGGER.info("[FreqStress] RECEPTION_BUDGET {}", budgetWindow.summary());
                LOGGER.info("[FreqStress] RECEPTION_BUDGET_PEAK {}", budgetWindow.peakBreakdown());
                LOGGER.info("[FreqStress] RECEPTION_BUDGET_EXECUTION {}", budgetWindow.peakExecutionBreakdown());
                FrequencyEngineDiagnostics.stopBudgetTracking(engine, budgetWindow);
            }
            if (sustained) logSustainedSample("end");
            var player = level.getServer().getPlayerList().getPlayer(requester);
            if (player != null) {
                player.sendSystemMessage(Component.literal(sustained ? "[FreqStress] COMPLETE. Automatic cleanup started." : "[FreqStress] COMPLETE. /freqstress status for results; /freqstress stop to clean up."));
                player.sendSystemMessage(Component.literal(timingLine()));
                if (threaded) {
                    player.sendSystemMessage(Component.literal(threadedLine()));
                    player.sendSystemMessage(Component.literal(fairnessLine()));
                }
            }
            if (sustained) requestStop();
        }

        String threadedLine() {
            double averageAge = threadedCallbacks == 0 ? 0.0 : (double) threadedTotalAgeTicks / threadedCallbacks;
            double averageSubmitMs = measuredTicks == 0 ? 0.0 : threadedSubmitNanos * 1e-6 / measuredTicks;
            FrequencyEngineDiagnostics.ReceptionState now = FrequencyEngineDiagnostics.receptionState(engine);
            return String.format(Locale.ROOT, "[FreqStress] THREADED_CONTINUOUS submitted=%d callbacks=%d results=%d empty=%d avgAgeTicks=%.3f maxAgeTicks=%d over2Tick=%d avgSubmitMainMs=%.3f maxSubmitMainMs=%.3f pending=%d superseded=%d staleRetries=%d obsoleteRetriesAvoided=%d drainTicks=%d", threadedSubmitted, threadedCallbacks, threadedResults, threadedEmpty, averageAge, threadedMaxAgeTicks, threadedLateCallbacks, averageSubmitMs, threadedMaxSubmitNanos * 1e-6, now.pending(), now.superseded() - initialReception.superseded(), now.staleRetries() - initialReception.staleRetries(), now.obsoleteRetriesAvoided() - initialReception.obsoleteRetriesAvoided(), drainTicks);
        }

        String fairnessLine() {
            int min = Integer.MAX_VALUE;
            int max = 0;
            int zero = 0;
            for (int callbacks : threadedProbeCallbacks) {
                min = Math.min(min, callbacks);
                max = Math.max(max, callbacks);
                if (callbacks == 0) zero++;
            }
            long maxGap = 0;
            long totalGap = 0;
            int gapSamples = 0;
            for (int i = 0; i < THREADED_PROBES; i++) {
                maxGap = Math.max(maxGap, threadedProbeMaxGap[i]);
                totalGap += threadedProbeGapTotal[i];
                gapSamples += threadedProbeGapSamples[i];
            }
            return String.format(Locale.ROOT, "[FreqStress] THREADED_FAIRNESS mode=%s probes=%d minCallbacks=%d maxCallbacks=%d avgCallbacks=%.2f zeroCallbackProbes=%d avgCallbackGapTicks=%.3f maxCallbackGapTicks=%d", fairness ? "equal" : "mixed", THREADED_PROBES, min, max, (double) threadedCallbacks / THREADED_PROBES, zero, gapSamples == 0 ? 0.0 : (double) totalGap / gapSamples, maxGap);
        }

        String fairnessDetailLine() {
            StringBuilder out = new StringBuilder("[FreqStress] FAIRNESS_PER_PROBE callbacks=");
            for (int i = 0; i < THREADED_PROBES; i++) {
                if (i != 0) out.append(',');
                out.append(threadedProbeCallbacks[i]);
            }
            out.append(" maxGapTicks=");
            for (int i = 0; i < THREADED_PROBES; i++) {
                if (i != 0) out.append(',');
                out.append(threadedProbeMaxGap[i]);
            }
            return out.toString();
        }

        String probeLifecycleLine() {
            if (probeTracking == null) return "[FreqStress] PROBE_LIFECYCLE inactive";
            long[] prepared = probeTracking.preparedCounts();
            long[] delivered = probeTracking.deliveredCounts();
            long[] invalidated = probeTracking.invalidatedCounts();
            long[] avoided = probeTracking.avoidedCounts();
            long[] retried = probeTracking.retriedCounts();
            StringBuilder out = new StringBuilder("[FreqStress] PROBE_LIFECYCLE prepared=");
            appendCounts(out, prepared);
            out.append(" delivered=");
            appendCounts(out, delivered);
            out.append(" invalidated=");
            appendCounts(out, invalidated);
            out.append(" avoided=");
            appendCounts(out, avoided);
            out.append(" retried=");
            appendCounts(out, retried);
            return out.toString();
        }

        String probeInvalidationReasonsLine() {
            if (probeTracking == null) return "[FreqStress] PROBE_INVALIDATION_REASONS inactive";
            StringBuilder out = new StringBuilder("[FreqStress] PROBE_INVALIDATION_REASONS");
            for (FrequencyEngineDiagnostics.ProbeTracking.InvalidationReason reason : FrequencyEngineDiagnostics.ProbeTracking.InvalidationReason.values()) {
                out.append(' ').append(reason.name().toLowerCase(Locale.ROOT)).append('=');
                appendCounts(out, probeTracking.reasonCounts(reason));
            }
            return out.toString();
        }

        private static void appendCounts(StringBuilder out, long[] counts) {
            for (int i = 0; i < counts.length; i++) {
                if (i != 0) out.append(',');
                out.append(counts[i]);
            }
        }

        void requestStop() {
            if (state == State.STOPPING || state == State.CLEANUP_DRAIN || state == State.DONE) return;
            if (probeTracking != null) FrequencyEngineDiagnostics.stopProbeTracking(engine, probeTracking);
            if (budgetWindow != null) FrequencyEngineDiagnostics.stopBudgetTracking(engine, budgetWindow);
            closing = registered - 1;
            state = State.STOPPING;
        }

        void closeBatch() {
            for (int n = 0; n < STOP_PER_TICK && closing >= 0; n++, closing--) {
                closeIndex(closing);
            }
            if (closing < 0) state = sustained ? State.CLEANUP_DRAIN : State.DONE;
        }

        void closeAll() {
            if (probeTracking != null) FrequencyEngineDiagnostics.stopProbeTracking(engine, probeTracking);
            if (budgetWindow != null) FrequencyEngineDiagnostics.stopBudgetTracking(engine, budgetWindow);
            for (int i = registered - 1; i >= 0; i--) closeIndex(i);
            state = State.DONE;
        }

        void closeIndex(int i) {
            if (subscriptions[i] != null) {
                subscriptions[i].close();
                subscriptions[i] = null;
            }
            if (rxRegistrations[i] != null) {
                rxRegistrations[i].close();
                rxRegistrations[i] = null;
            }
            if (txRegistrations[i] != null) {
                txRegistrations[i].close();
                txRegistrations[i] = null;
            }
            rx[i] = null;
            tx[i] = null;
            pairs[i] = null;
        }
    }
}