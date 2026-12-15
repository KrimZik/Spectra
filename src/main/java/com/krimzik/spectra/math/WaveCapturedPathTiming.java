package com.krimzik.spectra.math;

import com.krimzik.spectra.api.motion.FrequencyMotionSnapshot;

public final class WaveCapturedPathTiming {
    private WaveCapturedPathTiming() {}

    public static double twoLegEventAge(double speed, double dx, double dy, double dz, double ex, double ey, double ez, double ax, double ay, double az, double bx, double by, double bz, double cx, double cy, double cz) {
        if (speed >= 1.0e-50 && speed <= 1.0e50) {
            double c2 = speed * speed;
            double age = distanceSpaceDuration(c2, dx, dy, dz, bx, by, bz);
            double time = distanceSpaceDuration(c2, Math.fma(ax - bx, age, ex), Math.fma(ay - by, age, ey), Math.fma(az - bz, age, ez), ax, ay, az);
            double result = age + time;
            if (age > 0.0 && time > age * 1.0e-8 && Double.isFinite(result) && Double.isFinite(bx - cx) && Double.isFinite(by - cy) && Double.isFinite(bz - cz)) return result;
        }

        double age = previousEventAge(0.0, speed, dx, dy, dz, bx, by, bz, cx, cy, cz);
        return previousEventAge(age, speed, ex, ey, ez, ax, ay, az, bx, by, bz);
    }

    public static double threeLegEventAge(double speed, WavePathGeometry.Point source, WavePathGeometry.Point first, WavePathGeometry.Point second, WavePathGeometry.Point receiver, FrequencyMotionSnapshot sourceVelocity, WavePathGeometry.Point firstVelocity, WavePathGeometry.Point secondVelocity, FrequencyMotionSnapshot receiverVelocity) {
        double age = previousEventAge(0.0, speed, receiver.x() - second.x(), receiver.y() - second.y(), receiver.z() - second.z(), secondVelocity.x(), secondVelocity.y(), secondVelocity.z(), receiverVelocity.vx(), receiverVelocity.vy(), receiverVelocity.vz());
        age = previousEventAge(age, speed, second.x() - first.x(), second.y() - first.y(), second.z() - first.z(), firstVelocity.x(), firstVelocity.y(), firstVelocity.z(), secondVelocity.x(), secondVelocity.y(), secondVelocity.z());
        return previousEventAge(age, speed, first.x() - source.x(), first.y() - source.y(), first.z() - source.z(), sourceVelocity.vx(), sourceVelocity.vy(), sourceVelocity.vz(), firstVelocity.x(), firstVelocity.y(), firstVelocity.z());
    }

    private static double distanceSpaceDuration(double c2, double x, double y, double z, double ax, double ay, double az) {
        double v2 = Math.fma(ax, ax, Math.fma(ay, ay, az * az));
        if (!(v2 <= c2 * 0.25)) return Double.NaN;
        double q = c2 - v2, squared = Math.fma(x, x, Math.fma(y, y, z * z));
        double dot = Math.fma(x, ax, Math.fma(y, ay, z * az));
        double discriminant = Math.fma(dot, dot, q * squared);
        if (!(squared >= Double.MIN_NORMAL && discriminant >= Double.MIN_NORMAL && Double.isFinite(discriminant))) return Double.NaN;
        return (Math.sqrt(discriminant) + dot) / q;
    }

    public static double previousEventAge(double age, double speed, double dx, double dy, double dz, double ax, double ay, double az, double bx, double by, double bz) {
        if (!(age >= 0.0 && Double.isFinite(age) && speed > 0.0 && Double.isFinite(speed))) return Double.NaN;
        double ux = ax / speed, uy = ay / speed, uz = az / speed;
        double u2 = Math.fma(ux, ux, Math.fma(uy, uy, uz * uz));
        if (!(u2 < 1.0)) return Double.NaN;
        double x = Math.fma(ax - bx, age, dx) / speed, y = Math.fma(ay - by, age, dy) / speed, z = Math.fma(az - bz, age, dz) / speed;
        double dot = Math.fma(x, ux, Math.fma(y, uy, z * uz)), factor = 1.0 - u2;
        double squared = Math.fma(x, x, Math.fma(y, y, z * z));
        double discriminant = Math.fma(dot, dot, factor * squared);
        double time;
        if (squared >= Double.MIN_NORMAL && Double.isFinite(squared) && discriminant >= Double.MIN_NORMAL && Double.isFinite(discriminant)) {
            double root = Math.sqrt(discriminant);
            time = dot < 0.0 ? squared / (root - dot) : (root + dot) / factor;
        } else {
            double r = Math.hypot(Math.hypot(x, y), z);
            double root = Math.hypot(dot, Math.sqrt(factor) * r);
            time = dot < 0.0 ? r * (r / (root - dot)) : (root + dot) / factor;
        }
        double result = age + time;
        return time > 0.0 && Double.isFinite(result) ? result : Double.NaN;
    }
}