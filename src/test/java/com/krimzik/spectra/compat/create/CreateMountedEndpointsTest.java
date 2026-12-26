package com.krimzik.spectra.compat.create;

import com.krimzik.spectra.api.BlockFrequencyEndpoints;
import com.krimzik.spectra.api.FrequencyApi;
import com.krimzik.spectra.api.FrequencyEngine;
import com.krimzik.spectra.api.FrequencyReceiverProperties;
import com.krimzik.spectra.api.FrequencySignal;
import com.krimzik.spectra.api.FrequencySpace;
import com.krimzik.spectra.api.TRx.FrequencyEmitter;
import com.krimzik.spectra.api.TRx.FrequencyReceiver;
import com.krimzik.spectra.api.material.StructureProviderRegistry;
import com.krimzik.spectra.api.motion.FrequencyMotionSnapshot;
import com.krimzik.spectra.api.motion.StructureCoordinateFrame;
import com.krimzik.spectra.math.FrequencyDoppler;
import com.krimzik.spectra.dev.FrequencyDevIdentity;
import com.krimzik.spectra.math.WavePathGeometry.Point;
import com.simibubi.create.content.contraptions.AbstractContraptionEntity;
import com.simibubi.create.content.contraptions.Contraption;
import dev.ryanhcode.sable.companion.math.Pose3d;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate.StructureBlockInfo;
import net.minecraft.world.phys.Vec3;
import net.neoforged.fml.ModList;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class CreateMountedEndpointsTest {
    private static final Point PIVOT = new Point(0.5, 0.5, 0.5), X = new Point(1, 0, 0), Y = new Point(0, 1, 0), Z = new Point(0, 0, 1);
    private static final BlockPos LOCAL = new BlockPos(3, 0, 0);
    private ServerLevel level;
    private MinecraftServer server;
    private AbstractContraptionEntity owner;
    private FrequencyEngine engine;
    private BlockFrequencyEndpoints radio;
    private BlockState radioState;
    private final ArrayList<BlockEntity> restored = new ArrayList<>();
    private final ArrayList<Tx> emitters = new ArrayList<>();
    private final ArrayList<Rx> receivers = new ArrayList<>();
    private final Map<BlockEntity, BlockFrequencyEndpoints.Endpoints> roles = new HashMap<>();

    private record Tx(Vec3 position, int[] frequency) implements FrequencyEmitter {
        @Override public FrequencySignal signal() { return new FrequencySignal(frequency[0], 1.0, 0.0, 343.0); }
        @Override public boolean isEmitting() { return frequency[0] > 0; }
        @Override public boolean hasFixedWorldPosition() { return true; }
    }

    private record Rx(Vec3 position, double tunedFrequencyHz) implements FrequencyReceiver {
        private Rx(Vec3 position) { this(position, 440.0); }
        @Override public double toleranceHz() { return 10.0; }
        @Override public double bandwidthHz() { return 40.0; }
        @Override public double filterSkirtHz() { return 5.0; }
    }

    @BeforeEach
    void setup() {
        server = mock(MinecraftServer.class);
        level = mock(ServerLevel.class);
        owner = mock(AbstractContraptionEntity.class);
        when(level.getServer()).thenReturn(server);
        when(level.dimension()).thenReturn(Level.OVERWORLD);
        when(server.isSameThread()).thenReturn(true);
        when(owner.level()).thenReturn(level);
        when(owner.position()).thenReturn(Vec3.ZERO);
        var block = mock(Block.class, withSettings().extraInterfaces(BlockFrequencyEndpoints.class));
        radio = (BlockFrequencyEndpoints) block;
        radioState = mock(BlockState.class);
        when(radioState.getBlock()).thenReturn(block);
        when(radio.newBlockEntity(any(BlockPos.class), eq(radioState))).thenAnswer(call -> restore(call.getArgument(0)));
        when(radio.frequencyEndpoints(any(BlockEntity.class))).thenAnswer(call -> roles.get(call.getArgument(0)));
        engine = FrequencyApi.get(level);
    }

    private BlockEntity restore(BlockPos local) {
        var block = mock(BlockEntity.class);
        when(block.getBlockPos()).thenReturn(local);
        when(block.getBlockState()).thenReturn(radioState);
        int[] frequency = {440};
        doAnswer(call -> {
            CompoundTag tag = call.getArgument(0);
            frequency[0] = tag.getInt("Frequency");
            tag.putInt("Frequency", 999);
            return null;
        }).when(block).loadWithComponents(any(CompoundTag.class), nullable(HolderLookup.Provider.class));
        doAnswer(call -> {
            var saved = new CompoundTag();
            saved.putInt("Frequency", frequency[0]);
            saved.putInt("x", local.getX());
            saved.putInt("y", local.getY());
            saved.putInt("z", local.getZ());
            return saved;
        }).when(block).saveWithFullMetadata(nullable(HolderLookup.Provider.class));
        var tx = new Tx(Vec3.atCenterOf(local), frequency);
        var rx = new Rx(Vec3.atCenterOf(local));
        restored.add(block);
        emitters.add(tx);
        receivers.add(rx);
        roles.put(block, new BlockFrequencyEndpoints.Endpoints(tx, rx));
        return block;
    }

    private static StructureCoordinateFrame frame(double x, boolean rotated) {
        return new StructureCoordinateFrame(PIVOT, new Point(x + 0.5, 65.5, 0.5), rotated ? Z : X, Y, rotated ? new Point(-1, 0, 0) : Z);
    }

    private Map<BlockPos, StructureBlockInfo> blocks(CompoundTag data) {
        var blocks = new HashMap<BlockPos, StructureBlockInfo>();
        blocks.put(LOCAL, new StructureBlockInfo(LOCAL, radioState, data));
        return blocks;
    }

    private void update(CreateContraptionCapture capture, CreateMountedEndpoints endpoints, Map<BlockPos, StructureBlockInfo> blocks, int tick, StructureCoordinateFrame frame, StructureProviderRegistry.Provider provider) {
        when(server.getTickCount()).thenReturn(tick);
        assertTrue(capture.update(blocks, frame, tick, () -> provider));
        var contraption = mock(Contraption.class);
        when(contraption.getBlocks()).thenReturn(blocks);
        when(owner.getContraption()).thenReturn(contraption);
        endpoints.update(level, blocks, capture);
        try {
            var method = Class.forName("com.krimzik.spectra.api.BlockFrequencyRuntime").getDeclaredMethod("tick", ServerLevel.class);
            method.setAccessible(true);
            method.invoke(null, level);
        } catch (ReflectiveOperationException exception) {
            throw new AssertionError(exception);
        }
    }

    private FrequencyEmitter emitter() {
        var found = new ArrayList<FrequencyEmitter>();
        engine.forEachMatching(receivers.getLast(), (emitter, signal) -> found.add(emitter));
        assertEquals(1, found.size());
        return found.getFirst();
    }

    @SuppressWarnings("unchecked")
    private FrequencyReceiver receiver() throws ReflectiveOperationException {
        var field = FrequencyEngine.class.getDeclaredField("receivers");
        field.setAccessible(true);
        var registered = (Map<FrequencyReceiver, ?>) field.get(engine);
        assertEquals(1, registered.size());
        return registered.keySet().iterator().next();
    }

    @Test
    void preexistingMountedDevIdentityIsPersistedWithoutRecreatingEndpoints() {
        var tag = new CompoundTag();
        tag.putInt("Frequency", 440);
        var id = UUID.randomUUID();
        var blocks = blocks(tag);
        try (var space = mockStatic(FrequencySpace.class); var identities = mockStatic(FrequencyDevIdentity.class); var provider = engine.structureProviders().registerProvider("create-test"); var capture = new CreateContraptionCapture(owner); var endpoints = new CreateMountedEndpoints(owner)) {
            space.when(() -> FrequencySpace.worldPosition(eq(level), any(Vec3.class))).thenAnswer(call -> call.getArgument(1));
            identities.when(() -> FrequencyDevIdentity.id(any())).thenReturn(id);
            update(capture, endpoints, blocks, 10, frame(0, false), provider);
            assertEquals(id, blocks.get(LOCAL).nbt().getUUID(FrequencyDevIdentity.TAG));
            assertEquals(440, blocks.get(LOCAL).nbt().getInt("Frequency"));
            assertEquals(1, restored.size());
            var emitter = emitter();
            update(capture, endpoints, blocks, 11, frame(1, false), provider);
            assertSame(emitter, emitter());
            assertEquals(1, restored.size());
            assertEquals(id, blocks.get(LOCAL).nbt().getUUID(FrequencyDevIdentity.TAG));
        }
    }

    @Test
    void originalEndpointImplementationsFollowRotationAndStopWithoutRecreation() throws ReflectiveOperationException {
        var blocks = blocks(null);
        try (var space = mockStatic(FrequencySpace.class); var provider = engine.structureProviders().registerProvider("create-test"); var capture = new CreateContraptionCapture(owner); var endpoints = new CreateMountedEndpoints(owner)) {
            space.when(() -> FrequencySpace.worldPosition(eq(level), any(Vec3.class))).thenAnswer(call -> call.getArgument(1));
            update(capture, endpoints, blocks, 10, frame(0, false), provider);
            assertEquals(1, engine.emitterCount());
            assertEquals(1, engine.receiverCount());
            var tx = emitter();
            var rx = receiver();
            assertSame(emitters.getFirst(), tx.sourceEndpoint());
            assertSame(receivers.getFirst(), rx.sourceEndpoint());
            assertFalse(tx.hasFixedWorldPosition());
            assertEquals(40.0, rx.bandwidthHz());
            assertEquals(5.0, rx.filterSkirtHz());
            assertSame(FrequencyReceiverProperties.DEFAULT, rx.receptionProperties());
            assertEquals(new Vec3(3.5, 65.5, 0.5), tx.position());
            try (var sub = engine.subscribeReceiver(rx)) {
                engine.updateReceiverWorldPosition(rx);
                update(capture, endpoints, blocks, 11, frame(0, true), provider);
                assertEquals(new Vec3(0.5, 65.5, 3.5), tx.position());
                assertEquals(tx.position(), rx.position());
                assertEquals(-60.0, tx.motionSnapshot(level).vx(), 1.0e-9);
                assertEquals(60.0, rx.motionSnapshot(level).vz(), 1.0e-9);
                assertEquals(1, engine.pendingReceiverWorldPositionRefreshCount());
                update(capture, endpoints, blocks, 12, frame(0, true), provider);
                assertEquals(0.0, tx.motionSnapshot(level).vx(), 0.0);
                assertEquals(0.0, rx.motionSnapshot(level).vz(), 0.0);
                assertEquals(1, restored.size());
                assertSame(tx, emitter());
                assertSame(rx, receiver());
                verify(restored.getFirst(), never()).onLoad();
                verify(restored.getFirst(), never()).setLevel(any());
            }
        }
        assertEquals(0, engine.emitterCount());
        assertEquals(0, engine.receiverCount());
    }

    @Test
    void ordinarySavedDataRestoresExistingRadioWithoutRebuildingMaterialGeometry() {
        var data = new CompoundTag();
        data.putInt("Frequency", 440);
        var blocks = blocks(data);
        try (var space = mockStatic(FrequencySpace.class); var provider = engine.structureProviders().registerProvider("create-test"); var capture = new CreateContraptionCapture(owner); var endpoints = new CreateMountedEndpoints(owner)) {
            space.when(() -> FrequencySpace.worldPosition(eq(level), any(Vec3.class))).thenAnswer(call -> call.getArgument(1));
            update(capture, endpoints, blocks, 10, frame(0, false), provider);
            assertEquals(440, data.getInt("Frequency"));
            var initial = emitter();
            long materialRevision = engine.structureProviders().captureRevision();
            data.putInt("Frequency", 880);
            update(capture, endpoints, blocks, 11, frame(0, false), provider);
            assertEquals(materialRevision, engine.structureProviders().captureRevision());
            assertEquals(2, restored.size());
            assertEquals(880.0, emitters.getLast().signal().frequencyHz());
            assertEquals(880, data.getInt("Frequency"));
            var found = new ArrayList<FrequencyEmitter>();
            engine.forEachMatching(new Rx(Vec3.ZERO), (emitter, signal) -> found.add(emitter));
            assertTrue(found.isEmpty());
            engine.forEachMatching(new Rx(Vec3.ZERO, 880.0), (emitter, signal) -> found.add(emitter));
            assertEquals(1, found.size());
            assertSame(emitters.getLast(), found.getFirst().sourceEndpoint());
            assertNotSame(initial, found.getFirst());
            assertEquals(1, engine.emitterCount());
            assertEquals(1, engine.receiverCount());
            blocks.put(LOCAL, new StructureBlockInfo(LOCAL, Blocks.DIRT.defaultBlockState(), data));
            update(capture, endpoints, blocks, 12, frame(0, false), provider);
            assertEquals(0, engine.emitterCount());
            assertEquals(0, engine.receiverCount());
        }
    }

    @Test
    void ordinaryBlocksAreIgnoredAndSuspendedRadioBlocksCanResume() {
        var blocks = blocks(null);
        blocks.put(LOCAL, new StructureBlockInfo(LOCAL, Blocks.STONE.defaultBlockState(), null));
        try (var space = mockStatic(FrequencySpace.class); var provider = engine.structureProviders().registerProvider("create-test"); var capture = new CreateContraptionCapture(owner); var endpoints = new CreateMountedEndpoints(owner)) {
            space.when(() -> FrequencySpace.worldPosition(eq(level), any(Vec3.class))).thenAnswer(call -> call.getArgument(1));
            update(capture, endpoints, blocks, 10, frame(0, false), provider);
            assertEquals(0, engine.emitterCount());
            assertTrue(restored.isEmpty());
            blocks.put(LOCAL, new StructureBlockInfo(LOCAL, radioState, null));
            update(capture, endpoints, blocks, 11, frame(0, false), provider);
            assertEquals(1, engine.emitterCount());
            capture.suspend();
            endpoints.update(level, blocks, capture);
            assertEquals(0, engine.emitterCount());
            assertEquals(0, engine.receiverCount());
            update(capture, endpoints, blocks, 15, frame(20, false), provider);
            assertEquals(1, engine.emitterCount());
            assertEquals(0.0, emitter().motionSnapshot(level).vx(), 0.0);
            blocks.clear();
            update(capture, endpoints, blocks, 16, frame(20, false), provider);
            assertEquals(0, engine.emitterCount());
            assertEquals(0, engine.receiverCount());
        }
    }

    @Test
    void sharedActiveBehaviorPersistsStateAndRetunesWithoutReplacingEndpoint() {
        var data = new CompoundTag();
        data.putInt("Frequency", 440);
        data.putInt("NativeMetadata", 123);
        var blocks = blocks(data);
        int[] calls = {0};
        when(radio.frequencyTick(any(BlockEntity.class))).thenAnswer(call -> {
            BlockEntity block = call.getArgument(0);
            var source = (Tx) roles.get(block).emitter();
            return (BlockFrequencyEndpoints.Tick) (activeEngine, active) -> {
                assertSame(engine, activeEngine);
                assertSame(source, active.emitter().sourceEndpoint());
                assertSame(roles.get(block).receiver(), active.receiver().sourceEndpoint());
                calls[0]++;
                if (calls[0] != 1) return false;
                source.frequency()[0] = 880;
                return true;
            };
        });
        try (var space = mockStatic(FrequencySpace.class); var provider = engine.structureProviders().registerProvider("create-test"); var capture = new CreateContraptionCapture(owner); var endpoints = new CreateMountedEndpoints(owner)) {
            space.when(() -> FrequencySpace.worldPosition(eq(level), any(Vec3.class))).thenAnswer(call -> call.getArgument(1));
            update(capture, endpoints, blocks, 10, frame(0, false), provider);
            assertEquals(1, calls[0]);
            assertSame(data, blocks.get(LOCAL).nbt());
            assertEquals(880, data.getInt("Frequency"));
            assertEquals(123, data.getInt("NativeMetadata"));
            assertFalse(data.contains("x"));
            assertFalse(data.contains("y"));
            assertFalse(data.contains("z"));
            var found = new ArrayList<FrequencyEmitter>();
            engine.forEachMatching(new Rx(Vec3.ZERO, 880.0), (emitter, signal) -> found.add(emitter));
            assertEquals(1, found.size());
            var initial = found.getFirst();
            engine.forEachMatching(new Rx(Vec3.ZERO), (emitter, signal) -> fail("Old frequency remained indexed"));
            long materialRevision = engine.structureProviders().captureRevision();
            update(capture, endpoints, blocks, 10, frame(0, false), provider);
            assertEquals(1, calls[0]);
            update(capture, endpoints, blocks, 11, frame(0, false), provider);
            assertEquals(2, calls[0]);
            assertEquals(1, restored.size());
            assertEquals(materialRevision, engine.structureProviders().captureRevision());
            verify(restored.getFirst(), times(2)).saveWithFullMetadata(nullable(HolderLookup.Provider.class));
            found.clear();
            engine.forEachMatching(new Rx(Vec3.ZERO, 880.0), (emitter, signal) -> found.add(emitter));
            assertEquals(1, found.size());
            assertSame(initial, found.getFirst());
            endpoints.close();
            assertEquals(0, engine.emitterCount());
            update(capture, endpoints, blocks, 12, frame(0, false), provider);
            assertEquals(2, restored.size());
            assertEquals(880.0, emitters.getLast().signal().frequencyHz());
            assertEquals(1, engine.emitterCount());
        }
    }

    @Test
    void activeBehaviorCreatesSavedDataOnlyWhenChangedAndPassiveBlocksDoNotSerialize() {
        var blocks = blocks(null);
        int[] calls = {0};
        when(radio.frequencyTick(any(BlockEntity.class))).thenAnswer(call -> {
            BlockEntity block = call.getArgument(0);
            var source = (Tx) roles.get(block).emitter();
            return (BlockFrequencyEndpoints.Tick) (activeEngine, active) -> {
                if (++calls[0] != 2) return false;
                source.frequency()[0] = 880;
                return true;
            };
        });
        try (var space = mockStatic(FrequencySpace.class); var provider = engine.structureProviders().registerProvider("create-test"); var capture = new CreateContraptionCapture(owner); var endpoints = new CreateMountedEndpoints(owner)) {
            space.when(() -> FrequencySpace.worldPosition(eq(level), any(Vec3.class))).thenAnswer(call -> call.getArgument(1));
            update(capture, endpoints, blocks, 10, frame(0, false), provider);
            assertNull(blocks.get(LOCAL).nbt());
            update(capture, endpoints, blocks, 11, frame(0, false), provider);
            assertEquals(880, blocks.get(LOCAL).nbt().getInt("Frequency"));
            update(capture, endpoints, blocks, 12, frame(0, false), provider);
            assertEquals(1, restored.size());
            endpoints.close();
            doReturn(null).when(radio).frequencyTick(any(BlockEntity.class));
            update(capture, endpoints, blocks, 13, frame(0, false), provider);
            update(capture, endpoints, blocks, 14, frame(0, false), provider);
            assertEquals(2, restored.size());
            verify(restored.getLast(), never()).saveWithFullMetadata(nullable(HolderLookup.Provider.class));
        }
    }

    @Test
    void sameOrdinaryDeclarationRegistersBothWorldRolesWithoutMountedFactory() {
        var block = restore(LOCAL);
        when(block.getLevel()).thenReturn(level);
        var modList = mock(ModList.class);
        try (var space = mockStatic(FrequencySpace.class); var mods = mockStatic(ModList.class)) {
            mods.when(ModList::get).thenReturn(modList);
            space.when(() -> FrequencySpace.worldPosition(eq(level), any(Vec3.class))).thenAnswer(call -> call.getArgument(1));
            try (var registration = FrequencyApi.registerBlockEndpoints(block)) {
                assertEquals(1, engine.emitterCount());
                assertEquals(1, engine.receiverCount());
                assertSame(emitters.getFirst(), emitter());
                assertSame(emitters.getFirst(), emitter().sourceEndpoint());
            }
        }
        assertEquals(0, engine.emitterCount());
        assertEquals(0, engine.receiverCount());
    }

    @Test
    void mountedRadioRetainsIdentityAcrossCarrierRotationAndParentTransition() throws ReflectiveOperationException {
        var blocks = blocks(null);
        var source = new Object();
        var parent = new CreateParentCapture();
        var anchor = new Point(20000000, 65, 0);
        var pose = new Pose3d();
        pose.rotationPoint().set(anchor.x(), anchor.y(), anchor.z());
        pose.position().set(10, 65, 0);
        pose.scale().set(1, 1, 1);
        pose.orientation().rotationY(Math.PI / 2);
        Function<Point, Point> velocity = p -> new Point(4 - 2 * (p.x() - anchor.x()), 0, 2 - 2 * (p.z() - anchor.z()));
        var before = new StructureCoordinateFrame(PIVOT, anchor, X, Y, Z);
        var after = new StructureCoordinateFrame(PIVOT, anchor, Z, Y, new Point(-1, 0, 0));
        try (var space = mockStatic(FrequencySpace.class); var provider = engine.structureProviders().registerProvider("create-test"); var capture = new CreateContraptionCapture(owner); var endpoints = new CreateMountedEndpoints(owner)) {
            space.when(() -> FrequencySpace.worldPosition(eq(level), any(Vec3.class))).thenAnswer(call -> call.getArgument(1));
            when(server.getTickCount()).thenReturn(1);
            assertTrue(capture.updateResolved(blocks, parent.capture(source, pose, before, 1, velocity), 1, () -> provider));
            endpoints.update(level, blocks, capture);
            var tx = emitter();
            var rx = receiver();
            var material = capture.materialState();
            assertEquals(10, tx.position().x, 1.0e-7);
            assertEquals(-3, tx.position().z, 1.0e-7);
            assertEquals(1, engine.emitterCount());
            assertEquals(1, engine.receiverCount());

            pose.position().set(11, 65, 0);
            when(server.getTickCount()).thenReturn(2);
            assertTrue(capture.updateResolved(blocks, parent.capture(source, pose, after, 2, velocity), 2, () -> provider));
            endpoints.update(level, blocks, capture);
            assertEquals(14, tx.position().x, 1.0e-7);
            assertEquals(65, tx.position().y, 1.0e-7);
            assertEquals(0, tx.position().z, 1.0e-7);
            assertEquals(64, tx.motionSnapshot(level).vx(), 1.0e-7);
            assertEquals(56, tx.motionSnapshot(level).vz(), 1.0e-7);
            assertEquals(tx.motionSnapshot(level), rx.motionSnapshot(level));
            var motion = tx.motionSnapshot(level);
            var target = new FrequencyMotionSnapshot(motion.x() + 20, motion.y(), motion.z(), 0, 0, 0);
            assertEquals(440 * 343.0 / (343.0 - 64), FrequencyDoppler.receivedFrequencyHz(440, 343, motion, target), 1.0e-7);
            assertSame(material, capture.materialState());
            assertSame(tx, emitter());
            assertSame(rx, receiver());

            when(server.getTickCount()).thenReturn(3);
            pose.position().set(35, 65, 0);
            assertTrue(capture.updateResolved(blocks, parent.capture(new Object(), pose, after, 3, p -> new Point(-5, 0, 0)), 3, () -> provider));
            endpoints.update(level, blocks, capture);
            assertEquals(38, tx.position().x, 1.0e-7);
            assertEquals(-5, tx.motionSnapshot(level).vx(), 1.0e-7);
            assertEquals(0, tx.motionSnapshot(level).vz(), 1.0e-7);
            assertSame(tx, emitter());
            assertSame(rx, receiver());
            assertEquals(1, restored.size());
            assertEquals(1, engine.emitterCount());
            assertEquals(1, engine.receiverCount());

            capture.suspend();
            endpoints.update(level, blocks, capture);
            assertEquals(0, engine.emitterCount());
            assertEquals(0, engine.receiverCount());
            assertFalse(engine.structureProviders().hasStructures());
        }
    }
}
