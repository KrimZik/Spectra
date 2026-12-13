package com.krimzik.spectra.math;

public final class WaveCapturedPathTiming {
    private WaveCapturedPathTiming() {}

    public static double previousEventAge(double age, double speed, double dx, double dy, double dz, double ax, double ay, double az, double bx, double by, double bz) {
        if (!(age >= 0.0 && Double.isFinite(age) && speed > 0.0 && Double.isFinite(speed))) return Double.NaN;
        double ux = ax / speed, uy = ay / speed, uz = az / speed;
        double u2 = Math.fma(ux, ux, Math.fma(uy, uy, uz * uz));
        if (!(u2 < 1.0)) return Double.NaN;
        double x = Math.fma(ax - bx, age, dx) / speed, y = Math.fma(ay - by, age, dy) / speed, z = Math.fma(az - bz, age, dz) / speed;
        double r = Math.hypot(Math.hypot(x, y), z);
        double dot = Math.fma(x, ux, Math.fma(y, uy, z * uz));
        double root = Math.hypot(dot, Math.sqrt(1.0 - u2) * r);
        double time = dot < 0.0 ? r * (r / (root - dot)) : (root + dot) / (1.0 - u2);
        double result = age + time;
        return time > 0.0 && Double.isFinite(result) ? result : Double.NaN;
    }
}