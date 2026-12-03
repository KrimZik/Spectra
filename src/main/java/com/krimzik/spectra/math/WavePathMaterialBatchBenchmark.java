package com.krimzik.spectra.math;

import com.sun.management.ThreadMXBean;

import java.lang.management.ManagementFactory;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import java.util.function.Supplier;

public final class WavePathMaterialBatchBenchmark {
    private static final int TILE_ROWS = 16;
    private static final int ROUNDS = 3;
    private static final String[] MODES = {"reference", "regionalDominance", "regionalCertified", "regionalSpecialized"};
    private static final ThreadMXBean ALLOCATIONS = ManagementFactory.getThreadMXBean() instanceof ThreadMXBean bean && bean.isThreadAllocatedMemorySupported() && bean.isThreadAllocatedMemoryEnabled() ? bean : null;

    private WavePathMaterialBatchBenchmark() {}

    public static void run(WavePathSolver.PreparedSurfaces surfaces, WavePathGeometry.Point[] transmitters, WavePathGeometry.Point[] receivers, double frequency, double speed, int maxPaths, int workers, Supplier<WavePathSolver.PathTransmission> transmissionFactory, Consumer<String> logger) throws Exception {
        run(surfaces, transmitters, receivers, frequency, speed, maxPaths, workers, transmissionFactory, false, logger);
    }

    public static void run(WavePathSolver.PreparedSurfaces surfaces, WavePathGeometry.Point[] transmitters, WavePathGeometry.Point[] receivers, double frequency, double speed, int maxPaths, int workers, Supplier<WavePathSolver.PathTransmission> transmissionFactory, boolean zeroDirectLoss, Consumer<String> logger) throws Exception {
        run(surfaces, transmitters, receivers, frequency, speed, maxPaths, workers, transmissionFactory, zeroDirectLoss, null, logger);
    }

