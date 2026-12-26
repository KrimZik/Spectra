package com.krimzik.spectra.api.material;

import com.krimzik.spectra.api.RawWaveTrace;

import com.krimzik.spectra.math.WaveMultipathMath;
import net.minecraft.world.phys.Vec3;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.LongAdder;

final class StationaryJointPathCache {
    private static final int SHARDS = 32;
    private static final int CAPACITY = 65536;
    private static final int MAX_ARRIVAL_VALUES = 8 * 3;
    private static final long MAX_DEPENDENCY_BYTES_PER_SHARD = 512 * 1024;
    private static final Paths[] SLAB_REJECTED = {Paths.of(new double[0], 0)};
    private final Shard[] shards = new Shard[SHARDS];
    private final int capacityPerShard, protectedCapacityPerShard;
    private final LongAdder promotions = new LongAdder();
    private final LongAdder slabRejectionHits = new LongAdder(), slabRejectionsRecorded = new LongAdder();
    private final LongAdder hits = new LongAdder(), misses = new LongAdder(), evictions = new LongAdder();
    private final LongAdder partialHits = new LongAdder(), partialMisses = new LongAdder(), partialReplays = new LongAdder(), partialStores = new LongAdder();
    private final LongAdder diffractionHits = new LongAdder(), diffractionMisses = new LongAdder(), diffractionStores = new LongAdder(), diffractionFallbackBypasses = new LongAdder(), diffractionFallbackDeferred = new LongAdder(), diffractionFallbackStores = new LongAdder(), diffractionFallbackHits = new LongAdder(), diffractionIncomplete = new LongAdder(), diffractionUnrepresentable = new LongAdder();
    private final LongAdder topologyHits = new LongAdder(), topologyMisses = new LongAdder(), topologyEvictions = new LongAdder(), spectralReuses = new LongAdder(), shipSpectralReuses = new LongAdder();
    private volatile boolean enabled = true;
    private volatile Object generation = new Object();

    StationaryJointPathCache() { this(CAPACITY); }

    StationaryJointPathCache(int capacity) {
        if (capacity < SHARDS || capacity > CAPACITY || capacity % SHARDS != 0) throw new IllegalArgumentException("Invalid joint cache capacity");
        capacityPerShard = capacity / SHARDS;
        protectedCapacityPerShard = capacityPerShard * 3 / 4;
        for (int i = 0; i < SHARDS; i++) shards[i] = new Shard();
    }

    private static final class Shard {
        final LinkedHashMap<Key, Paths[]> probation = new LinkedHashMap<>(16, 0.75f, true);
        final LinkedHashMap<Key, Paths[]> retained = new LinkedHashMap<>(16, 0.75f, true);
        int[] slabAdmission, partialAdmission, fallbackAdmission, emptyAdmission;
        int pairs, protectedPairs, partialPairs, emptyScanStores;
        long arrivalBytes, dependencyBytes, diffractionScanBypasses;
    }

    enum Route { SCALAR, BATCH, GROUPED_BATCH, SPECTRAL, DIFFRACTION, PARTIAL_DIFFRACTION }

    static final class Key {
        private Object generation, scope;
        private Vec3 source, receiver;
        private List<Vec3> receivers;
        private double frequency, speed, amplitude;
        private boolean boundaryTransmission;
        private int maxPaths, maxBounces, diffractionMode;
        private double phase;
        private Route route;
        private int hash;

        private Key() {}

        private Key set(Object generation, Object scope, Vec3 source, Vec3 receiver, List<Vec3> receivers, double frequency, double speed, double amplitude, boolean boundaryTransmission, int maxPaths, int maxBounces, Route route) {
            this.generation = generation;
            this.scope = scope;
            this.source = source;
            this.receiver = receiver;
            this.receivers = receivers;
            this.frequency = frequency;
            this.speed = speed;
            this.amplitude = amplitude;
            this.boundaryTransmission = boundaryTransmission;
            this.maxPaths = maxPaths;
            this.maxBounces = maxBounces;
            this.route = route;
            diffractionMode = 0;
            phase = 0.0;
            int h = generation.hashCode();
            h = 31 * h + scope.hashCode();
            h = 31 * h + Objects.hashCode(source);
            h = 31 * h + (receivers == null ? 31 + receiver.hashCode() : receivers.hashCode());
            h = 31 * h + Double.hashCode(frequency);
            h = 31 * h + Double.hashCode(speed);
            h = 31 * h + Double.hashCode(amplitude);
            h = 31 * h + Boolean.hashCode(boundaryTransmission);
            h = 31 * h + maxPaths;
            h = 31 * h + maxBounces;
            hash = 31 * h + Objects.hashCode(route);
            return this;
        }

