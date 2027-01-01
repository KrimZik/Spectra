package com.krimzik.spectra.api.material;

import com.krimzik.spectra.math.WavePathGeometry.Point;
import com.krimzik.spectra.math.WaveLosslessRegion;
import com.krimzik.spectra.math.WavePathSolver;
import com.krimzik.spectra.api.WaveMultipathDiagnostic;
import com.krimzik.spectra.api.FrequencySignal;
import com.krimzik.spectra.api.FrequencyApi;
import com.krimzik.spectra.api.motion.FrequencyMotionSnapshot;
import net.minecraft.commands.arguments.coordinates.Vec3Argument;
import net.minecraft.world.phys.Vec3;
import java.util.List;
import com.mojang.brigadier.arguments.BoolArgumentType;
import com.mojang.brigadier.arguments.DoubleArgumentType;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.logging.LogUtils;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.level.LevelEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import org.slf4j.Logger;

import java.lang.management.ManagementFactory;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Locale;
import java.util.Random;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;

public final class WaveReflectionDepthDiagnostic {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final AtomicBoolean RUNNING = new AtomicBoolean();
    private static final WaveMaterialGeometryCache GEOMETRY = new WaveMaterialGeometryCache();
    private static final double FREQUENCY = 915_000_000.0;
    private static final double SPEED = 299_792_458.0;
    private static final int ROUNDS = 3;
    private static SustainedDiffraction sustained;
    private static final int DEPTHS = WavePathSolver.MAX_REFLECTION_BOUNCES + 1;

    private WaveReflectionDepthDiagnostic() {}

    public static void install() {
        NeoForge.EVENT_BUS.addListener(WaveReflectionDepthDiagnostic::register);
        NeoForge.EVENT_BUS.addListener(WaveReflectionDepthDiagnostic::unload);
        NeoForge.EVENT_BUS.addListener(WaveReflectionDepthDiagnostic::stopped);
        NeoForge.EVENT_BUS.addListener(WaveReflectionDepthDiagnostic::sustainedTick);
    }

