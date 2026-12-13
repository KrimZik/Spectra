package com.krimzik.spectra.math;

import com.sun.management.ThreadMXBean;
import org.junit.jupiter.api.Test;

import java.lang.management.ManagementFactory;
import java.util.Arrays;
import java.util.Locale;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

class WaveMixedPathSolverBenchmarkTest {
    private static final int CASES = 64;
    private static final int FRAMES = 16;
    private static final int ROUNDS = 12;
    private static final int SAMPLES = 7;
    private static volatile double checksum;
    private static volatile long iterations;

    @Test
    void measureMixedPaths() {
        measure("nonparallelRefraction", 2, false);
        measure("mixedTwo", 2, true);
        measure("mixedFour", 4, true);
        measure("mixedEight", 8, true);
    }

    @Test
    void measureFactorReuse() {
        for (int interfaces : new int[]{2, 4, 8}) {
            measureMotion(interfaces, false);
            measureMotion(interfaces, true);
        }
    }

    @Test
    void measureReceiverBatches() {
        for (int receivers : new int[]{16, 64}) {
            measureBatch("nonparallelRefraction", 2, false, receivers);
            measureBatch("mixedTwo", 2, true, receivers);
            measureBatch("mixedFour", 4, true, receivers);
            measureBatch("mixedEight", 8, true, receivers);
        }
    }

    @Test
    void measureMovingBatches() {
        for (int count : new int[]{2, 4, 8}) {
            measureMovingBatch(count, false);
            measureMovingBatch(count, true);
        }
    }

    private static void measureMovingBatch(int count, boolean irregular) {
        int cases = 32, frames = 16, receivers = 64, rounds = 3;
        Random random = new Random(13842 + count);
        var sources = new WavePathGeometry.Point[cases][frames];
        var x = new double[cases][frames][receivers];
        var y = new double[cases][frames][receivers];
        var z = new double[cases][frames][receivers];
        var solvers = new WaveMixedPathSolver[2][cases];
        var paths = new WaveParallelPathSolver.Path[receivers];
        for (int i = 0; i < receivers; i++) paths[i] = new WaveParallelPathSolver.Path();
        for (int i = 0; i < cases; i++) {
            var input = WaveMixedPathSolverTest.input(random, count, count > 2);
            for (int strategy = 0; strategy < 2; strategy++) {
                solvers[strategy][i] = new WaveMixedPathSolver();
                input.configure(solvers[strategy][i], false);
            }
            var source = input.points()[0];
            var receiver = input.points()[count + 1];
            for (int f = 0; f < frames; f++) {
                double dx = (irregular ? f % 3 - 1 : f) * 0.0002;
                double dy = (irregular ? f % 4 - 2 : -f * 0.7) * 0.00015;
                double dz = (irregular ? f % 2 == 0 ? 1 : -1 : f * 0.5) * 0.0001;
                sources[i][f] = new WavePathGeometry.Point(source.x() + dy * 0.3, source.y() - dz * 0.2, source.z() + dx * 0.1);
                for (int j = 0; j < receivers; j++) {
                    double shift = j * 0.002;
                    x[i][f][j] = receiver.x() + shift + dx;
                    y[i][f][j] = receiver.y() - shift * 0.7 + dy;
                    z[i][f][j] = receiver.z() + shift * 0.5 + dz;
                }
            }
        }
        long[] stats = new long[2];
        for (int i = 0; i < 10; i++) for (int strategy = 0; strategy < 2; strategy++) evaluateMovingBatch(sources, x, y, z, solvers[strategy], paths, strategy, rounds, stats);
        ThreadMXBean bean = ManagementFactory.getThreadMXBean() instanceof ThreadMXBean candidate && candidate.isThreadAllocatedMemorySupported() && candidate.isThreadAllocatedMemoryEnabled() ? candidate : null;
        double[][] times = new double[2][SAMPLES], allocations = new double[2][SAMPLES], hits = new double[2][SAMPLES], corrections = new double[2][SAMPLES];
        double[] sums = new double[2];
        int pathsCount = cases * frames * receivers * rounds;
        for (int sample = 0; sample < SAMPLES; sample++) {
            for (int i = 0; i < 2; i++) {
                int strategy = (sample + i) % 2;
                long before = bean == null ? -1 : bean.getCurrentThreadAllocatedBytes();
                times[strategy][sample] = evaluateMovingBatch(sources, x, y, z, solvers[strategy], paths, strategy, rounds, stats);
                long after = bean == null ? -1 : bean.getCurrentThreadAllocatedBytes();
                allocations[strategy][sample] = before < 0 || after < before ? Double.NaN : (after - before) / (double) pathsCount;
                hits[strategy][sample] = stats[0] * 100.0 / (cases * frames * rounds);
                corrections[strategy][sample] = stats[1] * 100.0 / pathsCount;
                sums[strategy] = checksum;
            }
        }
        assertEquals(sums[0], sums[1], Math.abs(sums[0]) * 1e-12);
        for (int strategy = 0; strategy < 2; strategy++) {
            Arrays.sort(times[strategy]);
            Arrays.sort(allocations[strategy]);
            Arrays.sort(hits[strategy]);
            Arrays.sort(corrections[strategy]);
            System.out.printf(Locale.ROOT, "[SPECTRA-MOVING-BATCH] mode=%s interfaces=%d receivers=%d strategy=%s medianNs=%.3f minNs=%.3f maxNs=%.3f bytesPerPath=%.3f movingAnchorBatchPct=%.3f correctionLanePct=%.3f checksum=%.12g%n", irregular ? "irregular" : "regular", count, receivers, strategy == 0 ? "freshAnchors" : "movingAnchors", times[strategy][SAMPLES / 2], times[strategy][0], times[strategy][SAMPLES - 1], allocations[strategy][SAMPLES / 2], hits[strategy][SAMPLES / 2], corrections[strategy][SAMPLES / 2], sums[strategy]);
        }
    }