        private void diffractionParameters(double phase, int mode) {
            this.phase = phase;
            diffractionMode = mode;
            hash = 31 * (31 * hash + Double.hashCode(phase)) + mode;
        }

        private Key copy() {
            var copy = new Key();
            copy.generation = generation;
            copy.scope = scope;
            copy.source = source;
            copy.receiver = receiver;
            copy.receivers = receivers;
            copy.frequency = frequency;
            copy.speed = speed;
            copy.amplitude = amplitude;
            copy.boundaryTransmission = boundaryTransmission;
            copy.maxPaths = maxPaths;
            copy.maxBounces = maxBounces;
            copy.route = route;
            copy.phase = phase;
            copy.diffractionMode = diffractionMode;
            copy.hash = hash;
            return copy;
        }

        private void clear() {
            generation = scope = null;
            source = receiver = null;
            receivers = null;
            route = null;
        }

        Object generation() { return generation; }
        int pairCount() { return receivers == null ? 1 : receivers.size(); }

        @Override
        public int hashCode() { return hash; }

        @Override
        public boolean equals(Object other) {
            return this == other || other instanceof Key k && hash == k.hash && generation == k.generation && Objects.equals(scope, k.scope) && Objects.equals(source, k.source) && Objects.equals(receiver, k.receiver) && Objects.equals(receivers, k.receivers) && Double.doubleToLongBits(frequency) == Double.doubleToLongBits(k.frequency) && Double.doubleToLongBits(speed) == Double.doubleToLongBits(k.speed) && Double.doubleToLongBits(amplitude) == Double.doubleToLongBits(k.amplitude) && boundaryTransmission == k.boundaryTransmission && maxPaths == k.maxPaths && maxBounces == k.maxBounces && route == k.route && diffractionMode == k.diffractionMode && Double.doubleToLongBits(phase) == Double.doubleToLongBits(k.phase);
        }
    }

    static final class SingleLookup {
        private final Key probe = new Key();
        private Key missed;

        Key takeMissedKey() {
            var key = missed;
            missed = null;
            return key;
        }
    }

    Key key(Object scope, Vec3 source, List<Vec3> receivers, double frequency, double speed, double amplitude, boolean boundaryTransmission, int maxPaths, int maxBounces, Route route) {
        if (!enabled || scope == null) return null;
        var capturedGeneration = generation;
        var copy = List.copyOf(receivers);
        return new Key().set(capturedGeneration, scope, source, copy.size() == 1 ? copy.getFirst() : null, copy.size() == 1 ? null : copy, frequency, speed, amplitude, boundaryTransmission, maxPaths, maxBounces, route);
    }

    Paths[] lookupSingle(SingleLookup lookup, Object scope, Vec3 source, Vec3 receiver, double frequency, double speed, double amplitude, boolean boundaryTransmission, int maxPaths, int maxBounces, Route route) {
        lookup.missed = null;
        if (!enabled || scope == null) return null;
        var probe = lookup.probe;
        try {
            probe.set(generation, scope, source, receiver, null, frequency, speed, amplitude, boundaryTransmission, maxPaths, maxBounces, route);
            var paths = get(probe, true);
            if (paths == null) lookup.missed = probe.copy();
            return paths;
        } finally {
            probe.clear();
        }
    }

