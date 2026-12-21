package com.krimzik.spectra.api.material;

import com.krimzik.spectra.api.motion.StructureCoordinateFrame;
import com.krimzik.spectra.math.WaveInterfaceNormals;
import com.krimzik.spectra.math.WavePathGeometry.Point;
import dev.ryanhcode.sable.companion.math.Pose3d;
import org.joml.Matrix3d;
import org.joml.Vector3d;

import java.util.Objects;

final class StructureWaveFrame {
    private final WaveMaterialGeometry.ShipFrame frame;
    private final Point[] normals;

    StructureWaveFrame(Object owner, StructureCoordinateFrame coordinates) {
        frame = new WaveMaterialGeometry.ShipFrame(Objects.requireNonNull(owner), pose(coordinates));
        normals = new Point[3];
        var scratch = new Vector3d();
        for (int i = 0; i < normals.length; i++) normals[i] = Objects.requireNonNull(WaveMaterialGeometry.transformedNormal(frame.pose(), WaveInterfaceNormals.cardinal(1 << i), scratch));
    }

    boolean collect(CapturedMaterialTraversal traversal, StructureMaterialCoverage coverage, double ax, double ay, double az, double bx, double by, double bz) {
        return traversal.collectClippedStructure(coverage, frame.pose(), ax, ay, az, bx, by, bz, frame, normals);
    }

    static Pose3d pose(StructureCoordinateFrame frame) {
        var a = frame.alongX(); var b = frame.alongY(); var c = frame.alongZ();
        double sx = length(a), sy = length(b), sz = length(c);
        var x = unit(a, sx); var y = unit(b, sy); var z = unit(c, sz);
        double determinant = x.x() * (y.y() * z.z() - y.z() * z.y()) + x.y() * (y.z() * z.x() - y.x() * z.z()) + x.z() * (y.x() * z.y() - y.y() * z.x());
        if (!(Math.abs(dot(x, y)) <= 1.0e-12 && Math.abs(dot(x, z)) <= 1.0e-12 && Math.abs(dot(y, z)) <= 1.0e-12 && Math.abs(determinant - 1.0) <= 1.0e-12)) throw new IllegalArgumentException("Wave geometry requires a proper orthogonal scaled frame");
        var pose = new Pose3d();
        var local = frame.localOrigin(); var world = frame.parentOrigin();
        pose.rotationPoint().set(local.x(), local.y(), local.z());
        pose.position().set(world.x(), world.y(), world.z());
        pose.scale().set(scale(sx), scale(sy), scale(sz));
        pose.orientation().setFromNormalized(new Matrix3d(x.x(), x.y(), x.z(), y.x(), y.y(), y.z(), z.x(), z.y(), z.z())).normalize();
        return pose;
    }

    private static double length(Point p) { return Math.hypot(Math.hypot(p.x(), p.y()), p.z()); }
    private static double dot(Point a, Point b) { return Math.fma(a.x(), b.x(), Math.fma(a.y(), b.y(), a.z() * b.z())); }
    private static double scale(double v) { return Math.abs(v - 1.0) <= 8.0 * Math.ulp(1.0) ? 1.0 : v; }

    private static Point unit(Point p, double length) {
        if (!(length > 0.0 && Double.isFinite(length))) throw new IllegalArgumentException("Invalid structure scale");
        return new Point(p.x() / length, p.y() / length, p.z() / length);
    }
}