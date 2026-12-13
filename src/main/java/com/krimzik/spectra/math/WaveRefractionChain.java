package com.krimzik.spectra.math;

import org.jetbrains.annotations.ApiStatus;

import java.util.Arrays;
import java.util.Objects;

@ApiStatus.Internal
public final class WaveRefractionChain {
    private double[] fractions = new double[4];
    private double[] offsets = new double[4];
    private double[] speeds = new double[5];
    private int[] axes = new int[4];
    private WavePathGeometry.Point[] normals = new WavePathGeometry.Point[4];
    private double startX, startY, startZ, endX, endY, endZ;
    private double dx, dy, dz;
    private double endFraction;
    private int count;
    private WavePathGeometry.Point parallelNormal;
    private boolean valid;
    private boolean complete;
    private boolean parallel;
    private boolean active;
    private boolean cardinalSlab;
    private int slabAxis;

    public void begin(double startX, double startY, double startZ, double endX, double endY, double endZ, double referenceSpeed) {
        clear();
        this.startX = startX;
        this.startY = startY;
        this.startZ = startZ;
        this.endX = endX;
        this.endY = endY;
        this.endZ = endZ;
        dx = endX - startX;
        dy = endY - startY;
        dz = endZ - startZ;
        if (!(Double.isFinite(startX) && Double.isFinite(startY) && Double.isFinite(startZ) && Double.isFinite(dx) && Double.isFinite(dy) && Double.isFinite(dz) && Double.isFinite(referenceSpeed) && referenceSpeed > 0.0)) {
            throw new IllegalArgumentException("Invalid refraction path");
        }

        speeds[0] = referenceSpeed;
        valid = true;
        parallel = true;
        active = true;
    }

    public boolean setUniform(double startX, double startY, double startZ, double endX, double endY, double endZ, double referenceSpeed, double speed) {
        clear();
        dx = endX - startX;
        dy = endY - startY;
        dz = endZ - startZ;
        if (!(Double.isFinite(startX) && Double.isFinite(startY) && Double.isFinite(startZ) && Double.isFinite(dx) && Double.isFinite(dy) && Double.isFinite(dz) && Double.isFinite(referenceSpeed) && referenceSpeed > 0.0)) throw new IllegalArgumentException("Invalid refraction path");
        if (!(Double.isFinite(speed) && speed > 0.0)) return false;
        speeds[0] = speed;
        endFraction = 1.0;
        valid = complete = parallel = true;
        return true;
    }

    public boolean setCardinalSlab(double startX, double startY, double startZ, double endX, double endY, double endZ, int axis, double first, double second, double outerSpeed, double innerSpeed) {
        double dx = endX - startX, dy = endY - startY, dz = endZ - startZ;
        double direction = axis == 1 ? dx : axis == 2 ? dy : axis == 4 ? dz : 0.0;
        if (!(first > 0.0 && second > first && second < 1.0 && direction != 0.0 && Double.isFinite(dx) && Double.isFinite(dy) && Double.isFinite(dz) && outerSpeed > 0.0 && innerSpeed > 0.0 && Double.isFinite(outerSpeed) && Double.isFinite(innerSpeed) && outerSpeed != innerSpeed)) {
            clear();
            return false;
        }
        this.startX = startX;
        this.startY = startY;
        this.startZ = startZ;
        this.endX = endX;
        this.endY = endY;
        this.endZ = endZ;
        this.dx = dx;
        this.dy = dy;
        this.dz = dz;
        fractions[0] = first;
        fractions[1] = second;
        offsets[0] = first * direction;
        offsets[1] = second * direction;
        slabAxis = axis;
        parallelNormal = WaveInterfaceNormals.cardinal(axis);
        speeds[0] = speeds[2] = outerSpeed;
        speeds[1] = innerSpeed;
        count = 2;
        active = false;
        endFraction = 1.0;
        valid = complete = parallel = cardinalSlab = true;
        return true;
    }

    public boolean setCardinal(double startX, double startY, double startZ, double endX, double endY, double endZ, int axis, double[] boundaryFractions, double[] segmentSpeeds, int count) {
        if (count < 0 || count > boundaryFractions.length || count >= segmentSpeeds.length) {
            clear();
            throw new IllegalArgumentException("Invalid refraction path buffers");
        }

        if (count == 0) return setUniform(startX, startY, startZ, endX, endY, endZ, segmentSpeeds[0], segmentSpeeds[0]);
        begin(startX, startY, startZ, endX, endY, endZ, segmentSpeeds[0]);
        var normal = WaveInterfaceNormals.cardinal(axis);
        double direction = axis == 1 ? dx : axis == 2 ? dy : axis == 4 ? dz : 0.0;
        if (normal == null || direction == 0.0) {
            clear();
            return false;
        }
        if (count > fractions.length) {
            int capacity = Math.max(count, fractions.length << 1);
            fractions = Arrays.copyOf(fractions, capacity);
            offsets = Arrays.copyOf(offsets, capacity);
            axes = Arrays.copyOf(axes, capacity);
            normals = Arrays.copyOf(normals, capacity);
            speeds = Arrays.copyOf(speeds, capacity + 1);
        }
        double previous = 0.0;
        for (int i = 0; i < count; i++) {
            double fraction = boundaryFractions[i], speed = segmentSpeeds[i + 1];
            if (!(fraction > previous && fraction < 1.0 && speed > 0.0 && Double.isFinite(speed) && speed != speeds[i])) {
                clear();
                return false;
            }
            fractions[i] = fraction;
            offsets[i] = fraction * direction;
            axes[i] = axis;
            normals[i] = normal;
            speeds[i + 1] = speed;
            previous = fraction;
        }
        this.count = count;
        parallelNormal = normal;
        endFraction = 1.0;
        return finish();
    }