    Paths[] lookupDiffraction(SingleLookup lookup, Object scope, Vec3 source, Vec3 receiver, double frequency, double speed, double amplitude, double phase, boolean refraction, int maxPaths, int maxBounces, int mode) {
        lookup.missed = null;
        if (!enabled || scope == null) return null;
        var probe = lookup.probe;
        try {
            probe.set(generation, scope, source, receiver, null, frequency, speed, amplitude, refraction, maxPaths, maxBounces, Route.DIFFRACTION);
            probe.diffractionParameters(phase, mode);
            var paths = get(probe, true);
            if (paths == null) lookup.missed = probe.copy();
            return paths;
        } finally {
            probe.clear();
        }
    }

    Paths[] lookupPartialDiffraction(SingleLookup lookup, Object scope, Vec3 source, Vec3 receiver, double frequency, double speed, double amplitude, double phase, int maxPaths, int mode) {
        lookup.missed = null;
        if (!enabled || scope == null) return null;
        var probe = lookup.probe;
        try {
            probe.set(generation, scope, source, receiver, null, frequency, speed, amplitude, false, maxPaths, 0, Route.PARTIAL_DIFFRACTION);
            probe.diffractionParameters(phase, mode);
            var shard = shard(probe);
            synchronized (shard) {
                if (!enabled || probe.generation() != generation) return null;
                var paths = shard.probation.get(probe);
                if (paths != null && !requiresGeometry(paths)) {
                    hits.increment();
                    partialHits.increment();
                    return paths;
                }

                misses.increment();
                partialMisses.increment();
                if (paths != null || admitPartial(shard, probe.hashCode())) lookup.missed = probe.copy();
                return null;
            }
        } finally {
            probe.clear();
        }
    }

    private static boolean admitPartial(Shard shard, int hash) {
        if (shard.partialAdmission == null) shard.partialAdmission = new int[2048];
        int slot = ((hash ^ hash >>> 11) & (shard.partialAdmission.length / 2 - 1)) << 1;
        int tag = hash == 0 ? 1 : hash;
        if (shard.partialAdmission[slot] == tag || shard.partialAdmission[slot + 1] == tag) return true;
        shard.partialAdmission[slot + 1] = shard.partialAdmission[slot];
        shard.partialAdmission[slot] = tag;
        return false;
    }

    void recordPartialReplay() { partialReplays.increment(); }

    boolean admitDiffractionFallback(Key key) {
        if (key == null || key.route != Route.DIFFRACTION || !enabled || key.generation() != generation) return false;
        var shard = shard(key);
        synchronized (shard) {
            if (!enabled || key.generation() != generation) return false;
            if (shard.fallbackAdmission == null) shard.fallbackAdmission = new int[2048];
            int hash = key.hashCode(), slot = ((hash ^ hash >>> 11) & (shard.fallbackAdmission.length / 2 - 1)) << 1;
            int tag = hash == 0 ? 1 : hash;
            if (shard.fallbackAdmission[slot] == tag || shard.fallbackAdmission[slot + 1] == tag) return true;
            shard.fallbackAdmission[slot + 1] = shard.fallbackAdmission[slot];
            shard.fallbackAdmission[slot] = tag;
            diffractionFallbackDeferred.increment();
            return false;
        }
    }

    void recordDiffractionFallback() { diffractionFallbackBypasses.increment(); }

    void recordDiffractionIncomplete() { diffractionIncomplete.increment(); }

    void recordDiffractionUnrepresentable() { diffractionUnrepresentable.increment(); }

    private Shard shard(Key key) {
        int hash = key.hashCode();
        return shards[(hash ^ hash >>> 16) & (SHARDS - 1)];
    }

    Paths[] get(Key key) {
        return get(key, false);
    }

