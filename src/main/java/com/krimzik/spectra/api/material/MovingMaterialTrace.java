package com.krimzik.spectra.api.material;

import net.minecraft.resources.ResourceLocation;

import java.lang.ref.WeakReference;
import java.util.Arrays;

final class MovingMaterialTrace {
    private static final int CAPACITY = 16, MAX_SEGMENTS = 32;
    private final Entry[] entries = new Entry[CAPACITY];
    private WeakReference<Object> scope;

    boolean matchesScope(Object geometry) { return scope != null && scope.refersTo(geometry); }

    void begin(Object geometry) {
        if (matchesScope(geometry)) return;
        scope = new WeakReference<>(geometry);
        for (var entry : entries) if (entry != null) entry.clear();
    }

    Entry find(double ax, double ay, double az, double bx, double by, double bz) {
        int hash = Double.hashCode(ax);
        hash = 31 * hash + Double.hashCode(ay);
        hash = 31 * hash + Double.hashCode(az);
        hash = 31 * hash + Double.hashCode(bx);
        hash = 31 * hash + Double.hashCode(by);
        hash = 31 * hash + Double.hashCode(bz);
        hash = (hash ^ hash >>> 16) * 0x7feb352d;
        int slot = (hash ^ hash >>> 15) & (CAPACITY - 1);
        var entry = entries[slot];
        if (entry == null) entries[slot] = entry = new Entry();
        if (entry.state == 0 || !entry.matches(ax, ay, az, bx, by, bz)) {
            entry.clear();
            entry.ax = ax; entry.ay = ay; entry.az = az;
            entry.bx = bx; entry.by = by; entry.bz = bz;
            entry.state = 1;
            return null;
        }
        if (entry.state == 4) return null;
        if (entry.state != 3) entry.start();
        return entry;
    }

    @FunctionalInterface
    interface Consumer {
        void accept(ResourceLocation material, double from, double to, double baseLoss, int ship);
    }

    static final class Entry {
        private double ax, ay, az, bx, by, bz;
        private int state, count;
        private ResourceLocation[] materials;
        private double[] values;
        private int[] ships;

        private boolean matches(double ax, double ay, double az, double bx, double by, double bz) {
            return Double.doubleToLongBits(this.ax) == Double.doubleToLongBits(ax) && Double.doubleToLongBits(this.ay) == Double.doubleToLongBits(ay) && Double.doubleToLongBits(this.az) == Double.doubleToLongBits(az) && Double.doubleToLongBits(this.bx) == Double.doubleToLongBits(bx) && Double.doubleToLongBits(this.by) == Double.doubleToLongBits(by) && Double.doubleToLongBits(this.bz) == Double.doubleToLongBits(bz);
        }

        private void clear() {
            if (materials != null) Arrays.fill(materials, 0, count, null);
            count = state = 0;
        }

        private void start() {
            if (materials == null) {
                materials = new ResourceLocation[MAX_SEGMENTS];
                values = new double[MAX_SEGMENTS * 3];
                ships = new int[MAX_SEGMENTS];
            }
            if (count != 0) Arrays.fill(materials, 0, count, null);
            count = 0;
            state = 2;
        }

        boolean ready() { return state == 3; }

        void append(ResourceLocation material, double from, double to, double baseLoss, int ship) {
            if (state != 2) return;
            if (count == MAX_SEGMENTS) {
                state = 4;
                return;
            }
            int offset = count * 3;
            materials[count] = material;
            ships[count++] = ship;
            values[offset] = from;
            values[offset + 1] = to;
            values[offset + 2] = baseLoss;
        }

        void finish(boolean complete) {
            if (state == 2 && complete && count >= 4) {
                state = 3;
                return;
            }
            if (materials != null) Arrays.fill(materials, 0, count, null);
            count = 0;
            state = 4;
        }

        void replay(Consumer consumer) {
            if (!ready()) throw new IllegalStateException("Incomplete material trace");
            for (int i = 0; i < count; i++) {
                int offset = i * 3;
                consumer.accept(materials[i], values[offset], values[offset + 1], values[offset + 2], ships[i]);
            }
        }
    }
}
