package com.krimzik.spectra.math;

import com.krimzik.spectra.api.RawWaveTrace;

import org.jetbrains.annotations.ApiStatus;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.Supplier;

@ApiStatus.Internal
public final class StationaryReflectionCache {
    private static final int SHARDS = 64;
    public static final int MAX_ENTRIES = 131072;
    public static final int MAX_GEOMETRY_ENTRIES = 16384;
    private static final int ADMISSION_SLOTS = 512;
    public static final int MAX_EMPTY_GEOMETRY_ENTRIES = 65536;
    private final int capacity;
    private static final double[] EMPTY = new double[0];
    private static final Paths EMPTY_PATHS = new Paths(EMPTY);
    private volatile boolean enabled = true;
    private volatile boolean geometryEnabled = true;

    public boolean enabled() { return enabled; }

    public void setEnabled(boolean enabled) { this.enabled = enabled; }

    public void setGeometryEnabled(boolean enabled) { geometryEnabled = enabled; }

    private final Shard[] shards = new Shard[SHARDS];
    private final AtomicInteger entryCount = new AtomicInteger(), geometryCount = new AtomicInteger(), emptyGeometryCount = new AtomicInteger();
    private final AtomicLong generation = new AtomicLong();
    private final LongAdder hits = new LongAdder(), misses = new LongAdder(), evictions = new LongAdder();
    private final LongAdder promotions = new LongAdder(), bypasses = new LongAdder();
    private final LongAdder geometryHits = new LongAdder(), geometryRejected = new LongAdder(), geometryReused = new LongAdder(), geometryRecorded = new LongAdder();
    private final LongAdder geometryEmptyHits = new LongAdder(), geometryEmptyRecorded = new LongAdder(), geometryUnresolvedSkips = new LongAdder();

    private static final class Key {
        Object scope, lossKey;
        double tx, ty, tz, rx, ry, rz, amplitude;
        int maxPaths, maxBounces, hash;

        Key set(Object scope, WavePathGeometry.Point transmitter, WavePathGeometry.Point receiver, double amplitude, int maxPaths, int maxBounces, Object lossKey) {
            this.scope = scope;
            tx = transmitter.x(); ty = transmitter.y(); tz = transmitter.z();
            rx = receiver.x(); ry = receiver.y(); rz = receiver.z();
            this.amplitude = amplitude; this.maxPaths = maxPaths; this.maxBounces = maxBounces; this.lossKey = lossKey;
            long h = (long) scope.hashCode() * 0x9e3779b97f4a7c15L + lossKey.hashCode();
            h ^= Double.doubleToLongBits(tx) * 0x632be59bd9b4e019L;
            h ^= Long.rotateLeft(Double.doubleToLongBits(ty) * 0x94d049bb133111ebL, 11);
            h ^= Long.rotateLeft(Double.doubleToLongBits(tz) * 0x9e3779b97f4a7c15L, 23);
            h ^= Long.rotateLeft(Double.doubleToLongBits(rx) * 0xd1b54a32d192ed03L, 7);
            h ^= Long.rotateLeft(Double.doubleToLongBits(ry) * 0xdb4f0b9175ae2165L, 19);
            h ^= Long.rotateLeft(Double.doubleToLongBits(rz) * 0xbb67ae8584caa73bL, 31);
            h = mix(h ^ Double.doubleToLongBits(amplitude) ^ (maxPaths * 31L + maxBounces));
            hash = (int) (h ^ h >>> 32);
            return this;
        }

        private static long mix(long x) {
            x = (x ^ (x >>> 30)) * 0xbf58476d1ce4e5b9L;
            x = (x ^ (x >>> 27)) * 0x94d049bb133111ebL;
            return x ^ (x >>> 31);
        }

