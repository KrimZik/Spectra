package com.krimzik.spectra.math;

import java.lang.management.ManagementFactory;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class WavePathBatchBenchmark {
    private static final double SPEED = 299_792_458.0;
    private static final int PATHS = 4;
    private static final com.sun.management.ThreadMXBean ALLOCATIONS = ManagementFactory.getThreadMXBean() instanceof com.sun.management.ThreadMXBean bean && bean.isThreadAllocatedMemorySupported() && bean.isThreadAllocatedMemoryEnabled() ? bean : null;
    private static final WavePathSolver.PathTransmission TRANSMISSION = new WavePathSolver.PathTransmission() {
        public double factor(WavePathGeometry.Point from, WavePathGeometry.Point to) { return 0.95; }
        public double reflectedFactor(WavePathGeometry.Point from, double x, double y, double z, WavePathGeometry.Point to, double first, double second) { return 0.95 * 0.95; }
    };

    private static WavePathGeometry.Point p(double x, double y, double z) { return new WavePathGeometry.Point(x, y, z); }

    private static List<WavePathSolver.Surface> scene() {
        List<WavePathSolver.Surface> surfaces = new ArrayList<>();
        for (int x = -4; x <= 4; x++) for (int z = -4; z <= 4; z++) {
            surfaces.add(new WavePathSolver.Surface(p(x + 0.5, 0, z + 0.5), p(0, 1, 0), p(1, 0, 0), p(0, 0, 1), 0.5, 0.5, (x + z) % 2 == 0 ? 0.8 : 0.6, true));
        }
        for (int i = 0; i < 7; i++) {
            surfaces.add(new WavePathSolver.Surface(p(-5 - i, 4, 0), p(1, 0, 0), p(0, 1, 0), p(0, 0, 1), 8, 12, 0.7, true));
            surfaces.add(new WavePathSolver.Surface(p(0, 4, 5 + i), p(0, 0, -1), p(1, 0, 0), p(0, 1, 0), 12, 8, -0.65, true));
        }
        return surfaces;
    }

    private static List<WavePathSolver.Surface> sparseScene() {
        var surfaces = scene();
        for (int i = 0; i < 7; i++) {
            surfaces.set(81 + 2 * i, new WavePathSolver.Surface(p(-5 - i, 4, 40 + i), p(1, 0, 0), p(0, 1, 0), p(0, 0, 1), 8, 2, 0.7, true));
            surfaces.set(82 + 2 * i, new WavePathSolver.Surface(p(40 + i, 4, 5 + i), p(0, 0, -1), p(1, 0, 0), p(0, 1, 0), 2, 8, -0.65, true));
        }
        return surfaces;
    }

    private record Input(WavePathSolver.BatchSource[] sources, WavePathGeometry.Point[] receivers, double[] directAmplitude, double[] directDelay) {}

    private static Input input(int size, long seed) {
        Random random = new Random(seed);
        var sources = new WavePathSolver.BatchSource[size];
        var receivers = new WavePathGeometry.Point[size];
        for (int i = 0; i < size; i++) {
            sources[i] = new WavePathSolver.BatchSource(p(random.nextDouble(-4, 4), random.nextDouble(0.5, 7), random.nextDouble(-4, 4)), (400 + i % 9 * 75) * 1e6, SPEED, random.nextDouble(0.1, 2.0), random.nextDouble(-Math.PI, Math.PI));
            receivers[i] = p(random.nextDouble(-4, 4), random.nextDouble(0.5, 7), random.nextDouble(-4, 4));
        }
        double[] amplitudes = new double[Math.multiplyExact(size, size)], delays = new double[amplitudes.length];
        for (int i = 0; i < size; i++) for (int j = 0; j < size; j++) {
            int slot = i * size + j;
            double distance = sources[i].position().distanceTo(receivers[j]);
            amplitudes[slot] = sources[i].amplitude() * 0.95 / Math.max(1, distance);
            delays[slot] = distance / SPEED;
        }
        return new Input(sources, receivers, amplitudes, delays);
    }

    private static void baseline(Input input, WavePathSolver.PreparedSurfaces surfaces, int first, int end, int maxPaths, WavePathSolver.PathTransmission transmission, WavePathSolver.BatchOutput out) {
        for (int i = first; i < end; i++) {
            var source = input.sources[i];
            for (int j = 0; j < input.receivers.length; j++) {
                int slot = i * input.receivers.length + j;
                var result = WavePathSolver.evaluatePreparedWithDirectArrival(source.position(), input.receivers[j], source.frequencyHz(), source.propagationSpeed(), source.amplitude(), source.phaseRadians(), maxPaths, surfaces, transmission, input.directAmplitude[slot], input.directDelay[slot]);
                out.set(slot, result.amplitude(), result.phaseRadians(), result.power(), result.paths());
            }
        }
    }

    private static void compare(WavePathSolver.BatchOutput a, WavePathSolver.BatchOutput b) {
        for (int i = 0; i < a.paths.length; i++) {
            if (a.paths[i] != b.paths[i] || Double.doubleToLongBits(a.amplitude[i]) != Double.doubleToLongBits(b.amplitude[i]) || Double.doubleToLongBits(a.phase[i]) != Double.doubleToLongBits(b.phase[i]) || Double.doubleToLongBits(a.power[i]) != Double.doubleToLongBits(b.power[i])) throw new AssertionError("Batch mismatch at pair " + i);
        }
    }

    static long verify() {
        var list = scene();
        double q = Math.sqrt(0.5);
        list.add(new WavePathSolver.Surface(p(10, 0, 10), p(q, 0, q), p(q, 0, -q), p(0, 1, 0), 30, 30, -0.7, true));
        var surfaces = WavePathSolver.prepareSurfaces(list);
        long pairs = 0;
        for (int frame = 0; frame < 3; frame++) {
            var input = input(32, 120 + frame);
            input.directAmplitude[0] = Double.NaN;
            input.directAmplitude[1] = 0.0;
            var prepared = WavePathSolver.prepareBatch(surfaces, input.sources, input.receivers);
            var a = new WavePathSolver.BatchOutput(prepared.pairCount());
            var b = new WavePathSolver.BatchOutput(prepared.pairCount());
            WavePathSolver.PathTransmission rejecting = new WavePathSolver.PathTransmission() {
                public double factor(WavePathGeometry.Point from, WavePathGeometry.Point to) { return 0.8; }
                public double reflectedFactor(WavePathGeometry.Point from, double x, double y, double z, WavePathGeometry.Point to, double first, double second) { return x < -6 || z > 8 ? Double.NaN : 0.64; }
            };
            for (int cap = 1; cap <= 8; cap++) {
                baseline(input, surfaces, 0, input.sources.length, cap, rejecting, a);
                WavePathSolver.evaluateBatchRows(prepared, 0, 13, cap, rejecting, input.directAmplitude, input.directDelay, b);
                WavePathSolver.evaluateBatchRows(prepared, 13, input.sources.length, cap, rejecting, input.directAmplitude, input.directDelay, b);
                compare(a, b);
                pairs += prepared.pairCount();
            }
        }
        return pairs;
    }

    static long verifyRegions() {
        long pairs = 0;
        for (int frame = 0; frame < 6; frame++) {
            var list = frame % 2 == 0 ? sparseScene() : scene();
            double q = Math.sqrt(0.5);
            list.add(new WavePathSolver.Surface(p(10, 0, 10), p(q, 0, q), p(q, 0, -q), p(0, 1, 0), 30, 30, -0.7, true));
            list.add(new WavePathSolver.Surface(p(0, 3, 0), p(1, 0, 0), p(0, 1, 0), p(0, 0, 1), 0.5, 0.5, 0.9, true));
            var surfaces = WavePathSolver.prepareSurfaces(list);
            var input = input(65, 900 + frame);
            input.receivers[0] = p(0, 3.5, 0.5);
            input.receivers[32] = p(-4, 1, -4);
            input.receivers[64] = p(4, 1, 4);
            input.directAmplitude[0] = Double.NaN;
            var prepared = WavePathSolver.prepareBatch(surfaces, input.sources, input.receivers);
            var indexed = WavePathSolver.prepareRegionBatch(surfaces, input.sources, input.receivers);
            if (frame % 2 == 0 && indexed.indexedPlaneChecks >= indexed.possiblePlaneChecks) throw new AssertionError("Expected region rejection");
            var a = new WavePathSolver.BatchOutput(prepared.pairCount());
            var b = new WavePathSolver.BatchOutput(prepared.pairCount());
            WavePathSolver.PathTransmission rejecting = new WavePathSolver.PathTransmission() {
                public double factor(WavePathGeometry.Point from, WavePathGeometry.Point to) { return 0.8; }
                public double reflectedFactor(WavePathGeometry.Point from, double x, double y, double z, WavePathGeometry.Point to, double first, double second) { return x < -6 || z > 8 ? Double.NaN : 0.64; }
            };
            for (int cap = 1; cap <= 8; cap++) {
                WavePathSolver.evaluateBatchRows(prepared, 0, input.sources.length, cap, rejecting, input.directAmplitude, input.directDelay, a);
                WavePathSolver.evaluateBatchRows(indexed, 0, 13, cap, rejecting, input.directAmplitude, input.directDelay, b);
                WavePathSolver.evaluateBatchRows(indexed, 13, input.sources.length, cap, rejecting, input.directAmplitude, input.directDelay, b);
                compare(a, b);
                pairs += prepared.pairCount();
            }
        }
        return pairs;
    }

    static long verifyBounds() {
        long pairs = 0;
        for (int frame = 0; frame < 6; frame++) {
            var list = frame % 2 == 0 ? sparseScene() : scene();
            double q = Math.sqrt(0.5);
            list.add(new WavePathSolver.Surface(p(10, 0, 10), p(q, 0, q), p(q, 0, -q), p(0, 1, 0), 30, 30, -0.7, true));
            list.add(new WavePathSolver.Surface(p(0, 3, 0), p(1, 0, 0), p(0, 1, 0), p(0, 0, 1), 0.5, 0.5, 0.9, true));
            var surfaces = WavePathSolver.prepareSurfaces(list);
            var input = input(65, 900 + frame);
            input.receivers[0] = p(0, 3.5, 0.5);
            input.receivers[32] = p(-4, 1, -4);
            input.receivers[64] = p(4, 1, 4);
            input.directAmplitude[0] = Double.NaN;
            var prepared = WavePathSolver.prepareBatch(surfaces, input.sources, input.receivers);
            var indexed = WavePathSolver.prepareRegionBatch(surfaces, input.sources, input.receivers);
            if (frame % 2 == 0 && indexed.indexedPlaneChecks >= indexed.possiblePlaneChecks) throw new AssertionError("Expected region rejection");
            var a = new WavePathSolver.BatchOutput(prepared.pairCount());
            var b = new WavePathSolver.BatchOutput(prepared.pairCount());
            WavePathSolver.PathTransmission rejecting = new WavePathSolver.PathTransmission() {
                public double factor(WavePathGeometry.Point from, WavePathGeometry.Point to) { return 0.8; }
                public double reflectedFactor(WavePathGeometry.Point from, double x, double y, double z, WavePathGeometry.Point to, double first, double second) { return x < -6 || z > 8 ? Double.NaN : x > 3 ? 0.0 : 0.64; }
            };
            for (int cap = 1; cap <= 8; cap++) {
                WavePathSolver.evaluateBatchRows(prepared, 0, input.sources.length, cap, rejecting, input.directAmplitude, input.directDelay, a);
                WavePathSolver.evaluateBoundedBatchRows(indexed, 0, 13, cap, rejecting, input.directAmplitude, input.directDelay, b);
                WavePathSolver.evaluateBoundedBatchRows(indexed, 13, input.sources.length, cap, rejecting, input.directAmplitude, input.directDelay, b);
                compare(a, b);
                WavePathSolver.evaluateAdaptiveBatchRows(indexed, 0, 13, cap, rejecting, input.directAmplitude, input.directDelay, b);
                WavePathSolver.evaluateAdaptiveBatchRows(indexed, 13, input.sources.length, cap, rejecting, input.directAmplitude, input.directDelay, b);
                compare(a, b);
                pairs += prepared.pairCount();
            }
        }
        return pairs;
    }

    static void verifyTies() {
        var surfaces = new ArrayList<WavePathSolver.Surface>();
        surfaces.add(new WavePathSolver.Surface(p(20, 0, 20), p(0, 1, 0), p(1, 0, 0), p(0, 0, 1), 0.5, 0.5, 0.8));
        surfaces.add(new WavePathSolver.Surface(p(0, 2, 0), p(0, -1, 0), p(1, 0, 0), p(0, 0, 1), 2, 2, -0.8));
        surfaces.add(new WavePathSolver.Surface(p(0, 0, 0), p(0, 1, 0), p(1, 0, 0), p(0, 0, 1), 2, 2, 0.8));
        for (int i = 0; i < 7; i++) {
            surfaces.add(new WavePathSolver.Surface(p(0, -5 - i, 0), p(0, 1, 0), p(1, 0, 0), p(0, 0, 1), 4, 4, 0.8));
        }
        var prepared = WavePathSolver.prepareBatch(WavePathSolver.prepareSurfaces(surfaces),
                new WavePathSolver.BatchSource[]{new WavePathSolver.BatchSource(p(-0.5, 1, 0), 915e6, SPEED, 1.0, 0.0)},
                new WavePathGeometry.Point[]{p(0.5, 1, 0)});
        var a = new WavePathSolver.BatchOutput(1);
        var b = new WavePathSolver.BatchOutput(1);
        double[] amplitude = {0.5}, delay = {1.0 / SPEED};
        double[] firstBounceY = {Double.NaN};
        WavePathSolver.PathTransmission tracking = new WavePathSolver.PathTransmission() {
            public double factor(WavePathGeometry.Point from, WavePathGeometry.Point to) { return 1.0; }
            public double reflectedFactor(WavePathGeometry.Point from, double x, double y, double z, WavePathGeometry.Point to, double first, double second) {
                if (Double.isNaN(firstBounceY[0])) firstBounceY[0] = y;
                return 1.0;
            }
        };
        WavePathSolver.evaluateBatchRows(prepared, 0, 1, 2, tracking, amplitude, delay, a);
        if (a.paths[0] != 2 || firstBounceY[0] != 2.0) throw new AssertionError("Reference tie ordering changed");
        firstBounceY[0] = Double.NaN;
        WavePathSolver.evaluateBoundedBatchRows(prepared, 0, 1, 2, tracking, amplitude, delay, b);
        compare(a, b);
        if (firstBounceY[0] != 2.0) throw new AssertionError("Bounded tie ordering changed");
        firstBounceY[0] = Double.NaN;
        WavePathSolver.evaluateAdaptiveBatchRows(prepared, 0, 1, 2, tracking, amplitude, delay, b);
        compare(a, b);
        if (firstBounceY[0] != 2.0) throw new AssertionError("Adaptive tie ordering changed");
        WavePathSolver.PathTransmission rejecting = new WavePathSolver.PathTransmission() {
            public double factor(WavePathGeometry.Point from, WavePathGeometry.Point to) { return 1.0; }
            public double reflectedFactor(WavePathGeometry.Point from, double x, double y, double z, WavePathGeometry.Point to, double first, double second) {
                return y == 2.0 ? Double.NaN : 1.0;
            }
        };
        for (int cap = 1; cap <= 8; cap++) {
            WavePathSolver.evaluateBatchRows(prepared, 0, 1, cap, rejecting, amplitude, delay, a);
            WavePathSolver.evaluateBoundedBatchRows(prepared, 0, 1, cap, rejecting, amplitude, delay, b);
            compare(a, b);
            WavePathSolver.evaluateAdaptiveBatchRows(prepared, 0, 1, cap, rejecting, amplitude, delay, b);
            compare(a, b);
        }
    }

    static void verifyPhaseReduction() {
        var accumulator = new WaveMultipathMath.Accumulator();
        double[] cycles = {0.0, -0.0, 0.5, Math.nextDown(0.5), Math.nextUp(0.5), 1.5, 2.5, Double.MIN_VALUE, Double.MIN_NORMAL, 0x1.0p52, Double.MAX_VALUE};
        double[] phases = {0.0, -0.0, Math.PI, -Math.PI, 2.0 * Math.PI, -2.0 * Math.PI, Double.MIN_VALUE, Double.MAX_VALUE, -Double.MAX_VALUE};
        for (double cycle : cycles) for (double phase : phases) verifyPhaseContribution(accumulator, 1.0, cycle, phase);
        verifyPhaseContribution(accumulator, Double.MAX_VALUE, 2.0, 0.0);
        Random random = new Random(519);
        for (int i = 0; i < 100_000; i++) {
            double cycle = Math.abs(Double.longBitsToDouble(random.nextLong()));
            double phase = Double.longBitsToDouble(random.nextLong());
            if (Double.isFinite(cycle) && Double.isFinite(phase)) verifyPhaseContribution(accumulator, 1.0, cycle, phase);
        }
    }

    private static void verifyPhaseContribution(WaveMultipathMath.Accumulator accumulator, double frequency, double delay, double offset) {
        double cycles = Math.IEEEremainder(frequency * delay, 1.0);
        double phase = Math.IEEEremainder(offset - (2.0 * Math.PI) * cycles, 2.0 * Math.PI);
        double real = Math.fma(1.0, Math.cos(phase), 0.0);
        double imaginary = Math.fma(1.0, Math.sin(phase), 0.0);
        accumulator.reset();
        accumulator.add(1.0, frequency, delay, offset);
        if (accumulator.pathCount() != 1 || Double.doubleToLongBits(accumulator.amplitude()) != Double.doubleToLongBits(Math.hypot(real, imaginary)) || Double.doubleToLongBits(accumulator.phaseRadians()) != Double.doubleToLongBits(Math.atan2(imaginary, real)) || Double.doubleToLongBits(accumulator.power()) != Double.doubleToLongBits(Math.fma(real, real, imaginary * imaginary))) {
            throw new AssertionError("Phase reduction mismatch");
        }
    }

    private record Timing(long nanos, long bytes) {}

    private static Timing measure(ExecutorService executor, int workers, int size, boolean batch, Input input, WavePathSolver.PreparedSurfaces surfaces, WavePathSolver.PreparedBatch prepared, WavePathSolver.BatchOutput out) throws Exception {
        List<Callable<Long>> tasks = new ArrayList<>();
        for (int w = 0; w < workers; w++) {
            int first = size * w / workers, end = size * (w + 1) / workers;
            tasks.add(() -> {
                long before = ALLOCATIONS == null ? -1 : ALLOCATIONS.getThreadAllocatedBytes(Thread.currentThread().threadId());
                if (batch) WavePathSolver.evaluateAdaptiveBatchRows(prepared, first, end, PATHS, TRANSMISSION, input.directAmplitude, input.directDelay, out);
                else WavePathSolver.evaluateBatchRows(prepared, first, end, PATHS, TRANSMISSION, input.directAmplitude, input.directDelay, out);
                return before < 0 ? -1L : ALLOCATIONS.getThreadAllocatedBytes(Thread.currentThread().threadId()) - before;
            });
        }
        long start = System.nanoTime();
        var results = executor.invokeAll(tasks);
        long elapsed = System.nanoTime() - start;
        long bytes = 0;
        for (var result : results) { long value = result.get(); if (value < 0) bytes = -1; else if (bytes >= 0) bytes += value; }
        return new Timing(elapsed, bytes);
    }

    private static long median(long[] values) { var copy = values.clone(); Arrays.sort(copy); return copy[copy.length / 2]; }

    private static void benchmark(int size, int workers, WavePathSolver.PreparedSurfaces surfaces, String scene) throws Exception {
        long start = System.nanoTime();
        var input = input(size, 333);
        double directPreparationMs = (System.nanoTime() - start) / 1e6;
        var a = new WavePathSolver.BatchOutput(input.directAmplitude.length);
        var b = new WavePathSolver.BatchOutput(input.directAmplitude.length);
        long[] before = new long[5], after = new long[5], ba = new long[5], aa = new long[5], bp = new long[5], ap = new long[5];
        WavePathSolver.PreparedBatch indexed = null;
        try (ExecutorService executor = Executors.newFixedThreadPool(workers)) {
            for (int round = -2; round < 5; round++) {
                long p0 = System.nanoTime();
                var prepared = WavePathSolver.prepareRegionBatch(surfaces, input.sources, input.receivers);
                long basePrep = System.nanoTime() - p0;
                p0 = System.nanoTime();
                indexed = WavePathSolver.prepareRegionBatch(surfaces, input.sources, input.receivers);
                long indexPrep = System.nanoTime() - p0;
                Timing x, y;
                if ((round & 1) == 0) {
                    x = measure(executor, workers, size, false, input, surfaces, prepared, a);
                    y = measure(executor, workers, size, true, input, surfaces, indexed, b);
                } else {
                    y = measure(executor, workers, size, true, input, surfaces, indexed, b);
                    x = measure(executor, workers, size, false, input, surfaces, prepared, a);
                }
                compare(a, b);
                if (round >= 0) { before[round] = x.nanos; after[round] = y.nanos; ba[round] = x.bytes; aa[round] = y.bytes; bp[round] = basePrep; ap[round] = indexPrep; }
            }
        }
        long paths = 0;
        for (int count : b.paths) paths += count;
        int pairs = indexed.pairCount();
        System.out.printf(Locale.ROOT, "[SPECTRA-WAVE-ADAPTIVE] scene=%s tx=%d rx=%d pairs=%d workers=%d planes=%d maxPaths=%d arrivals=%d inputAndDirectPrepMs=%.3f baselinePrepareMs=%.3f adaptivePrepareMs=%.3f baselineMs=%.3f adaptiveMs=%.3f baselineWallNsPerPair=%.2f adaptiveWallNsPerPair=%.2f baselineAllocatedBytesPerPair=%.2f adaptiveAllocatedBytesPerPair=%.2f possiblePlaneChecks=%d indexedPlaneChecks=%d regionIndexEstimatedBytes=%d mismatches=0 materialTraversal=synthetic%n", scene, size, size, pairs, workers, surfaces.planeCount(), PATHS, paths, directPreparationMs, median(bp)/1e6, median(ap)/1e6, median(before)/1e6, median(after)/1e6, median(before)/(double)pairs, median(after)/(double)pairs, median(ba)<0?-1:median(ba)/(double)pairs, median(aa)<0?-1:median(aa)/(double)pairs, indexed.possiblePlaneChecks, indexed.indexedPlaneChecks, indexed.regionIndexBytes);
        if (size == 256 && workers == 1) {
            WavePathSolver.beginProfiling(64);
            WavePathSolver.evaluateBatchRows(indexed, 0, size, PATHS, TRANSMISSION, input.directAmplitude, input.directDelay, b);
            System.out.println("[SPECTRA-WAVE-ADAPTIVE] PROFILE scene=" + scene + " mode=baseline replay=true " + WavePathSolver.endProfiling());
            WavePathSolver.beginProfiling(64);
            WavePathSolver.evaluateAdaptiveBatchRows(indexed, 0, size, PATHS, TRANSMISSION, input.directAmplitude, input.directDelay, b);
            System.out.println("[SPECTRA-WAVE-ADAPTIVE] PROFILE scene=" + scene + " mode=adaptive replay=true " + WavePathSolver.endProfiling());
        }
    }

    public static void main(String[] args) throws Exception {
        verifyTies();
        verifyPhaseReduction();
        System.out.println("[SPECTRA-WAVE-ADAPTIVE] verifiedPairs=" + verifyBounds() + " tieOrderingVerified=true phaseReductionVerified=true");
        for (String scene : new String[]{"dense", "sparse"}) {
            long start = System.nanoTime();
            var surfaces = WavePathSolver.prepareSurfaces(scene.equals("dense") ? scene() : sparseScene());
            System.out.printf(Locale.ROOT, "[SPECTRA-WAVE-ADAPTIVE] scene=%s surfaces=%d planes=%d planePrepareMs=%.3f%n", scene, surfaces.surfaceCount(), surfaces.planeCount(), (System.nanoTime() - start) / 1e6);
            for (int size : new int[]{64, 256, 1200}) for (int workers : new int[]{1, 6}) benchmark(size, workers, surfaces, scene);
        }
    }
}