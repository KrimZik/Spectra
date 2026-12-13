package com.krimzik.spectra.api.material;

import com.krimzik.spectra.math.WavePathGeometry;
import com.krimzik.spectra.propagation.geometry.SegmentAabbClip;
import dev.ryanhcode.sable.companion.math.Pose3d;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

class CapturedMaterialTraversalTest {
    private boolean enabled;

    @BeforeEach
    void setup() {
        enabled = FrequencyMaterialAttenuation.enabled();

        FrequencyMaterialAttenuation.setEnabled(true);
        FrequencyMaterialRules.replaceOverrides(List.of());
        MinecraftRefractedWorldPathTest.configure(0.5, null);
    }

    @AfterEach
    void cleanup() {
        FrequencyMaterialAttenuation.setEnabled(enabled);
        FrequencyMaterialRules.replaceOverrides(List.of());
    }

    private record Run(ResourceLocation material, double from, double to, int axes, double loss) {}

    private static List<Run> runs(MaterialPathOverlay overlay) {
        var result = new ArrayList<Run>();
        assertTrue(overlay.replayWithLoss(new FrequencyMaterialAttenuation.MaterialSegmentConsumer() {
            @Override
            public void accept(ResourceLocation material, double from, double to, int axes) {
                fail("Missing material loss");
            }

            @Override
            public void acceptWithLoss(ResourceLocation material, double from, double to, int axes, double loss) {
                result.add(new Run(material, from, to, axes, loss));
            }
        }));
        return result;
    }

    private static Vec3 at(Vec3 start, Vec3 end, double t) {
        return new Vec3(Math.fma(end.x - start.x, t, start.x), Math.fma(end.y - start.y, t, start.y), Math.fma(end.z - start.z, t, start.z));
    }

    private static void legacy(MaterialPathOverlay overlay, FrequencyMaterialWorldSnapshot world, FrequencyMaterialWorldSnapshot ship, Vec3 start, Vec3 end, Vec3 localStart, Vec3 localEnd, double enter, double exit) {
        overlay.reset();
        assertTrue(Double.isFinite(FrequencyMaterialAttenuation.factorSnapshotWithMaterials(world, start, end, overlay)));
        assertTrue(Double.isFinite(FrequencyMaterialAttenuation.factorSnapshotRelativeToAirWithMaterials(ship, localStart, localEnd, new FrequencyMaterialAttenuation.MaterialSegmentConsumer() {
            @Override
            public void accept(ResourceLocation material, double from, double to, int axes) {
                fail("Missing material loss");
            }

            @Override
            public void acceptWithLoss(ResourceLocation material, double from, double to, int axes, double loss) {
                overlay.addSnapshotShip(material, Math.fma(from, exit - enter, enter), Math.fma(to, exit - enter, enter), loss);
            }
        })));
    }

    @Test
    void capturedSpansPreserveMergedMaterialsAndExactLosses() {
        var world = MinecraftRefractedWorldPathTest.snapshot(false, -1, -1, -1, -1);
        var ship = MinecraftRefractedWorldPathTest.slab();
        var reference = new MaterialPathOverlay();
        var random = new Random(14);
        for (int i = 0; i < 512; i++) {
            var start = new Vec3(0.25 + random.nextDouble() * 2.0, 66.5, 0.25 + random.nextDouble() * 4.0);
            var end = new Vec3(12.0 + random.nextDouble() * 3.0, 66.5, 8.0 + random.nextDouble() * 5.0);
            if ((i & 1) != 0) {
                var swap = start;
                start = end;
                end = swap;
            }

            double enter = 0.1 + random.nextDouble() * 0.2, exit = 0.7 + random.nextDouble() * 0.2;
            var a = at(start, end, enter);
            var b = at(start, end, exit);
            legacy(reference, world, ship, start, end, a, b, enter, exit);
            var workspace = CapturedMaterialTraversal.acquire(false);
            try {
                assertTrue(workspace.collectWorld(world, start, end));
                assertTrue(workspace.collectShip(ship, a, b, enter, exit));
                assertEquals(runs(reference), runs(workspace.overlay));
            } finally {
                workspace.release();
            }
        }
    }