    private static void register(RegisterCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("spectra_profile_capture")
                .requires(source -> source.hasPermission(2))
                .then(Commands.argument("from", Vec3Argument.vec3())
                        .then(Commands.argument("to", Vec3Argument.vec3())
                                .executes(context -> freshCapture(context.getSource(), Vec3Argument.getVec3(context, "from"), Vec3Argument.getVec3(context, "to"))))));
        event.getDispatcher().register(Commands.literal("spectra_profile_diffraction")
                .requires(source -> source.hasPermission(2))
                .then(Commands.argument("tx", Vec3Argument.vec3())
                        .then(Commands.argument("rx", Vec3Argument.vec3())
                                .executes(context -> diffraction(context.getSource(), Vec3Argument.getVec3(context, "tx"), Vec3Argument.getVec3(context, "rx"), 32, 0.2, 8))
                                .then(Commands.argument("size", IntegerArgumentType.integer(1, 128))
                                        .executes(context -> diffraction(context.getSource(), Vec3Argument.getVec3(context, "tx"), Vec3Argument.getVec3(context, "rx"), IntegerArgumentType.getInteger(context, "size"), 0.2, 8))
                                        .then(Commands.argument("spread", DoubleArgumentType.doubleArg(0.0, 3.0))
                                                .executes(context -> diffraction(context.getSource(), Vec3Argument.getVec3(context, "tx"), Vec3Argument.getVec3(context, "rx"), IntegerArgumentType.getInteger(context, "size"), DoubleArgumentType.getDouble(context, "spread"), 8))
                                                .then(Commands.argument("maxPaths", IntegerArgumentType.integer(2, 8))
                                                        .executes(context -> diffraction(context.getSource(), Vec3Argument.getVec3(context, "tx"), Vec3Argument.getVec3(context, "rx"), IntegerArgumentType.getInteger(context, "size"), DoubleArgumentType.getDouble(context, "spread"), IntegerArgumentType.getInteger(context, "maxPaths")))
                                                        .then(Commands.argument("refraction", BoolArgumentType.bool())
                                                                .executes(context -> diffraction(context.getSource(), Vec3Argument.getVec3(context, "tx"), Vec3Argument.getVec3(context, "rx"), IntegerArgumentType.getInteger(context, "size"), DoubleArgumentType.getDouble(context, "spread"), IntegerArgumentType.getInteger(context, "maxPaths"), BoolArgumentType.getBool(context, "refraction"))))))))));
        event.getDispatcher().register(Commands.literal("spectra_profile_diffraction_sustained")
                .requires(source -> source.hasPermission(2))
                .then(Commands.literal("stop").executes(context -> stopSustained(context.getSource())))
                .then(Commands.argument("tx", Vec3Argument.vec3())
                        .then(Commands.argument("rx", Vec3Argument.vec3())
                                .then(Commands.argument("size", IntegerArgumentType.integer(1, 128))
                                        .then(Commands.argument("spread", DoubleArgumentType.doubleArg(0.0, 3.0))
                                                .then(Commands.argument("maxPaths", IntegerArgumentType.integer(2, 8))
                                                        .then(Commands.argument("refraction", BoolArgumentType.bool())
                                                                .then(Commands.argument("ticks", IntegerArgumentType.integer(20, 6000))
                                                                        .executes(context -> startSustained(context.getSource(), Vec3Argument.getVec3(context, "tx"), Vec3Argument.getVec3(context, "rx"), IntegerArgumentType.getInteger(context, "size"), DoubleArgumentType.getDouble(context, "spread"), IntegerArgumentType.getInteger(context, "maxPaths"), BoolArgumentType.getBool(context, "refraction"), IntegerArgumentType.getInteger(context, "ticks")))))))))));
        event.getDispatcher().register(Commands.literal("spectra_profile_reflections")
                .requires(source -> source.hasPermission(2))
                .executes(context -> run(context.getSource(), 128, 2.0, 8))
                .then(Commands.argument("size", IntegerArgumentType.integer(1, 1200))
                        .executes(context -> run(context.getSource(), IntegerArgumentType.getInteger(context, "size"), 2.0, 8))
                        .then(Commands.argument("spread", DoubleArgumentType.doubleArg(0.05, 3.0))
                                .executes(context -> run(context.getSource(), IntegerArgumentType.getInteger(context, "size"), DoubleArgumentType.getDouble(context, "spread"), 8))
                                .then(Commands.argument("maxPaths", IntegerArgumentType.integer(2, 8))
                                        .executes(context -> run(context.getSource(), IntegerArgumentType.getInteger(context, "size"), DoubleArgumentType.getDouble(context, "spread"), IntegerArgumentType.getInteger(context, "maxPaths")))))));
        event.getDispatcher().register(Commands.literal("spectra_profile_multipath")
                .requires(source -> source.hasPermission(2))
                .executes(context -> run(context.getSource(), 128, 2.0, 8, true))
                .then(Commands.argument("size", IntegerArgumentType.integer(1, 1200))
                        .executes(context -> run(context.getSource(), IntegerArgumentType.getInteger(context, "size"), 2.0, 8, true))
                        .then(Commands.argument("spread", DoubleArgumentType.doubleArg(0.05, 3.0))
                                .executes(context -> run(context.getSource(), IntegerArgumentType.getInteger(context, "size"), DoubleArgumentType.getDouble(context, "spread"), 8, true)))));
    }

    private static void unload(LevelEvent.Unload event) {
        if (event.getLevel() instanceof ServerLevel level) {
            if (sustained != null && sustained.level == level) sustained.requestStop(true);
            GEOMETRY.invalidate(level);
        }
    }

    private static void stopped(ServerStoppedEvent event) {
        if (sustained != null && sustained.level.getServer() == event.getServer()) {
            sustained.abort();
            sustained = null;
            RUNNING.set(false);
        }
        GEOMETRY.clear();
    }

    private static int run(CommandSourceStack source, int size, double spread, int maxPaths) {
        return run(source, size, spread, maxPaths, false);
    }

    private static int run(CommandSourceStack source, int size, double spread, int maxPaths, boolean matrix) {
        if (!RUNNING.compareAndSet(false, true)) {
            source.sendFailure(Component.literal("A reflection depth benchmark is already running."));
            return 0;
        }
        boolean started = false;
        try {
            var level = source.getLevel();
            if (!FrequencyMaterialAttenuation.enabled()) {
                source.sendFailure(Component.literal("Enable material attenuation before profiling reflections."));
                return 0;
            }

            var origin = source.getPosition();
            int x = (int) Math.floor(origin.x), y = (int) Math.floor(origin.y) - 1, z = (int) Math.floor(origin.z);
            int workers = Math.max(1, Math.min(size, FrequencyMaterialConfig.workerThreads()));
            long revision = FrequencyMaterialRules.revision();
            long begin = System.nanoTime();
            var access = GEOMETRY.acquire(level, x, y, z, FREQUENCY);
            long captureNanos = System.nanoTime() - begin;
            var tx = points(size, x + 0.5, origin.y + 0.5, z + 0.5, spread, 193L);
            var rx = points(size, x + 0.5, origin.y + 0.5, z + 0.5, spread, 397L);
            log("CAPTURE tx=%d rx=%d pairs=%d workers=%d maxPaths=%d spread=%.2f cache=%s captureMainMs=%.3f worldOnly=true delivery=depthOnly", size, size, (long) size * size, workers, maxPaths, spread, access.reason(), ms(captureNanos));
            Thread.ofPlatform().daemon().name("spectra-reflection-depth-benchmark").start(() -> {
                try {
                    var entry = access.entry();
                    long geometryStart = System.nanoTime();
                    var geometry = entry.prepare();
                    var surfaces = geometry.surfaces();
                    log("GEOMETRY planes=%d surfaces=%d interfaces=%d missingCells=%d geometryWorkerMs=%.3f", surfaces.planeCount(), surfaces.surfaceCount(), geometry.interfaces(), geometry.missingCells(), ms(System.nanoTime() - geometryStart));
                    if (geometry.missingCells() != 0 || surfaces.planeCount() == 0) {
                        LOGGER.warn("[SPECTRA-REFLECTION-DEPTH] INVALID scene has missing geometry or no reflecting planes; stand inside a loaded reflective room");
                        return;
                    }
                    if (surfaces.planeCount() > 16) LOGGER.warn("[SPECTRA-REFLECTION-DEPTH] Higher-order solver uses its existing bounded plane selection");
                    long proofStarted = System.nanoTime();
                    var region = FrequencyMaterialRules.hasFrequencyProfiles() ? null : entry.prove(tx, rx, true).proof().region();
                    log("LOSSLESS region=%s proofWorkerMs=%.3f", region, ms(System.nanoTime() - proofStarted));
                    if (matrix) {
                        matrix(entry.snapshot(), surfaces, tx, rx, workers, region);
                        WaveMultipathDiagnostic.run((int) Math.min(65536L, (long) tx.length * rx.length), line -> log("%s", line));
                    } else benchmark(entry.snapshot(), surfaces, tx, rx, workers, maxPaths, region);
                    level.getServer().execute(() -> {
                        boolean current = revision == FrequencyMaterialRules.revision() && GEOMETRY.current(entry);
                        log("VALIDATION status=%s", current ? "current" : "stale");
                    });
                } catch (Exception exception) {
                    LOGGER.error("[SPECTRA-REFLECTION-DEPTH] Benchmark failed", exception);
                } finally {
                    RUNNING.set(false);
                }
            });
            started = true;
            source.sendSuccess(() -> Component.literal("Reflection depth benchmark started. Results in latest.log."), false);
            return 1;
        } finally {
            if (!started) RUNNING.set(false);
        }
    }

    private enum DiffractionMode {
        BASELINE(true, false, false), SINGLE(false, true, false), DOUBLE(false, false, true), BASELINE_SINGLE(true, true, false), BASELINE_DOUBLE(true, false, true), BASELINE_BOTH(true, true, true), COUPLED(false, false, true, WaveDiffractionPairs.Model.COUPLED), BASELINE_BOTH_COUPLED(true, true, true, WaveDiffractionPairs.Model.COUPLED), PERPENDICULAR_GEOMETRY(false, false, true, WaveDiffractionPairs.Model.PERPENDICULAR), REFLECTED_DIFFRACTION(false, false, true, WaveDiffractionPairs.Model.REFLECTED), BASELINE_REFLECTED_DIFFRACTION(true, false, true, WaveDiffractionPairs.Model.REFLECTED), PRODUCTION(true, true, true, WaveDiffractionPairs.Model.PRODUCTION);

        final boolean seed, single, doubled;
        final WaveDiffractionPairs.Model model;

        DiffractionMode(boolean seed, boolean single, boolean doubled) {
            this(seed, single, doubled, WaveDiffractionPairs.Model.ISOLATED);
        }

        DiffractionMode(boolean seed, boolean single, boolean doubled, WaveDiffractionPairs.Model model) {
            this.seed = seed;
            this.single = single;
            this.doubled = doubled;
            this.model = model;
        }
    }

    private static int freshCapture(CommandSourceStack source, Vec3 from, Vec3 to) {
        if (!(from.distanceTo(to) <= 64.0)) {
            source.sendFailure(Component.literal("Capture corners must be within 64 blocks."));
            return 0;
        }
        if (!RUNNING.compareAndSet(false, true)) {
            source.sendFailure(Component.literal("A propagation benchmark is already running."));
            return 0;
        }
        try {
            var profile = FrequencyMaterialCaptureProfile.begin();
            long started = System.nanoTime();
            try (profile) {
                FrequencyMaterialWorldSnapshot.profileFreshCapture(source.getLevel(), from, to);
            }
            long elapsed = System.nanoTime() - started;
            diffractionLog("FRESH_CAPTURE from=%s to=%s captureMainMs=%.3f scope=world_material_snapshot_only %s", from, to, ms(elapsed), profile.summary());
            source.sendSuccess(() -> Component.literal(String.format(Locale.ROOT, "Fresh material capture: %.3f ms; details in latest.log.", ms(elapsed))), false);
            return 1;
        } finally {
            RUNNING.set(false);
        }
    }

    private static WaveReceptionReflection.Capture captureDiffraction(ServerLevel level, WaveMaterialGeometryCache.Bounds bounds) {
        var providers = FrequencyApi.get(level).structureProviders();
        return providers.hasStructures() ? providers.capture(GEOMETRY, bounds, WaveMaterialGeometryCache.DIAGNOSTIC_RESOLVER, null) : WaveReceptionReflection.captureWithMotion(level, GEOMETRY, bounds, WaveMaterialGeometryCache.DIAGNOSTIC_RESOLVER);
    }

    private static int diffraction(CommandSourceStack source, Vec3 from, Vec3 to, int size, double spread, int maxPaths) {
        return diffraction(source, from, to, size, spread, maxPaths, FrequencyMaterialConfig.refractionEnabled());
    }

    private static int diffraction(CommandSourceStack source, Vec3 from, Vec3 to, int size, double spread, int maxPaths, boolean refraction) {
        if (!RUNNING.compareAndSet(false, true)) {
            source.sendFailure(Component.literal("A propagation benchmark is already running."));
            return 0;
        }

        boolean started = false;
        try {
            var level = source.getLevel();
            if (!FrequencyMaterialAttenuation.enabled()) {
                source.sendFailure(Component.literal("Enable material attenuation before profiling diffraction."));
                return 0;
            }

            if (from.distanceTo(to) > 256.0 || from.equals(to)) {
                source.sendFailure(Component.literal("Choose distinct endpoints within 256 blocks."));
                return 0;
            }

            var tx = diffractionPoints(size, from, spread, 193L);
            var rx = diffractionPoints(size, to, spread, 397L);
            var emitters = List.of(tx);
            var inputs = new ArrayList<FrequencySableReceptionSnapshot.BatchInput>(size);
            for (var receiver : rx) inputs.add(new FrequencySableReceptionSnapshot.BatchInput(receiver, emitters, List.of()));
            var bounds = WaveReceptionReflection.bounds(level, inputs);
            if (bounds == null) {
                source.sendFailure(Component.literal("No complete loaded geometry coverage for these endpoints."));
                return 0;
            }

            int workers = Math.max(1, Math.min(size, FrequencyMaterialConfig.workerThreads()));
            int bounces = FrequencyMaterialConfig.maxReflectionBounces();
            long begin = System.nanoTime();
            WaveReceptionReflection.Capture capture;
            var captureProfile = FrequencyMaterialCaptureProfile.begin();
            try (captureProfile) {
                capture = captureDiffraction(level, bounds);
            }
            long captureNanos = System.nanoTime() - begin;
            if (capture == null) {
                source.sendFailure(Component.literal("Unable to capture diffraction geometry."));
                return 0;
            }

            diffractionLog("CAPTURE tx=%s rx=%s size=%d pairs=%d spread=%.3f workers=%d maxPaths=%d bounces=%d refraction=%s captureMainMs=%.3f bounds=%s frequencyHz=%.0f directReserved=true reflectionBaseline=true", from, to, size, (long) size * size, spread, workers, maxPaths, bounces, refraction, ms(captureNanos), bounds, FREQUENCY);
            diffractionLog("CAPTURE_PROFILE %s", captureProfile.summary());
            for (var shipMotion : capture.profileShipMotion()) diffractionLog("SHIP_CAPTURE %s", shipMotion);
            Thread.ofPlatform().daemon().name("spectra-diffraction-benchmark").start(() -> {
                try {
                    long geometryStart = System.nanoTime();
                    var geometry = capture.prepareDiffractionProfile();
                    if (geometry == null) {
                        diffractionLog("INVALID incomplete or unsupported captured geometry");
                        return;
                    }

                    diffractionLog("GEOMETRY worldEdges=%d shipEdges=%d ships=%d moving=%s prepareWorkerMs=%.3f doubleSupported=%s", geometry.worldEdges(), geometry.shipEdges(), geometry.ships(), geometry.moving(), ms(System.nanoTime() - geometryStart), true);
                    if (geometry.ships() != 0) diffractionLog("SCOPE isolated coupled modes use same-frame edges; PRODUCTION includes configured cross-frame and mixed reflection diffraction; isolated geometry and reflected diagnostic modes skipped for ships");
                    if (refraction) diffractionLog("JOINT_CACHE_BEFORE %s", GEOMETRY.jointPathSummary());
                    benchmarkDiffraction(capture, tx, rx, workers, maxPaths, refraction, geometry.ships() == 0);
                    if (refraction) diffractionLog("JOINT_CACHE_AFTER %s", GEOMETRY.jointPathSummary());
                    level.getServer().execute(() -> diffractionLog("VALIDATION materialSnapshot=%s stationaryDependencies=%s frozenMotion=%s", capture.current(GEOMETRY) ? "current" : "stale", capture.stationaryDependenciesCurrent(level), geometry.moving()));
                } catch (Exception exception) {
                    LOGGER.error("[SPECTRA-DIFFRACTION-INGAME] Benchmark failed", exception);
                } finally {
                    RUNNING.set(false);
                }
            });
            started = true;
            source.sendSuccess(() -> Component.literal("Diffraction comparison started. Results in latest.log."), false);
            return 1;
        } finally {
            if (!started) RUNNING.set(false);
        }
    }

    private static int startSustained(CommandSourceStack source, Vec3 from, Vec3 to, int size, double spread, int maxPaths, boolean refraction, int ticks) {
        if (!RUNNING.compareAndSet(false, true)) {
            source.sendFailure(Component.literal("A propagation benchmark is already running."));
            return 0;
        }

        boolean started = false;
        try {
            if (!FrequencyMaterialAttenuation.enabled() || from.distanceTo(to) > 256.0 || from.equals(to)) {
                source.sendFailure(Component.literal("Enable material attenuation and choose distinct endpoints within 256 blocks."));
                return 0;
            }

            var tx = diffractionPoints(size, from, spread, 193L);
            var rx = diffractionPoints(size, to, spread, 397L);
            var emitters = List.of(tx);
            var inputs = new ArrayList<FrequencySableReceptionSnapshot.BatchInput>(size);
            for (var receiver : rx) inputs.add(new FrequencySableReceptionSnapshot.BatchInput(receiver, emitters, List.of()));
            var level = source.getLevel();
            var bounds = WaveReceptionReflection.bounds(level, inputs);
            if (bounds == null) {
                source.sendFailure(Component.literal("No complete loaded geometry coverage for these endpoints."));
                return 0;
            }

            int workers = Math.max(1, Math.min(size, FrequencyMaterialConfig.workerThreads()));
            sustained = new SustainedDiffraction(level, bounds, tx, rx, workers, maxPaths, refraction, ticks);
            started = true;
            diffractionLog("SUSTAINED_JOINT_CACHE_BEFORE %s", GEOMETRY.jointPathSummary());
            diffractionLog("SUSTAINED_START ticks=%d pairs=%d workers=%d maxPaths=%d refraction=%s bounds=%s", ticks, (long) size * size, workers, maxPaths, refraction, bounds);
            source.sendSuccess(() -> Component.literal("Sustained diffraction started. Move the ship now. Results in latest.log."), false);
            return 1;
        } finally {
            if (!started) RUNNING.set(false);
        }
    }

    private static int stopSustained(CommandSourceStack source) {
        if (sustained == null) {
            source.sendFailure(Component.literal("No sustained diffraction benchmark is running."));
            return 0;
        }

        sustained.requestStop(false);
        source.sendSuccess(() -> Component.literal("Sustained diffraction stopping after the active sample."), false);
        return 1;
    }

    private static void sustainedTick(ServerTickEvent.Post event) {
        var session = sustained;
        if (session == null || session.level.getServer() != event.getServer()) return;
        try {
            if (!session.tick()) return;
        } catch (Exception exception) {
            LOGGER.error("[SPECTRA-DIFFRACTION-INGAME] Sustained benchmark failed", exception);
            session.abort();
        }
        sustained = null;
        RUNNING.set(false);
    }

    private record SustainedSample(WaveReceptionReflection.Capture capture, WaveReceptionReflection.Capture.DiffractionProfileGeometry geometry, DiffractionMode mode, DiffractionRound result, int tick, long captureNanos, long prepareNanos) {}

    private static final class SustainedStats {
        final long[] wall;
        int count;
        long incomplete, selected, shifted, rejected, allocated, pairs, captureNanos, prepareNanos, workerNanos, maxCaptureNanos, maxPrepareNanos;
        long fallbackPairs, over50, maxPipelineNanos, maxOutsideWorkerNanos;
        double maximumShift;
        boolean allocationSupported = true;

        SustainedStats(int ticks) {
            wall = new long[ticks];
        }

        void accept(SustainedSample sample) {
            var m = sample.result.metrics;
            long elapsed = sample.result.wallNanos;
            wall[count++] = elapsed;
            fallbackPairs += m.jointFallback;
            if (elapsed > 50_000_000L) over50++;
            maxPipelineNanos = Math.max(maxPipelineNanos, sample.captureNanos + sample.prepareNanos + elapsed);
            maxOutsideWorkerNanos = Math.max(maxOutsideWorkerNanos, Math.max(0L, elapsed - m.maxWorkerNanos));
            incomplete += m.incomplete;
            selected += m.selected;
            shifted += m.shiftedArrivals;
            rejected += m.motionRejected;
            pairs += m.pairs;
            captureNanos += sample.captureNanos;
            prepareNanos += sample.prepareNanos;
            maxCaptureNanos = Math.max(maxCaptureNanos, sample.captureNanos);
            maxPrepareNanos = Math.max(maxPrepareNanos, sample.prepareNanos);
            workerNanos += m.workerNanos;
            allocationSupported &= m.allocated >= 0;
            if (m.allocated >= 0) allocated += m.allocated;
            maximumShift = Math.max(maximumShift, m.maximumShiftHz);
        }

        void log(DiffractionMode mode, String state, String window) {
            if (count == 0) return;
            Arrays.sort(wall, 0, count);
            diffractionLog("SUSTAINED_SUMMARY mode=%s state=%s window=%s samples=%d pairs=%d incomplete=%d selected=%d shiftedArrivals=%d maximumShiftHz=%.9g motionRejected=%d medianWallMs=%.3f p95WallMs=%.3f maxWallMs=%.3f meanCaptureMs=%.3f maxCaptureMs=%.3f meanPrepareMs=%.3f maxPrepareMs=%.3f workerNsPerPair=%.3f allocatedBPerPair=%.3f fallbackPairs=%d over50=%d maxPipelineMs=%.3f maxOutsideWorkerMs=%.3f", mode, state, window, count, pairs, incomplete, selected, shifted, maximumShift, rejected, ms(wall[(count - 1) / 2]), ms(wall[(int) Math.ceil(count * 0.95) - 1]), ms(wall[count - 1]), ms(captureNanos) / count, ms(maxCaptureNanos), ms(prepareNanos) / count, ms(maxPrepareNanos), (double) workerNanos / pairs, allocationSupported ? (double) allocated / pairs : -1.0, fallbackPairs, over50, ms(maxPipelineNanos), ms(maxOutsideWorkerNanos));
        }
    }

    private static final class SustainedDiffraction {
        private static final DiffractionMode[] MODES = {DiffractionMode.BASELINE, DiffractionMode.SINGLE, DiffractionMode.COUPLED, DiffractionMode.PRODUCTION};
        final ServerLevel level;
        final WaveMaterialGeometryCache.Bounds bounds;
        final Vec3[] tx, rx;
        final FrequencyMotionSnapshot[] txMotion, rxMotion;
        final FrequencySignal signal = new FrequencySignal(FREQUENCY, 1.0, 0.0, SPEED);
        final DiffractionMetrics[] work;
        final int maxPaths, ticks;
        final boolean refraction;
        final double speed;
        final com.sun.management.ThreadMXBean memory = memoryBean();
        final ExecutorService pool, coordinator;
        final SustainedStats[][] stats = new SustainedStats[MODES.length][3];
        final SustainedStats[][] lateStats = new SustainedStats[MODES.length][3];
        final SustainedStats[][] lateMovingByFallback = new SustainedStats[MODES.length][2];
        Future<SustainedSample> pending;
        Future<?> jointReplay;
        SustainedSample worstJointSample;
        int elapsed, submitted, completed, busyTicks, invalidCaptures, invalidGeometry, staleMaterials, movingCaptures, stationaryCaptures, noShipCaptures;
        boolean stopping, unloaded;
        int previousState = -1;

        SustainedDiffraction(ServerLevel level, WaveMaterialGeometryCache.Bounds bounds, Vec3[] tx, Vec3[] rx, int workers, int maxPaths, boolean refraction, int ticks) {
            this.level = level;
            this.bounds = bounds;
            this.tx = tx;
            this.rx = rx;
            this.txMotion = stationaryEndpoints(tx);
            this.rxMotion = stationaryEndpoints(rx);
            this.maxPaths = maxPaths;
            this.refraction = refraction;
            this.ticks = ticks;
            speed = refraction ? FrequencyMaterialRules.captureRefractionSpeeds().speed(FrequencyMaterialClassifier.AIR, SPEED) : SPEED;
            work = new DiffractionMetrics[workers];
            for (int i = 0; i < workers; i++) work[i] = new DiffractionMetrics();
            for (var states : stats) for (int i = 0; i < states.length; i++) states[i] = new SustainedStats(ticks);
            for (var states : lateStats) for (int i = 0; i < states.length; i++) states[i] = new SustainedStats(ticks);
            for (var states : lateMovingByFallback) for (int i = 0; i < states.length; i++) states[i] = new SustainedStats(ticks);
            pool = Executors.newFixedThreadPool(workers, Thread.ofPlatform().daemon().name("spectra-sustained-diffraction-worker-", 0).factory());
            coordinator = Executors.newSingleThreadExecutor(Thread.ofPlatform().daemon().name("spectra-sustained-diffraction").factory());
        }

        boolean tick() throws Exception {
            if (pending != null && pending.isDone()) {
                var sample = pending.get();
                pending = null;
                completed++;
                if (sample.geometry == null) invalidGeometry++;
                else if (unloaded || !sample.capture.current(GEOMETRY)) staleMaterials++;
                else {
                    var g = sample.geometry;
                    int state = g.ships() == 0 ? 0 : g.moving() ? 2 : 1;
                    int index = (submitted - 1) % MODES.length;
                    stats[index][state].accept(sample);
                    var m = sample.result.metrics;
                    if (sample.tick > ticks / 2) {
                        lateStats[index][state].accept(sample);
                        if (state == 2) lateMovingByFallback[index][m.jointFallback == 0 ? 0 : 1].accept(sample);
                    }

                    if (refraction && g.moving() && m.jointFallback > 0 && sample.result.wallNanos > 50_000_000L && (worstJointSample == null || sample.result.wallNanos > worstJointSample.result.wallNanos)) worstJointSample = sample;
                    diffractionLog("SUSTAINED_SAMPLE tick=%d mode=%s ships=%d moving=%s worldEdges=%d shipEdges=%d pairs=%d incomplete=%d selected=%d jointFallback=%d diffractionCacheHits=%d partialDiffractionReplays=%d modelCandidates=%d modelEvaluated=%d modelOffered=%d motionRejected=%d shiftedArrivals=%d maximumShiftHz=%.9g captureMainMs=%.3f prepareWorkerMs=%.3f wallMs=%.3f maxWorkerMs=%.3f outsideWorkerMs=%.3f workerNsPerPair=%.3f allocatedBPerPair=%.3f amplitudeSum=%.12g delaySum=%.12g knownPhaseSum=%.12g", sample.tick, sample.mode, g.ships(), g.moving(), g.worldEdges(), g.shipEdges(), m.pairs, m.incomplete, m.selected, m.jointFallback, m.diffractionCacheHits, m.partialDiffractionReplays, m.modelCandidates, m.modelEvaluated, m.modelOffered, m.motionRejected, m.shiftedArrivals, m.maximumShiftHz, ms(sample.captureNanos), ms(sample.prepareNanos), ms(sample.result.wallNanos), ms(m.maxWorkerNanos), ms(Math.max(0L, sample.result.wallNanos - m.maxWorkerNanos)), (double) m.workerNanos / m.pairs, m.allocated < 0 ? -1.0 : (double) m.allocated / m.pairs, m.amplitudeSum, m.delaySum, m.phaseSum);
                    if (sample.mode == DiffractionMode.PRODUCTION && g.moving()) diffractionLog("SUSTAINED_PARTIAL tick=%d consideredPairs=%d eligiblePairs=%d unavailablePairs=%d lookups=%d scopeRejected=%d endpointRejected=%d cheapSkipped=%d admissionDeferred=%d dependencyRejected=%d replays=%d", sample.tick, m.partialConsidered, m.partialEligible, m.partialUnavailable, m.partialLookups, m.partialScopeRejected, m.partialEndpointRejected, m.partialCheapSkipped, m.partialAdmissionDeferred, m.partialDependencyRejected, m.partialDiffractionReplays);
                }
            }

            if (stopping || elapsed >= ticks) {
                if (pending != null) return false;
                if (jointReplay != null) {
                    if (!jointReplay.isDone()) return false;
                    jointReplay.get();
                } else if (!stopping && !unloaded && worstJointSample != null) {
                    var sample = worstJointSample;
                    if (sample.capture.current(GEOMETRY)) {
                        jointReplay = coordinator.submit(() -> replayJointSample(sample));
                        return false;
                    }
                    diffractionLog("SUSTAINED_JOINT_REPLAY skipped=stale_materials tick=%d", sample.tick);
                }
                finish();
                return true;
            }

            int tick = ++elapsed;
            if (pending != null) {
                busyTicks++;
                return false;
            }

            long start = System.nanoTime();
            var chunks = level.getChunkSource();
            for (int z = bounds.minZ() >> 4; z <= bounds.maxZ() >> 4; z++) for (int x = bounds.minX() >> 4; x <= bounds.maxX() >> 4; x++) {
                if (chunks.getChunkNow(x, z) == null) {
                    invalidCaptures++;
                    return false;
                }
            }
            var capture = captureDiffraction(level, bounds);
            long captureNanos = System.nanoTime() - start;
            if (capture == null) {
                invalidCaptures++;
                return false;
            }

            int state = !capture.hasCapturedShips() ? 0 : capture.hasMovingReflectors() ? 2 : 1;
            if (state == 0) noShipCaptures++;
            else if (state == 1) stationaryCaptures++;
            else movingCaptures++;
            if (state != previousState || tick % 20 == 0) {
                for (var motion : capture.profileShipMotion()) diffractionLog("SUSTAINED_SHIP tick=%d %s", tick, motion);
                previousState = state;
            }

            var mode = MODES[submitted % MODES.length];
            pending = coordinator.submit(() -> {
                long begin = System.nanoTime();
                var geometry = capture.prepareDiffractionProfile();
                long prepareNanos = System.nanoTime() - begin;
                var result = geometry == null ? null : diffractionRound(pool, capture, tx, rx, txMotion, rxMotion, signal, work, tx.length, rx.length, maxPaths, refraction, mode, memory, speed);
                return new SustainedSample(capture, geometry, mode, result, tick, captureNanos, prepareNanos);
            });
            submitted++;
            return false;
        }

        private void replayJointSample(SustainedSample sample) {
            diffractionLog("SUSTAINED_JOINT_REPLAY tick=%d mode=%s originalWallMs=%.3f originalPairs=%d originalFallback=%d measured=false", sample.tick, sample.mode, ms(sample.result.wallNanos), sample.result.metrics.pairs, sample.result.metrics.jointFallback);
            for (var pose : sample.capture.profileShipPoses()) diffractionLog("SUSTAINED_JOINT_POSE tick=%d %s", sample.tick, pose);
            for (var motion : sample.capture.profileShipMotion()) diffractionLog("SUSTAINED_JOINT_MOTION tick=%d %s", sample.tick, motion);
            try (var search = WavePathSolver.beginSearchProfiling()) {
                profileJointRejections(sample.capture, tx, rx, txMotion, rxMotion, signal, maxPaths);
                diffractionLog("SUSTAINED_JOINT_SEARCH tick=%d %s", sample.tick, search.summary());
            }
        }

        void requestStop(boolean unloaded) {
            stopping = true;
            this.unloaded |= unloaded;
        }

        void finish() {
            coordinator.shutdown();
            pool.shutdown();
            for (int i = 0; i < MODES.length; i++) {
                stats[i][0].log(MODES[i], "world_only", "all");
                stats[i][1].log(MODES[i], "stationary_ship", "all");
                stats[i][2].log(MODES[i], "moving_ship", "all");
                lateStats[i][0].log(MODES[i], "world_only", "late_half");
                lateStats[i][1].log(MODES[i], "stationary_ship", "late_half");
                lateStats[i][2].log(MODES[i], "moving_ship", "late_half");
                lateMovingByFallback[i][0].log(MODES[i], "moving_ship_no_fallback", "late_half");
                lateMovingByFallback[i][1].log(MODES[i], "moving_ship_fallback", "late_half");
            }
            diffractionLog("SUSTAINED_JOINT_CACHE_AFTER %s", GEOMETRY.jointPathSummary());
            diffractionLog("SUSTAINED_END ticks=%d submitted=%d completed=%d busyTicks=%d invalidCaptures=%d invalidGeometry=%d staleMaterials=%d movingCaptures=%d stationaryCaptures=%d noShipCaptures=%d stopped=%s", elapsed, submitted, completed, busyTicks, invalidCaptures, invalidGeometry, staleMaterials, movingCaptures, stationaryCaptures, noShipCaptures, stopping);
        }

        void abort() {
            if (pending != null) pending.cancel(true);
            if (jointReplay != null) jointReplay.cancel(true);
            coordinator.shutdownNow();
            pool.shutdownNow();
        }
    }

    private static Vec3[] diffractionPoints(int size, Vec3 center, double spread, long seed) {
        var points = points(size, center.x, center.y, center.z, spread, seed);
        var positions = new Vec3[size];
        for (int i = 0; i < size; i++) positions[i] = new Vec3(points[i].x(), points[i].y(), points[i].z());
        return positions;
    }

    private static FrequencyMotionSnapshot[] stationaryEndpoints(Vec3[] positions) {
        var motion = new FrequencyMotionSnapshot[positions.length];
        for (int i = 0; i < positions.length; i++) motion[i] = new FrequencyMotionSnapshot(positions[i].x, positions[i].y, positions[i].z, 0.0, 0.0, 0.0);
        return motion;
    }

    private static final class DiffractionMetrics implements com.krimzik.spectra.math.StationaryReflectionCache.Arrival, WaveDiffractionPairs.IsolatedArrival, WaveReceptionReflection.Capture.SpectralComponent {
        final WaveArrivalSelection selection = new WaveArrivalSelection();
        final WaveDiffractionPairs.Workspace workspace = new WaveDiffractionPairs.Workspace();
        long pairs, incomplete, jointFallback, selected, competitiveDoubleArrivals, doubleSelected, workerNanos, allocated, workspaceBytes;
        long maxWorkerNanos;
        long modelCandidates, modelEvaluated, modelValidated, modelOffered, nonparallelOffered, motionRejected, diffractionCacheHits, partialDiffractionReplays;
        long partialConsidered, partialEligible, partialUnavailable, partialLookups, partialScopeRejected, partialEndpointRejected, partialCheapSkipped, partialAdmissionDeferred, partialDependencyRejected;
        double amplitudeSum, delaySum, phaseSum, maximumShiftHz;
        long shiftedArrivals;
        double speed;

        DiffractionMetrics() {
            selection.profilingPartialDiffraction = true;
        }

        void reset(double speed) {
            this.speed = speed;
            pairs = incomplete = jointFallback = selected = competitiveDoubleArrivals = doubleSelected = workerNanos = maxWorkerNanos = allocated = workspaceBytes = 0L;
            modelCandidates = modelEvaluated = modelValidated = modelOffered = nonparallelOffered = motionRejected = diffractionCacheHits = partialDiffractionReplays = 0L;
            partialConsidered = partialEligible = partialUnavailable = partialLookups = partialScopeRejected = partialEndpointRejected = partialCheapSkipped = partialAdmissionDeferred = partialDependencyRejected = 0L;
            amplitudeSum = delaySum = phaseSum = maximumShiftHz = 0.0;
            shiftedArrivals = 0L;
        }

        @Override
        public void accept(Point first, Point second, double amplitude, double distance, double firstParameter, double secondParameter) {
            competitiveDoubleArrivals++;
            selection.accept(amplitude, distance / speed, Double.NaN);
        }

        @Override
        public void accept(double amplitude, double delay, double phase) {
            selected++;
            amplitudeSum += amplitude;
            delaySum += delay;
            if (Double.isNaN(phase)) doubleSelected++;
            else phaseSum += phase;
        }

        @Override
        public void accept(double frequency, double amplitude, double delay, double phase) {
            accept(amplitude, delay, phase);
            double shift = Math.abs(frequency - FREQUENCY);
            if (shift > 0.0) shiftedArrivals++;
            maximumShiftHz = Math.max(maximumShiftHz, shift);
        }

        void merge(DiffractionMetrics other) {
            pairs += other.pairs;
            incomplete += other.incomplete;
            jointFallback += other.jointFallback;
            selected += other.selected;
            competitiveDoubleArrivals += other.competitiveDoubleArrivals;
            doubleSelected += other.doubleSelected;
            workerNanos += other.workerNanos;
            maxWorkerNanos = Math.max(maxWorkerNanos, other.maxWorkerNanos);
            workspaceBytes += other.workspaceBytes;
            diffractionCacheHits += other.diffractionCacheHits;
            partialDiffractionReplays += other.partialDiffractionReplays;
            partialConsidered += other.partialConsidered;
            partialEligible += other.partialEligible;
            partialUnavailable += other.partialUnavailable;
            partialLookups += other.partialLookups;
            partialScopeRejected += other.partialScopeRejected;
            partialEndpointRejected += other.partialEndpointRejected;
            partialCheapSkipped += other.partialCheapSkipped;
            partialAdmissionDeferred += other.partialAdmissionDeferred;
            partialDependencyRejected += other.partialDependencyRejected;
            modelCandidates += other.modelCandidates;
            modelEvaluated += other.modelEvaluated;
            modelValidated += other.modelValidated;
            modelOffered += other.modelOffered;
            nonparallelOffered += other.nonparallelOffered;
            motionRejected += other.motionRejected;
            allocated = allocated < 0 || other.allocated < 0 ? -1L : allocated + other.allocated;
            amplitudeSum += other.amplitudeSum;
            delaySum += other.delaySum;
            phaseSum += other.phaseSum;
            shiftedArrivals += other.shiftedArrivals;
            maximumShiftHz = Math.max(maximumShiftHz, other.maximumShiftHz);
        }

        boolean sameResults(DiffractionMetrics other) {
            return shiftedArrivals == other.shiftedArrivals && Double.doubleToLongBits(maximumShiftHz) == Double.doubleToLongBits(other.maximumShiftHz) && pairs == other.pairs && incomplete == other.incomplete && jointFallback == other.jointFallback && selected == other.selected && competitiveDoubleArrivals == other.competitiveDoubleArrivals && doubleSelected == other.doubleSelected && Double.doubleToLongBits(amplitudeSum) == Double.doubleToLongBits(other.amplitudeSum) && Double.doubleToLongBits(delaySum) == Double.doubleToLongBits(other.delaySum) && Double.doubleToLongBits(phaseSum) == Double.doubleToLongBits(other.phaseSum);
        }
    }

    private record DiffractionRound(DiffractionMetrics metrics, long wallNanos) {}

    private static void benchmarkDiffraction(WaveReceptionReflection.Capture capture, Vec3[] tx, Vec3[] rx, int workers, int maxPaths, boolean refraction, boolean allowDouble) throws Exception {
        var modes = Arrays.stream(DiffractionMode.values()).filter(mode -> allowDouble || !mode.doubled || mode.model == WaveDiffractionPairs.Model.COUPLED || mode.model == WaveDiffractionPairs.Model.PRODUCTION).toArray(DiffractionMode[]::new);
        var txMotion = stationaryEndpoints(tx);
        var rxMotion = stationaryEndpoints(rx);
        var signal = new FrequencySignal(FREQUENCY, 1.0, 0.0, SPEED);
        var memory = memoryBean();
        var times = new long[modes.length][ROUNDS];
        var previous = new DiffractionMetrics[modes.length];
        var complete = new boolean[modes.length];
        Arrays.fill(complete, true);
        var work = new DiffractionMetrics[workers];
        for (int i = 0; i < workers; i++) work[i] = new DiffractionMetrics();
        double speed = refraction ? FrequencyMaterialRules.captureRefractionSpeeds().speed(FrequencyMaterialClassifier.AIR, SPEED) : SPEED;
        try (var pool = Executors.newFixedThreadPool(workers, Thread.ofPlatform().daemon().name("spectra-diffraction-worker-", 0).factory())) {
            for (var mode : modes) {
                var warmup = diffractionRound(pool, capture, tx, rx, txMotion, rxMotion, signal, work, tx.length, rx.length, maxPaths, refraction, mode, memory, speed);
                var m = warmup.metrics;
                diffractionLog("WARMUP mode=%s pairs=%d incomplete=%d wallMs=%.3f workerMs=%.3f", mode, m.pairs, m.incomplete, ms(warmup.wallNanos), ms(m.workerNanos));
            }
            for (int round = 0; round < ROUNDS; round++) {
                for (int offset = 0; offset < modes.length; offset++) {
                    int index = (offset + round) % modes.length;
                    var mode = modes[index];
                    var result = diffractionRound(pool, capture, tx, rx, txMotion, rxMotion, signal, work, tx.length, rx.length, maxPaths, refraction, mode, memory, speed);
                    var m = result.metrics;
                    times[index][round] = result.wallNanos;
                    boolean consistent = previous[index] == null || previous[index].sameResults(m);
                    if (previous[index] == null) previous[index] = m;
                    complete[index] &= m.incomplete == 0 && consistent;
                    diffractionLog("ROUND round=%d mode=%s pairs=%d incomplete=%d jointFallback=%d selected=%d competitiveDoubleArrivals=%d doubleSelected=%d wallMs=%.3f workerMs=%.3f workerNsPerPair=%.3f allocatedB=%d allocatedBPerPair=%.3f pairWorkspaceArrayB=%d amplitudeSum=%.12g delaySum=%.12g knownPhaseSum=%.12g diffractionCacheHits=%d partialDiffractionReplays=%d modelCandidates=%d modelEvaluated=%d modelValidated=%d modelOffered=%d nonparallelOffered=%d motionRejected=%d shiftedArrivals=%d maximumShiftHz=%.9g consistent=%s", round + 1, mode, m.pairs, m.incomplete, m.jointFallback, m.selected, m.competitiveDoubleArrivals, m.doubleSelected, ms(result.wallNanos), ms(m.workerNanos), (double) m.workerNanos / m.pairs, m.allocated, m.allocated < 0 ? -1.0 : (double) m.allocated / m.pairs, m.workspaceBytes, m.amplitudeSum, m.delaySum, m.phaseSum, m.diffractionCacheHits, m.partialDiffractionReplays, m.modelCandidates, m.modelEvaluated, m.modelValidated, m.modelOffered, m.nonparallelOffered, m.motionRejected, m.shiftedArrivals, m.maximumShiftHz, consistent);
                }
            }
        }

        for (int i = 0; i < modes.length; i++) {
            Arrays.sort(times[i]);
            diffractionLog("SUMMARY mode=%s medianWallMs=%.3f minWallMs=%.3f maxWallMs=%.3f complete=%s jointFallback=%d doublePhase=%s selectionOnly=true", modes[i], ms(times[i][ROUNDS / 2]), ms(times[i][0]), ms(times[i][ROUNDS - 1]), complete[i], previous[i].jointFallback, modes[i].model == WaveDiffractionPairs.Model.PRODUCTION ? "configured_production_models" : modes[i].model == WaveDiffractionPairs.Model.COUPLED ? "equivalent_screen_approximation" : modes[i].model == WaveDiffractionPairs.Model.REFLECTED ? "single_edge_reflection_approximation" : "unavailable");
        }
        if (refraction && allowDouble) profileJointRejections(capture, tx, rx, txMotion, rxMotion, signal, maxPaths);
    }

    private static void profileJointRejections(WaveReceptionReflection.Capture capture, Vec3[] tx, Vec3[] rx, FrequencyMotionSnapshot[] txMotion, FrequencyMotionSnapshot[] rxMotion, FrequencySignal signal, int maxPaths) {
        var trace = new MinecraftJointWavePath.Profile(true);
        int rows = Math.min(8, tx.length), columns = Math.min(8, rx.length), rejectedPairs = 0;
        for (int i = 0; i < rows; i++) for (int j = 0; j < columns; j++) {
            int a = i * tx.length / rows, b = j * rx.length / columns;
            if (!capture.profileJointRejections(tx[a], rx[b], txMotion[a], rxMotion[b], signal, maxPaths, trace)) rejectedPairs++;
        }
        diffractionLog("JOINT_DETAIL pairs=%d rejectedPairs=%d candidateAttempts=%d candidateRejected=%d skippedAfterRejection=%d candidateMs=%.3f rejectedCandidateMs=%.3f motionMs=%.3f seedMs=%.3f preparationMs=%.3f solverMs=%.3f crossingMs=%.3f materialMs=%.3f collections=%d solverCalls=%d generalMixedIterations=%d earlySlabRejections=%d cardinalRunRejections=%d unfoldedOrderRejections=%d", rows * columns, rejectedPairs, trace.candidateAttempts, trace.candidateRejected, trace.skippedAfterRejection, ms(trace.candidateNanos), ms(trace.rejectedNanos), ms(trace.motionNanos), ms(trace.seedNanos), ms(trace.preparationNanos), ms(trace.solverNanos), ms(trace.validationNanos), ms(trace.evaluationNanos), trace.collections, trace.solverCalls, trace.generalMixedIterations, trace.earlySlabRejections, trace.cardinalRunRejections, trace.unfoldedOrderRejections);
        var stages = MinecraftJointWavePath.RejectionStage.values();
        for (int i = 0; i < stages.length; i++) if (trace.rejectedByStage[i] != 0L) diffractionLog("JOINT_REJECTION stage=%s count=%d", stages[i], trace.rejectedByStage[i]);
        if (trace.firstFailure != null) diffractionLog("JOINT_FIRST_REJECTION %s", trace.firstFailure);
        if (trace.firstMixedSolverFailure != null) diffractionLog("JOINT_MIXED_SOLVER_INPUT %s", trace.firstMixedSolverFailure);
    }

    private static DiffractionRound diffractionRound(ExecutorService pool, WaveReceptionReflection.Capture capture, Vec3[] tx, Vec3[] rx, FrequencyMotionSnapshot[] txMotion, FrequencyMotionSnapshot[] rxMotion, FrequencySignal signal, DiffractionMetrics[] work, int rows, int columns, int maxPaths, boolean refraction, DiffractionMode mode, com.sun.management.ThreadMXBean memory, double speed) throws Exception {
        int workers = work.length;
        var tasks = new ArrayList<Callable<DiffractionMetrics>>(workers);
        for (int worker = 0; worker < workers; worker++) {
            int from = worker * rows / workers, to = (worker + 1) * rows / workers;
            if (from == to) continue;
            var result = work[worker];
            tasks.add(() -> {
                result.reset(speed);
                long id = Thread.currentThread().threadId();
                long allocated = allocated(memory, id);
                long start = System.nanoTime();
                for (int i = from; i < to; i++) for (int j = 0; j < columns; j++) {
                    result.pairs++;
                    if (!capture.profileDiffraction(tx[i], rx[j], txMotion[i], rxMotion[j], signal, maxPaths, refraction, mode.seed, mode.single, mode.doubled, result.selection, result.workspace, result, mode.model)) {
                        result.incomplete++;
                        continue;
                    }
                    if (result.selection.profileJointFallback) result.jointFallback++;
                    if (result.selection.profileDiffractionCacheHit) result.diffractionCacheHits++;
                    result.partialDiffractionReplays += result.selection.profilePartialDiffractionReplays;
                    result.partialConsidered += result.selection.profilePartialConsidered;
                    result.partialEligible += result.selection.profilePartialEligible;
                    result.partialUnavailable += result.selection.profilePartialUnavailable;
                    result.partialLookups += result.selection.profilePartialLookups;
                    result.partialScopeRejected += result.selection.profilePartialScopeRejected;
                    result.partialEndpointRejected += result.selection.profilePartialEndpointRejected;
                    result.partialCheapSkipped += result.selection.profilePartialCheapSkipped;
                    result.partialAdmissionDeferred += result.selection.profilePartialAdmissionDeferred;
                    result.partialDependencyRejected += result.selection.profilePartialDependencyRejected;
                    result.modelCandidates += result.workspace.candidates;
                    result.modelEvaluated += result.workspace.supported;
                    result.modelValidated += result.workspace.validated;
                    result.modelOffered += result.workspace.offered;
                    result.nonparallelOffered += result.workspace.nonparallelOffered;
                    result.motionRejected += result.workspace.motionRejected;
                    result.selection.forEachSpectral(result);
                }
                result.workerNanos = System.nanoTime() - start;
                result.maxWorkerNanos = result.workerNanos;
                long end = allocated(memory, id);
                result.allocated = allocated < 0 || end < 0 ? -1 : end - allocated;
                result.workspaceBytes = result.workspace.retainedArrayBytes();
                return result;
            });
        }
        long start = System.nanoTime();
        var futures = pool.invokeAll(tasks);
        long elapsed = System.nanoTime() - start;
        var result = new DiffractionMetrics();
        for (var future : futures) result.merge(future.get());
        return new DiffractionRound(result, elapsed);
    }

    private static void diffractionLog(String format, Object... args) {
        LOGGER.info("[SPECTRA-DIFFRACTION-INGAME] " + String.format(Locale.ROOT, format, args));
    }

    private static Point[] points(int size, double x, double y, double z, double spread, long seed) {
        var random = new Random(seed);
        var result = new Point[size];
        for (int i = 0; i < size; i++) result[i] = new Point(x + (2.0 * random.nextDouble() - 1.0) * spread, y + (2.0 * random.nextDouble() - 1.0) * Math.min(spread, 0.4), z + (2.0 * random.nextDouble() - 1.0) * spread);
        return result;
    }

    private static void benchmark(FrequencyMaterialWorldSnapshot snapshot, WavePathSolver.PreparedSurfaces surfaces, Point[] tx, Point[] rx, int workers, int maxPaths, WaveLosslessRegion region) throws Exception {
        var memory = memoryBean();
        var times = new double[DEPTHS][ROUNDS];
        var baseline = new Metrics[DEPTHS];
        try (var pool = Executors.newFixedThreadPool(workers, Thread.ofPlatform().daemon().name("spectra-reflection-depth-worker-", 0).factory())) {
            for (int depth = 0; depth < DEPTHS; depth++) {
                runRound(pool, snapshot, surfaces, tx, rx, workers, maxPaths, depth, Math.min(64, tx.length), Math.min(64, rx.length), memory, region);
            }
            for (int round = 0; round < ROUNDS; round++) {
                for (int mode = 0; mode < DEPTHS; mode++) {
                    int depth = (mode + round) % DEPTHS;
                    var result = runRound(pool, snapshot, surfaces, tx, rx, workers, maxPaths, depth, tx.length, rx.length, memory, region);
                    var m = result.metrics;
                    times[depth][round] = ms(result.wallNanos);
                    boolean consistent = baseline[depth] == null || baseline[depth].sameResults(m);
                    if (baseline[depth] == null) baseline[depth] = m;
                    log("ROUND round=%d depth=%d paths=%d pairs=%d wallMs=%.3f workerMs=%.3f allocatedB=%d arrivals=%s pairsByHighestDepth=%s resultPaths=%d callbackPaths=%d invalidDirect=%d consistent=%b checksum=%.12g", round + 1, depth, depth == 0 ? 1 : maxPaths, m.pairs, ms(result.wallNanos), ms(m.workerNanos), m.allocated, Arrays.toString(m.arrivals), Arrays.toString(m.highestDepth), m.resultPaths, m.callbackPaths(), m.invalidDirect, consistent && m.resultPaths == m.callbackPaths(), m.checksum);
                }
            }
        }
        for (int depth = 0; depth < DEPTHS; depth++) {
            Arrays.sort(times[depth]);
            var m = baseline[depth];
            log("SUMMARY depth=%d medianWallMs=%.3f pairs=%d wallNsPerPair=%.2f arrivals=%s pairsByHighestDepth=%s", depth, times[depth][ROUNDS / 2], m.pairs, times[depth][ROUNDS / 2] * 1.0e6 / m.pairs, Arrays.toString(m.arrivals), Arrays.toString(m.highestDepth));
            if (depth > 0 && m.arrivals[depth] == 0) LOGGER.warn("[SPECTRA-REFLECTION-DEPTH] depth={} produced no retained arrivals of that order; this measures search overhead, not successful paths of that order", depth);
            replay(snapshot, surfaces, tx, rx, maxPaths, depth, region);
        }
    }

    private record MatrixCase(int depth, int paths) {}

    private static void matrix(FrequencyMaterialWorldSnapshot snapshot, WavePathSolver.PreparedSurfaces surfaces, Point[] tx, Point[] rx, int workers, WaveLosslessRegion region) throws Exception {
        var cases = new ArrayList<MatrixCase>();
        cases.add(new MatrixCase(0, 1));
        for (int depth = 1; depth < DEPTHS; depth++) for (int paths : new int[]{2, 4, 6, 8}) cases.add(new MatrixCase(depth, paths));
        int count = cases.size();
        double[][] times = new double[count][ROUNDS];
        long[][] allocations = new long[count][ROUNDS];
        Metrics[] baseline = new Metrics[count];
        boolean[] consistent = new boolean[count];
        Arrays.fill(consistent, true);
        var memory = memoryBean();
        try (var pool = Executors.newFixedThreadPool(workers, Thread.ofPlatform().daemon().name("spectra-multipath-worker-", 0).factory())) {
            for (var test : cases) runRound(pool, snapshot, surfaces, tx, rx, workers, test.paths(), test.depth(), Math.min(64, tx.length), Math.min(64, rx.length), memory, region);
            for (int round = 0; round < ROUNDS; round++) for (int mode = 0; mode < count; mode++) {
                int index = (mode + round * 5) % count;
                var test = cases.get(index);
                var result = runRound(pool, snapshot, surfaces, tx, rx, workers, test.paths(), test.depth(), tx.length, rx.length, memory, region);
                var metrics = result.metrics();
                times[index][round] = ms(result.wallNanos());
                allocations[index][round] = metrics.allocated;
                if (baseline[index] == null) baseline[index] = metrics;
                else consistent[index] &= baseline[index].sameResults(metrics);
                consistent[index] &= metrics.resultPaths == metrics.callbackPaths();
                log("MATRIX_ROUND round=%d depth=%d paths=%d pairs=%d wallMs=%.3f workerMs=%.3f allocatedB=%d arrivals=%s consistent=%b checksum=%.12g", round + 1, test.depth(), test.paths(), metrics.pairs, times[index][round], ms(metrics.workerNanos), metrics.allocated, Arrays.toString(metrics.arrivals), consistent[index], metrics.checksum);
            }
        }
        for (int index = 0; index < count; index++) {
            var test = cases.get(index);
            var metrics = baseline[index];
            Arrays.sort(times[index]);
            Arrays.sort(allocations[index]);
            log("MATRIX depth=%d paths=%d pairs=%d medianWallMs=%.3f allocatedB=%d arrivals=%s avgRetainedPaths=%.3f consistent=%b checksum=%.12g", test.depth(), test.paths(), metrics.pairs, times[index][ROUNDS / 2], allocations[index][ROUNDS / 2], Arrays.toString(metrics.arrivals), (double) metrics.resultPaths / metrics.pairs, consistent[index], metrics.checksum);
        }
    }

    private record Round(Metrics metrics, long wallNanos) {}

    private static Round runRound(ExecutorService pool, FrequencyMaterialWorldSnapshot snapshot, WavePathSolver.PreparedSurfaces surfaces, Point[] tx, Point[] rx, int workers, int maxPaths, int depth, int rows, int columns, com.sun.management.ThreadMXBean memory, WaveLosslessRegion region) throws Exception {
        var tasks = new ArrayList<Callable<Metrics>>(workers);
        for (int worker = 0; worker < workers; worker++) {
            int from = worker * rows / workers, to = (worker + 1) * rows / workers;
            if (from == to) continue;
            tasks.add(() -> {
                var result = new Metrics();
                var transmission = new Transmission(snapshot, region);
                long id = Thread.currentThread().threadId();
                long allocated = allocated(memory, id);
                long start = System.nanoTime();
                for (int i = from; i < to; i++) for (int j = 0; j < columns; j++) evaluate(tx[i], rx[j], depth, maxPaths, surfaces, transmission, result);
                result.workerNanos = System.nanoTime() - start;
                result.maxWorkerNanos = result.workerNanos;
                long end = allocated(memory, id);
                result.allocated = allocated < 0 || end < 0 ? -1 : end - allocated;
                return result;
            });
        }
        long start = System.nanoTime();
        var futures = pool.invokeAll(tasks);
        long elapsed = System.nanoTime() - start;
        var result = new Metrics();
        for (var future : futures) result.merge(future.get());
        return new Round(result, elapsed);
    }

    private static void evaluate(Point tx, Point rx, int depth, int maxPaths, WavePathSolver.PreparedSurfaces surfaces, Transmission transmission, Metrics metrics) {
        evaluate(tx, rx, depth, maxPaths, surfaces, transmission, metrics, metrics);
    }

    private static void evaluate(Point tx, Point rx, int depth, int maxPaths, WavePathSolver.PreparedSurfaces surfaces, Transmission transmission, Metrics metrics, WavePathSolver.PathArrivalConsumer delivery) {
        double distance = tx.distanceTo(rx);
        double factor = transmission.direct(tx, rx, distance);
        double direct = Double.isFinite(factor) ? factor / Math.max(1.0, distance) : Double.NaN;
        if (!Double.isFinite(direct)) metrics.invalidDirect++;
        metrics.highest = 0;
        var result = WavePathSolver.evaluatePreparedWithBounces(tx, rx, FREQUENCY, SPEED, 1.0, 0.0, depth == 0 ? 1 : maxPaths, Math.max(1, depth), surfaces, transmission, direct, distance / SPEED, delivery);
        metrics.pairs++;
        metrics.resultPaths += result.paths();
        metrics.highestDepth[metrics.highest]++;
        metrics.checksum += result.power();
    }

    private static void replay(FrequencyMaterialWorldSnapshot snapshot, WavePathSolver.PreparedSurfaces surfaces, Point[] tx, Point[] rx, int maxPaths, int depth, WaveLosslessRegion region) {
        var transmission = new TimedTransmission(snapshot, region);
        var metrics = new Metrics();
        int pairs = (int) Math.min(4096L, (long) tx.length * rx.length);
        long totalNanos = 0;
        long[] latencies = new long[pairs];
        long allPairs = (long) tx.length * rx.length;
        for (int i = 0; i < pairs; i++) {
            long pair = i * allPairs / pairs;
            long start = System.nanoTime();
            evaluate(tx[(int) (pair / rx.length)], rx[(int) (pair % rx.length)], depth, maxPaths, surfaces, transmission, metrics);
            long elapsed = System.nanoTime() - start;
            latencies[i] = elapsed;
            totalNanos += elapsed;
        }
        if (region != null || depth > 0) {
            var reference = new Metrics();
            WavePathSolver.PathArrivalConsumer geometryDelivery = (bounces, amplitude, delay, phase) -> reference.acceptDepth(bounces.size(), amplitude, delay, phase);
            var original = new ReuseTransmission(snapshot);
            for (int i = 0; i < pairs; i++) {
                long pair = i * allPairs / pairs;
                original.pair = i;
                evaluate(tx[(int) (pair / rx.length)], rx[(int) (pair % rx.length)], depth, maxPaths, surfaces, original, reference, geometryDelivery);
            }
            boolean matches = metrics.sameResults(reference);
            log("LOSSLESS_VALIDATION depth=%d pairs=%d consistent=%b referenceDelivery=geometry", depth, pairs, matches);
            if (!matches) throw new IllegalStateException("Depth-only or lossless reflection replay diverged from geometry reference");
            log("SEGMENT_REUSE depth=%d pairs=%d reflectedSegments=%d uniqueSegments=%d withinPairRepeats=%d crossPairRepeats=%d", depth, pairs, original.segments, original.seen.size(), original.withinPair, original.crossPair);
        }
        if (depth >= 2) {
            int sampledPairs = Math.min(256, pairs);
            var profileTransmission = new Transmission(snapshot, region);
            var profileMetrics = new Metrics();
            try (var profile = WavePathSolver.beginSearchProfiling()) {
                int rows = Math.min(tx.length, Math.max(1, sampledPairs / Math.min(128, rx.length)));
                int columns = Math.min(rx.length, sampledPairs / rows);
                for (int i = 0; i < rows; i++) for (int j = 0; j < columns; j++) {
                    evaluate(tx[(int) ((long) i * tx.length / rows)], rx[(int) ((long) j * rx.length / columns)], depth, maxPaths, surfaces, profileTransmission, profileMetrics);
                }
                log("SEARCH_PROFILE depth=%d paths=%d %s", depth, maxPaths, profile.summary());
            }
        }
        Arrays.sort(latencies);
        log("REPLAY depth=%d pairs=%d avgPairUs=%.3f p95PairUs=%.3f directLossUs=%.3f reflectedLossUs=%.3f remainingUs=%.3f reflectedSegmentCalls=%d reflectedTwoLegCalls=%d losslessBypassedSegments=%d arrivals=%s", depth, pairs, totalNanos / (1000.0 * pairs), latencies[(int) Math.ceil(pairs * 0.95) - 1] / 1000.0, transmission.directNanos / (1000.0 * pairs), transmission.reflectedNanos / (1000.0 * pairs), Math.max(0L, totalNanos - transmission.directNanos - transmission.reflectedNanos) / (1000.0 * pairs), transmission.segmentCalls, transmission.twoLegCalls, transmission.bypassedSegments, Arrays.toString(metrics.arrivals));
    }

    private static final class Metrics implements WavePathSolver.DepthArrivalConsumer {
        final long[] arrivals = new long[DEPTHS], highestDepth = new long[DEPTHS];
        long pairs, invalidDirect, resultPaths, workerNanos, maxWorkerNanos, allocated;
        int highest;
        double checksum;

        @Override
        public void acceptDepth(int depth, double amplitude, double delay, double phase) {
            arrivals[depth]++;
            highest = Math.max(highest, depth);
        }

        long callbackPaths() { return Arrays.stream(arrivals).sum(); }

        boolean sameResults(Metrics other) {
            return pairs == other.pairs && invalidDirect == other.invalidDirect && resultPaths == other.resultPaths && Arrays.equals(arrivals, other.arrivals) && Arrays.equals(highestDepth, other.highestDepth) && Double.doubleToLongBits(checksum) == Double.doubleToLongBits(other.checksum);
        }

        void merge(Metrics other) {
            pairs += other.pairs;
            invalidDirect += other.invalidDirect;
            resultPaths += other.resultPaths;
            workerNanos += other.workerNanos;
            maxWorkerNanos = Math.max(maxWorkerNanos, other.maxWorkerNanos);
            allocated = allocated < 0 || other.allocated < 0 ? -1 : allocated + other.allocated;
            checksum += other.checksum;
            for (int i = 0; i < DEPTHS; i++) {
                arrivals[i] += other.arrivals[i];
                highestDepth[i] += other.highestDepth[i];
            }
        }
    }

    private static class Transmission extends SnapshotWaveTransmission {
        Transmission(FrequencyMaterialWorldSnapshot snapshot, WaveLosslessRegion region) { super(snapshot, FREQUENCY, region); }

        double direct(Point from, Point to, double distance) { return super.factorCoordinates(from.x(), from.y(), from.z(), to.x(), to.y(), to.z(), distance); }
    }

    private record SegmentKey(Point from, Point to, double distance) {}

    private static final class ReuseTransmission extends Transmission {
        private final HashMap<SegmentKey, Integer> seen = new HashMap<>();
        private int pair;
        private long segments, withinPair, crossPair;

        ReuseTransmission(FrequencyMaterialWorldSnapshot snapshot) { super(snapshot, null); }

        private void record(Point from, Point to, double distance) {
            segments++;
            Integer previous = seen.put(new SegmentKey(from, to, distance), pair);
            if (previous == null) return;
            if (previous == pair) withinPair++; else crossPair++;
        }

        @Override
        public double factorCoordinates(double fromX, double fromY, double fromZ, double toX, double toY, double toZ, double distance) {
            record(new Point(fromX, fromY, fromZ), new Point(toX, toY, toZ), distance);
            return super.factorCoordinates(fromX, fromY, fromZ, toX, toY, toZ, distance);
        }

        @Override
        public double reflectedFactor(Point from, double x, double y, double z, Point to, double first, double second) {
            var bounce = new Point(x, y, z);
            record(from, bounce, first);
            record(bounce, to, second);
            return super.reflectedFactor(from, x, y, z, to, first, second);
        }
    }

    private static final class TimedTransmission extends Transmission {
        long directNanos, reflectedNanos, segmentCalls, twoLegCalls, bypassedSegments;

        TimedTransmission(FrequencyMaterialWorldSnapshot snapshot, WaveLosslessRegion region) { super(snapshot, region); }

        @Override
        void bypassed(int segments) { bypassedSegments += segments; }

        @Override
        double direct(Point from, Point to, double distance) {
            long start = System.nanoTime();
            try { return super.direct(from, to, distance); } finally { directNanos += System.nanoTime() - start; }
        }

        @Override
        public double factorCoordinates(double fromX, double fromY, double fromZ, double toX, double toY, double toZ, double distance) {
            long start = System.nanoTime();
            segmentCalls++;
            try { return super.factorCoordinates(fromX, fromY, fromZ, toX, toY, toZ, distance); } finally { reflectedNanos += System.nanoTime() - start; }
        }

        @Override
        public double reflectedFactor(Point from, double x, double y, double z, Point to, double first, double second) {
            long start = System.nanoTime();
            twoLegCalls++;
            try { return super.reflectedFactor(from, x, y, z, to, first, second); } finally { reflectedNanos += System.nanoTime() - start; }
        }
    }

    private static com.sun.management.ThreadMXBean memoryBean() {
        if (!(ManagementFactory.getThreadMXBean() instanceof com.sun.management.ThreadMXBean bean) || !bean.isThreadAllocatedMemorySupported()) return null;
        try {
            if (!bean.isThreadAllocatedMemoryEnabled()) bean.setThreadAllocatedMemoryEnabled(true);
            return bean;
        } catch (RuntimeException ignored) { return null; }
    }

    private static long allocated(com.sun.management.ThreadMXBean bean, long id) { return bean == null ? -1L : bean.getThreadAllocatedBytes(id); }

    private static double ms(long nanos) { return nanos * 1.0e-6; }

    private static void log(String format, Object... args) { LOGGER.info("[SPECTRA-REFLECTION-DEPTH] " + String.format(Locale.ROOT, format, args)); }
}