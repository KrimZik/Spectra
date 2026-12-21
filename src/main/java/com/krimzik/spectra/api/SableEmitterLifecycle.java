package com.krimzik.spectra.api;

import com.krimzik.spectra.api.TRx.FrequencyEmitter;
import com.krimzik.spectra.api.TRx.FrequencyReceiver;
import com.krimzik.spectra.api.registration.FrequencyRegistration;
import dev.ryanhcode.sable.api.sublevel.SubLevelContainer;
import dev.ryanhcode.sable.api.sublevel.SubLevelObserver;
import dev.ryanhcode.sable.companion.SableCompanion;
import dev.ryanhcode.sable.companion.SubLevelAccess;
import dev.ryanhcode.sable.companion.math.Pose3d;
import dev.ryanhcode.sable.companion.math.Pose3dc;
import dev.ryanhcode.sable.sublevel.SubLevel;
import dev.ryanhcode.sable.sublevel.storage.SubLevelRemovalReason;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

final class SableEmitterLifecycle {
    private SableEmitterLifecycle() {}

    static FrequencyRegistration registerIfShip(ServerLevel level, BlockPos ownerPos, FrequencyEmitter emitter, FrequencyEngine engine) {

        SubLevelAccess ship = SableCompanion.INSTANCE.getContaining(level, ownerPos);
        if (ship == null) {
            return null;
        }

        ensureInstalled(level, engine);
        return engine.registerSublevelBound(ship.getUniqueId(), emitter);
    }

    static FrequencyRegistration registerReceiverIfShip(ServerLevel level, BlockPos ownerPos, FrequencyReceiver receiver, FrequencyEngine engine) {
        SubLevelAccess ship = SableCompanion.INSTANCE.getContaining(level, ownerPos);
        if (ship == null) {
            return null;
        }

        ensureInstalled(level, engine);
        return engine.registerReceiverSublevelBound(ship.getUniqueId(), receiver);
    }

    static void ensureInstalled(ServerLevel level, FrequencyEngine engine) {
        if (engine.sableObserverCleanup != null) return;
        engine.checkRunning();

        SubLevelContainer container = SubLevelContainer.getContainer(level);
        if (container == null) {
            throw new IllegalStateException("Sable sublevel container is unavailable");
        }

        LifecycleObserver observer = new LifecycleObserver(level, engine);
        container.addObserver(observer);
        engine.sableObserverCleanup = observer::close;
    }

    private static final class LifecycleObserver implements SubLevelObserver {
        private volatile Binding binding;

        private LifecycleObserver(ServerLevel level, FrequencyEngine engine) {
            binding = new Binding(level, engine, new HashMap<>());
        }

        private void close() {
            binding = null;
        }

        @Override
        public void onSubLevelRemoved(SubLevel sublevel, SubLevelRemovalReason reason) {
            Binding active = binding;
            if (active == null) return;
            UUID id = sublevel.getUniqueId();
            var server = active.level().getServer();
            if (server.isSameThread()) remove(active, id);
            else server.execute(() -> {
                Binding current = binding;
                if (current != null) remove(current, id);
            });
        }

        private static void remove(Binding active, UUID id) {
            active.receiverPoses().remove(id);
            active.engine().onSublevelRemoved(id);
        }

        @Override
        public void tick(SubLevelContainer subLevels) {
            Binding active = binding;
            if (active == null) return;
            var server = active.level().getServer();
            if (server.isSameThread()) observeTrackedReceiverPoses(subLevels, active.engine(), active.receiverPoses());
            else server.execute(() -> update(subLevels));
        }

        private void update(SubLevelContainer subLevels) {
            Binding active = binding;
            if (active == null) return;
            observeTrackedReceiverPoses(subLevels, active.engine(), active.receiverPoses());
        }

        private record Binding(ServerLevel level, FrequencyEngine engine, Map<UUID, Pose3d> receiverPoses) {}
    }

    static void observeTrackedReceiverPoses(SubLevelContainer container, FrequencyEngine engine, Map<UUID, Pose3d> snapshots) {
        Objects.requireNonNull(container);
        Objects.requireNonNull(engine);
        Objects.requireNonNull(snapshots);

        snapshots.keySet().removeIf(id -> !engine.hasTrackedReceiverSublevel(id));
        engine.forEachTrackedReceiverSublevelId(id -> {
            SubLevel ship = container.getSubLevel(id);

            if (ship == null || ship.isRemoved()) {
                return;
            }

            Pose3dc current = Objects.requireNonNull(ship.logicalPose());
            Pose3d previous = snapshots.get(id);

            if (previous == null) {
                snapshots.put(id, new Pose3d(current));
                engine.onSublevelPoseChanged(id);
                return;
            }

            boolean changed = !previous.position().equals(current.position()) || !previous.orientation().equals(current.orientation()) || !previous.rotationPoint().equals(current.rotationPoint()) || !previous.scale().equals(current.scale());
            if (!changed) {
                return;
            }

            previous.set(current);
            engine.onSublevelPoseChanged(id);
        });
    }
}