    public static void run(WavePathSolver.PreparedSurfaces surfaces, WavePathGeometry.Point[] transmitters, WavePathGeometry.Point[] receivers, double frequency, double speed, int maxPaths, int workers, Supplier<WavePathSolver.PathTransmission> transmissionFactory, boolean zeroDirectLoss, WaveLosslessRegion reflectionRegion, Consumer<String> logger) throws Exception {
        if (transmitters.length == 0 || receivers.length == 0 || workers < 1 || workers > 6 || maxPaths < 1 || maxPaths > 8) {
            throw new IllegalArgumentException("Invalid wave material benchmark dimensions");
        }
        boolean shareGeometry = maxPaths > 1 && surfaces.planeCount() > 0;
        int modes = MODES.length;
        boolean accelerateReflection = zeroDirectLoss && shareGeometry && reflectionRegion != null;
        long pairs = (long) transmitters.length * receivers.length;
        ThreadLocal<WavePathSolver.PathTransmission> transmission = ThreadLocal.withInitial(transmissionFactory);
        ThreadLocal<WavePathSolver.PathTransmission> accelerated = ThreadLocal.withInitial(() -> new LosslessTransmission(transmission.get(), reflectionRegion));
        try (ExecutorService executor = Executors.newFixedThreadPool(workers, Thread.ofPlatform().daemon().name("spectra-wave-bench-", 0).factory())) {
            var warmTx = Arrays.copyOf(transmitters, Math.min(64, transmitters.length));
            var warmRx = Arrays.copyOf(receivers, Math.min(64, receivers.length));
            Workspace warm = new Workspace(warmTx, warmRx, frequency, speed, workers, modes, shareGeometry ? surfaces : null);
            for (int i = 0; i < 8; i++) {
                var result = runRound(executor, surfaces, warm, maxPaths, transmission, accelerated, zeroDirectLoss, accelerateReflection, i);
                if (result.mismatches != 0) throw new IllegalStateException("Material batch warmup diverged");
            }
            long setupStarted = System.nanoTime();
            Workspace workspace = new Workspace(transmitters, receivers, frequency, speed, workers, modes, shareGeometry ? surfaces : null);
            double workspaceMs = (System.nanoTime() - setupStarted) * 1.0e-6;
            logger.accept(String.format(Locale.ROOT, "[SPECTRA-WAVE-MATERIAL] WORKSPACE pairs=%d workers=%d modes=%d workspaceMs=%.3f outputBufferBytes=%d zeroDirectLoss=%b reflectedRegion=%s receiverGeometryBytes=%d", pairs, workers, modes, workspaceMs, workspace.outputBytes(), zeroDirectLoss, reflectionRegion, workspace.geometry == null ? 0L : workspace.geometry.bytes()));
            double[][] times = new double[modes][ROUNDS];
            for (int i = 0; i < ROUNDS; i++) {
                Round result = runRound(executor, surfaces, workspace, maxPaths, transmission, accelerated, zeroDirectLoss, accelerateReflection, i);
                for (int m = 0; m < modes; m++) {
                    times[m][i] = result.wall[m] * 1.0e-6;
                    logger.accept(String.format(Locale.ROOT, "[SPECTRA-WAVE-MATERIAL] ROUND round=%d mode=%s pairs=%d workers=%d maxPaths=%d wallMs=%.3f workerMs=%.3f prepareWorkerMs=%.3f directWorkerMs=%.3f solveWorkerMs=%.3f allocatedB=%d rejectedDirectPairs=%s reflectedBypasses=%d reflectedFallbacks=%d arrivals=%d mismatches=%d sharedReceiverPrepMs=%.3f reusableGeometryBytes=%d dominancePairs=%d dominanceRetries=%d dominanceSavedPlaneChecks=%d materialTraversal=snapshot", i + 1, workspace.modeName(m), pairs, workers, maxPaths, times[m][i], result.worker[m] * 1.0e-6, result.prepare[m] * 1.0e-6, result.direct[m] * 1.0e-6, result.solve[m] * 1.0e-6, ALLOCATIONS == null ? -1L : result.allocated[m], result.rejected[m] < 0 ? "unmeasured" : Long.toString(result.rejected[m]), result.bypassed[m], result.fallback[m], result.arrivals, result.mismatches, m > 0 ? result.receiverPrep * 1.0e-6 : 0.0, m > 0 ? workspace.geometryBytes() : 0L, result.pruned[m], result.retries[m], result.saved[m]));
                }
                if (result.mismatches != 0) throw new IllegalStateException("Material batch results diverged from the individual solver");
            }
            if (shareGeometry && pairs <= 2_000_000L && receivers.length <= 4096) {
                runSchedulingExperiments(executor, surfaces, transmitters, receivers, frequency, speed, maxPaths, workers, transmission, accelerated, zeroDirectLoss, accelerateReflection, logger);
            }
            for (int m = 0; m < modes; m++) Arrays.sort(times[m]);
            logger.accept(String.format(Locale.ROOT, "[SPECTRA-WAVE-MATERIAL] SUMMARY pairs=%d workers=%d referenceMedianWallMs=%.3f regionalDominanceMedianWallMs=%.3f regionalWallNsPerPair=%.2f regionalCertifiedMedianWallMs=%.3f regionalSpecializedMedianWallMs=%.3f tileRows=%d maxConcurrentTiles=%d zeroDirectLoss=%b materialTraversal=snapshot", pairs, workers, times[0][1], times[1][1], times[1][1] * 1.0e6 / pairs, times[2][1], times[3][1], TILE_ROWS, workers, zeroDirectLoss));
        }
    }

