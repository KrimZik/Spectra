package com.krimzik.spectra.api.material;

import com.krimzik.spectra.api.motion.StructureCoordinateFrame;
import com.krimzik.spectra.api.motion.StructureMotionField;
import com.krimzik.spectra.math.WavePathGeometry.Point;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;

public final class StructureProviderRegistry implements AutoCloseable {
    static final StructureGeometryProvider.Registration DEFAULT_SPATIAL = new StructureGeometryProvider.Registration(SableStructureProvider.INSTANCE);
    private final Provider spatial;
    private final ServerLevel level;
    private final Thread ownerThread = Thread.currentThread();
    private final Map<String, Provider> providers = new HashMap<>();
    private final IdentityHashMap<Object, Structure> owners = new IdentityHashMap<>();
    private final LinkedHashSet<Structure> structures = new LinkedHashSet<>();
    private long revision;
    private boolean closed;

    public StructureProviderRegistry(ServerLevel level) {
        this(level, "spectra:sable", SableStructureProvider.INSTANCE);
    }

    StructureProviderRegistry(ServerLevel level, String id, StructureGeometryProvider<?> source) {
        this.level = Objects.requireNonNull(level);
        spatial = registerProvider(id, new StructureGeometryProvider.Registration(Objects.requireNonNull(source)));
    }

    public Provider registerProvider(String id) {
        return registerProvider(id, null);
    }

    private Provider registerProvider(String id, StructureGeometryProvider.Registration source) {
        requireOpen();
        if (Objects.requireNonNull(id).isBlank() || providers.containsKey(id)) throw new IllegalArgumentException("Invalid or duplicate structure provider");
        var provider = new Provider(id, source);
        providers.put(id, provider);
        return provider;
    }

    public boolean hasStructures() {
        requireOwner();
        return !structures.isEmpty();
    }

    public boolean hasStructuresNear(Vec3 center, double range) {
        requireOpen();
        if (!Double.isFinite(range) || range < 0.0) throw new IllegalArgumentException("Invalid structure search range");
        double minX = center.x - range, minY = center.y - range, minZ = center.z - range, maxX = center.x + range, maxY = center.y + range, maxZ = center.z + range;
        for (var structure : structures) {
            var bounds = structure.worldBounds;
            if (bounds.maxX >= minX && bounds.maxY >= minY && bounds.maxZ >= minZ && bounds.minX <= maxX && bounds.minY <= maxY && bounds.minZ <= maxZ) return true;
        }
        return false;
    }

    public FrequencySableReceptionSnapshot captureReception(FrequencySableReceptionSnapshot direct) {
        requireOpen();
        requireNativeReception(direct);
        return structures.isEmpty() ? direct : captureDirect(direct).receptionSnapshot();
    }

    public List<FrequencySableReceptionSnapshot> captureReceptionBatch(List<FrequencySableReceptionSnapshot> direct) {
        requireOpen();
        for (var snapshot : direct) requireNativeReception(snapshot);
        if (structures.isEmpty()) return direct;
        var captured = captureDirectBatch(direct);
        var result = new ArrayList<FrequencySableReceptionSnapshot>(captured.size());
        for (var reception : captured) result.add(reception.receptionSnapshot());
        return List.copyOf(result);
    }

    public WaveReceptionReflection.Capture capture(WaveMaterialGeometryCache cache, WaveMaterialGeometryCache.Bounds bounds, MinecraftWaveMediumResolver resolver, FrequencySableReceptionSnapshot direct) {
        requireOpen();
        return captureGeometry(cache, bounds, resolver, true, direct, snapshot(bounds));
    }

    public WaveReceptionReflection.Capture captureGeometry(WaveMaterialGeometryCache cache, WaveMaterialGeometryCache.Bounds bounds, MinecraftWaveMediumResolver resolver, boolean motion, FrequencySableReceptionSnapshot direct) {
        requireOpen();
        return captureGeometry(cache, bounds, resolver, motion || !structures.isEmpty(), direct, structures.isEmpty() ? null : snapshot(bounds));
    }

