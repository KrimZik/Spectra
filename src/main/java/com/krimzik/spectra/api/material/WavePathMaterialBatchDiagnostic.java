package com.krimzik.spectra.api.material;

import com.krimzik.spectra.math.WavePathGeometry;
import com.krimzik.spectra.math.WaveLosslessRegion;
import com.krimzik.spectra.math.WavePathMaterialBatchBenchmark;
import com.krimzik.spectra.math.WavePathSolver;
import com.krimzik.spectra.propagation.WaveMedium;
import com.mojang.brigadier.arguments.DoubleArgumentType;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.logging.LogUtils;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import org.slf4j.Logger;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.atomic.AtomicBoolean;

@EventBusSubscriber(modid = "spectra")
public final class WavePathMaterialBatchDiagnostic {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final AtomicBoolean RUNNING = new AtomicBoolean();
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
            Vec3 low = new Vec3(x - 12.0, y - 3.0, z - 12.0);
            Vec3 high = new Vec3(x + 12.0, y + 7.0, z + 12.0);
            long captureStarted = System.nanoTime();
            var snapshot = FrequencyMaterialWorldSnapshot.builder(level).includeBounds(low, high).build();
            long captureEnded = System.nanoTime();
            var geometry = WaveMaterialGeometry.capture(snapshot, x - 4, y - 2, z - 4, x + 4, y + 6, z + 4);
            var resolver = new MinecraftWaveMediumResolver(new WaveMedium(343.0, 1.0, 0.0),
                    Map.of(FrequencyMaterialClassifier.STONE, new WaveMedium(3000.0, 3.0, 0.0),
                            FrequencyMaterialClassifier.METAL, new WaveMedium(3000.0, 6.0, 0.0)), List.of());
            var surfaces = geometry.reflectionSurfaces(resolver, FREQUENCY);
            long geometryEnded = System.nanoTime();
            int maxPaths = FrequencyMaterialConfig.maxPropagationPaths();
            var tx = points(size, x + 0.5, origin.y + 0.5, z + 0.5, spread, 193L);
            var rx = points(size, x + 0.5, origin.y + 0.5, z + 0.5, spread, 397L);
            LOGGER.info(String.format(Locale.ROOT,
                    "[SPECTRA-WAVE-MATERIAL] CAPTURE tx=%d rx=%d spread=%.2f maxPaths=%d captureMainMs=%.3f geometryMainMs=%.3f totalCaptureMainMs=%.3f surfaces=%d interfaces=%d missingGeometryCells=%d cells=%d loadedOnly=true sable=false",
                    size, size, spread, maxPaths, (captureEnded - captureStarted) * 1.0e-6, (geometryEnded - captureEnded) * 1.0e-6,
                    (System.nanoTime() - mainStarted) * 1.0e-6, surfaces.size(), geometry.interfaces().size(), geometry.missingCells(), geometry.cells()));
            Thread.ofPlatform().daemon().name("spectra-wave-material-benchmark").start(() -> {
                try {
                    long planeStarted = System.nanoTime();
                    var prepared = WavePathSolver.prepareSurfaces(surfaces);
                    LOGGER.info(String.format(Locale.ROOT, "[SPECTRA-WAVE-MATERIAL] PLANES planes=%d planePrepareMs=%.3f", prepared.planeCount(), (System.nanoTime() - planeStarted) * 1.0e-6));
                    long proofStarted = System.nanoTime();
                    boolean zeroDirectLoss = zeroLossBounds(snapshot, tx, rx);
                    LOGGER.info(String.format(Locale.ROOT, "[SPECTRA-WAVE-MATERIAL] AIR_PROOF zeroDirectLoss=%b proofWorkerMs=%.3f", zeroDirectLoss, (System.nanoTime() - proofStarted) * 1.0e-6));
                    long reflectionProofStarted = System.nanoTime();
                    var reflectionRegion = zeroDirectLoss && maxPaths > 1 && prepared.planeCount() > 0 ? reflectionRegion(snapshot, tx, rx) : null;
                    LOGGER.info(String.format(Locale.ROOT, "[SPECTRA-WAVE-MATERIAL] REFLECTION_PROOF region=%s proofWorkerMs=%.3f", reflectionRegion, (System.nanoTime() - reflectionProofStarted) * 1.0e-6));
                    if (reflectionRegion != null) verifyReflectionProof(snapshot, reflectionRegion, prepared, tx, rx, maxPaths);
                    WavePathMaterialBatchBenchmark.run(prepared, tx, rx, FREQUENCY, SPEED, maxPaths, WORKERS,
                            () -> transmission(snapshot), zeroDirectLoss, reflectionRegion, message -> LOGGER.info(message));
                    LOGGER.info("[SPECTRA-WAVE-MATERIAL] PROFILE replay=true mode=adaptive directPrecomputed=true "
                            + WavePathMaterialBatchBenchmark.profileReplay(prepared, tx, rx, FREQUENCY, SPEED, maxPaths, transmission(snapshot)));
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
                    if (revision != FrequencyMaterialRules.revision()) LOGGER.warn("[SPECTRA-WAVE-MATERIAL] INVALID material rules changed during benchmark");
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

    private static boolean zeroLossBounds(FrequencyMaterialWorldSnapshot snapshot, WavePathGeometry.Point[] tx, WavePathGeometry.Point[] rx) {
        var lookup = FrequencyMaterialRules.frequencyLossLookup(FREQUENCY);
        if ((lookup == null ? snapshot.airLoss() : lookup.airLoss(snapshot.airLoss())) != 0.0 || (lookup == null ? snapshot.effectiveAirLoss() : lookup.airLoss(snapshot.effectiveAirLoss())) != 0.0) return false;
        double minX = Double.POSITIVE_INFINITY, minY = minX, minZ = minX;
        double maxX = Double.NEGATIVE_INFINITY, maxY = maxX, maxZ = maxX;
        for (var endpoints : new WavePathGeometry.Point[][]{tx, rx}) {
            for (var point : endpoints) {
                minX = Math.min(minX, point.x()); minY = Math.min(minY, point.y()); minZ = Math.min(minZ, point.z());
                maxX = Math.max(maxX, point.x()); maxY = Math.max(maxY, point.y()); maxZ = Math.max(maxZ, point.z());
            }
        }
        int x0 = (int) Math.floor(Math.nextDown(minX)), x1 = (int) Math.floor(Math.nextUp(maxX));
        int y0 = (int) Math.floor(Math.nextDown(minY)), y1 = (int) Math.floor(Math.nextUp(maxY));
        int z0 = (int) Math.floor(Math.nextDown(minZ)), z1 = (int) Math.floor(Math.nextUp(maxZ));
        if (y0 < snapshot.minY() || y1 >= snapshot.maxY()) return false;
        if ((long) (x1 - x0 + 1) * (y1 - y0 + 1) * (z1 - z0 + 1) > 8192L) return false;
        try {
            for (int x = x0; x <= x1; x++) for (int z = z0; z <= z1; z++) {
                var chunk = snapshot.chunk(x >> 4, z >> 4);
                if (!chunk.loaded()) return false;
                for (int y = y0; y <= y1; y++) {
                    int sectionIndex = (y >> 4) - (snapshot.minY() >> 4);
                    if (snapshot.skipAir() && chunk.onlyAir(sectionIndex)) continue;
                    var section = chunk.section(sectionIndex);
                    if (section == null) return false;
                    var cell = section.cell(x & 15, y & 15, z & 15);
                    if (cell == null || (lookup == null ? cell.lossDbPerMeter() : lookup.loss(cell.profileIndex(), cell.lossDbPerMeter())) != 0.0) return false;
                }
            }
        } catch (IllegalStateException exception) {
            return false;
        }
        return true;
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
        var lookup = FrequencyMaterialRules.frequencyLossLookup(FREQUENCY);
        if ((lookup == null ? snapshot.airLoss() : lookup.airLoss(snapshot.airLoss())) != 0.0 || (lookup == null ? snapshot.effectiveAirLoss() : lookup.airLoss(snapshot.effectiveAirLoss())) != 0.0) return null;
        return WaveLosslessRegion.expand(tx, rx, (x, y, z) -> {
            if (y < snapshot.minY() || y >= snapshot.maxY()) return -1;
            try {
                var chunk = snapshot.chunk(x >> 4, z >> 4);
                if (!chunk.loaded()) return -1;
                int index = (y >> 4) - (snapshot.minY() >> 4);
                if (snapshot.skipAir() && chunk.onlyAir(index)) return 0;
                var section = chunk.section(index);
                if (section == null) return -1;
                var cell = section.cell(x & 15, y & 15, z & 15);
                if (cell == null) return -1;
                double loss = lookup == null ? cell.lossDbPerMeter() : lookup.loss(cell.profileIndex(), cell.lossDbPerMeter());
                return loss == 0.0 ? 0 : Double.isFinite(loss) && loss > 0.0 ? 1 : -1;
            } catch (IllegalStateException exception) {
                return -1;
            }
        });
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