    public static void profileOptimizedReplay(WavePathSolver.PreparedSurfaces surfaces, WavePathGeometry.Point[] transmitters, WavePathGeometry.Point[] receivers, double frequency, double speed, int maxPaths, WavePathSolver.PathTransmission transmission, boolean zeroDirectLoss, WaveLosslessRegion reflectionRegion, Consumer<String> logger) {
        var tx = Arrays.copyOf(transmitters, Math.min(64, transmitters.length));
        var rx = Arrays.copyOf(receivers, Math.min(64, receivers.length));
        boolean shared = maxPaths > 1 && surfaces.planeCount() > 0;
        Workspace workspace = new Workspace(tx, rx, frequency, speed, 1, MODES.length, shared ? surfaces : null);
        if (shared) workspace.geometry.refresh();
        var material = zeroDirectLoss && shared && reflectionRegion != null ? new LosslessTransmission(transmission, reflectionRegion) : transmission;
        for (int mode = 1; mode < workspace.modes; mode++) {
            for (int warm = 0; warm < 4; warm++) for (Tile tile : workspace.tiles) tile.execute(mode, surfaces, maxPaths, material, zeroDirectLoss);
            long bypassed = 0, fallback = 0, saved = 0;
            String profile;
            WavePathSolver.beginProfiling(8);
            try {
                for (Tile tile : workspace.tiles) {
                    Work work = tile.execute(mode, surfaces, maxPaths, material, zeroDirectLoss);
                    bypassed += work.bypassed(); fallback += work.fallback(); saved += work.saved();
                }
            } finally {
                profile = WavePathSolver.endProfiling();
            }
            logger.accept("[SPECTRA-WAVE-MATERIAL] PROFILE replay=true mode=" + workspace.modeName(mode) + " pairs=" + (long) tx.length * rx.length + " zeroDirectLoss=" + zeroDirectLoss + " reflectedBypasses=" + bypassed + " reflectedFallbacks=" + fallback + " dominanceSavedPlaneChecks=" + saved + " " + profile);
        }
    }

    private static Round runRound(ExecutorService executor, WavePathSolver.PreparedSurfaces surfaces, Workspace workspace, int maxPaths, ThreadLocal<WavePathSolver.PathTransmission> transmission, ThreadLocal<WavePathSolver.PathTransmission> accelerated, boolean zeroDirectLoss, boolean accelerateReflection, int round) throws Exception {
        Round result = new Round(workspace.modes);
        if (workspace.geometry != null) {
            long started = System.nanoTime();
            workspace.geometry.refresh();
            result.receiverPrep = System.nanoTime() - started;
            for (int mode = 1; mode < workspace.modes; mode++) result.wall[mode] += result.receiverPrep;
        }
        for (int start = 0; start < workspace.tiles.length; start += workspace.workers) {
            int end = Math.min(start + workspace.workers, workspace.tiles.length);
            for (int step = 0; step < workspace.modes; step++) {
                int mode = (step + round) % workspace.modes;
                List<Callable<Work>> tasks = new ArrayList<>(end - start);
                for (int i = start; i < end; i++) {
                    Tile tile = workspace.tiles[i];
                    tasks.add(() -> tile.execute(mode, surfaces, maxPaths, mode != 0 && accelerateReflection ? accelerated.get() : transmission.get(), mode != 0 && zeroDirectLoss));
                }
                long started = System.nanoTime();
                var futures = executor.invokeAll(tasks);
                for (var future : futures) {
                    Work work = future.get();
                    result.worker[mode] += work.elapsed();
                    result.prepare[mode] += work.prepare();
                    result.direct[mode] += work.direct();
                    result.solve[mode] += work.solve();
                    result.allocated[mode] += work.allocated();
                    if (work.rejectedDirect() < 0) result.rejected[mode] = -1;
                    else result.rejected[mode] += work.rejectedDirect();
                    result.bypassed[mode] += work.bypassed();
                    result.fallback[mode] += work.fallback();
                    result.pruned[mode] += work.pruned();
                    result.retries[mode] += work.retries();
                    result.saved[mode] += work.saved();
                }
                result.wall[mode] += System.nanoTime() - started;
            }
            for (int i = start; i < end; i++) {
                Tile tile = workspace.tiles[i];
                var reference = tile.outputs[0];
                for (int j = 0; j < reference.paths.length; j++) {
                    result.arrivals += reference.paths[j];
                    for (int m = 1; m < workspace.modes; m++) {
                        var output = tile.outputs[m];
                        if (reference.paths[j] != output.paths[j] || !equal(reference.amplitude[j], output.amplitude[j]) || !equal(reference.phase[j], output.phase[j]) || !equal(reference.power[j], output.power[j])) result.mismatches++;
                    }
                }
            }
        }
        return result;
    }

