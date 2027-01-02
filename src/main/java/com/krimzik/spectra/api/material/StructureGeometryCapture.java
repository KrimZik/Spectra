package com.krimzik.spectra.api.material;

import com.krimzik.spectra.api.FrequencySimulationTime;
import com.krimzik.spectra.api.material.WaveReceptionReflection.Capture;
import com.krimzik.spectra.api.material.WaveMaterialGeometryCache.Bounds;
import com.krimzik.spectra.api.material.WaveReceptionReflection.Ship;
import net.minecraft.server.level.ServerLevel;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;

final class StructureGeometryCapture {
    private static final long MAX_CELLS = 262144;

    private StructureGeometryCapture() {}

    static long reserve(long remaining, Bounds bounds) {
        if (bounds == null) return -1L;
        long width = (long) bounds.maxX() - bounds.minX() + 3L;
        long height = (long) bounds.maxY() - bounds.minY() + 3L;
        long depth = (long) bounds.maxZ() - bounds.minZ() + 3L;
        return remaining - width * height * depth;
    }

    static Capture capture(StructureGeometryProvider.Registration registration, ServerLevel level, WaveMaterialGeometryCache cache, Bounds bounds, MinecraftWaveMediumResolver resolver, boolean motion, FrequencyMaterialWorldSnapshot shared, StructureWaveScope.Snapshot dependencies) {
        if (!registration.active()) throw new IllegalStateException("Closed structure provider");
        return capture(registration, registration.source, level, cache, bounds, resolver, motion, shared, dependencies);
    }

    private static <T> Capture capture(StructureGeometryProvider.Registration registration, StructureGeometryProvider<T> provider, ServerLevel level, WaveMaterialGeometryCache cache, Bounds bounds, MinecraftWaveMediumResolver resolver, boolean motion, FrequencyMaterialWorldSnapshot shared, StructureWaveScope.Snapshot dependencies) {
        if (motion && !level.getServer().isSameThread()) throw new IllegalStateException("Reflection motion must be captured on the server thread");
        long remaining = MAX_CELLS;
        List<StructureWaveCapture> published = dependencies == null ? List.of() : dependencies.structures();
        for (var source : published) {
            remaining = reserve(remaining, source.coverage().bounds());
            if (remaining < 0L) return null;
        }
        long tick = motion ? FrequencySimulationTime.ticks(level) : -1L;
        var profile = FrequencyMaterialCaptureProfile.current();
        long started = profile == null ? 0L : System.nanoTime();
        var world = cache.captureReflection(level, bounds, resolver, shared);
        if (profile != null) {
            profile.worldCaptureNanos += System.nanoTime() - started;
            started = System.nanoTime();
        }
        var candidates = provider.candidates(level, bounds);
        if (profile != null) profile.shipDiscoveryNanos += System.nanoTime() - started;
        if (candidates.isEmpty() && dependencies == null) {
            started = profile == null ? 0L : System.nanoTime();
            var result = new Capture(world, bounds, List.of(), tick, resolver, null, 0, registration);
            if (profile != null) profile.assemblyNanos += System.nanoTime() - started;
            return result;
        }
        var ships = new ArrayList<Ship>(candidates.size() + published.size());
        for (var source : candidates) {
            if (!provider.intersects(source, bounds)) continue;
            var local = provider.bounds(source);
            remaining = reserve(remaining, local);
            if (remaining < 0L) return null;
            var ship = provider.capture(level, source, local, cache, resolver, shared, motion, profile);
            if (ship == null) return null;
            ships.add(ship);
        }
        started = profile == null ? 0L : System.nanoTime();
        var result = assemble(registration, world, bounds, ships, dependencies, tick, resolver);
        if (profile != null) profile.assemblyNanos += System.nanoTime() - started;
        return result;
    }

    static Capture assemble(StructureGeometryProvider.Registration registration, WaveMaterialGeometryCache.Entry world, Bounds bounds, ArrayList<Ship> ships, StructureWaveScope.Snapshot dependencies, long motionTick, MinecraftWaveMediumResolver resolver) {
        int spatialCount = ships.size();
        if (dependencies != null) {
            if (!dependencies.latest() || !dependencies.currentGeometry()) throw new IllegalArgumentException("Stale structure capture");
            if (world == null || world.snapshot() == null || !world.geometryRevisionCurrent() || !dependencies.matches(world, bounds)) throw new IllegalArgumentException("Missing current world geometry");
            var owners = spatialCount == 0 ? null : new IdentityHashMap<Object, Boolean>(spatialCount);
            for (var ship : ships) {
                if (ship.geometry().structureCoverage() != null || owners.put(ship.source(), Boolean.TRUE) != null) throw new IllegalArgumentException("Duplicate or invalid native structure owner");
            }
            for (var source : dependencies.structures()) {
                if (owners != null && owners.containsKey(source.owner())) throw new IllegalArgumentException("Duplicate structure owner");
                ships.add(source.ship(resolver));
            }
        }
        return new Capture(world, bounds, ships, motionTick, resolver, dependencies, spatialCount, registration);
    }

    static <T> boolean currentPose(StructureGeometryProvider<T> provider, ServerLevel level, Bounds bounds, List<Ship> ships, int count, boolean stationary) {
        int index = 0;
        for (var candidate : provider.candidates(level, bounds)) {
            if (!provider.intersects(candidate, bounds)) continue;
            if (index >= count) return false;
            var ship = ships.get(index++);
            if (provider.owner(candidate) != ship.source() || !provider.currentPose(level, candidate, ship, stationary)) return false;
        }
        return index == count;
    }
}
