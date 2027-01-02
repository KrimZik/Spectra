package com.krimzik.spectra.api.material;

import com.krimzik.spectra.api.material.WaveMaterialGeometryCache.Bounds;
import com.krimzik.spectra.api.material.WaveReceptionReflection.Ship;
import net.minecraft.server.level.ServerLevel;

import java.util.List;

interface StructureGeometryProvider<T> {
    Object owner(T source);
    Bounds bounds(T source);
    Ship capture(ServerLevel level, T source, Bounds bounds, WaveMaterialGeometryCache cache, MinecraftWaveMediumResolver resolver, FrequencyMaterialWorldSnapshot shared, boolean motion, FrequencyMaterialCaptureProfile profile);

    List<? extends T> candidates(ServerLevel level, Bounds bounds);
    boolean intersects(T source, Bounds bounds);
    boolean currentGeometry(Ship ship, WaveMaterialGeometryCache cache);
    boolean currentPose(ServerLevel level, T source, Ship ship, boolean stationary);

    final class Registration {
        final StructureGeometryProvider<?> source;
        private boolean active = true;

        Registration(StructureGeometryProvider<?> source) { this.source = source; }

        boolean active() { return active; }
        void close() { active = false; }
    }
}