package com.krimzik.spectra.math;

public final class WaveBoundaryMath {
    private WaveBoundaryMath() {}

    public static double reflectance(double firstImpedance, double secondImpedance) {
        double ratio = impedanceRatio(firstImpedance, secondImpedance);
        double contrast = (1.0 - ratio) / (1.0 + ratio);
        return contrast * contrast;
    }

    public static double transmittance(double firstImpedance, double secondImpedance) {
        double ratio = impedanceRatio(firstImpedance, secondImpedance);
        double sum = 1.0 + ratio;
        return 4.0 * ratio / (sum * sum);
    }

    public static double reflectionCoefficient(double firstImpedance, double secondImpedance) {
        double ratio = impedanceRatio(firstImpedance, secondImpedance);
        double magnitude = (1.0 - ratio) / (1.0 + ratio);
        return secondImpedance >= firstImpedance ? magnitude : -magnitude;
    }

    public static double transmissionAmplitudeFactor(double firstImpedance, double secondImpedance) {
        return Math.sqrt(transmittance(firstImpedance, secondImpedance));
    }

    public static double transmissionAtAngles(double firstImpedance, double secondImpedance, double incidentCosine, double transmittedCosine) {
        double impedanceRatio = impedanceRatio(firstImpedance, secondImpedance);
        requireCosine(incidentCosine);
        requireCosine(transmittedCosine);
        double ratio;
        if (incidentCosine == transmittedCosine) {
            ratio = impedanceRatio;
        } else if (incidentCosine == 0.0 || transmittedCosine == 0.0) {
            return 0.0;
        } else {
            double scale = Math.max(firstImpedance, secondImpedance);
            double a = (secondImpedance / scale) * incidentCosine;
            double b = (firstImpedance / scale) * transmittedCosine;
            ratio = a > 0.0 && b > 0.0 ? Math.min(a, b) / Math.max(a, b) : Math.exp(-Math.abs(logProductRatio(secondImpedance, incidentCosine, firstImpedance, transmittedCosine)));
        }
        double sum = 1.0 + ratio;
        return Math.min(1.0, 4.0 * ratio / (sum * sum));
    }

    private static double logProductRatio(double a, double x, double b, double y) {
        return (Math.log(a) - Math.log(b)) + (Math.log(x) - Math.log(y));
    }

    private static double productContrast(double a, double x, double b, double y) {
        if (x == 0.0 || y == 0.0) return x == y ? 0.0 : x == 0.0 ? -1.0 : 1.0;
        double scale = Math.max(a, b);
        double first = (a / scale) * x, second = (b / scale) * y;
        if (first > 0.0 && second > 0.0) return (first - second) / (first + second);
        double log = logProductRatio(a, x, b, y);
        double ratio = Math.exp(-Math.abs(log));
        return Math.copySign((1.0 - ratio) / (1.0 + ratio), log);
    }

    public static final class Reflection {
        private double magnitude, phase;

        public double magnitude() { return magnitude; }
        public double phaseRadians() { return phase; }
        public double energyFraction() { return magnitude * magnitude; }
        public boolean totalInternalReflection() { return totalInternalReflection; }

        private boolean totalInternalReflection;

        public void evaluate(double firstImpedance, double secondImpedance, double firstSpeed, double secondSpeed, double incidentCosine) {
            double ratio = impedanceRatio(firstImpedance, secondImpedance);
            requireCosine(incidentCosine);
            if (!(firstSpeed > 0.0 && Double.isFinite(firstSpeed) && secondSpeed > 0.0 && Double.isFinite(secondSpeed))) throw new IllegalArgumentException("Invalid propagation speed");
            totalInternalReflection = false;
            if (firstSpeed == secondSpeed || incidentCosine == 1.0) {
                double coefficient = (1.0 - ratio) / (1.0 + ratio);
                magnitude = coefficient;
                phase = coefficient != 0.0 && secondImpedance < firstImpedance ? Math.PI : 0.0;
                return;
            }
            double sine = Math.sqrt((1.0 - incidentCosine) * (1.0 + incidentCosine));
            double speedRatio = secondSpeed / firstSpeed;
            double transmittedSine = Double.isFinite(speedRatio) && speedRatio > 0.0 ? sine * speedRatio : (sine * secondSpeed) / firstSpeed;
            double scale = Math.max(firstImpedance, secondImpedance);
            double a = (secondImpedance / scale) * incidentCosine;
            double b = firstImpedance / scale;
            if (transmittedSine > 1.0) {
                totalInternalReflection = true;
                magnitude = 1.0;
                double evanescent = Math.sqrt(transmittedSine - 1.0) * Math.sqrt(transmittedSine + 1.0);
                double imaginary = b * evanescent;
                if (a > 0.0 && imaginary > 0.0 && Double.isFinite(imaginary)) {
                    phase = 2.0 * Math.atan2(imaginary, a);
                } else if (incidentCosine == 0.0) {
                    phase = Math.PI;
                } else {
                    double logEvanescent = Double.isFinite(transmittedSine) ? Math.log(evanescent) : Math.log(sine) + Math.log(secondSpeed) - Math.log(firstSpeed);
                    double logRatio = Math.log(firstImpedance) - Math.log(secondImpedance) + logEvanescent - Math.log(incidentCosine);
                    phase = logRatio >= 0.0 ? 2.0 * Math.atan2(1.0, Math.exp(-logRatio)) : 2.0 * Math.atan2(Math.exp(logRatio), 1.0);
                }
                return;
            }
            double transmittedCosine = Math.sqrt((1.0 - transmittedSine) * (1.0 + transmittedSine));
            double contrast = productContrast(secondImpedance, incidentCosine, firstImpedance, transmittedCosine);
            magnitude = Math.abs(contrast);
            phase = contrast < 0.0 ? Math.PI : 0.0;
        }
    }

    private static void requireCosine(double cosine) {
        if (!(cosine >= 0.0 && cosine <= 1.0)) throw new IllegalArgumentException("Invalid incidence cosine");
    }

    private static double impedanceRatio(double first, double second) {
        if (!Double.isFinite(first) || first <= 0.0 || !Double.isFinite(second) || second <= 0.0) {
            throw new IllegalArgumentException("Invalid wave impedance");
        }

        return Math.min(first, second) / Math.max(first, second);
    }
}