    private WaveReceptionReflection.Capture captureGeometry(WaveMaterialGeometryCache cache, WaveMaterialGeometryCache.Bounds bounds, MinecraftWaveMediumResolver resolver, boolean motion, FrequencySableReceptionSnapshot direct, StructureWaveScope.Snapshot dependencies) {
        if (direct != null) direct.requireLevel(level);
        return StructureGeometryCapture.capture(spatial.source, level, cache, bounds, resolver, motion, direct == null ? null : direct.materialSnapshot(), dependencies);
    }

    public FrequencySableReceptionSnapshot captureInput(FrequencySableReceptionSnapshot.BatchInput input) {
        requireOpen();
        var direct = FrequencySableReceptionSnapshot.captureBatch(level, List.of(input)).getFirst();
        return structures.isEmpty() ? direct : captureReception(direct);
    }

    public List<FrequencySableReceptionSnapshot> captureReceptionBatch(List<FrequencySableReceptionSnapshot.BatchInput> inputs, FrequencySableReceptionSnapshot.CaptureTimings timings, Vec3 min, Vec3 max, boolean includePublished) {
        requireOpen();
        var direct = FrequencySableReceptionSnapshot.captureBatch(level, inputs, timings, min, max);
        return includePublished && !structures.isEmpty() ? captureReceptionBatch(direct) : direct;
    }

    StructureWaveScope.Snapshot snapshot(WaveMaterialGeometryCache.Bounds bounds) {
        requireOpen();
        return new StructureWaveScope(level, bounds, this).captureRegistered();
    }

    public long captureRevision() { return revision(); }

    long revision() { requireOwner(); return revision; }
    boolean closed() { requireOwner(); return closed; }

    List<StructureWaveCapture> intersecting(WaveMaterialGeometryCache.Bounds bounds) {
        requireOpen();
        if (structures.isEmpty()) return List.of();
        var result = new ArrayList<StructureWaveCapture>();
        for (var structure : structures) {
            if (structure.worldBounds.intersects(bounds)) result.add(structure.capture);
        }
        return result;
    }

    private void requireNativeReception(FrequencySableReceptionSnapshot direct) {
        direct.requireLevel(level);
        if (direct.hasRegisteredStructureCapture()) throw new IllegalArgumentException("Already captured registered structures");
    }

    public StructureDirectReception captureDirect(FrequencySableReceptionSnapshot direct) {
        requireOpen();
        requireNativeReception(direct);
        return new StructureDirectReception(direct, snapshotDirect(direct.directRegion()));
    }

    public List<StructureDirectReception> captureDirectBatch(List<FrequencySableReceptionSnapshot> direct) {
        requireOpen();
        if (direct.isEmpty()) return List.of();
        if (direct.size() == 1) return List.of(captureDirect(direct.getFirst()));
        try (var session = captureSession(direct.size(), true)) {
            var result = new ArrayList<StructureDirectReception>(direct.size());
            var emitterRegions = new IdentityHashMap<List<Vec3>, StructureDirectRegion>();
            for (var snapshot : direct) result.add(session.captureDirect(snapshot, snapshot.directRegion(emitterRegions)));
            return List.copyOf(result);
        }
    }

    private StructureWaveScope.Snapshot snapshotDirect(StructureDirectRegion region) {
        var bounds = region.geometryBounds();
        if (bounds != null) return snapshot(bounds);
        return new StructureWaveScope(level, region, this).captureRegistered(intersectingDirect(region));
    }

    List<StructureWaveCapture> intersectingDirect(StructureDirectRegion bounds) {
        requireOpen();
        if (structures.isEmpty()) return List.of();
        var result = new ArrayList<StructureWaveCapture>();
        for (var structure : structures) {
            if (structure.worldBounds.intersects(bounds)) result.add(structure.capture);
        }
        return result;
    }

    public CaptureSession captureSession(int expectedRegions, boolean shareRegions) {
        requireOpen();
        if (expectedRegions < 0) throw new IllegalArgumentException("Invalid expected capture count");
        return new CaptureSession(expectedRegions, shareRegions);
    }

    public final class CaptureSession implements AutoCloseable {
        private static final int MAX_SHARED_REGIONS = 32;
        private final long capturedRevision = revision;
        private final LinkedHashMap<Object, StructureWaveScope.Snapshot> regions;
        private RegionIndex index;
        private boolean removed;