    private static void runSchedulingExperiments(ExecutorService executor, WavePathSolver.PreparedSurfaces surfaces, WavePathGeometry.Point[] tx, WavePathGeometry.Point[] rx, double frequency, double speed, int maxPaths, int workers, ThreadLocal<WavePathSolver.PathTransmission> transmission, ThreadLocal<WavePathSolver.PathTransmission> accelerated, boolean zeroDirectLoss, boolean accelerateReflection, Consumer<String> logger) throws Exception {
        int tileCount = (tx.length + TILE_ROWS - 1) / TILE_ROWS;
        Tile[] reference = new Tile[tileCount];
        for (int i = 0; i < tileCount; i++) {
            int first = i * TILE_ROWS, end = Math.min(first + TILE_ROWS, tx.length);
            reference[i] = new Tile(tx, first, end, rx, frequency, speed, new WavePathSolver.BatchOutput[]{new WavePathSolver.BatchOutput((end - first) * rx.length)}, null);
        }
        List<Callable<Void>> referenceTasks = new ArrayList<>();
        for (int w = 0; w < workers; w++) {
            int lane = w;
            referenceTasks.add(() -> {
                for (int i = lane; i < tileCount; i += workers)
                    reference[i].execute(0, surfaces, maxPaths, transmission.get(), false);
                return null;
            });
        }
        for (var f : executor.invokeAll(referenceTasks)) f.get();
        var inputs = new WavePathBatchExecution.Source[tx.length];
        for (int i = 0; i < tx.length; i++) inputs[i] = new WavePathBatchExecution.Source(tx[i], frequency, speed, 1.0, 0.0);
        double[] times = new double[ROUNDS];
        for (int round = -1; round < ROUNDS; round++) {
            boolean verify = round < 0;
            var mismatches = new java.util.concurrent.atomic.LongAdder();
            var output = new WavePathSolver.BatchOutput(Math.multiplyExact(tx.length, rx.length), true);
            long started = System.nanoTime();
            var tasks = WavePathBatchExecution.tasks(surfaces, inputs, rx, maxPaths, workers,
                    (accelerateReflection ? accelerated : transmission)::get, zeroDirectLoss,
                    (i, j, real, imaginary, power, paths) -> {
                        int k = i * rx.length + j;
                        output.real[k] = real; output.imaginary[k] = imaginary;
                        output.power[k] = power; output.paths[k] = paths;
                    });
            for (var future : executor.invokeAll(tasks)) future.get();
            double elapsed = (System.nanoTime() - started) * 1.0e-6;
            for (int i = 0; i < tx.length; i++) for (int j = 0; j < rx.length; j++) {
                int k = i * rx.length + j, slot = (i % TILE_ROWS) * rx.length + j;
                var expected = reference[i / TILE_ROWS].outputs[0];
                if (expected.paths[slot] != output.paths[k] || !equal(expected.power[slot], output.power[k]) || (verify && (!equal(expected.amplitude[slot], output.amplitudeAt(k)) || !equal(expected.phase[slot], output.phaseAt(k))))) mismatches.increment();
            }
            if (mismatches.sum() != 0) throw new IllegalStateException("Cartesian batch diverged");
            if (verify) continue;
            times[round] = elapsed;
            logger.accept(String.format(Locale.ROOT, "[SPECTRA-WAVE-MATERIAL] SCHEDULING round=%d mode=cartesian wallMs=%.3f mismatches=%d", round + 1, elapsed, mismatches.sum()));
        }
        Arrays.sort(times);
        logger.accept(String.format(Locale.ROOT, "[SPECTRA-WAVE-MATERIAL] SCHEDULING_SUMMARY pairs=%d workers=%d cartesianMedianMs=%.3f", (long) tx.length * rx.length, workers, times[1]));
    }

