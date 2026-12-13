package com.krimzik.spectra.api.material;

import com.krimzik.spectra.math.WaveMultipathMath;
import net.minecraft.world.phys.Vec3;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.concurrent.atomic.LongAdder;

final class StationaryJointPathCache {
    private static final int SHARDS = 32;
    private static final int CAPACITY = 65536;
    private final Shard[] shards = new Shard[SHARDS];
    private final int capacityPerShard;
    private final LongAdder hits = new LongAdder(), misses = new LongAdder(), evictions = new LongAdder();
    private volatile boolean enabled = true;
    private volatile Object generation = new Object();

    StationaryJointPathCache() { this(CAPACITY); }

    StationaryJointPathCache(int capacity) {
        if (capacity < SHARDS || capacity > CAPACITY || capacity % SHARDS != 0) throw new IllegalArgumentException("Invalid joint cache capacity");
        capacityPerShard = capacity / SHARDS;
        for (int i = 0; i < SHARDS; i++) shards[i] = new Shard();
    }

    private static final class Shard {
        final LinkedHashMap<Key, Paths[]> entries = new LinkedHashMap<>(16, 0.75f, true);
        int pairs;
    }

    enum Route { SCALAR, BATCH, GROUPED_BATCH, SPECTRAL }

    record Key(Object generation, Object scope, Vec3 source, List<Vec3> receivers, double frequency, double speed, double amplitude, boolean boundaryTransmission, int maxPaths, int maxBounces, Route route) {}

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
            var value = shard.entries.get(key);
            if (value == null) misses.add(key.receivers().size());
            else hits.add(key.receivers().size());
            return value;
        }
    }

    void put(Key key, Paths[] paths) {
        if (key == null || !enabled || key.generation() != generation || paths.length != key.receivers().size() || paths.length > capacityPerShard) return;
        for (var path : paths) if (path == null) return;
        var shard = shard(key);
        synchronized (shard) {
            if (!enabled || key.generation() != generation || shard.entries.containsKey(key)) return;
            while (shard.pairs + paths.length > capacityPerShard) {
                var first = shard.entries.pollFirstEntry();
                shard.pairs -= first.getValue().length;
                evictions.add(first.getValue().length);
            }
            shard.entries.put(key, paths.clone());
            shard.pairs += paths.length;
        }
    }

    void setEnabled(boolean enabled) { this.enabled = enabled; }

    void clear() {
        generation = new Object();
        for (var shard : shards) synchronized (shard) {
            shard.entries.clear();
            shard.pairs = 0;
        }
    }

    String summary() {
        int pairs = 0;
        for (var shard : shards) synchronized (shard) { pairs += shard.pairs; }
        return "hits=" + hits.sum() + " misses=" + misses.sum() + " evictions=" + evictions.sum() + " retainedPairs=" + pairs + " capacity=" + capacityPerShard * SHARDS;
    }

    static final class Paths {
        private final double[] values;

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