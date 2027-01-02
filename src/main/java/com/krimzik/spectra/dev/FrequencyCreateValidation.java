package com.krimzik.spectra.dev;

import com.krimzik.spectra.api.FrequencyApi;
import com.krimzik.spectra.api.FrequencyEngine;
import com.krimzik.spectra.api.FrequencyEngineDiagnostics;
import com.krimzik.spectra.api.ReceptionPairDiagnostics;
import com.krimzik.spectra.api.TRx.FrequencyEmitter;
import com.krimzik.spectra.api.TRx.FrequencyEndpoint;
import com.krimzik.spectra.api.TRx.FrequencyReceiver;
import com.krimzik.spectra.api.TRx.MountedFrequencyEndpoint;
import com.krimzik.spectra.api.material.FrequencyMaterialAttenuation;
import com.krimzik.spectra.api.material.FrequencyMaterialConfig;
import com.krimzik.spectra.compat.create.CreateValidationPosition;
import com.krimzik.spectra.dev.FrequencySignalVisualization.ViewWatch;
import com.krimzik.spectra.dev.FrequencySignalVisualization.WatchedTrace;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import dev.ryanhcode.sable.companion.SableCompanion;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.Vec3;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.event.RegisterCommandsEvent;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

final class FrequencyCreateValidation {
    private static final int DEFAULT_TICKS = 600;
    private static final int MAX_ENDPOINTS = 64;
    private static final Map<UUID, Recording> RECORDINGS = new HashMap<>();

    private FrequencyCreateValidation() {}

    static void commands(RegisterCommandsEvent event, Map<UUID, ViewWatch> views) {
        event.getDispatcher().register(Commands.literal("spectra_validate_create")
                .requires(source -> source.hasPermission(2))
                .executes(context -> start(context.getSource().getPlayerOrException(), views, DEFAULT_TICKS))
                .then(Commands.argument("ticks", IntegerArgumentType.integer(20, 2400)).executes(context -> start(context.getSource().getPlayerOrException(), views, IntegerArgumentType.getInteger(context, "ticks"))))
                .then(Commands.literal("stop").executes(context -> stop(context.getSource().getPlayerOrException()))));
    }

    private static int start(ServerPlayer player, Map<UUID, ViewWatch> views, int ticks) {
        UUID id = player.getUUID();
        if (!ModList.get().isLoaded("create")) {
            message(player, "Create is not loaded.");
            return 0;
        }
        if (RECORDINGS.containsKey(id)) {
            message(player, "Recording already active. Use /spectra_validate_create stop.");
            return 0;
        }
        var view = views.get(id);
        if (view == null || view.range || view.level != player.serverLevel() || view.receiver() == null || view.endpointId == null) {
            message(player, "Select a receiver with /spectra_signals on and wait for readings first.");
            return 0;
        }

        Path folder = player.getServer().getWorldPath(LevelResource.ROOT).resolve("spectra").resolve("create_validation");
        Path path = folder.resolve("create_" + id + "_" + System.currentTimeMillis() + ".tsv");
        try {
            Files.createDirectories(folder);
            var recording = new Recording(view, path, ticks, Files.newBufferedWriter(path, StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE));
            RECORDINGS.put(id, recording);
            recording.row("META", "version=4", "receiver=" + view.endpointId, "ticks=" + ticks, "range=" + FrequencySignalVisualization.RANGE, "materials=" + FrequencyMaterialAttenuation.enabled(), "reflection=" + FrequencyMaterialConfig.reflectionEnabled(), "refraction=" + FrequencyMaterialConfig.refractionEnabled(), "diffraction=" + FrequencyMaterialConfig.diffractionEnabled(), "maxPaths=" + FrequencyMaterialConfig.maxPropagationPaths(), "maxBounces=" + FrequencyMaterialConfig.maxReflectionBounces(), "maxEdges=" + FrequencyMaterialConfig.maxDiffractionEdges());
            recording.beginProbe(view.receiver());
            recording.monitor.start();
            message(player, "Recording " + ticks + " server ticks. Keep the selected receiver and transmitters in range; move, stop or reverse your Create contraptions. Output: " + path.toAbsolutePath());
            return 1;
        } catch (IOException | RuntimeException exception) {
            close(id, "start-error");
            message(player, "Unable to start recording: " + exception.getMessage());
            return 0;
        }
    }