    private Paths[] get(Key key, boolean temporary) {
        if (key == null || !enabled || key.generation() != generation) return null;
        var shard = shard(key);
        synchronized (shard) {
            if (!enabled || key.generation() != generation) return null;
            var value = shard.retained.get(key);
            if (value == null) {
                value = shard.probation.get(key);
                if (value != null && value != SLAB_REJECTED && key.route != Route.PARTIAL_DIFFRACTION && value.length <= protectedCapacityPerShard) {
                    shard.probation.remove(key);
                    while (shard.protectedPairs + value.length > protectedCapacityPerShard) {
                        var oldest = shard.retained.pollFirstEntry();
                        shard.protectedPairs -= oldest.getValue().length;
                        shard.probation.put(oldest.getKey(), oldest.getValue());
                    }

                    shard.retained.put(temporary ? key.copy() : key, value);
                    shard.protectedPairs += value.length;
                    promotions.add(value.length);
                }
            }

            if (value != null && requiresGeometry(value)) value = null;
            if (value == null) {
                misses.add(key.pairCount());
                if (key.route == Route.DIFFRACTION) diffractionMisses.increment();
                if (key.route == Route.PARTIAL_DIFFRACTION) partialMisses.increment();
            } else {
                hits.add(key.pairCount());
                if (key.route == Route.DIFFRACTION) {
                    diffractionHits.increment();
                    if (value[0].jointFallback) diffractionFallbackHits.increment();
                }
                if (key.route == Route.PARTIAL_DIFFRACTION) partialHits.increment();
                if (value == SLAB_REJECTED) slabRejectionHits.increment();
            }
            return value;
        }
    }

    private static boolean requiresGeometry(Paths[] paths) {
        if (paths == SLAB_REJECTED) return false;
        if (paths.length == 1) return !paths[0].observed() && RawWaveTrace.current() != null;
        var group = RawWaveTrace.group();
        if (group == null) return false;
        for (int i = 0; i < paths.length; i++) if (group.trace(i) != null && !paths[i].observed()) return true;
        return false;
    }

    static boolean slabRejected(Paths[] paths) { return paths == SLAB_REJECTED; }

    void putSlabRejection(Key key) {
        if (key == null || key.route != Route.SPECTRAL || key.pairCount() != 1 || !enabled || key.generation() != generation) return;
        var shard = shard(key);
        synchronized (shard) {
            if (!enabled || key.generation() != generation) return;
            if (shard.slabAdmission == null) shard.slabAdmission = new int[1024];
            int hash = key.hashCode(), slot = ((hash ^ hash >>> 11) & (shard.slabAdmission.length / 2 - 1)) << 1;
            int tag = hash == 0 ? 1 : hash;
            if (shard.slabAdmission[slot] == tag) shard.slabAdmission[slot] = 0;
            else if (shard.slabAdmission[slot + 1] == tag) shard.slabAdmission[slot + 1] = 0;
            else {
                shard.slabAdmission[slot + 1] = shard.slabAdmission[slot];
                shard.slabAdmission[slot] = tag;
                return;
            }
            if (shard.probation.containsKey(key) || shard.retained.containsKey(key)) return;
            if (shard.pairs == capacityPerShard) {
                var oldest = shard.probation.firstEntry();
                if (oldest == null || oldest.getValue() != SLAB_REJECTED) return;
                shard.probation.pollFirstEntry();
                shard.pairs--;
                evictions.increment();
            }
            shard.probation.put(key, SLAB_REJECTED);
            shard.pairs++;
            slabRejectionsRecorded.increment();
        }
    }

    void putDiffraction(Key key, Paths path) {
        put(key, new Paths[]{path}, false);
    }

    void put(Key key, Paths[] paths) {
        put(key, paths, true);
    }

