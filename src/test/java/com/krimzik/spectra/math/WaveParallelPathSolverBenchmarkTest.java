package com.krimzik.spectra.math;

import com.sun.management.ThreadMXBean;
import org.junit.jupiter.api.Test;

import java.lang.management.ManagementFactory;
import java.util.Arrays;
import java.util.Locale;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertTrue;

class WaveParallelPathSolverBenchmarkTest {
    private static final int CASE_COUNT = 4096;
    private static final int ROUNDS = 64;
    private static final int WARMUP = 8;
    private static final int SAMPLES = 9;
    private static final WavePathGeometry.Point SOURCE = new WavePathGeometry.Point(0, 0, 0);
    private static final WavePathGeometry.Point NORMAL = new WavePathGeometry.Point(1, 0, 0);
    private static volatile double checksum;
    private static volatile Object preparedSink;
    private static final int MOTION_FRAMES = 16;

    private record Input(WavePathGeometry.Point receiver, double[] offsets, double[] speeds, WaveParallelPathSolver.PreparedMedia media, WaveParallelPathSolver.PreparedChain chain) {}

    @Test
    void measureParallelPaths() {
        measure("uniform", 0);
        measure("normal", 1);
        measure("slab", 2);
        measure("mixedReflection", 3);
        measure("randomChains", 4);
        measure("grazing", 5);
        measure("repeatedMedia", 6);
    }

    @Test
    void measureCoherentMotionAndPreparation() {
        measureMotion("slab", 2);
        measureMotion("mixedReflection", 3);
        measureMotion("randomChains", 4);
        measureMotion("grazing", 5);
        measureMotion("repeatedMedia", 6);
    }

    private static void measureMotion(String name, int mode) {
        Input[] inputs = Arrays.copyOf(inputs(mode), 256);
        WavePathGeometry.Point[][] receivers = new WavePathGeometry.Point[inputs.length][MOTION_FRAMES];
        var states = new WaveParallelPathSolver.WarmStart[inputs.length];
        var solver = new WaveParallelPathSolver();
        var path = new WaveParallelPathSolver.Path();
        for (int i = 0; i < inputs.length; i++) {
            states[i] = new WaveParallelPathSolver.WarmStart();
            var base = inputs[i].receiver;
            for (int frame = 0; frame < MOTION_FRAMES; frame++) receivers[i][frame] = new WavePathGeometry.Point(base.x(), base.y() + frame * 0.05, base.z() - frame * 0.02);
        }

        var coldStart = new WaveParallelPathSolver.WarmStart();
        long coldIterations = 0, warmIterations = 0;
        for (int frame = 0; frame < MOTION_FRAMES; frame++) {
            for (int i = 0; i < inputs.length; i++) {
                coldStart.reset();
                assertTrue(solver.solveCoherentInto(SOURCE, receivers[i][frame], NORMAL, inputs[i].chain, coldStart, path));
                coldIterations += coldStart.iterations();
                assertTrue(solver.solveCoherentInto(SOURCE, receivers[i][frame], NORMAL, inputs[i].chain, states[i], path));
                warmIterations += states[i].iterations();
            }
        }

        for (int i = 0; i < WARMUP; i++) {
            evaluateMotion(solver, path, inputs, receivers, states, 0);
            evaluateMotion(solver, path, inputs, receivers, states, 1);
            evaluateMotion(solver, path, inputs, receivers, states, 2);
        }

        double[][] times = new double[3][SAMPLES], allocations = new double[3][SAMPLES];
        double[] sums = new double[3];
        ThreadMXBean bean = ManagementFactory.getThreadMXBean() instanceof ThreadMXBean candidate && candidate.isThreadAllocatedMemorySupported() && candidate.isThreadAllocatedMemoryEnabled() ? candidate : null;
        int paths = ROUNDS * inputs.length * MOTION_FRAMES;
        for (int sample = 0; sample < SAMPLES; sample++) {
            for (int j = 0; j < 3; j++) {
                int strategy = (sample + j) % 3;
                long before = bean == null ? -1L : bean.getCurrentThreadAllocatedBytes();
                times[strategy][sample] = evaluateMotion(solver, path, inputs, receivers, states, strategy);
                long after = bean == null ? -1L : bean.getCurrentThreadAllocatedBytes();
                allocations[strategy][sample] = before < 0L || after < before ? Double.NaN : (after - before) / (double) paths;
                sums[strategy] = checksum;
            }
        }

        String[] motionStrategies = {"motionCold", "motionReset", "motionWarm"};
        for (int strategy = 0; strategy < 3; strategy++) {
            Arrays.sort(times[strategy]);
            Arrays.sort(allocations[strategy]);
            System.out.printf(Locale.ROOT, "[SPECTRA-PARALLEL-PATH] mode=%s strategy=%s medianNs=%.3f minNs=%.3f maxNs=%.3f bytesPerPath=%.3f avgRootEvaluations=%.3f checksum=%.12g%n", name, motionStrategies[strategy], times[strategy][SAMPLES / 2], times[strategy][0], times[strategy][SAMPLES - 1], allocations[strategy][SAMPLES / 2], strategy == 0 ? Double.NaN : (strategy == 1 ? coldIterations : warmIterations) / (double) (inputs.length * MOTION_FRAMES), sums[strategy]);
        }

        assertTrue(Double.isFinite(sums[0]) && Math.abs(sums[0] - sums[1]) <= Math.abs(sums[0]) * 1.0e-12 && Math.abs(sums[0] - sums[2]) <= Math.abs(sums[0]) * 1.0e-12);
        for (int i = 0; i < WARMUP; i++) evaluatePreparation(inputs, false);
        for (int i = 0; i < WARMUP; i++) evaluatePreparation(inputs, true);
        for (int strategy = 0; strategy < 2; strategy++) {
            double[] preparation = new double[SAMPLES], bytes = new double[SAMPLES];
            for (int sample = 0; sample < SAMPLES; sample++) {
                long before = bean == null ? -1L : bean.getCurrentThreadAllocatedBytes();
                preparation[sample] = evaluatePreparation(inputs, strategy == 1);
                long after = bean == null ? -1L : bean.getCurrentThreadAllocatedBytes();
                bytes[sample] = before < 0L || after < before ? Double.NaN : (after - before) / (double) (inputs.length * ROUNDS);
            }

            Arrays.sort(preparation);
            Arrays.sort(bytes);
            System.out.printf(Locale.ROOT, "[SPECTRA-PARALLEL-PATH] mode=%s strategy=%s medianNs=%.3f bytesPerPreparation=%.3f%n", name, strategy == 0 ? "prepareMediaCost" : "prepareChainCost", preparation[SAMPLES / 2], bytes[SAMPLES / 2]);
        }
    }

