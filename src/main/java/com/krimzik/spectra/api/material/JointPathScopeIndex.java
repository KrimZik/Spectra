package com.krimzik.spectra.api.material;

import java.lang.ref.WeakReference;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.function.Predicate;

final class JointPathScopeIndex<K> {
    private final LinkedHashMap<K, Region> regions = new LinkedHashMap<>(16, 0.75f, true);
    private final int capacity;
    private long reused, created, changed, evicted;

    JointPathScopeIndex(int capacity) {
        if (capacity < 1) throw new IllegalArgumentException("Invalid joint scope capacity");
        this.capacity = capacity;
    }

    static final class Stamp {
        private final long[] layout;
        private final WeakReference<?>[] dependencies;

        Stamp(long[] layout, List<?> dependencies) {
            this.layout = layout.clone();
            this.dependencies = new WeakReference<?>[dependencies.size()];
            for (int i = 0; i < this.dependencies.length; i++) this.dependencies[i] = new WeakReference<>(java.util.Objects.requireNonNull(dependencies.get(i)));
        }

        boolean matches(Stamp other) {
            if (!Arrays.equals(layout, other.layout) || dependencies.length != other.dependencies.length) return false;
            for (int i = 0; i < dependencies.length; i++) {
                Object value = dependencies[i].get();
                if (value == null || value != other.dependencies[i].get()) return false;
            }

            return true;
        }
    }

    private record Region(Stamp stamp, Object token) {}

    synchronized Object resolve(K key, Stamp stamp) {
        var previous = regions.get(key);
        if (previous != null && previous.stamp().matches(stamp)) {
            reused++;
            return previous.token();
        }

        if (previous != null) changed++;
        var token = new Object();
        regions.put(key, new Region(stamp, token));
        created++;
        while (regions.size() > capacity) {
            regions.pollFirstEntry();
            evicted++;
        }

        return token;
    }

    synchronized void removeIf(Predicate<K> predicate) { regions.keySet().removeIf(predicate); }

    synchronized void clear() { regions.clear(); }

    synchronized String summary() {
        return "scopeReuses=" + reused + " scopeCreations=" + created + " scopeChanges=" + changed + " scopeEvictions=" + evicted + " retainedScopes=" + regions.size() + " scopeCapacity=" + capacity;
    }
}