        private CaptureSession(int expectedRegions, boolean shareRegions) {
            regions = shareRegions ? new LinkedHashMap<>(16, 0.75f, true) : null;
            if (expectedRegions >= 16 && structures.size() >= 256) index = new RegionIndex();
        }

        private void requireCurrent() {
            requireOpen();
            if (removed || revision != capturedRevision) throw new IllegalStateException("Stale structure capture session");
        }

        public WaveReceptionReflection.Capture capture(WaveMaterialGeometryCache cache, WaveMaterialGeometryCache.Bounds bounds, MinecraftWaveMediumResolver resolver, FrequencySableReceptionSnapshot direct) {
            return captureGeometry(cache, bounds, resolver, true, direct, snapshot(bounds));
        }

        public StructureDirectReception captureDirect(FrequencySableReceptionSnapshot direct) {
            return captureDirect(direct, direct.directRegion());
        }

        private StructureDirectReception captureDirect(FrequencySableReceptionSnapshot direct, StructureDirectRegion region) {
            requireCurrent();
            requireNativeReception(direct);
            var bounds = region.geometryBounds();
            if (bounds != null) return new StructureDirectReception(direct, snapshot(bounds));
            if (regions == null) return new StructureDirectReception(direct, StructureProviderRegistry.this.snapshotDirect(region));
            var captured = regions.get(region);
            if (captured == null) {
                captured = new StructureWaveScope(level, region, StructureProviderRegistry.this).captureRegistered(intersectingDirect(region));
                regions.put(region, captured);
                if (regions.size() > MAX_SHARED_REGIONS) regions.pollFirstEntry();
            } else {
                for (var structure : captured.structures()) structure.coverage().snapshot().requireCurrentRules();
            }
            return new StructureDirectReception(direct, captured);
        }

        StructureWaveScope.Snapshot snapshot(WaveMaterialGeometryCache.Bounds bounds) {
            requireCurrent();
            if (index == null && regions == null) return StructureProviderRegistry.this.snapshot(bounds);
            var previous = regions == null ? null : regions.get(bounds);
            if (previous != null) {
                for (var structure : previous.structures()) structure.coverage().snapshot().requireCurrentRules();
                return previous;
            }
            var candidates = index == null ? intersecting(bounds) : index.query(bounds);
            var captured = new StructureWaveScope(level, bounds, StructureProviderRegistry.this).captureRegistered(candidates);
            if (regions != null) {
                regions.put(bounds, captured);
                if (regions.size() > MAX_SHARED_REGIONS) regions.pollFirstEntry();
            }
            return captured;
        }

        @Override
        public void close() {
            requireOwner();
            if (removed) return;
            if (regions != null) regions.clear();
            index = null;
            removed = true;
        }
    }

    private record IndexedStructure(Structure structure, int order) {}

    private final class RegionIndex {
        private final IndexedStructure[] sorted;
        private final double[] prefixMax;
        private final int axis;

        RegionIndex() {
            sorted = new IndexedStructure[structures.size()];
            int count = 0;
            double minX = Double.POSITIVE_INFINITY, minY = minX, minZ = minX;
            double maxX = Double.NEGATIVE_INFINITY, maxY = maxX, maxZ = maxX;
            for (var structure : structures) {
                var bounds = structure.worldBounds;
                minX = Math.min(minX, bounds.minX); minY = Math.min(minY, bounds.minY); minZ = Math.min(minZ, bounds.minZ);
                maxX = Math.max(maxX, bounds.minX); maxY = Math.max(maxY, bounds.minY); maxZ = Math.max(maxZ, bounds.minZ);
                sorted[count] = new IndexedStructure(structure, count);
                count++;
            }
            double x = maxX - minX, y = maxY - minY, z = maxZ - minZ;
            axis = x >= y && x >= z ? 0 : y >= z ? 1 : 2;
            Arrays.sort(sorted, Comparator.comparingDouble(entry -> min(entry.structure.worldBounds)));
            prefixMax = new double[sorted.length];
            double maximum = Double.NEGATIVE_INFINITY;
            for (int i = 0; i < sorted.length; i++) {
                maximum = Math.max(maximum, max(sorted[i].structure.worldBounds));
                prefixMax[i] = maximum;
            }
        }