    private static double evaluateMotion(WaveParallelPathSolver solver, WaveParallelPathSolver.Path path, Input[] inputs, WavePathGeometry.Point[][] receivers, WaveParallelPathSolver.WarmStart[] states, int strategy) {
        double sum = 0.0;
        long start = System.nanoTime();
        for (int round = 0; round < ROUNDS; round++) {
            if (strategy != 0) for (var state : states) state.reset();
            for (int frame = 0; frame < MOTION_FRAMES; frame++) {
                for (int i = 0; i < inputs.length; i++) {
                    if (strategy == 1) states[i].reset();
                    boolean solved = strategy != 0 ? solver.solveCoherentInto(SOURCE, receivers[i][frame], NORMAL, inputs[i].chain, states[i], path) : solver.solvePreparedChainInto(SOURCE, receivers[i][frame], NORMAL, inputs[i].chain, path);
                    if (!solved) throw new AssertionError("Unsolved moving parallel path");
                    sum += path.distance() + path.delaySeconds() + path.y(0);
                }
            }
        }

        checksum = sum;
        return (System.nanoTime() - start) / (double) (ROUNDS * inputs.length * MOTION_FRAMES);
    }

    private static double evaluatePreparation(Input[] inputs, boolean chain) {
        long start = System.nanoTime();
        for (int round = 0; round < ROUNDS; round++) {
            for (var input : inputs) {
                preparedSink = chain ? WaveParallelPathSolver.prepareChain(input.receiver.x(), input.offsets, input.media) : WaveParallelPathSolver.prepareMedia(input.speeds);
            }
        }

        return (System.nanoTime() - start) / (double) (ROUNDS * inputs.length);
    }