    private static double evaluateMovingBatch(WavePathGeometry.Point[][] sources, double[][][] x, double[][][] y, double[][][] z, WaveMixedPathSolver[] solvers, WaveParallelPathSolver.Path[] paths, int strategy, int rounds, long[] stats) {
        long start = System.nanoTime(), hits = 0, corrections = 0;
        double sum = 0.0;
        for (int round = 0; round < rounds; round++) {
            for (int i = 0; i < solvers.length; i++) {
                var solver = solvers[i];
                for (int f = 0; f < sources[i].length; f++) {
                    var source = sources[i][f];
                    if (strategy == 0) solver.invalidateBatchAnchors();
                    if (solver.solveReceiversInto(source.x(), source.y(), source.z(), x[i][f], y[i][f], z[i][f], 0, paths.length, paths) != paths.length) throw new AssertionError("Unsolved moving batch");
                    if (solver.predictedAnchorHits() > 0) hits++;
                    corrections += solver.batchCorrectionLanes();
                    for (int j = 0; j < paths.length; j++) {
                        var path = paths[j];
                        sum += path.distance() + path.delaySeconds() + path.x(0) + path.y(path.count() - 1);
                    }
                }
            }
        }
        checksum = sum;
        stats[0] = hits;
        stats[1] = corrections;
        return (System.nanoTime() - start) / (double) (solvers.length * sources[0].length * paths.length * rounds);
    }