    private static int stop(ServerPlayer player) {
        if (!RECORDINGS.containsKey(player.getUUID())) {
            message(player, "No recording is active.");
            return 0;
        }

        close(player.getUUID(), "stopped");
        return 1;
    }

    static void logout(UUID id) {
        close(id, "logout");
    }

    static void unload(ServerLevel level) {
        for (var entry : Map.copyOf(RECORDINGS).entrySet()) if (entry.getValue().level == level) close(entry.getKey(), "level-unload");
    }

    static void event(ViewWatch view, String event) {
        event(view, event, -1L);
    }

    static void event(ViewWatch view, String event, long capturedTick) {
        if (RECORDINGS.isEmpty()) return;
        var recording = RECORDINGS.get(view.player.getUUID());
        if (recording == null || recording.view != view) return;

        try {
            long tick = view.level.getGameTime();
            if ("publish".equals(event)) {
                recording.publications++;
                recording.maxPublicationGap = Math.max(recording.maxPublicationGap, tick - recording.lastPublication);
                recording.lastPublication = tick;
                recording.lastCapture = capturedTick;
                recording.maxDeliveryAge = Math.max(recording.maxDeliveryAge, tick - capturedTick);
            }
            if ("submit".equals(event)) {
                recording.submissions++;
                recording.lastSubmission = tick;
            }
            if ("unavailable-retry".equals(event)) recording.retries++;
            if ("unavailable-terminal".equals(event)) recording.terminal++;
            if (event.startsWith("watchdog")) recording.watchdogs++;
            recording.row("EVENT", tick, event, "generation=" + view.pathGeneration, "revision=" + view.revision, "traces=" + view.completedPaths.size(), "matching=" + view.matchingPaths, "capturedTick=" + capturedTick, "deliveryAge=" + (capturedTick < 0L ? -1L : tick - capturedTick));
            recording.bindProbe(view.receiver(), tick);
            recording.sampleProbe(tick, event);
        } catch (IOException | RuntimeException exception) {
            try {
                recording.row("ERROR", view.level.getGameTime(), exception.toString());
            } catch (IOException ignored) {}
            close(view.player.getUUID(), "recording-error");
        }
    }

    static void blockChanged(ServerLevel level, BlockPos pos, Vec3 world) {
        if (RECORDINGS.isEmpty()) return;
        for (var entry : Map.copyOf(RECORDINGS).entrySet()) {
            var recording = entry.getValue();
            if (recording.level != level || recording.view.lastPosition == null || recording.view.lastPosition.distanceToSqr(world) > 288.0 * 288.0) continue;
            try {
                recording.row("BLOCK", level.getGameTime(), pos.toShortString(), vector(world));
            } catch (IOException exception) {
                close(entry.getKey(), "write-error");
            }
        }
    }

    static void tick(ServerLevel level, Map<UUID, ViewWatch> views) {
        if (RECORDINGS.isEmpty()) return;
        for (var entry : Map.copyOf(RECORDINGS).entrySet()) {
            var recording = entry.getValue();
            if (recording.level != level) continue;
            try {
                recording.sample(views.get(entry.getKey()));
                if (recording.samples >= recording.ticks) close(entry.getKey(), "complete");
            } catch (IOException | RuntimeException exception) {
                try {
                    recording.row("ERROR", level.getGameTime(), exception.toString());
                } catch (IOException ignored) {}
                close(entry.getKey(), "recording-error");
            }
        }
    }

