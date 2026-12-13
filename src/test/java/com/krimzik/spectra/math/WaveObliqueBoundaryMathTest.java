package com.krimzik.spectra.math;

import com.krimzik.spectra.api.motion.FrequencyMotionSnapshot;
import org.junit.jupiter.api.Test;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

class WaveObliqueBoundaryMathTest {
    @Test
    void normalAndEqualSpeedBoundariesMatchExistingCoefficients() {
        var reflection = new WaveBoundaryMath.Reflection();
        for (double first : new double[]{0.01, 1.0, 3.0, 100.0}) for (double second : new double[]{0.01, 1.0, 3.0, 100.0}) {
            double expected = WaveBoundaryMath.reflectionCoefficient(first, second);
            reflection.evaluate(first, second, 100.0, 200.0, 1.0);
            assertEquals(expected, reflection.magnitude() * Math.cos(reflection.phaseRadians()), 1.0e-14);
            for (double cosine : new double[]{0.0, 0.1, 0.5, 1.0}) {
                reflection.evaluate(first, second, 100.0, 100.0, cosine);
                assertEquals(expected, reflection.magnitude() * Math.cos(reflection.phaseRadians()), 1.0e-14);
                assertEquals(WaveBoundaryMath.transmittance(first, second), WaveBoundaryMath.transmissionAtAngles(first, second, cosine, cosine), 1.0e-14);
                assertFalse(reflection.totalInternalReflection());
            }
        }
    }

    @Test
    void obliqueCoefficientsConserveEnergyAndAreReciprocal() {
        var reflection = new WaveBoundaryMath.Reflection();
        var random = new Random(41391);
        for (int i = 0; i < 20000; i++) {
            double a = Math.exp(random.nextDouble() * 12.0 - 6.0), b = Math.exp(random.nextDouble() * 12.0 - 6.0);
            double first = 100.0, second = first * (0.25 + 2.0 * random.nextDouble());
            double sine = random.nextDouble() * Math.min(1.0, first / second) * 0.999999;
            double incident = Math.sqrt(1.0 - sine * sine), transmittedSine = sine * second / first;
            double transmitted = Math.sqrt(1.0 - transmittedSine * transmittedSine);
            double expected = (b * incident - a * transmitted) / (b * incident + a * transmitted);
            reflection.evaluate(a, b, first, second, incident);
            double t = WaveBoundaryMath.transmissionAtAngles(a, b, incident, transmitted);
            assertFalse(reflection.totalInternalReflection());
            assertEquals(expected, reflection.magnitude() * Math.cos(reflection.phaseRadians()), 2.0e-10);
            assertEquals(1.0, t + reflection.energyFraction(), 2.0e-10);
            assertEquals(t, WaveBoundaryMath.transmissionAtAngles(b, a, transmitted, incident), 1.0e-14);
        }
    }

    @Test
    void totalInternalReflectionRetainsUnitMagnitudeAndComplexPhase() {
        var reflection = new WaveBoundaryMath.Reflection();
        double critical = Math.sqrt(0.75);
        reflection.evaluate(3.0, 1.0, 100.0, 200.0, critical + 1.0e-8);
        assertFalse(reflection.totalInternalReflection());
        reflection.evaluate(3.0, 1.0, 100.0, 200.0, critical - 1.0e-8);
        assertTrue(reflection.totalInternalReflection());
        assertEquals(1.0, reflection.energyFraction(), 0.0);
        assertTrue(reflection.phaseRadians() < 0.01);
        reflection.evaluate(3.0, 1.0, 100.0, 200.0, 0.5);
        double expected = 2.0 * Math.atan2(3.0 * Math.sqrt(2.0), 0.5);
        assertEquals(expected, reflection.phaseRadians(), 1.0e-14);
        assertEquals(1.0, Math.hypot(reflection.magnitude() * Math.cos(expected), reflection.magnitude() * Math.sin(expected)), 1.0e-14);
        reflection.evaluate(1.0, 1.0, 200.0, 100.0, 0.5);
        assertFalse(reflection.totalInternalReflection());
        assertTrue(reflection.magnitude() > 0.0);
        reflection.evaluate(1.0, 1.0, 100.0, 200.0, 0.5);
        assertTrue(reflection.totalInternalReflection());
    }

    @Test
    void extremeCoefficientsStayFiniteAndInvalidInputsAreRejected() {
        var reflection = new WaveBoundaryMath.Reflection();
        reflection.evaluate(1.0e-300, 1.0e300, 1.0e-300, 1.0e300, 0.5);
        assertTrue(reflection.totalInternalReflection());
        assertTrue(Double.isFinite(reflection.phaseRadians()));
        assertEquals(1.0, reflection.magnitude(), 0.0);
        assertTrue(Double.isFinite(WaveBoundaryMath.transmissionAtAngles(1.0e-300, 1.0e300, 1.0, 0.01)));
        assertThrows(IllegalArgumentException.class, () -> reflection.evaluate(1.0, 1.0, 0.0, 1.0, 0.5));
        assertThrows(IllegalArgumentException.class, () -> reflection.evaluate(1.0, 1.0, 1.0, 1.0, Double.NaN));
        assertThrows(IllegalArgumentException.class, () -> WaveBoundaryMath.transmissionAtAngles(1.0, 1.0, -1.0, 1.0));
    }

    @Test
    void primitiveDopplerLegsAgreeWithExistingMotionMath() {
        var random = new Random(6482);
        for (int i = 0; i < 10000; i++) {
            double x = 1.0 + random.nextDouble() * 5.0, y = random.nextDouble() * 3.0, z = random.nextDouble() * 5.0;
            double vx = random.nextDouble() * 10.0, vy = random.nextDouble() * 10.0, vz = random.nextDouble() * 10.0;
            double wx = random.nextDouble() * 10.0, wy = random.nextDouble() * 10.0, wz = random.nextDouble() * 10.0;
            double frequency = 915e6, speed = 100.0 + random.nextDouble() * 500.0;
            var a = new FrequencyMotionSnapshot(0, 0, 0, vx, vy, vz);
            var b = new FrequencyMotionSnapshot(x, y, z, wx, wy, wz);
            double distance = Math.hypot(Math.hypot(x, y), z);
            assertEquals(FrequencyDoppler.receivedFrequencyHz(frequency, speed, a, b), FrequencyDoppler.receivedFrequencyHz(frequency, speed, x, y, z, distance, vx, vy, vz, wx, wy, wz), 0.0);
        }
    }
}
