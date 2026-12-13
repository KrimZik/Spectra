package com.krimzik.spectra.api;

import com.krimzik.spectra.api.motion.FrequencyMotionSnapshot;

import java.util.Arrays;
import java.util.HashMap;
import java.util.function.IntUnaryOperator;

final class ReceptionPairReuse {
    private record Key(double x, double y, double z, FrequencySignal signal, FrequencyMotionSnapshot motion, double distanceSquared) {}

    record Plan(int[] paths, int[] next) {}

    private static final int SAMPLE_SIZE = 64;

    private HashMap<Key, Integer> slots = new HashMap<>();
    private boolean matched;

    boolean active() { return slots != null; }

    Plan plan(int count, IntUnaryOperator lookup) {
        int[] paths = null, next = null;
        int distinct = 0;
        for (int path = 0; path < count; path++) {
            int previous = lookup.applyAsInt(path);
            if (previous >= 0) {
                if (paths == null) {
                    paths = new int[count];
                    next = new int[count];
                    Arrays.fill(next, -1);
                    for (int i = 0; i < path; i++) paths[i] = i;
                    distinct = path;
                }
                next[path] = next[previous];
                next[previous] = path;
            } else if (paths != null) {
                paths[distinct++] = path;
            } else if (!active()) {
                return null;
            }
        }
        return paths == null ? null : new Plan(Arrays.copyOf(paths, distinct), next);
    }

    int firstSlot(double x, double y, double z, FrequencySignal signal, FrequencyMotionSnapshot motion, double distanceSquared, int slot) {
        if (slots == null) return -1;
        Integer previous = slots.putIfAbsent(new Key(x, y, z, signal, motion, distanceSquared), slot);
        if (previous != null) {
            matched = true;
            return previous;
        }

        if (!matched && slots.size() >= SAMPLE_SIZE) slots = null;
        return -1;
    }
}
