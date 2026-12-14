package com.krimzik.spectra.math;

import org.junit.jupiter.api.Test;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

class WaveDoubleKnifeEdgeTest {
    private static final int ORDER = 192;
    private static final double[][] RULE = quadrature();

    private static double[][] quadrature() {
        var rule = new double[2][ORDER];
        for (int i = 0; i < ORDER / 2; i++) {
            double x = Math.cos(Math.PI * (i + 0.75) / (ORDER + 0.5)), derivative = 0.0;
            for (int iteration = 0; iteration < 32; iteration++) {
                double previous = 1.0, current = x;
                for (int k = 2; k <= ORDER; k++) {
                    double next = ((2.0 * k - 1.0) * x * current - (k - 1.0) * previous) / k;
                    previous = current;
                    current = next;
                }
                derivative = ORDER * (previous - x * current) / (1.0 - x * x);
                double next = x - current / derivative;
                if (Math.abs(next - x) <= 2.0 * Math.ulp(x)) break;
                x = next;
            }
            double weight = 1.0 / ((1.0 - x * x) * derivative * derivative);
            rule[0][i] = (1.0 - x) * 0.5;
            rule[0][ORDER - 1 - i] = (1.0 + x) * 0.5;
            rule[1][i] = rule[1][ORDER - 1 - i] = weight;
        }
        return rule;
    }

    private static double[] reference(double p, double q, double coupling) {
        double decay = Math.PI / Math.sqrt(2.0), gaussianLimit = 12.0 / Math.sqrt(1.0 - Math.abs(coupling));
        double firstLimit = Math.min(gaussianLimit, 48.0 / (decay * p)), secondLimit = Math.min(gaussianLimit, 48.0 / (decay * q));
        double real = 0.0, imaginary = 0.0;
        for (int i = 0; i < ORDER; i++) {
            double x = RULE[0][i] * firstLimit;
            for (int j = 0; j < ORDER; j++) {
                double y = RULE[0][j] * secondLimit;
                double angle = decay * (p * x + q * y);
                double quadratic = x * x + y * y - 2.0 * coupling * x * y;
                double weight = RULE[1][i] * RULE[1][j] * Math.exp(-Math.PI * 0.5 * quadratic - angle);
                real += weight * Math.cos(angle);
                imaginary -= weight * Math.sin(angle);
            }
        }
        double normalization = firstLimit * secondLimit * Math.sqrt((1.0 - coupling) * (1.0 + coupling)) * 0.5;
        return new double[]{normalization * real, normalization * imaginary};
    }

    @Test
    void matchesIndependentTwoDimensionalFresnelIntegral() {
        var random = new Random(334);
        var field = new double[2];
        double maximumRelative = 0.0, maximumPhase = 0.0;
        for (int i = 0; i < 256; i++) {
            double p = i % 11 == 0 ? 0.0 : i % 2 == 0 ? random.nextDouble() * 8.0 : Math.pow(10.0, -3.0 + random.nextDouble() * 5.0);
            double q = i % 13 == 0 ? 0.0 : i % 2 == 0 ? random.nextDouble() * 8.0 : Math.pow(10.0, -3.0 + random.nextDouble() * 5.0);
            double coupling = random.nextDouble() * 1.8 - 0.9;
            var expected = reference(p, q, coupling);
            assertTrue(WaveDoubleKnifeEdge.evaluate(p, q, coupling, field));
            double magnitude = Math.hypot(expected[0], expected[1]);
            double relative = Math.hypot(expected[0] - field[0], expected[1] - field[1]) / magnitude;
            double phase = Math.abs(Math.atan2(expected[1], expected[0]) - Math.atan2(field[1], field[0]));
            maximumRelative = Math.max(maximumRelative, relative);
            maximumPhase = Math.max(maximumPhase, phase);
            assertTrue(relative < 2.0e-10);
            assertTrue(phase < 2.0e-10);
        }
        System.out.printf(java.util.Locale.ROOT, "[SPECTRA-DOUBLE-KNIFE-EDGE] referenceCases=256 maxRelative=%.5g maxPhaseRad=%.5g%n", maximumRelative, maximumPhase);
    }

    @Test
    void preservesReciprocityAndUncoupledPhase() {
        var random = new Random(188);
        var forward = new double[2];
        var reverse = new double[2];
        for (int i = 0; i < 4096; i++) {
            double p = random.nextDouble() * 256.0, q = random.nextDouble() * 256.0, coupling = random.nextDouble() * 1.998 - 0.999;
            assertTrue(WaveDoubleKnifeEdge.evaluate(p, q, coupling, forward));
            assertTrue(WaveDoubleKnifeEdge.evaluate(q, p, coupling, reverse));
            assertEquals(forward[0], reverse[0], 0.0);
            assertEquals(forward[1], reverse[1], 0.0);
            assertTrue(WaveDoubleKnifeEdge.evaluate(p, q, 0.0, forward));
            assertEquals(WavePathGeometry.knifeEdgeShadowPhaseOffsetRadians(p) + WavePathGeometry.knifeEdgeShadowPhaseOffsetRadians(q), Math.atan2(forward[1], forward[0]), 3.0e-11);
        }
    }

