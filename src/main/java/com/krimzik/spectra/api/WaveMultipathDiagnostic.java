package com.krimzik.spectra.api;

import com.krimzik.spectra.math.WaveMultipathMath;
import org.jetbrains.annotations.ApiStatus;

import java.lang.management.ManagementFactory;
import java.util.Arrays;
import java.util.Locale;
import java.util.Random;
import java.util.function.Consumer;

@ApiStatus.Internal
public final class WaveMultipathDiagnostic {
    private static final int MAX_PATHS = 8, ROUNDS = 5;
    private static final int[] PATH_COUNTS = {1, 2, 4, 6, 8};
    private static final String[] MODES = {"coherent", "stationarySpectral", "shiftedSpectral"};
    private static final FrequencySignal SIGNAL = new FrequencySignal(915_000_127.0, 1.0, 0.3, FrequencyPower.SPEED_OF_LIGHT);
    private static final long TICK = 1234567L;
    private static volatile double sink;

    private WaveMultipathDiagnostic() {}

    public static void run(int requestedPairs, Consumer<String> logger) {
        int pairs = Math.max(1, Math.min(65536, requestedPairs));
        var input = new Input(pairs);
        var memory = ManagementFactory.getThreadMXBean() instanceof com.sun.management.ThreadMXBean bean && bean.isThreadAllocatedMemorySupported() ? bean : null;
        if (memory != null && !memory.isThreadAllocatedMemoryEnabled()) {
            try { memory.setThreadAllocatedMemoryEnabled(true); } catch (RuntimeException ignored) { memory = null; }
        }
        long thread = Thread.currentThread().threadId();
        for (int paths : PATH_COUNTS) for (int mode = 0; mode < MODES.length; mode++) {
            execute(input, paths, mode);
            execute(input, paths, mode);
        }
        for (int paths : PATH_COUNTS) for (int mode = 0; mode < MODES.length; mode++) {
            long[] nanos = new long[ROUNDS], bytes = new long[ROUNDS];
            double checksum = Double.NaN;
            boolean consistent = true;
            for (int round = 0; round < ROUNDS; round++) {
                long allocated = memory == null ? -1 : memory.getThreadAllocatedBytes(thread);
                long start = System.nanoTime();
                double value = execute(input, paths, mode);
                nanos[round] = System.nanoTime() - start;
                long end = memory == null ? -1 : memory.getThreadAllocatedBytes(thread);
                bytes[round] = allocated < 0 || end < 0 ? -1 : end - allocated;
                if (round == 0) checksum = value;
                else consistent &= Double.doubleToLongBits(value) == Double.doubleToLongBits(checksum);
                sink = value;
            }
            Arrays.sort(nanos);
            Arrays.sort(bytes);
            logger.accept(String.format(Locale.ROOT, "MULTIPATH_MATH mode=%s paths=%d pairs=%d workers=1 medianMs=%.3f nsPerPair=%.2f nsPerInputPath=%.2f allocatedB=%d consistent=%b checksum=%.12g storage=%s", MODES[mode], paths, pairs, nanos[ROUNDS / 2] * 1e-6, (double) nanos[ROUNDS / 2] / pairs, (double) nanos[ROUNDS / 2] / (pairs * paths), bytes[ROUNDS / 2], consistent, checksum, mode == 0 ? "accumulator" : "packed"));
        }
    }

    private static double execute(Input input, int paths, int mode) {
        var accumulator = new WaveMultipathMath.Accumulator();
        double sum = 0.0;
        for (int i = 0; i < input.amplitudes.length; i += MAX_PATHS) {
            if (mode == 0) {
                accumulator.reset();
                for (int j = i; j < i + paths; j++) accumulator.add(input.amplitudes[j], SIGNAL.frequencyHz(), input.delays[j], input.offsets[j]);
                var wave = accumulator.result();
                sum += wave.amplitude() + wave.phaseRadians() + wave.power();
            } else {
                var builder = new FrequencySpectralReception.Builder(SIGNAL, TICK, SIGNAL.frequencyHz(), 200.0, 200.0, paths);
                for (int j = i; j < i + paths; j++) builder.add(mode == 1 ? SIGNAL.frequencyHz() : input.shifted[j], input.amplitudes[j], input.delays[j], input.offsets[j]);
                var wave = builder.finish(builder.gain(mode == 1 ? SIGNAL.frequencyHz() : input.shifted[i]));
                sum += wave.amplitude() + wave.phase() + wave.directPowerFraction() + wave.components().size();
            }
        }
        return sum;
    }

    private static final class Input {
        final double[] amplitudes, delays, offsets, shifted;

        Input(int pairs) {
            int length = pairs * MAX_PATHS;
            amplitudes = new double[length]; delays = new double[length]; offsets = new double[length]; shifted = new double[length];
            var random = new Random(193L);
            for (int i = 0; i < length; i++) {
                amplitudes[i] = (0.2 + random.nextDouble() * 0.8) / (1 + i % MAX_PATHS);
                delays[i] = (1.0 + random.nextDouble() * 256.0) / SIGNAL.propagationSpeed();
                offsets[i] = SIGNAL.phaseRadians() + (i % 2 == 0 ? 0.0 : Math.PI);
                shifted[i] = SIGNAL.frequencyHz() + (random.nextDouble() * 2.0 - 1.0) * 250.0;
            }
        }
    }
}