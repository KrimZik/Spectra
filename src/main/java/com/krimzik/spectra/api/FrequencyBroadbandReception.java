package com.krimzik.spectra.api;

import com.krimzik.spectra.math.FrequencyMath;

import java.util.Arrays;

final class FrequencyBroadbandReception {
    private static final double[] NO_BREAKPOINTS = new double[0];
    private static final int MAX_EVALUATIONS = 513;
    private static final int MAX_DEPTH = 10;
    private static final double RELATIVE_ERROR = 1.0e-4;
    private static final double ENVELOPE_ERROR = 1.0e-7;

    private static final ThreadLocal<Integrator> INTEGRATORS = ThreadLocal.withInitial(Integrator::new);
    private static final ThreadLocal<BandSamples> BAND_SAMPLES = ThreadLocal.withInitial(BandSamples::new);

    private FrequencyBroadbandReception() {}

    @FunctionalInterface
    interface PathSampler {
        void sample(double frequency, Paths paths);
    }

    record Result(double amplitude, double delay, double phase) {}

    static final class Paths {
        private final double[] amplitudes = new double[8], delays = new double[8], phases = new double[8];
        private int count;
        private boolean valid;

        private void reset() {
            count = 0;
            valid = true;
        }

        void add(double amplitude, double delay, double phase) {
            if (count == amplitudes.length || !Double.isFinite(amplitude) || !Double.isFinite(delay) || delay < 0.0 || !Double.isFinite(phase)) {
                valid = false;
                return;
            }
            amplitudes[count] = amplitude;
            delays[count] = delay;
            phases[count++] = phase;
        }

        int activeCount() {
            int active = 0;
            for (int i = 0; i < count; i++) if (amplitudes[i] > 0.0) active++;
            return active;
        }

        private double phase(double frequency) {
            if (count == 1) return FrequencyMath.phaseAtTime(frequency, 0.0, phases[0], delays[0]);
            double real = 0.0, imaginary = 0.0;
            for (int i = 0; i < count; i++) {
                double phase = FrequencyMath.phaseAtTime(frequency, 0.0, phases[i], delays[i]);
                real = Math.fma(amplitudes[i], Math.cos(phase), real);
                imaginary = Math.fma(amplitudes[i], Math.sin(phase), imaginary);
            }
            return Math.atan2(imaginary, real);
        }

        private double bound() {
            double sum = 0.0;
            for (int i = 0; i < count; i++) sum += Math.abs(amplitudes[i]);
            return sum * sum;
        }

        private double integral(double carrier, double width, double receiverOffset, double bandwidth, double skirt, double a, double b) {
            double half = (b - a) * 0.5;
            double lowGain = skirt == 0.0 ? 1.0 : FrequencySpectrum.filterGain(receiverOffset + a, bandwidth, skirt);
            double highGain = skirt == 0.0 ? 1.0 : FrequencySpectrum.filterGain(receiverOffset + b, bandwidth, skirt);
            return power(carrier, a + half, half, lowGain, highGain) * ((b - a) / width);
        }

        private double power(double carrier, double offset, double halfWidth, double lowGain, double highGain) {
            if (!valid || count == 0) return Double.NaN;
            double gain = (lowGain + highGain) * 0.5;
            double slope = (highGain - lowGain) * 0.5;
            double power = 0.0;
            for (int i = 0; i < count; i++) {
                double amplitude = amplitudes[i];
                power = Math.fma(amplitude * amplitude, gain, power);
                for (int j = 0; j < i; j++) {
                    double delta = delays[i] - delays[j];
                    double angle = Math.PI * (halfWidth * delta) * 2.0;
                    double advance = FrequencyMath.phaseAdvanceRadians(carrier, Math.abs(delta));
                    if (delta < 0.0) advance = -advance;
                    double offsetAdvance = FrequencyMath.phaseAdvanceRadians(Math.abs(offset), Math.abs(delta));
                    if (Math.copySign(1.0, offset) != Math.copySign(1.0, delta)) offsetAdvance = -offsetAdvance;
                    double phase = reducePhase(phases[i]) - reducePhase(phases[j]) - advance - offsetAdvance;
                    double sinc = sinc(angle);
                    double correlation = gain * Math.cos(phase) * sinc;
                    if (slope != 0.0) correlation += slope * Math.sin(phase) * firstMoment(angle, sinc);
                    power = Math.fma(2.0 * amplitude * amplitudes[j], correlation, power);
                }
            }
            return Math.max(0.0, power);
        }
    }

