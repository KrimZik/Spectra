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

        private String mismatch(Stamp other) {
            if (!Arrays.equals(layout, other.layout)) return "LAYOUT";
            if (dependencies.length != other.dependencies.length) return "DEPENDENCY_COUNT";
            for (int i = 0; i < dependencies.length; i++) {
                Object previous = dependencies[i].get(), current = other.dependencies[i].get();
                if (previous == null || current == null) return "EXPIRED_REFERENCE";
                if (previous != current) return current.getClass().getSimpleName();
            }
            return null;
        }

        boolean matches(Stamp other) { return mismatch(other) == null; }
    }

    private static final class Token {
        final String reason;

        Token(String reason) { this.reason = reason; }
    }

    static String reason(Object token) { return token instanceof Token scope ? scope.reason : "UNKNOWN"; }

    private record Region(Stamp stamp, Object token) {}

    synchronized Object resolve(K key, Stamp stamp) {
        var previous = regions.get(key);
        String reason = previous == null ? "NO_PRIOR_SCOPE" : previous.stamp().mismatch(stamp);
        if (reason == null) {
            reused++;
            return previous.token();
        }

        if (previous != null) changed++;
        var token = new Token(reason);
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