    private static void measureBatch(String name, int interfaces, boolean mixed, int receivers) {
        Random random = new Random(13842 + interfaces);
        var sources = new WavePathGeometry.Point[CASES];
        var x = new double[CASES][receivers];
        var y = new double[CASES][receivers];
        var z = new double[CASES][receivers];
        var solvers = new WaveMixedPathSolver[5][CASES];
        var paths = new WaveParallelPathSolver.Path[receivers];
        var reference = new WaveParallelPathSolver.Path();
        for (int i = 0; i < receivers; i++) paths[i] = new WaveParallelPathSolver.Path();
        for (int i = 0; i < CASES; i++) {
            var input = WaveMixedPathSolverTest.input(random, interfaces, mixed);
            sources[i] = input.points()[0];
            for (int strategy = 0; strategy < solvers.length; strategy++) {
                solvers[strategy][i] = new WaveMixedPathSolver();
                input.configure(solvers[strategy][i], false);
            }
            var receiver = input.points()[interfaces + 1];
            for (int frame = 0; frame < receivers; frame++) {
                double shift = frame * 0.002;
                x[i][frame] = receiver.x() + shift;
                y[i][frame] = receiver.y() - shift * 0.7;
                z[i][frame] = receiver.z() + shift * 0.5;
            }
            var source = sources[i];
            assertEquals(receivers, solvers[3][i].solveReceiversInto(source.x(), source.y(), source.z(), x[i], y[i], z[i], 0, receivers, paths));
            for (int frame = 0; frame < receivers; frame++) {
                assertTrue(solvers[0][i].solveInto(source.x(), source.y(), source.z(), x[i][frame], y[i][frame], z[i][frame], reference));
                assertEquals(reference.distance(), paths[frame].distance(), 1e-9);
                assertEquals(reference.delaySeconds(), paths[frame].delaySeconds(), 1e-11);
                for (int j = 0; j < interfaces; j++) {
                    assertEquals(reference.x(j), paths[frame].x(j), 1e-8);
                    assertEquals(reference.y(j), paths[frame].y(j), 1e-8);
                    assertEquals(reference.z(j), paths[frame].z(j), 1e-8);
                }
            }
        }
        long[] stats = new long[3];
        for (int i = 0; i < 8; i++) {
            for (int strategy = 0; strategy < 5; strategy++) evaluateBatch(sources, x, y, z, solvers[strategy], paths, strategy, stats);
        }
        ThreadMXBean bean = ManagementFactory.getThreadMXBean() instanceof ThreadMXBean candidate && candidate.isThreadAllocatedMemorySupported() && candidate.isThreadAllocatedMemoryEnabled() ? candidate : null;
        double[][] times = new double[5][SAMPLES], allocations = new double[5][SAMPLES], hits = new double[5][SAMPLES], corrections = new double[5][SAMPLES], anchorHits = new double[5][SAMPLES];
        double[] sums = new double[5];
        int pathCount = CASES * receivers * ROUNDS;
        for (int sample = 0; sample < SAMPLES; sample++) {
            for (int i = 0; i < 5; i++) {
                int strategy = (sample + i) % 5;
                long before = bean == null ? -1L : bean.getCurrentThreadAllocatedBytes();
                times[strategy][sample] = evaluateBatch(sources, x, y, z, solvers[strategy], paths, strategy, stats);
                long after = bean == null ? -1L : bean.getCurrentThreadAllocatedBytes();
                allocations[strategy][sample] = before < 0L || after < before ? Double.NaN : (after - before) / (double) pathCount;
                sums[strategy] = checksum;
                hits[strategy][sample] = stats[0] * 100.0 / pathCount;
                corrections[strategy][sample] = stats[1] * 100.0 / pathCount;
                anchorHits[strategy][sample] = stats[2] * 100.0 / (CASES * ROUNDS);
            }
        }
        for (int strategy = 0; strategy < 5; strategy++) {
            assertEquals(sums[0], sums[strategy], Math.abs(sums[0]) * 1e-12);
            Arrays.sort(times[strategy]);
            Arrays.sort(allocations[strategy]);
            Arrays.sort(hits[strategy]);
            Arrays.sort(corrections[strategy]);
            Arrays.sort(anchorHits[strategy]);
            System.out.printf(Locale.ROOT, "[SPECTRA-MIXED-BATCH] mode=%s interfaces=%d receivers=%d strategy=%s medianNs=%.3f minNs=%.3f maxNs=%.3f bytesPerPath=%.3f batchHitPct=%.3f correctionLanePct=%.3f anchorReuseBatchPct=%.3f checksum=%.12g%n", name, interfaces, receivers, strategy == 0 ? "scalarCold" : strategy == 1 ? "scalarCoherent" : strategy == 2 ? "sharedScalar" : strategy == 3 ? "vectorBatch" : "cachedBatch", times[strategy][SAMPLES / 2], times[strategy][0], times[strategy][SAMPLES - 1], allocations[strategy][SAMPLES / 2], hits[strategy][SAMPLES / 2], corrections[strategy][SAMPLES / 2], anchorHits[strategy][SAMPLES / 2], sums[strategy]);
        }
    }