    private static double reducePhase(double phase) {
        return Math.abs(phase) < FrequencyMath.TWO_PI ? phase : phase % FrequencyMath.TWO_PI;
    }

    private static double sinc(double angle) {
        if (Math.abs(angle) < 1.0e-3) {
            double square = angle * angle;
            return 1.0 + square * (-1.0 / 6.0 + square / 120.0);
        }
        return Math.sin(angle) / angle;
    }

    private static double firstMoment(double angle, double sinc) {
        if (Math.abs(angle) < 1.0e-3) {
            double square = angle * angle;
            return angle * (1.0 / 3.0 + square * (-1.0 / 30.0 + square / 840.0));
        }
        return (sinc - Math.cos(angle)) / angle;
    }

    static Result evaluate(FrequencySignal signal, double frequency, double bandwidth, double skirt, double[] materialBreakpoints, PathSampler sampler) {
        return evaluate(signal, frequency, bandwidth, skirt, materialBreakpoints, sampler, null);
    }

    static Result evaluate(FrequencySignal signal, double frequency, double bandwidth, double skirt, double[] materialBreakpoints, boolean variablePaths, PathSampler sampler) {
        return evaluate(signal, frequency, bandwidth, skirt, variablePaths && materialBreakpoints == null ? NO_BREAKPOINTS : materialBreakpoints, sampler);
    }

    private static Result evaluate(FrequencySignal signal, double frequency, double bandwidth, double skirt, double[] materialBreakpoints, PathSampler sampler, double[] individualPower) {
        double width = signal.bandwidthHz();
        if (!(width > 0.0)) throw new IllegalArgumentException("Expected a broadband signal");
        var shared = INTEGRATORS.get();
        var integrator = shared.busy ? new Integrator() : shared;
        integrator.begin(signal.frequencyHz(), width, frequency, bandwidth, skirt, sampler);
        try {
            integrator.sample(0.0);
            var paths = integrator.paths;
            if (!paths.valid || paths.count == 0) return new Result(Double.NaN, Double.NaN, Double.NaN);
            double delay = paths.delays[0], phase = paths.phase(signal.frequencyHz());
            double half = width * 0.5, offset = frequency - signal.frequencyHz(), filterHalf = bandwidth * 0.5;
            double low = Math.max(-half, offset - filterHalf - skirt), high = Math.min(half, offset + filterHalf + skirt);
            if (!(high > low)) return new Result(0.0, delay, phase);
            int knots = materialBreakpoints == null ? 0 : materialBreakpoints.length;
            double[] limits = integrator.limits(knots + 4);
            int size = bandLimits(limits, signal.frequencyHz(), offset, filterHalf, low, high, materialBreakpoints);
            double power = 0.0;
            for (int i = 1; i < size; i++) {
                double a = limits[i - 1], b = limits[i];
                if (!(b > a)) continue;
                double value;
                if (materialBreakpoints == null) {
                    value = integrator.integral(a, b);
                    if (individualPower != null) integrator.addDiagonal(a, b, individualPower);
                } else {
                    integrator.sample(a + (b - a) * 0.5);
                    double estimate = integrator.integral(a, b), bound = paths.bound() * ((b - a) / width);
                    if (individualPower == null) value = integrator.refine(a, b, estimate, bound, 0);
                    else {
                        var diagonal = new double[individualPower.length];
                        integrator.addDiagonal(a, b, diagonal);
                        value = integrator.refineIndividual(a, b, estimate, bound, diagonal, individualPower, 0);
                    }
                }
                if (!Double.isFinite(value)) return new Result(Double.NaN, delay, Double.NaN);
                power += value;
            }
            return new Result(Math.sqrt(power), delay, phase);
        } finally {
            integrator.release();
        }
    }

    @FunctionalInterface
    interface MovingPathSampler {
        void sample(double frequency, MovingPaths paths);
    }