    @Test
    void clippedShipPathsPreserveLocalGeometryAndWorldFractions() {
        var world = MinecraftRefractedWorldPathTest.snapshot(false, -1, -1, -1, -1);
        var ship = MinecraftRefractedWorldPathTest.slab();
        var reference = new MaterialPathOverlay();
        var box = new WaveMaterialGeometryCache.Bounds(2, 64, 2, 10, 79, 13);
        var interval = new SegmentAabbClip.Interval();
        var pose = new Pose3d();
        pose.rotationPoint().set(8.0, 66.5, 8.0);
        pose.position().set(8.0, 66.5, 8.0);
        pose.scale().set(0.9, 1.0, 0.9);
        for (int i = 0; i < 128; i++) {
            pose.orientation().rotationY((i % 16 - 8) * 0.035);
            var start = pose.transformPosition(new Vec3(0.5, 66.5, 4.25));
            var end = pose.transformPosition(new Vec3(13.5, 66.5, 10.25));
            if ((i & 1) != 0) {
                var swap = start;
                start = end;
                end = swap;
            }

            var a = pose.transformPositionInverse(start);
            var b = pose.transformPositionInverse(end);
            assertTrue(SegmentAabbClip.clip(a.x, a.y, a.z, b.x, b.y, b.z, 2, 64, 2, 11, 80, 14, interval));
            legacy(reference, world, ship, start, end, at(a, b, interval.enter()), at(a, b, interval.exit()), interval.enter(), interval.exit());
            var workspace = CapturedMaterialTraversal.acquire(false);
            try {
                assertTrue(workspace.collectWorld(world, start, end));
                assertTrue(workspace.collectClippedShip(ship, pose, box, start, end));
                assertEquals(runs(reference), runs(workspace.overlay));
            } finally {
                workspace.release();
            }
        }
    }

    @Test
    void orientedCollectionPreservesBoundaryNormalsAndAttenuation() {
        var world = MinecraftRefractedWorldPathTest.snapshot(false, -1, -1, -1, -1);
        var ship = MinecraftRefractedWorldPathTest.slab();
        var start = new Vec3(0.5, 66.5, 3.5);
        var end = new Vec3(12.5, 66.5, 3.5);
        var normal = new WavePathGeometry.Point(1, 0, 0);
        var normals = new WavePathGeometry.Point[]{normal, new WavePathGeometry.Point(0, 1, 0), new WavePathGeometry.Point(0, 0, 1)};
        var candidate = new MinecraftRefractionCandidate();
        var wave = MinecraftRefractedWorldPathTest.wave();
        var workspace = CapturedMaterialTraversal.acquire(true);
        try {
            assertTrue(workspace.collectWorld(world, start, end));
            assertTrue(workspace.collectOrientedShip(ship, start, end, 0.0, 1.0, new WaveMaterialGeometry.ShipFrame(new Object(), new Pose3d()), normals));
            double expected = wave.factorSnapshotCombined(workspace.overlay, start.distanceTo(end), MinecraftRefractedWorldPathTest.FREQUENCY, true);
            double actual = wave.factorSnapshotCombinedWithRefractionCandidate(workspace.overlay, start, end, MinecraftRefractedWorldPathTest.FREQUENCY, MinecraftRefractedWorldPathTest.SPEED, true, candidate);
            assertEquals(expected, actual, 0.0);
            assertEquals(2, candidate.chain().boundaryCount());
            assertEquals(normal, candidate.chain().normal(0));
            assertEquals(normal, candidate.chain().normal(1));
            assertFalse(candidate.worldFace(0));
            assertFalse(candidate.worldFace(1));
        } finally {
            workspace.release();
        }
    }

    @Test
    void orderedUniformOverlayMatchesGeneralSweepAndRejectsConflicts() {
        var ordered = new MaterialPathOverlay();
        var shuffled = new MaterialPathOverlay();
        var air = FrequencyMaterialClassifier.AIR;
        var stone = FrequencyMaterialClassifier.STONE;
        var glass = FrequencyMaterialClassifier.GLASS;
        var random = new Random(492);
        for (int i = 0; i < 512; i++) {
            ordered.reset();
            shuffled.reset();
            ordered.acceptWithLoss(air, 0.0, 1.0, 0, 0.0);
            double first = random.nextDouble() * 0.2, second = 0.25 + random.nextDouble() * 0.15, third = 0.5 + random.nextDouble() * 0.1;
            ordered.addSnapshotShip(stone, first, second, 3.0);
            ordered.addSnapshotShip(stone, second, third, 3.0);
            ordered.addSnapshotShip(glass, 0.8, 1.0, 7.0);
            shuffled.addSnapshotShip(glass, 0.8, 1.0, 7.0);
            shuffled.addSnapshotShip(stone, second, third, 3.0);
            shuffled.acceptWithLoss(air, 0.0, 1.0, 0, 0.0);
            shuffled.addSnapshotShip(stone, first, second, 3.0);
            assertEquals(runs(shuffled), runs(ordered));
        }
        ordered.reset();
        ordered.acceptWithLoss(stone, 0.0, 1.0, 0, 3.0);
        ordered.addSnapshotShip(stone, 0.1, 0.3, 3.0);
        ordered.addSnapshotShip(stone, 0.4, 0.6, 3.0);
        assertEquals(List.of(new Run(stone, 0.0, 1.0, 0, 3.0)), runs(ordered));
        ordered.addSnapshotShip(glass, 0.7, 0.9, 7.0);
        assertFalse(ordered.replayWithLoss(new MaterialLossAccumulator()));
    }

