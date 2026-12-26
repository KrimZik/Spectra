package com.krimzik.spectra.api.material;

import net.minecraft.world.phys.Vec3;

import java.util.List;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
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

    record Region(WaveMaterialGeometryCache.Bounds bounds, List<Vec3> sources) {}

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

        List<Region> split(FrequencySableReceptionSnapshot.BatchInput input, Predicate<WaveMaterialGeometryCache.Bounds> capturable) {
            if (input.emitters().size() < 2) return List.of();
            var extents = sources.computeIfAbsent(input.emitters(), positions -> {
                var bounds = new Extents();
                for (Vec3 p : positions) bounds.include(p);
                return bounds;
            });
            if (!possibleCommonCoverage(input.receiver(), extents)) return List.of(new Region(null, input.emitters()));
            var positions = new ArrayList<>(new LinkedHashSet<>(input.emitters()));
            if (positions.size() < 2) return List.of();
            var result = new ArrayList<Region>();
            partition(input.receiver(), positions, capturable, result, true);
            return result;
        }

        private void partition(Vec3 receiver, List<Vec3> positions, Predicate<WaveMaterialGeometryCache.Bounds> capturable, List<Region> result, boolean forceSplit) {
            var extents = new Extents();
            for (Vec3 p : positions) extents.include(p);
            if (!forceSplit) {
                var combined = new Extents(extents);
                combined.include(receiver);
                var bounds = WaveReflectionCoverage.select(combined, minBuildY, maxBuildYExclusive, b -> availability.computeIfAbsent(b, available::test));
                if (bounds != null && (positions.size() == 1 || preferredPadding(bounds, combined)) && capturable.test(bounds) || positions.size() == 1) {
                    result.add(new Region(bounds, List.copyOf(positions)));
                    return;
                }
            }

            if (!possibleCommonCoverage(receiver, extents)) {
                result.add(new Region(null, List.copyOf(positions)));
                return;
            }

            double dx = extents.maxX - extents.minX, dy = extents.maxY - extents.minY, dz = extents.maxZ - extents.minZ;
            Comparator<Vec3> order = dx >= dy && dx >= dz ? Comparator.comparingDouble(p -> p.x) : dy >= dz ? Comparator.comparingDouble(p -> p.y) : Comparator.comparingDouble(p -> p.z);
            positions.sort(order);
            int mid = positions.size() >>> 1;
            partition(receiver, positions.subList(0, mid), capturable, result, false);
            partition(receiver, positions.subList(mid, positions.size()), capturable, result, false);
        }

        private boolean preferredPadding(WaveMaterialGeometryCache.Bounds bounds, Extents extents) {
            return bounds.minX() <= Math.floor(extents.minX) - MIN_PREFERRED_PADDING && bounds.maxX() >= Math.floor(extents.maxX) + MIN_PREFERRED_PADDING
                    && bounds.minZ() <= Math.floor(extents.minZ) - MIN_PREFERRED_PADDING && bounds.maxZ() >= Math.floor(extents.maxZ) + MIN_PREFERRED_PADDING
                    && bounds.minY() <= Math.max(minBuildY, Math.floor(extents.minY) - MIN_PREFERRED_PADDING) && bounds.maxY() >= Math.min(maxBuildYExclusive - 1, Math.floor(extents.maxY) + MIN_PREFERRED_PADDING);
        }

        private boolean possibleCommonCoverage(Vec3 receiver, Extents extents) {
            double x0 = Math.floor(Math.min(receiver.x, extents.maxX)), y0 = Math.floor(Math.min(receiver.y, extents.maxY)), z0 = Math.floor(Math.min(receiver.z, extents.maxZ));
            double x1 = Math.floor(Math.max(receiver.x, extents.minX)), y1 = Math.floor(Math.max(receiver.y, extents.minY)), z1 = Math.floor(Math.max(receiver.z, extents.minZ));
            if (!(Double.isFinite(x0) && Double.isFinite(y0) && Double.isFinite(z0) && Double.isFinite(x1) && Double.isFinite(y1) && Double.isFinite(z1))) return true;
            if (y0 < minBuildY || y1 >= maxBuildYExclusive || Math.min(x0, Math.min(y0, z0)) <= Integer.MIN_VALUE || Math.max(x1, Math.max(y1, z1)) >= Integer.MAX_VALUE || (x1 - x0 + 1) * (y1 - y0 + 1) * (z1 - z0 + 1) > MAX_CELLS) return false;
            var bounds = new WaveMaterialGeometryCache.Bounds((int) x0, (int) y0, (int) z0, (int) x1, (int) y1, (int) z1);
            return availability.computeIfAbsent(bounds, available::test);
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