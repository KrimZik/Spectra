package com.krimzik.spectra.api.material;

import com.krimzik.spectra.math.WavePathGeometry;
import com.krimzik.spectra.api.motion.StructureCoordinateFrame;
import com.krimzik.spectra.propagation.geometry.SegmentAabbClip;
import dev.ryanhcode.sable.companion.math.Pose3d;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3d;

final class CapturedMaterialTraversal implements FrequencyMaterialAttenuation.MaterialSegmentConsumer {
    private static final ThreadLocal<CapturedMaterialTraversal> WORKSPACES = ThreadLocal.withInitial(CapturedMaterialTraversal::new);

    final MaterialPathOverlay overlay = new MaterialPathOverlay();
    private final SegmentAabbClip.Interval interval = new SegmentAabbClip.Interval();
    private WavePathGeometry.Point[] normals;
    private WaveMaterialGeometry.ShipFrame owner;
    private double enter, span;
    private double localX, localY, localZ, localDx, localDy, localDz;
    private int previous;
    private Vector3d localScratch;
    private boolean busy, oriented, strict;

    static CapturedMaterialTraversal acquire(boolean oriented) {
        var workspace = WORKSPACES.get();
        if (workspace.busy) workspace = new CapturedMaterialTraversal();
        workspace.busy = true;
        workspace.oriented = oriented;
        workspace.strict = false;
        if (oriented) workspace.overlay.resetWithNormals();
        else workspace.overlay.reset();
        return workspace;
    }

    void requireCompleteCoverage() { strict = true; }

    void release() {
        if (oriented) {
            owner = null;
            normals = null;
            overlay.reset();
        }
        busy = false;
    }

    boolean collectWorld(FrequencyMaterialWorldSnapshot snapshot, Vec3 start, Vec3 end) {
        return collectWorld(snapshot, start.x, start.y, start.z, end.x, end.y, end.z);
    }

    boolean collectWorld(FrequencyMaterialWorldSnapshot snapshot, double startX, double startY, double startZ, double endX, double endY, double endZ) {
        return strict ? FrequencyMaterialAttenuation.collectValidatedSnapshotMaterials(snapshot, startX, startY, startZ, endX, endY, endZ, overlay) : FrequencyMaterialAttenuation.collectSnapshotMaterials(snapshot, startX, startY, startZ, endX, endY, endZ, false, overlay);
    }

    boolean collectShip(FrequencyMaterialWorldSnapshot snapshot, Vec3 start, Vec3 end, double enter, double exit) {
        return collectShip(snapshot, start.x, start.y, start.z, end.x, end.y, end.z, enter, exit, null, null);
    }

    boolean collectOrientedShip(FrequencyMaterialWorldSnapshot snapshot, Vec3 start, Vec3 end, double enter, double exit, WaveMaterialGeometry.ShipFrame owner, WavePathGeometry.Point[] normals) {
        return collectShip(snapshot, start.x, start.y, start.z, end.x, end.y, end.z, enter, exit, owner, normals);
    }

    private boolean collectShip(FrequencyMaterialWorldSnapshot snapshot, double startX, double startY, double startZ, double endX, double endY, double endZ, double enter, double exit, WaveMaterialGeometry.ShipFrame owner, WavePathGeometry.Point[] normals) {
        this.enter = enter;
        this.span = exit - enter;
        this.owner = owner;
        this.normals = normals;
        if (normals != null) {
            localX = startX;
            localY = startY;
            localZ = startZ;
            localDx = endX - startX;
            localDy = endY - startY;
            localDz = endZ - startZ;
        }
        previous = -1;
        boolean complete = strict ? FrequencyMaterialAttenuation.collectValidatedSnapshotMaterials(snapshot, startX, startY, startZ, endX, endY, endZ, this) : FrequencyMaterialAttenuation.collectSnapshotMaterials(snapshot, startX, startY, startZ, endX, endY, endZ, true, this);
        if (complete && normals != null && owner != null && previous >= 0 && exit < 1.0) {
            int axis = uniqueBoundaryAxis(1.0);
            WavePathGeometry.Point normal = localNormal(axis);
            int signed = signedBoundaryAxis(axis, 1.0, normal);
            if (signed != 0) overlay.closeOrientedShip(previous, Math.fma(1.0, span, enter), normal, signed, Math.rint(localCoordinate(axis, 1.0)));
        }
        return complete;
    }

    boolean collectClippedShip(FrequencyMaterialWorldSnapshot snapshot, Pose3d pose, WaveMaterialGeometryCache.Bounds box, Vec3 start, Vec3 end) {
        Vec3 a = pose.transformPositionInverse(start), b = pose.transformPositionInverse(end);
        return collectLocalClippedShip(snapshot, box, a.x, a.y, a.z, b.x, b.y, b.z, null, null);
    }