        Key copy() {
            var k = new Key();
            k.scope = scope; k.lossKey = lossKey; k.tx = tx; k.ty = ty; k.tz = tz;
            k.rx = rx; k.ry = ry; k.rz = rz; k.amplitude = amplitude;
            k.maxPaths = maxPaths; k.maxBounces = maxBounces; k.hash = hash;
            return k;
        }
        void release() { scope = lossKey = null; }
        @Override public int hashCode() { return hash; }
        @Override public boolean equals(Object other) {
            return other instanceof Key k && hash == k.hash && maxPaths == k.maxPaths && maxBounces == k.maxBounces
                    && Double.doubleToLongBits(amplitude) == Double.doubleToLongBits(k.amplitude)
                    && scope.equals(k.scope) && lossKey.equals(k.lossKey)
                    && Double.compare(tx, k.tx) == 0 && Double.compare(ty, k.ty) == 0 && Double.compare(tz, k.tz) == 0
                    && Double.compare(rx, k.rx) == 0 && Double.compare(ry, k.ry) == 0 && Double.compare(rz, k.rz) == 0;
        }
    }

    private static final ThreadLocal<Key> LOOKUP = ThreadLocal.withInitial(Key::new);

    private record GeometryKey(Object scope, double tx, double ty, double tz, double rx, double ry, double rz, int maxBounces) {
        GeometryKey(Object scope, WavePathGeometry.Point transmitter, WavePathGeometry.Point receiver, int maxBounces) {
            this(scope, transmitter.x(), transmitter.y(), transmitter.z(), receiver.x(), receiver.y(), receiver.z(), maxBounces);
        }
    }

    private static final class Shard {
        final LinkedHashMap<Key, Paths> probation = new LinkedHashMap<>();
        final LinkedHashMap<Key, Paths> retained = new LinkedHashMap<>(16, 0.75f, true);
        final LinkedHashMap<GeometryKey, ReflectionGeometryTrace> geometries = new LinkedHashMap<>(16, 0.75f, true);
        final LinkedHashMap<GeometryKey, ReflectionGeometryTrace> emptyGeometries = new LinkedHashMap<>(16, 0.75f, true);
        final long[] unresolvedGeometry = new long[2048];
        final long[] recentGeometryMisses = new long[ADMISSION_SLOTS];

        long unresolvedTag(GeometryKey key, WavePathSolver.PreparedSurfaces surfaces) {
            return (Integer.toUnsignedLong(key.hashCode()) << 32 | Integer.toUnsignedLong(System.identityHashCode(surfaces))) ^ 0x9e3779b97f4a7c15L;
        }

        int unresolvedSlot(long tag) { return (int) (tag ^ (tag >>> 32) ^ (tag >>> 11)) & (unresolvedGeometry.length - 1); }
        boolean unresolved(GeometryKey key, WavePathSolver.PreparedSurfaces surfaces) {
            long tag = unresolvedTag(key, surfaces);
            return tag != 0 && unresolvedGeometry[unresolvedSlot(tag)] == tag;
        }
        void rememberUnresolved(GeometryKey key, WavePathSolver.PreparedSurfaces surfaces) {
            long tag = unresolvedTag(key, surfaces);
            unresolvedGeometry[unresolvedSlot(tag)] = tag;
        }
        final long[] recentMisses = new long[ADMISSION_SLOTS];

        boolean repeatedMiss(int hash) { return repeated(hash, recentMisses); }

        boolean repeatedGeometryMiss(int hash) { return repeated(hash, recentGeometryMisses); }

        private boolean repeated(int hash, long[] history) {
            int mixed = hash ^ (hash >>> 16);
            int slot = (mixed >>> 6) & (ADMISSION_SLOTS - 1);
            long tag = Integer.toUnsignedLong(hash) + 1L;
            boolean repeated = history[slot] == tag;
            history[slot] = repeated ? 0L : tag;
            return repeated;
        }

        Paths find(Key key, LongAdder promotions, boolean temporary) {
            var found = retained.get(key);
            if (found != null) return found;
            found = probation.remove(key);
            if (found == null) return null;
            retained.put(temporary ? key.copy() : key, found);
            promotions.increment();
            return found;
        }
    }