        private double min(WorldBounds bounds) { return axis == 0 ? bounds.minX : axis == 1 ? bounds.minY : bounds.minZ; }
        private double max(WorldBounds bounds) { return axis == 0 ? bounds.maxX : axis == 1 ? bounds.maxY : bounds.maxZ; }

        List<StructureWaveCapture> query(WaveMaterialGeometryCache.Bounds bounds) {
            double low = axis == 0 ? bounds.minX() : axis == 1 ? bounds.minY() : bounds.minZ();
            double high = (axis == 0 ? (double) bounds.maxX() : axis == 1 ? (double) bounds.maxY() : bounds.maxZ()) + 1.0;
            int first = 0, last = sorted.length;
            while (first < last) {
                int middle = (first + last) >>> 1;
                if (prefixMax[middle] < low) first = middle + 1;
                else last = middle;
            }
            int start = first;
            last = sorted.length;
            while (first < last) {
                int middle = (first + last) >>> 1;
                if (min(sorted[middle].structure.worldBounds) <= high) first = middle + 1;
                else last = middle;
            }
            int end = first;
            if (end - start >= sorted.length / 2) return intersecting(bounds);
            if (start == end) return List.of();
            if (end - start == 1) {
                var structure = sorted[start].structure;
                return structure.worldBounds.intersects(bounds) ? List.of(structure.capture) : List.of();
            }
            var matches = new ArrayList<IndexedStructure>();
            for (int i = start; i < end; i++) if (sorted[i].structure.worldBounds.intersects(bounds)) matches.add(sorted[i]);
            if (matches.isEmpty()) return List.of();
            if (matches.size() == 1) return List.of(matches.getFirst().structure.capture);
            matches.sort(Comparator.comparingInt(IndexedStructure::order));
            var result = new ArrayList<StructureWaveCapture>(matches.size());
            for (var entry : matches) result.add(entry.structure.capture);
            return result;
        }
    }

    private void requireOwner() {
        if (Thread.currentThread() != ownerThread) throw new IllegalStateException("Structure providers require their owner thread");
    }

    private void requireOpen() {
        requireOwner();
        if (closed) throw new IllegalStateException("Closed structure provider registry");
    }

    @Override
    public void close() {
        requireOwner();
        if (closed) return;
        while (!providers.isEmpty()) providers.values().iterator().next().close();
        closed = true;
        revision++;
    }

    public final class Provider implements AutoCloseable {
        private final String id;
        private final LinkedHashSet<Structure> owned = new LinkedHashSet<>();
        private boolean removed;

        private final StructureGeometryProvider.Registration source;

        private Provider(String id, StructureGeometryProvider.Registration source) {
            this.id = id;
            this.source = source;
        }

        public <T> Structure register(Object owner, Map<BlockPos, T> blocks, Function<? super T, BlockState> stateOf, long geometryRevision, WaveMaterialGeometryCache.Bounds bounds, StructureCoordinateFrame frame, StructureMotionField motion) {
            requireActive();
            Objects.requireNonNull(owner);
            if (owners.containsKey(owner)) throw new IllegalArgumentException("Duplicate structure material owner");
            var coverage = StructureMaterialSnapshot.captureComplete(blocks, stateOf, geometryRevision).coverage(bounds);
            var capture = new StructureWaveCapture(owner, coverage, frame, motion);
            var worldBounds = WorldBounds.capture(capture);
            var structure = new Structure(this, capture, worldBounds);
            owners.put(owner, structure);
            structures.add(structure);
            owned.add(structure);
            revision++;
            return structure;
        }

        private void requireActive() {
            requireOpen();
            if (removed) throw new IllegalStateException("Closed structure provider");
        }

        @Override
        public void close() {
            requireOwner();
            if (removed) return;
            while (!owned.isEmpty()) owned.getFirst().close();
            if (source != null) source.close();
            providers.remove(id, this);
            removed = true;
        }
    }

    public final class Structure implements AutoCloseable {
        private final Provider provider;
        private StructureWaveCapture capture;
        private WorldBounds worldBounds;
        private boolean removed;

        private Structure(Provider provider, StructureWaveCapture capture, WorldBounds worldBounds) {
            this.provider = provider;
            this.capture = capture;
            this.worldBounds = worldBounds;
        }

