package com.krimzik.spectra.math;

public final class WaveLosslessRegion {
    private static final double MARGIN = 0.001;
    private static final double MIN_NORMAL_DISTANCE = 0.125;
    private static final int MAX_WIDTH = 32;

    @FunctionalInterface
    public interface Cells {
        int state(int x, int y, int z);
    }

    private final int minX, minY, minZ, maxX, maxY, maxZ, knownFaces;

    private WaveLosslessRegion(int[] lo, int[] hi, int knownFaces) {
        minX = lo[0]; minY = lo[1]; minZ = lo[2];
        maxX = hi[0] + 1; maxY = hi[1] + 1; maxZ = hi[2] + 1;
        this.knownFaces = knownFaces;
    }

    public static WaveLosslessRegion expand(WavePathGeometry.Point[] tx, WavePathGeometry.Point[] rx, Cells cells) {
        int[] lo = {Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MAX_VALUE};
        int[] hi = {Integer.MIN_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE};
        for (var points : new WavePathGeometry.Point[][]{tx, rx}) for (var p : points) {
            double[] values = {p.x(), p.y(), p.z()};
            for (int a = 0; a < 3; a++) {
                if (!Double.isFinite(values[a]) || Math.abs(values[a]) > 30_000_000.0) return null;
                lo[a] = Math.min(lo[a], (int) Math.floor(values[a] - MARGIN));
                hi[a] = Math.max(hi[a], (int) Math.floor(values[a] + MARGIN));
            }
        }
        for (int a = 0; a < 3; a++) if (hi[a] < lo[a] || hi[a] - lo[a] + 1 > MAX_WIDTH) return null;
        if (!check(cells, lo, hi, true)) return null;
        int[] lower = lo.clone(), upper = hi.clone();
        for (int a = 0; a < 3; a++) { lower[a] -= 8; upper[a] += 8; }
        boolean changed;
        do {
            changed = false;
            for (int a = 0; a < 3; a++) for (int side = 0; side < 2; side++) {
                int next = side == 0 ? lo[a] - 1 : hi[a] + 1;
                if (next < lower[a] || next > upper[a] || hi[a] - lo[a] + 1 >= MAX_WIDTH) continue;
                if (face(cells, lo, hi, a, next, true)) {
                    if (side == 0) lo[a] = next; else hi[a] = next;
                    changed = true;
                }
            }
        } while (changed);
        int known = 0;
        for (int a = 0; a < 3; a++) for (int side = 0; side < 2; side++) {
            if (face(cells, lo, hi, a, side == 0 ? lo[a] - 1 : hi[a] + 1, false)) known |= 1 << (a * 2 + side);
        }
        return new WaveLosslessRegion(lo, hi, known);
    }

    private static boolean face(Cells cells, int[] lo, int[] hi, int axis, int coordinate, boolean zero) {
        int[] a = lo.clone(), b = hi.clone();
        a[axis] = b[axis] = coordinate;
        return check(cells, a, b, zero);
    }

    private static boolean check(Cells cells, int[] lo, int[] hi, boolean zero) {
        for (int x = lo[0]; x <= hi[0]; x++) for (int z = lo[2]; z <= hi[2]; z++) for (int y = lo[1]; y <= hi[1]; y++) {
            int state = cells.state(x, y, z);
            if (state < 0 || (zero && state != 0)) return false;
        }
        return true;
    }

    public boolean containsSegment(WavePathGeometry.Point from, WavePathGeometry.Point to) {
        return containsSegment(from.x(), from.y(), from.z(), to.x(), to.y(), to.z());
    }

    public boolean containsSegment(double fromX, double fromY, double fromZ, double toX, double toY, double toZ) {
        boolean fromInside = inside(fromX, fromY, fromZ), toInside = inside(toX, toY, toZ);
        if (fromInside && toInside) return true;
        if (fromInside) return containsBounce(fromX, fromY, fromZ, toX, toY, toZ, fromX, fromY, fromZ);
        if (toInside) return containsBounce(toX, toY, toZ, fromX, fromY, fromZ, toX, toY, toZ);
        return false;
    }

    public boolean containsReflection(WavePathGeometry.Point from, double x, double y, double z, WavePathGeometry.Point to) {
        return inside(from.x(), from.y(), from.z()) && inside(to.x(), to.y(), to.z())
                && containsBounce(from.x(), from.y(), from.z(), x, y, z, to.x(), to.y(), to.z());
    }

    private boolean inside(double x, double y, double z) {
        return interior(x, minX, maxX) && interior(y, minY, maxY) && interior(z, minZ, maxZ);
    }

    private boolean containsBounce(double fromX, double fromY, double fromZ, double x, double y, double z, double toX, double toY, double toZ) {
        boolean ix = interior(x, minX, maxX), iy = interior(y, minY, maxY), iz = interior(z, minZ, maxZ);
        if (ix && iy && iz) return true;
        if (iy && iz && awayFromBoundary(y) && awayFromBoundary(z)) return boundary(fromX, x, toX, minX, maxX, 0);
        if (ix && iz && awayFromBoundary(x) && awayFromBoundary(z)) return boundary(fromY, y, toY, minY, maxY, 2);
        if (ix && iy && awayFromBoundary(x) && awayFromBoundary(y)) return boundary(fromZ, z, toZ, minZ, maxZ, 4);
        return false;
    }

    private boolean boundary(double from, double bounce, double to, int lo, int hi, int bit) {
        int face = bounce == lo ? bit : bounce == hi ? bit + 1 : -1;
        if (face < 0 || (knownFaces & (1 << face)) == 0) return false;
        double delta = bounce - from;
        if (Math.abs(delta) < MIN_NORMAL_DISTANCE || Math.abs(to - bounce) < MIN_NORMAL_DISTANCE) return false;
        return delta * (1.0 / delta) >= 1.0;
    }

    private static boolean interior(double value, int lo, int hi) {
        return value > lo + MARGIN && value < hi - MARGIN;
    }

    private static boolean awayFromBoundary(double value) {
        return Math.abs(value - Math.rint(value)) > MARGIN;
    }

    @Override
    public String toString() {
        return minX + "," + minY + "," + minZ + ":" + maxX + "," + maxY + "," + maxZ + " knownFaces=" + knownFaces;
    }
}