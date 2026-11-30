package com.krimzik.spectra.api.material;

import com.krimzik.spectra.math.WavePathGeometry;
import com.krimzik.spectra.math.WavePathSolver;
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

@EventBusSubscriber(modid = "spectra")
public final class WavePathWorldDiagnostic {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final double FREQUENCY = 915_000_000.0;
    private static final double SPEED = 299_792_458.0;
    private static final int SAMPLES = 64;
    private static volatile double checksum;

    private WavePathWorldDiagnostic() {}

    @SubscribeEvent
    public static void register(RegisterCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("spectra_profile_waves")
                .requires(source -> source.hasPermission(2))
                .executes(context -> run(context.getSource().getLevel(), context.getSource().getPosition(), context.getSource())));
    }

    private static WavePathGeometry.Point point(Vec3 value) {
        return new WavePathGeometry.Point(value.x, value.y, value.z);
    }

    private static int run(ServerLevel level, Vec3 origin, net.minecraft.commands.CommandSourceStack source) {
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
        double surfaceMs = (System.nanoTime() - surfaceStarted) * 1.0e-6;

        if (surfaces.isEmpty()) {
            source.sendFailure(Component.literal("No nearby solid surfaces. Stand above loaded terrain and retry."));
            return 0;
        }

        long planeStarted = System.nanoTime();
        var preparedSurfaces = WavePathSolver.prepareSurfaces(surfaces);
        double planeMs = (System.nanoTime() - planeStarted) * 1.0e-6;

        var frequencyLoss = FrequencyMaterialRules.frequencyLossLookup(FREQUENCY);
        WavePathSolver.PathTransmission transmission = (from, to) -> FrequencyMaterialAttenuation.factorSnapshotFrequency(snapshot, from.x(), from.y(), from.z(), to.x(), to.y(), to.z(), frequencyLoss);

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

        LOGGER.info(String.format(Locale.ROOT, "[SPECTRA-WAVES] WORLD_SNAPSHOT captureMs=%.3f surfacesScanMs=%.3f planeBuildMs=%.3f surfaces=%d planes=%d samplePairs=%d loadedOnly=true surfaceCoefficients=diagnostic", snapshotMs, surfaceMs, planeMs, surfaces.size(), preparedSurfaces.planeCount(), SAMPLES));
        LOGGER.info(String.format(Locale.ROOT, "[SPECTRA-WAVES] COMPARISON maxPaths=%d directMs=%.3f multipathMs=%.3f directUsPerPair=%.3f multipathUsPerPair=%.3f directP95Us=%.3f multipathP95Us=%.3f directWorstUs=%.3f multipathWorstUs=%.3f directAllocatedB=%d multipathAllocatedB=%d directValid=%d multipathValid=%d directPaths=%d multipathPaths=%d directMissing=%d multipathMissing=%d", maxPaths, times[0], times[1], 1000.0 * times[0] / SAMPLES, 1000.0 * times[1] / SAMPLES, p95Nanos[0] * 1.0e-3, p95Nanos[1] * 1.0e-3, worstNanos[0] * 1.0e-3, worstNanos[1] * 1.0e-3, allocatedBytes[0], allocatedBytes[1], valid[0], valid[1], totalPaths[0], totalPaths[1], missing[0], missing[1]));
        source.sendSuccess(() -> Component.literal("Wave path profile complete. Results in latest.log."), false);
        return 1;
    }
}