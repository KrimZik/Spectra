package com.krimzik.spectra.api.material;

import com.krimzik.spectra.api.motion.StructureCoordinateFrame;
import com.krimzik.spectra.math.WavePathGeometry.Point;
import com.krimzik.spectra.propagation.geometry.MaterialBoundaryScanner;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.*;

class StructureMaterialTraversalTest {
    private record Segment(ResourceLocation material, double from, double to, int axes, double loss) {}

    private static final class Segments implements FrequencyMaterialAttenuation.MaterialSegmentConsumer {
        final List<Segment> values = new ArrayList<>();

        @Override
        public void accept(ResourceLocation material, double from, double to, int axes) {
            fail("Missing captured loss");
        }

        @Override
        public void acceptWithLoss(ResourceLocation material, double from, double to, int axes, double loss) {
            values.add(new Segment(material, from, to, axes, loss));
        }
    }

    @AfterEach
    void cleanup() {
        FrequencyMaterialRules.replaceOverrides(List.of());
    }

    @Test
    void sparseTraversalAcrossSectionBoundariesPreservesLossAndDirection() {
        var snapshot = StructureMaterialSnapshot.captureComplete(Map.of(new BlockPos(-1, 0, 0), Blocks.STONE.defaultBlockState(), BlockPos.ZERO, Blocks.GLASS.defaultBlockState()), Function.identity(), 1L);
        var segments = new Segments();
        assertTrue(StructureMaterialTraversal.collectLocal(snapshot, -2.0, 0.5, 0.5, 2.0, 0.5, 0.5, segments));
        assertEquals(4, segments.values.size());
        assertEquals(List.of(FrequencyMaterialClassifier.AIR, FrequencyMaterialClassifier.STONE, FrequencyMaterialClassifier.GLASS, FrequencyMaterialClassifier.AIR), segments.values.stream().map(Segment::material).toList());
        for (int i = 0; i < 4; i++) {
            assertEquals(i * 0.25, segments.values.get(i).from(), 0.0);
            assertEquals((i + 1) * 0.25, segments.values.get(i).to(), 0.0);
            assertEquals(i == 0 ? 0 : 1, segments.values.get(i).axes());
        }
        assertEquals(snapshot.cell(-1, 0, 0).lossDbPerMeter(), segments.values.get(1).loss(), 0.0);
        var reverse = new Segments();
        assertTrue(StructureMaterialTraversal.collectLocal(snapshot, 2.0, 0.5, 0.5, -2.0, 0.5, 0.5, reverse));
        for (int i = 0; i < 4; i++) assertEquals(segments.values.get(i).material(), reverse.values.get(3 - i).material());
    }

    @Test
    void uniformRegionalAndLayeredTraversalPreserveExactIntervals() {
        var blocks = new HashMap<BlockPos, BlockState>();
        for (int y = 0; y < 16; y++) for (int z = 0; z < 16; z++) for (int x = 0; x < 8; x++) blocks.put(new BlockPos(x, y, z), Blocks.STONE.defaultBlockState());
        var snapshot = StructureMaterialSnapshot.captureComplete(blocks, Function.identity(), 1L);
        var segments = new Segments();
        assertTrue(StructureMaterialTraversal.collectLocal(snapshot, 0.0, 0.5, 0.5, 8.0, 0.5, 0.5, segments));
        assertEquals(1, segments.values.size());
        assertEquals(FrequencyMaterialClassifier.STONE, segments.values.getFirst().material());
        segments.values.clear();
        assertTrue(StructureMaterialTraversal.collectLocal(snapshot, 16.0, 0.5, 0.5, 0.0, 0.5, 0.5, segments));
        assertEquals(2, segments.values.size());
        assertEquals(0.5, segments.values.getFirst().to(), 0.0);
        assertEquals(FrequencyMaterialClassifier.AIR, segments.values.getFirst().material());
        assertEquals(FrequencyMaterialClassifier.STONE, segments.values.getLast().material());
        segments.values.clear();
        assertTrue(StructureMaterialTraversal.collectLocal(snapshot, 8.0, 0.5, 0.5, 8.0, 0.5, 0.5, segments));
        assertTrue(segments.values.isEmpty());
    }

