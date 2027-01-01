package com.krimzik.spectra.api.motion;

import com.krimzik.spectra.math.WavePathGeometry.Point;

public final class StructureCoordinateFrame {
    private final Point localOrigin, parentOrigin, alongX, alongY, alongZ;
    private final Point inverseX, inverseY, inverseZ;

    public StructureCoordinateFrame(Point localOrigin, Point parentOrigin, Point alongX, Point alongY, Point alongZ) {
        this.localOrigin = localOrigin;
        this.parentOrigin = parentOrigin;
        this.alongX = alongX;
        this.alongY = alongY;
        this.alongZ = alongZ;
        Point x = cross(alongY, alongZ);
        double determinant = dot(alongX, x);
        if (!Double.isFinite(determinant) || determinant == 0.0) throw new IllegalArgumentException("Singular structure frame");

        inverseX = scale(x, 1.0 / determinant);
        inverseY = scale(cross(alongZ, alongX), 1.0 / determinant);
        inverseZ = scale(cross(alongX, alongY), 1.0 / determinant);
    }

    public Point localOrigin() { return localOrigin; }
    public Point parentOrigin() { return parentOrigin; }
    public Point alongX() { return alongX; }
    public Point alongY() { return alongY; }
    public Point alongZ() { return alongZ; }

    public Point toParent(Point local) {
        double x = local.x() - localOrigin.x(), y = local.y() - localOrigin.y(), z = local.z() - localOrigin.z();
        return new Point(component(x, y, z, alongX.x(), alongY.x(), alongZ.x(), parentOrigin.x()), component(x, y, z, alongX.y(), alongY.y(), alongZ.y(), parentOrigin.y()), component(x, y, z, alongX.z(), alongY.z(), alongZ.z(), parentOrigin.z()));
    }

    public Point toLocal(Point parent) {
        double x = parent.x() - parentOrigin.x(), y = parent.y() - parentOrigin.y(), z = parent.z() - parentOrigin.z();
        return new Point(component(x, y, z, inverseX.x(), inverseX.y(), inverseX.z(), localOrigin.x()), component(x, y, z, inverseY.x(), inverseY.y(), inverseY.z(), localOrigin.y()), component(x, y, z, inverseZ.x(), inverseZ.y(), inverseZ.z(), localOrigin.z()));
    }

    public Point directionToParent(Point direction) {
        return new Point(component(direction.x(), direction.y(), direction.z(), alongX.x(), alongY.x(), alongZ.x(), 0.0), component(direction.x(), direction.y(), direction.z(), alongX.y(), alongY.y(), alongZ.y(), 0.0), component(direction.x(), direction.y(), direction.z(), alongX.z(), alongY.z(), alongZ.z(), 0.0));
    }

    public Point normalToParent(Point normal) {
        Point transformed = new Point(component(normal.x(), normal.y(), normal.z(), inverseX.x(), inverseY.x(), inverseZ.x(), 0.0), component(normal.x(), normal.y(), normal.z(), inverseX.y(), inverseY.y(), inverseZ.y(), 0.0), component(normal.x(), normal.y(), normal.z(), inverseX.z(), inverseY.z(), inverseZ.z(), 0.0));
        double length = Math.hypot(Math.hypot(transformed.x(), transformed.y()), transformed.z());
        if (!(length > 0.0) || !Double.isFinite(length)) throw new IllegalArgumentException("Invalid normal");
        return scale(transformed, 1.0 / length);
    }

    public StructureCoordinateFrame unitRotation() {
        Point x = unitAxis(alongX), y = unitAxis(alongY), z = unitAxis(alongZ);
        if (x == alongX && y == alongY && z == alongZ) return this;
        return new StructureCoordinateFrame(localOrigin, parentOrigin, x, y, z);
    }

    private static Point unitAxis(Point axis) {
        double length = Math.hypot(Math.hypot(axis.x(), axis.y()), axis.z());
        if (!(Math.abs(length - 1.0) <= 1.0e-3)) throw new IllegalArgumentException("Invalid rigid structure rotation");
        return Math.abs(length - 1.0) <= 8.0 * Math.ulp(1.0) ? axis : scale(axis, 1.0 / length);
    }

    public StructureCoordinateFrame compose(StructureCoordinateFrame child) {
        return new StructureCoordinateFrame(child.localOrigin, toParent(child.parentOrigin), directionToParent(child.alongX), directionToParent(child.alongY), directionToParent(child.alongZ));
    }

    public StructureMotionField averageMotionFrom(StructureCoordinateFrame previous, double elapsedSeconds) {
        if (!(elapsedSeconds > 0.0) || !Double.isFinite(elapsedSeconds)) throw new IllegalArgumentException("Invalid elapsed time");
        if (!localOrigin.equals(previous.localOrigin)) throw new IllegalArgumentException("Motion frames must share a local origin");
        double inverseTime = 1.0 / elapsedSeconds;
        return new StructureMotionField(localOrigin, differenceScaled(parentOrigin, previous.parentOrigin, inverseTime), differenceScaled(alongX, previous.alongX, inverseTime), differenceScaled(alongY, previous.alongY, inverseTime), differenceScaled(alongZ, previous.alongZ, inverseTime));
    }

    private static double component(double x, double y, double z, double alongX, double alongY, double alongZ, double origin) {
        return Math.fma(x, alongX, Math.fma(y, alongY, Math.fma(z, alongZ, origin)));
    }

    private static double dot(Point a, Point b) {
        return Math.fma(a.x(), b.x(), Math.fma(a.y(), b.y(), a.z() * b.z()));
    }

    private static Point cross(Point a, Point b) {
        return new Point(a.y() * b.z() - a.z() * b.y(), a.z() * b.x() - a.x() * b.z(), a.x() * b.y() - a.y() * b.x());
    }

    private static Point scale(Point p, double scale) {
        return new Point(p.x() * scale, p.y() * scale, p.z() * scale);
    }

    private static Point differenceScaled(Point current, Point previous, double scale) {
        return new Point((current.x() - previous.x()) * scale, (current.y() - previous.y()) * scale, (current.z() - previous.z()) * scale);
    }
}