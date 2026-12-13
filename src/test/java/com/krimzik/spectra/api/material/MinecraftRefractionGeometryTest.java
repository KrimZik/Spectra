package com.krimzik.spectra.api.material;

import com.krimzik.spectra.math.WavePathGeometry;
import com.krimzik.spectra.math.WaveParallelPathSolver;
import com.krimzik.spectra.math.WavePathSolver;
import com.krimzik.spectra.propagation.WaveMedium;
import dev.ryanhcode.sable.companion.math.Pose3d;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3d;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

class MinecraftRefractionGeometryTest {
    private static final ResourceLocation AIR = FrequencyMaterialClassifier.AIR;
    private static final ResourceLocation STONE = FrequencyMaterialClassifier.STONE;
    private static final double SPEED = 299_792_458.0;
    private static final double FREQUENCY = 915_000_000.0;

    @BeforeEach
    void setup() {
        FrequencyMaterialRules.replaceMaterials(List.of(), Map.of(STONE, new FrequencyMaterialRules.Properties(null, null, null, null, 0.5)));
    }

    @AfterEach
    void cleanup() {
        FrequencyMaterialRules.replaceOverrides(List.of());
    }

    private static MinecraftCombinedWavePath wave() {
        var resolver = new MinecraftWaveMediumResolver(new WaveMedium(343.0, 1.0, 0.0), Map.of(STONE, new WaveMedium(3000.0, 3.0, 0.0)), List.of());
        return new MinecraftCombinedWavePath(new MinecraftMaterialPropagation(mock(ServerLevel.class)), resolver);
    }

    @Test
    void rotatedShipEntryAndExitPreserveTheActualPlane() {
        var overlay = new MaterialPathOverlay();
        overlay.resetWithNormals();
        overlay.acceptWithLoss(AIR, 0.0, 1.0, 0, 0.0);
        var normal = new WavePathGeometry.Point(0.6, 0.8, 0.0);
        int segment = overlay.addOrientedShip(STONE, 0.25, 0.75, 3.0, new WaveMaterialGeometry.ShipFrame(new Object(), new Pose3d()), normal, 0, Double.NaN);
        overlay.closeOrientedShip(segment, 0.75, normal, 0, Double.NaN);
        var start = new Vec3(0, 0, 0);
        var end = new Vec3(8, 4, 1);
        var candidate = new MinecraftRefractionCandidate();
        var wave = wave();
        assertEquals(wave.factorSnapshotCombined(overlay, start.distanceTo(end), FREQUENCY, true), wave.factorSnapshotCombinedWithRefractionCandidate(overlay, start, end, FREQUENCY, SPEED, true, candidate), 0.0);
        assertTrue(candidate.chain().parallel());
        assertEquals(2, candidate.chain().boundaryCount());
        assertEquals(normal, candidate.chain().normal(0));
        assertEquals(normal, candidate.chain().normal(1));
        assertEquals(AIR, candidate.materialBefore(0));
        assertEquals(STONE, candidate.materialAfter(0));
        assertEquals(STONE, candidate.materialBefore(1));
        assertEquals(AIR, candidate.materialAfter(1));
        assertFalse(candidate.worldFace(0));
        var path = new WaveParallelPathSolver.Path();
        assertTrue(candidate.chain().solveParallelInto(new WaveParallelPathSolver(), path));
        double projection = normal.x() * end.x + normal.y() * end.y;
        assertEquals(projection * 0.25, path.x(0) * normal.x() + path.y(0) * normal.y(), 1.0e-12);
        assertEquals(projection * 0.75, path.x(1) * normal.x() + path.y(1) * normal.y(), 1.0e-12);
    }