    @Test
    void preservesGrazingAndDeepShadowLimits() {
        var field = new double[2];
        for (double coupling : new double[]{-0.999, -0.5, 0.0, 0.5, 0.999}) {
            assertTrue(WaveDoubleKnifeEdge.evaluate(0.0, 0.0, coupling, field));
            assertEquals(Math.acos(-coupling) / (2.0 * Math.PI), field[0], 1.0e-15);
            assertEquals(0.0, field[1], 0.0);
            assertTrue(WaveDoubleKnifeEdge.evaluate(256.0, 256.0, coupling, field));
            assertEquals(-Math.PI * 0.5, Math.atan2(field[1], field[0]), 2.0e-5);
            assertTrue(WaveDoubleKnifeEdge.evaluate(0.0, 0.01, coupling, field));
            if (Math.abs(coupling) < 0.999) {
                var expected = reference(0.0, 0.01, coupling);
                assertEquals(expected[0], field[0], 2.0e-12);
                assertEquals(expected[1], field[1], 2.0e-12);
            }
        }
        for (double coupling : new double[]{-0.999, 0.999}) {
            var expected = reference(0.8, 1.1, coupling);
            assertTrue(WaveDoubleKnifeEdge.evaluate(0.8, 1.1, coupling, field));
            assertEquals(expected[0], field[0], 2.0e-12);
            assertEquals(expected[1], field[1], 2.0e-12);
        }
        assertFalse(WaveDoubleKnifeEdge.evaluate(-1.0, 1.0, 0.0, field));
        assertFalse(WaveDoubleKnifeEdge.evaluate(1.0, 1.0, 1.0, field));
        assertFalse(WaveDoubleKnifeEdge.evaluate(1.0, Double.NaN, 0.0, field));
    }

    @Test
    void coupledPhaseIsNotTheSumOfIndependentOffsets() {
        var field = new double[2];
        assertTrue(WaveDoubleKnifeEdge.evaluate(0.2, 0.2, 0.9, field));
        double phase = Math.atan2(field[1], field[0]);
        double independent = 2.0 * WavePathGeometry.knifeEdgeShadowPhaseOffsetRadians(0.2);
        assertEquals(-0.6822450230946933, phase, 2.0e-12);
        assertEquals(0.1649411396415693, Math.hypot(field[0], field[1]), 2.0e-12);
        assertTrue(Math.abs(phase - independent) > 0.3);
    }

    @Test
    void projectedProfileMatchesNormalizedGradientsAndRejectsLitEdges() {
        var forward = new double[2];
        var reverse = new double[2];
        assertTrue(WaveDoubleKnifeEdge.evaluateParaxialProfile(10.0, 4.0, 8.0, 2.0, 2.0, 0.3, forward));
        double a = 0.1, b = 0.25, c = 0.125, scale = Math.sqrt(2.0 / 0.3);
        assertTrue(WaveDoubleKnifeEdge.evaluate(scale * 2.0 * a / Math.sqrt(a + b), scale * 2.0 * c / Math.sqrt(b + c), b / Math.sqrt((a + b) * (b + c)), reverse));
        assertEquals(forward[0], reverse[0], 1.0e-14);
        assertEquals(forward[1], reverse[1], 1.0e-14);
        assertTrue(WaveDoubleKnifeEdge.evaluateParaxialProfile(8.0, 4.0, 10.0, 2.0, 2.0, 0.3, reverse));
        assertEquals(forward[0], reverse[0], 1.0e-14);
        assertEquals(forward[1], reverse[1], 1.0e-14);
        assertFalse(WaveDoubleKnifeEdge.evaluateParaxialProfile(10.0, 4.0, 8.0, 2.0, 0.0, 0.3, reverse));
        assertFalse(WaveDoubleKnifeEdge.evaluateParaxialProfile(10.0, 0.0, 8.0, 2.0, 2.0, 0.3, reverse));
    }

