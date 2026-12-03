package com.krimzik.spectra.api.material;

import net.minecraft.world.phys.Vec3;

import java.util.List;
import java.util.function.Predicate;

final class WaveReflectionCoverage {
    private static final int MIN_PREFERRED_PADDING = 4;
    private static final int MAX_PADDING = 16;
    private static final long MAX_CELLS = 262144;

    private WaveReflectionCoverage() {}

    static WaveMaterialGeometryCache.Bounds select(List<FrequencySableReceptionSnapshot.BatchInput> inputs, int minBuildY, int maxBuildYExclusive, Predicate<WaveMaterialGeometryCache.Bounds> available) {
        if (minBuildY >= maxBuildYExclusive) return null;
        double minX = Double.POSITIVE_INFINITY, minY = minX, minZ = minX;
        double maxX = Double.NEGATIVE_INFINITY, maxY = maxX, maxZ = maxX;

        for (var input : inputs) {
            if (input.emitters().isEmpty()) continue;
            Vec3 receiver = input.receiver();
            minX = Math.min(minX, receiver.x); minY = Math.min(minY, receiver.y); minZ = Math.min(minZ, receiver.z);
            maxX = Math.max(maxX, receiver.x); maxY = Math.max(maxY, receiver.y); maxZ = Math.max(maxZ, receiver.z);
            for (Vec3 p : input.emitters()) {
                minX = Math.min(minX, p.x); minY = Math.min(minY, p.y); minZ = Math.min(minZ, p.z);
                maxX = Math.max(maxX, p.x); maxY = Math.max(maxY, p.y); maxZ = Math.max(maxZ, p.z);
            }
        }

        if (!(Double.isFinite(minX) && Double.isFinite(minY) && Double.isFinite(minZ) && Double.isFinite(maxX) && Double.isFinite(maxY) && Double.isFinite(maxZ))) return null;
        if (minY < minBuildY || maxY >= maxBuildYExclusive) return null;
        double span = Math.max(maxX - minX, Math.max(maxY - minY, maxZ - minZ));
        int padding = (int) Math.min(MAX_PADDING, Math.max(MIN_PREFERRED_PADDING, Math.ceil(span * 0.25)));

        for (;;) {
            double x0 = Math.floor(minX) - padding, y0 = Math.max(minBuildY, Math.floor(minY) - padding), z0 = Math.floor(minZ) - padding;
            double x1 = Math.floor(maxX) + padding, y1 = Math.min((double) maxBuildYExclusive - 1, Math.floor(maxY) + padding), z1 = Math.floor(maxZ) + padding;
            if (Math.min(x0, Math.min(y0, z0)) > Integer.MIN_VALUE && Math.max(x1, Math.max(y1, z1)) < Integer.MAX_VALUE && (x1 - x0 + 1) * (y1 - y0 + 1) * (z1 - z0 + 1) <= MAX_CELLS) {
                var bounds = new WaveMaterialGeometryCache.Bounds((int) x0, (int) y0, (int) z0, (int) x1, (int) y1, (int) z1);
                if (available.test(bounds)) return bounds;
            }

            if (padding == 0) return null;
            padding /= 2;
        }
    }
}