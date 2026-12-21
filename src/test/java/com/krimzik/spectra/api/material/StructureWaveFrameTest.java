package com.krimzik.spectra.api.material;

import com.krimzik.spectra.api.motion.StructureCoordinateFrame;
import com.krimzik.spectra.math.WavePathGeometry.Point;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.*;

class StructureWaveFrameTest {
    private static final Point ZERO = new Point(0, 0, 0), PIVOT = new Point(6, 70.5, 6);
    private static final WaveMaterialGeometryCache.Bounds BOUNDS = new WaveMaterialGeometryCache.Bounds(4, 65, 0, 7, 78, 15);
    private boolean enabled;

    @BeforeEach
    void setup() {
        enabled = FrequencyMaterialAttenuation.enabled();
        FrequencyMaterialAttenuation.setEnabled(true);
        MinecraftRefractedWorldPathTest.configure(0.5, null);
    }

    @AfterEach
    void cleanup() {
        FrequencyMaterialAttenuation.setEnabled(enabled);
        FrequencyMaterialRules.replaceOverrides(List.of());
    }

    private static Vec3 vec(Point p) { return new Vec3(p.x(), p.y(), p.z()); }
    private static Point point(Vec3 p) { return new Point(p.x, p.y, p.z); }

    private static StructureCoordinateFrame frame(double angle, double scaleX, double scaleZ, Point position) {
        double c = Math.cos(angle), s = Math.sin(angle);
        return new StructureCoordinateFrame(PIVOT, position, new Point(c * scaleX, 0, -s * scaleX), new Point(0, 1, 0), new Point(s * scaleZ, 0, c * scaleZ));
    }

    @Test
    void orthogonalFramesPreservePivotAndScaleAndRejectUnsupportedGeometry() {
        for (double angle : new double[]{0, 0.31, -0.47, Math.PI}) {
            var frame = frame(angle, 0.9, 1.2, new Point(20000000, 70.5, -20000000));
            var pose = StructureWaveFrame.pose(frame);
            var p = new Point(4.25, 71.25, 7.75);
            assertTrue(point(pose.transformPosition(vec(p))).distanceTo(frame.toParent(p)) < 1.0e-8);
            assertTrue(point(pose.transformPositionInverse(vec(frame.toParent(p)))).distanceTo(p) < 1.0e-8);
        }
        var shear = new StructureCoordinateFrame(ZERO, ZERO, new Point(1, 0, 0), new Point(0.25, 1, 0), new Point(0, 0, 1));
        var mirror = new StructureCoordinateFrame(ZERO, ZERO, new Point(-1, 0, 0), new Point(0, 1, 0), new Point(0, 0, 1));
        assertThrows(IllegalArgumentException.class, () -> StructureWaveFrame.pose(shear));
        assertThrows(IllegalArgumentException.class, () -> StructureWaveFrame.pose(mirror));
        assertEquals(1.0, StructureWaveFrame.pose(frame(0.31, 1, 1, PIVOT)).scale().x(), 0.0);
    }

    @Test
    void orientedEntryAndExitPreserveSignedPlanesAndOwnership() {
        var states = new HashMap<BlockPos, BlockState>();
        for (int y = 65; y <= 78; y++) for (int z = 0; z < 16; z++) for (int x = 4; x < 8; x++) states.put(new BlockPos(x, y, z), Blocks.STONE.defaultBlockState());
        var coverage = StructureMaterialSnapshot.captureComplete(states, Function.identity(), 1L).coverage(BOUNDS);
        var owner = new Object();
        for (double angle : new double[]{0, 0.21, -0.47}) for (boolean reverse : new boolean[]{false, true}) {
            var frame = frame(angle, 0.9, 0.95, PIVOT);
            var captured = new StructureWaveFrame(owner, frame);
            var a = vec(frame.toParent(new Point(reverse ? 12.5 : 1.5, 70.5, 5.5)));
            var b = vec(frame.toParent(new Point(reverse ? 1.5 : 12.5, 70.5, 5.5)));
            var candidate = new MinecraftRefractionCandidate();
            var traversal = CapturedMaterialTraversal.acquire(true);
            try {
                traversal.overlay.acceptWithLoss(FrequencyMaterialClassifier.AIR, 0.0, 1.0, 0, 0.0);
                assertTrue(captured.collect(traversal, coverage, a.x, a.y, a.z, b.x, b.y, b.z));
                candidate.begin(a, b, 299792458.0, (material, from, to, axes) -> {}, true);
                assertTrue(traversal.overlay.replayWithLoss(candidate));
                candidate.finish(true);
                assertEquals(2, candidate.chain().boundaryCount());
                for (int i = 0; i < 2; i++) {
                    assertFalse(candidate.worldFace(i));
                    assertSame(owner, candidate.shipFrame(i).source());
                    assertEquals(reverse ? -1 : 1, candidate.shipAxis(i));
                    assertEquals(reverse ? 8.0 - 4.0 * i : 4.0 + 4.0 * i, candidate.shipPlane(i), 0.0);
                    assertTrue(candidate.chain().normal(i).distanceTo(new Point(Math.cos(angle), 0, -Math.sin(angle))) < 1.0e-12);
                }
            } finally {
                candidate.abort();
                traversal.release();
            }
        }
    }
}