    @Test
    void signedProfilePruningNeverDiscardsStrongerFields() {
        var random = new Random(816);
        var full = new double[2];
        var pruned = new double[2];
        int accepted = 0, rejected = 0;
        for (int i = 0; i < 8192; i++) {
            double a = 1.0 + 100.0 * random.nextDouble(), b = 1.0 + 100.0 * random.nextDouble(), c = 1.0 + 100.0 * random.nextDouble();
            double h1 = random.nextDouble() * 10.0, h2 = random.nextDouble() * 10.0;
            int secondSide = i % 2 == 0 ? 1 : -1;
            h2 *= secondSide;
            if (!WaveDoubleKnifeEdge.evaluateParaxialProfile(a, b, c, h1, h2, 1, secondSide, 0.3, full)) continue;
            double magnitude = Math.hypot(full[0], full[1]);
            assertTrue(WaveDoubleKnifeEdge.evaluateParaxialProfile(a, b, c, h1, h2, 1, secondSide, 0.3, magnitude * 0.999, pruned));
            assertEquals(full[0], pruned[0], 0.0);
            assertEquals(full[1], pruned[1], 0.0);
            accepted++;
            if (!WaveDoubleKnifeEdge.evaluateParaxialProfile(a, b, c, h1, h2, 1, secondSide, 0.3, magnitude * 16.0, pruned)) rejected++;
        }
        assertTrue(accepted > 4000);
        assertTrue(rejected > 1000);
    }

    @Test
    void embeddedQuadraturePreservesStrongCouplingAndAsymmetricParameters() {
        var random = new Random(2182);
        var field = new double[2];
        double maximumRelative = 0.0;
        for (int i = 0; i < 64; i++) {
            double p = 0.5 + random.nextDouble() * 3.0, q = i % 2 == 0 ? 0.5 + random.nextDouble() * 3.0 : 32.0 + random.nextDouble() * 224.0;
            double coupling = i % 4 < 2 ? 0.999 : -0.999;
            var expected = reference(p, q, coupling);
            assertTrue(WaveDoubleKnifeEdge.evaluate(p, q, coupling, field));
            double relative = Math.hypot(expected[0] - field[0], expected[1] - field[1]) / Math.hypot(expected[0], expected[1]);
            maximumRelative = Math.max(maximumRelative, relative);
            assertTrue(relative < 2.0e-10);
        }
        System.out.printf(java.util.Locale.ROOT, "[SPECTRA-DOUBLE-KNIFE-EDGE] strongCouplingCases=64 maxRelative=%.5g%n", maximumRelative);
    }

    @Test
    void projectedNormalsReduceToParallelProfilesAndMatchIndependentIntegral() {
        var random = new Random(1837);
        var actual = new double[3];
        var parallel = new double[2];
        for (int i = 0; i < 512; i++) {
            double a = 10.0 + random.nextDouble() * 40.0, b = 10.0 + random.nextDouble() * 40.0, c = 10.0 + random.nextDouble() * 40.0;
            double h = 0.1 + random.nextDouble() * 2.0, wavelength = 0.2 + random.nextDouble();
            int side = i % 2 == 0 ? 1 : -1;
            assertTrue(WaveDoubleKnifeEdge.evaluateParaxialProfile(a, b, c, h, side * h, 1, side, wavelength, parallel));
            assertTrue(WaveDoubleKnifeEdge.evaluateProjectedProfile(a, b, c, h, h, side, wavelength, 0.0, actual));
            assertEquals(parallel[0], actual[0], 2.0e-14);
            assertEquals(parallel[1], actual[1], 2.0e-14);
            assertEquals(0.5 * (h * h / a + (h - side * h) * (h - side * h) / b + h * h / c), actual[2], 2.0e-14);
        }
        for (int i = 0; i < 64; i++) {
            double a = 10.0 + random.nextDouble() * 40.0, b = 10.0 + random.nextDouble() * 40.0, c = 10.0 + random.nextDouble() * 40.0;
            double wavelength = 0.2 + random.nextDouble(), normal = random.nextDouble() * 1.8 - 0.9;
            double total = a + b + c, aa = a * (b + c) / total, bb = a * c * normal / total, cc = c * (a + b) / total;
            double determinant = aa * cc - bb * bb, u = cc / determinant, v = -bb / determinant, w = aa / determinant;
            double p = 0.05 + random.nextDouble() * 2.0, q = 0.05 + random.nextDouble() * 2.0;
            double g1 = p * Math.sqrt(u * wavelength / 2.0), g2 = q * Math.sqrt(w * wavelength / 2.0);
            double h1 = aa * g1 + bb * g2, h2 = bb * g1 + cc * g2;
            var expected = reference(p, q, -v / Math.sqrt(u * w));
            assertTrue(WaveDoubleKnifeEdge.evaluateProjectedProfile(a, b, c, h1, h2, normal, wavelength, 0.0, actual));
            assertEquals(expected[0], actual[0], 2.0e-12);
            assertEquals(expected[1], actual[1], 2.0e-12);
            double excess = 0.5 * (h1 * g1 + h2 * g2);
            assertEquals(excess, actual[2], 2.0e-13);
            double amplitude = Math.hypot(actual[0], actual[1]);
            assertTrue(WaveDoubleKnifeEdge.evaluateProjectedProfile(c, b, a, h2, h1, normal, wavelength, amplitude * 0.99, actual));
            assertEquals(expected[0], actual[0], 2.0e-12);
            assertEquals(expected[1], actual[1], 2.0e-12);
            assertEquals(excess, actual[2], 2.0e-13);
        }
    }
}