    private void put(Key key, Paths[] paths, boolean copy) {
        if (key == null || !enabled || key.generation() != generation || paths.length != key.pairCount() || paths.length == 0 || paths.length > capacityPerShard) return;
        long bytes = 0, dependencyBytes = 0;
        for (var path : paths) {
            if (path == null || path.values.length > MAX_ARRIVAL_VALUES || (key.route == Route.PARTIAL_DIFFRACTION) != (path.dependency != null)) return;
            bytes += (long) path.values.length * Double.BYTES;
            if (path.dependency != null) dependencyBytes += path.dependency.dependencyBytes();
        }

        var shard = shard(key);
        synchronized (shard) {
            if (!enabled || key.generation() != generation) return;
            if (shard.probation.containsKey(key) || shard.retained.containsKey(key)) {
                if (RawWaveTrace.current() == null && RawWaveTrace.group() == null) return;
                var existing = shard.retained.get(key);
                boolean retained = existing != null;
                if (!retained) existing = shard.probation.get(key);
                Paths[] upgraded = null;
                for (int i = 0; i < paths.length; i++) {
                    if (existing[i].observed() || !(paths[i] instanceof ObservedPaths observed) || !Arrays.equals(existing[i].values, observed.values) || existing[i].jointFallback != paths[i].jointFallback) continue;
                    if (existing[i].dependency != null && !existing[i].dependency.sameTrace(observed.dependency)) continue;
                    if (upgraded == null) upgraded = existing.clone();
                    upgraded[i] = new ObservedPaths(existing[i].values, existing[i].values.length / 3, existing[i].dependency, existing[i].jointFallback, observed.geometry);
                }
                if (upgraded != null) (retained ? shard.retained : shard.probation).put(key, upgraded);
                return;
            }
            if (dependencyBytes > MAX_DEPENDENCY_BYTES_PER_SHARD) return;
            while (shard.pairs + paths.length > capacityPerShard || shard.dependencyBytes + dependencyBytes > MAX_DEPENDENCY_BYTES_PER_SHARD) {
                if (key.route == Route.PARTIAL_DIFFRACTION) {
                    var oldest = shard.probation.firstEntry();
                    if (oldest == null || oldest.getKey().route != Route.PARTIAL_DIFFRACTION) return;
                }
                if (key.route == Route.DIFFRACTION && paths[0] == Paths.EMPTY && shard.pairs == capacityPerShard && (shard.emptyScanStores >= capacityPerShard * 4 || shard.protectedPairs == 0 && ++shard.emptyScanStores >= capacityPerShard * 4) && !admitEmptyDiffraction(shard, key)) return;
                var first = shard.probation.pollFirstEntry();
                if (first == null) {
                    first = shard.retained.pollFirstEntry();
                    shard.protectedPairs -= first.getValue().length;
                }

                var removed = first.getValue();
                shard.pairs -= removed.length;
                if (first.getKey().route == Route.PARTIAL_DIFFRACTION) shard.partialPairs -= removed.length;
                for (var path : removed) {
                    shard.arrivalBytes -= (long) path.values.length * Double.BYTES;
                    if (path.dependency != null) shard.dependencyBytes -= path.dependency.dependencyBytes();
                }
                evictions.add(removed.length);
            }
            shard.probation.put(key, copy ? paths.clone() : paths);
            shard.pairs += paths.length;
            shard.arrivalBytes += bytes;
            shard.dependencyBytes += dependencyBytes;
            if (key.route == Route.DIFFRACTION) {
                diffractionStores.increment();
                if (paths[0].jointFallback) diffractionFallbackStores.increment();
            }
            if (key.route == Route.PARTIAL_DIFFRACTION) {
                partialStores.increment();
                shard.partialPairs += paths.length;
            }
        }
    }

    private boolean admitEmptyDiffraction(Shard shard, Key key) {
        var oldest = shard.probation.firstEntry();
        if (oldest == null || oldest.getKey().route != Route.DIFFRACTION || oldest.getValue()[0] != Paths.EMPTY || !Objects.equals(oldest.getKey().scope, key.scope)) {
            shard.emptyScanStores = 0;
            shard.emptyAdmission = null;
            return true;
        }
        if (shard.emptyAdmission == null) shard.emptyAdmission = new int[4096];
        int hash = key.hashCode(), slot = ((hash ^ hash >>> 11) & (shard.emptyAdmission.length / 2 - 1)) << 1;
        int tag = hash == 0 ? 1 : hash;
        if (shard.emptyAdmission[slot] == tag || shard.emptyAdmission[slot + 1] == tag) return true;
        shard.emptyAdmission[slot + 1] = shard.emptyAdmission[slot];
        shard.emptyAdmission[slot] = tag;
        shard.diffractionScanBypasses++;
        return false;
    }

    boolean enabled() { return enabled; }

