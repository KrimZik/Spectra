package com.krimzik.spectra.math;

public final class WaveMultipathMath {
    public record Result(double amplitude, double phaseRadians, double power, int paths) {}

    private WaveMultipathMath() {}

    public static final class Accumulator {
        private double real;
        private double imaginary;
        private int paths;

        public void reset() {
            real = 0.0;
            imaginary = 0.0;
            paths = 0;
        }

        public void add(double amplitude, double carrierFrequencyHz, double delaySeconds, double phaseOffsetRadians) {
            if (!(Double.isFinite(amplitude) && amplitude >= 0.0 && Double.isFinite(carrierFrequencyHz) && carrierFrequencyHz > 0.0 && Double.isFinite(delaySeconds) && delaySeconds >= 0.0 && Double.isFinite(phaseOffsetRadians))) {
                throw new IllegalArgumentException("Invalid wave contribution");
            }
            if (amplitude == 0.0) {
                return;
            }
            double cycles = Math.IEEEremainder(carrierFrequencyHz * delaySeconds, 1.0);
            double phase = Math.IEEEremainder(phaseOffsetRadians - (2.0 * Math.PI) * cycles, (2.0 * Math.PI));
            real = Math.fma(amplitude, Math.cos(phase), real);
            imaginary = Math.fma(amplitude, Math.sin(phase), imaginary);
            paths++;
        }

        public double amplitude() {
            return Math.hypot(real, imaginary);
        }

        public double power() {
            return Math.fma(real, real, imaginary * imaginary);
        }

        public Result result() {
            return new Result(amplitude(), Math.atan2(imaginary, real), power(), paths);
        }
    }
}