    private static double evaluateBatch(WavePathGeometry.Point[] sources, double[][] x, double[][] y, double[][] z, WaveMixedPathSolver[] solvers, WaveParallelPathSolver.Path[] paths, int strategy, long[] stats) {
        double sum = 0.0;
        long hits = 0, corrections = 0, anchorHits = 0;
        int receivers = paths.length;
        long start = System.nanoTime();
        for (int round = 0; round < ROUNDS; round++) {
            for (int i = 0; i < CASES; i++) {
                var source = sources[i];
                var solver = solvers[i];
                double sx = source.x(), sy = source.y(), sz = source.z();
                if (strategy >= 2) {
                    if (strategy == 3) solver.invalidateBatchAnchors();
                    int solved = strategy == 2 ? solver.solveReceiversScalarInto(sx, sy, sz, x[i], y[i], z[i], 0, receivers, paths) : solver.solveReceiversInto(sx, sy, sz, x[i], y[i], z[i], 0, receivers, paths);
                    if (solved != receivers) throw new AssertionError("Unsolved receiver batch");
                    hits += solver.batchPredictionHits();
                    corrections += solver.batchCorrectionLanes();
                    if (solver.batchAnchorHits() > 0) anchorHits++;
                } else {
                    for (int frame = 0; frame < receivers; frame++) {
                        if (!(strategy == 1 ? solver.solveCoherentInto(sx, sy, sz, x[i][frame], y[i][frame], z[i][frame], paths[frame]) : solver.solveInto(sx, sy, sz, x[i][frame], y[i][frame], z[i][frame], paths[frame]))) throw new AssertionError("Unsolved receiver path");
                    }
                }
                for (int frame = 0; frame < receivers; frame++) {
                    var path = paths[frame];
                    sum += path.distance() + path.delaySeconds() + path.x(0) + path.y(path.count() - 1);
                }
            }
        }
        checksum = sum;
        stats[0] = hits;
        stats[1] = corrections;
        stats[2] = anchorHits;
        return (System.nanoTime() - start) / (double) (CASES * receivers * ROUNDS);
    }

    private static void measureMotion(int interfaces, boolean irregular) {
        Random random = new Random(834562 + interfaces);
        var inputs = new WaveMixedPathSolverTest.Input[CASES];
        var receivers = new WavePathGeometry.Point[CASES][FRAMES];
        var sources = new WavePathGeometry.Point[CASES][FRAMES];
        var plain = new WaveMixedPathSolver[CASES];
        var optimized = new WaveMixedPathSolver[CASES];
        var a = new WaveParallelPathSolver.Path();
        var b = new WaveParallelPathSolver.Path();
        for (int i = 0; i < CASES; i++) {
            var input = inputs[i] = WaveMixedPathSolverTest.input(random, interfaces, interfaces > 2);
            plain[i] = new WaveMixedPathSolver(false);
            optimized[i] = new WaveMixedPathSolver();
            input.configure(plain[i], false);
            input.configure(optimized[i], false);
            var source = input.points()[0];
            var receiver = input.points()[interfaces + 1];
            for (int frame = 0; frame < FRAMES; frame++) {
                double shift = frame * 0.0001;
                double x = irregular ? (frame % 3 - 1) * 0.0002 : shift;
                double y = irregular ? (frame % 4 - 2) * 0.00015 : -shift * 0.7;
                double z = irregular ? (frame % 2 == 0 ? 0.0001 : -0.0001) : shift * 0.5;
                var sx = sources[i][frame] = new WavePathGeometry.Point(source.x() + y * 0.3, source.y() - z * 0.2, source.z() + x * 0.1);
                var rx = receivers[i][frame] = new WavePathGeometry.Point(receiver.x() + x, receiver.y() + y, receiver.z() + z);
                assertTrue(plain[i].solveCoherentInto(sx, rx, a));
                assertTrue(optimized[i].solveCoherentInto(sx, rx, b));
                assertEquals(a.distance(), b.distance(), 1e-9);
                assertEquals(a.delaySeconds(), b.delaySeconds(), 1e-11);
                for (int j = 0; j < interfaces; j++) {
                    assertEquals(a.x(j), b.x(j), 1e-8);
                    assertEquals(a.y(j), b.y(j), 1e-8);
                    assertEquals(a.z(j), b.z(j), 1e-8);
                }
            }
        }
        var stats = new long[3];
        for (int i = 0; i < 4; i++) {
            evaluateMotion(sources, receivers, plain, a, stats);
            evaluateMotion(sources, receivers, optimized, b, stats);
        }
        ThreadMXBean bean = ManagementFactory.getThreadMXBean() instanceof ThreadMXBean candidate && candidate.isThreadAllocatedMemorySupported() && candidate.isThreadAllocatedMemoryEnabled() ? candidate : null;
        double[][] times = new double[2][SAMPLES], allocations = new double[2][SAMPLES], factorHits = new double[2][SAMPLES], implicitHits = new double[2][SAMPLES], steps = new double[2][SAMPLES];
        double[] sums = new double[2];
        int paths = CASES * FRAMES * ROUNDS;
        for (int sample = 0; sample < SAMPLES; sample++) {
            for (int i = 0; i < 2; i++) {
                int strategy = (sample + i) % 2;
                long before = bean == null ? -1L : bean.getCurrentThreadAllocatedBytes();
                times[strategy][sample] = evaluateMotion(sources, receivers, strategy == 0 ? plain : optimized, strategy == 0 ? a : b, stats);
                long after = bean == null ? -1L : bean.getCurrentThreadAllocatedBytes();
                allocations[strategy][sample] = before < 0L || after < before ? Double.NaN : (after - before) / (double) paths;
                steps[strategy][sample] = stats[0] / (double) paths;
                factorHits[strategy][sample] = stats[1] * 100.0 / paths;
                implicitHits[strategy][sample] = stats[2] * 100.0 / paths;
                sums[strategy] = checksum;
            }
        }
        assertEquals(sums[0], sums[1], Math.abs(sums[0]) * 1e-12);
        for (int strategy = 0; strategy < 2; strategy++) {
            Arrays.sort(times[strategy]);
            Arrays.sort(allocations[strategy]);
            Arrays.sort(steps[strategy]);
            Arrays.sort(factorHits[strategy]);
            Arrays.sort(implicitHits[strategy]);
            System.out.printf(Locale.ROOT, "[SPECTRA-MIXED-MOTION] mode=%s interfaces=%d strategy=%s medianNs=%.3f minNs=%.3f maxNs=%.3f bytesPerPath=%.3f avgIterations=%.3f factorHitPct=%.3f implicitHitPct=%.3f checksum=%.12g%n", irregular ? "irregular" : "microstep", interfaces, strategy == 0 ? "secant" : "factorReuse", times[strategy][SAMPLES / 2], times[strategy][0], times[strategy][SAMPLES - 1], allocations[strategy][SAMPLES / 2], steps[strategy][SAMPLES / 2], factorHits[strategy][SAMPLES / 2], implicitHits[strategy][SAMPLES / 2], sums[strategy]);
        }
    }

