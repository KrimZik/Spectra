package com.krimzik.spectra.compat.create;

import com.krimzik.spectra.api.FrequencyApi;
import com.krimzik.spectra.api.material.StructureProviderRegistry;
import com.krimzik.spectra.compat.sable.SableStructureAccess;
import com.mojang.logging.LogUtils;
import com.simibubi.create.content.contraptions.AbstractContraptionEntity;
import com.simibubi.create.content.contraptions.Contraption;
import com.simibubi.create.content.trains.entity.CarriageContraption;
import com.simibubi.create.content.trains.entity.CarriageContraptionEntity;
import dev.ryanhcode.sable.companion.SableCompanion;
import dev.ryanhcode.sable.companion.SubLevelAccess;
import net.minecraft.server.level.ServerLevel;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.entity.EntityJoinLevelEvent;
import net.neoforged.neoforge.event.entity.EntityLeaveLevelEvent;
import net.neoforged.neoforge.event.level.LevelEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import net.neoforged.neoforge.event.tick.LevelTickEvent;
import org.slf4j.Logger;

import java.util.IdentityHashMap;
import java.util.Map;
import java.util.function.Supplier;

public final class CreateStructureLifecycle {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final Map<ServerLevel, LevelState> LEVELS = new IdentityHashMap<>();

    private CreateStructureLifecycle() {}

    public static void install() {
        NeoForge.EVENT_BUS.addListener(EventPriority.LOWEST, CreateStructureLifecycle::onJoin);
        NeoForge.EVENT_BUS.addListener(CreateStructureLifecycle::onLeave);
        NeoForge.EVENT_BUS.addListener(EventPriority.HIGH, CreateStructureLifecycle::onLevelTick);
        NeoForge.EVENT_BUS.addListener(EventPriority.HIGH, CreateStructureLifecycle::onLevelUnload);
        NeoForge.EVENT_BUS.addListener(EventPriority.HIGH, CreateStructureLifecycle::onServerStopped);
    }

    private static void onJoin(EntityJoinLevelEvent event) {
        if (event.isCanceled() || !(event.getLevel() instanceof ServerLevel level) || !(event.getEntity() instanceof AbstractContraptionEntity entity)) return;
        var server = level.getServer();
        Runnable task = () -> {
            if (!entity.isRemoved() && entity.level() == level) LEVELS.computeIfAbsent(level, LevelState::new).track(entity);
        };
        if (server.isSameThread()) task.run(); else server.execute(() -> {
            if (server.getLevel(level.dimension()) == level) task.run();
        });
    }

    private static void onLeave(EntityLeaveLevelEvent event) {
        if (!(event.getLevel() instanceof ServerLevel level) || !(event.getEntity() instanceof AbstractContraptionEntity entity)) return;
        var server = level.getServer();
        Runnable task = () -> {
            var state = LEVELS.get(level);
            if (state != null) {
                state.untrack(entity);
                if (state.empty()) closeLevel(level);
            }
        };
        if (server.isSameThread()) task.run(); else server.execute(task);
    }

    private static void onLevelTick(LevelTickEvent.Post event) {
        if (!(event.getLevel() instanceof ServerLevel level)) return;
        var state = LEVELS.get(level);
        if (state == null) return;
        state.update();
        if (state.empty()) closeLevel(level);
    }

    private static void onLevelUnload(LevelEvent.Unload event) {
        if (event.getLevel() instanceof ServerLevel level) closeLevel(level);
    }

    private static void onServerStopped(ServerStoppedEvent event) {
        var iterator = LEVELS.entrySet().iterator();
        while (iterator.hasNext()) {
            var entry = iterator.next();
            if (entry.getKey().getServer() != event.getServer()) continue;
            entry.getValue().close();
            iterator.remove();
        }
    }

    private static void closeLevel(ServerLevel level) {
        var state = LEVELS.remove(level);
        if (state != null) state.close();
    }

    static final class LevelState implements AutoCloseable {
        private final ServerLevel level;
        private final Map<AbstractContraptionEntity, Entry> tracked = new IdentityHashMap<>();
        private final Supplier<StructureProviderRegistry.Provider> providerSupplier = this::provider;
        private StructureProviderRegistry.Provider provider;
        private Map<CarriageContraptionEntity, CarriageEntry> carriages;

        LevelState(ServerLevel level) { this.level = level; }

        private StructureProviderRegistry.Provider provider() {
            if (provider == null) provider = FrequencyApi.get(level).structureProviders().registerProvider("spectra:create");
            return provider;
        }

        void track(AbstractContraptionEntity entity) {
            if (entity instanceof CarriageContraptionEntity carriage) {
                if (carriages == null) carriages = new IdentityHashMap<>();
                var entry = carriages.computeIfAbsent(carriage, CarriageEntry::new);
                if (!entry.initialized && CreateCarriageAccess.authoritative(level, carriage)) initializeCarriage(carriage, entry);
            } else tracked.computeIfAbsent(entity, Entry::new);
        }