    static final class MovingPaths {
        private final double[] frequencies = new double[8], amplitudes = new double[8], delays = new double[8], phases = new double[8];
        private int count;
        private boolean valid = true;
        private double[] materialBreakpoints;

        void materialBreakpoints(double[] points) { materialBreakpoints = points; }

        void add(double frequency, double amplitude, double delay, double phase) {
            if (count == frequencies.length || !(frequency > 0.0) || !Double.isFinite(frequency) || !Double.isFinite(amplitude) || !Double.isFinite(delay) || delay < 0.0 || !Double.isFinite(phase)) {
                valid = false;
                return;
            }
            frequencies[count] = frequency;
            amplitudes[count] = amplitude;
            delays[count] = delay;
            phases[count++] = phase;
        }

        int count() { return count; }
        double frequency(int index) { return frequencies[index]; }
        double amplitude(int index) { return amplitudes[index]; }
        double delay(int index) { return delays[index]; }
        double phase(int index) { return phases[index]; }

        private void reset() {
            count = 0;
            valid = true;
            materialBreakpoints = null;
        }

        private boolean compatible(MovingPaths reference, double emitted, double carrier) {
            if (!valid || count != reference.count) return false;
            for (int i = 0; i < count; i++) {
                double expected = reference.frequencies[i] * (emitted / carrier);
                if (!Double.isFinite(expected) || Math.abs(frequencies[i] - expected) > 16.0 * Math.ulp(expected) || delays[i] != reference.delays[i] || phases[i] != reference.phases[i]) return false;
            }
            return true;
        }
    }

    record MovingResult(boolean matched, double amplitude, double delay, MovingPaths center) {}

    static MovingResult evaluateMoving(FrequencySignal signal, double frequency, double bandwidth, double skirt, double[] materialBreakpoints, MovingPathSampler sampler) {
        return evaluateMoving(signal, frequency, bandwidth, skirt, materialBreakpoints, sampler, false, null, false);
    }

    static MovingResult evaluateMovingCaptured(FrequencySignal signal, double frequency, double bandwidth, double skirt, double[] materialBreakpoints, MovingPathSampler sampler) {
        return evaluateMoving(signal, frequency, bandwidth, skirt, materialBreakpoints, sampler, false, null, true);
    }

    static MovingResult evaluateMoving(FrequencySignal signal, double frequency, double bandwidth, double skirt, double[] materialBreakpoints, MovingPathSampler sampler, boolean unfiltered, double[] individualPower) {
        return evaluateMoving(signal, frequency, bandwidth, skirt, materialBreakpoints, sampler, unfiltered, individualPower, false);
    }