    @Test
    void missingExitAndOverlappingShipBoundariesAreNotInvented() {
        var overlay = new MaterialPathOverlay();
        var start = new Vec3(0, 0, 0);
        var end = new Vec3(8, 4, 1);
        var normal = new WavePathGeometry.Point(0.6, 0.8, 0.0);
        var candidate = new MinecraftRefractionCandidate();
        var wave = wave();
        overlay.resetWithNormals();
        overlay.acceptWithLoss(AIR, 0.0, 1.0, 0, 0.0);
        int first = overlay.addOrientedShip(STONE, 0.25, 0.75, 3.0, new WaveMaterialGeometry.ShipFrame(new Object(), new Pose3d()), normal, 0, Double.NaN);
        overlay.closeOrientedShip(first, 0.75, normal, 0, Double.NaN);
        int second = overlay.addOrientedShip(STONE, 0.25, 0.75, 3.0, new WaveMaterialGeometry.ShipFrame(new Object(), new Pose3d()), normal, 0, Double.NaN);
        overlay.closeOrientedShip(second, 0.75, normal, 0, Double.NaN);
        assertTrue(Double.isFinite(wave.factorSnapshotCombinedWithRefractionCandidate(overlay, start, end, FREQUENCY, SPEED, true, candidate)));
        assertFalse(candidate.chain().parallel());
        assertNull(candidate.chain().normal(0));
        assertNull(candidate.chain().normal(1));
        overlay.resetWithNormals();
        overlay.acceptWithLoss(AIR, 0.0, 1.0, 0, 0.0);
        overlay.addOrientedShip(STONE, 0.25, 0.75, 3.0, new WaveMaterialGeometry.ShipFrame(new Object(), new Pose3d()), normal, 0, Double.NaN);
        assertTrue(Double.isFinite(wave.factorSnapshotCombinedWithRefractionCandidate(overlay, start, end, FREQUENCY, SPEED, true, candidate)));
        assertEquals(normal, candidate.chain().normal(0));
        assertNull(candidate.chain().normal(1));
        assertFalse(candidate.chain().parallel());
    }

    @Test
    void transformedNormalMatchesExistingReflectionGeometry() {
        var pose = new Pose3d();
        pose.position().set(100, 70, -50);
        pose.rotationPoint().set(20, 64, 30);
        pose.orientation().rotationY(0.63);
        pose.scale().set(2, 3, 4);
        var x = new WavePathGeometry.Point(1, 0, 0);
        var y = new WavePathGeometry.Point(0, 1, 0);
        var z = new WavePathGeometry.Point(0, 0, 1);
        var local = new WavePathSolver.Surface(new WavePathGeometry.Point(21, 65, 31), x, y, z, 0.5, 0.5, 0.75, true);
        var expected = WaveReceptionReflection.transformSurface(local, pose).normal();
        var actual = FrequencySableReceptionSnapshot.transformedNormal(pose, 1, new Vector3d());
        assertNotNull(actual);
        assertEquals(expected.x(), actual.x(), 1.0e-12);
        assertEquals(expected.y(), actual.y(), 1.0e-12);
        assertEquals(expected.z(), actual.z(), 1.0e-12);
        assertNull(FrequencySableReceptionSnapshot.transformedNormal(pose, 3, new Vector3d()));
        pose.scale().set(0, 3, 4);
        assertNull(FrequencySableReceptionSnapshot.transformedNormal(pose, 1, new Vector3d()));
    }

    @Test
    void sharedCellGridFindsFiniteInterfacesAndRejectsMissingGeometry() {
        var geometry = WaveMaterialGeometry.capture((x, y, z) -> x == 1 && y == 0 ? STONE : AIR, 0, 0, 0, 1, 1, 0);
        var grid = new WaveMaterialGeometry.CellGrid(geometry, new ResourceLocation[]{AIR, STONE, AIR, AIR}, new Object[4], 0, 0, 0, 0, 2, 2, 1);
        var tiles = List.of(grid);
        assertTrue(WaveMaterialGeometry.matchesMaterialInterface(tiles, 1, 1.0, 1.0, 0.5, 0.5, AIR, STONE));
        assertFalse(WaveMaterialGeometry.matchesMaterialInterface(tiles, 1, 1.0, 1.0, 1.5, 0.5, AIR, STONE));
        assertFalse(WaveMaterialGeometry.matchesMaterialInterface(tiles, 1, 1.0, 1.1, 0.5, 0.5, AIR, STONE));
        assertFalse(WaveMaterialGeometry.matchesMaterialInterface(tiles, 1, 1.0, 1.0, 0.5, 0.5, STONE, AIR));
        assertFalse(WaveMaterialGeometry.matchesMaterialInterface(tiles, 1, 1.0, 1.0, -0.5, 0.5, AIR, STONE));
        var missing = new WaveMaterialGeometry.CellGrid(geometry, new ResourceLocation[]{AIR, null, AIR, AIR}, new Object[4], 0, 0, 0, 0, 2, 2, 1);
        assertFalse(WaveMaterialGeometry.matchesMaterialInterface(List.of(missing), 1, 1.0, 1.0, 0.5, 0.5, AIR, STONE));
    }