    public record Stats(long hits, long misses, long evictions, int entries, long promotions, long bypasses, int protectedEntries, long geometryHits, long geometryRejected, long geometryReused, long geometryRecorded, int geometryEntries, long geometryEmptyHits, long geometryEmptyRecorded, int geometryEmptyEntries, long geometryUnresolvedSkips) {
        public Stats since(Stats before) {
            return new Stats(hits - before.hits, misses - before.misses, evictions - before.evictions, entries, promotions - before.promotions, bypasses - before.bypasses, protectedEntries, geometryHits - before.geometryHits, geometryRejected - before.geometryRejected, geometryReused - before.geometryReused, geometryRecorded - before.geometryRecorded, geometryEntries, geometryEmptyHits - before.geometryEmptyHits, geometryEmptyRecorded - before.geometryEmptyRecorded, geometryEmptyEntries, geometryUnresolvedSkips - before.geometryUnresolvedSkips);
        }

        public String summary() {
            return "hits=" + hits + " misses=" + misses + " evictions=" + evictions + " entries=" + entries
                    + " promotions=" + promotions + " bypasses=" + bypasses + " protectedEntries=" + protectedEntries
                    + " geometryHits=" + geometryHits + " geometryRejected=" + geometryRejected + " geometryReused=" + geometryReused
                    + " geometryRecorded=" + geometryRecorded + " geometryEntries=" + geometryEntries
                    + " geometryEmptyHits=" + geometryEmptyHits + " geometryEmptyRecorded=" + geometryEmptyRecorded
                    + " geometryEmptyEntries=" + geometryEmptyEntries + " geometryUnresolvedSkips=" + geometryUnresolvedSkips;
        }
    }

    private boolean reserve() { return reserve(entryCount, capacity); }

    private static boolean reserve(AtomicInteger counter, int capacity) {
        int size;
        do {
            size = counter.get();
            if (size >= capacity) return false;
        } while (!counter.compareAndSet(size, size + 1));
        return true;
    }

    public static class Paths {
        final double[] values;

        private Paths(double[] values) { this.values = values; }

        public int size() { return values.length / 3; }

        boolean observed() { return values.length == 0; }

        public void forEach(double speed, double phase, Arrival consumer) {
            for (int i = 0; i < values.length; i += 3)
                consumer.accept(values[i], values[i + 1] / speed, phase + values[i + 2]);
        }

        public WavePathSolver.Result combine(double frequency, double speed, double phase, double directAmplitude, double directDelay) {
            var accumulator = new WaveMultipathMath.Accumulator();
            if (Double.isFinite(directAmplitude) && directAmplitude > 0.0)
                accumulator.add(directAmplitude, frequency, directDelay, phase);
            for (int i = 0; i < values.length; i += 3)
                accumulator.add(values[i], frequency, values[i + 1] / speed, phase + values[i + 2]);
            var result = accumulator.result();
            return new WavePathSolver.Result(result.amplitude(), result.phaseRadians(), result.power(), result.paths());
        }
    }

    private static final class ObservedPaths extends Paths {
        private final RawWaveTrace.Geometry[] geometry;

        private ObservedPaths(double[] values, RawWaveTrace.Geometry[] geometry) {
            super(values);
            this.geometry = geometry;
        }

        @Override
        boolean observed() { return true; }

        @Override
        public void forEach(double speed, double phase, Arrival consumer) {
            var raw = RawWaveTrace.current();
            if (raw == null) {
                super.forEach(speed, phase, consumer);
                return;
            }
            for (int i = 0; i < values.length; i += 3) {
                raw.offer(geometry[i / 3], raw.sampleHz(), values[i], values[i + 1] / speed, phase + values[i + 2]);
                consumer.accept(values[i], values[i + 1] / speed, phase + values[i + 2]);
            }
        }

        @Override
        public WavePathSolver.Result combine(double frequency, double speed, double phase, double directAmplitude, double directDelay) {
            var raw = RawWaveTrace.current();
            if (raw != null) for (int i = 0; i < values.length; i += 3) raw.offer(geometry[i / 3], frequency, values[i], values[i + 1] / speed, phase + values[i + 2]);
            return super.combine(frequency, speed, phase, directAmplitude, directDelay);
        }
    }

    @FunctionalInterface
    public interface Arrival {
        void accept(double amplitude, double delay, double phase);
    }

    public StationaryReflectionCache() { this(MAX_ENTRIES); }

    StationaryReflectionCache(int capacity) {
        if (capacity < SHARDS || capacity > MAX_ENTRIES) throw new IllegalArgumentException("Invalid reflection cache capacity");
        this.capacity = capacity;
        for (int i = 0; i < shards.length; i++) shards[i] = new Shard();
    }