    private static MovingResult evaluateMoving(FrequencySignal signal, double frequency, double bandwidth, double skirt, double[] materialBreakpoints, MovingPathSampler sampler, boolean unfiltered, double[] individualPower, boolean reuseSamples) {
        if (!(signal.bandwidthHz() > 0.0)) throw new IllegalArgumentException("Expected a broadband signal");
        double carrier = signal.frequencyHz();
        var center = new MovingPaths();
        sampler.sample(carrier, center);
        if (!center.valid || center.count == 0) return new MovingResult(true, Double.NaN, Double.NaN, center);
        if (center.materialBreakpoints != null) {
            if (materialBreakpoints == null) materialBreakpoints = center.materialBreakpoints;
            else {
                int length = materialBreakpoints.length;
                materialBreakpoints = Arrays.copyOf(materialBreakpoints, length + center.materialBreakpoints.length);
                System.arraycopy(center.materialBreakpoints, 0, materialBreakpoints, length, center.materialBreakpoints.length);
            }
        }
        final double[] breakpoints = materialBreakpoints;
        var sample = breakpoints == null ? null : new MovingPaths();
        var constantPaths = breakpoints == null && individualPower == null ? new Paths() : null;
        double[] constantLimits = constantPaths == null ? null : new double[4];
        int[] evaluations = {1};
        int remaining = (1 << center.count) - 1;
        double power = 0.0;
        boolean matched = false;
        var cache = reuseSamples && breakpoints != null && multipleGroups(center, carrier, signal.bandwidthHz(), frequency, bandwidth, skirt) ? BandSamples.acquire() : null;
        try {
            while (remaining != 0) {
                int first = Integer.numberOfTrailingZeros(remaining);
                double shifted = center.frequencies[first], scale = shifted / carrier;
                int group = 0;
                for (int i = first; i < center.count; i++) if (center.frequencies[i] == shifted) group |= 1 << i;
                remaining &= ~group;
                double width = signal.bandwidthHz() * scale;
                double filterCenter = unfiltered ? carrier : frequency / scale, filterWidth = unfiltered ? signal.bandwidthHz() : bandwidth / scale, filterSkirt = unfiltered ? 0.0 : skirt / scale;
                if (!(scale > 0.0) || !Double.isFinite(width) || !(width > 0.0) || !Double.isFinite(filterCenter) || !(filterCenter > 0.0) || !Double.isFinite(filterWidth) || !Double.isFinite(filterSkirt)) return new MovingResult(true, Double.NaN, center.delays[0], center);
                double offset = filterCenter - carrier, half = signal.bandwidthHz() * 0.5, filterHalf = filterWidth * 0.5;
                double low = Math.max(-half, offset - filterHalf - filterSkirt), high = Math.min(half, offset + filterHalf + filterSkirt);
                if (!(high > low)) continue;
                matched = true;
                if (constantPaths != null) {
                    constantPaths.reset();
                    for (int bits = group; bits != 0; bits &= bits - 1) {
                        int i = Integer.numberOfTrailingZeros(bits);
                        constantPaths.add(center.amplitudes[i], center.delays[i], center.phases[i]);
                    }
                    double amplitude = constantAmplitude(constantPaths, constantLimits, carrier, signal.bandwidthHz(), filterCenter, filterWidth, filterSkirt, low, high);
                    if (!Double.isFinite(amplitude)) return new MovingResult(true, Double.NaN, center.delays[0], center);
                    power = Math.fma(amplitude, amplitude, power);
                    continue;
                }

                int lanes = group;
                double[] groupPower = individualPower == null ? null : new double[Integer.bitCount(group)];
                var result = evaluate(signal, filterCenter, filterWidth, filterSkirt, breakpoints, (hz, paths) -> {
                    MovingPaths arrivals = center;
                    if (breakpoints != null && hz != carrier) {
                        if (++evaluations[0] > MAX_EVALUATIONS) {
                            paths.add(Double.NaN, 0.0, 0.0);
                            return;
                        }
                        if (cache != null && cache.replay(hz, lanes, paths, center)) return;
                        sample.reset();
                        sampler.sample(hz, sample);
                        if (!sample.compatible(center, hz, carrier)) {
                            paths.add(Double.NaN, 0.0, 0.0);
                            return;
                        }
                        if (cache != null) cache.store(hz, sample, center);
                        arrivals = sample;
                    }
                    for (int bits = lanes; bits != 0; bits &= bits - 1) {
                        int i = Integer.numberOfTrailingZeros(bits);
                        paths.add(arrivals.amplitudes[i], arrivals.delays[i], arrivals.phases[i]);
                    }
                }, groupPower);
                if (!Double.isFinite(result.amplitude())) return new MovingResult(true, Double.NaN, center.delays[0], center);
                if (groupPower != null) {
                    int index = 0;
                    for (int bits = group; bits != 0; bits &= bits - 1) individualPower[Integer.numberOfTrailingZeros(bits)] = groupPower[index++];
                }
                power = Math.fma(result.amplitude(), result.amplitude(), power);
            }
            return new MovingResult(matched, Math.sqrt(power), center.delays[0], center);
        } finally {
            if (cache != null) cache.release();
        }
    }