    private static void close(UUID id, String reason) {
        var recording = RECORDINGS.remove(id);
        if (recording == null) return;

        recording.monitor.interrupt();
        try (var writer = recording.writer) {
            recording.drainStalls();
            recording.writeProbe(recording.level.getGameTime(), "end");
            if (recording.pipelineStart != null && recording.pipelineLast != null) recording.row("PIPELINE_SUMMARY", "scope=engine", recording.pipelineLast.summarySince(recording.pipelineStart));
            recording.row("SUMMARY", "reason=" + reason, "samples=" + recording.samples, "submissions=" + recording.submissions, "publications=" + recording.publications, "retries=" + recording.retries, "terminal=" + recording.terminal, "watchdogs=" + recording.watchdogs, "maxPublicationGapTicks=" + recording.maxPublicationGap, "maxPublicationAgeTicks=" + recording.maxPublicationAge, "maxDeliveryAgeTicks=" + recording.maxDeliveryAge, "maxPendingAgeTicks=" + recording.maxPendingAge, "missingViewTicks=" + recording.missingView, "noTraceTicks=" + recording.noTrace, "createEndpointSamples=" + recording.createSamples, "movingCreateSamples=" + recording.movingCreateSamples, "unknownCaptureSamples=" + recording.unknownCaptures, "pathCountMismatchSamples=" + recording.pathMismatches, "maxCreatePositionErrorMeters=" + recording.maxCreateError, "truncatedTicks=" + recording.truncated);
            message(recording.view.player, "Recording " + reason + ": " + recording.samples + " ticks, " + recording.publications + " raw publications, max publication age " + recording.maxPublicationAge + " ticks. Send " + recording.path.toAbsolutePath());
        } catch (IOException exception) {
            message(recording.view.player, "Unable to finish recording: " + exception.getMessage());
        } finally {
            recording.stopProbe();
        }
    }

    private static void message(ServerPlayer player, String message) {
        player.sendSystemMessage(Component.literal("[Spectra Create] " + message));
    }

    private static String vector(Vec3 value) {
        return value == null ? "-" : value.x + "," + value.y + "," + value.z;
    }

    private static Vec3 position(FrequencyEndpoint endpoint, ServerLevel level) {
        var motion = endpoint.motionSnapshot(level);
        return new Vec3(motion.x(), motion.y(), motion.z());
    }

    private static String type(FrequencyEndpoint endpoint, ServerLevel level, Vec3 reference) {
        if (reference != null) return "CREATE";
        if (endpoint instanceof MountedFrequencyEndpoint) return "MOUNTED";
        return SableCompanion.INSTANCE.getContaining(level, endpoint.position()) == null ? "WORLD" : "SABLE";
    }

    private static final class Recording {
        final java.util.List<java.lang.management.GarbageCollectorMXBean> collectors = java.lang.management.ManagementFactory.getGarbageCollectorMXBeans();
        volatile long lastSampleNanos = System.nanoTime();
        volatile long observedTick;
        final Thread serverThread = Thread.currentThread();
        final Thread monitor = Thread.ofPlatform().daemon().name("Spectra validation sampler").unstarted(this::monitorStalls);
        final java.util.concurrent.ArrayBlockingQueue<Stall> stalls = new java.util.concurrent.ArrayBlockingQueue<>(32);

        private record Stall(long tick, long interval, String subject, String state, String stack) {}

