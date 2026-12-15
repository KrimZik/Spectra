package com.krimzik.spectra.api.material;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

class WaveDependencyTraceTest {
    @Test
    void detourDependenciesPermitReplayButRejectBlockedLegs() {
        var builder = new WaveDependencyBounds.Builder();
        builder.resetTrace();
        builder.include(0, 0, 0);
        builder.include(10, 10, 0);
        builder.includeSegment(0, 0, 0, 0, 10, 0);
        builder.includeSegment(0, 10, 0, 10, 10, 0);
        var dependency = builder.freeze(0);
        var directBlocker = new WaveDependencyBounds(4, 4, -1, 6, 6, 1);
        assertTrue(directBlocker.excludesPoint(0, 0, 0));
        assertTrue(directBlocker.excludesPoint(10, 10, 0));
        assertFalse(directBlocker.excludesSegment(0, 0, 0, 10, 10, 0));
        assertTrue(dependency.separated(directBlocker));
        assertFalse(dependency.separated(new WaveDependencyBounds(-1, 4, -1, 1, 6, 1)));
        assertFalse(dependency.separated(new WaveDependencyBounds(4, 10, -1, 6, 11, 1)));
        assertFalse(dependency.separated(new WaveDependencyBounds(10, 10, 0, 11, 11, 1)));
        assertEquals(240L, dependency.dependencyBytes());
        builder.resetTrace();
        builder.includeSegment(0, 0, 0, 10, 10, 0);
        assertTrue(dependency.separated(directBlocker));
        assertFalse(builder.freeze(0).separated(directBlocker));
    }

    @Test
    void traceOverflowRetainsConservativeBoundsAndInvalidInputFailsClosed() {
        var builder = new WaveDependencyBounds.Builder();
        builder.resetTrace();
        for (int i = 0; i < 17; i++) builder.includeSegment(0, 0, 0, 0, 10, 0);
        builder.includeSegment(10, 0, 0, 10, 10, 0);
        var dependency = builder.freeze(0);
        assertEquals(48L, dependency.dependencyBytes());
        assertFalse(dependency.separated(new WaveDependencyBounds(4, 4, -1, 6, 6, 1)));
        assertTrue(dependency.separated(new WaveDependencyBounds(11, 4, -1, 12, 6, 1)));
        builder.resetTrace();
        builder.includeSegment(0, 0, 0, Double.NaN, 1, 1);
        assertNull(builder.freeze(0));
        assertFalse(dependency.separated(new WaveDependencyBounds(11, 4, -1, 10, 6, 1)));
    }

    @Test
    void segmentRejectionAgreesWithExactClosedBoxIntersection() {
        var builder = new WaveDependencyBounds.Builder();
        var random = new Random(831601L);
        int separated = 0;
        for (int i = 0; i < 16384; i++) {
            double offset = i % 2 == 0 ? 0.0 : 30000000.0;
            double[] a = new double[3], b = new double[3], lo = new double[3], hi = new double[3];
            for (int axis = 0; axis < 3; axis++) {
                a[axis] = offset + random.nextInt(33) - 16;
                b[axis] = offset + random.nextInt(33) - 16;
                if (i % 4 == 0) {
                    lo[axis] = Math.fma(0.5, b[axis] - a[axis], a[axis]);
                    hi[axis] = lo[axis];
                    if (i % 8 == 0 && axis == 1) lo[axis] = hi[axis] = Math.nextUp(lo[axis]);
                } else {
                    lo[axis] = offset + random.nextDouble() * 20 - 10;
                    hi[axis] = lo[axis] + random.nextDouble() * 6;
                }
            }
            builder.resetTrace();
            builder.includeSegment(a[0], a[1], a[2], b[0], b[1], b[2]);
            var box = new WaveDependencyBounds(lo[0], lo[1], lo[2], hi[0], hi[1], hi[2]);
            boolean rejected = builder.freeze(0).separated(box);
            assertEquals(rejected, builder.separated(box));
            boolean intersects = exactIntersection(a, b, lo, hi);
            if (rejected) {
                separated++;
                assertFalse(intersects);
            }
        }
        assertTrue(separated > 8000);
    }

    private record Ratio(BigDecimal numerator, BigDecimal denominator) implements Comparable<Ratio> {
        @Override
        public int compareTo(Ratio other) { return numerator.multiply(other.denominator).compareTo(other.numerator.multiply(denominator)); }
    }

    private static boolean exactIntersection(double[] a, double[] b, double[] lo, double[] hi) {
        var enter = new Ratio(BigDecimal.ZERO, BigDecimal.ONE);
        var exit = new Ratio(BigDecimal.ONE, BigDecimal.ONE);
        for (int axis = 0; axis < 3; axis++) {
            var start = new BigDecimal(a[axis]);
            var end = new BigDecimal(b[axis]);
            var low = new BigDecimal(lo[axis]);
            var high = new BigDecimal(hi[axis]);
            if (start.compareTo(end) == 0) {
                if (start.compareTo(low) < 0 || start.compareTo(high) > 0) return false;
                continue;
            }
            var delta = end.subtract(start);
            var lower = delta.signum() > 0 ? new Ratio(low.subtract(start), delta) : new Ratio(start.subtract(high), delta.negate());
            var upper = delta.signum() > 0 ? new Ratio(high.subtract(start), delta) : new Ratio(start.subtract(low), delta.negate());
            if (lower.compareTo(enter) > 0) enter = lower;
            if (upper.compareTo(exit) < 0) exit = upper;
            if (enter.compareTo(exit) > 0) return false;
        }
        return true;
    }
}