    private static boolean multipleGroups(MovingPaths paths, double carrier, double width, double frequency, double bandwidth, double skirt) {
        int groups = 0, full = 0;
        for (int i = 0; i < paths.count; i++) {
            boolean duplicate = false;
            for (int j = 0; j < i; j++) if (paths.frequencies[i] == paths.frequencies[j]) { duplicate = true; break; }
            if (duplicate) continue;
            double scale = paths.frequencies[i] / carrier;
            double offset = frequency / scale - carrier, half = bandwidth / scale * 0.5, ramp = skirt / scale;
            if (Math.min(width * 0.5, offset + half + ramp) <= Math.max(-width * 0.5, offset - half - ramp)) continue;
            groups++;
            if (offset - half <= -width * 0.5 && offset + half >= width * 0.5) full++;
            if (groups >= 3 || full >= 2) return true;
        }
        return false;
    }

    private static final class BandSamples {
        private static final int CAPACITY = 1024;
        private final long[] frequencies = new long[CAPACITY];
        private final int[] stamps = new int[CAPACITY];
        private final double[] amplitudes = new double[CAPACITY * 8];
        private int generation;
        private boolean active;

        private static BandSamples acquire() {
            var cache = BAND_SAMPLES.get();
            if (cache.active) return null;
            cache.active = true;
            if (++cache.generation == 0) {
                Arrays.fill(cache.stamps, 0);
                cache.generation = 1;
            }
            return cache;
        }

        private void release() { active = false; }

        private int slot(long frequency) {
            long hash = (frequency ^ (frequency >>> 33)) * 0xff51afd7ed558ccdL;
            int index = (int) (hash ^ (hash >>> 33)) & (CAPACITY - 1);
            while (stamps[index] == generation && frequencies[index] != frequency) index = (index + 1) & (CAPACITY - 1);
            return index;
        }

        private boolean replay(double hz, int lanes, Paths paths, MovingPaths center) {
            int index = slot(Double.doubleToLongBits(hz));
            if (stamps[index] != generation) return false;
            for (int bits = lanes; bits != 0; bits &= bits - 1) {
                int i = Integer.numberOfTrailingZeros(bits);
                paths.add(amplitudes[index * 8 + i], center.delays[i], center.phases[i]);
            }
            return true;
        }

        private void store(double hz, MovingPaths paths, MovingPaths center) {
            for (int i = 0; i < paths.count; i++) if (Double.doubleToLongBits(paths.delays[i]) != Double.doubleToLongBits(center.delays[i]) || Double.doubleToLongBits(paths.phases[i]) != Double.doubleToLongBits(center.phases[i])) return;
            long frequency = Double.doubleToLongBits(hz);
            int index = slot(frequency);
            frequencies[index] = frequency;
            stamps[index] = generation;
            System.arraycopy(paths.amplitudes, 0, amplitudes, index * 8, paths.count);
        }
    }

    static MovingResult evaluateMovingVariable(FrequencySignal signal, double frequency, double bandwidth, double skirt, double[] materialBreakpoints, MovingPathSampler sampler) {
        return evaluateMovingVariable(signal, frequency, bandwidth, skirt, materialBreakpoints, sampler, false);
    }

