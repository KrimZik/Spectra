package com.krimzik.spectra.compat.create;

import com.krimzik.spectra.api.BlockFrequencyEndpoints;
import com.krimzik.spectra.api.FrequencyApi;
import com.krimzik.spectra.api.FrequencyEngine;
import com.krimzik.spectra.api.FrequencyReceiverProperties;
import com.krimzik.spectra.api.FrequencySignal;
import com.krimzik.spectra.api.MountedEndpointState;
import com.krimzik.spectra.api.TRx.FrequencyEmitter;
import com.krimzik.spectra.api.TRx.FrequencyEndpoint;
import com.krimzik.spectra.api.TRx.FrequencyReceiver;
import com.krimzik.spectra.api.TRx.MountedFrequencyEndpoint;
import com.krimzik.spectra.api.registration.FrequencyRegistration;
import com.krimzik.spectra.api.motion.StructureCoordinateFrame;
import com.krimzik.spectra.api.motion.StructureMotionField;
import com.krimzik.spectra.dev.FrequencyDevIdentity;
import com.krimzik.spectra.math.WavePathGeometry.Point;
import com.mojang.logging.LogUtils;
import com.simibubi.create.content.contraptions.AbstractContraptionEntity;
import com.simibubi.create.content.trains.entity.CarriageContraptionEntity;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate.StructureBlockInfo;
import org.slf4j.Logger;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

final class CreateMountedEndpoints implements AutoCloseable {
    private static final Logger LOGGER = LogUtils.getLogger();
    private final Entity owner;
    private final Map<BlockPos, Entry> entries = new HashMap<>();
    private CreateMaterialState materials;
    private FrequencyEngine engine;

    CreateMountedEndpoints(Entity owner) {
        this.owner = Objects.requireNonNull(owner);
    }

    void update(ServerLevel level, Map<BlockPos, StructureBlockInfo> blocks, CreateContraptionCapture structure) {
        var current = structure.materialState();
        if (current == null) {
            close();
            return;
        }

        if (materials != current) {
            var iterator = entries.entrySet().iterator();
            while (iterator.hasNext()) {
                var entry = iterator.next();
                var info = blocks.get(entry.getKey());
                if (info != null && entry.getValue().block == info.state().getBlock()) continue;
                entry.getValue().close();
                iterator.remove();
            }

            for (var block : blocks.entrySet()) {
                if (entries.containsKey(block.getKey())) continue;
                if (block.getValue().state().getBlock() instanceof BlockFrequencyEndpoints radio) entries.put(block.getKey().immutable(), new Entry(radio));
            }

            materials = current;
        }

        if (entries.isEmpty()) return;
        if (engine == null) engine = FrequencyApi.get(level);
        var capture = structure.endpointCapture(owner);
        for (var candidate : entries.entrySet()) {
            var info = blocks.get(candidate.getKey());
            var entry = candidate.getValue();
            if (info == null) continue;
            if (entry.state != info.state() || !Objects.equals(entry.tag, info.nbt())) {
                entry.close();
                entry.state = info.state();
                entry.tag = info.nbt() == null ? null : info.nbt().copy();
                try {
                    entry.open(level, engine, candidate.getKey(), capture);
                    entry.persistDevIdentity(level, blocks, candidate.getKey(), info, owner);
                } catch (RuntimeException exception) {
                    entry.close();
                    LOGGER.warn("Spectra cannot restore frequency endpoints for Create contraption " + owner.getUUID() + " at " + candidate.getKey(), exception);
                }
            } else {
                entry.publish(engine, capture);
            }
        }
    }

    @Override
    public void close() {
        for (var entry : entries.values()) entry.close();
        entries.clear();
        materials = null;
        engine = null;
    }

    private static MountedEndpointState state(FrequencyEndpoint source, MountedEndpointState.Capture capture) {
        var position = Objects.requireNonNull(source.position());
        if (!Double.isFinite(position.x) || !Double.isFinite(position.y) || !Double.isFinite(position.z)) throw new IllegalArgumentException("Nonfinite local endpoint position");
        return new MountedEndpointState(capture.owner(), new Point(position.x, position.y, position.z), capture);
    }