    public void accept(double speed, double from, double to, int enteredAxes) {
        accept(speed, from, to, enteredAxes, WaveInterfaceNormals.cardinal(enteredAxes));
    }

    public void accept(double speed, double from, double to, int enteredAxes, WavePathGeometry.Point normal) {
        if (!active || !valid) return;
        if (!(Double.isFinite(speed) && speed > 0.0 && from == endFraction && to >= from && to <= 1.0)) {
            valid = false;
            return;
        }

        if (from == to) return;
        if (from == 0.0) {
            speeds[0] = speed;
        } else if (speed != speeds[count]) {
            if (count == fractions.length) {
                int capacity = count << 1;
                fractions = Arrays.copyOf(fractions, capacity);
                offsets = Arrays.copyOf(offsets, capacity);
                axes = Arrays.copyOf(axes, capacity);
                normals = Arrays.copyOf(normals, capacity);
                speeds = Arrays.copyOf(speeds, capacity + 1);
            }

            double direction;
            if (normal == null) direction = 0.0;
            else if (normal == WaveInterfaceNormals.cardinal(1)) direction = dx;
            else if (normal == WaveInterfaceNormals.cardinal(2)) direction = dy;
            else if (normal == WaveInterfaceNormals.cardinal(4)) direction = dz;
            else {
                double squared = Math.fma(normal.x(), normal.x(), Math.fma(normal.y(), normal.y(), normal.z() * normal.z()));
                if (Math.abs(squared - 1.0) > 1.0e-12) normal = null;
                direction = normal == null ? 0.0 : Math.fma(dx, normal.x(), Math.fma(dy, normal.y(), dz * normal.z()));
            }
            if (direction == 0.0 || (count != 0 && !WaveInterfaceNormals.parallel(parallelNormal, normal))) parallel = false;
            if (count == 0) parallelNormal = normal;
            fractions[count] = from;
            offsets[count] = from * direction;
            if (count != 0 && parallel && normal != parallelNormal) offsets[count] = from * Math.fma(dx, parallelNormal.x(), Math.fma(dy, parallelNormal.y(), dz * parallelNormal.z()));
            axes[count] = enteredAxes;
            normals[count] = normal;
            speeds[++count] = speed;
        }

        endFraction = to;
    }

    public boolean finishUniform(double speed) {
        if (!active || !valid || count != 0 || !(Double.isFinite(speed) && speed > 0.0)) return false;
        speeds[0] = speed;
        endFraction = 1.0;
        return finish();
    }

    public boolean finish() {
        if (!active) return false;
        active = false;
        complete = valid && (endFraction == 1.0 || (endFraction == 0.0 && dx == 0.0 && dy == 0.0 && dz == 0.0));
        return complete;
    }

    public void clear() {
        count = 0;
        cardinalSlab = false;
        parallelNormal = null;
        endFraction = 0.0;
        valid = false;
        complete = false;
        parallel = false;
        active = false;
    }

    public boolean complete() { return complete; }
    public boolean parallel() { return complete && parallel; }
    public boolean requiresRefraction() { return complete && count > 0; }
    public int boundaryCount() { return complete ? count : 0; }
    public double fraction(int index) { return fractions[Objects.checkIndex(index, boundaryCount())]; }
    public int enteredAxes(int index) {
        Objects.checkIndex(index, boundaryCount());
        return cardinalSlab ? slabAxis : axes[index];
    }

    public WavePathGeometry.Point normal(int index) {
        Objects.checkIndex(index, boundaryCount());
        return cardinalSlab ? parallelNormal : normals[index];
    }

    public double cardinalDirection(int axis) {
        return axis == 1 ? dx : axis == 2 ? dy : axis == 4 ? dz : 0.0;
    }

    public double cardinalPlane(int index) {
        int axis = enteredAxes(index);
        double start = axis == 1 ? startX : axis == 2 ? startY : startZ;
        return Math.fma(cardinalDirection(axis), fractions[index], start);
    }

    public double speed(int segment) {
        if (!complete) throw new IllegalStateException("Incomplete refraction path");
        return speeds[Objects.checkIndex(segment, count + 1)];
    }

    public boolean solveParallelInto(WaveParallelPathSolver solver, WaveParallelPathSolver.Path path) {
        if (!parallel()) {
            path.clear();
            return false;
        }

        if (count == 0) return WaveParallelPathSolver.uniformInto(dx, dy, dz, speeds[0], path);
        if (cardinalSlab) return solver.solveCardinalSlabInto(startX, startY, startZ, endX, endY, endZ, slabAxis, offsets[0], offsets[1], speeds[0], speeds[1], path);
        return solver.solveValidatedInto(startX, startY, startZ, endX, endY, endZ, parallelNormal, offsets, speeds, count, path);
    }

    public boolean solveInto(WaveParallelPathSolver parallelSolver, WaveMixedPathSolver mixedSolver, WaveParallelPathSolver.Path path) {
        if (parallel()) return solveParallelInto(parallelSolver, path);
        path.clear();
        if (!complete) return false;
        mixedSolver.begin(count);
        for (int i = 0; i < count; i++) {
            WavePathGeometry.Point normal = normals[i];
            if (normal == null) return false;
            double fraction = fractions[i];
            mixedSolver.setInterface(i, Math.fma(dx, fraction, startX), Math.fma(dy, fraction, startY), Math.fma(dz, fraction, startZ), normal.x(), normal.y(), normal.z(), false);
            mixedSolver.setSpeed(i, speeds[i]);
        }
        mixedSolver.setSpeed(count, speeds[count]);
        return mixedSolver.solveInto(startX, startY, startZ, endX, endY, endZ, path);
    }
}
