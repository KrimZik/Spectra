package com.krimzik.spectra.api.material;

import com.krimzik.spectra.math.MaterialAttenuationMath;
import com.krimzik.spectra.math.WavePathGeometry;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Locale;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class WaveDiffractionDoubleEdgeTest {
    private static volatile double checksum;

    private record Input(double source, double receiver, double a, double b, double c, double firstMin, double firstMax, double secondMin, double secondMax, double firstFactor, double secondFactor) {
        boolean reference(double[] positions) {
            double total = a + b + c;
            if (!(a > 0.0 && b > 0.0 && c > 0.0 && Double.isFinite(total))) return false;
            double first = Math.fma(receiver - source, a / total, source);
            double second = Math.fma(source - receiver, c / total, receiver);
            if (!(first > firstMin && first < firstMax && second > secondMin && second < secondMax)) return false;
            positions[0] = first;
            positions[1] = second;
            return true;
        }

        boolean optimized(double[] positions) {
            return WavePathGeometry.parallelDiffractionPositions(source, receiver, a, b, c, firstMin, firstMax, secondMin, secondMax, positions);
        }

        double referenceFactor() {
            double correction = 10.0 * Math.log10((a + b) * (b + c) / (b * (a + b + c)));
            return firstFactor * secondFactor * MaterialAttenuationMath.amplitudeFactor(correction);
        }

        double optimizedFactor() {
            return WavePathGeometry.isolatedDoubleEdgeAmplitudeFactor(firstFactor, secondFactor, a, b, c);
        }
    }

    private static Input input(Random random, boolean mixed) {
        double source = random.nextDouble() * 64.0 - 32.0, receiver = random.nextDouble() * 64.0 - 32.0;
        double a = 0.25 + random.nextDouble() * 256.0, b = 0.25 + random.nextDouble() * 256.0, c = 0.25 + random.nextDouble() * 256.0;
        double min = mixed ? random.nextDouble() * 64.0 - 32.0 : -64.0;
        return new Input(source, receiver, a, b, c, min, min + 64.0, min, min + 64.0, 0.01 + random.nextDouble() * 0.16, 0.01 + random.nextDouble() * 0.16);
    }

    private static WavePathGeometry.Point point(int axis, double along, double a, double b) {
        return switch (axis) {
            case 0 -> new WavePathGeometry.Point(along, a, b);
            case 1 -> new WavePathGeometry.Point(b, along, a);
            default -> new WavePathGeometry.Point(a, b, along);
        };
    }

    private static double length(WavePathGeometry.Point source, WavePathGeometry.Point receiver, WavePathGeometry.Point first, WavePathGeometry.Point second) {
        return source.distanceTo(first) + first.distanceTo(second) + second.distanceTo(receiver);
    }

    private static boolean parallelPoints(WaveMaterialGeometry.DiffractionEdge first, WaveMaterialGeometry.DiffractionEdge second, WavePathGeometry.Point source, WavePathGeometry.Point receiver, double[] positions) {
        int axis = first.axis();
        if (axis != second.axis()) return false;
        double start, end, sa, sb, ra, rb;
        switch (axis) {
            case 0 -> { start = source.x(); end = receiver.x(); sa = source.y(); sb = source.z(); ra = receiver.y(); rb = receiver.z(); }
            case 1 -> { start = source.y(); end = receiver.y(); sa = source.z(); sb = source.x(); ra = receiver.z(); rb = receiver.x(); }
            case 2 -> { start = source.z(); end = receiver.z(); sa = source.x(); sb = source.y(); ra = receiver.x(); rb = receiver.y(); }
            default -> { return false; }
        }

        double firstMin = first.along(), firstMax = firstMin + first.length(), secondMin = second.along(), secondMax = secondMin + second.length();
        double ax = sa - first.acrossA(), ay = sb - first.acrossB();
        double bx = (double) first.acrossA() - second.acrossA(), by = (double) first.acrossB() - second.acrossB();
        double cx = ra - second.acrossA(), cy = rb - second.acrossB();
        double a = Math.sqrt(Math.fma(ax, ax, ay * ay)), b = Math.sqrt(Math.fma(bx, bx, by * by)), c = Math.sqrt(Math.fma(cx, cx, cy * cy));
        return WavePathGeometry.parallelDiffractionPositions(start, end, a, b, c, firstMin, firstMax, secondMin, secondMax, positions);
    }

    @Test
    void parallelInteriorPointsMatchUnfoldedPathAndReciprocity() {
        var random = new Random(1773);
        var positions = new double[2];
        var reverse = new double[2];
        for (int i = 0; i < 30000; i++) {
            int axis = i % 3;
            var a = point(axis, -32, 0, 0);
            var b = point(axis, -32, 3, 4);
            var first = new WaveMaterialGeometry.DiffractionEdge((int) a.x(), (int) a.y(), (int) a.z(), axis, 64, 3, FrequencyMaterialClassifier.STONE);
            var second = new WaveMaterialGeometry.DiffractionEdge((int) b.x(), (int) b.y(), (int) b.z(), axis, 64, 3, FrequencyMaterialClassifier.STONE);
            double start = random.nextDouble() * 60.0 - 30.0, end = random.nextDouble() * 60.0 - 30.0;
            double sa = -1.0 - random.nextDouble() * 30.0, sb = random.nextDouble() * 30.0;
            double ra = 4.0 + random.nextDouble() * 30.0, rb = random.nextDouble() * 30.0;
            var source = point(axis, start, sa, sb);
            var receiver = point(axis, end, ra, rb);
            double d1 = Math.hypot(sa, sb), d2 = 5.0, d3 = Math.hypot(ra - 3.0, rb - 4.0);
            assertTrue(parallelPoints(first, second, source, receiver, positions));
            assertTrue(parallelPoints(second, first, receiver, source, reverse));
            assertEquals(positions[0], reverse[1], 2.0e-14);
            assertEquals(positions[1], reverse[0], 2.0e-14);
            var p1 = point(axis, positions[0], 0, 0);
            var p2 = point(axis, positions[1], 3, 4);
            double expected = Math.hypot(end - start, d1 + d2 + d3);
            assertEquals(expected, length(source, receiver, p1, p2), expected * 1.0e-14);
            assertEquals(0.0, (positions[0] - start) / d1 - (positions[1] - positions[0]) / d2, 2.0e-14);
            assertEquals(0.0, (positions[1] - positions[0]) / d2 - (end - positions[1]) / d3, 2.0e-14);
        }
    }

    @Test
    void rejectsEndpointsCoincidentEdgesAndInvalidRanges() {
        var out = new double[] {17.0, 18.0};
        assertTrue(!WavePathGeometry.parallelDiffractionPositions(0, 0, 1, 1, 1, 0, 4, -4, 4, out));
        assertTrue(!WavePathGeometry.parallelDiffractionPositions(0, 0, 1, 0, 1, -4, 4, -4, 4, out));
        assertTrue(!WavePathGeometry.parallelDiffractionPositions(0, 0, 1, 1, Double.NaN, -4, 4, -4, 4, out));
        assertTrue(!WavePathGeometry.parallelDiffractionPositions(0, 0, 1, 1, 1, 4, 0, -4, 4, out));
        assertEquals(17.0, out[0], 0.0);
        assertEquals(18.0, out[1], 0.0);
        var edge = new WaveMaterialGeometry.DiffractionEdge(0, 0, 0, 2, 4, 3, FrequencyMaterialClassifier.STONE);
        var perpendicular = new WaveMaterialGeometry.DiffractionEdge(0, 0, 0, 1, 4, 3, FrequencyMaterialClassifier.STONE);
        assertTrue(!parallelPoints(edge, perpendicular, new WavePathGeometry.Point(2, -1, 2), new WavePathGeometry.Point(-1, 2, 2), out));
        assertTrue(!parallelPoints(edge, edge, new WavePathGeometry.Point(2, -1, 2), new WavePathGeometry.Point(-1, 2, 2), out));
    }

    @Test
    void linearCorrectionMatchesDecibelEquation() {
        var random = new Random(992);
        var reference = new double[2];
        var optimized = new double[2];
        for (int i = 0; i < 100000; i++) {
            var input = input(random, i % 2 == 0);
            boolean accepted = input.reference(reference);
            assertEquals(accepted, input.optimized(optimized));
            if (accepted) {
                assertEquals(reference[0], optimized[0], 2.0e-14);
                assertEquals(reference[1], optimized[1], 2.0e-14);
            }
            double expected = input.referenceFactor(), actual = input.optimizedFactor();
            assertEquals(expected, actual, expected * 2.0e-15);
            assertEquals(actual, WavePathGeometry.isolatedDoubleEdgeAmplitudeFactor(input.secondFactor(), input.firstFactor(), input.c(), input.b(), input.a()), actual * 2.0e-15);
            assertTrue(actual <= input.firstFactor() * input.secondFactor());
        }
        assertTrue(Double.isNaN(WavePathGeometry.isolatedDoubleEdgeAmplitudeFactor(0.5, 0.1, 1, 1, 1)));
        assertTrue(Double.isNaN(WavePathGeometry.isolatedDoubleEdgeAmplitudeFactor(0.1, 0.1, 1, 0, 1)));
        assertTrue(Double.isNaN(WavePathGeometry.isolatedDoubleEdgeAmplitudeFactor(0.1, Double.NaN, 1, 1, 1)));
        double normal = WavePathGeometry.isolatedDoubleEdgeAmplitudeFactor(0.1, 0.1, 2, 3, 4);
        assertEquals(normal, WavePathGeometry.isolatedDoubleEdgeAmplitudeFactor(0.1, 0.1, 2e200, 3e200, 4e200), normal * 1.0e-15);
        assertEquals(normal, WavePathGeometry.isolatedDoubleEdgeAmplitudeFactor(0.1, 0.1, 2e-200, 3e-200, 4e-200), normal * 1.0e-15);
    }

    @Test
    void measureDoubleEdgeKernels() {
        assumeTrue("1".equals(System.getenv("SPECTRA_DIFFRACTION_BENCH")), "Set SPECTRA_DIFFRACTION_BENCH=1 to measure diffraction mathematics");
        var random = new Random(199);
        var inputs = new Input[4096];
        var output = new double[2];
        for (int layout = 0; layout < 3; layout++) {
            for (int i = 0; i < inputs.length; i++) inputs[i] = input(random, layout == 1);
            double[] before = new double[9], after = new double[9];
            for (int sample = -10; sample < 9; sample++) for (int pass = 0; pass < (layout == 2 ? 2 : 1); pass++) {
                boolean optimized = layout != 2 || ((sample + pass) & 1) == 0;
                double sum = 0.0;
                long start = System.nanoTime();
                if (layout == 2) {
                    if (optimized) for (int repeat = 0; repeat < 64; repeat++) for (var input : inputs) sum += input.optimizedFactor();
                    else for (int repeat = 0; repeat < 64; repeat++) for (var input : inputs) sum += input.referenceFactor();
                } else {
                    for (int repeat = 0; repeat < 64; repeat++) for (var input : inputs) {
                        if (input.optimized(output)) sum += output[0] + output[1];
                    }
                }
                double elapsed = (System.nanoTime() - start) / (64.0 * inputs.length);
                checksum = sum;
                if (sample >= 0) (optimized ? after : before)[sample] = elapsed;
            }
            Arrays.sort(before);
            Arrays.sort(after);
            if (layout == 2) System.out.printf(Locale.ROOT, "[SPECTRA-DIFFRACTION-DOUBLE-CORRECTION] referenceNs=%.3f optimizedNs=%.3f speedup=%.3f maxSampleNs=%.3f under20Ns=%b%n", before[4], after[4], before[4] / after[4], after[8], after[4] <= 20.0);
            else System.out.printf(Locale.ROOT, "[SPECTRA-DIFFRACTION-DOUBLE-POSITIONS] layout=%d medianNs=%.3f maxSampleNs=%.3f under20Ns=%b%n", layout, after[4], after[8], after[4] <= 20.0);
        }
    }
}
