package com.krimzik.spectra.api.material;

import java.util.Arrays;

final class WaveDependencyBounds {
    private static final int MAX_TRACE_VALUES = 16 * 6;
    private final double minX, minY, minZ, maxX, maxY, maxZ;
    private final double[] segments;

    WaveDependencyBounds(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
        this(minX, minY, minZ, maxX, maxY, maxZ, null);
    }

    private WaveDependencyBounds(double minX, double minY, double minZ, double maxX, double maxY, double maxZ, double[] segments) {
        this.minX = minX;
        this.minY = minY;
        this.minZ = minZ;
        this.maxX = maxX;
        this.maxY = maxY;
        this.maxZ = maxZ;
        this.segments = segments;
    }

    @Override
    public String toString() { return "Bounds[minX=" + minX + ", minY=" + minY + ", minZ=" + minZ + ", maxX=" + maxX + ", maxY=" + maxY + ", maxZ=" + maxZ + "]"; }

    long dependencyBytes() { return (long) (6 + (segments == null ? 0 : segments.length)) * Double.BYTES; }

    boolean sameTrace(WaveDependencyBounds other) {
        return this == other || other != null && minX == other.minX && minY == other.minY && minZ == other.minZ && maxX == other.maxX && maxY == other.maxY && maxZ == other.maxZ && Arrays.equals(segments, other.segments);
    }

    boolean separated(WaveDependencyBounds other) {
        if (other == null || !supported() || !other.supported()) return false;
        if (maxX < other.minX || minX > other.maxX || maxY < other.minY || minY > other.maxY || maxZ < other.minZ || minZ > other.maxZ) return true;
        return segments != null && other.excludesTrace(segments, segments.length);
    }

    private boolean supported() {
        return supported(minX, minY, minZ, maxX, maxY, maxZ);
    }

    private static boolean supported(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
        return minX <= maxX && minY <= maxY && minZ <= maxZ && minX >= -64000000.0 && maxX <= 64000000.0 && minY >= -64000000.0 && maxY <= 64000000.0 && minZ >= -64000000.0 && maxZ <= 64000000.0;
    }

    boolean excludesSegment(double ax, double ay, double az, double bx, double by, double bz) {
        return (ax < minX && bx < minX || ax > maxX && bx > maxX || ay < minY && by < minY || ay > maxY && by > maxY || az < minZ && bz < minZ || az > maxZ && bz > maxZ) && Math.abs(ax) <= 64000000.0 && Math.abs(ay) <= 64000000.0 && Math.abs(az) <= 64000000.0 && Math.abs(bx) <= 64000000.0 && Math.abs(by) <= 64000000.0 && Math.abs(bz) <= 64000000.0;
    }

    boolean excludesPoint(double x, double y, double z) {
        return supported() && Math.abs(x) <= 64000000.0 && Math.abs(y) <= 64000000.0 && Math.abs(z) <= 64000000.0 && (x < minX || x > maxX || y < minY || y > maxY || z < minZ || z > maxZ);
    }

    private boolean excludesTrace(double[] trace, int size) {
        for (int i = 0; i < size; i += 6) {
            if (!excludesTraceSegment(trace[i], trace[i + 1], trace[i + 2], trace[i + 3], trace[i + 4], trace[i + 5])) return false;
        }
        return true;
    }

    private boolean excludesTraceSegment(double ax, double ay, double az, double bx, double by, double bz) {
        if (excludesSegment(ax, ay, az, bx, by, bz)) return true;
        double enter = Math.max(entry(ax, bx, minX, maxX), Math.max(entry(ay, by, minY, maxY), entry(az, bz, minZ, maxZ)));
        double exit = Math.min(exit(ax, bx, minX, maxX), Math.min(exit(ay, by, minY, maxY), exit(az, bz, minZ, maxZ)));
        return enter > exit;
    }

    private static double entry(double a, double b, double min, double max) {
        if (a < min) return b < min ? 2.0 : lowerRatio(min - a, b - a);
        if (a > max) return b > max ? 2.0 : lowerRatio(a - max, a - b);
        return 0.0;
    }

    private static double exit(double a, double b, double min, double max) {
        if (b < min) return a < min ? -1.0 : upperRatio(a - min, a - b);
        if (b > max) return a > max ? -1.0 : upperRatio(max - a, b - a);
        return 1.0;
    }

    private static double lowerRatio(double numerator, double denominator) {
        return Math.nextDown(Math.nextDown(numerator) / Math.nextUp(denominator));
    }

    private static double upperRatio(double numerator, double denominator) {
        return Math.nextUp(Math.nextUp(numerator) / Math.nextDown(denominator));
    }

    static final class Builder {
        private double minX, minY, minZ, maxX, maxY, maxZ;
        private boolean valid;
        private double[] trace;
        private int traceSize;

        void reset() {
            minX = minY = minZ = Double.POSITIVE_INFINITY;
            maxX = maxY = maxZ = Double.NEGATIVE_INFINITY;
            valid = true;
            traceSize = -1;
        }

        void resetTrace() {
            reset();
            if (trace == null) trace = new double[MAX_TRACE_VALUES];
            traceSize = 0;
        }

        void includeSegment(double ax, double ay, double az, double bx, double by, double bz) {
            includeBounds(ax, ay, az);
            includeBounds(bx, by, bz);
            if (traceSize < 0) return;
            if (traceSize == MAX_TRACE_VALUES) {
                traceSize = -1;
                return;
            }
            trace[traceSize++] = ax;
            trace[traceSize++] = ay;
            trace[traceSize++] = az;
            trace[traceSize++] = bx;
            trace[traceSize++] = by;
            trace[traceSize++] = bz;
        }

        void include(double x, double y, double z) {
            if (traceSize >= 0) includeSegment(x, y, z, x, y, z);
            else includeBounds(x, y, z);
        }

        private void includeBounds(double x, double y, double z) {
            if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)) {
                valid = false;
                return;
            }
            minX = Math.min(minX, x);
            minY = Math.min(minY, y);
            minZ = Math.min(minZ, z);
            maxX = Math.max(maxX, x);
            maxY = Math.max(maxY, y);
            maxZ = Math.max(maxZ, z);
        }

        boolean separated(WaveDependencyBounds other) {
            if (!valid || other == null || !other.supported() || !supported(Math.nextDown(minX), Math.nextDown(minY), Math.nextDown(minZ), Math.nextUp(maxX), Math.nextUp(maxY), Math.nextUp(maxZ))) return false;
            if (Math.nextUp(maxX) < other.minX || Math.nextDown(minX) > other.maxX || Math.nextUp(maxY) < other.minY || Math.nextDown(minY) > other.maxY || Math.nextUp(maxZ) < other.minZ || Math.nextDown(minZ) > other.maxZ) return true;
            return traceSize >= 0 && other.excludesTrace(trace, traceSize);
        }

        WaveDependencyBounds freeze(double margin) {
            if (!valid || minX > maxX || !(margin >= 0.0 && Double.isFinite(margin))) return null;
            return new WaveDependencyBounds(Math.nextDown(minX - margin), Math.nextDown(minY - margin), Math.nextDown(minZ - margin), Math.nextUp(maxX + margin), Math.nextUp(maxY + margin), Math.nextUp(maxZ + margin), traceSize >= 0 && margin == 0.0 ? Arrays.copyOf(trace, traceSize) : null);
        }
    }
}