    private static void measure(String name, int mode) {
        Input[] inputs = inputs(mode);
        var solver = new WaveParallelPathSolver();
        var path = new WaveParallelPathSolver.Path();
        for (int i = 0; i < WARMUP; i++) {
            evaluate(solver, path, inputs);
            evaluatePrepared(solver, path, inputs);
            evaluateChain(solver, path, inputs);
        }

        double[][] samples = new double[3][SAMPLES];
        double[][] allocations = new double[3][SAMPLES];
        double[] checksums = new double[3];
        ThreadMXBean bean = ManagementFactory.getThreadMXBean() instanceof ThreadMXBean candidate && candidate.isThreadAllocatedMemorySupported() && candidate.isThreadAllocatedMemoryEnabled() ? candidate : null;
        for (int i = 0; i < SAMPLES; i++) {
            for (int j = 0; j < 3; j++) {
                int strategy = (i + j) % 3;
                long before = bean == null ? -1L : bean.getCurrentThreadAllocatedBytes();
                samples[strategy][i] = switch (strategy) {
                    case 0 -> evaluate(solver, path, inputs);
                    case 1 -> evaluatePrepared(solver, path, inputs);
                    default -> evaluateChain(solver, path, inputs);
                };
                long after = bean == null ? -1L : bean.getCurrentThreadAllocatedBytes();
                allocations[strategy][i] = before < 0L || after < before ? Double.NaN : (after - before) / (double) (ROUNDS * inputs.length);
                checksums[strategy] = checksum;
            }
        }

        String[] strategies = {"oneOff", "preparedMedia", "preparedChain"};
        for (int i = 0; i < strategies.length; i++) {
            Arrays.sort(allocations[i]);
            Arrays.sort(samples[i]);
            double median = samples[i][SAMPLES / 2];
            System.out.printf(Locale.ROOT, "[SPECTRA-PARALLEL-PATH] mode=%s strategy=%s cases=%d medianNs=%.3f minNs=%.3f maxNs=%.3f bytesPerPath=%.3f checksum=%.12g%n", name, strategies[i], CASE_COUNT, median, samples[i][0], samples[i][SAMPLES - 1], allocations[i][SAMPLES / 2], checksums[i]);
            assertTrue(Double.isFinite(checksums[i]) && checksums[i] > 0.0);
            assertTrue(Math.abs(checksums[i] - checksums[0]) <= checksums[0] * 1.0e-12);
        }
    }

    private static double evaluate(WaveParallelPathSolver solver, WaveParallelPathSolver.Path path, Input[] inputs) {
        double sum = 0.0;
        long start = System.nanoTime();
        for (int round = 0; round < ROUNDS; round++) {
            for (Input input : inputs) {
                if (!solver.solveInto(SOURCE, input.receiver, NORMAL, input.offsets, input.speeds, path)) throw new AssertionError("Unsolved parallel path");
                sum += path.distance() + path.delaySeconds() + path.y(0);
            }
        }

        long elapsed = System.nanoTime() - start;
        checksum = sum;
        return elapsed / (double) (ROUNDS * inputs.length);
    }

    private static double evaluatePrepared(WaveParallelPathSolver solver, WaveParallelPathSolver.Path path, Input[] inputs) {
        double sum = 0.0;
        long start = System.nanoTime();
        for (int round = 0; round < ROUNDS; round++) {
            for (Input input : inputs) {
                if (!solver.solvePreparedInto(SOURCE, input.receiver, NORMAL, input.offsets, input.media, path)) throw new AssertionError("Unsolved parallel path");
                sum += path.distance() + path.delaySeconds() + path.y(0);
            }
        }

        long elapsed = System.nanoTime() - start;
        checksum = sum;
        return elapsed / (double) (ROUNDS * inputs.length);
    }

    private static double evaluateChain(WaveParallelPathSolver solver, WaveParallelPathSolver.Path path, Input[] inputs) {
        double sum = 0.0;
        long start = System.nanoTime();
        for (int round = 0; round < ROUNDS; round++) {
            for (Input input : inputs) {
                if (!solver.solvePreparedChainInto(SOURCE, input.receiver, NORMAL, input.chain, path)) throw new AssertionError("Unsolved parallel path");
                sum += path.distance() + path.delaySeconds() + path.y(0);
            }
        }

        long elapsed = System.nanoTime() - start;
        checksum = sum;
        return elapsed / (double) (ROUNDS * inputs.length);
    }

    private static Input[] inputs(int mode) {
        Random random = new Random(43);
        Input[] inputs = new Input[CASE_COUNT];
        for (int k = 0; k < inputs.length; k++) {
            int count = mode == 6 ? 12 : mode == 4 ? 1 + random.nextInt(8) : mode == 3 ? 3 : 2;
            double[] offsets = new double[count], speeds = new double[count + 1];
            double x = 0.0;
            for (int i = 0; i <= count; i++) {
                x += 0.01 + random.nextDouble() * 20.0;
                if (i < count) offsets[i] = x;
                speeds[i] = mode == 6 ? 300.0 / (1 + i % 4) : mode == 0 ? 300.0 : mode == 4 ? 100.0 + random.nextDouble() * 2900.0 : i == 0 || i == count ? 300.0 : 150.0;
            }

            if (mode == 3) {
                offsets[0] = 3.0;
                offsets[1] = 8.0;
                offsets[2] = 3.0;
                x = 1.0;
            }

            double y = mode == 1 ? 0.0 : mode == 5 ? 100_000.0 + random.nextDouble() * 100_000.0 : random.nextDouble() * 256.0;
            double z = mode == 1 ? 0.0 : random.nextDouble() * 256.0;
            var media = WaveParallelPathSolver.prepareMedia(speeds);
            inputs[k] = new Input(new WavePathGeometry.Point(x, y, z), offsets, speeds, media, WaveParallelPathSolver.prepareChain(x, offsets, media));
        }

        return inputs;
    }
}