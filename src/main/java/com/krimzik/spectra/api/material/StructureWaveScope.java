package com.krimzik.spectra.api.material;

import com.krimzik.spectra.api.motion.StructureCoordinateFrame;
import net.minecraft.server.level.ServerLevel;

import java.util.IdentityHashMap;
import java.util.List;
import java.util.Objects;

final class StructureWaveScope implements AutoCloseable {
    private final ServerLevel level;
    private final WaveMaterialGeometryCache.Bounds bounds;
    private final StructureDirectRegion directRegion;
    private final Thread ownerThread = Thread.currentThread();
    private Snapshot latest;
    private final StructureProviderRegistry registry;
    private long registryRevision;
    private boolean closed;

    StructureWaveScope(ServerLevel level, WaveMaterialGeometryCache.Bounds bounds) {
        this(level, bounds, null);
    }

    StructureWaveScope(ServerLevel level, WaveMaterialGeometryCache.Bounds bounds, StructureProviderRegistry registry) {
        this.registry = registry;
        this.level = Objects.requireNonNull(level);
        this.bounds = Objects.requireNonNull(bounds);
        this.directRegion = null;
    }

    StructureWaveScope(ServerLevel level, StructureDirectRegion directRegion, StructureProviderRegistry registry) {
        this.level = Objects.requireNonNull(level);
        this.directRegion = Objects.requireNonNull(directRegion);
        this.registry = Objects.requireNonNull(registry);
        this.bounds = null;
    }

    Snapshot captureRegistered() {
        requireOwner();
        if (registry == null || registry.closed()) throw new IllegalStateException("Unavailable structure registry");
        var result = publish(registry.intersecting(bounds));
        registryRevision = registry.revision();
        return result;
    }

    Snapshot captureRegistered(List<StructureWaveCapture> structures) {
        requireOwner();
        if (registry == null || registry.closed()) throw new IllegalStateException("Unavailable structure registry");
        var result = publish(structures);
        registryRevision = registry.revision();
        return result;
    }

    private void refreshRegistered() {
        if (registry == null || closed) return;
        if (registry.closed()) {
            close();
            return;
        }
        long revision = registry.revision();
        if (registryRevision == revision) return;
        var structures = directRegion == null ? registry.intersecting(bounds) : registry.intersectingDirect(directRegion);
        for (var structure : structures) {
            if (!structure.coverage().snapshot().currentRules()) {
                latest = null;
                registryRevision = revision;
                return;
            }
        }

        if (latest == null || !latest.structures.equals(structures)) publish(structures);
        registryRevision = revision;
    }

    Snapshot publish(List<StructureWaveCapture> structures) {
        requireOwner();
        if (closed) throw new IllegalStateException("Closed structure capture scope");
        var captured = List.copyOf(structures);
        var owners = new IdentityHashMap<Object, Boolean>();
        for (var structure : captured) {
            if (owners.put(structure.owner(), Boolean.TRUE) != null) throw new IllegalArgumentException("Duplicate material owner");
            structure.coverage().snapshot().requireCurrentRules();
        }
        boolean sameGeometry = latest != null && latest.structures.size() == captured.size();
        boolean samePose = sameGeometry;
        boolean stationary = true;
        for (int i = 0; i < captured.size(); i++) {
            var structure = captured.get(i);
            stationary &= structure.motion().stationary();
            if (!sameGeometry) continue;
            var previous = latest.structures.get(i);
            if (previous.owner() != structure.owner() || previous.coverage() != structure.coverage()) {
                sameGeometry = false;
                samePose = false;
            } else if (!sameFrame(previous.frame(), structure.frame())) samePose = false;
        }
        latest = new Snapshot(this, captured, sameGeometry ? latest.geometry : new Object(), samePose ? latest.pose : new Object(), stationary);
        return latest;
    }

    static boolean sameFrame(StructureCoordinateFrame a, StructureCoordinateFrame b) {
        return a == b || a.localOrigin().equals(b.localOrigin()) && a.parentOrigin().equals(b.parentOrigin()) && a.alongX().equals(b.alongX()) && a.alongY().equals(b.alongY()) && a.alongZ().equals(b.alongZ());
    }

    private void requireOwner() {
        if (Thread.currentThread() != ownerThread) throw new IllegalStateException("Structure capture scope requires its owner thread");
    }

    @Override
    public void close() {
        requireOwner();
        closed = true;
        latest = null;
    }

    record Snapshot(StructureWaveScope scope, List<StructureWaveCapture> structures, Object geometry, Object pose, boolean stationary) {
        boolean matches(WaveMaterialGeometryCache.Entry world, WaveMaterialGeometryCache.Bounds bounds) {
            return scope.bounds != null && scope.bounds.equals(bounds) && world.belongsTo(scope.level, bounds);
        }

        boolean latest() {
            scope.requireOwner();
            scope.refreshRegistered();
            return scope.latest == this;
        }

        boolean currentGeometry() {
            scope.requireOwner();
            scope.refreshRegistered();
            var current = scope.latest;
            if (current == null || current.geometry != geometry) return false;
            for (var structure : structures) if (!structure.coverage().snapshot().currentRules()) return false;
            return true;
        }

        boolean currentPose(ServerLevel level, boolean requireStationary) {
            return scope.level == level && currentPose(requireStationary);
        }

        boolean currentPose(boolean requireStationary) {
            return currentGeometry() && scope.latest.pose == pose && (!requireStationary || scope.latest.stationary);
        }
    }
}