    static MovingResult evaluateMovingVariable(FrequencySignal signal, double frequency, double bandwidth, double skirt, double[] materialBreakpoints, MovingPathSampler sampler, boolean unfiltered) {
        if (!(signal.bandwidthHz() > 0.0)) throw new IllegalArgumentException("Expected a broadband signal");
        double carrier = signal.frequencyHz(), half = signal.bandwidthHz() * 0.5;
        var center = new MovingPaths();
        sampler.sample(carrier, center);
        if (!center.valid || center.count == 0) return new MovingResult(true, Double.NaN, Double.NaN, center);
        var integrator = new VariableMovingIntegrator(signal, frequency, bandwidth, skirt, sampler, unfiltered);
        int knots = materialBreakpoints == null ? 0 : materialBreakpoints.length, movingKnots = center.materialBreakpoints == null ? 0 : center.materialBreakpoints.length;
        double[] limits = new double[9 + knots + movingKnots + center.count * 4];
        int size = 0;
        for (int i = 0; i <= 8; i++) limits[size++] = half * (i * 0.25 - 1.0);
        if (materialBreakpoints != null) for (double point : materialBreakpoints) if (point - carrier > -half && point - carrier < half) limits[size++] = point - carrier;
        if (center.materialBreakpoints != null) for (double point : center.materialBreakpoints) if (point - carrier > -half && point - carrier < half) limits[size++] = point - carrier;
        for (int i = 0; !unfiltered && i < center.count; i++) {
            double scale = center.frequencies[i] / carrier;
            double offset = frequency / scale - carrier, flat = bandwidth * 0.5 / scale, ramp = skirt / scale;
            double a = offset - flat - ramp, b = offset - flat, c = offset + flat, d = offset + flat + ramp;
            if (a > -half && a < half) limits[size++] = a;
            if (b > -half && b < half) limits[size++] = b;
            if (c > -half && c < half) limits[size++] = c;
            if (d > -half && d < half) limits[size++] = d;
        }
        Arrays.sort(limits, 0, size);
        double power = 0.0;
        for (int i = 1; i < size; i++) {
            double a = limits[i - 1], b = limits[i];
            if (!(b > a)) continue;
            double estimate = integrator.sample(a, b), bound = integrator.bound;
            long middleTopology = integrator.topology;
            long leftTopology = integrator.endpoint(a, true), rightTopology = integrator.endpoint(b, false);
            double value = integrator.refine(a, b, estimate, bound, leftTopology, middleTopology, rightTopology, 0);
            if (!Double.isFinite(value)) return new MovingResult(true, Double.NaN, center.delays[0], center);
            power += value;
        }
        if (integrator.error > RELATIVE_ERROR * power + ENVELOPE_ERROR * integrator.envelope) return new MovingResult(true, Double.NaN, center.delays[0], center);
        return new MovingResult(integrator.matched, Math.sqrt(power), center.delays[0], center);
    }

    private static final class VariableMovingIntegrator {
        private final double carrier, width, frequency, bandwidth, skirt;
        private final MovingPathSampler sampler;
        private final boolean unfiltered;
        private final MovingPaths sample = new MovingPaths();
        private final Paths group = new Paths();
        private final double[] limits = new double[4];
        private int evaluations = 1;
        private double bound, envelope, error;
        private long topology;
        private boolean matched, invalid;

        private VariableMovingIntegrator(FrequencySignal signal, double frequency, double bandwidth, double skirt, MovingPathSampler sampler, boolean unfiltered) {
            carrier = signal.frequencyHz();
            width = signal.bandwidthHz();
            this.frequency = frequency;
            this.bandwidth = bandwidth;
            this.skirt = skirt;
            this.sampler = sampler;
            this.unfiltered = unfiltered;
        }

        private boolean sampleAt(double emitted) {
            if (++evaluations > MAX_EVALUATIONS) return false;
            sample.reset();
            sampler.sample(emitted, sample);
            if (!sample.valid || sample.count == 0) return false;
            long signature = sample.count;
            for (int i = 0; i < sample.count; i++) {
                long delay = Double.doubleToLongBits(sample.delays[i]);
                long scale = Math.round((sample.frequencies[i] / emitted) * 1.0e10);
                signature += Long.rotateLeft(delay * 0x9e3779b97f4a7c15L, 23) ^ (scale * 0xbf58476d1ce4e5b9L);
            }
            topology = signature;
            return true;
        }

        private long endpoint(double offset, boolean lower) {
            double emitted = carrier + offset;
            emitted = Math.max(Double.MIN_VALUE, lower ? Math.nextUp(emitted) : Math.nextDown(emitted));
            if (!sampleAt(emitted)) invalid = true;
            return topology;
        }