        void untrack(AbstractContraptionEntity entity) {
            Entry entry;
            if (entity instanceof CarriageContraptionEntity) {
                var carriage = carriages == null ? null : carriages.remove(entity);
                entry = carriage == null ? null : carriage.entry;
            } else entry = tracked.remove(entity);
            if (carriages != null && carriages.isEmpty()) carriages = null;
            if (entry != null) entry.close();
        }

        boolean empty() { return tracked.isEmpty() && carriages == null; }

        void update() {
            int tick = level.getServer().getTickCount();
            var iterator = tracked.entrySet().iterator();
            while (iterator.hasNext()) {
                var next = iterator.next();
                var entity = next.getKey();
                var entry = next.getValue();
                if (entity.isRemoved() || entity.level() != level || level.getEntity(entity.getId()) != entity) {
                    entry.close();
                    iterator.remove();
                    continue;
                }

                var contraption = entity.getContraption();
                if (contraption == null) {
                    entry.suspend();
                    continue;
                }

                var vehicle = entity.getVehicle();
                var parent = SableCompanion.INSTANCE.getContaining(level, entity.position());
                if (vehicle instanceof AbstractContraptionEntity || parent != null || entry.nested != null) {
                    updateNested(entity, entry, contraption, parent, tick);
                    continue;
                }

                if (SableCompanion.INSTANCE.getTrackingOrVehicleSubLevel(entity) != null) {
                    entry.suspend();
                    continue;
                }

                try {
                    boolean supported = entry.capture.update(contraption.getBlocks(), CreateCoordinateCapture.captureRelativeToAnchorFrame(entity), tick, providerSupplier);
                    if (!supported && !entry.warned) LOGGER.warn("Spectra cannot capture Create contraption {}: material bounds exceed the supported geometry region", entity.getUUID());
                    entry.warned = !supported;
                    if (supported) entry.endpoints.update(level, contraption.getBlocks(), entry.capture); else entry.endpoints.close();
                } catch (IllegalArgumentException exception) {
                    entry.suspend();
                    if (!entry.warned) LOGGER.warn("Spectra cannot capture Create contraption {}: {}", entity.getUUID(), exception.getMessage());
                    entry.warned = true;
                }
            }

            if (carriages != null) updateCarriages(tick);
        }

        private void updateNested(AbstractContraptionEntity entity, Entry entry, Contraption contraption, SubLevelAccess parent, int tick) {
            var vehicle = entity.getVehicle();
            var createParent = vehicle instanceof AbstractContraptionEntity nativeParent ? nativeParent : null;
            if (createParent != null && !supportedVehicle(level, entity, createParent, parent) || parent == null && SableCompanion.INSTANCE.getTrackingOrVehicleSubLevel(entity) != null || parent != null && SableStructureAccess.isRemovedNativeSublevel(parent)) {
                entry.suspend();
                return;
            }

            try {
                if (entry.nested == null || entry.nested.createParent != createParent || entry.nested.sableParent != parent) {
                    entry.nested = parent == null && createParent == null ? null : new Nested(createParent, parent);
                    entry.capture.resetMotion();
                }

                boolean supported;
                if (parent == null) {
                    supported = entry.capture.update(contraption.getBlocks(), CreateCoordinateCapture.captureRelativeToAnchorFrame(entity), tick, providerSupplier);
                } else {
                    var sample = entry.nested.capture.capture(level, parent, CreateCoordinateCapture.captureRelativeToAnchorFrame(entity), tick);
                    supported = entry.capture.updateResolved(contraption.getBlocks(), sample, tick, providerSupplier);
                }
                if (!supported && !entry.warned) LOGGER.warn("Spectra cannot capture Create contraption {}: material bounds exceed the supported geometry region", entity.getUUID());
                entry.warned = !supported;
                if (supported) entry.endpoints.update(level, contraption.getBlocks(), entry.capture); else entry.endpoints.close();
            } catch (RuntimeException exception) {
                if (!(exception instanceof IllegalArgumentException) && !"Body has been removed".equals(exception.getMessage())) throw exception;
                entry.suspend();
                if (!entry.warned) LOGGER.warn("Spectra cannot capture Create contraption {}: {}", entity.getUUID(), exception.getMessage());
                entry.warned = true;
            }
        }

        private static boolean supportedVehicle(ServerLevel level, AbstractContraptionEntity entity, AbstractContraptionEntity parent, SubLevelAccess sublevel) {
            while (true) {
                if (parent.isRemoved() || parent.level() != level || level.getEntity(parent.getId()) != parent) return false;
                var contraption = parent.getContraption();
                if (contraption == null || contraption.getBearingPosOf(entity.getUUID()) == null || SableCompanion.INSTANCE.getContaining(level, parent.position()) != sublevel) return false;
                if (!(parent.getVehicle() instanceof AbstractContraptionEntity ancestor)) return true;
                entity = parent;
                parent = ancestor;
            }
        }