    public Paths resolve(Object scope, WavePathGeometry.Point transmitter, WavePathGeometry.Point receiver, double amplitude, int maxPaths, int maxBounces, Object lossKey, WavePathSolver.PreparedSurfaces surfaces, Supplier<WavePathSolver.PathTransmission> transmission) {
        return resolve(scope, transmitter, receiver, amplitude, maxPaths, maxBounces, lossKey, surfaces, transmission, true);
    }

    public Paths resolve(Object scope, WavePathGeometry.Point transmitter, WavePathGeometry.Point receiver, double amplitude, int maxPaths, int maxBounces, Object lossKey, WavePathSolver.PreparedSurfaces surfaces, Supplier<WavePathSolver.PathTransmission> transmission, boolean reuseGeometry) {
        long capturedGeneration = generation.get();
        Key key;
        int hash;
        Shard shard;
        var probe = LOOKUP.get().set(Objects.requireNonNull(scope), transmitter, receiver, amplitude, maxPaths, maxBounces, Objects.requireNonNull(lossKey));
        try {
            hash = probe.hashCode();
            shard = shards[(hash ^ (hash >>> 16)) & (SHARDS - 1)];
            synchronized (shard) {
                var found = shard.find(probe, promotions, true);
                if (found != null && (found.observed() || RawWaveTrace.current() == null)) {
                    hits.increment();
                    return found;
                }
            }
            key = probe.copy();
        } finally {
            probe.release();
        }
        misses.increment();
        double[] values = new double[(maxPaths - 1) * 3];
        int[] count = {0};
        WavePathSolver.DepthArrivalConsumer arrivals = (depth, received, distance, inversion) -> {
            if (depth == 0) return;
            int i = count[0];
            values[i] = received;
            values[i + 1] = distance;
            values[i + 2] = inversion;
            count[0] += 3;
        };
        GeometryKey geometryKey = null;
        Shard geometryShard = null;
        ReflectionGeometryTrace trace = null;
        boolean recording = false, replaceGeometry = false;
        if (geometryEnabled && reuseGeometry && maxBounces == 3 && maxPaths >= 4 && amplitude > 0.0 && surfaces.supportsGeometryTrace()) {
            geometryKey = new GeometryKey(scope, transmitter, receiver, maxBounces);
            int geometryHash = geometryKey.hashCode();
            geometryShard = shards[(geometryHash ^ (geometryHash >>> 16)) & (SHARDS - 1)];
            boolean compact = surfaces.planeCount() <= 16;
            var entries = compact ? geometryShard.emptyGeometries : geometryShard.geometries;
            var counter = compact ? emptyGeometryCount : geometryCount;
            int limit = compact ? MAX_EMPTY_GEOMETRY_ENTRIES : MAX_GEOMETRY_ENTRIES;
            synchronized (geometryShard) {
                var existing = entries.get(geometryKey);
                if (existing != null && !existing.matches(surfaces)) {
                    entries.remove(geometryKey);
                    counter.decrementAndGet();
                    existing = null;
                }
                if (existing != null) {
                    trace = existing.provesEmpty() ? existing : existing.reader();
                    geometryHits.increment();
                } else if (compact && geometryShard.unresolved(geometryKey, surfaces)) {
                    geometryUnresolvedSkips.increment();
                } else if (counter.get() < limit || (replaceGeometry = geometryShard.repeatedGeometryMiss(geometryHash))) {
                    trace = new ReflectionGeometryTrace(surfaces);
                    recording = true;
                }
            }
        }
        var raw = RawWaveTrace.current();
        boolean observed = raw != null && raw.beginCacheGeometry();
        if (observed) arrivals = raw.observeReflection(arrivals, 1.0);
        RawWaveTrace.Geometry[] capturedGeometry = null;
        try {
            if (trace != null && trace.provesEmpty()) {
                geometryEmptyHits.increment();
            } else {
                var medium = transmission.get();
                if (trace == null) WavePathSolver.visitPreparedWithBounces(transmitter, receiver, 1.0, 1.0, amplitude, 0.0, maxPaths, maxBounces, surfaces, medium, 0.0, 0.0, arrivals);
                else {
                    WavePathSolver.visitWithGeometryTrace(transmitter, receiver, amplitude, maxPaths, maxBounces, surfaces, medium, arrivals, trace, recording);
                    if (recording) {
                        var frozen = trace.freeze();
                        boolean compact = frozen.proofOnly();
                        synchronized (geometryShard) {
                            if (capturedGeneration == generation.get()) {
                                if (compact && frozen.skipTrace()) {
                                    geometryShard.rememberUnresolved(geometryKey, surfaces);
                                } else {
                                    var entries = compact ? geometryShard.emptyGeometries : geometryShard.geometries;
                                    var counter = compact ? emptyGeometryCount : geometryCount;
                                    int limit = compact ? MAX_EMPTY_GEOMETRY_ENTRIES : MAX_GEOMETRY_ENTRIES;
                                    if (!entries.containsKey(geometryKey)) {
                                        boolean admitted = reserve(counter, limit);
                                        if (!admitted && replaceGeometry && !entries.isEmpty()) {
                                            var oldest = entries.keySet().iterator();
                                            oldest.next(); oldest.remove();
                                            admitted = true;
                                        }
                                        if (admitted) {
                                            entries.put(geometryKey, frozen);
                                            geometryRecorded.increment();
                                            if (frozen.provesEmpty()) geometryEmptyRecorded.increment();
                                        }
                                    }
                                }
                            }
                        }
                    } else {
                        geometryRejected.add(trace.rejectedCount());
                        geometryReused.add(trace.reusedCount());
                    }
                }
            }

        } finally {
            if (observed) {
                capturedGeometry = raw.endCacheGeometry();
            }
        }
        var selected = count[0] == 0 || count[0] == values.length ? values : Arrays.copyOf(values, count[0]);
        var computed = count[0] == 0 ? EMPTY_PATHS : capturedGeometry != null ? new ObservedPaths(selected, capturedGeometry.length == count[0] / 3 ? capturedGeometry : new RawWaveTrace.Geometry[count[0] / 3]) : new Paths(selected);
        synchronized (shard) {
            if (capturedGeneration != generation.get()) return computed;
            var found = shard.find(key, promotions, false);
            if (found != null) {
                if (!found.observed() && computed.observed() && Arrays.equals(found.values, computed.values)) {
                    shard.retained.put(key, computed);
                    return computed;
                }
                return found;
            }
            if (!reserve()) {
                if (!shard.repeatedMiss(hash)) {
                    bypasses.increment();
                    return computed;
                }
                var iterator = (shard.probation.isEmpty() ? shard.retained : shard.probation).keySet().iterator();
                if (!iterator.hasNext()) {
                    bypasses.increment();
                    return computed;
                }

                iterator.next();
                iterator.remove();
                evictions.increment();
            }

            shard.probation.put(key, computed);
        }
        return computed;
    }