        private double sample(double a, double b) {
            double emitted = Math.max(Double.MIN_VALUE, carrier + (a + (b - a) * 0.5));
            if (!sampleAt(emitted)) return Double.NaN;
            double power = 0.0;
            bound = 0.0;
            int remaining = (1 << sample.count) - 1;
            while (remaining != 0) {
                int first = Integer.numberOfTrailingZeros(remaining);
                double shifted = sample.frequencies[first], scale = shifted / emitted;
                if (!(scale > 0.0 && Double.isFinite(scale))) return Double.NaN;
                group.reset();
                for (int bits = remaining; bits != 0; bits &= bits - 1) {
                    int i = Integer.numberOfTrailingZeros(bits);
                    if (sample.frequencies[i] != shifted) continue;
                    remaining &= ~(1 << i);
                    group.add(sample.amplitudes[i], sample.delays[i], sample.phases[i]);
                }
                double filterCenter = unfiltered ? carrier : frequency / scale, filterWidth = unfiltered ? width : bandwidth / scale, filterSkirt = unfiltered ? 0.0 : skirt / scale;
                if (!(filterCenter > 0.0 && Double.isFinite(filterCenter) && Double.isFinite(filterWidth) && Double.isFinite(filterSkirt))) return Double.NaN;
                double offset = filterCenter - carrier, flat = filterWidth * 0.5;
                double low = Math.max(a, offset - flat - filterSkirt), high = Math.min(b, offset + flat + filterSkirt);
                if (!(high > low)) continue;
                matched = true;
                double amplitude = constantAmplitude(group, limits, carrier, width, filterCenter, filterWidth, filterSkirt, low, high);
                if (!Double.isFinite(amplitude)) return Double.NaN;
                power = Math.fma(amplitude, amplitude, power);
                bound += group.bound() * ((high - low) / width);
            }
            return power;
        }

        private double refine(double a, double b, double estimate, double previousBound, long leftTopology, long middleTopology, long rightTopology, int depth) {
            if (invalid || !Double.isFinite(estimate)) return Double.NaN;
            double middle = a + (b - a) * 0.5;
            if (!(middle > a && middle < b)) return estimate;
            double left = sample(a, middle), leftBound = bound;
            long firstTopology = topology;
            double right = sample(middle, b), rightBound = bound;
            long secondTopology = topology;
            double refined = left + right, difference = Math.abs(refined - estimate), currentBound = Math.max(previousBound, leftBound + rightBound);
            if (!Double.isFinite(refined)) return Double.NaN;
            boolean stable = leftTopology == firstTopology && firstTopology == middleTopology && middleTopology == secondTopology && secondTopology == rightTopology;
            if (stable && difference <= 0.25 * (RELATIVE_ERROR * Math.max(refined, estimate) + ENVELOPE_ERROR * currentBound) || depth == MAX_DEPTH + 4) {
                error += !stable ? Math.max(difference, currentBound) : difference;
                envelope += currentBound;
                return refined;
            }
            return refine(a, middle, left, leftBound, leftTopology, firstTopology, middleTopology, depth + 1) + refine(middle, b, right, rightBound, middleTopology, secondTopology, rightTopology, depth + 1);
        }

    }

    private static int bandLimits(double[] limits, double carrier, double offset, double filterHalf, double low, double high, double[] materialBreakpoints) {
        int size = 0;
        limits[size++] = low;
        limits[size++] = high;
        double flatLow = offset - filterHalf, flatHigh = offset + filterHalf;
        if (flatLow > low && flatLow < high) limits[size++] = flatLow;
        if (flatHigh > low && flatHigh < high) limits[size++] = flatHigh;
        if (materialBreakpoints != null) {
            for (double breakpoint : materialBreakpoints) {
                double point = breakpoint - carrier;
                if (point > low && point < high) limits[size++] = point;
            }
        }

        Arrays.sort(limits, 0, size);
        return size;
    }

    private static double constantAmplitude(Paths paths, double[] limits, double carrier, double width, double frequency, double bandwidth, double skirt, double low, double high) {
        int size = bandLimits(limits, carrier, frequency - carrier, bandwidth * 0.5, low, high, null);
        double power = 0.0;
        double receiverOffset = carrier - frequency;
        for (int i = 1; i < size; i++) {
            double a = limits[i - 1], b = limits[i];
            if (!(b > a)) continue;
            double value = paths.integral(carrier, width, receiverOffset, bandwidth, skirt, a, b);
            if (!Double.isFinite(value)) return Double.NaN;
            power += value;
        }
        return Math.sqrt(power);
    }

    private static final class Integrator {
        private double carrier, width, receiverOffset, bandwidth, skirt;
        private PathSampler sampler;
        private final Paths paths = new Paths();
        private double[] limits = new double[4];
        private int evaluations;
        private boolean busy;