        public void publishPose(StructureCoordinateFrame frame, StructureMotionField motion) {
            requireActive();
            Objects.requireNonNull(frame);
            Objects.requireNonNull(motion);
            boolean sameFrame = StructureWaveScope.sameFrame(capture.frame(), frame);
            if (sameFrame && capture.motion().equals(motion)) return;
            var next = new StructureWaveCapture(capture.owner(), capture.coverage(), frame, motion);
            var nextBounds = sameFrame ? worldBounds : WorldBounds.capture(next);
            validateMotion(motion);
            capture = next;
            worldBounds = nextBounds;
            revision++;
        }

        public <T> void publishMaterials(Map<BlockPos, T> blocks, Function<? super T, BlockState> stateOf, long geometryRevision, WaveMaterialGeometryCache.Bounds bounds) {
            requireActive();
            var coverage = StructureMaterialSnapshot.captureComplete(blocks, stateOf, geometryRevision).coverage(bounds);
            var next = new StructureWaveCapture(capture.owner(), coverage, capture.frame(), capture.motion());
            var nextBounds = WorldBounds.capture(next);
            capture = next;
            worldBounds = nextBounds;
            revision++;
        }

        private void requireActive() {
            provider.requireActive();
            if (removed) throw new IllegalStateException("Closed structure registration");
        }

        @Override
        public void close() {
            requireOwner();
            if (removed) return;
            owners.remove(capture.owner(), this);
            structures.remove(this);
            provider.owned.remove(this);
            removed = true;
            capture = null;
            worldBounds = null;
            revision++;
        }
    }

    private static void validateMotion(StructureMotionField motion) {
        if (!finite(motion.origin()) || !finite(motion.velocity()) || !finite(motion.alongX()) || !finite(motion.alongY()) || !finite(motion.alongZ())) throw new IllegalArgumentException("Invalid structure motion");
    }

    private static boolean finite(Point p) {
        return p != null && Double.isFinite(p.x()) && Double.isFinite(p.y()) && Double.isFinite(p.z());
    }

    private record WorldBounds(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
        static WorldBounds capture(StructureWaveCapture capture) {
            validateMotion(capture.motion());
            var frame = capture.frame();
            var pose = StructureWaveFrame.pose(frame);
            var bounds = capture.coverage().bounds();
            double minX = Double.POSITIVE_INFINITY, minY = minX, minZ = minX;
            double maxX = Double.NEGATIVE_INFINITY, maxY = maxX, maxZ = maxX;
            for (int corner = 0; corner < 8; corner++) {
                var point = pose.transformPosition(new Vec3((corner & 1) == 0 ? bounds.minX() : (double) bounds.maxX() + 1.0, (corner & 2) == 0 ? bounds.minY() : (double) bounds.maxY() + 1.0, (corner & 4) == 0 ? bounds.minZ() : (double) bounds.maxZ() + 1.0));
                if (!Double.isFinite(point.x) || !Double.isFinite(point.y) || !Double.isFinite(point.z)) throw new IllegalArgumentException("Invalid structure world bounds");
                minX = Math.min(minX, point.x); minY = Math.min(minY, point.y); minZ = Math.min(minZ, point.z);
                maxX = Math.max(maxX, point.x); maxY = Math.max(maxY, point.y); maxZ = Math.max(maxZ, point.z);
            }
            return new WorldBounds(Math.nextDown(minX), Math.nextDown(minY), Math.nextDown(minZ), Math.nextUp(maxX), Math.nextUp(maxY), Math.nextUp(maxZ));
        }

        boolean intersects(StructureDirectRegion bounds) {
            return maxX >= bounds.minX() && maxY >= bounds.minY() && maxZ >= bounds.minZ() && minX <= bounds.maxX() && minY <= bounds.maxY() && minZ <= bounds.maxZ();
        }

        boolean intersects(WaveMaterialGeometryCache.Bounds bounds) {
            return maxX >= bounds.minX() && maxY >= bounds.minY() && maxZ >= bounds.minZ() && minX <= (double) bounds.maxX() + 1.0 && minY <= (double) bounds.maxY() + 1.0 && minZ <= (double) bounds.maxZ() + 1.0;
        }
    }
}