        void monitorStalls() {
            long previous = System.nanoTime();
            try {
                while (!Thread.currentThread().isInterrupted()) {
                    Thread.sleep(40L);
                    long now = System.nanoTime(), gap = now - previous;
                    previous = now;
                    long tick = observedTick, interval = now - lastSampleNanos;
                    if (gap >= 100000000L) stalls.offer(new Stall(tick, gap, "sampler", "DELAYED", "-"));
                    if (interval >= 100000000L) inspect(serverThread, tick, interval, "server");
                    var diagnostics = pairDiagnostics;
                    if (diagnostics != null) diagnostics.sampleWorkers(now, (worker, context) -> inspect(worker, tick, interval, context));
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        }

        void inspect(Thread thread, long tick, long interval, String subject) {
            if (stalls.remainingCapacity() == 0) return;
            var info = java.lang.management.ManagementFactory.getThreadMXBean().getThreadInfo(thread.threadId(), 12);
            if (info == null) return;
            var stack = new StringBuilder();
            for (var frame : info.getStackTrace()) {
                if (!stack.isEmpty()) stack.append(" > ");
                stack.append(frame.getClassName()).append('.').append(frame.getMethodName()).append(':').append(frame.getLineNumber());
            }
            stalls.offer(new Stall(tick, interval, subject, info.getThreadState() + ",lock=" + info.getLockName() + ",owner=" + info.getLockOwnerId(), stack.toString()));
        }

        void drainStalls() throws IOException {
            for (Stall stall; (stall = stalls.poll()) != null;) row("STALL", stall.tick(), "intervalNanos=" + stall.interval(), "subject=" + stall.subject(), "state=" + stall.state(), "stack=" + stall.stack());
        }
        final ViewWatch view;
        final ServerLevel level;
        final Path path;
        final int ticks;
        final BufferedWriter writer;
        FrequencyEngine engine;
        FrequencyReceiver probeReceiver;
        FrequencyEngineDiagnostics.ProbeTracking probe;
        volatile ReceptionPairDiagnostics pairDiagnostics;
        FrequencyEngineDiagnostics.PipelineState pipelineStart, pipelineLast;
        int probeEpoch;
        int samples, submissions, publications, retries, terminal, watchdogs, missingView, noTrace, createSamples, movingCreateSamples, unknownCaptures, pathMismatches, truncated;
        long lastPublication, lastSubmission, lastCapture = -1L, maxPublicationGap, maxPublicationAge, maxDeliveryAge, maxPendingAge;
        double maxCreateError;

        Recording(ViewWatch view, Path path, int ticks, BufferedWriter writer) {
            this.view = view;
            this.level = view.level;
            this.path = path;
            this.ticks = ticks;
            this.writer = writer;
            lastPublication = level.getGameTime();
            lastSubmission = view.pathRequestPending ? view.lastQuery : lastPublication;
        }

        void beginProbe(FrequencyReceiver receiver) throws IOException {
            engine = FrequencyApi.get(level);
            pipelineStart = pipelineLast = FrequencyEngineDiagnostics.receptionPipelineState(engine);
            bindProbe(receiver, level.getGameTime());
        }

        void bindProbe(FrequencyReceiver receiver, long tick) throws IOException {
            if (receiver == probeReceiver && (receiver == null || probe != null)) return;
            writeProbe(tick, "transition");
            stopProbe();
            if (receiver == null) return;
            probe = FrequencyEngineDiagnostics.startProbeTracking(engine, new FrequencyReceiver[]{receiver});
            pairDiagnostics = probe.enablePairDiagnostics();
            probeReceiver = receiver;
            probeEpoch++;
            row("PROBE_BIND", tick, "epoch=" + probeEpoch, "receiver=" + view.endpointId);
        }

        void stopProbe() {
            if (probe != null) FrequencyEngineDiagnostics.stopProbeTracking(engine, probe);
            probe = null;
            pairDiagnostics = null;
            probeReceiver = null;
        }

        void writeProbe(long tick, String event) throws IOException {
            if (probe == null) return;
            if (pairDiagnostics != null) {
                ReceptionPairDiagnostics.Sample pair;
                while ((pair = pairDiagnostics.poll()) != null) {
                    var stages = ReceptionPairDiagnostics.Stage.values();
                    var diffractionStages = ReceptionPairDiagnostics.DiffractionStage.values();
                    var fields = new Object[39 + stages.length + diffractionStages.length * 7];
                    fields[0] = "PAIR_TIMING";
                    fields[1] = tick;
                    fields[2] = "epoch=" + probeEpoch;
                    fields[3] = "capturedTick=" + pair.capturedTick();
                    fields[4] = "pair=" + pair.pair();
                    fields[5] = "tasks=" + pair.tasks();
                    fields[6] = "tx=" + FrequencyDevIdentity.id(pair.emitter());
                    fields[7] = "source=" + vector(pair.source());
                    fields[8] = "receiver=" + vector(pair.receiver());
                    fields[9] = "distance=" + pair.source().distanceTo(pair.receiver());
                    fields[10] = "frequency=" + pair.frequency();
                    fields[11] = "bandwidth=" + pair.bandwidth();
                    fields[12] = "surfaces=" + pair.surfaces();
                    fields[13] = "planes=" + pair.planes();
                    fields[14] = "worldEdges=" + pair.worldEdges();
                    fields[15] = "visitedLocalEdges=" + pair.localEdges();
                    fields[16] = "frames=" + pair.frames();
                    fields[17] = "obstruction=" + pair.obstruction();
                    fields[18] = "jointFallback=" + pair.jointFallback();
                    fields[19] = "rawSnapshot=" + pair.completed();
                    fields[20] = "totalNanos=" + pair.totalNanos();
                    fields[21] = "cpuNanos=" + pair.cpuNanos();
                    fields[22] = "dropped=" + pairDiagnostics.dropped();
                    for (int i = 0; i < stages.length; i++) fields[23 + i] = stages[i].name() + "Nanos=" + pair.nanos(stages[i]);
                    int index = 23 + stages.length;
                    fields[index++] = "diffractionCacheReplays=" + pair.diffractionCacheReplays();
                    fields[index++] = "selectedDiffractionPaths=" + pair.selectedDiffractionPaths();
                    fields[index++] = "reflectedPartitions=" + pair.reflectedPartitions();
                    fields[index++] = "reflectedHelpers=" + pair.reflectedHelpers();
                    fields[index++] = "reflectedHelperNanos=" + pair.reflectedHelperNanos();
                    fields[index++] = "reflectedHelperCpuNanos=" + pair.reflectedHelperCpuNanos();
                    fields[index++] = "coupledPartitions=" + pair.coupledPartitions();
                    fields[index++] = "coupledHelpers=" + pair.coupledHelpers();
                    fields[index++] = "coupledHelperNanos=" + pair.coupledHelperNanos();
                    fields[index++] = "coupledHelperCpuNanos=" + pair.coupledHelperCpuNanos();
                    fields[index++] = "coupledOverflowPartitions=" + pair.coupledOverflowPartitions();
                    fields[index++] = "worldOrigin=" + pair.worldOrigin();
                    fields[index++] = "worldInterfaces=" + pair.worldInterfaces();
                    fields[index++] = "worldSurfaces=" + pair.worldSurfaces();
                    fields[index++] = "worldCells=" + pair.worldCells();
                    fields[index++] = "reusedMaterials=" + pair.reusedMaterials();
                    for (var stage : diffractionStages) {
                        var counts = pair.diffraction(stage);
                        String prefix = stage.name();
                        fields[index++] = prefix + "Candidates=" + counts.candidates();
                        fields[index++] = prefix + "Supported=" + counts.supported();
                        fields[index++] = prefix + "Validated=" + counts.validated();
                        fields[index++] = prefix + "Offered=" + counts.offered();
                        fields[index++] = prefix + "MotionRejected=" + counts.motionRejected();
                        fields[index++] = prefix + "AmplitudeRejected=" + counts.amplitudeRejected();
                        fields[index++] = prefix + "MaterialRejected=" + counts.materialRejected();
                    }
                    row(fields);
                }
            }
            var reasons = FrequencyEngineDiagnostics.ProbeTracking.InvalidationReason.values();
            var fields = new Object[9 + reasons.length];
            fields[0] = "PROBE";
            fields[1] = tick;
            fields[2] = event;
            fields[3] = "epoch=" + probeEpoch;
            fields[4] = "prepared=" + probe.preparedCounts()[0];
            fields[5] = "delivered=" + probe.deliveredCounts()[0];
            fields[6] = "invalidated=" + probe.invalidatedCounts()[0];
            fields[7] = "retried=" + probe.retriedCounts()[0];
            fields[8] = "avoided=" + probe.avoidedCounts()[0];
            for (int i = 0; i < reasons.length; i++) fields[9 + i] = reasons[i].name() + "=" + probe.reasonCounts(reasons[i])[0];
            row(fields);
        }

        void sampleProbe(long tick, String event) throws IOException {
            writeProbe(tick, event);
            var next = FrequencyEngineDiagnostics.receptionPipelineState(engine);
            if (next.equals(pipelineLast)) return;
            var before = pipelineStart;
            pipelineLast = next;
            row("PIPELINE", tick, event, "scope=engine", "batches=" + (next.batches() - before.batches()), "pairs=" + (next.pairs() - before.pairs()), "receivers=" + (next.receivers() - before.receivers()), "prepareNanos=" + (next.preparationNanos() - before.preparationNanos()), "queueNanos=" + (next.queueNanos() - before.queueNanos()), "computeNanos=" + (next.computeNanos() - before.computeNanos()), "readyNanos=" + (next.readyNanos() - before.readyNanos()), "workerNanos=" + (next.workerNanos() - before.workerNanos()), "mainNanos=" + (next.mainNanos() - before.mainNanos()), "budgetDeferrals=" + (next.budgetDeferrals() - before.budgetDeferrals()), "expiredBatches=" + (next.expiredBatches() - before.expiredBatches()), "skippedPairs=" + (next.skippedPairs() - before.skippedPairs()), "exhaustedRequests=" + (next.exhaustedRequests() - before.exhaustedRequests()));
        }

        void sample(ViewWatch current) throws IOException {
            long tick = level.getGameTime();
            long now = System.nanoTime(), collections = 0L, collectionMillis = 0L;
            for (var collector : collectors) {
                collections += Math.max(0L, collector.getCollectionCount());
                collectionMillis += Math.max(0L, collector.getCollectionTime());
            }
            row("RUNTIME", tick, "tickIntervalNanos=" + (now - lastSampleNanos), "gcCount=" + collections, "gcMillis=" + collectionMillis);
            lastSampleNanos = now;
            observedTick = tick;
            drainStalls();
            samples++;
            long age = tick - lastPublication;
            maxPublicationAge = Math.max(maxPublicationAge, age);
            if (current != view) {
                bindProbe(null, tick);
                sampleProbe(tick, "missing-view");
                missingView++;
                row("TICK", tick, "view=missing-or-changed", "publicationAge=" + age);
                return;
            }

            var engine = FrequencyApi.get(level);
            long pendingAge = view.pathRequestPending ? tick - lastSubmission : 0;
            maxPendingAge = Math.max(maxPendingAge, pendingAge);
            var rx = view.receiver();
            bindProbe(rx, tick);
            sampleProbe(tick, "tick");
            var rxPosition = rx == null ? view.lastPosition : position(rx, level);
            row("TICK", tick, "view=active", "receiverLive=" + (rx != null), "generation=" + view.pathGeneration, "revision=" + view.revision, "publicationAge=" + age, "pending=" + view.pathRequestPending, "pendingAge=" + pendingAge, "dirty=" + view.dirty, "geometryDirty=" + view.geometryDirty, "reason=" + view.rebuildReason, "matching=" + view.matchingPaths, "traces=" + view.completedPaths.size(), "enginePending=" + engine.pendingReceptionBatchCount(), "structureRevision=" + engine.structureProviders().captureRevision(), "capturedTick=" + lastCapture, "captureAge=" + (lastCapture < 0L ? -1L : tick - lastCapture), "capturedReceiver=" + vector(view.origin));
            if (view.completedPaths.isEmpty()) noTrace++;
            if (rx != null) endpoint(tick, "RX", view.endpointId, rx, rxPosition);

            var traces = new LinkedHashMap<UUID, WatchedTrace>();
            int unidentified = 0;
            for (var watched : view.completedPaths) {
                UUID id = FrequencyDevIdentity.id(watched.emitter());
                if (id == null || traces.putIfAbsent(id, watched) != null) unidentified++;
            }

            var live = new LinkedHashMap<UUID, FrequencyEmitter>();
            int[] duplicates = {0};
            if (rxPosition != null) engine.forEachVisualEndpoint(false, endpoint -> {
                if (!(endpoint instanceof FrequencyEmitter tx) || !FrequencyDevTransmitter.isDevEmitter(tx) || !tx.isEmitting()) return;
                UUID id = FrequencyDevIdentity.id(tx);
                if (id == null || !traces.containsKey(id) && position(tx, level).distanceToSqr(rxPosition) > (double) FrequencySignalVisualization.RANGE * FrequencySignalVisualization.RANGE) return;
                if (live.putIfAbsent(id, tx) != null) duplicates[0]++;
            });
            row("COUNTS", tick, "liveEmitters=" + live.size(), "traceIdentities=" + traces.size(), "unidentifiedOrDuplicateTraces=" + unidentified, "duplicateLiveIds=" + duplicates[0]);

            int count = 0;
            for (var entry : live.entrySet()) {
                if (count++ >= MAX_ENDPOINTS) break;
                UUID id = entry.getKey();
                var tx = entry.getValue();
                var txPosition = position(tx, level);
                endpoint(tick, "TX", id, tx, txPosition);
                trace(tick, id, traces.remove(id), txPosition, rxPosition, true);
            }
            for (var entry : traces.entrySet()) {
                if (live.containsKey(entry.getKey())) continue;
                if (count++ >= MAX_ENDPOINTS) break;
                trace(tick, entry.getKey(), entry.getValue(), null, rxPosition, false);
            }
            if (count > MAX_ENDPOINTS || live.size() > MAX_ENDPOINTS) {
                truncated++;
                row("LIMIT", tick, "endpointLimit=" + MAX_ENDPOINTS);
            }
        }

        void endpoint(long tick, String role, UUID id, FrequencyEndpoint endpoint, Vec3 world) throws IOException {
            var motion = endpoint.motionSnapshot(level);
            Vec3 reference = CreateValidationPosition.position(level, endpoint);
            double error = reference == null ? Double.NaN : reference.distanceTo(world);
            if (reference != null) {
                createSamples++;
                if (motion.vx() * motion.vx() + motion.vy() * motion.vy() + motion.vz() * motion.vz() > 1.0e-8) movingCreateSamples++;
                maxCreateError = Math.max(maxCreateError, error);
            }
            String owner = endpoint instanceof MountedFrequencyEndpoint mounted ? mounted.mountedState().owner().getUUID().toString() : "-";
            row("ENDPOINT", tick, role, id, "type=" + type(endpoint, level, reference), "owner=" + owner, "stored=" + vector(endpoint.position()), "world=" + vector(world), "nativeCreate=" + vector(reference), "positionError=" + error, "velocity=" + vector(new Vec3(motion.vx(), motion.vy(), motion.vz())));
        }

        void trace(long tick, UUID id, WatchedTrace watched, Vec3 liveTx, Vec3 liveRx, boolean registered) throws IOException {
            if (watched == null) {
                row("TRACE", tick, id, "registered=" + registered, "state=missing");
                return;
            }
            var trace = watched.trace();
            var path = trace.pathView();
            if (path == null) {
                row("TRACE", tick, id, "registered=" + registered, "state=no-raw-geometry", "status=" + trace.status());
                return;
            }

            if (!path.completeWithinSearch() || path.enginePaths() < 0 || path.capture().contains("unavailable")) unknownCaptures++;
            if (path.enginePaths() >= 0 && path.enginePaths() != path.paths().size()) pathMismatches++;
            int direct = 0, reflection = 0, refraction = 0, diffraction = 0;
            for (var arrival : path.paths()) {
                int interactions = arrival.interactions();
                if (interactions == 0) direct++;
                if ((interactions & FrequencyEngine.VisualPath.REFLECTION) != 0) reflection++;
                if ((interactions & FrequencyEngine.VisualPath.REFRACTION) != 0) refraction++;
                if ((interactions & FrequencyEngine.VisualPath.DIFFRACTION) != 0) diffraction++;
            }
            row("TRACE", tick, id, "registered=" + registered, "status=" + trace.status(), "refreshing=" + path.refreshing(), "complete=" + path.completeWithinSearch(), "capture=" + path.capture(), "amplitude=" + trace.amplitude(), "combined=" + path.combinedAmplitude(), "sourceAmplitude=" + trace.sourceAmplitude(), "frequency=" + trace.centerFrequencyHz(), "bandwidth=" + trace.bandwidthHz(), "sinr=" + trace.sinrDb(), "distance=" + trace.distanceMeters(), "distanceError=" + Math.abs(trace.distanceMeters() - path.transmitter().distanceTo(path.receiver())), "capturedTX=" + vector(path.transmitter()), "capturedRX=" + vector(path.receiver()), "txDrift=" + (liveTx == null ? Double.NaN : liveTx.distanceTo(path.transmitter())), "rxDrift=" + (liveRx == null ? Double.NaN : liveRx.distanceTo(path.receiver())), "enginePaths=" + path.enginePaths(), "recordedPaths=" + path.paths().size(), "direct=" + direct, "reflection=" + reflection, "refraction=" + refraction, "diffraction=" + diffraction);
            int index = 0;
            for (var arrival : path.paths()) {
                var points = new StringBuilder();
                for (var point : arrival.points()) {
                    if (!points.isEmpty()) points.append(';');
                    points.append(vector(point));
                }
                row("PATH", tick, id, index++, "interactions=" + arrival.interactions(), "amplitude=" + arrival.amplitude(), "frequency=" + arrival.frequencyHz(), "delay=" + arrival.delaySeconds(), "phase=" + arrival.phaseRadians(), "points=" + points);
            }
        }

        void row(Object... values) throws IOException {
            for (int i = 0; i < values.length; i++) {
                if (i != 0) writer.write('\t');
                writer.write(String.valueOf(values[i]).replace('\t', ' ').replace('\r', ' ').replace('\n', ' '));
            }
            writer.newLine();
        }
    }
}