    boolean collectClippedShip(FrequencyMaterialWorldSnapshot snapshot, Pose3d pose, WaveMaterialGeometryCache.Bounds box, double startX, double startY, double startZ, double endX, double endY, double endZ, WaveMaterialGeometry.ShipFrame frame, WavePathGeometry.Point[] normals) {
        if (localScratch == null) localScratch = new Vector3d();
        localScratch.set(startX, startY, startZ);
        pose.transformPositionInverse(localScratch);
        double ax = localScratch.x, ay = localScratch.y, az = localScratch.z;
        localScratch.set(endX, endY, endZ);
        pose.transformPositionInverse(localScratch);
        return collectLocalClippedShip(snapshot, box, ax, ay, az, localScratch.x, localScratch.y, localScratch.z, frame, normals);
    }

    private boolean collectLocalClippedShip(FrequencyMaterialWorldSnapshot snapshot, WaveMaterialGeometryCache.Bounds box, double startX, double startY, double startZ, double endX, double endY, double endZ, WaveMaterialGeometry.ShipFrame frame, WavePathGeometry.Point[] normals) {
        double maxX = (double) box.maxX() + 1.0, maxY = (double) box.maxY() + 1.0, maxZ = (double) box.maxZ() + 1.0;
        if (startX == endX && startX == maxX || startY == endY && startY == maxY || startZ == endZ && startZ == maxZ) return true;
        if (!SegmentAabbClip.clip(startX, startY, startZ, endX, endY, endZ, box.minX(), box.minY(), box.minZ(), maxX, maxY, maxZ, interval)) return true;
        double enter = interval.enter(), exit = interval.exit();
        if (!(exit > enter)) return true;
        double dx = endX - startX, dy = endY - startY, dz = endZ - startZ;
        double ax = Math.fma(dx, enter, startX), ay = Math.fma(dy, enter, startY), az = Math.fma(dz, enter, startZ);
        double bx = Math.fma(dx, exit, startX), by = Math.fma(dy, exit, startY), bz = Math.fma(dz, exit, startZ);
        if (strict) {
            ax = snap(ax); ay = snap(ay); az = snap(az);
            bx = snap(bx); by = snap(by); bz = snap(bz);
        }
        return collectShip(snapshot, ax, ay, az, bx, by, bz, enter, exit, frame, normals);
    }

    boolean collectClippedStructure(StructureMaterialCoverage coverage, StructureCoordinateFrame frame, WavePathGeometry.Point start, WavePathGeometry.Point end) {
        if (oriented) throw new IllegalStateException("Structure frame normals are not integrated into the oriented overlay");
        var snapshot = coverage.snapshot();
        var bounds = coverage.bounds();
        if (!snapshot.currentRules()) return false;
        var a = frame.toLocal(start);
        var b = frame.toLocal(end);
        double ax = a.x(), ay = a.y(), az = a.z(), bx = b.x(), by = b.y(), bz = b.z();
        if (!(Double.isFinite(ax) && Double.isFinite(ay) && Double.isFinite(az) && Double.isFinite(bx) && Double.isFinite(by) && Double.isFinite(bz))) return false;
        if (ax == bx && ay == by && az == bz) return true;
        double maxX = (double) bounds.maxX() + 1.0, maxY = (double) bounds.maxY() + 1.0, maxZ = (double) bounds.maxZ() + 1.0;
        if (ax == bx && ax == maxX || ay == by && ay == maxY || az == bz && az == maxZ) return true;
        if (!SegmentAabbClip.clip(ax, ay, az, bx, by, bz, bounds.minX(), bounds.minY(), bounds.minZ(), maxX, maxY, maxZ, interval)) return true;
        enter = interval.enter();
        span = interval.length();
        owner = null;
        normals = null;
        double dx = bx - ax, dy = by - ay, dz = bz - az;
        double sx = snap(Math.fma(dx, enter, ax)), sy = snap(Math.fma(dy, enter, ay)), sz = snap(Math.fma(dz, enter, az));
        double ex = snap(Math.fma(dx, interval.exit(), ax)), ey = snap(Math.fma(dy, interval.exit(), ay)), ez = snap(Math.fma(dz, interval.exit(), az));
        return StructureMaterialTraversal.collectLocal(snapshot, sx, sy, sz, ex, ey, ez, this);
    }

    boolean collectClippedStructure(StructureMaterialCoverage coverage, Pose3d pose, double startX, double startY, double startZ, double endX, double endY, double endZ, WaveMaterialGeometry.ShipFrame frame, WavePathGeometry.Point[] normals) {
        if (oriented != (frame != null) || (frame == null) != (normals == null)) throw new IllegalStateException("Structure traversal boundary ownership does not match overlay");
        if (localScratch == null) localScratch = new Vector3d();
        localScratch.set(startX, startY, startZ);
        pose.transformPositionInverse(localScratch);
        double ax = localScratch.x, ay = localScratch.y, az = localScratch.z;
        localScratch.set(endX, endY, endZ);
        pose.transformPositionInverse(localScratch);
        return collectLocalClippedStructure(coverage, ax, ay, az, localScratch.x, localScratch.y, localScratch.z, frame, normals);
    }

