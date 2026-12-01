package com.krimzik.spectra.api.material;

import com.krimzik.spectra.math.WavePathGeometry;
import com.krimzik.spectra.math.WavePathSolver;
import com.krimzik.spectra.propagation.WaveMedium;
import com.mojang.logging.LogUtils;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import org.slf4j.Logger;

import java.lang.management.ManagementFactory;
import com.sun.management.ThreadMXBean;
import java.util.Arrays;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

@EventBusSubscriber(modid = "spectra")
public final class WavePathWorldDiagnostic {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final double FREQUENCY = 915_000_000.0;
    private static final double SPEED = 299_792_458.0;
    private static final int SAMPLES = 64;
    private static final int WARMUP_ROUNDS = 8;
    private static final int MEASURE_ROUNDS = 16;
    private static volatile double checksum;

    private WavePathWorldDiagnostic() {}

    @SubscribeEvent
    public static void register(RegisterCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("spectra_profile_waves")
                .requires(source -> source.hasPermission(2))
                .executes(context -> run(context.getSource().getLevel(), context.getSource().getPosition(), context.getSource(), false, 0))
                .then(Commands.literal("geometry")
                        .executes(context -> run(context.getSource().getLevel(), context.getSource().getPosition(), context.getSource(), true, 0))
                        .then(Commands.literal("compare").executes(context -> run(context.getSource().getLevel(), context.getSource().getPosition(), context.getSource(), true, 1)))
                        .then(Commands.literal("reuse").executes(context -> run(context.getSource().getLevel(), context.getSource().getPosition(), context.getSource(), true, 2)))));
    }

    private static WavePathGeometry.Point point(Vec3 value) {
        return new WavePathGeometry.Point(value.x, value.y, value.z);
    }

    private static int run(ServerLevel level, Vec3 origin, net.minecraft.commands.CommandSourceStack source, boolean geometryMode, int comparisonMode) {
        if (!level.getServer().isSameThread()) {
            throw new IllegalStateException("Wave profiling must start on the server thread");
        }

        double floorY = Math.floor(origin.y) - 1.0;
        Vec3 low = new Vec3(Math.floor(origin.x) - 12.0, floorY - 3.0, Math.floor(origin.z) - 12.0);
        Vec3 high = new Vec3(Math.floor(origin.x) + 12.0, floorY + 7.0, Math.floor(origin.z) + 12.0);

        long snapshotStarted = System.nanoTime();
        FrequencyMaterialWorldSnapshot snapshot;
        try {
            snapshot = FrequencyMaterialWorldSnapshot.builder(level).includeBounds(low, high).build();
        } catch (RuntimeException exception) {
            LOGGER.warn("[SPECTRA-WAVES] Snapshot capture failed", exception);
            source.sendFailure(Component.literal("Wave snapshot unavailable. Check latest.log."));
            return 0;
        }
        double snapshotMs = (System.nanoTime() - snapshotStarted) * 1.0e-6;

        int x0 = (int) Math.floor(origin.x);
        int y0 = (int) floorY;
        int z0 = (int) Math.floor(origin.z);
        List<WavePathSolver.Surface> surfaces = new ArrayList<>();
        long surfaceStarted = System.nanoTime();
        int interfaceCount = 0;
        int geometryCells = 0;
        int missingCells = 0;
        if (geometryMode) {
            var geometry = WaveMaterialGeometry.capture(snapshot, x0 - 4, y0 - 2, z0 - 4, x0 + 4, y0 + 6, z0 + 4);
            var resolver = new MinecraftWaveMediumResolver(new WaveMedium(343.0, 1.0, 0.0), Map.of(FrequencyMaterialClassifier.STONE, new WaveMedium(3000.0, 3.0, 0.0), FrequencyMaterialClassifier.METAL, new WaveMedium(3000.0, 6.0, 0.0)), List.of());
            surfaces = geometry.reflectionSurfaces(resolver, FREQUENCY);
            interfaceCount = geometry.interfaces().size();
            geometryCells = geometry.cells();
            missingCells = geometry.missingCells();
        } else {
            for (int dx = -4; dx <= 4; dx++) {
                for (int dz = -4; dz <= 4; dz++) {
                    int x = x0 + dx;
                    int z = z0 + dz;
                    LevelChunk chunk = level.getChunkSource().getChunkNow(x >> 4, z >> 4);
                    if (chunk == null) continue;
                    BlockPos pos = new BlockPos(x, y0, z);
                    var state = chunk.getBlockState(pos);
                    if (state.isAir()) continue;
                    var material = FrequencyMaterialClassifier.classify(state);
                    if (material.equals(FrequencyMaterialClassifier.AIR) || material.equals(FrequencyMaterialClassifier.WATER)) continue;
                    double coefficient = material.equals(FrequencyMaterialClassifier.METAL) ? 0.8 : 0.6;
                    surfaces.add(new WavePathSolver.Surface(new WavePathGeometry.Point(x + 0.5, y0 + 1.0, z + 0.5), new WavePathGeometry.Point(0.0, 1.0, 0.0), new WavePathGeometry.Point(1.0, 0.0, 0.0), new WavePathGeometry.Point(0.0, 0.0, 1.0), 0.5, 0.5, coefficient));
                }
            }
        }
        double surfaceMs = (System.nanoTime() - surfaceStarted) * 1.0e-6;

        if (surfaces.isEmpty() && !geometryMode) {
            source.sendFailure(Component.literal("No nearby solid surfaces. Stand above loaded terrain and retry."));
            return 0;
        }

        long planeStarted = System.nanoTime();
        var preparedSurfaces = WavePathSolver.prepareSurfaces(surfaces);
        double planeMs = (System.nanoTime() - planeStarted) * 1.0e-6;

        var frequencyLoss = FrequencyMaterialRules.frequencyLossLookup(FREQUENCY);
        WavePathSolver.PathTransmission transmission = transmission(snapshot, frequencyLoss, false);

        WavePathGeometry.Point[] tx = new WavePathGeometry.Point[SAMPLES];
        WavePathGeometry.Point[] rx = new WavePathGeometry.Point[SAMPLES];
        double y = floorY + 3.5;
        for (int i = 0; i < SAMPLES; i++) {
            tx[i] = new WavePathGeometry.Point(x0 - 3.5 + (i & 3), y, z0 - 3.5 + ((i >> 2) & 3));
            rx[i] = new WavePathGeometry.Point(x0 + 1.5 + ((i >> 4) & 3), y, z0 + 1.5 + ((i >> 1) & 3));
        }

        int maxPaths = FrequencyMaterialConfig.maxPropagationPaths();
        double[] times = new double[2];
        int[] valid = new int[2];
        int[] totalPaths = new int[2];
        int[] missing = new int[2];
        int[] noArrival = new int[2];
        long[] allocatedBytes = new long[2];
        long[] worstNanos = new long[2];
        long[] p95Nanos = new long[2];
        ThreadMXBean allocationBean = ManagementFactory.getThreadMXBean() instanceof ThreadMXBean bean && bean.isThreadAllocatedMemorySupported() ? bean : null;
        long threadId = Thread.currentThread().threadId();
        double sum = 0.0;
        for (int mode = 0; mode < 2; mode++) {
            int pathLimit = mode == 0 ? 1 : maxPaths;
            WavePathSolver.beginProfiling(1);
            long[] sampleNanos = new long[SAMPLES];
            long allocatedBefore = allocationBean == null ? -1L : allocationBean.getThreadAllocatedBytes(threadId);
            long started = System.nanoTime();
            for (int i = 0; i < SAMPLES; i++) {
                long pairStarted = System.nanoTime();
                WavePathSolver.Result result = WavePathSolver.evaluatePrepared(tx[i], rx[i], FREQUENCY, SPEED, 1.0, 0.0, pathLimit, preparedSurfaces, transmission);
                sampleNanos[i] = System.nanoTime() - pairStarted;
                if (Double.isFinite(result.amplitude())) {
                    if (result.paths() == 0) noArrival[mode]++;
                    valid[mode]++;
                    totalPaths[mode] += result.paths();
                    sum += result.amplitude();
                } else {
                    missing[mode]++;
                }
            }
            times[mode] = (System.nanoTime() - started) * 1.0e-6;
            allocatedBytes[mode] = allocatedBefore < 0L ? -1L : allocationBean.getThreadAllocatedBytes(threadId) - allocatedBefore;
            Arrays.sort(sampleNanos);
            p95Nanos[mode] = sampleNanos[(SAMPLES * 95 + 99) / 100 - 1];
            worstNanos[mode] = sampleNanos[SAMPLES - 1];
            LOGGER.info("[SPECTRA-WAVES] SOLVER mode={} maxPaths={} {}", mode == 0 ? "direct" : "configured", pathLimit, WavePathSolver.endProfiling());
        }
        checksum = sum;

        LOGGER.info(String.format(Locale.ROOT, "[SPECTRA-WAVES] WORLD_SNAPSHOT captureMs=%.3f surfacesScanMs=%.3f planeBuildMs=%.3f surfaces=%d planes=%d samplePairs=%d loadedOnly=true surfaceCoefficients=%s geometryCells=%d missingGeometryCells=%d interfaces=%d", snapshotMs, surfaceMs, planeMs, surfaces.size(), preparedSurfaces.planeCount(), SAMPLES, geometryMode ? "material_impedance" : "diagnostic", geometryCells, missingCells, interfaceCount));
        LOGGER.info(String.format(Locale.ROOT, "[SPECTRA-WAVES] COMPARISON maxPaths=%d directMs=%.3f multipathMs=%.3f directUsPerPair=%.3f multipathUsPerPair=%.3f directP95Us=%.3f multipathP95Us=%.3f directWorstUs=%.3f multipathWorstUs=%.3f directAllocatedB=%d multipathAllocatedB=%d directValid=%d multipathValid=%d directPaths=%d multipathPaths=%d directMissing=%d multipathMissing=%d directNoArrival=%d multipathNoArrival=%d", maxPaths, times[0], times[1], 1000.0 * times[0] / SAMPLES, 1000.0 * times[1] / SAMPLES, p95Nanos[0] * 1.0e-3, p95Nanos[1] * 1.0e-3, worstNanos[0] * 1.0e-3, worstNanos[1] * 1.0e-3, allocatedBytes[0], allocatedBytes[1], valid[0], valid[1], totalPaths[0], totalPaths[1], missing[0], missing[1], noArrival[0], noArrival[1]));
        for (int mode = 0; mode < 2; mode++) {
            int pathLimit = mode == 0 ? 1 : maxPaths;
            var stats = FrequencyMaterialAttenuation.beginTraversalStats();
            double replaySum = 0.0;
            try {
                for (int i = 0; i < SAMPLES; i++) {
                    var result = WavePathSolver.evaluatePrepared(tx[i], rx[i], FREQUENCY, SPEED, 1.0, 0.0, pathLimit, preparedSurfaces, transmission);
                    if (Double.isFinite(result.amplitude())) replaySum += result.amplitude();
                }
            } finally {
                FrequencyMaterialAttenuation.endTraversalStats();
            }
            checksum += replaySum;
            LOGGER.info(String.format(Locale.ROOT,
                    "[SPECTRA-WAVES] TRAVERSAL mode=%s maxPaths=%d samplePairs=%d replay=true %s scannerUs=%.3f chunkSectionUs=%.3f gridPreparationUs=%.3f gridLookupUs=%.3f boundaryUs=%.3f attenuationUs=%.3f",
                    mode == 0 ? "direct" : "configured", pathLimit, SAMPLES, stats,
                    stats.scannerNanos * 1.0e-3, stats.chunkSectionNanos * 1.0e-3,
                    stats.gridPreparationNanos * 1.0e-3, stats.gridLookupNanos * 1.0e-3,
                    stats.boundaryNanos * 1.0e-3, stats.attenuationNanos * 1.0e-3));
        }
        if (comparisonMode == 1) {
            compareRegions(tx, rx, preparedSurfaces, maxPaths, transmission, transmission(snapshot, frequencyLoss, true));
        } else if (comparisonMode == 2) {
            compareDirectReuse(tx, rx, preparedSurfaces, maxPaths, transmission);
        }
        source.sendSuccess(() -> Component.literal("Wave path profile complete. Results in latest.log."), false);
        return 1;
    }

    private static WavePathSolver.PathTransmission transmission(FrequencyMaterialWorldSnapshot snapshot, FrequencyMaterialRules.FrequencyLossLookup frequencyLoss, boolean adaptiveRegions) {
        return new WavePathSolver.PathTransmission() {
            @Override
            public double factor(WavePathGeometry.Point from, WavePathGeometry.Point to) {
                return factor(from, to, Double.NaN);
            }

            @Override
            public double factor(WavePathGeometry.Point from, WavePathGeometry.Point to, double distance) {
                return FrequencyMaterialAttenuation.waveAmplitudeFactor(FrequencyMaterialAttenuation.snapshotWaveLossDb(snapshot,
                        from.x(), from.y(), from.z(), to.x(), to.y(), to.z(), distance, frequencyLoss, adaptiveRegions));
            }

            @Override
            public double reflectedFactor(WavePathGeometry.Point from, double bounceX, double bounceY, double bounceZ, WavePathGeometry.Point to, double firstDistance, double secondDistance) {
                return FrequencyMaterialAttenuation.factorSnapshotWavePath(snapshot, from.x(), from.y(), from.z(), bounceX, bounceY, bounceZ, to.x(), to.y(), to.z(), firstDistance, secondDistance, frequencyLoss, adaptiveRegions);
            }
        };
    }

    private static void compareRegions(WavePathGeometry.Point[] tx, WavePathGeometry.Point[] rx, WavePathSolver.PreparedSurfaces surfaces, int maxPaths, WavePathSolver.PathTransmission baseline, WavePathSolver.PathTransmission adaptive) {
        int mismatches = 0;
        double maxAmplitudeError = 0.0;
        for (int i = 0; i < tx.length; i++) {
            var a = WavePathSolver.evaluatePrepared(tx[i], rx[i], FREQUENCY, SPEED, 1.0, 0.0, maxPaths, surfaces, baseline);
            var b = WavePathSolver.evaluatePrepared(tx[i], rx[i], FREQUENCY, SPEED, 1.0, 0.0, maxPaths, surfaces, adaptive);
            if (!equivalent(a, b)) mismatches++;
            if (Double.isFinite(a.amplitude()) && Double.isFinite(b.amplitude())) {
                maxAmplitudeError = Math.max(maxAmplitudeError, Math.abs(a.amplitude() - b.amplitude()));
            }
        }
        for (int round = 0; round < WARMUP_ROUNDS; round++) {
            if ((round & 1) == 0) {
                measureRegions(tx, rx, surfaces, maxPaths, baseline);
                measureRegions(tx, rx, surfaces, maxPaths, adaptive);
            } else {
                measureRegions(tx, rx, surfaces, maxPaths, adaptive);
                measureRegions(tx, rx, surfaces, maxPaths, baseline);
            }
        }
        long[] baselineNanos = new long[MEASURE_ROUNDS];
        long[] adaptiveNanos = new long[MEASURE_ROUNDS];
        for (int round = 0; round < MEASURE_ROUNDS; round++) {
            if ((round & 1) == 0) {
                baselineNanos[round] = measureRegions(tx, rx, surfaces, maxPaths, baseline);
                adaptiveNanos[round] = measureRegions(tx, rx, surfaces, maxPaths, adaptive);
            } else {
                adaptiveNanos[round] = measureRegions(tx, rx, surfaces, maxPaths, adaptive);
                baselineNanos[round] = measureRegions(tx, rx, surfaces, maxPaths, baseline);
            }
        }
        Arrays.sort(baselineNanos);
        Arrays.sort(adaptiveNanos);
        double baselineUs = median(baselineNanos) * 1.0e-3 / tx.length;
        double adaptiveUs = median(adaptiveNanos) * 1.0e-3 / tx.length;
        LOGGER.info(String.format(Locale.ROOT, "[SPECTRA-WAVES] REGION_COMPARISON maxPaths=%d shortSegmentMeters=8 warmupPairsPerMode=%d measuredPairsPerMode=%d baselineMedianUsPerPair=%.3f adaptiveMedianUsPerPair=%.3f baselineP95BatchUsPerPair=%.3f adaptiveP95BatchUsPerPair=%.3f mismatches=%d maxAmplitudeError=%.12g stageProfiling=false", maxPaths, WARMUP_ROUNDS * tx.length, MEASURE_ROUNDS * tx.length, baselineUs, adaptiveUs, baselineNanos[(MEASURE_ROUNDS * 95 + 99) / 100 - 1] * 1.0e-3 / tx.length, adaptiveNanos[(MEASURE_ROUNDS * 95 + 99) / 100 - 1] * 1.0e-3 / tx.length, mismatches, maxAmplitudeError));
        for (int mode = 0; mode < 2; mode++) {
            var stats = FrequencyMaterialAttenuation.beginTraversalStats();
            try {
                measureRegions(tx, rx, surfaces, maxPaths, mode == 0 ? baseline : adaptive);
            } finally {
                FrequencyMaterialAttenuation.endTraversalStats();
            }
            LOGGER.info("[SPECTRA-WAVES] REGION_TRAVERSAL mode={} samplePairs={} {}", mode == 0 ? "baseline" : "adaptive", tx.length, stats);
        }
    }

    private static long measureRegions(WavePathGeometry.Point[] tx, WavePathGeometry.Point[] rx, WavePathSolver.PreparedSurfaces surfaces, int maxPaths, WavePathSolver.PathTransmission transmission) {
        double sum = 0.0;
        long started = System.nanoTime();
        for (int i = 0; i < tx.length; i++) {
            var result = WavePathSolver.evaluatePrepared(tx[i], rx[i], FREQUENCY, SPEED, 1.0, 0.0, maxPaths, surfaces, transmission);
            if (Double.isFinite(result.amplitude())) sum += result.amplitude();
        }
        long elapsed = System.nanoTime() - started;
        checksum += sum;
        return elapsed;
    }

    private static void compareDirectReuse(WavePathGeometry.Point[] tx, WavePathGeometry.Point[] rx, WavePathSolver.PreparedSurfaces surfaces, int maxPaths, WavePathSolver.PathTransmission transmission) {
        double[] amplitudes = new double[tx.length];
        double[] delays = new double[tx.length];
        long started = System.nanoTime();
        for (int i = 0; i < tx.length; i++) {
            double distance = tx[i].distanceTo(rx[i]);
            double factor = transmission.factor(tx[i], rx[i], distance);
            amplitudes[i] = Double.isFinite(factor) && factor >= 0.0 && factor <= 1.0 ? factor / Math.max(1.0, distance) : Double.NaN;
            delays[i] = distance / SPEED;
        }
        double preparationUs = (System.nanoTime() - started) * 1.0e-3;
        int mismatches = 0;
        for (int i = 0; i < tx.length; i++) {
            var baseline = WavePathSolver.evaluatePrepared(tx[i], rx[i], FREQUENCY, SPEED, 1.0, 0.0, maxPaths, surfaces, transmission);
            var reused = WavePathSolver.evaluatePreparedWithDirectArrival(tx[i], rx[i], FREQUENCY, SPEED, 1.0, 0.0,
                    maxPaths, surfaces, transmission, amplitudes[i], delays[i]);
            if (!equivalent(baseline, reused)) mismatches++;
        }
        long[][] nanos = new long[2][MEASURE_ROUNDS];
        for (int round = 0; round < WARMUP_ROUNDS + MEASURE_ROUNDS; round++) {
            for (int order = 0; order < 2; order++) {
                int mode = (round + order) & 1;
                long elapsed = mode == 0 ? measureRegions(tx, rx, surfaces, maxPaths, transmission) : measureDirectReuse(tx, rx, surfaces, maxPaths, transmission, amplitudes, delays);
                if (round >= WARMUP_ROUNDS) nanos[mode][round - WARMUP_ROUNDS] = elapsed;
            }
        }
        Arrays.sort(nanos[0]);
        Arrays.sort(nanos[1]);
        LOGGER.info(String.format(Locale.ROOT,
                "[SPECTRA-WAVES] DIRECT_REUSE_COMPARISON maxPaths=%d warmupPairsPerMode=%d measuredPairsPerMode=%d directPreparationUs=%.3f baselineMedianUsPerPair=%.3f reuseMedianUsPerPair=%.3f baselineP95BatchUsPerPair=%.3f reuseP95BatchUsPerPair=%.3f mismatches=%d stageProfiling=false reuseExcludesDirectPreparation=true",
                maxPaths, WARMUP_ROUNDS * tx.length, MEASURE_ROUNDS * tx.length, preparationUs,
                median(nanos[0]) * 1.0e-3 / tx.length, median(nanos[1]) * 1.0e-3 / tx.length,
                nanos[0][(MEASURE_ROUNDS * 95 + 99) / 100 - 1] * 1.0e-3 / tx.length,
                nanos[1][(MEASURE_ROUNDS * 95 + 99) / 100 - 1] * 1.0e-3 / tx.length, mismatches));
        var stats = FrequencyMaterialAttenuation.beginTraversalStats();
        try {
            measureDirectReuse(tx, rx, surfaces, maxPaths, transmission, amplitudes, delays);
        } finally {
            FrequencyMaterialAttenuation.endTraversalStats();
        }
        LOGGER.info("[SPECTRA-WAVES] DIRECT_REUSE_TRAVERSAL samplePairs={} {}", tx.length, stats);
    }

    private static long measureDirectReuse(WavePathGeometry.Point[] tx, WavePathGeometry.Point[] rx, WavePathSolver.PreparedSurfaces surfaces, int maxPaths, WavePathSolver.PathTransmission transmission, double[] amplitudes, double[] delays) {
        double sum = 0.0;
        long started = System.nanoTime();
        for (int i = 0; i < tx.length; i++) {
            var result = WavePathSolver.evaluatePreparedWithDirectArrival(tx[i], rx[i], FREQUENCY, SPEED, 1.0, 0.0, maxPaths, surfaces, transmission, amplitudes[i], delays[i]);
            if (Double.isFinite(result.amplitude())) sum += result.amplitude();
        }
        long elapsed = System.nanoTime() - started;
        checksum += sum;
        return elapsed;
    }

    private static double median(long[] values) {
        return (values[values.length / 2 - 1] + values[values.length / 2]) * 0.5;
    }

    private static boolean equivalent(WavePathSolver.Result a, WavePathSolver.Result b) {
        if (a.paths() != b.paths()) return false;
        if (!Double.isFinite(a.amplitude()) || !Double.isFinite(b.amplitude())) {
            return Double.compare(a.amplitude(), b.amplitude()) == 0 && Double.compare(a.power(), b.power()) == 0 && Double.compare(a.phaseRadians(), b.phaseRadians()) == 0;
        }
        double scale = Math.max(1.0e-12, Math.max(a.amplitude(), b.amplitude()));
        double real = a.amplitude() * Math.cos(a.phaseRadians()) - b.amplitude() * Math.cos(b.phaseRadians());
        double imaginary = a.amplitude() * Math.sin(a.phaseRadians()) - b.amplitude() * Math.sin(b.phaseRadians());
        return Math.hypot(real, imaginary) <= 1.0e-9 * scale && Math.abs(a.power() - b.power()) <= 1.0e-9 * Math.max(1.0e-24, Math.max(a.power(), b.power()));
    }
}