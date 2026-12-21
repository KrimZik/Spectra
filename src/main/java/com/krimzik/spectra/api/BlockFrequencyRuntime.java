package com.krimzik.spectra.api;

import com.krimzik.spectra.api.registration.FrequencyRegistration;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.entity.BlockEntity;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.function.BooleanSupplier;

final class BlockFrequencyRuntime {
    private static final Map<ServerLevel, Map<Object, Entry>> LEVELS = new IdentityHashMap<>();

    private BlockFrequencyRuntime() {}

    static FrequencyRegistration attach(ServerLevel level, BlockEntity owner, FrequencyEngine engine, BlockFrequencyEndpoints.Endpoints endpoints, BlockFrequencyEndpoints.Tick tick, FrequencyRegistration registration) {
        return attach(level, owner, () -> {
            if (owner.isRemoved() || owner.getLevel() != level || !engine.blockEndpointsRegistered(endpoints)) return false;
            if (FrequencyApi.tickBlockEndpoints(engine, endpoints, tick) && !owner.isRemoved() && engine.blockEndpointsRegistered(endpoints)) owner.setChanged();
            return true;
        }, registration);
    }

    static FrequencyRegistration attach(ServerLevel level, BooleanSupplier task) {
        return attach(level, new Object(), task, () -> {});
    }

    private static FrequencyRegistration attach(ServerLevel level, Object key, BooleanSupplier task, FrequencyRegistration registration) {
        var entries = LEVELS.computeIfAbsent(level, unused -> new IdentityHashMap<>());
        if (entries.containsKey(key)) throw new IllegalStateException("Frequency block already has active behavior");
        var entry = new Entry(level, key, task, registration);
        entries.put(key, entry);
        return entry;
    }

    static void tick(ServerLevel level) {
        if (LEVELS.isEmpty()) return;
        var entries = LEVELS.get(level);
        if (entries == null) return;
        int tick = level.getServer().getTickCount();
        for (var entry : new ArrayList<>(entries.values())) {
            if (entry.closed || (entry.ticked && entry.lastTick == tick)) continue;
            entry.ticked = true;
            entry.lastTick = tick;
            if (!entry.task.getAsBoolean()) entry.close();
        }
    }

    static void close(ServerLevel level) {
        var entries = LEVELS.remove(level);
        if (entries == null) return;
        for (var entry : entries.values()) entry.close();
    }

    private static final class Entry implements FrequencyRegistration {
        private final ServerLevel level;
        private final Object key;
        private final BooleanSupplier task;
        private final FrequencyRegistration registration;
        private boolean closed, ticked;
        private int lastTick;

        Entry(ServerLevel level, Object key, BooleanSupplier task, FrequencyRegistration registration) {
            this.level = level;
            this.key = key;
            this.task = task;
            this.registration = registration;
        }

        @Override
        public void close() {
            if (closed) return;
            closed = true;
            var entries = LEVELS.get(level);
            if (entries != null) {
                entries.remove(key, this);
                if (entries.isEmpty()) LEVELS.remove(level);
            }

            registration.close();
        }
    }
}