    private record Emitter(MountedEndpointState mountedState, FrequencyEmitter source) implements FrequencyEmitter, MountedFrequencyEndpoint {
        @Override
        public FrequencySignal signal() { return source.signal(); }

        @Override
        public boolean isEmitting() { return source.isEmitting(); }

        @Override
        public FrequencyEndpoint sourceEndpoint() { return source.sourceEndpoint(); }
    }

    private record Receiver(MountedEndpointState mountedState, FrequencyReceiver source) implements FrequencyReceiver, MountedFrequencyEndpoint {
        @Override
        public double tunedFrequencyHz() { return source.tunedFrequencyHz(); }

        @Override
        public double toleranceHz() { return source.toleranceHz(); }

        @Override
        public FrequencyReceiverProperties receptionProperties() { return source.receptionProperties(); }

        @Override
        public double bandwidthHz() { return source.bandwidthHz(); }

        @Override
        public double filterSkirtHz() { return source.filterSkirtHz(); }

        @Override
        public FrequencyEndpoint sourceEndpoint() { return source.sourceEndpoint(); }
    }

    private static FrequencyRegistration combine(FrequencyRegistration endpoint, FrequencyRegistration runtime) {
        return () -> {
            try {
                runtime.close();
            } finally {
                endpoint.close();
            }
        };
    }

    private static final class Active {
        private final Entry entry;
        private final BlockFrequencyEndpoints.Tick behavior;
        private final BlockFrequencyEndpoints.Endpoints roles;
        private final ServerLevel level;
        private final FrequencyEngine engine;
        private final AbstractContraptionEntity owner;
        private final BlockPos pos;
        private CompoundTag serializedState;

        Active(Entry entry, BlockFrequencyEndpoints.Tick behavior, ServerLevel level, FrequencyEngine engine, AbstractContraptionEntity owner, BlockPos pos) {
            this.entry = entry;
            this.behavior = behavior;
            this.level = level;
            this.engine = engine;
            this.owner = owner;
            this.pos = pos;
            roles = new BlockFrequencyEndpoints.Endpoints(entry.emitter, entry.receiver);
            serializedState = serialize();
        }

        private CompoundTag serialize() {
            var saved = entry.restored.saveWithFullMetadata(level.registryAccess());
            saved.remove("x");
            saved.remove("y");
            saved.remove("z");
            return saved;
        }

        boolean tick() {
            if (entry.restored == null || owner.isRemoved() || owner.level() != level) return false;
            if (entry.tick != level.getServer().getTickCount()) return true;
            if (owner instanceof CarriageContraptionEntity carriage && !CreateCarriageAccess.owns(level, carriage, pos)) return true;
            var contraption = owner.getContraption();
            if (contraption == null) return false;
            var blocks = contraption.getBlocks();
            var info = blocks.get(pos);
            if (info == null || entry.state != info.state() || !Objects.equals(entry.tag, info.nbt())) return true;
            if (owner instanceof CarriageContraptionEntity carriage && !CreateCarriageAccess.claimTick(carriage.getCarriage(), entry.tick, pos)) return true;
            if (!FrequencyApi.tickBlockEndpoints(engine, roles, behavior)) return true;
            if (entry.restored == null || owner.isRemoved() || owner.getContraption() != contraption || blocks.get(pos) != info || !Objects.equals(entry.tag, info.nbt())) return true;
            var saved = serialize();
            if (saved.equals(serializedState)) return true;
            if (info.nbt() == null) {
                blocks.put(pos, new StructureBlockInfo(info.pos(), info.state(), saved.copy()));
                entry.tag = saved.copy();
            } else {
                var stored = info.nbt();
                for (var key : serializedState.getAllKeys()) {
                    if (!saved.contains(key)) stored.remove(key);
                }

                for (var key : saved.getAllKeys()) {
                    var value = saved.get(key);
                    if (!Objects.equals(serializedState.get(key), value)) stored.put(key, value.copy());
                }

                entry.tag = stored.copy();
            }

            if (owner instanceof CarriageContraptionEntity carriage) CreateCarriageAccess.synchronizeChange(carriage, pos, blocks.get(pos), serializedState, saved);
            serializedState = saved;
            return true;
        }
    }

