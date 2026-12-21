package com.krimzik.spectra.api.material;

import net.minecraft.world.phys.Vec3;

import java.util.List;

record StructureDirectRegion(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
    static StructureDirectRegion of(Vec3 receiver, List<Vec3> emitters) {
        double minX = receiver.x, minY = receiver.y, minZ = receiver.z, maxX = minX, maxY = minY, maxZ = minZ;
        for (var emitter : emitters) {
            minX = Math.min(minX, emitter.x); minY = Math.min(minY, emitter.y); minZ = Math.min(minZ, emitter.z);
            maxX = Math.max(maxX, emitter.x); maxY = Math.max(maxY, emitter.y); maxZ = Math.max(maxZ, emitter.z);
        }
        if (!(Double.isFinite(minX) && Double.isFinite(minY) && Double.isFinite(minZ) && Double.isFinite(maxX) && Double.isFinite(maxY) && Double.isFinite(maxZ))) throw new IllegalArgumentException("Invalid direct capture region");
        return new StructureDirectRegion(minX, minY, minZ, maxX, maxY, maxZ);
    }

    StructureDirectRegion include(Vec3 point) {
        if (!(Double.isFinite(point.x) && Double.isFinite(point.y) && Double.isFinite(point.z))) throw new IllegalArgumentException("Invalid direct capture position");
        return new StructureDirectRegion(Math.min(minX, point.x), Math.min(minY, point.y), Math.min(minZ, point.z), Math.max(maxX, point.x), Math.max(maxY, point.y), Math.max(maxZ, point.z));
    }

    WaveMaterialGeometryCache.Bounds geometryBounds() {
        if (minX <= Integer.MIN_VALUE || minY <= Integer.MIN_VALUE || minZ <= Integer.MIN_VALUE || maxX >= Integer.MAX_VALUE || maxY >= Integer.MAX_VALUE || maxZ >= Integer.MAX_VALUE) return null;
        int x = (int) Math.floor(minX), y = (int) Math.floor(minY), z = (int) Math.floor(minZ);
        int ex = (int) Math.floor(maxX), ey = (int) Math.floor(maxY), ez = (int) Math.floor(maxZ);
        if (x == Integer.MIN_VALUE || y == Integer.MIN_VALUE || z == Integer.MIN_VALUE) return null;
        long w = (long) ex - x + 1, h = (long) ey - y + 1, d = (long) ez - z + 1;
        long limit = WaveMaterialGeometryCache.MAX_COVERAGE_CELLS;
        if (w > limit || h > limit || d > limit || w * h > limit || w * h * d > limit) return null;
        return new WaveMaterialGeometryCache.Bounds(x, y, z, ex, ey, ez);
    }
}
