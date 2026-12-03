package com.krimzik.spectra.api.material;

import com.krimzik.spectra.math.WavePathGeometry;
import com.krimzik.spectra.math.WaveLosslessRegion;
import com.krimzik.spectra.math.WavePathMaterialBatchBenchmark;
import com.krimzik.spectra.math.WavePathSolver;
import com.mojang.brigadier.arguments.DoubleArgumentType;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.logging.LogUtils;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.level.LevelEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import org.slf4j.Logger;

import java.util.Locale;
import java.util.Random;
import java.util.concurrent.atomic.AtomicBoolean;

@EventBusSubscriber(modid = "spectra")
public final class WavePathMaterialBatchDiagnostic {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final AtomicBoolean RUNNING = new AtomicBoolean();
    private static final WaveMaterialGeometryCache GEOMETRY = new WaveMaterialGeometryCache();
    private static final double FREQUENCY = 915_000_000.0;
    private static final double SPEED = 299_792_458.0;
    private static final int WORKERS = 6;

    private WavePathMaterialBatchDiagnostic() {}

    @SubscribeEvent
    public static void register(RegisterCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("spectra_profile_wave_batch")
                .requires(source -> source.hasPermission(2))
                .then(Commands.argument("size", IntegerArgumentType.integer(1, 1200))
                        .executes(context -> run(context.getSource(), IntegerArgumentType.getInteger(context, "size"), 0.8))
                        .then(Commands.argument("spread", DoubleArgumentType.doubleArg(0.05, 8.0))
                                .executes(context -> run(context.getSource(), IntegerArgumentType.getInteger(context, "size"), DoubleArgumentType.getDouble(context, "spread"))))));
    }

    @SubscribeEvent
    public static void unload(LevelEvent.Unload event) {
        if (event.getLevel() instanceof ServerLevel level) GEOMETRY.invalidate(level);
    }

    @SubscribeEvent
    public static void stopped(ServerStoppedEvent event) {
        GEOMETRY.clear();
    }

    private static int run(CommandSourceStack source, int size, double spread) {
        var level = source.getLevel();
        if (!level.getServer().isSameThread()) throw new IllegalStateException("Wave profiling must start on the server thread");
        if (!RUNNING.compareAndSet(false, true)) {
            source.sendFailure(Component.literal("A wave material benchmark is already running."));
            return 0;
        }
        boolean started = false;
        try {
            if (!FrequencyMaterialAttenuation.enabled()) {
                source.sendFailure(Component.literal("Enable material attenuation before running the wave batch benchmark."));
                return 0;
            }
            long revision = FrequencyMaterialRules.revision();
            long mainStarted = System.nanoTime();
            Vec3 origin = source.getPosition();
            int x = (int) Math.floor(origin.x), y = (int) Math.floor(origin.y) - 1, z = (int) Math.floor(origin.z);
            long captureStarted = System.nanoTime();
            WaveMaterialGeometryCache.Access access;
            var captureProfile = FrequencyMaterialCaptureProfile.begin();
            try (captureProfile) {
                access = GEOMETRY.acquire(level, x, y, z, FREQUENCY);
            }
            var entry = access.entry();
            var snapshot = entry.snapshot();
            long captureEnded = System.nanoTime();
            int maxPaths = FrequencyMaterialConfig.maxPropagationPaths();
            LOGGER.info(String.format(Locale.ROOT,
                    "[SPECTRA-WAVE-MATERIAL] CAPTURE tx=%d rx=%d spread=%.2f maxPaths=%d cache=%s captureMainMs=%.3f geometryMainMs=0.000 totalCaptureMainMs=%.3f reusedSections=%d refreshedSections=%d loadedOnly=true sable=false",
                    size, size, spread, maxPaths, access.reason(), (captureEnded - captureStarted) * 1.0e-6,
                    (System.nanoTime() - mainStarted) * 1.0e-6, access.reusedSections(), access.refreshedSections()));
            LOGGER.info("[SPECTRA-WAVE-MATERIAL] CAPTURE_PROFILE cache={} {}", access.reason(), captureProfile.summary());
            Thread.ofPlatform().daemon().name("spectra-wave-material-benchmark").start(() -> {
                try {
                    long geometryStarted = System.nanoTime();
                    var geometry = entry.prepare();
                    var prepared = geometry.surfaces();
                    LOGGER.info(String.format(Locale.ROOT, "[SPECTRA-WAVE-MATERIAL] GEOMETRY cache=%s geometryWorkerMs=%.3f planes=%d surfaces=%d interfaces=%d missingGeometryCells=%d cells=%d reusedGeometryCells=%d refreshedGeometryCells=%d",
                            access.reason(), (System.nanoTime() - geometryStarted) * 1.0e-6, prepared.planeCount(), geometry.surfaceCount(), geometry.interfaces(), geometry.missingCells(), geometry.cells(),
                            access.hit() ? geometry.cells() : geometry.grid().reusedCells(),
                            access.hit() ? 0 : geometry.cells() - geometry.grid().reusedCells()));
                    var tx = points(size, x + 0.5, origin.y + 0.5, z + 0.5, spread, 193L);
                    var rx = points(size, x + 0.5, origin.y + 0.5, z + 0.5, spread, 397L);
                    long proofStarted = System.nanoTime();
                    var proofAccess = entry.prove(tx, rx, maxPaths > 1 && prepared.planeCount() > 0);
                    var proof = proofAccess.proof();
                    boolean zeroDirectLoss = proof.zeroDirectLoss();
                    var reflectionRegion = proof.region();
                    LOGGER.info(String.format(Locale.ROOT, "[SPECTRA-WAVE-MATERIAL] LOSSLESS_INDEX cache=%s dependencies=%d zeroDirectLoss=%b region=%s proofWorkerMs=%.3f", proofAccess.hit() ? "hit" : "rebuilt", proof.dependencyCount(), zeroDirectLoss, reflectionRegion, (System.nanoTime() - proofStarted) * 1.0e-6));
                    if (reflectionRegion != null) verifyReflectionProof(snapshot, reflectionRegion, prepared, tx, rx, maxPaths);
                    WavePathMaterialBatchBenchmark.run(prepared, tx, rx, FREQUENCY, SPEED, maxPaths, WORKERS, () -> transmission(snapshot), zeroDirectLoss, reflectionRegion, message -> LOGGER.info(message));
                    WavePathMaterialBatchBenchmark.profileOptimizedReplay(prepared, tx, rx, FREQUENCY, SPEED, maxPaths, transmission(snapshot), zeroDirectLoss, reflectionRegion, message -> LOGGER.info(message));
                    var stats = FrequencyMaterialAttenuation.beginTraversalStats();
                    try {
                        var transmission = transmission(snapshot);
                        for (int i = 0; i < Math.min(size, 64); i++) {
                            WavePathSolver.evaluatePrepared(tx[i], rx[i], FREQUENCY, SPEED, 1.0, 0.0, maxPaths, prepared, transmission);
                        }
                    } finally {
                        FrequencyMaterialAttenuation.endTraversalStats();
                    }
                    LOGGER.info(String.format(Locale.ROOT, "[SPECTRA-WAVE-MATERIAL] TRAVERSAL replay=true pairs=%d %s", Math.min(size, 64), stats));
                    level.getServer().execute(() -> {
                        long validationStarted = System.nanoTime();
                        boolean valid = revision == FrequencyMaterialRules.revision() && GEOMETRY.current(entry);
                        LOGGER.info(String.format(Locale.ROOT, "[SPECTRA-WAVE-MATERIAL] VALIDATION status=%s validationMainMs=%.3f", valid ? "current" : "stale", (System.nanoTime() - validationStarted) * 1.0e-6));
                        if (!valid) LOGGER.warn("[SPECTRA-WAVE-MATERIAL] Benchmark results are historical; captured geometry changed during evaluation");
                    });
                } catch (Exception exception) {
                    LOGGER.error("[SPECTRA-WAVE-MATERIAL] Benchmark failed", exception);
                } finally {
                    RUNNING.set(false);
                }
            });
            started = true;
            source.sendSuccess(() -> Component.literal("Wave material batch benchmark started. Results in latest.log."), false);
            return 1;
        } catch (RuntimeException exception) {
            LOGGER.error("[SPECTRA-WAVE-MATERIAL] Snapshot capture failed", exception);
            source.sendFailure(Component.literal("Wave material snapshot unavailable. Check latest.log."));
            return 0;
        } finally {
            if (!started) RUNNING.set(false);
        }
    }

    private static WavePathGeometry.Point[] points(int size, double x, double y, double z, double spread, long seed) {
        var random = new Random(seed);
        var points = new WavePathGeometry.Point[size];
        for (int i = 0; i < size; i++) {
            points[i] = new WavePathGeometry.Point(x + (2.0 * random.nextDouble() - 1.0) * spread, y + (2.0 * random.nextDouble() - 1.0) * Math.min(spread, 0.4), z + (2.0 * random.nextDouble() - 1.0) * spread);
        }
        return points;
    }

    private static void verifyReflectionProof(FrequencyMaterialWorldSnapshot snapshot, WaveLosslessRegion region, WavePathSolver.PreparedSurfaces surfaces, WavePathGeometry.Point[] tx, WavePathGeometry.Point[] rx, int maxPaths) {
        var reference = transmission(snapshot);
        long[] counts = new long[2];
        var checking = new WavePathSolver.PathTransmission() {
            @Override
            public double factor(WavePathGeometry.Point from, WavePathGeometry.Point to) {
                return reference.factor(from, to);
            }

            @Override
            public double factor(WavePathGeometry.Point from, WavePathGeometry.Point to, double distance) {
                return reference.factor(from, to, distance);
            }

            @Override
            public double reflectedFactor(WavePathGeometry.Point from, double x, double y, double z, WavePathGeometry.Point to, double first, double second) {
                double factor = reference.reflectedFactor(from, x, y, z, to, first, second);
                if (region.containsReflection(from, x, y, z, to)) {
                    counts[0]++;
                    if (factor != 1.0) counts[1]++;
                }
                return factor;
            }
        };
        for (int i = 0; i < Math.min(tx.length, 64); i++) for (int j = 0; j < Math.min(rx.length, 64); j++) {
            WavePathSolver.evaluatePrepared(tx[i], rx[j], FREQUENCY, SPEED, 1.0, 0.0, maxPaths, surfaces, checking);
        }
        LOGGER.info(String.format(Locale.ROOT, "[SPECTRA-WAVE-MATERIAL] REFLECTION_VERIFY checked=%d mismatches=%d", counts[0], counts[1]));
        if (counts[1] != 0) throw new IllegalStateException("Lossless reflection proof diverged from snapshot traversal");
    }

    static WaveLosslessRegion reflectionRegion(FrequencyMaterialWorldSnapshot snapshot, WavePathGeometry.Point[] tx, WavePathGeometry.Point[] rx) {
        return WaveMaterialLosslessIndex.reflectionRegion(snapshot, FREQUENCY, tx, rx);
    }

    private static WavePathSolver.PathTransmission transmission(FrequencyMaterialWorldSnapshot snapshot) {
        var frequencyLoss = FrequencyMaterialRules.frequencyLossLookup(FREQUENCY);
        return new WavePathSolver.PathTransmission() {
            @Override
            public double factor(WavePathGeometry.Point from, WavePathGeometry.Point to) {
                return factor(from, to, Double.NaN);
            }

            @Override
            public double factor(WavePathGeometry.Point from, WavePathGeometry.Point to, double distance) {
                return FrequencyMaterialAttenuation.waveAmplitudeFactor(FrequencyMaterialAttenuation.snapshotWaveLossDb(snapshot,
                        from.x(), from.y(), from.z(), to.x(), to.y(), to.z(), distance, frequencyLoss, false));
            }

            @Override
            public double reflectedFactor(WavePathGeometry.Point from, double bounceX, double bounceY, double bounceZ, WavePathGeometry.Point to, double firstDistance, double secondDistance) {
                return FrequencyMaterialAttenuation.factorSnapshotWavePath(snapshot, from.x(), from.y(), from.z(), bounceX, bounceY, bounceZ,
                        to.x(), to.y(), to.z(), firstDistance, secondDistance, frequencyLoss, false);
            }
        };
    }
}