        private void begin(double carrier, double width, double frequency, double bandwidth, double skirt, PathSampler sampler) {
            busy = true;
            evaluations = 0;
            this.carrier = carrier;
            this.width = width;
            this.receiverOffset = carrier - frequency;
            this.bandwidth = bandwidth;
            this.skirt = skirt;
            this.sampler = sampler;
        }

        private double[] limits(int size) {
            if (size > 256) return new double[size];
            if (limits.length < size) limits = new double[size];
            return limits;
        }

        private void release() {
            sampler = null;
            busy = false;
        }

        private void sample(double offset) {
            paths.reset();
            if (++evaluations > MAX_EVALUATIONS) {
                paths.valid = false;
                return;
            }
            sampler.sample(Math.max(Double.MIN_VALUE, carrier + offset), paths);
        }

        private double integral(double a, double b) {
            return paths.integral(carrier, width, receiverOffset, bandwidth, skirt, a, b);
        }

        private void addDiagonal(double a, double b, double[] result) {
            double lowGain = skirt == 0.0 ? 1.0 : FrequencySpectrum.filterGain(receiverOffset + a, bandwidth, skirt);
            double highGain = skirt == 0.0 ? 1.0 : FrequencySpectrum.filterGain(receiverOffset + b, bandwidth, skirt);
            double weight = (lowGain + highGain) * 0.5 * ((b - a) / width);
            for (int i = 0; i < result.length; i++) result[i] = Math.fma(paths.amplitudes[i] * paths.amplitudes[i], weight, result[i]);
        }

        private double refineIndividual(double a, double b, double estimate, double bound, double[] diagonal, double[] result, int depth) {
            if (!Double.isFinite(estimate)) return Double.NaN;
            double middle = a + (b - a) * 0.5;
            if (!(middle > a && middle < b)) {
                for (int i = 0; i < result.length; i++) result[i] += diagonal[i];
                return estimate;
            }

            double[] leftPower = new double[result.length], rightPower = new double[result.length];
            sample(a + (middle - a) * 0.5);
            double left = integral(a, middle), leftBound = paths.bound() * ((middle - a) / width);
            addDiagonal(a, middle, leftPower);
            sample(middle + (b - middle) * 0.5);
            double right = integral(middle, b), rightBound = paths.bound() * ((b - middle) / width);
            addDiagonal(middle, b, rightPower);
            double refined = left + right;
            if (!Double.isFinite(refined)) return Double.NaN;
            boolean converged = Math.abs(refined - estimate) <= RELATIVE_ERROR * Math.max(refined, estimate) + ENVELOPE_ERROR * Math.max(bound, leftBound + rightBound);
            for (int i = 0; i < result.length && converged; i++) {
                double power = leftPower[i] + rightPower[i];
                converged = Math.abs(power - diagonal[i]) <= (RELATIVE_ERROR + ENVELOPE_ERROR) * Math.max(power, diagonal[i]);
            }

            if (converged) {
                for (int i = 0; i < result.length; i++) result[i] += leftPower[i] + rightPower[i];
                return refined;
            }

            if (depth == MAX_DEPTH) return Double.NaN;
            return refineIndividual(a, middle, left, leftBound, leftPower, result, depth + 1) + refineIndividual(middle, b, right, rightBound, rightPower, result, depth + 1);
        }

        private double refine(double a, double b, double estimate, double bound, int depth) {
            if (!Double.isFinite(estimate)) return Double.NaN;
            double middle = a + (b - a) * 0.5;
            if (!(middle > a && middle < b)) return estimate;
            sample(a + (middle - a) * 0.5);
            double left = integral(a, middle), leftBound = paths.bound() * ((middle - a) / width);
            sample(middle + (b - middle) * 0.5);
            double right = integral(middle, b), rightBound = paths.bound() * ((b - middle) / width);
            double refined = left + right;
            if (!Double.isFinite(refined)) return Double.NaN;
            if (Math.abs(refined - estimate) <= RELATIVE_ERROR * Math.max(refined, estimate) + ENVELOPE_ERROR * Math.max(bound, leftBound + rightBound)) return refined;
            if (depth == MAX_DEPTH) return Double.NaN;
            return refine(a, middle, left, leftBound, depth + 1) + refine(middle, b, right, rightBound, depth + 1);
        }
    }
}