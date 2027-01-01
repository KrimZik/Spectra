package com.krimzik.spectra.compat.create;

import com.krimzik.spectra.api.material.FrequencyMaterialRules;
import com.krimzik.spectra.api.material.StructureProviderRegistry;
import com.krimzik.spectra.api.motion.StructureCoordinateFrame;
import com.krimzik.spectra.math.WavePathGeometry.Point;
import com.simibubi.create.content.contraptions.AbstractContraptionEntity;
import com.simibubi.create.content.contraptions.Contraption;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate.StructureBlockInfo;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class CreateContraptionCaptureTest {
    private static final Point PIVOT = new Point(0.5, 0.5, 0.5), X = new Point(1, 0, 0), Y = new Point(0, 1, 0), Z = new Point(0, 0, 1);
    private static final BlockPos LOCAL = new BlockPos(3, 0, 0);

    private static StructureCoordinateFrame frame(double x) {
        return new StructureCoordinateFrame(PIVOT, new Point(x + 0.5, 65.5, 0.5), X, Y, Z);
    }

    private static Map<BlockPos, StructureBlockInfo> blocks() {
        var blocks = new HashMap<BlockPos, StructureBlockInfo>();
        blocks.put(LOCAL, block(LOCAL, Blocks.STONE.defaultBlockState(), null));
        return blocks;
    }

    private static StructureBlockInfo block(BlockPos pos, BlockState state, CompoundTag tag) {
        return new StructureBlockInfo(pos, state, tag);
    }

    @Test
    void unchangedMaterialAndNbtOnlyEditsPreservePublication() {
        var blocks = blocks();
        try (var registry = new StructureProviderRegistry(mock(ServerLevel.class)); var provider = registry.registerProvider("create"); var capture = new CreateContraptionCapture(new Object())) {
            assertTrue(capture.update(blocks, frame(0), 1, () -> provider));
            long initial = registry.captureRevision();
            assertTrue(capture.update(blocks, frame(0), 2, () -> provider));
            assertEquals(initial, registry.captureRevision());
            var tag = new CompoundTag();
            tag.putInt("Counter", 42);
            blocks.put(LOCAL, block(LOCAL, Blocks.STONE.defaultBlockState(), tag));
            assertTrue(capture.update(blocks, frame(0), 3, () -> provider));
            assertEquals(initial, registry.captureRevision());
            assertTrue(registry.hasStructuresNear(new Vec3(3.5, 65.5, 0.5), 0.0));
        }
    }

    @Test
    void translationRotationAndStoppingPublishWorldBoundsAndMotion() {
        var blocks = blocks();
        try (var registry = new StructureProviderRegistry(mock(ServerLevel.class)); var provider = registry.registerProvider("create"); var capture = new CreateContraptionCapture(new Object())) {
            capture.update(blocks, frame(0), 1, () -> provider);
            long initial = registry.captureRevision();
            var rotated = new StructureCoordinateFrame(PIVOT, new Point(20.5, 65.5, 0.5), Z, Y, new Point(-1, 0, 0));
            capture.update(blocks, rotated, 2, () -> provider);
            assertTrue(registry.captureRevision() > initial);
            assertFalse(registry.hasStructuresNear(new Vec3(3.5, 65.5, 0.5), 0.0));
            assertTrue(registry.hasStructuresNear(new Vec3(20.5, 65.5, 3.5), 0.0));
            long moving = registry.captureRevision();
            capture.update(blocks, rotated, 3, () -> provider);
            assertTrue(registry.captureRevision() > moving);
            long stopped = registry.captureRevision();
            capture.update(blocks, rotated, 4, () -> provider);
            assertEquals(stopped, registry.captureRevision());
        }
    }

    @Test
    void sameSizeReplacementAndRulesReloadRefreshMaterials() {
        var blocks = blocks();
        try (var registry = new StructureProviderRegistry(mock(ServerLevel.class)); var provider = registry.registerProvider("create"); var capture = new CreateContraptionCapture(new Object())) {
            capture.update(blocks, frame(0), 1, () -> provider);
            long initial = registry.captureRevision();
            blocks.put(LOCAL, block(LOCAL, Blocks.IRON_BLOCK.defaultBlockState(), null));
            capture.update(blocks, frame(0), 2, () -> provider);
            assertTrue(registry.captureRevision() > initial);
            long replaced = registry.captureRevision();
            FrequencyMaterialRules.replaceOverrides(List.of());
            capture.update(blocks, frame(0), 3, () -> provider);
            assertTrue(registry.captureRevision() > replaced);
        } finally {
            FrequencyMaterialRules.replaceOverrides(List.of());
        }
    }

    @Test
    void emptyAndOversizedBoundsDoNotRegisterAndValidBoundsRecover() {
        var blocks = blocks();
        var requests = new AtomicInteger();
        try (var registry = new StructureProviderRegistry(mock(ServerLevel.class)); var provider = registry.registerProvider("create"); var capture = new CreateContraptionCapture(new Object())) {
            assertTrue(capture.update(Map.of(), frame(0), 1, () -> { requests.incrementAndGet(); return provider; }));
            var far = new BlockPos(1000000, 1000000, 1000000);
            blocks.put(far, block(far, Blocks.STONE.defaultBlockState(), null));
            assertFalse(capture.update(blocks, frame(0), 2, () -> { requests.incrementAndGet(); return provider; }));
            assertEquals(0, requests.get());
            assertFalse(registry.hasStructures());
            blocks.remove(far);
            assertTrue(capture.update(blocks, frame(0), 3, () -> provider));
            assertTrue(registry.hasStructures());
            blocks.clear();
            assertTrue(capture.update(blocks, frame(0), 4, () -> provider));
            assertFalse(registry.hasStructures());
        }
    }

    @Test
    void suspendedCaptureCanResumeButClosedCaptureCannotPublish() {
        var blocks = blocks();
        try (var registry = new StructureProviderRegistry(mock(ServerLevel.class)); var provider = registry.registerProvider("create"); var capture = new CreateContraptionCapture(new Object())) {
            capture.update(blocks, frame(0), 1, () -> provider);
            capture.suspend();
            assertFalse(registry.hasStructures());
            capture.suspend();
            capture.update(blocks, frame(20), 10, () -> provider);
            assertTrue(registry.hasStructures());
            capture.close();
            assertFalse(registry.hasStructures());
            capture.close();
            assertThrows(IllegalStateException.class, () -> capture.update(blocks, frame(0), 11, () -> provider));
        }
    }

    @Test
    void materialGeometryRemovesFloatScaleWithoutChangingNativeEndpoints() {
        var entity = mock(AbstractContraptionEntity.class);
        var provider = mock(StructureProviderRegistry.Provider.class);
        var registered = mock(StructureProviderRegistry.Structure.class);
        when(provider.register(eq(entity), anyMap(), any(), eq(1L), any(), any(), any())).thenReturn(registered);
        double c = 0.7295799851417542, s = -0.6839653849601746;
        var raw = new StructureCoordinateFrame(PIVOT, new Point(297.5, 69.5, -443.5), new Point(c, 0, -s), Y, new Point(s, 0, c));
        try (var capture = new CreateContraptionCapture(entity)) {
            assertTrue(capture.update(blocks(), raw, 1, () -> provider));
            var captor = org.mockito.ArgumentCaptor.forClass(StructureCoordinateFrame.class);
            verify(provider).register(eq(entity), anyMap(), any(), eq(1L), any(), captor.capture(), any());
            var material = captor.getValue();
            assertSame(raw, capture.endpointCapture(entity).worldFrame());
            assertSame(raw, capture.endpointCapture(entity).engineFrame());
            assertEquals(1.0, material.alongX().distanceTo(new Point(0, 0, 0)), 1.0e-15);
            assertEquals(1.0, material.alongZ().distanceTo(new Point(0, 0, 0)), 1.0e-15);
            assertNotEquals(raw.alongX(), material.alongX());
            assertTrue(capture.update(blocks(), raw, 2, () -> provider));
            verify(registered, never()).publishPose(any(), any());
        }
    }

    @Test
    void createFrameSamplesRotationIndependentOfWorldTranslation() {
        var entity = mock(AbstractContraptionEntity.class);
        var level = mock(ServerLevel.class);
        var server = mock(MinecraftServer.class);
        when(entity.level()).thenReturn(level);
        when(level.getServer()).thenReturn(server);
        when(server.isSameThread()).thenReturn(true);
        var contraption = mock(Contraption.class);
        when(entity.getContraption()).thenReturn(contraption);
        when(entity.toGlobalVector(any(Vec3.class), eq(1.0f))).thenReturn(new Vec3(20000000.5, 65.5, -19999999.5));
        when(entity.applyRotation(any(Vec3.class), eq(1.0f))).thenAnswer(invocation -> {
            Vec3 point = invocation.getArgument(0);
            return new Vec3(point.z == 0.0 ? 0.0 : -point.z, point.y, point.x);
        });
        var frame = CreateCoordinateCapture.captureRelativeToAnchorFrame(entity);
        assertEquals(new Point(20000000.5, 65.5, -19999996.5), frame.toParent(new Point(3.5, 0.5, 0.5)));
        assertEquals(Z, frame.alongX());
        assertEquals(Y, frame.alongY());
        assertEquals(new Point(-1, 0, 0), frame.alongZ());
    }
}
