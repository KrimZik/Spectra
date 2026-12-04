package com.krimzik.spectra.math;

import java.util.Arrays;
import java.lang.ref.WeakReference;

final class ReflectionGeometryTrace {
    private static final int PATHS = 8;
    private static final int STRIDE = 14;
    private final WeakReference<WavePathSolver.PreparedSurfaces> surfaces;
    private final long[] states;
    private final int[] ranked;
    private short[] keys;
    private double[] paths;
    private final boolean proofOnly;
    private boolean finished;
    private boolean unresolved;
    private int count, rankCount;
    private long rejected, reused;

    ReflectionGeometryTrace(WavePathSolver.PreparedSurfaces surfaces) {
        this.surfaces = new WeakReference<>(surfaces);
        proofOnly = surfaces.planeCount() <= 16;
        states = proofOnly ? null : new long[(32 + 16 * 16 + 16 * 16 * 16) / 32];
        ranked = proofOnly ? null : new int[16];
    }

    private ReflectionGeometryTrace(ReflectionGeometryTrace source) {
        surfaces = source.surfaces;
        states = source.states;
        ranked = source.ranked;
        keys = source.keys;
        paths = source.paths;
        count = source.count;
        rankCount = source.rankCount;
        proofOnly = source.proofOnly;
        finished = source.finished;
        unresolved = source.unresolved;
    }

    boolean proofOnly() { return proofOnly; }

    void markUnresolved() { unresolved = true; }

    boolean provesEmpty() { return proofOnly && finished && !unresolved; }

    boolean skipTrace() { return proofOnly && finished && unresolved; }

    ReflectionGeometryTrace freeze() {
        finished = true;
        var geometry = surfaces.get();
        return provesEmpty() && geometry != null ? geometry.sharedEmptyTrace(this) : this;
    }

    boolean matches(WavePathSolver.PreparedSurfaces surfaces) { return this.surfaces.get() == surfaces; }

    ReflectionGeometryTrace reader() { return new ReflectionGeometryTrace(this); }

    static int second(int first, int second) { return 32 + first * 16 + second; }
    static int third(int first, int second, int third) { return 288 + first * 256 + second * 16 + third; }

    boolean rank(int[] indices, int size, boolean recording) {
        if (recording) {
            System.arraycopy(indices, 0, ranked, 0, size);
            rankCount = size;
            return true;
        }
        return rankCount == size && Arrays.equals(ranked, 0, size, indices, 0, size);
    }

    private int state(int key) { return (int) (states[key >>> 5] >>> ((key & 31) << 1)) & 3; }
    private void set(int key, long value) { states[key >>> 5] |= value << ((key & 31) << 1); }
    boolean rejected(int key) { return state(key) == 1; }
    boolean hasPath(int key) { return state(key) == 2; }
    void reject(int key) { set(key, 1L); }
    void countRejected() { rejected++; }
    void countRejected(int count) { rejected += count; }
    void rejectThird(int first, int second, int mask) {
        int key = third(first, second, 0);
        long bits = Integer.toUnsignedLong(Integer.expand(mask, 0x55555555));
        states[key >>> 5] |= bits << ((key & 31) << 1);
    }
    int rejectedThird(int first, int second) {
        int key = third(first, second, 0);
        int bits = (int) (states[key >>> 5] >>> ((key & 31) << 1));
        return Integer.compress(bits & ~(bits >>> 1), 0x55555555);
    }
    long rejectedCount() { return rejected; }
    long reusedCount() { return reused; }

    int pathIndex(int key) {
        if (!hasPath(key)) return -1;
        for (int i = 0; i < count; i++) if (keys[i] == key) return i;
        return -1;
    }

    void rememberPath(int key, int depth, double coefficient, double[][] points, double[] lengths) {
        if (count == PATHS || state(key) != 0) return;
        if (keys == null) {
            keys = new short[PATHS];
            paths = new double[PATHS * STRIDE];
        }
        int offset = count * STRIDE;
        keys[count++] = (short) key;
        paths[offset] = coefficient;
        for (int i = 0; i < depth; i++) System.arraycopy(points[i], 0, paths, offset + 1 + 3 * i, 3);
        System.arraycopy(lengths, 0, paths, offset + 10, depth + 1);
        set(key, 2L);
    }

    double restore(int index, int depth, double[][] points, double[] lengths) {
        int offset = index * STRIDE;
        for (int i = 0; i < depth; i++) System.arraycopy(paths, offset + 1 + 3 * i, points[i], 0, 3);
        System.arraycopy(paths, offset + 10, lengths, 0, depth + 1);
        reused++;
        return paths[offset];
    }
}