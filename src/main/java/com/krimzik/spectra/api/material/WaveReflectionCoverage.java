package com.krimzik.spectra.api.material;

import net.minecraft.world.phys.Vec3;

import java.util.List;
import java.util.IdentityHashMap;
import java.util.HashMap;
import java.util.function.Predicate;

final class WaveReflectionCoverage {
    private static final int MIN_PREFERRED_PADDING = 4;
    private static final int MAX_PADDING = 16;
    private static final long MAX_CELLS = 262144;

    private WaveReflectionCoverage() {}

    static WaveMaterialGeometryCache.Bounds select(List<FrequencySableReceptionSnapshot.BatchInput> inputs, int minBuildY, int maxBuildYExclusive, Predicate<WaveMaterialGeometryCache.Bounds> available) {
        var extents = new Extents();
        for (var input : inputs) {
            if (input.emitters().isEmpty()) continue;
            extents.include(input.receiver());
            for (Vec3 p : input.emitters()) extents.include(p);
        }
        return select(extents, minBuildY, maxBuildYExclusive, available);
    }

    static final class Session {
        private final IdentityHashMap<List<Vec3>, Extents> sources = new IdentityHashMap<>();
        private final HashMap<WaveMaterialGeometryCache.Bounds, Boolean> availability = new HashMap<>();
        private final int minBuildY, maxBuildYExclusive;
        private final Predicate<WaveMaterialGeometryCache.Bounds> available;

        Session(int minBuildY, int maxBuildYExclusive, Predicate<WaveMaterialGeometryCache.Bounds> available) {
            this.minBuildY = minBuildY;
            this.maxBuildYExclusive = maxBuildYExclusive;
            this.available = available;
        }

        WaveMaterialGeometryCache.Bounds select(FrequencySableReceptionSnapshot.BatchInput input) {
            if (input.emitters().isEmpty()) return null;
            Extents extents = new Extents(sources.computeIfAbsent(input.emitters(), positions -> {
                Extents bounds = new Extents();
                for (Vec3 p : positions) bounds.include(p);
                return bounds;
            }));
            extents.include(input.receiver());
            return WaveReflectionCoverage.select(extents, minBuildY, maxBuildYExclusive, bounds -> availability.computeIfAbsent(bounds, available::test));
        }
    }

    private static final class Extents {
        double minX = Double.POSITIVE_INFINITY, minY = minX, minZ = minX;
        double maxX = Double.NEGATIVE_INFINITY, maxY = maxX, maxZ = maxX;

        Extents() {}

        Extents(Extents other) {
            minX = other.minX; minY = other.minY; minZ = other.minZ;
            maxX = other.maxX; maxY = other.maxY; maxZ = other.maxZ;
        }

        void include(Vec3 p) {
            minX = Math.min(minX, p.x); minY = Math.min(minY, p.y); minZ = Math.min(minZ, p.z);
            maxX = Math.max(maxX, p.x); maxY = Math.max(maxY, p.y); maxZ = Math.max(maxZ, p.z);
        }
    }

    private static WaveMaterialGeometryCache.Bounds select(Extents extents, int minBuildY, int maxBuildYExclusive, Predicate<WaveMaterialGeometryCache.Bounds> available) {
        if (minBuildY >= maxBuildYExclusive) return null;
        double minX = extents.minX, minY = extents.minY, minZ = extents.minZ;
        double maxX = extents.maxX, maxY = extents.maxY, maxZ = extents.maxZ;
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