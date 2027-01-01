package com.krimzik.spectra.compat.create;

import com.krimzik.spectra.api.FrequencyApi;
import com.krimzik.spectra.api.material.StructureProviderRegistry;
import com.krimzik.spectra.api.motion.StructureCoordinateFrame;
import com.krimzik.spectra.math.WavePathGeometry.Point;
import com.simibubi.create.content.contraptions.AbstractContraptionEntity;
import com.simibubi.create.content.contraptions.Contraption;
import dev.ryanhcode.sable.companion.math.Pose3d;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate.StructureBlockInfo;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.UUID;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class CreateParentCaptureTest {
    private static final Point ZERO = new Point(0, 0, 0), X = new Point(1, 0, 0), Y = new Point(0, 1, 0), Z = new Point(0, 0, 1), PIVOT = new Point(0.5, 0.5, 0.5);
    private static final Point ANCHOR = new Point(20000000.5, 65.5, -19999999.5);
    private static final BlockPos LOCAL = new BlockPos(3, 0, 0);

    private static StructureCoordinateFrame relative(Point anchor) {
        return new StructureCoordinateFrame(PIVOT, anchor, X, Y, Z);
    }

    private static Pose3d pose() {
        var pose = new Pose3d();
        pose.rotationPoint().set(20000000, 64, -20000000);
        pose.position().set(12, 90, -5);
        pose.scale().set(2, 2, 2);
        pose.orientation().rotationY(Math.PI / 2);
        return pose;
    }

    private static Point point(Vec3 v) { return new Point(v.x, v.y, v.z); }

    private static Point project(Pose3d pose, Point p) { return point(pose.transformPosition(new Vec3(p.x(), p.y(), p.z()))); }

    private static void assertPoint(Point expected, Point actual) {
        assertEquals(expected.x(), actual.x(), 1.0e-7);
        assertEquals(expected.y(), actual.y(), 1.0e-7);
        assertEquals(expected.z(), actual.z(), 1.0e-7);
    }

    @Test
    void plotPoseAndNativePointMotionComposeOnce() {
        var pose = pose();
        var child = relative(ANCHOR);
        var capture = new CreateParentCapture();
        var parent = new Object();
        Function<Point, Point> velocity = p -> {
            var world = project(pose, p);
            return new Point(4 + 0.25 * (world.z() + 5), -2, 7 - 0.25 * (world.x() - 12));
        };
        var first = capture.capture(parent, pose, child, 1, velocity);
        assertFalse(first.continuous());
        for (int x = -5; x <= 5; x++) {
            var local = new Point(x + 0.5, 1.5, 2.5);
            var plot = child.toParent(local);
            assertPoint(project(pose, plot), first.frame().toParent(local));
            assertPoint(velocity.apply(plot), first.motion().velocityAt(local));
        }

        var moved = relative(new Point(ANCHOR.x() + 0.5, ANCHOR.y(), ANCHOR.z()));
        var second = capture.capture(parent, pose, moved, 2, velocity);
        assertTrue(second.continuous());
        var local = new Point(3.5, 1.5, 2.5);
        var carried = velocity.apply(moved.toParent(local));
        assertPoint(new Point(carried.x(), carried.y(), carried.z() - 20), second.motion().velocityAt(local));
    }

    @Test
    void rigidChildNormalizationPreservesGenuineParentScale() {
        var pose = pose();
        double c = 0.7295799851417542, s = -0.6839653849601746;
        var child = new StructureCoordinateFrame(PIVOT, ANCHOR, new Point(c, 0, -s), Y, new Point(s, 0, c));
        var capture = new CreateParentCapture();
        var sample = capture.capture(new Object(), pose, child, 1, p -> ZERO);
        assertPoint(project(pose, child.toParent(new Point(3.5, 0.5, 2.5))), sample.frame().toParent(new Point(3.5, 0.5, 2.5)));
        assertEquals(2.0, sample.materialFrame().alongX().distanceTo(ZERO), 1.0e-12);
        assertEquals(2.0, sample.materialFrame().alongZ().distanceTo(ZERO), 1.0e-12);
        assertTrue(Math.abs(sample.frame().alongX().distanceTo(ZERO) - 2.0) > 1.0e-6);
    }

    @Test
    void rotationOnlyMotionAndDiscontinuousParentsDoNotCreateFalseTranslation() {
        var pose = pose();
        var capture = new CreateParentCapture();
        var parent = new Object();
        Function<Point, Point> stationary = p -> ZERO;
        var before = relative(ANCHOR);
        capture.capture(parent, pose, before, 1, stationary);
        var after = new StructureCoordinateFrame(PIVOT, ANCHOR, Z, Y, new Point(-1, 0, 0));
        var rotated = capture.capture(parent, pose, after, 2, stationary);
        assertPoint(ZERO, rotated.motion().velocityAt(PIVOT));
        assertPoint(new Point(80, 0, 80), rotated.motion().velocityAt(new Point(2.5, 0.5, 0.5)));
        assertEquals(rotated.motion(), capture.capture(parent, pose, after, 2, stationary).motion());
        assertTrue(capture.capture(parent, pose, after, 3, stationary).motion().stationary());
        var replacement = capture.capture(new Object(), pose, before, 4, stationary);
        assertFalse(replacement.continuous());
        assertTrue(replacement.motion().stationary());
        var gap = capture.capture(parent, pose, after, 8, stationary);
        assertFalse(gap.continuous());
        assertTrue(gap.motion().stationary());
    }

    @Test
    void worldMaterialAndEndpointFramesShareOneResolvedCapture() {
        var level = mock(ServerLevel.class);
        var entity = mock(AbstractContraptionEntity.class);
        var pose = pose();
        var source = new Object();
        var parent = new CreateParentCapture();
        var blocks = Map.of(LOCAL, new StructureBlockInfo(LOCAL, Blocks.STONE.defaultBlockState(), null));
        try (var registry = new StructureProviderRegistry(level); var provider = registry.registerProvider("create"); var capture = new CreateContraptionCapture(entity)) {
            var first = parent.capture(source, pose, relative(ANCHOR), 1, p -> ZERO);
            assertTrue(capture.updateResolved(blocks, first, 1, () -> provider));
            var sample = capture.endpointCapture(entity);
            assertSame(first.frame(), sample.worldFrame());
            assertSame(sample.worldFrame(), sample.engineFrame());
            var world = first.frame().toParent(new Point(3.5, 0.5, 0.5));
            assertTrue(registry.hasStructuresNear(new Vec3(world.x(), world.y(), world.z()), 0));
            assertFalse(registry.hasStructuresNear(new Vec3(ANCHOR.x() + 3, ANCHOR.y(), ANCHOR.z()), 0));
            var material = capture.materialState();
            pose.position().set(112, 90, -5);
            var next = parent.capture(source, pose, relative(ANCHOR), 2, p -> new Point(100, 0, 0));
            assertTrue(capture.updateResolved(blocks, next, 2, () -> provider));
            assertSame(material, capture.materialState());
            assertFalse(registry.hasStructuresNear(new Vec3(world.x(), world.y(), world.z()), 0));
            assertTrue(registry.hasStructuresNear(new Vec3(world.x() + 100, world.y(), world.z()), 0));
            assertPoint(new Point(100, 0, 0), capture.endpointCapture(entity).worldMotion().velocityAt(PIVOT));
            capture.suspend();
            assertFalse(registry.hasStructures());
        }
    }

    private static AbstractContraptionEntity entity(ServerLevel level, int id, double x) {
        var entity = mock(AbstractContraptionEntity.class);
        var contraption = mock(Contraption.class);
        when(entity.level()).thenReturn(level);
        when(entity.position()).thenReturn(new Vec3(x, 65, 0));
        when(entity.chunkPosition()).thenReturn(new ChunkPos(BlockPos.containing(x, 65, 0)));
        when(entity.getId()).thenReturn(id);
        when(entity.getUUID()).thenReturn(new UUID(0, id));
        when(level.getEntity(id)).thenReturn(entity);
        when(entity.getContraption()).thenReturn(contraption);
        when(contraption.getBlocks()).thenReturn(Map.of(LOCAL, new StructureBlockInfo(LOCAL, Blocks.STONE.defaultBlockState(), null)));
        when(entity.toGlobalVector(any(Vec3.class), eq(1.0f))).thenReturn(new Vec3(x + 0.5, 65.5, 0.5));
        when(entity.applyRotation(any(Vec3.class), eq(1.0f))).thenAnswer(call -> call.getArgument(0));
        return entity;
    }

    @Test
    void nativeBearingChildUsesAlreadyPositionedAnchorAndRequiresLiveParent() {
        var level = mock(ServerLevel.class);
        var server = mock(MinecraftServer.class);
        when(level.getServer()).thenReturn(server);
        when(level.dimension()).thenReturn(Level.OVERWORLD);
        when(server.isSameThread()).thenReturn(true);
        var parent = entity(level, 11, 100);
        var child = entity(level, 12, 120);
        when(child.getVehicle()).thenReturn(parent);
        var parentContraption = parent.getContraption();
        var childId = child.getUUID();
        var registry = FrequencyApi.get(level).structureProviders();
        try (var state = new CreateStructureLifecycle.LevelState(level)) {
            state.track(parent);
            state.track(child);
            when(server.getTickCount()).thenReturn(1);
            state.update();
            assertTrue(registry.hasStructuresNear(new Vec3(103.5, 65.5, 0.5), 0));
            assertFalse(registry.hasStructuresNear(new Vec3(123.5, 65.5, 0.5), 0));
            when(parentContraption.getBearingPosOf(childId)).thenReturn(BlockPos.ZERO);
            when(server.getTickCount()).thenReturn(2);
            state.update();
            assertTrue(registry.hasStructuresNear(new Vec3(123.5, 65.5, 0.5), 0));
            assertFalse(registry.hasStructuresNear(new Vec3(223.5, 65.5, 0.5), 0));
            when(parent.isRemoved()).thenReturn(true);
            when(server.getTickCount()).thenReturn(3);
            state.update();
            assertFalse(registry.hasStructures());
        }
    }

    @Test
    void nestedBearingChainStopsWhenAnyAncestorLosesOwnershipAndResumesOnDetach() {
        var level = mock(ServerLevel.class);
        var server = mock(MinecraftServer.class);
        when(level.getServer()).thenReturn(server);
        when(level.dimension()).thenReturn(Level.OVERWORLD);
        when(server.isSameThread()).thenReturn(true);
        var hull = entity(level, 21, 100);
        var yaw = entity(level, 22, 120);
        var pitch = entity(level, 23, 140);
        when(yaw.getVehicle()).thenReturn(hull);
        when(pitch.getVehicle()).thenReturn(yaw);
        var hullContraption = hull.getContraption();
        var yawContraption = yaw.getContraption();
        var yawId = yaw.getUUID();
        var pitchId = pitch.getUUID();
        when(hullContraption.getBearingPosOf(yawId)).thenReturn(BlockPos.ZERO);
        when(yawContraption.getBearingPosOf(pitchId)).thenReturn(BlockPos.ZERO);
        var registry = FrequencyApi.get(level).structureProviders();
        var hullPoint = new Vec3(103.5, 65.5, 0.5);
        var yawPoint = new Vec3(123.5, 65.5, 0.5);
        var pitchPoint = new Vec3(143.5, 65.5, 0.5);
        try (var state = new CreateStructureLifecycle.LevelState(level)) {
            state.track(pitch);
            state.track(yaw);
            state.track(hull);
            when(server.getTickCount()).thenReturn(1);
            state.update();
            assertTrue(registry.hasStructuresNear(hullPoint, 0));
            assertTrue(registry.hasStructuresNear(yawPoint, 0));
            assertTrue(registry.hasStructuresNear(pitchPoint, 0));

            when(hullContraption.getBearingPosOf(yawId)).thenReturn(null);
            when(server.getTickCount()).thenReturn(2);
            state.update();
            assertTrue(registry.hasStructuresNear(hullPoint, 0));
            assertFalse(registry.hasStructuresNear(yawPoint, 0));
            assertFalse(registry.hasStructuresNear(pitchPoint, 0));

            when(hullContraption.getBearingPosOf(yawId)).thenReturn(BlockPos.ZERO);
            when(server.getTickCount()).thenReturn(3);
            state.update();
            assertTrue(registry.hasStructuresNear(yawPoint, 0));
            assertTrue(registry.hasStructuresNear(pitchPoint, 0));

            when(hull.isRemoved()).thenReturn(true);
            when(server.getTickCount()).thenReturn(4);
            state.update();
            assertFalse(registry.hasStructures());

            when(yaw.getVehicle()).thenReturn(null);
            when(server.getTickCount()).thenReturn(5);
            state.update();
            assertFalse(registry.hasStructuresNear(hullPoint, 0));
            assertTrue(registry.hasStructuresNear(yawPoint, 0));
            assertTrue(registry.hasStructuresNear(pitchPoint, 0));
        }
        assertFalse(registry.hasStructures());
    }
}