    private static boolean equal(double a, double b) { return Double.doubleToLongBits(a) == Double.doubleToLongBits(b); }
    private static long allocated() { return ALLOCATIONS == null ? 0L : ALLOCATIONS.getThreadAllocatedBytes(Thread.currentThread().threadId()); }
    private record Work(long elapsed, long prepare, long direct, long solve, long allocated, long rejectedDirect, long bypassed, long fallback, long pruned, long retries, long saved) {
        Work(long elapsed, long prepare, long direct, long solve, long allocated, long rejectedDirect, long bypassed, long fallback) {
            this(elapsed, prepare, direct, solve, allocated, rejectedDirect, bypassed, fallback, 0, 0, 0);
        }
    }

    private static final class LosslessTransmission implements WavePathSolver.PathTransmission {
        final WavePathSolver.PathTransmission delegate;
        final WaveLosslessRegion region;
        long bypassed, fallback;

        LosslessTransmission(WavePathSolver.PathTransmission delegate, WaveLosslessRegion region) {
            this.delegate = delegate;
            this.region = region;
        }

        void reset() { bypassed = fallback = 0; }

        @Override
        public double factor(WavePathGeometry.Point from, WavePathGeometry.Point to) {
            return delegate.factor(from, to);
        }

        @Override
        public double factor(WavePathGeometry.Point from, WavePathGeometry.Point to, double distance) {
            return delegate.factor(from, to, distance);
        }

        @Override
        public double reflectedFactor(WavePathGeometry.Point from, double x, double y, double z, WavePathGeometry.Point to, double first, double second) {
            if (region.containsReflection(from, x, y, z, to)) {
                bypassed++;
                return 1.0;
            }
            fallback++;
            return delegate.reflectedFactor(from, x, y, z, to, first, second);
        }
    }

    private static final class Round {
        final long[] wall, worker, prepare, direct, solve, allocated, rejected, bypassed, fallback, pruned, retries, saved;
        long arrivals, mismatches, receiverPrep;
        Round(int modes) {
            wall = new long[modes]; worker = new long[modes]; prepare = new long[modes]; direct = new long[modes];
            solve = new long[modes]; allocated = new long[modes]; rejected = new long[modes]; bypassed = new long[modes]; fallback = new long[modes]; pruned = new long[modes]; retries = new long[modes]; saved = new long[modes];
        }
    }

    private static final class Workspace {
        final Tile[] tiles;
        final int workers, modes;
        final WavePathSolver.BatchOutput[][] pool;
        final WavePathSolver.ReceiverGeometry geometry;
        final WavePathSolver.PreparedBatch[] geometryPool;

        Workspace(WavePathGeometry.Point[] tx, WavePathGeometry.Point[] rx, double frequency, double speed, int workers, int modes, WavePathSolver.PreparedSurfaces sharedSurfaces) {
            this.workers = workers;
            this.modes = modes;
            geometry = sharedSurfaces == null ? null : new WavePathSolver.ReceiverGeometry(sharedSurfaces, rx);
            tiles = new Tile[(tx.length + TILE_ROWS - 1) / TILE_ROWS];
            pool = new WavePathSolver.BatchOutput[Math.min(workers, tiles.length) + 1][];
            geometryPool = new WavePathSolver.PreparedBatch[pool.length];
            for (int i = 0; i < tiles.length; i++) {
                int first = i * TILE_ROWS, end = Math.min(first + TILE_ROWS, tx.length);
                int slot = end - first < TILE_ROWS ? pool.length - 1 : i % workers;
                int pairs = Math.multiplyExact(end - first, rx.length);
                if (pool[slot] == null) {
                    pool[slot] = new WavePathSolver.BatchOutput[modes];
                    for (int m = 0; m < modes; m++) pool[slot][m] = new WavePathSolver.BatchOutput(pairs);
                }
                if (geometry != null && geometryPool[slot] == null) geometryPool[slot] = new WavePathSolver.PreparedBatch(geometry, end - first);
                tiles[i] = new Tile(tx, first, end, rx, frequency, speed, pool[slot], geometryPool[slot]);
            }
        }

