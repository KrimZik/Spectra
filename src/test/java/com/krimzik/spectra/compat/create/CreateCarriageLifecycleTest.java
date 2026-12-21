package com.krimzik.spectra.compat.create;

import com.krimzik.spectra.api.BlockFrequencyEndpoints;
import com.krimzik.spectra.api.FrequencyApi;
import com.simibubi.create.content.trains.entity.Carriage;
import com.simibubi.create.content.trains.entity.CarriageContraption;
import com.simibubi.create.content.trains.entity.CarriageContraptionEntity;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate.StructureBlockInfo;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import java.lang.ref.WeakReference;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class CreateCarriageLifecycleTest {
    @Test
    void nativeCarriageOwnershipMustBeAuthoritativeForTheDimension() {
        var level = mock(ServerLevel.class);
        when(level.dimension()).thenReturn(Level.OVERWORLD);
        var entity = mock(CarriageContraptionEntity.class);
        var other = mock(CarriageContraptionEntity.class);
        var contraption = mock(CarriageContraption.class);
        var carriage = mock(Carriage.class);
        var dimensional = mock(Carriage.DimensionalCarriageEntity.class);
        dimensional.entity = new WeakReference<>(other);
        when(entity.getContraption()).thenReturn(contraption);
        when(entity.level()).thenReturn(level);
        when(contraption.notInPortal()).thenReturn(true);
        assertFalse(CreateCarriageAccess.whole(level, entity));
        when(entity.getCarriage()).thenReturn(carriage);
        assertFalse(CreateCarriageAccess.whole(level, entity));
        when(carriage.getDimensionalIfPresent(Level.OVERWORLD)).thenReturn(dimensional);
        assertFalse(CreateCarriageAccess.whole(level, entity));
        dimensional.entity = new WeakReference<>(entity);
        assertTrue(CreateCarriageAccess.whole(level, entity));
        when(contraption.notInPortal()).thenReturn(false);
        assertFalse(CreateCarriageAccess.whole(level, entity));
        when(contraption.notInPortal()).thenReturn(true);
        dimensional.entity.clear();
        assertFalse(CreateCarriageAccess.whole(level, entity));
        verify(carriage, never()).getDimensional(Level.OVERWORLD);
    }

    private static CarriageContraptionEntity entity(ServerLevel level, int id, double x) {
        var entity = mock(CarriageContraptionEntity.class);
        var contraption = mock(CarriageContraption.class);
        var pos = new BlockPos(3, 0, 0);
        var blocks = Map.of(pos, new StructureBlockInfo(pos, Blocks.STONE.defaultBlockState(), null));
        when(entity.getContraption()).thenReturn(contraption);
        when(contraption.getBlocks()).thenReturn(blocks);
        when(entity.level()).thenReturn(level);
        when(entity.getId()).thenReturn(id);
        when(level.getEntity(id)).thenReturn(entity);
        when(entity.toGlobalVector(any(Vec3.class), eq(1.0f))).thenReturn(new Vec3(x + 0.5, 65.5, 0.5));
        when(entity.applyRotation(any(Vec3.class), eq(1.0f))).thenAnswer(call -> call.getArgument(0));
        return entity;
    }

    @Test
    void replacementAndSuspensionRemoveOldMaterialsBeforePublishingNew() {
        var level = mock(ServerLevel.class);
        var server = mock(MinecraftServer.class);
        when(level.getServer()).thenReturn(server);
        when(level.dimension()).thenReturn(Level.OVERWORLD);
        when(server.isSameThread()).thenReturn(true);
        var first = entity(level, 11, 0);
        var replacement = entity(level, 12, 20);
        var registry = FrequencyApi.get(level).structureProviders();
        try (var access = mockStatic(CreateCarriageAccess.class); var state = new CreateStructureLifecycle.LevelState(level)) {
            access.when(() -> CreateCarriageAccess.whole(level, first)).thenReturn(true);
            access.when(() -> CreateCarriageAccess.whole(level, replacement)).thenReturn(true);
            access.when(() -> CreateCarriageAccess.otherRepresentations(first)).thenReturn(List.of());
            access.when(() -> CreateCarriageAccess.otherRepresentations(replacement)).thenReturn(List.of());
            state.track(first);
            state.track(replacement);
            assertFalse(state.empty());
            when(server.getTickCount()).thenReturn(1);
            state.update();
            assertFalse(registry.hasStructures());
            access.when(() -> CreateCarriageAccess.supported(level, first)).thenReturn(true);
            when(server.getTickCount()).thenReturn(2);
            state.update();
            assertTrue(registry.hasStructuresNear(new Vec3(3.5, 65.5, 0.5), 0.0));
            access.when(() -> CreateCarriageAccess.supported(level, first)).thenReturn(false);
            access.when(() -> CreateCarriageAccess.supported(level, replacement)).thenReturn(true);
            when(server.getTickCount()).thenReturn(3);
            state.update();
            assertFalse(registry.hasStructuresNear(new Vec3(3.5, 65.5, 0.5), 0.0));
            assertTrue(registry.hasStructuresNear(new Vec3(23.5, 65.5, 0.5), 0.0));
            state.untrack(first);
            assertTrue(registry.hasStructures());
            access.when(() -> CreateCarriageAccess.supported(level, replacement)).thenReturn(false);
            when(server.getTickCount()).thenReturn(4);
            state.update();
            assertFalse(registry.hasStructures());
            access.when(() -> CreateCarriageAccess.supported(level, replacement)).thenReturn(true);
            when(server.getTickCount()).thenReturn(5);
            state.update();
            assertTrue(registry.hasStructures());
            when(level.getEntity(12)).thenReturn(null);
            when(server.getTickCount()).thenReturn(6);
            state.update();
            assertTrue(state.empty());
            assertFalse(registry.hasStructures());
        }
    }

    private static void bind(Carriage carriage, CarriageContraptionEntity entity, ServerLevel level) {
        var dimensional = mock(Carriage.DimensionalCarriageEntity.class);
        dimensional.entity = new WeakReference<>(entity);
        when(entity.getCarriage()).thenReturn(carriage);
        var dimension = level.dimension();
        when(carriage.getDimensionalIfPresent(dimension)).thenReturn(dimensional);
    }

    private static void present(Carriage carriage, CarriageContraptionEntity... entities) {
        doAnswer(call -> {
            Consumer<CarriageContraptionEntity> callback = call.getArgument(0);
            for (var entity : entities) callback.accept(entity);
            return null;
        }).when(carriage).forEachPresentEntity(any());
    }

    @Test
    void nativeVisibilityPartitionsBlocksAndExcludesTheSeamAndOverlap() {
        var origin = mock(ServerLevel.class);
        var destination = mock(ServerLevel.class);
        when(origin.dimension()).thenReturn(Level.OVERWORLD);
        when(destination.dimension()).thenReturn(Level.NETHER);
        var first = entity(origin, 11, 0);
        var second = entity(destination, 12, 20);
        var carriage = mock(Carriage.class);
        bind(carriage, first, origin);
        bind(carriage, second, destination);
        present(carriage, first, second);
        var a = (CarriageContraption) first.getContraption();
        var b = (CarriageContraption) second.getContraption();
        var left = new BlockPos(1, 0, 0);
        var seam = new BlockPos(2, 0, 0);
        var right = new BlockPos(3, 0, 0);
        var blocks = new HashMap<BlockPos, StructureBlockInfo>();
        for (var pos : List.of(left, seam, right)) blocks.put(pos, new StructureBlockInfo(pos, Blocks.STONE.defaultBlockState(), null));
        when(a.getBlocks()).thenReturn(blocks);
        when(b.getBlocks()).thenReturn(new HashMap<>(blocks));
        int[] cutoff = {2, 2};
        when(a.isHiddenInPortal(any(BlockPos.class))).thenAnswer(call -> call.<BlockPos>getArgument(0).getX() >= cutoff[0]);
        when(b.isHiddenInPortal(any(BlockPos.class))).thenAnswer(call -> call.<BlockPos>getArgument(0).getX() <= cutoff[1]);
        var firstSlice = new CreateCarriageSlice();
        var secondSlice = new CreateCarriageSlice();
        assertEquals(Set.of(left), firstSlice.blocks(origin, first).keySet());
        assertEquals(Set.of(right), secondSlice.blocks(destination, second).keySet());
        assertFalse(CreateCarriageAccess.visible(a, List.of(b), seam));
        assertFalse(CreateCarriageAccess.visible(b, List.of(a), seam));
        cutoff[0] = 4;
        assertEquals(Set.of(left, seam), firstSlice.blocks(origin, first).keySet());
        assertTrue(secondSlice.blocks(destination, second).isEmpty());
        cutoff[1] = 4;
        assertEquals(blocks.keySet(), firstSlice.blocks(origin, first).keySet());
        assertTrue(secondSlice.blocks(destination, second).isEmpty());
        present(carriage, first);
        when(a.notInPortal()).thenReturn(true);
        assertSame(blocks, firstSlice.blocks(origin, first));
    }

    @Test
    void joiningAndChangedRadioDataSynchronizeWithoutAliasingOrOverwritingUnrelatedFields() {
        var origin = mock(ServerLevel.class);
        var destination = mock(ServerLevel.class);
        when(origin.dimension()).thenReturn(Level.OVERWORLD);
        when(destination.dimension()).thenReturn(Level.NETHER);
        var first = entity(origin, 11, 0);
        var second = entity(destination, 12, 20);
        var carriage = mock(Carriage.class);
        bind(carriage, first, origin);
        bind(carriage, second, destination);
        present(carriage, first, second);
        var pos = new BlockPos(3, 0, 0);
        var block = mock(Block.class, withSettings().extraInterfaces(BlockFrequencyEndpoints.class));
        var state = mock(BlockState.class);
        when(state.getBlock()).thenReturn(block);
        var original = new CompoundTag();
        original.putInt("Frequency", 880);
        original.putInt("Foreign", 77);
        var stale = new CompoundTag();
        stale.putInt("Frequency", 440);
        var firstBlocks = new HashMap<BlockPos, StructureBlockInfo>();
        var secondBlocks = new HashMap<BlockPos, StructureBlockInfo>();
        firstBlocks.put(pos, new StructureBlockInfo(pos, state, original));
        secondBlocks.put(pos, new StructureBlockInfo(pos, state, stale));
        var a = first.getContraption();
        var b = second.getContraption();
        when(a.getBlocks()).thenReturn(firstBlocks);
        when(b.getBlocks()).thenReturn(secondBlocks);
        CreateCarriageAccess.synchronizeJoining(second, other -> other == first);
        var restored = secondBlocks.get(pos).nbt();
        assertEquals(original, restored);
        assertNotSame(original, restored);
        restored.putInt("Foreign", 99);
        var before = new CompoundTag();
        before.putInt("Frequency", 880);
        before.putInt("Obsolete", 1);
        var saved = new CompoundTag();
        saved.putInt("Frequency", 1320);
        restored.putInt("Obsolete", 1);
        original.putInt("Frequency", 1320);
        CreateCarriageAccess.synchronizeChange(first, pos, firstBlocks.get(pos), before, saved);
        assertSame(restored, secondBlocks.get(pos).nbt());
        assertEquals(1320, restored.getInt("Frequency"));
        assertEquals(99, restored.getInt("Foreign"));
        assertFalse(restored.contains("Obsolete"));
        assertEquals(77, original.getInt("Foreign"));
    }

    @Test
    void oneLogicalRadioClaimsAtMostOneRuntimeTickAcrossRepresentations() {
        var carriage = mock(Carriage.class);
        var other = mock(Carriage.class);
        var pos = new BlockPos(3, 0, 0);
        assertTrue(CreateCarriageAccess.claimTick(carriage, 10, pos));
        assertFalse(CreateCarriageAccess.claimTick(carriage, 10, pos));
        assertTrue(CreateCarriageAccess.claimTick(carriage, 10, pos.above()));
        assertTrue(CreateCarriageAccess.claimTick(other, 10, pos));
        assertTrue(CreateCarriageAccess.claimTick(carriage, 11, pos));
        assertFalse(CreateCarriageAccess.claimTick(carriage, 11, pos));
    }
}
