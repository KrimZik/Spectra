package com.krimzik.spectra.api.material;

import com.krimzik.spectra.api.motion.FrequencyMotionSnapshot;
import com.krimzik.spectra.math.FrequencyDoppler;
import com.krimzik.spectra.math.WaveCapturedPathTiming;
import com.krimzik.spectra.math.WavePathGeometry.Point;
import org.junit.jupiter.api.Test;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

class WaveThreeLegMotionTest {
    private static final double FREQUENCY = 915000000.0, SPEED = 299792458.0;
    private static final Point ZERO = new Point(0.0, 0.0, 0.0);

    private static Point randomPoint(Random random, double scale) {
        return new Point((random.nextDouble() * 2.0 - 1.0) * scale, (random.nextDouble() * 2.0 - 1.0) * scale, (random.nextDouble() * 2.0 - 1.0) * scale);
    }

    private static FrequencyMotionSnapshot motion(Point position, Point velocity) {
        return new FrequencyMotionSnapshot(position.x(), position.y(), position.z(), velocity.x(), velocity.y(), velocity.z());
    }

    private static double leg(double frequency, double speed, Point from, Point to, double distance, Point emitter, Point receiver) {
        return FrequencyDoppler.receivedFrequencyHz(frequency, speed, to.x() - from.x(), to.y() - from.y(), to.z() - from.z(), distance, emitter.x(), emitter.y(), emitter.z(), receiver.x(), receiver.y(), receiver.z());
    }

    private static double age(double age, double speed, Point from, Point to, Point emitter, Point receiver) {
        return WaveCapturedPathTiming.previousEventAge(age, speed, to.x() - from.x(), to.y() - from.y(), to.z() - from.z(), emitter.x(), emitter.y(), emitter.z(), receiver.x(), receiver.y(), receiver.z());
    }

    private static boolean reference(double frequency, double speed, Point source, Point first, Point second, Point receiver, Point tv, Point rv, Point av, Point bv, boolean filtered, boolean secondField, double[] result) {
        double d1 = source.distanceTo(first), d2 = first.distanceTo(second), d3 = second.distanceTo(receiver);
        try {
            result[0] = leg(frequency, speed, source, first, d1, tv, ZERO);
            double incident1 = leg(frequency, speed, source, first, d1, tv, av);
            result[1] = leg(incident1, speed, first, second, d2, av, ZERO);
            double incident2 = leg(incident1, speed, first, second, d2, av, bv);
            result[2] = leg(incident2, speed, second, receiver, d3, bv, ZERO);
            result[3] = leg(incident2, speed, second, receiver, d3, bv, rv);
            if (filtered) return false;
            result[5] = speed / (secondField ? incident2 : incident1);
            if (!(Math.abs(incident2 / incident1 - 1.0) <= 0.001)) return false;
        } catch (IllegalArgumentException exception) {
            return false;
        }
        double time = age(0.0, speed, second, receiver, bv, rv);
        time = age(time, speed, first, second, av, bv);
        result[4] = age(time, speed, source, first, tv, av);
        double maxVelocity = Math.max(Math.max(tv.distanceTo(ZERO), rv.distanceTo(ZERO)), Math.max(av.distanceTo(ZERO), bv.distanceTo(ZERO)));
        return Double.isFinite(frequency * result[4]) && maxVelocity * result[4] <= Math.min(0.05 * result[5], 0.001 * Math.min(d1, Math.min(d2, d3)));
    }

    private static void same(double expected, double actual) {
        assertEquals(Double.doubleToLongBits(expected), Double.doubleToLongBits(actual));
    }

    @Test
    void coupledMotionPreservesExactFrequenciesTimingAndRejections() {
        var work = new WaveDiffractionPaths.ThreeLegMotion();
        double[] expected = new double[6];
        int[] index = new int[1];
        var legs = new WaveDiffractionPaths.AirLeg() {
            public double lossDb(Point from, Point to, double distance) {
                throw new AssertionError("Missing spectral frequency");
            }

            public double lossDbAtFrequency(Point from, Point to, double distance, double localFrequency) {
                same(expected[index[0]++], localFrequency);
                return 0.25;
            }
        };
        int accepted = 0;
        for (int kind = 0; kind < 10; kind++) {
            var random = new Random(3973 + kind);
            for (int i = 0; i < 8192; i++) {
                var source = randomPoint(random, 32.0);
                var first = randomPoint(random, 32.0);
                var second = randomPoint(random, 32.0);
                var receiver = randomPoint(random, 32.0);
                double speed = kind == 5 ? 343.0 : SPEED, scale = kind == 5 ? 200.0 : 50.0;
                var tv = randomPoint(random, scale);
                var rv = randomPoint(random, scale);
                var av = randomPoint(random, scale);
                var bv = randomPoint(random, scale);
                if (kind == 0) tv = rv = av = bv = ZERO;
                if (kind == 1) av = bv = ZERO;
                if (kind == 2) tv = rv = ZERO;
                if (kind == 6) av = new Point(2.0 * SPEED, 2.0 * SPEED, 2.0 * SPEED);
                if (kind == 7) first = source;
                if (kind == 8) {
                    speed = Math.scalb(1.0, random.nextInt(1000) - 500);
                    tv = rv = av = bv = ZERO;
                }
                if (kind == 9) tv = rv = new Point(-0.0, 0.0, -0.0);
                double frequency = kind == 8 ? Math.scalb(1.0, random.nextInt(1000) - 500) : FREQUENCY;
                boolean filtered = kind == 4, secondField = (i & 1) == 0;
                boolean valid = reference(frequency, speed, source, first, second, receiver, tv, rv, av, bv, filtered, secondField, expected);
                assertEquals(valid, work.evaluate(frequency, speed, source, first, second, receiver, motion(source, tv), motion(receiver, rv), av, bv, value -> !filtered, secondField));
                if (!valid) continue;
                accepted++;
                same(expected[3], work.shifted);
                same(expected[4], work.delay);
                same(expected[5], work.fieldWavelength);
                index[0] = 0;
                same(0.75, WaveDiffractionPaths.validatedSpectralLoss(legs, source, first, second, receiver, source.distanceTo(first), first.distanceTo(second), second.distanceTo(receiver), work));
                assertEquals(3, index[0]);
            }
        }
        assertTrue(accepted >= 40960);
    }
}