    private static double evaluateMotion(WavePathGeometry.Point[][] sources, WavePathGeometry.Point[][] receivers, WaveMixedPathSolver[] solvers, WaveParallelPathSolver.Path path, long[] stats) {
        double sum = 0.0;
        long steps = 0, factors = 0, predictions = 0;
        long start = System.nanoTime();
        for (int round = 0; round < ROUNDS; round++) {
            for (int frame = 0; frame < FRAMES; frame++) {
                for (int i = 0; i < CASES; i++) {
                    var solver = solvers[i];
                    if (!solver.solveCoherentInto(sources[i][frame], receivers[i][frame], path)) throw new AssertionError("Unsolved mixed path");
                    sum += path.distance() + path.delaySeconds() + path.x(0) + path.y(path.count() - 1);
                    steps += solver.iterations();
                    if (solver.reusedFactor()) factors++;
                    if (solver.usedImplicitPrediction()) predictions++;
                }
            }
        }
        checksum = sum;
        stats[0] = steps;
        stats[1] = factors;
        stats[2] = predictions;
        return (System.nanoTime() - start) / (double) (CASES * FRAMES * ROUNDS);
    }

    private static void measure(String name, int interfaces, boolean mixed) {
        Random random = new Random(13842 + interfaces);
        var inputs = new WaveMixedPathSolverTest.Input[CASES];
        var receivers = new WavePathGeometry.Point[CASES][FRAMES];
        var cold = new WaveMixedPathSolver[CASES];
        var warm = new WaveMixedPathSolver[CASES];
        var a = new WaveParallelPathSolver.Path();
        var b = new WaveParallelPathSolver.Path();
        for (int i = 0; i < CASES; i++) {
            var input = inputs[i] = WaveMixedPathSolverTest.input(random, interfaces, mixed);
            cold[i] = new WaveMixedPathSolver();
            warm[i] = new WaveMixedPathSolver();
            input.configure(cold[i], false);
            input.configure(warm[i], false);
            var receiver = input.points()[interfaces + 1];
            for (int frame = 0; frame < FRAMES; frame++) {
                double shift = frame * 0.002;
                var moving = receivers[i][frame] = new WavePathGeometry.Point(receiver.x() + shift, receiver.y() - shift * 0.7, receiver.z() + shift * 0.5);
                assertTrue(cold[i].solveInto(input.points()[0], moving, a));
                assertTrue(warm[i].solveCoherentInto(input.points()[0], moving, b));
                assertEquals(a.delaySeconds(), b.delaySeconds(), 1e-11);
                assertEquals(a.distance(), b.distance(), 1e-9);
                for (int j = 0; j < interfaces; j++) {
                    assertEquals(a.x(j), b.x(j), 1e-8);
                    assertEquals(a.y(j), b.y(j), 1e-8);
                    assertEquals(a.z(j), b.z(j), 1e-8);
                }
            }
        }
        for (int i = 0; i < 4; i++) {
            evaluate(inputs, receivers, cold, a, 0);
            evaluate(inputs, receivers, warm, b, 1);
            evaluate(inputs, receivers, cold, a, 2);
        }
        ThreadMXBean bean = ManagementFactory.getThreadMXBean() instanceof ThreadMXBean candidate && candidate.isThreadAllocatedMemorySupported() && candidate.isThreadAllocatedMemoryEnabled() ? candidate : null;
        double[][] times = new double[3][SAMPLES], allocations = new double[3][SAMPLES], steps = new double[3][SAMPLES];
        double[] sums = new double[3];
        int paths = CASES * FRAMES * ROUNDS;
        for (int sample = 0; sample < SAMPLES; sample++) {
            for (int i = 0; i < 3; i++) {
                int strategy = (sample + i) % 3;
                long before = bean == null ? -1L : bean.getCurrentThreadAllocatedBytes();
                times[strategy][sample] = evaluate(inputs, receivers, strategy == 1 ? warm : cold, strategy == 1 ? b : a, strategy);
                long after = bean == null ? -1L : bean.getCurrentThreadAllocatedBytes();
                allocations[strategy][sample] = before < 0L || after < before ? Double.NaN : (after - before) / (double) paths;
                steps[strategy][sample] = iterations / (double) paths;
                sums[strategy] = checksum;
            }
        }
        assertEquals(sums[0], sums[1], Math.abs(sums[0]) * 1e-12);
        assertEquals(sums[0], sums[2], Math.abs(sums[0]) * 1e-12);
        for (int strategy = 0; strategy < 3; strategy++) {
            Arrays.sort(times[strategy]);
            Arrays.sort(allocations[strategy]);
            Arrays.sort(steps[strategy]);
            System.out.printf(Locale.ROOT, "[SPECTRA-MIXED-PATH] mode=%s interfaces=%d strategy=%s medianNs=%.3f minNs=%.3f maxNs=%.3f bytesPerPath=%.3f avgIterations=%.3f checksum=%.12g%n", name, interfaces, strategy == 0 ? "cold" : strategy == 1 ? "coherent" : "captureSetupAndSolve", times[strategy][SAMPLES / 2], times[strategy][0], times[strategy][SAMPLES - 1], allocations[strategy][SAMPLES / 2], steps[strategy][SAMPLES / 2], sums[strategy]);
        }
    }

    private static double evaluate(WaveMixedPathSolverTest.Input[] inputs, WavePathGeometry.Point[][] receivers, WaveMixedPathSolver[] solvers, WaveParallelPathSolver.Path path, int strategy) {
        double sum = 0.0;
        long steps = 0;
        long start = System.nanoTime();
        for (int round = 0; round < ROUNDS; round++) {
            for (int frame = 0; frame < FRAMES; frame++) {
                for (int i = 0; i < CASES; i++) {
                    var solver = solvers[i];
                    var source = inputs[i].points()[0];
                    var receiver = receivers[i][frame];
                    if (strategy == 2) inputs[i].configure(solver, false);
                    if (!(strategy == 1 ? solver.solveCoherentInto(source, receiver, path) : solver.solveInto(source, receiver, path))) throw new AssertionError("Unsolved mixed path");
                    sum += path.distance() + path.delaySeconds() + path.x(0) + path.y(path.count() - 1);
                    steps += solver.iterations();
                }
            }
        }
        checksum = sum;
        iterations = steps;
        return (System.nanoTime() - start) / (double) (CASES * FRAMES * ROUNDS);
    }
}