    @Test
    void sharedFiniteFacesRejectExposedSeamsAndMissingCoverage() {
        var geometry = WaveMaterialGeometry.capture((x, y, z) -> x == 1 ? STONE : AIR, 0, 0, 0, 1, 1, 1);
        var cells = new ResourceLocation[]{AIR, STONE, AIR, STONE, AIR, STONE, AIR, STONE};
        var grid = new WaveMaterialGeometry.CellGrid(geometry, cells, new Object[8], 0, 0, 0, 0, 2, 2, 2);
        var tiles = List.of(grid);
        assertTrue(WaveMaterialGeometry.matchesMaterialInterface(tiles, 1, 1.0, 1.0, 1.0, 1.0, AIR, STONE));
        assertFalse(WaveMaterialGeometry.matchesMaterialInterface(tiles, 1, 1.0, 1.0, 0.0, 0.5, AIR, STONE));
        cells[1] = AIR;
        assertFalse(WaveMaterialGeometry.matchesMaterialInterface(tiles, 1, 1.0, 1.0, 1.0, 1.0, AIR, STONE));
        cells[1] = null;
        assertFalse(WaveMaterialGeometry.matchesMaterialInterface(tiles, 1, 1.0, 1.0, 0.5, 0.5, AIR, STONE));
    }

    @Test
    void localFiniteFacesUseCapturedOwnerAndInversePoseInBothDirections() {
        var geometry = WaveMaterialGeometry.capture((x, y, z) -> x == 1 && y == 0 ? STONE : AIR, 0, 0, 0, 1, 1, 0);
        var grid = new WaveMaterialGeometry.CellGrid(geometry, new ResourceLocation[]{AIR, STONE, AIR, AIR}, new Object[4], 0, 0, 0, 0, 2, 2, 1);
        var tiles = List.of(grid);
        var scratch = new Vector3d();
        var source = new Object();
        var random = new java.util.Random(712);
        for (int i = 0; i < 128; i++) {
            var pose = new Pose3d();
            pose.position().set(100 + i, 70, -50);
            pose.rotationPoint().set(0.5, 0.5, 0.5);
            pose.orientation().rotationY(random.nextDouble() * 6.0 - 3.0);
            pose.scale().set(0.5 + random.nextDouble(), 1.0 + random.nextDouble(), 0.5 + random.nextDouble());
            var frame = new WaveMaterialGeometry.ShipFrame(source, pose);
            assertTrue(frame.matches(source, new Pose3d(pose)));
            assertFalse(frame.matches(new Object(), pose));
            var moved = new Pose3d(pose);
            moved.position().set(100 + i, 71, -50);
            assertFalse(frame.matches(source, moved));
            var hit = pose.transformPosition(new Vec3(1.0, 0.5, 0.5));
            assertTrue(WaveMaterialGeometry.matchesShipInterface(tiles, pose, scratch, 1, 1.0, hit.x, hit.y, hit.z, AIR, STONE));
            assertTrue(WaveMaterialGeometry.matchesShipInterface(tiles, pose, scratch, -1, 1.0, hit.x, hit.y, hit.z, STONE, AIR));
            assertFalse(WaveMaterialGeometry.matchesShipInterface(tiles, pose, scratch, 1, 1.0, hit.x, hit.y, hit.z, STONE, AIR));
            var hole = pose.transformPosition(new Vec3(1.0, 1.5, 0.5));
            assertFalse(WaveMaterialGeometry.matchesShipInterface(tiles, pose, scratch, 1, 1.0, hole.x, hole.y, hole.z, AIR, STONE));
            var edge = pose.transformPosition(new Vec3(1.0, 1.0, 0.5));
            assertFalse(WaveMaterialGeometry.matchesShipInterface(tiles, pose, scratch, 1, 1.0, edge.x, edge.y, edge.z, AIR, STONE));
        }
    }
}
