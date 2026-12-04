package com.krimzik.spectra.api.material;

import com.krimzik.spectra.math.WavePathGeometry.Point;
import com.krimzik.spectra.math.WaveLosslessRegion;
import com.krimzik.spectra.math.WavePathSolver;
import com.krimzik.spectra.api.WaveMultipathDiagnostic;
import com.mojang.brigadier.arguments.DoubleArgumentType;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.logging.LogUtils;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.level.LevelEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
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
import java.util.concurrent.atomic.AtomicBoolean;

@EventBusSubscriber(modid = "spectra")
public final class WaveReflectionDepthDiagnostic {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final AtomicBoolean RUNNING = new AtomicBoolean();
    private static final WaveMaterialGeometryCache GEOMETRY = new WaveMaterialGeometryCache();
    private static final double FREQUENCY = 915_000_000.0;
    private static final double SPEED = 299_792_458.0;
    private static final int ROUNDS = 3;
    private static final int DEPTHS = WavePathSolver.MAX_REFLECTION_BOUNCES + 1;

    private WaveReflectionDepthDiagnostic() {}

    @SubscribeEvent
    public static void register(RegisterCommandsEvent event) {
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

    @SubscribeEvent
    public static void unload(LevelEvent.Unload event) {
        if (event.getLevel() instanceof ServerLevel level) GEOMETRY.invalidate(level);
    }

    @SubscribeEvent
    public static void stopped(ServerStoppedEvent event) {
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
        long pairs, invalidDirect, resultPaths, workerNanos, allocated;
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