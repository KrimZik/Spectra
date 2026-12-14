package com.krimzik.spectra.api.material;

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
    private static final Paths[] SLAB_REJECTED = {Paths.of(new double[0], 0)};
    private final Shard[] shards = new Shard[SHARDS];
    private final int capacityPerShard, protectedCapacityPerShard;
    private final LongAdder promotions = new LongAdder();
    private final LongAdder slabRejectionHits = new LongAdder(), slabRejectionsRecorded = new LongAdder();
    private final LongAdder hits = new LongAdder(), misses = new LongAdder(), evictions = new LongAdder();
    private final LongAdder diffractionHits = new LongAdder(), diffractionMisses = new LongAdder();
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
        int[] slabAdmission;
        int pairs, protectedPairs;
        long arrivalBytes;
    }

    enum Route { SCALAR, BATCH, GROUPED_BATCH, SPECTRAL, DIFFRACTION }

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
                if (value != null && value != SLAB_REJECTED && value.length <= protectedCapacityPerShard) {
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

            if (value == null) {
                misses.add(key.pairCount());
                if (key.route == Route.DIFFRACTION) diffractionMisses.increment();
            } else {
                hits.add(key.pairCount());
                if (key.route == Route.DIFFRACTION) diffractionHits.increment();
                if (value == SLAB_REJECTED) slabRejectionHits.increment();
            }
            return value;
        }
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

    void put(Key key, Paths[] paths) {
        if (key == null || !enabled || key.generation() != generation || paths.length != key.pairCount() || paths.length == 0 || paths.length > capacityPerShard) return;
        long bytes = 0;
        for (var path : paths) {
            if (path == null || path.values.length > MAX_ARRIVAL_VALUES) return;
            bytes += (long) path.values.length * Double.BYTES;
        }

        var shard = shard(key);
        synchronized (shard) {
            if (!enabled || key.generation() != generation || shard.probation.containsKey(key) || shard.retained.containsKey(key)) return;
            while (shard.pairs + paths.length > capacityPerShard) {
                var first = shard.probation.pollFirstEntry();
                if (first == null) {
                    first = shard.retained.pollFirstEntry();
                    shard.protectedPairs -= first.getValue().length;
                }

                var removed = first.getValue();
                shard.pairs -= removed.length;
                for (var path : removed) shard.arrivalBytes -= (long) path.values.length * Double.BYTES;
                evictions.add(removed.length);
            }
            shard.probation.put(key, paths.clone());
            shard.pairs += paths.length;
            shard.arrivalBytes += bytes;
        }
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
            shard.protectedPairs = 0;
            shard.arrivalBytes = 0;
            shard.slabAdmission = null;
        }
    }

    String summary() {
        int pairs = 0, protectedPairs = 0;
        long arrivalBytes = 0;
        for (var shard : shards) synchronized (shard) {
            pairs += shard.pairs;
            protectedPairs += shard.protectedPairs;
            arrivalBytes += shard.arrivalBytes;
        }
        return "hits=" + hits.sum() + " misses=" + misses.sum() + " evictions=" + evictions.sum() + " retainedPairs=" + pairs + " capacity=" + capacityPerShard * SHARDS + " protectedPairs=" + protectedPairs + " promotions=" + promotions.sum() + " retainedArrivalBytes=" + arrivalBytes + " maxArrivalBytes=" + (long) capacityPerShard * SHARDS * MAX_ARRIVAL_VALUES * Double.BYTES + " slabRejectionHits=" + slabRejectionHits.sum() + " slabRejectionsRecorded=" + slabRejectionsRecorded.sum() + " diffractionHits=" + diffractionHits.sum() + " diffractionMisses=" + diffractionMisses.sum() + " movingTopologyHits=" + topologyHits.sum() + " movingTopologyMisses=" + topologyMisses.sum() + " movingTopologyEvictions=" + topologyEvictions.sum() + " movingSpectralReuses=" + spectralReuses.sum() + " movingShipSpectralReuses=" + shipSpectralReuses.sum();
    }

    static final class Paths {
        private static final Paths EMPTY = new Paths(new double[0], 0);
        private final double[] values;

        static Paths of(double[] values, int size) { return size == 0 ? EMPTY : new Paths(values, size); }

        Paths(double[] values, int size) {
            this.values = Arrays.copyOf(values, size * 3);
        }

        void visit(double frequency, double phase, WaveReceptionReflection.Capture.SpectralComponent consumer) {
            for (int i = 0; i < values.length; i += 3) consumer.accept(frequency, values[i], values[i + 1], phase + values[i + 2]);
        }

        void replay(double frequency, WaveArrivalSelection selection) {
            for (int i = 0; i < values.length; i += 3) selection.acceptSpectral(frequency, values[i], values[i + 1], values[i + 2]);
        }

        void addTo(WaveMultipathMath.Accumulator accumulator, double frequency, double phase) {
            for (int i = 0; i < values.length; i += 3) accumulator.add(values[i], frequency, values[i + 1], phase + values[i + 2]);
        }
    }
}