    @Test
    void randomizedLocalLegsMatchGenericBoundaryScanner() {
        var random = new Random(52L);
        var blocks = new HashMap<BlockPos, BlockState>();
        for (int y = -2; y < 5; y++) for (int z = -2; z < 5; z++) for (int x = -18; x < 18; x++) {
            int material = random.nextInt(4);
            if (material != 0) blocks.put(new BlockPos(x, y, z), material == 1 ? Blocks.STONE.defaultBlockState() : material == 2 ? Blocks.IRON_BLOCK.defaultBlockState() : Blocks.GLASS.defaultBlockState());
        }

        var snapshot = StructureMaterialSnapshot.captureComplete(blocks, Function.identity(), 1L);
        for (int i = 0; i < 512; i++) {
            double ax = random.nextDouble() * 40.0 - 20.0, ay = random.nextDouble() * 8.0 - 2.0, az = random.nextDouble() * 8.0 - 2.0;
            double bx = random.nextDouble() * 40.0 - 20.0, by = random.nextDouble() * 8.0 - 2.0, bz = random.nextDouble() * 8.0 - 2.0;
            var expected = new Segments();
            double[] previous = {0.0};
            int[] axes = {0};
            var last = new FrequencyMaterialSectionSnapshot.Cell[1];
            assertTrue(MaterialBoundaryScanner.scan(ax, ay, az, bx, by, bz, (x, y, z) -> last[0] = snapshot.cell(x, y, z), (before, after, fraction, crossed) -> {
                if (fraction > previous[0]) expected.acceptWithLoss(before.material(), previous[0], fraction, axes[0], before.lossDbPerMeter());
                previous[0] = fraction;
                axes[0] = fraction == 0.0 ? 0 : crossed;
            }) >= 0);
            if (previous[0] < 1.0) expected.acceptWithLoss(last[0].material(), previous[0], 1.0, axes[0], last[0].lossDbPerMeter());
            var actual = new Segments();
            assertTrue(StructureMaterialTraversal.collectLocal(snapshot, ax, ay, az, bx, by, bz, actual));
            assertEquals(expected.values.size(), actual.values.size());
            for (int j = 0; j < expected.values.size(); j++) {
                var a = expected.values.get(j);
                var b = actual.values.get(j);
                assertEquals(a.material(), b.material());
                assertEquals(a.from(), b.from(), 1.0e-12);
                assertEquals(a.to(), b.to(), 1.0e-12);
                assertEquals(a.axes(), b.axes());
                assertEquals(a.loss(), b.loss(), 0.0);
            }
        }
    }

    @Test
    void rotatedScaledStructureUsesExistingWorldOverlay() {
        var snapshot = StructureMaterialSnapshot.captureComplete(Map.of(BlockPos.ZERO, Blocks.IRON_BLOCK.defaultBlockState()), Function.identity(), 1L);
        var frame = new StructureCoordinateFrame(new Point(0.0, 0.0, 0.0), new Point(1000.0, 2000.0, 3000.0), new Point(0.0, 2.0, 0.0), new Point(-1.0, 0.0, 0.0), new Point(0.0, 0.0, 1.0));
        var start = frame.toParent(new Point(-1.0, 0.5, 0.5));
        var end = frame.toParent(new Point(2.0, 0.5, 0.5));
        var traversal = CapturedMaterialTraversal.acquire(false);
        try {
            traversal.overlay.acceptWithLoss(FrequencyMaterialClassifier.AIR, 0.0, 1.0, 0, 0.0);
            assertTrue(traversal.collectClippedStructure(snapshot.coverage(new WaveMaterialGeometryCache.Bounds(0, 0, 0, 0, 0, 0)), frame, start, end));
            var segments = new Segments();
            assertTrue(traversal.overlay.replayWithLoss(segments));
            assertEquals(3, segments.values.size());
            var solid = segments.values.get(1);
            assertEquals(FrequencyMaterialClassifier.METAL, solid.material());
            assertEquals(1.0 / 3.0, solid.from(), 1.0e-12);
            assertEquals(2.0 / 3.0, solid.to(), 1.0e-12);
            assertEquals(snapshot.cell(0, 0, 0).lossDbPerMeter(), solid.loss(), 0.0);
        } finally {
            traversal.release();
        }
    }