    private boolean collectLocalClippedStructure(StructureMaterialCoverage coverage, double ax, double ay, double az, double bx, double by, double bz, WaveMaterialGeometry.ShipFrame frame, WavePathGeometry.Point[] normals) {
        var snapshot = coverage.snapshot();
        var bounds = coverage.bounds();
        if (!snapshot.currentRules()) return false;
        if (!(Double.isFinite(ax) && Double.isFinite(ay) && Double.isFinite(az) && Double.isFinite(bx) && Double.isFinite(by) && Double.isFinite(bz))) return false;
        if (ax == bx && ay == by && az == bz) return true;
        double maxX = (double) bounds.maxX() + 1.0, maxY = (double) bounds.maxY() + 1.0, maxZ = (double) bounds.maxZ() + 1.0;
        if (ax == bx && ax == maxX || ay == by && ay == maxY || az == bz && az == maxZ) return true;
        if (!SegmentAabbClip.clip(ax, ay, az, bx, by, bz, bounds.minX(), bounds.minY(), bounds.minZ(), maxX, maxY, maxZ, interval)) return true;
        enter = interval.enter();
        double exit = interval.exit();
        span = exit - enter;
        if (!(span > 0.0)) return true;
        owner = frame;
        this.normals = normals;
        double dx = bx - ax, dy = by - ay, dz = bz - az;
        double sx = snap(Math.fma(dx, enter, ax)), sy = snap(Math.fma(dy, enter, ay)), sz = snap(Math.fma(dz, enter, az));
        double ex = snap(Math.fma(dx, exit, ax)), ey = snap(Math.fma(dy, exit, ay)), ez = snap(Math.fma(dz, exit, az));
        if (normals != null) {
            localX = sx; localY = sy; localZ = sz;
            localDx = ex - sx; localDy = ey - sy; localDz = ez - sz;
        }
        previous = -1;
        boolean complete = StructureMaterialTraversal.collectLocal(snapshot, sx, sy, sz, ex, ey, ez, this);
        if (complete && normals != null && owner != null && previous >= 0 && exit < 1.0) {
            int axis = uniqueBoundaryAxis(1.0);
            WavePathGeometry.Point normal = localNormal(axis);
            int signed = signedBoundaryAxis(axis, 1.0, normal);
            if (signed != 0) overlay.closeOrientedShip(previous, Math.fma(1.0, span, enter), normal, signed, Math.rint(localCoordinate(axis, 1.0)));
        }
        return complete;
    }

    static double snap(double coordinate) {
        double plane = Math.rint(coordinate);
        return Math.abs(coordinate - plane) <= 8.0 * Math.ulp(Math.max(1.0, Math.abs(plane))) ? plane : coordinate;
    }

    @Override
    public void accept(ResourceLocation material, double from, double to, int axes) {
        throw new IllegalStateException("Missing exact material attenuation");
    }

    @Override
    public void acceptWithLoss(ResourceLocation material, double from, double to, int axes, double loss) {
        double start = Math.fma(from, span, enter), end = Math.fma(to, span, enter);
        if (normals == null) {
            overlay.addSnapshotShip(material, start, end, loss);
        } else {
            int axis = from == 0.0 ? enter > 0.0 && owner != null ? uniqueBoundaryAxis(0.0) : 0 : axes;
            WavePathGeometry.Point normal = localNormal(axis);
            int signed = signedBoundaryAxis(axis, from, normal);
            double plane = signed == 0 ? Double.NaN : Math.rint(localCoordinate(axis, from));
            overlay.closeOrientedShip(previous, start, normal, signed, plane);
            previous = overlay.addOrientedShip(material, start, end, loss, owner, normal, signed, plane);
        }
    }

    private WavePathGeometry.Point localNormal(int axis) {
        return axis == 1 ? normals[0] : axis == 2 ? normals[1] : axis == 4 ? normals[2] : null;
    }

    private double localCoordinate(int axis, double fraction) {
        return axis == 1 ? Math.fma(localDx, fraction, localX) : axis == 2 ? Math.fma(localDy, fraction, localY) : Math.fma(localDz, fraction, localZ);
    }

    private int signedBoundaryAxis(int axis, double fraction, WavePathGeometry.Point normal) {
        if (normal == null) return 0;
        double direction = axis == 1 ? localDx : axis == 2 ? localDy : localDz;
        double coordinate = localCoordinate(axis, fraction), plane = Math.rint(coordinate);
        return direction != 0.0 && Double.isFinite(coordinate) && Math.abs(coordinate - plane) <= Math.max(1.0e-9, 8.0 * Math.ulp(plane)) ? direction > 0.0 ? axis : -axis : 0;
    }

    private int uniqueBoundaryAxis(double fraction) {
        int axes = 0;
        if (signedBoundaryAxis(1, fraction, normals[0]) != 0) axes |= 1;
        if (signedBoundaryAxis(2, fraction, normals[1]) != 0) axes |= 2;
        if (signedBoundaryAxis(4, fraction, normals[2]) != 0) axes |= 4;
        return axes == 1 || axes == 2 || axes == 4 ? axes : 0;
    }
}