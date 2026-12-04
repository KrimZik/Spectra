package com.krimzik.spectra.api;

import net.minecraft.world.phys.Vec3;
import java.util.List;

record ReceptionCaptureBounds(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
    static ReceptionCaptureBounds of(List<Vec3> positions) {
        double minX = Double.POSITIVE_INFINITY, minY = minX, minZ = minX;
        double maxX = Double.NEGATIVE_INFINITY, maxY = maxX, maxZ = maxX;
        for (Vec3 position : positions) {
            minX = Math.min(minX, position.x); minY = Math.min(minY, position.y); minZ = Math.min(minZ, position.z);
            maxX = Math.max(maxX, position.x); maxY = Math.max(maxY, position.y); maxZ = Math.max(maxZ, position.z);
        }
        return new ReceptionCaptureBounds(minX, minY, minZ, maxX, maxY, maxZ);
    }

    boolean containsWithin(Vec3 receiver, double range) {
        if (!(range > 0.0 && range <= 1.0e154) || !(minX <= maxX && minY <= maxY && minZ <= maxZ)) return false;
        double dx = Math.nextUp(Math.max(Math.abs(receiver.x - minX), Math.abs(receiver.x - maxX)));
        double dy = Math.nextUp(Math.max(Math.abs(receiver.y - minY), Math.abs(receiver.y - maxY)));
        double dz = Math.nextUp(Math.max(Math.abs(receiver.z - minZ), Math.abs(receiver.z - maxZ)));
        double squared = Math.nextUp(Math.nextUp(Math.nextUp(dx * dx) + Math.nextUp(dy * dy)) + Math.nextUp(dz * dz));
        return squared < range * range;
    }
}