    void recordTopology(boolean hit, boolean eviction) {
        if (hit) topologyHits.increment();
        else topologyMisses.increment();
        if (eviction) topologyEvictions.increment();
    }

    void recordSpectralReuse(boolean ship) {
        spectralReuses.increment();
        if (ship) shipSpectralReuses.increment();
    }

    void setEnabled(boolean enabled) { this.enabled = enabled; }

    void clear() {
        generation = new Object();
        for (var shard : shards) synchronized (shard) {
            shard.probation.clear();
            shard.retained.clear();
            shard.pairs = 0;
            shard.protectedPairs = shard.partialPairs = shard.emptyScanStores = 0;
            shard.arrivalBytes = shard.dependencyBytes = 0;
            shard.slabAdmission = shard.partialAdmission = shard.fallbackAdmission = shard.emptyAdmission = null;
        }
    }

    String summary() {
        int pairs = 0, protectedPairs = 0, partialPairs = 0;
        long arrivalBytes = 0, dependencyBytes = 0, diffractionScanBypasses = 0;
        for (var shard : shards) synchronized (shard) {
            pairs += shard.pairs;
            protectedPairs += shard.protectedPairs;
            partialPairs += shard.partialPairs;
            arrivalBytes += shard.arrivalBytes;
            dependencyBytes += shard.dependencyBytes;
            diffractionScanBypasses += shard.diffractionScanBypasses;
        }
        return "hits=" + hits.sum() + " misses=" + misses.sum() + " evictions=" + evictions.sum() + " retainedPairs=" + pairs + " capacity=" + capacityPerShard * SHARDS + " protectedPairs=" + protectedPairs + " promotions=" + promotions.sum() + " retainedArrivalBytes=" + arrivalBytes + " maxArrivalBytes=" + (long) capacityPerShard * SHARDS * MAX_ARRIVAL_VALUES * Double.BYTES + " slabRejectionHits=" + slabRejectionHits.sum() + " slabRejectionsRecorded=" + slabRejectionsRecorded.sum() + " diffractionHits=" + diffractionHits.sum() + " diffractionMisses=" + diffractionMisses.sum() + " diffractionStores=" + diffractionStores.sum() + " diffractionFallbackBypasses=" + diffractionFallbackBypasses.sum() + " diffractionFallbackDeferred=" + diffractionFallbackDeferred.sum() + " diffractionFallbackStores=" + diffractionFallbackStores.sum() + " diffractionFallbackHits=" + diffractionFallbackHits.sum() + " diffractionIncomplete=" + diffractionIncomplete.sum() + " diffractionUnrepresentable=" + diffractionUnrepresentable.sum() + " partialDiffractionRetained=" + partialPairs + " partialDependencyBytes=" + dependencyBytes + " maxPartialDependencyBytes=" + MAX_DEPENDENCY_BYTES_PER_SHARD * SHARDS + " partialDiffractionHits=" + partialHits.sum() + " partialDiffractionMisses=" + partialMisses.sum() + " partialDiffractionReplays=" + partialReplays.sum() + " partialDiffractionStores=" + partialStores.sum() + " movingTopologyHits=" + topologyHits.sum() + " movingTopologyMisses=" + topologyMisses.sum() + " movingTopologyEvictions=" + topologyEvictions.sum() + " movingSpectralReuses=" + spectralReuses.sum() + " movingShipSpectralReuses=" + shipSpectralReuses.sum() + " diffractionScanBypasses=" + diffractionScanBypasses;
    }

    static class Paths {
        private static final Paths EMPTY = new Paths(new double[0], 0);
        private static final Paths EMPTY_FALLBACK = new Paths(new double[0], 0, null, true);
        final double[] values;
        final WaveDependencyBounds dependency;
        private final boolean jointFallback;

        static Paths of(double[] values, int size) { return size == 0 ? EMPTY : new Paths(values, size); }

        static Paths of(double[] values, int size, RawWaveTrace.Geometry[] geometry) {
            return size == 0 || geometry == null ? of(values, size) : new ObservedPaths(values, size, null, false, geometry);
        }