    private static final class Entry implements AutoCloseable {
        private final BlockFrequencyEndpoints block;
        private BlockState state;
        private CompoundTag tag;
        private BlockEntity restored;
        private Emitter emitter;
        private Receiver receiver;
        private FrequencyRegistration emitterRegistration, receiverRegistration;
        private int tick;
        private StructureCoordinateFrame frame;
        private StructureMotionField motion;

        Entry(BlockFrequencyEndpoints block) { this.block = block; }

        void open(ServerLevel level, FrequencyEngine engine, BlockPos pos, MountedEndpointState.Capture capture) {
            restored = Objects.requireNonNull(block.newBlockEntity(pos, state));
            if (restored.getLevel() != null || restored.isRemoved()) throw new IllegalArgumentException("Restored frequency block entity must be detached and active");
            if (tag != null) restored.loadWithComponents(tag.copy(), level.registryAccess());
            var endpoints = Objects.requireNonNull(block.frequencyEndpoints(restored));
            if (endpoints.emitter() != null) emitter = new Emitter(state(endpoints.emitter(), capture), endpoints.emitter());
            if (endpoints.receiver() != null) receiver = new Receiver(state(endpoints.receiver(), capture), endpoints.receiver());
            if (emitter != null) emitterRegistration = engine.registerMountedEmitter(emitter);
            if (receiver != null) receiverRegistration = engine.registerMountedReceiver(receiver);
            var behavior = block.frequencyTick(restored);
            if (behavior != null && (emitter != null || receiver != null)) {
                var runtime = new Active(this, behavior, level, engine, (AbstractContraptionEntity) capture.owner(), pos);
                var registration = FrequencyApi.registerBlockRuntime(level, runtime::tick);
                if (receiverRegistration != null) receiverRegistration = combine(receiverRegistration, registration);
                else emitterRegistration = combine(emitterRegistration, registration);
            }

            remember(capture);
        }

        void persistDevIdentity(ServerLevel level, Map<BlockPos, StructureBlockInfo> blocks, BlockPos pos, StructureBlockInfo info, Entity owner) {
            var id = FrequencyDevIdentity.id(emitter == null ? receiver : emitter);
            if (id == null || info.nbt() != null && info.nbt().hasUUID(FrequencyDevIdentity.TAG)) return;
            var before = info.nbt() == null ? new CompoundTag() : info.nbt().copy();
            var saved = info.nbt() == null ? restored.saveWithFullMetadata(level.registryAccess()) : before.copy();
            if (info.nbt() == null) {
                saved.remove("x");
                saved.remove("y");
                saved.remove("z");
            }
            saved.putUUID(FrequencyDevIdentity.TAG, id);
            var updated = new StructureBlockInfo(info.pos(), info.state(), saved);
            blocks.put(pos, updated);
            tag = saved.copy();
            if (owner instanceof CarriageContraptionEntity carriage) CreateCarriageAccess.synchronizeChange(carriage, pos, updated, before, saved);
        }

        void publish(FrequencyEngine engine, MountedEndpointState.Capture capture) {
            if ((emitter == null && receiver == null) || (tick == capture.tick() && frame == capture.worldFrame() && motion == capture.worldMotion())) return;
            if (emitter != null) engine.publishMountedEndpoint(emitter, capture);
            if (receiver != null) engine.publishMountedEndpoint(receiver, capture);
            remember(capture);
        }

        private void remember(MountedEndpointState.Capture capture) {
            tick = capture.tick();
            frame = capture.worldFrame();
            motion = capture.worldMotion();
        }

        @Override
        public void close() {
            try {
                if (receiverRegistration != null) receiverRegistration.close();
            } finally {
                if (emitterRegistration != null) emitterRegistration.close();
                receiverRegistration = null;
                emitterRegistration = null;
                restored = null;
                emitter = null;
                receiver = null;
                frame = null;
                motion = null;
            }
        }
    }
}