    @Test
    void geometryPreparationIsLocalAndNeverAliasesOtherCaptures() throws Exception {
        var first = StructureMaterialSnapshot.captureComplete(Map.of(BlockPos.ZERO, Blocks.IRON_BLOCK.defaultBlockState()), Function.identity(), 5L);
        var second = StructureMaterialSnapshot.captureComplete(Map.of(BlockPos.ZERO, Blocks.GLASS.defaultBlockState()), Function.identity(), 5L);
        var resolver = WaveMaterialGeometryCache.DIAGNOSTIC_RESOLVER;
        var bounds = new WaveMaterialGeometryCache.Bounds(0, 0, 0, 0, 0, 0);
        var firstCoverage = first.coverage(bounds);
        var secondCoverage = second.coverage(bounds);
        var geometry = firstCoverage.prepareGeometry(resolver);
        assertSame(geometry, CompletableFuture.supplyAsync(() -> firstCoverage.prepareGeometry(resolver)).get());
        assertSame(geometry.diffractionEdges(), geometry.diffractionEdges());
        assertSame(geometry.diffractionPairs(), geometry.diffractionPairs());
        assertEquals(6, geometry.prepared().interfaces());
        assertEquals(12, geometry.diffractionEdges().size());
        assertEquals(0, geometry.prepared().missingCells());
        assertNotSame(geometry, secondCoverage.prepareGeometry(resolver));
        assertEquals(FrequencyMaterialClassifier.METAL, geometry.prepared().grid().materialAt(0, 0, 0));
        assertEquals(FrequencyMaterialClassifier.GLASS, secondCoverage.prepareGeometry(resolver).prepared().grid().materialAt(0, 0, 0));
        FrequencyMaterialRules.replaceOverrides(List.of());
        assertThrows(IllegalStateException.class, () -> firstCoverage.prepareGeometry(resolver));
        assertThrows(IllegalStateException.class, geometry::prepared);
        assertFalse(StructureMaterialTraversal.collectLocal(first, 0.0, 0.5, 0.5, 1.0, 0.5, 0.5, new Segments()));
    }

    @Test
    void providerBoundsMustCoverAllCapturedMaterials() {
        var snapshot = StructureMaterialSnapshot.captureComplete(Map.of(new BlockPos(-17, -1, 3), Blocks.STONE.defaultBlockState(), new BlockPos(1, 2, 3), Blocks.IRON_BLOCK.defaultBlockState()), Function.identity(), 1L);
        assertThrows(IllegalArgumentException.class, () -> snapshot.coverage(new WaveMaterialGeometryCache.Bounds(-16, -1, 3, 1, 2, 3)));
        assertThrows(IllegalArgumentException.class, () -> snapshot.coverage(new WaveMaterialGeometryCache.Bounds(-17, -1, 3, 0, 2, 3)));
        assertNotNull(snapshot.coverage(new WaveMaterialGeometryCache.Bounds(-17, -1, 3, 1, 2, 3)));
    }

    @Test
    void tiledGeometryReusesExistingInterfaceAndEdgeExtraction() {
        var snapshot = StructureMaterialSnapshot.captureComplete(Map.of(BlockPos.ZERO, Blocks.STONE.defaultBlockState(), new BlockPos(30, 0, 0), Blocks.STONE.defaultBlockState(), new BlockPos(31, 0, 0), Blocks.STONE.defaultBlockState(), new BlockPos(39, 39, 22), Blocks.STONE.defaultBlockState()), Function.identity(), 1L);
        var geometry = snapshot.coverage(new WaveMaterialGeometryCache.Bounds(0, 0, 0, 39, 39, 22)).prepareGeometry(WaveMaterialGeometryCache.DIAGNOSTIC_RESOLVER);
        var prepared = geometry.prepared();
        assertTrue(prepared.tiles().size() > 1);
        assertEquals(22, prepared.interfaces());
        assertEquals(0, prepared.missingCells());
        assertTrue(WaveMaterialGeometry.matchesMaterialInterface(prepared.tiles(), 1, 30.0, 30.0, 0.5, 0.5, FrequencyMaterialClassifier.AIR, FrequencyMaterialClassifier.STONE));
        assertTrue(WaveMaterialGeometry.matchesMaterialInterface(prepared.tiles(), 1, 32.0, 32.0, 0.5, 0.5, FrequencyMaterialClassifier.STONE, FrequencyMaterialClassifier.AIR));
    }
}
