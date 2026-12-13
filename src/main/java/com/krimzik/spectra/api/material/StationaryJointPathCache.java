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
    private final Shard[] shards = new Shard[SHARDS];
    private final int capacityPerShard, protectedCapacityPerShard;
    private final LongAdder promotions = new LongAdder();
    private final LongAdder hits = new LongAdder(), misses = new LongAdder(), evictions = new LongAdder();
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
        int pairs, protectedPairs;
        long arrivalBytes;
    }

    enum Route { SCALAR, BATCH, GROUPED_BATCH, SPECTRAL }

    static final class Key {
        private final Object generation, scope;
        private final Vec3 source;
        private final List<Vec3> receivers;
        private final double frequency, speed, amplitude;
        private final boolean boundaryTransmission;
        private final int maxPaths, maxBounces;
        private final Route route;
        private final int hash;

        Key(Object generation, Object scope, Vec3 source, List<Vec3> receivers, double frequency, double speed, double amplitude, boolean boundaryTransmission, int maxPaths, int maxBounces, Route route) {
            this.generation = generation;
            this.scope = scope;
            this.source = source;
            this.receivers = receivers;
            this.frequency = frequency;
            this.speed = speed;
            this.amplitude = amplitude;
            this.boundaryTransmission = boundaryTransmission;
            this.maxPaths = maxPaths;
            this.maxBounces = maxBounces;
            this.route = route;
            int h = generation.hashCode();
            h = 31 * h + scope.hashCode();
            h = 31 * h + Objects.hashCode(source);
            h = 31 * h + receivers.hashCode();
            h = 31 * h + Double.hashCode(frequency);
            h = 31 * h + Double.hashCode(speed);
            h = 31 * h + Double.hashCode(amplitude);
            h = 31 * h + Boolean.hashCode(boundaryTransmission);
            h = 31 * h + maxPaths;
            h = 31 * h + maxBounces;
            hash = 31 * h + Objects.hashCode(route);
        }

        Object generation() { return generation; }
        List<Vec3> receivers() { return receivers; }

        @Override
        public int hashCode() { return hash; }

        @Override
        public boolean equals(Object other) {
            return this == other || other instanceof Key k && hash == k.hash && generation == k.generation && Objects.equals(scope, k.scope) && Objects.equals(source, k.source) && receivers.equals(k.receivers) && Double.doubleToLongBits(frequency) == Double.doubleToLongBits(k.frequency) && Double.doubleToLongBits(speed) == Double.doubleToLongBits(k.speed) && Double.doubleToLongBits(amplitude) == Double.doubleToLongBits(k.amplitude) && boundaryTransmission == k.boundaryTransmission && maxPaths == k.maxPaths && maxBounces == k.maxBounces && route == k.route;
        }
    }

    Key key(Object scope, Vec3 source, List<Vec3> receivers, double frequency, double speed, double amplitude, boolean boundaryTransmission, int maxPaths, int maxBounces, Route route) {
        return enabled && scope != null ? new Key(generation, scope, source, List.copyOf(receivers), frequency, speed, amplitude, boundaryTransmission, maxPaths, maxBounces, route) : null;
    }

    private Shard shard(Key key) {
        int hash = key.hashCode();
        return shards[(hash ^ hash >>> 16) & (SHARDS - 1)];
    }

    Paths[] get(Key key) {
        if (key == null || !enabled || key.generation() != generation) return null;
        var shard = shard(key);
        synchronized (shard) {
            if (!enabled || key.generation() != generation) return null;
            var value = shard.retained.get(key);
            if (value == null) {
                value = shard.probation.get(key);
                if (value != null && value.length <= protectedCapacityPerShard) {
                    shard.probation.remove(key);
                    while (shard.protectedPairs + value.length > protectedCapacityPerShard) {
                        var oldest = shard.retained.pollFirstEntry();
                        shard.protectedPairs -= oldest.getValue().length;
                        shard.probation.put(oldest.getKey(), oldest.getValue());
                    }

                    shard.retained.put(key, value);
                    shard.protectedPairs += value.length;
                    promotions.add(value.length);
                }
            }

            if (value == null) misses.add(key.receivers().size());
            else hits.add(key.receivers().size());
            return value;
        }
    }

    void put(Key key, Paths[] paths) {
        if (key == null || !enabled || key.generation() != generation || paths.length != key.receivers().size() || paths.length == 0 || paths.length > capacityPerShard) return;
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
        return "hits=" + hits.sum() + " misses=" + misses.sum() + " evictions=" + evictions.sum() + " retainedPairs=" + pairs + " capacity=" + capacityPerShard * SHARDS + " protectedPairs=" + protectedPairs + " promotions=" + promotions.sum() + " retainedArrivalBytes=" + arrivalBytes + " maxArrivalBytes=" + (long) capacityPerShard * SHARDS * MAX_ARRIVAL_VALUES * Double.BYTES + " movingTopologyHits=" + topologyHits.sum() + " movingTopologyMisses=" + topologyMisses.sum() + " movingTopologyEvictions=" + topologyEvictions.sum() + " movingSpectralReuses=" + spectralReuses.sum() + " movingShipSpectralReuses=" + shipSpectralReuses.sum();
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

        void addTo(WaveMultipathMath.Accumulator accumulator, double frequency, double phase) {
            for (int i = 0; i < values.length; i += 3) accumulator.add(values[i], frequency, values[i + 1], phase + values[i + 2]);
        }
    }
}