        String modeName(int mode) { return MODES[mode]; }

        long geometryBytes() {
            long bytes = geometry == null ? 0L : geometry.bytes();
            for (var batch : geometryPool) if (batch != null) bytes += batch.reusableBytes();
            return bytes;
        }

        long outputBytes() {
            long bytes = 0;
            for (var group : pool) if (group != null) bytes += 28L * group.length * group[0].paths.length;
            return bytes;
        }
    }

    private static final class Tile {
        final WavePathSolver.BatchSource[] sources;
        final WavePathGeometry.Point[] receivers;
        final WavePathSolver.BatchOutput[] outputs;
        final WavePathSolver.PreparedBatch reusable;
        Tile(WavePathGeometry.Point[] tx, int first, int end, WavePathGeometry.Point[] rx, double frequency, double speed,
             WavePathSolver.BatchOutput[] outputs, WavePathSolver.PreparedBatch reusable) {
            sources = new WavePathSolver.BatchSource[end - first];
            for (int i = first; i < end; i++) sources[i - first] = new WavePathSolver.BatchSource(tx[i], frequency, speed, 1.0, 0.0);
            receivers = rx;
            this.outputs = outputs;
            this.reusable = reusable;
        }

        Tile(WavePathSolver.BatchSource[] sources, WavePathGeometry.Point[] receivers,
             WavePathSolver.BatchOutput[] outputs, WavePathSolver.PreparedBatch reusable) {
            this.sources = sources;
            this.receivers = receivers;
            this.outputs = outputs;
            this.reusable = reusable;
        }

        Work execute(int mode, WavePathSolver.PreparedSurfaces surfaces, int maxPaths, WavePathSolver.PathTransmission transmission, boolean zeroDirectLoss) {
            long bytes = allocated(), started = System.nanoTime();
            if (mode == 0) {
                int slot = 0;
                for (var source : sources) for (var receiver : receivers) {
                    var result = WavePathSolver.evaluatePrepared(source.position(), receiver, source.frequencyHz(), source.propagationSpeed(), source.amplitude(), source.phaseRadians(), maxPaths, surfaces, transmission);
                    outputs[0].set(slot++, result.amplitude(), result.phaseRadians(), result.power(), result.paths());
                }
                return new Work(System.nanoTime() - started, 0, 0, 0, allocated() - bytes, -1, 0, 0);
            }
            if (reusable != null) reusable.refill(sources);
            long solveStarted = System.nanoTime();
            if (transmission instanceof LosslessTransmission fast) fast.reset();
            long rejected = WavePathSolver.evaluateFusedRows(surfaces, sources, receivers, reusable, maxPaths, transmission, zeroDirectLoss, outputs[mode], true, mode >= 2, mode >= 3);
            long ended = System.nanoTime();
            return new Work(ended - started, solveStarted - started, 0, ended - solveStarted, allocated() - bytes, rejected, transmission instanceof LosslessTransmission fast ? fast.bypassed : 0, transmission instanceof LosslessTransmission fast ? fast.fallback : 0, reusable == null ? 0 : reusable.dominancePairs, reusable == null ? 0 : reusable.dominanceRetries, reusable == null ? 0 : reusable.dominanceSavedChecks);
        }
    }
}