    public Stats stats() {
        int size = 0, retained = 0;
        for (var shard : shards) synchronized (shard) {
            retained += shard.retained.size();
            size += shard.retained.size() + shard.probation.size();
        }
        return new Stats(hits.sum(), misses.sum(), evictions.sum(), size, promotions.sum(), bypasses.sum(), retained, geometryHits.sum(), geometryRejected.sum(), geometryReused.sum(), geometryRecorded.sum(), geometryCount.get() + emptyGeometryCount.get(), geometryEmptyHits.sum(), geometryEmptyRecorded.sum(), emptyGeometryCount.get(), geometryUnresolvedSkips.sum());
    }

    public void clear() {
        generation.incrementAndGet();
        for (var shard : shards) synchronized (shard) {
            int removed = shard.retained.size() + shard.probation.size();
            shard.retained.clear();
            shard.probation.clear();
            Arrays.fill(shard.recentMisses, 0L);
            geometryCount.addAndGet(-shard.geometries.size());
            shard.geometries.clear();
            emptyGeometryCount.addAndGet(-shard.emptyGeometries.size());
            shard.emptyGeometries.clear();
            Arrays.fill(shard.unresolvedGeometry, 0L);
            Arrays.fill(shard.recentGeometryMisses, 0L);
            entryCount.addAndGet(-removed);
        }
    }
}