    @Test
    void missingCoverageAndNestedCollectionDoNotContaminateTheNextPath() {
        var world = MinecraftRefractedWorldPathTest.snapshot(false, -1, -1, -1, -1);
        var start = new Vec3(0.5, 66.5, 0.5);
        var end = new Vec3(12.5, 66.5, 0.5);
        var workspace = CapturedMaterialTraversal.acquire(false);
        try {
            assertTrue(workspace.collectWorld(world, start, end));
            var expected = runs(workspace.overlay);
            var nested = CapturedMaterialTraversal.acquire(true);
            try {
                assertNotSame(workspace, nested);
                assertFalse(nested.collectWorld(world, start, new Vec3(20.5, 66.5, 0.5)));
            } finally {
                nested.release();
            }

            assertEquals(expected, runs(workspace.overlay));
        } finally {
            workspace.release();
        }

        var reused = CapturedMaterialTraversal.acquire(false);
        try {
            assertSame(workspace, reused);
            assertTrue(reused.collectWorld(world, start, end));
            assertEquals(1, runs(reused.overlay).size());
        } finally {
            reused.release();
        }
    }

    @Test
    void clippedAndReversedShipSpansRetainLocalFaceIdentity() {
        var ship = MinecraftRefractedWorldPathTest.slab();
        var wave = MinecraftRefractedWorldPathTest.wave();
        var candidate = new MinecraftRefractionCandidate();
        var path = new com.krimzik.spectra.math.WaveParallelPathSolver.Path();
        var solver = new com.krimzik.spectra.math.WaveParallelPathSolver();
        var x = new WavePathGeometry.Point(1, 0, 0);
        var normals = new WavePathGeometry.Point[]{x, new WavePathGeometry.Point(0, 1, 0), new WavePathGeometry.Point(0, 0, 1)};
        var pose = new Pose3d();
        var frame = new WaveMaterialGeometry.ShipFrame(new Object(), pose);
        for (int reverse = 0; reverse < 2; reverse++) {
            var start = new Vec3(reverse == 0 ? 0.5 : 12.5, 66.5, 3.5);
            var end = new Vec3(reverse == 0 ? 12.5 : 0.5, 66.5, 3.5);
            double first = reverse == 0 ? 4.0 : 8.0, second = reverse == 0 ? 8.0 : 4.0;
            double enter = (first - start.x) / (end.x - start.x), exit = (second - start.x) / (end.x - start.x);
            var workspace = CapturedMaterialTraversal.acquire(true);
            try {
                workspace.overlay.acceptWithLoss(FrequencyMaterialClassifier.WATER, 0.0, 1.0, 0, 0.5);
                assertTrue(workspace.collectOrientedShip(ship, new Vec3(first, 66.5, 3.5), new Vec3(second, 66.5, 3.5), enter, exit, frame, normals));
                assertTrue(Double.isFinite(wave.factorSnapshotCombinedWithRefractionCandidate(workspace.overlay, start, end, MinecraftRefractedWorldPathTest.FREQUENCY, MinecraftRefractedWorldPathTest.SPEED, true, candidate)));
                assertEquals(2, candidate.chain().boundaryCount());
                assertSame(frame, candidate.shipFrame(0));
                assertSame(frame, candidate.shipFrame(1));
                assertEquals(reverse == 0 ? 1 : -1, candidate.shipAxis(0));
                assertEquals(candidate.shipAxis(0), candidate.shipAxis(1));
                assertEquals(first, candidate.shipPlane(0), 0.0);
                assertEquals(second, candidate.shipPlane(1), 0.0);
                assertEquals(FrequencyMaterialClassifier.WATER, candidate.materialBefore(0));
                assertEquals(FrequencyMaterialClassifier.WATER, candidate.materialAfter(1));
                assertTrue(candidate.chain().solveParallelInto(solver, path));
                assertTrue(candidate.matchesPath(path));
            } finally {
                workspace.release();
            }
        }
        candidate.clear();
        assertFalse(candidate.matchesPath(path));
    }
}