        static Paths ofDiffraction(double[] values, int size, boolean fallback, RawWaveTrace.Geometry[] geometry) {
            return size == 0 || geometry == null ? ofDiffraction(values, size, fallback) : new ObservedPaths(values, size, null, fallback, geometry);
        }

        static Paths ofDependency(double[] values, int size, WaveDependencyBounds dependency, RawWaveTrace.Geometry[] geometry) {
            return geometry == null ? new Paths(values, size, dependency) : new ObservedPaths(values, size, dependency, false, geometry);
        }

        static Paths ofDiffraction(double[] values, int size, boolean fallback) {
            return fallback ? size == 0 ? EMPTY_FALLBACK : new Paths(values, size, null, true) : of(values, size);
        }

        Paths(double[] values, int size) {
            this(values, size, null);
        }

        Paths(double[] values, int size, WaveDependencyBounds dependency) {
            this(values, size, dependency, false);
        }

        private Paths(double[] values, int size, WaveDependencyBounds dependency, boolean jointFallback) {
            this.values = Arrays.copyOf(values, size * 3);
            this.dependency = dependency;
            this.jointFallback = jointFallback;
        }

        boolean observed() { return values.length == 0; }

        void visit(double frequency, double phase, WaveReceptionReflection.Capture.SpectralComponent consumer) {
            for (int i = 0; i < values.length; i += 3) consumer.accept(frequency, values[i], values[i + 1], phase + values[i + 2]);
        }

        void restoreDiffraction(double frequency, WaveArrivalSelection selection) {
            selection.profileJointFallback = jointFallback;
            if (values.length < 9) replay(frequency, selection);
            else selection.restoreStationary(values, frequency);
        }

        void replay(double frequency, WaveArrivalSelection selection) {
            for (int i = 0; i < values.length; i += 3) selection.acceptSpectral(frequency, values[i], values[i + 1], values[i + 2]);
        }

        void addTo(WaveMultipathMath.Accumulator accumulator, double frequency, double phase) {
            for (int i = 0; i < values.length; i += 3) accumulator.add(values[i], frequency, values[i + 1], phase + values[i + 2]);
        }
    }

    private static final class ObservedPaths extends Paths {
        private final RawWaveTrace.Geometry[] geometry;

        private ObservedPaths(double[] values, int size, WaveDependencyBounds dependency, boolean fallback, RawWaveTrace.Geometry[] geometry) {
            super(values, size, dependency, fallback);
            this.geometry = geometry;
        }

        @Override
        boolean observed() { return true; }

        @Override
        void visit(double frequency, double phase, WaveReceptionReflection.Capture.SpectralComponent consumer) {
            var raw = RawWaveTrace.current();
            if (raw == null) { super.visit(frequency, phase, consumer); return; }
            for (int i = 0; i < values.length; i += 3) {
                raw.offer(geometry[i / 3], frequency, values[i], values[i + 1], phase + values[i + 2]);
                consumer.accept(frequency, values[i], values[i + 1], phase + values[i + 2]);
            }
        }

        @Override
        void restoreDiffraction(double frequency, WaveArrivalSelection selection) {
            super.restoreDiffraction(frequency, selection);
            if (values.length >= 9) selection.restoreRaw(geometry);
        }

        @Override
        void replay(double frequency, WaveArrivalSelection selection) {
            var raw = !selection.observingRaw() ? null : RawWaveTrace.current();
            if (raw == null) { super.replay(frequency, selection); return; }
            for (int i = 0; i < values.length; i += 3) {
                raw.offer(geometry[i / 3], frequency, values[i], values[i + 1], values[i + 2]);
                selection.acceptSpectral(frequency, values[i], values[i + 1], values[i + 2]);
            }
        }

        @Override
        void addTo(WaveMultipathMath.Accumulator accumulator, double frequency, double phase) {
            var raw = RawWaveTrace.current();
            if (raw != null) for (int i = 0; i < values.length; i += 3) raw.offer(geometry[i / 3], frequency, values[i], values[i + 1], phase + values[i + 2]);
            super.addTo(accumulator, frequency, phase);
        }
    }

}