        private static CarriageEntry trackedCarriage(CarriageContraptionEntity entity) {
            if (!(entity.level() instanceof ServerLevel level)) return null;
            var state = LEVELS.get(level);
            return state == null || state.carriages == null ? null : state.carriages.get(entity);
        }

        private static void initializeCarriage(CarriageContraptionEntity entity, CarriageEntry entry) {
            CreateCarriageAccess.synchronizeJoining(entity, other -> {
                var previous = trackedCarriage(other);
                return previous != null && previous.initialized;
            });
            entry.initialized = true;
        }

        private void prunePeers(CarriageContraptionEntity entity) {
            var carriage = entity.getCarriage();
            if (carriage == null) return;
            carriage.forEachPresentEntity(other -> {
                if (other == entity || other.level() == level) return;
                var previous = trackedCarriage(other);
                if (previous == null || previous.entry.capture.materialState() == null) return;
                if (!(other.level() instanceof ServerLevel otherLevel) || !CreateCarriageAccess.supported(otherLevel, other)) {
                    previous.entry.suspend();
                    return;
                }
                var contraption = (CarriageContraption) other.getContraption();
                var peers = CreateCarriageAccess.otherRepresentations(other);
                for (var pos : previous.entry.capture.materialState().states().keySet()) {
                    if (!contraption.getBlocks().containsKey(pos) || !CreateCarriageAccess.visible(contraption, peers, pos)) {
                        previous.entry.suspend();
                        return;
                    }
                }
            });
        }

        private void updateCarriages(int tick) {
            var iterator = carriages.entrySet().iterator();
            while (iterator.hasNext()) {
                var next = iterator.next();
                var entity = next.getKey();
                var entry = next.getValue();
                if (entity.isRemoved() || entity.level() != level || level.getEntity(entity.getId()) != entity) {
                    entry.entry.close();
                    iterator.remove();
                    continue;
                }

                if (!CreateCarriageAccess.supported(level, entity)) entry.entry.suspend();
            }

            if (carriages.isEmpty()) {
                carriages = null;
                return;
            }

            for (var next : carriages.entrySet()) {
                var entity = next.getKey();
                var entry = next.getValue();
                if (!CreateCarriageAccess.supported(level, entity)) continue;
                if (!entry.initialized) initializeCarriage(entity, entry);
                prunePeers(entity);
                var blocks = entry.slice.blocks(level, entity);
                try {
                    boolean supported = entry.entry.capture.update(blocks, CreateCoordinateCapture.captureRelativeToAnchorFrame(entity), tick, providerSupplier);
                    if (!supported && !entry.entry.warned) LOGGER.warn("Spectra cannot capture Create carriage {}: material bounds exceed the supported geometry region", entity.getUUID());
                    entry.entry.warned = !supported;
                    if (supported) entry.entry.endpoints.update(level, blocks, entry.entry.capture); else entry.entry.endpoints.close();
                } catch (IllegalArgumentException exception) {
                    entry.entry.suspend();
                    if (!entry.entry.warned) LOGGER.warn("Spectra cannot capture Create carriage {}: {}", entity.getUUID(), exception.getMessage());
                    entry.entry.warned = true;
                }
            }
        }

        @Override
        public void close() {
            if (carriages != null) {
                for (var entry : carriages.values()) entry.entry.close();
                carriages = null;
            }

            for (var entry : tracked.values()) entry.close();
            tracked.clear();
            if (provider != null) provider.close();
            provider = null;
        }
    }

    private static final class CarriageEntry {
        private final Entry entry;
        private final CreateCarriageSlice slice = new CreateCarriageSlice();
        private boolean initialized;

        CarriageEntry(CarriageContraptionEntity owner) { entry = new Entry(owner); }
    }

    private static final class Nested {
        private final AbstractContraptionEntity createParent;
        private final SubLevelAccess sableParent;
        private final CreateParentCapture capture;

        Nested(AbstractContraptionEntity createParent, SubLevelAccess sableParent) {
            this.createParent = createParent;
            this.sableParent = sableParent;
            capture = sableParent == null ? null : new CreateParentCapture();
        }
    }

    private static final class Entry {
        private final CreateContraptionCapture capture;
        private final CreateMountedEndpoints endpoints;
        private boolean warned;
        private Nested nested;

        Entry(AbstractContraptionEntity owner) {
            capture = new CreateContraptionCapture(owner);
            endpoints = new CreateMountedEndpoints(owner);
        }

        void suspend() {
            nested = null;
            endpoints.close();
            capture.suspend();
        }

        void close() {
            nested = null;
            endpoints.close();
            capture.close();
        }
    }
}